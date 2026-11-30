//! TCP 5010 pairing: framing (SPEC §5.2), cleartext handshake messages (§5.3), SPAKE2
//! (`spake2` 0.4.0, Ed25519, peer = A, host = B) and the HKDF/HMAC key schedule (§5.4).
//!
//! The client proves first: the host only emits SERVER_AUTH after `client_confirm` passed a
//! constant-time check.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use hkdf::Hkdf;
use hmac::{Hmac, Mac};
use rand_core::{CryptoRng, RngCore};
use sha2::{Digest, Sha256};
use spake2::{Ed25519Group, Identity, Password, Spake2};
use zeroize::{Zeroize, ZeroizeOnDrop, Zeroizing};

use crate::error::{AuthFailReason, Error, Result};
use crate::limits::{MAGIC, MAX_PEERS, PROTO_VER, TCP_FRAME_MAX, TCP_FRAME_MIN};
use crate::wire::{Reader, Writer};

type HmacSha256 = Hmac<Sha256>;

// ---- Message types (SPEC §5.3). ----
pub const MSG_CLIENT_HELLO: u8 = 0x01;
pub const MSG_SERVER_HELLO: u8 = 0x02;
pub const MSG_CLIENT_AUTH: u8 = 0x03;
pub const MSG_SERVER_AUTH: u8 = 0x04;
pub const MSG_AUTH_FAIL: u8 = 0x05;

/// SPAKE2 message length: side byte + 32-byte compressed Edwards point.
pub const SPAKE_MSG_LEN: usize = 33;
/// HMAC-SHA256 confirmation length.
pub const CONFIRM_LEN: usize = 32;
/// SPAKE2 side bytes (crate format).
pub const SIDE_A: u8 = 0x41;
pub const SIDE_B: u8 = 0x42;

/// Capability bits (CLIENT_HELLO / SERVER_HELLO `caps`).
pub mod caps {
    pub const PCM16: u16 = 1 << 0;
    pub const PCM24: u16 = 1 << 1;
    pub const FLAC16: u16 = 1 << 2;
    pub const FLAC24: u16 = 1 << 3;
    pub const MIC_CALIBRATOR: u16 = 1 << 4;
    pub const AAUDIO_TIMESTAMP: u16 = 1 << 5;
    /// Bits 6-15 are reserved: sent as 0, ignored (masked) on receipt.
    pub const DEFINED: u16 = 0x003F;
}

// ---- Labels (SPEC §5.4). ASCII, no terminator. ----
pub const ID_A: &[u8] = b"SS51-peer-v1";
pub const ID_B: &[u8] = b"SS51-host-v1";
const PW_LABEL: &[u8] = b"SS51-pw-v1";
const SALT_LABEL: &[u8] = b"SS51-keys-v1";
const INFO_LABEL: &[u8] = b"SS51 session keys v1";
const CLIENT_CONFIRM_LABEL: &[u8] = b"SS51 client confirm";
const SERVER_CONFIRM_LABEL: &[u8] = b"SS51 server confirm";

/// CLIENT_HELLO `device_kind`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum DeviceKind {
    Android = 1,
    Linux = 2,
}

impl DeviceKind {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            1 => Some(Self::Android),
            2 => Some(Self::Linux),
            _ => None,
        }
    }
}

// =====================================================================================
// Pairing code
// =====================================================================================

/// Six ASCII digits. Never logged (Debug is redacted), zeroized on drop (SPEC §5.1, §14).
#[derive(Clone, PartialEq, Eq, Zeroize, ZeroizeOnDrop)]
pub struct PairingCode {
    digits: [u8; 6],
}

impl core::fmt::Debug for PairingCode {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("PairingCode(******)")
    }
}

impl PairingCode {
    /// Parses exactly six ASCII digits (leading zeros allowed).
    pub fn parse(s: &str) -> Result<Self> {
        let b = s.as_bytes();
        if b.len() != 6 || !b.iter().all(u8::is_ascii_digit) {
            return Err(Error::InvalidArg("pairing code must be 6 digits"));
        }
        let mut digits = [0u8; 6];
        digits.copy_from_slice(b);
        Ok(Self { digits })
    }

    /// Draws a code uniformly over 000000-999999 from a CSPRNG (rejection sampling).
    pub fn generate<R: RngCore + CryptoRng>(rng: &mut R) -> Self {
        const LIMIT: u32 = (u32::MAX / 1_000_000) * 1_000_000;
        let v = loop {
            let x = rng.next_u32();
            if x < LIMIT {
                break x % 1_000_000;
            }
        };
        let mut digits = [0u8; 6];
        let mut n = v;
        for d in digits.iter_mut().rev() {
            *d = b'0' + (n % 10) as u8;
            n /= 10;
        }
        Self { digits }
    }

    /// The six digits for display (UI only; never log).
    pub fn digits(&self) -> &[u8; 6] {
        &self.digits
    }

    /// The code as a `String` for the UI callback (`onPairingCode`). Never log it.
    pub fn to_display_string(&self) -> String {
        self.digits.iter().map(|&d| d as char).collect()
    }
}

/// `password = "SS51-pw-v1" || be32(session_id) || 6 ASCII digits` (20 bytes).
pub fn password_bytes(session_id: u32, code: &PairingCode) -> Zeroizing<Vec<u8>> {
    let mut pw = Zeroizing::new(Vec::with_capacity(20));
    pw.extend_from_slice(PW_LABEL);
    pw.extend_from_slice(&session_id.to_be_bytes());
    pw.extend_from_slice(&code.digits);
    pw
}

// =====================================================================================
// TCP framing (SPEC §5.2)
// =====================================================================================

/// Prefixes `body` with `len u16`. `1 <= len <= 4096`.
pub fn encode_frame(body: &[u8]) -> Result<Vec<u8>> {
    if body.len() < TCP_FRAME_MIN {
        return Err(Error::Truncated);
    }
    if body.len() > TCP_FRAME_MAX {
        return Err(Error::Oversized);
    }
    let mut out = Vec::with_capacity(2 + body.len());
    out.extend_from_slice(&(body.len() as u16).to_be_bytes());
    out.extend_from_slice(body);
    Ok(out)
}

/// Incremental TCP 5010 frame decoder. Any length outside `1..=4096` is a protocol error and
/// the connection MUST close.
#[derive(Debug, Default)]
pub struct FrameDecoder {
    buf: Vec<u8>,
}

impl FrameDecoder {
    /// Upper bound on buffered bytes (one maximal frame plus one socket read).
    pub const MAX_BUFFERED: usize = 2 * (2 + TCP_FRAME_MAX);

    pub fn new() -> Self {
        Self::default()
    }

    /// Appends bytes read from the socket.
    pub fn push(&mut self, data: &[u8]) -> Result<()> {
        if self.buf.len().saturating_add(data.len()) > Self::MAX_BUFFERED {
            return Err(Error::Oversized);
        }
        self.buf.extend_from_slice(data);
        Ok(())
    }

    /// Returns the next complete frame body, `Ok(None)` if more bytes are needed.
    pub fn next_frame(&mut self) -> Result<Option<Vec<u8>>> {
        let Some(hdr) = self.buf.get(..2) else {
            return Ok(None);
        };
        let len = u16::from_be_bytes([
            hdr.first().copied().unwrap_or(0),
            hdr.get(1).copied().unwrap_or(0),
        ]) as usize;
        if !(TCP_FRAME_MIN..=TCP_FRAME_MAX).contains(&len) {
            return Err(Error::BadLength);
        }
        let Some(body) = self.buf.get(2..2 + len) else {
            return Ok(None);
        };
        let body = body.to_vec();
        self.buf.drain(..2 + len);
        Ok(Some(body))
    }

    /// Bytes currently buffered.
    pub fn buffered(&self) -> usize {
        self.buf.len()
    }
}

// =====================================================================================
// Messages (SPEC §5.3)
// =====================================================================================

/// CLIENT_HELLO (peer → host), `len = 10 + name_len`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClientHello {
    pub caps: u16,
    pub device_kind: DeviceKind,
    pub name: String,
}

impl ClientHello {
    pub fn encode(&self) -> Result<Vec<u8>> {
        let mut w = Writer::with_capacity(10 + self.name.len());
        w.u8(MSG_CLIENT_HELLO)
            .u32(MAGIC)
            .u8(PROTO_VER)
            .u16(self.caps & caps::DEFINED)
            .u8(self.device_kind as u8);
        w.name(&self.name)?;
        Ok(w.into_vec())
    }

    pub fn parse(body: &[u8]) -> Result<Self> {
        let mut r = Reader::new(body);
        expect_type(&mut r, MSG_CLIENT_HELLO)?;
        expect_magic_and_version(&mut r)?;
        let caps = r.u16()? & caps::DEFINED;
        let device_kind = DeviceKind::from_u8(r.u8()?).ok_or(Error::BadField("device_kind"))?;
        let name = r.name()?;
        r.finish()?;
        Ok(Self {
            caps,
            device_kind,
            name,
        })
    }
}

/// SERVER_HELLO (host → peer), `len = 47 + name_len`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerHello {
    pub session_id: u32,
    pub peer_id: u8,
    pub host_caps: u16,
    pub msg_b: [u8; SPAKE_MSG_LEN],
    pub name: String,
}

impl ServerHello {
    pub fn encode(&self) -> Result<Vec<u8>> {
        let mut w = Writer::with_capacity(47 + self.name.len());
        w.u8(MSG_SERVER_HELLO)
            .u32(MAGIC)
            .u8(PROTO_VER)
            .u32(self.session_id)
            .u8(self.peer_id)
            .u16(self.host_caps & caps::DEFINED)
            .bytes(&self.msg_b);
        w.name(&self.name)?;
        Ok(w.into_vec())
    }

    pub fn parse(body: &[u8]) -> Result<Self> {
        let mut r = Reader::new(body);
        expect_type(&mut r, MSG_SERVER_HELLO)?;
        expect_magic_and_version(&mut r)?;
        let session_id = r.u32()?;
        if session_id == 0 {
            return Err(Error::BadField("session_id"));
        }
        let peer_id = r.u8()?;
        if !valid_peer_id(peer_id) {
            return Err(Error::BadField("peer_id"));
        }
        let host_caps = r.u16()? & caps::DEFINED;
        let msg_b = r.array::<SPAKE_MSG_LEN>()?;
        let name = r.name()?;
        r.finish()?;
        Ok(Self {
            session_id,
            peer_id,
            host_caps,
            msg_b,
            name,
        })
    }
}

/// CLIENT_AUTH (peer → host), `len = 66`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ClientAuth {
    pub msg_a: [u8; SPAKE_MSG_LEN],
    pub client_confirm: [u8; CONFIRM_LEN],
}

impl ClientAuth {
    pub const LEN: usize = 66;

    pub fn encode(&self) -> Vec<u8> {
        let mut w = Writer::with_capacity(Self::LEN);
        w.u8(MSG_CLIENT_AUTH)
            .bytes(&self.msg_a)
            .bytes(&self.client_confirm);
        w.into_vec()
    }

    pub fn parse(body: &[u8]) -> Result<Self> {
        let mut r = Reader::new(body);
        expect_type(&mut r, MSG_CLIENT_AUTH)?;
        if body.len() != Self::LEN {
            return Err(Error::BadLength);
        }
        let msg_a = r.array()?;
        let client_confirm = r.array()?;
        r.finish()?;
        Ok(Self {
            msg_a,
            client_confirm,
        })
    }
}

/// SERVER_AUTH (host → peer), `len = 33`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerAuth {
    pub server_confirm: [u8; CONFIRM_LEN],
}

impl ServerAuth {
    pub const LEN: usize = 33;

    pub fn encode(&self) -> Vec<u8> {
        let mut v = Vec::with_capacity(Self::LEN);
        v.push(MSG_SERVER_AUTH);
        v.extend_from_slice(&self.server_confirm);
        v
    }

    pub fn parse(body: &[u8]) -> Result<Self> {
        let mut r = Reader::new(body);
        expect_type(&mut r, MSG_SERVER_AUTH)?;
        if body.len() != Self::LEN {
            return Err(Error::BadLength);
        }
        let server_confirm = r.array()?;
        r.finish()?;
        Ok(Self { server_confirm })
    }
}

/// AUTH_FAIL body (`len = 2`).
pub fn auth_fail_body(reason: AuthFailReason) -> [u8; 2] {
    [MSG_AUTH_FAIL, reason as u8]
}

/// AUTH_FAIL as a complete TCP frame.
pub fn auth_fail_frame(reason: AuthFailReason) -> [u8; 4] {
    [0x00, 0x02, MSG_AUTH_FAIL, reason as u8]
}

/// Parses an AUTH_FAIL body.
pub fn parse_auth_fail(body: &[u8]) -> Result<AuthFailReason> {
    let mut r = Reader::new(body);
    expect_type(&mut r, MSG_AUTH_FAIL)?;
    let reason = AuthFailReason::from_u8(r.u8()?).ok_or(Error::BadField("reason"))?;
    r.finish()?;
    Ok(reason)
}

fn expect_type(r: &mut Reader<'_>, t: u8) -> Result<()> {
    let got = r.u8()?;
    if got == t {
        Ok(())
    } else {
        Err(Error::BadType(got))
    }
}

fn expect_magic_and_version(r: &mut Reader<'_>) -> Result<()> {
    if r.u32()? != MAGIC {
        return Err(Error::BadMagic);
    }
    let v = r.u8()?;
    if v != PROTO_VER {
        return Err(Error::BadVersion(v));
    }
    Ok(())
}

/// Peer IDs are 1..=6.
pub fn valid_peer_id(id: u8) -> bool {
    (1..=MAX_PEERS as u8).contains(&id)
}

/// Maps a parse/SPAKE2 error to the AUTH_FAIL reason the receiver sends (SPEC §5.3).
pub fn reject_reason(e: &Error) -> AuthFailReason {
    match e {
        Error::BadVersion(_) => AuthFailReason::BadVersion,
        Error::AuthFail(r) => *r,
        _ => AuthFailReason::Malformed,
    }
}

// =====================================================================================
// Key schedule (SPEC §5.4)
// =====================================================================================

/// Per-direction ChaCha20-Poly1305 keys. Zeroized on drop.
#[derive(Clone, Zeroize, ZeroizeOnDrop)]
pub struct TrafficKeys {
    /// Every host → peer envelope.
    pub k_h2p: [u8; 32],
    /// Every peer → host envelope.
    pub k_p2h: [u8; 32],
}

impl core::fmt::Debug for TrafficKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("TrafficKeys(<redacted>)")
    }
}

/// Full 128-byte OKM split. Zeroized on drop.
#[derive(Zeroize, ZeroizeOnDrop)]
pub struct KeySchedule {
    pub kc_client: [u8; 32],
    pub kc_server: [u8; 32],
    pub k_h2p: [u8; 32],
    pub k_p2h: [u8; 32],
}

impl KeySchedule {
    /// `OKM = HKDF-SHA256(salt = "SS51-keys-v1" || be32(sid), ikm = K_spake,
    /// info = "SS51 session keys v1" || TH, L = 128)`.
    pub fn derive(session_id: u32, k_spake: &[u8], th: &[u8; 32]) -> Result<Self> {
        let mut salt = [0u8; 16];
        salt[..12].copy_from_slice(SALT_LABEL);
        salt[12..].copy_from_slice(&session_id.to_be_bytes());
        let mut info = [0u8; 52];
        info[..20].copy_from_slice(INFO_LABEL);
        info[20..].copy_from_slice(th);
        let hk = Hkdf::<Sha256>::new(Some(&salt), k_spake);
        let mut okm = Zeroizing::new([0u8; 128]);
        hk.expand(&info, okm.as_mut())
            .map_err(|_| Error::Internal("hkdf expand"))?;
        let mut ks = Self {
            kc_client: [0; 32],
            kc_server: [0; 32],
            k_h2p: [0; 32],
            k_p2h: [0; 32],
        };
        for (dst, src) in [
            &mut ks.kc_client,
            &mut ks.kc_server,
            &mut ks.k_h2p,
            &mut ks.k_p2h,
        ]
        .into_iter()
        .zip(okm.chunks_exact(32))
        {
            dst.copy_from_slice(src);
        }
        Ok(ks)
    }

    /// `HMAC-SHA256(kc_client, "SS51 client confirm" || TH)`.
    pub fn client_confirm(&self, th: &[u8; 32]) -> [u8; 32] {
        confirm_mac(&self.kc_client, CLIENT_CONFIRM_LABEL, th)
    }

    /// `HMAC-SHA256(kc_server, "SS51 server confirm" || TH)`.
    pub fn server_confirm(&self, th: &[u8; 32]) -> [u8; 32] {
        confirm_mac(&self.kc_server, SERVER_CONFIRM_LABEL, th)
    }

    /// Constant-time check of a received client confirmation.
    pub fn verify_client_confirm(&self, th: &[u8; 32], tag: &[u8]) -> bool {
        verify_mac(&self.kc_client, CLIENT_CONFIRM_LABEL, th, tag)
    }

    /// Constant-time check of a received server confirmation.
    pub fn verify_server_confirm(&self, th: &[u8; 32], tag: &[u8]) -> bool {
        verify_mac(&self.kc_server, SERVER_CONFIRM_LABEL, th, tag)
    }

    /// Traffic keys for the envelope layer.
    pub fn traffic_keys(&self) -> TrafficKeys {
        TrafficKeys {
            k_h2p: self.k_h2p,
            k_p2h: self.k_p2h,
        }
    }
}

fn mac_for(key: &[u8; 32], label: &[u8], th: &[u8; 32]) -> Option<HmacSha256> {
    // HMAC accepts keys of any length, so construction cannot fail in practice.
    let mut m = <HmacSha256 as Mac>::new_from_slice(key).ok()?;
    m.update(label);
    m.update(th);
    Some(m)
}

fn confirm_mac(key: &[u8; 32], label: &[u8], th: &[u8; 32]) -> [u8; 32] {
    let mut r = [0u8; 32];
    if let Some(m) = mac_for(key, label, th) {
        r.copy_from_slice(&m.finalize().into_bytes());
    }
    r
}

fn verify_mac(key: &[u8; 32], label: &[u8], th: &[u8; 32], tag: &[u8]) -> bool {
    mac_for(key, label, th).is_some_and(|m| m.verify_slice(tag).is_ok())
}

/// `TH = SHA-256(CLIENT_HELLO body || SERVER_HELLO body || msg_a)`.
pub fn transcript_hash(
    client_hello_body: &[u8],
    server_hello_body: &[u8],
    msg_a: &[u8],
) -> [u8; 32] {
    let mut h = Sha256::new();
    h.update(client_hello_body);
    h.update(server_hello_body);
    h.update(msg_a);
    h.finalize().into()
}

fn spake_start_a<R: RngCore + CryptoRng>(
    pw: &[u8],
    rng: &mut R,
) -> (Spake2<Ed25519Group>, Vec<u8>) {
    Spake2::<Ed25519Group>::start_a_with_rng(
        &Password::new(pw),
        &Identity::new(ID_A),
        &Identity::new(ID_B),
        rng,
    )
}

fn spake_start_b<R: RngCore + CryptoRng>(
    pw: &[u8],
    rng: &mut R,
) -> (Spake2<Ed25519Group>, Vec<u8>) {
    Spake2::<Ed25519Group>::start_b_with_rng(
        &Password::new(pw),
        &Identity::new(ID_A),
        &Identity::new(ID_B),
        rng,
    )
}

fn spake_finish(st: Spake2<Ed25519Group>, msg: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    // Every SPAKE2 finish() error (WrongLength, BadSide, CorruptMessage) is MALFORMED (§5.3).
    st.finish(msg)
        .map(Zeroizing::new)
        .map_err(|_| Error::AuthFail(AuthFailReason::Malformed))
}

fn to_msg(v: &[u8]) -> Result<[u8; SPAKE_MSG_LEN]> {
    let mut out = [0u8; SPAKE_MSG_LEN];
    if v.len() != SPAKE_MSG_LEN {
        return Err(Error::Internal("spake2 message length"));
    }
    out.copy_from_slice(v);
    Ok(out)
}

/// The result of a completed handshake on either side.
#[derive(Debug)]
pub struct Established {
    pub session_id: u32,
    pub peer_id: u8,
    pub keys: TrafficKeys,
    /// Capabilities announced by the other side.
    pub remote_caps: u16,
    /// Name announced by the other side (untrusted; use `display_safe_name` before showing).
    pub remote_name: String,
    /// Device kind of the peer (host side only; `None` on the peer).
    pub peer_device_kind: Option<DeviceKind>,
}

// =====================================================================================
// Peer (client, SPAKE2 side A)
// =====================================================================================

enum PeerState {
    Start,
    AwaitServerHello {
        ch_body: Vec<u8>,
    },
    AwaitServerAuth {
        th: [u8; 32],
        ks: KeySchedule,
        hello: ServerHello,
    },
    Done,
    Failed,
}

/// Peer-side handshake state machine.
pub struct PeerHandshake {
    hello: ClientHello,
    code: PairingCode,
    state: PeerState,
}

/// What a peer should do after a failed handshake step.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PeerFailure {
    /// The host sent AUTH_FAIL with this reason. Close.
    HostRejected(AuthFailReason),
    /// Send `AUTH_FAIL reason` (as a courtesy) and close.
    SendAndClose(AuthFailReason),
    /// Bad `server_confirm`: close WITHOUT sending anything (§5.3), raise ERR_AUTH_FAILED.
    CloseSilently,
}

impl PeerFailure {
    /// §16.4 error for `onStateChanged`.
    pub fn error_code(&self) -> i32 {
        match self {
            PeerFailure::HostRejected(r) => r.error_code(),
            PeerFailure::SendAndClose(AuthFailReason::BadVersion) => {
                crate::error::code::ERR_VERSION_MISMATCH
            }
            PeerFailure::SendAndClose(_) | PeerFailure::CloseSilently => {
                crate::error::code::ERR_AUTH_FAILED
            }
        }
    }
}

impl PeerHandshake {
    pub fn new(name: &str, caps: u16, kind: DeviceKind, code: PairingCode) -> Result<Self> {
        if name.len() > crate::limits::NAME_MAX {
            return Err(Error::BadName);
        }
        Ok(Self {
            hello: ClientHello {
                caps: caps & caps::DEFINED,
                device_kind: kind,
                name: name.to_owned(),
            },
            code,
            state: PeerState::Start,
        })
    }

    /// The CLIENT_HELLO frame to send first.
    pub fn client_hello_frame(&mut self) -> Result<Vec<u8>> {
        if !matches!(self.state, PeerState::Start) {
            return Err(Error::InvalidState("client hello already sent"));
        }
        let body = self.hello.encode()?;
        let frame = encode_frame(&body)?;
        self.state = PeerState::AwaitServerHello { ch_body: body };
        Ok(frame)
    }

    /// Handles SERVER_HELLO (or AUTH_FAIL) and returns the CLIENT_AUTH frame.
    pub fn on_server_hello<R: RngCore + CryptoRng>(
        &mut self,
        body: &[u8],
        rng: &mut R,
    ) -> core::result::Result<Vec<u8>, PeerFailure> {
        let state = core::mem::replace(&mut self.state, PeerState::Failed);
        let PeerState::AwaitServerHello { ch_body } = state else {
            return Err(PeerFailure::SendAndClose(AuthFailReason::Malformed));
        };
        if body.first() == Some(&MSG_AUTH_FAIL) {
            let r = parse_auth_fail(body).unwrap_or(AuthFailReason::Malformed);
            return Err(PeerFailure::HostRejected(r));
        }
        let hello =
            ServerHello::parse(body).map_err(|e| PeerFailure::SendAndClose(reject_reason(&e)))?;
        let pw = password_bytes(hello.session_id, &self.code);
        let (st_a, msg_a_vec) = spake_start_a(&pw, rng);
        let msg_a =
            to_msg(&msg_a_vec).map_err(|_| PeerFailure::SendAndClose(AuthFailReason::Malformed))?;
        let k = spake_finish(st_a, &hello.msg_b)
            .map_err(|e| PeerFailure::SendAndClose(reject_reason(&e)))?;
        // §5.4: TH covers the SERVER_HELLO body exactly as received (never a re-encoding,
        // which would mask reserved host_caps bits and break the transcript).
        let th = transcript_hash(&ch_body, body, &msg_a);
        let ks = KeySchedule::derive(hello.session_id, &k, &th)
            .map_err(|_| PeerFailure::SendAndClose(AuthFailReason::Malformed))?;
        let auth = ClientAuth {
            msg_a,
            client_confirm: ks.client_confirm(&th),
        };
        let frame = encode_frame(&auth.encode())
            .map_err(|_| PeerFailure::SendAndClose(AuthFailReason::Malformed))?;
        self.state = PeerState::AwaitServerAuth { th, ks, hello };
        Ok(frame)
    }

    /// Handles SERVER_AUTH (or AUTH_FAIL). On success the connection is secure.
    pub fn on_server_auth(
        &mut self,
        body: &[u8],
    ) -> core::result::Result<Established, PeerFailure> {
        let state = core::mem::replace(&mut self.state, PeerState::Failed);
        let PeerState::AwaitServerAuth { th, ks, hello } = state else {
            return Err(PeerFailure::SendAndClose(AuthFailReason::Malformed));
        };
        if body.first() == Some(&MSG_AUTH_FAIL) {
            let r = parse_auth_fail(body).unwrap_or(AuthFailReason::Malformed);
            return Err(PeerFailure::HostRejected(r));
        }
        let auth = ServerAuth::parse(body).map_err(|_| PeerFailure::CloseSilently)?;
        if !ks.verify_server_confirm(&th, &auth.server_confirm) {
            return Err(PeerFailure::CloseSilently);
        }
        self.state = PeerState::Done;
        Ok(Established {
            session_id: hello.session_id,
            peer_id: hello.peer_id,
            keys: ks.traffic_keys(),
            remote_caps: hello.host_caps,
            remote_name: hello.name,
            peer_device_kind: None,
        })
    }
}

// =====================================================================================
// Host (server, SPAKE2 side B)
// =====================================================================================

enum HostState {
    AwaitClientHello,
    HaveClientHello {
        ch_body: Vec<u8>,
        hello: ClientHello,
    },
    AwaitClientAuth {
        ch_body: Vec<u8>,
        sh_body: Vec<u8>,
        hello: ClientHello,
        peer_id: u8,
        spake: Spake2<Ed25519Group>,
    },
    Done,
    Failed,
}

/// Host-side handshake state machine for one connection.
///
/// Order: `on_client_hello` (parse only, so the caller can apply BUSY / NOT_PAIRING policy and
/// reserve a peer ID), `server_hello_frame`, then `on_client_auth`.
pub struct HostHandshake {
    session_id: u32,
    host_caps: u16,
    host_name: String,
    password: Zeroizing<Vec<u8>>,
    state: HostState,
}

impl HostHandshake {
    pub fn new(
        session_id: u32,
        host_caps: u16,
        host_name: &str,
        code: &PairingCode,
    ) -> Result<Self> {
        if session_id == 0 {
            return Err(Error::InvalidArg("session_id must be non-zero"));
        }
        if host_name.len() > crate::limits::NAME_MAX {
            return Err(Error::BadName);
        }
        Ok(Self {
            session_id,
            host_caps: host_caps & caps::DEFINED,
            host_name: host_name.to_owned(),
            password: password_bytes(session_id, code),
            state: HostState::AwaitClientHello,
        })
    }

    /// Parses CLIENT_HELLO. On error, answer `AUTH_FAIL reason` and close.
    pub fn on_client_hello(
        &mut self,
        body: &[u8],
    ) -> core::result::Result<ClientHello, AuthFailReason> {
        let state = core::mem::replace(&mut self.state, HostState::Failed);
        if !matches!(state, HostState::AwaitClientHello) {
            return Err(AuthFailReason::Malformed);
        }
        let hello = ClientHello::parse(body).map_err(|e| reject_reason(&e))?;
        self.state = HostState::HaveClientHello {
            ch_body: body.to_vec(),
            hello: hello.clone(),
        };
        Ok(hello)
    }

    /// Builds SERVER_HELLO with a fresh SPAKE2 scalar for this connection.
    pub fn server_hello_frame<R: RngCore + CryptoRng>(
        &mut self,
        peer_id: u8,
        rng: &mut R,
    ) -> core::result::Result<Vec<u8>, AuthFailReason> {
        let state = core::mem::replace(&mut self.state, HostState::Failed);
        let HostState::HaveClientHello { ch_body, hello } = state else {
            return Err(AuthFailReason::Malformed);
        };
        if !valid_peer_id(peer_id) {
            return Err(AuthFailReason::Busy);
        }
        let (spake, msg_b_vec) = spake_start_b(&self.password, rng);
        let msg_b = to_msg(&msg_b_vec).map_err(|_| AuthFailReason::Malformed)?;
        let sh = ServerHello {
            session_id: self.session_id,
            peer_id,
            host_caps: self.host_caps,
            msg_b,
            name: self.host_name.clone(),
        };
        let sh_body = sh.encode().map_err(|_| AuthFailReason::Malformed)?;
        let frame = encode_frame(&sh_body).map_err(|_| AuthFailReason::Malformed)?;
        self.state = HostState::AwaitClientAuth {
            ch_body,
            sh_body,
            hello,
            peer_id,
            spake,
        };
        Ok(frame)
    }

    /// Verifies CLIENT_AUTH. `Err(BadMac)` is one failed online guess (count it, §5.1).
    /// `Err(Malformed)` covers a wrong size/type and every SPAKE2 error (e.g. reflected `msg_b`).
    pub fn on_client_auth(
        &mut self,
        body: &[u8],
    ) -> core::result::Result<(Vec<u8>, Established), AuthFailReason> {
        let state = core::mem::replace(&mut self.state, HostState::Failed);
        let HostState::AwaitClientAuth {
            ch_body,
            sh_body,
            hello,
            peer_id,
            spake,
        } = state
        else {
            return Err(AuthFailReason::Malformed);
        };
        let auth = ClientAuth::parse(body).map_err(|_| AuthFailReason::Malformed)?;
        let k = spake_finish(spake, &auth.msg_a).map_err(|e| reject_reason(&e))?;
        let th = transcript_hash(&ch_body, &sh_body, &auth.msg_a);
        let ks =
            KeySchedule::derive(self.session_id, &k, &th).map_err(|_| AuthFailReason::Malformed)?;
        if !ks.verify_client_confirm(&th, &auth.client_confirm) {
            return Err(AuthFailReason::BadMac);
        }
        let sa = ServerAuth {
            server_confirm: ks.server_confirm(&th),
        };
        let frame = encode_frame(&sa.encode()).map_err(|_| AuthFailReason::Malformed)?;
        self.state = HostState::Done;
        Ok((
            frame,
            Established {
                session_id: self.session_id,
                peer_id,
                keys: ks.traffic_keys(),
                remote_caps: hello.caps,
                remote_name: hello.name,
                peer_device_kind: Some(hello.device_kind),
            },
        ))
    }

    /// True once SERVER_AUTH has been produced.
    pub fn is_done(&self) -> bool {
        matches!(self.state, HostState::Done)
    }
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::indexing_slicing,
    clippy::panic
)]
mod tests {
    use super::*;

    /// Test RNG: returns exactly the given 64 bytes from its first `fill_bytes` call (§20 TV1).
    pub(crate) struct FixedRng {
        bytes: [u8; 64],
        used: bool,
    }

    impl FixedRng {
        pub(crate) fn from_hex32(scalar_le: &str) -> Self {
            let mut bytes = [0u8; 64];
            bytes[..32].copy_from_slice(&hex::decode(scalar_le).unwrap());
            Self { bytes, used: false }
        }
    }

    impl RngCore for FixedRng {
        fn next_u32(&mut self) -> u32 {
            panic!("unexpected next_u32")
        }
        fn next_u64(&mut self) -> u64 {
            panic!("unexpected next_u64")
        }
        fn fill_bytes(&mut self, dest: &mut [u8]) {
            assert!(!self.used, "FixedRng used twice");
            assert_eq!(dest.len(), 64, "Scalar::random must request 64 bytes");
            dest.copy_from_slice(&self.bytes);
            self.used = true;
        }
        fn try_fill_bytes(
            &mut self,
            dest: &mut [u8],
        ) -> core::result::Result<(), rand_core::Error> {
            self.fill_bytes(dest);
            Ok(())
        }
    }
    impl CryptoRng for FixedRng {}

    const SID: u32 = 0x1a2b3c4d;
    const PEER_SCALAR: &str = "400a2b0efe6d386fc04f1b8b8693cd3226aab65a0ab6378025ca38e43bbbbb0a";
    const HOST_SCALAR: &str = "c1c283628a29d1f446bc540d3f2e650f066e406b31d6dff42ab414b0e6e2760b";

    const CH_FRAME: &str = "000f015353353101003f0105506978656c";
    const MSG_B: &str = "42836bef4f144d379949c2a3dbf643655b858c8af185a00237efa69cebdb72a9f7";
    const SH_FRAME: &str = "00330253533531011a2b3c4d03001f42836bef4f144d379949c2a3dbf643655b858c8af185a00237efa69cebdb72a9f7044465736b";
    const MSG_A: &str = "41efc7ebeda60658a68f21457caf8ccb3c6547880083a4875d7a92a69d303cd86e";
    const K_SPAKE: &str = "04e3b9036e5d8f43d9ef169dc354c7f6699712b670a3c6cd4571b4d181f7e532";
    const TH: &str = "8ac436370064c4c50cb403d14183ea66a1e3ba1a29051f65f54e6edfa620c7a7";
    const KC_CLIENT: &str = "d7a415ac53794eb8278fa110fdbe3cab1be3a35cca5f5e98592e46b86fd6f4d4";
    const KC_SERVER: &str = "bbd739da9ae8420415d0c0caf1be1065db3c9a99da3e1b389fd3a5597c5eb08b";
    pub(crate) const K_H2P: &str =
        "af3217cd5cc9cf6fc32bcdd325667921884fca48cce31f5ca1a6bdbecc5b4e9b";
    pub(crate) const K_P2H: &str =
        "281288affbd065cf5caee3fec9519e385defd55a630c392bae7b617b9aa55b5c";
    const CLIENT_CONFIRM: &str = "2c7847a0c4b5dcdcce98fbf9afe982dab368f31f24d7e604331d895171d5dab5";
    const SERVER_CONFIRM: &str = "63c7244bc2662c33d645484269dd8012364ef1558c2a62d8a4834bc5954f0282";
    const CA_FRAME: &str = "00420341efc7ebeda60658a68f21457caf8ccb3c6547880083a4875d7a92a69d303cd86e2c7847a0c4b5dcdcce98fbf9afe982dab368f31f24d7e604331d895171d5dab5";
    const SA_FRAME: &str = "00210463c7244bc2662c33d645484269dd8012364ef1558c2a62d8a4834bc5954f0282";

    fn code() -> PairingCode {
        PairingCode::parse("123456").unwrap()
    }

    fn h(s: &str) -> Vec<u8> {
        hex::decode(s).unwrap()
    }

    #[test]
    fn tv1_password_bytes() {
        let pw = password_bytes(SID, &code());
        assert_eq!(
            hex::encode(&*pw),
            "535335312d70772d76311a2b3c4d313233343536"
        );
        assert_eq!(pw.len(), 20);
    }

    /// §20.1 item 1: SPAKE2 via the crate reproduces msg_b, msg_a and K_spake.
    #[test]
    fn tv1_tv2_spake2_crate_messages_and_key() {
        let pw = password_bytes(SID, &code());
        let (st_b, msg_b) = spake_start_b(&pw, &mut FixedRng::from_hex32(HOST_SCALAR));
        let (st_a, msg_a) = spake_start_a(&pw, &mut FixedRng::from_hex32(PEER_SCALAR));
        assert_eq!(hex::encode(&msg_b), MSG_B);
        assert_eq!(hex::encode(&msg_a), MSG_A);
        let k_a = st_a.finish(&msg_b).unwrap();
        let k_b = st_b.finish(&msg_a).unwrap();
        assert_eq!(hex::encode(&k_a), K_SPAKE);
        assert_eq!(hex::encode(&k_b), K_SPAKE);
    }

    /// §20.1 item 2: exact frames, TH, OKM keys and both confirmations via the state machines.
    #[test]
    fn tv2_full_handshake_state_machines() {
        let mut peer = PeerHandshake::new("Pixel", 0x003f, DeviceKind::Android, code()).unwrap();
        let mut host = HostHandshake::new(SID, 0x001f, "Desk", &code()).unwrap();

        let ch = peer.client_hello_frame().unwrap();
        assert_eq!(hex::encode(&ch), CH_FRAME);

        let mut dec = FrameDecoder::new();
        dec.push(&ch).unwrap();
        let ch_body = dec.next_frame().unwrap().unwrap();
        let hello = host.on_client_hello(&ch_body).unwrap();
        assert_eq!(hello.name, "Pixel");
        assert_eq!(hello.caps, 0x3f);
        assert_eq!(hello.device_kind, DeviceKind::Android);

        let sh = host
            .server_hello_frame(3, &mut FixedRng::from_hex32(HOST_SCALAR))
            .unwrap();
        assert_eq!(hex::encode(&sh), SH_FRAME);

        let ca = peer
            .on_server_hello(&sh[2..], &mut FixedRng::from_hex32(PEER_SCALAR))
            .unwrap();
        assert_eq!(hex::encode(&ca), CA_FRAME);

        let (sa, host_est) = host.on_client_auth(&ca[2..]).unwrap();
        assert_eq!(hex::encode(&sa), SA_FRAME);
        assert!(host.is_done());

        let peer_est = peer.on_server_auth(&sa[2..]).unwrap();
        for est in [&host_est, &peer_est] {
            assert_eq!(est.session_id, SID);
            assert_eq!(est.peer_id, 3);
            assert_eq!(hex::encode(est.keys.k_h2p), K_H2P);
            assert_eq!(hex::encode(est.keys.k_p2h), K_P2H);
        }
        assert_eq!(peer_est.remote_name, "Desk");
        assert_eq!(peer_est.remote_caps, 0x1f);
        assert_eq!(host_est.remote_name, "Pixel");
        assert_eq!(host_est.peer_device_kind, Some(DeviceKind::Android));
    }

    #[test]
    fn tv2_transcript_and_key_schedule() {
        let ch_body = &h(CH_FRAME)[2..];
        let sh_body = &h(SH_FRAME)[2..];
        let th = transcript_hash(ch_body, sh_body, &h(MSG_A));
        assert_eq!(hex::encode(th), TH);
        let ks = KeySchedule::derive(SID, &h(K_SPAKE), &th).unwrap();
        assert_eq!(hex::encode(ks.kc_client), KC_CLIENT);
        assert_eq!(hex::encode(ks.kc_server), KC_SERVER);
        assert_eq!(hex::encode(ks.k_h2p), K_H2P);
        assert_eq!(hex::encode(ks.k_p2h), K_P2H);
        assert_eq!(hex::encode(ks.client_confirm(&th)), CLIENT_CONFIRM);
        assert_eq!(hex::encode(ks.server_confirm(&th)), SERVER_CONFIRM);
        assert!(ks.verify_client_confirm(&th, &h(CLIENT_CONFIRM)));
        assert!(ks.verify_server_confirm(&th, &h(SERVER_CONFIRM)));
        assert!(!ks.verify_client_confirm(&th, &h(SERVER_CONFIRM)));
        assert!(!ks.verify_client_confirm(&th, &[0u8; 31]));
    }

    /// §20.1 item 2: parsing each frame and re-serializing is the identity.
    #[test]
    fn tv2_parse_reserialize_identity() {
        let ch = ClientHello::parse(&h(CH_FRAME)[2..]).unwrap();
        assert_eq!(encode_frame(&ch.encode().unwrap()).unwrap(), h(CH_FRAME));
        let sh = ServerHello::parse(&h(SH_FRAME)[2..]).unwrap();
        assert_eq!(sh.session_id, SID);
        assert_eq!(sh.peer_id, 3);
        assert_eq!(sh.host_caps, 0x1f);
        assert_eq!(hex::encode(sh.msg_b), MSG_B);
        assert_eq!(encode_frame(&sh.encode().unwrap()).unwrap(), h(SH_FRAME));
        let ca = ClientAuth::parse(&h(CA_FRAME)[2..]).unwrap();
        assert_eq!(encode_frame(&ca.encode()).unwrap(), h(CA_FRAME));
        let sa = ServerAuth::parse(&h(SA_FRAME)[2..]).unwrap();
        assert_eq!(encode_frame(&sa.encode()).unwrap(), h(SA_FRAME));
    }

    /// §20.1 item 3 (TV2-neg): wrong code → BAD_MAC with the exact vector bytes.
    #[test]
    fn tv2_neg_wrong_code_is_bad_mac() {
        let wrong = PairingCode::parse("123457").unwrap();
        let mut peer = PeerHandshake::new("Pixel", 0x003f, DeviceKind::Android, wrong).unwrap();
        let mut host = HostHandshake::new(SID, 0x001f, "Desk", &code()).unwrap();
        let ch = peer.client_hello_frame().unwrap();
        host.on_client_hello(&ch[2..]).unwrap();
        let sh = host
            .server_hello_frame(3, &mut FixedRng::from_hex32(HOST_SCALAR))
            .unwrap();
        let ca = peer
            .on_server_hello(&sh[2..], &mut FixedRng::from_hex32(PEER_SCALAR))
            .unwrap();
        let auth = ClientAuth::parse(&ca[2..]).unwrap();
        assert_eq!(
            hex::encode(auth.msg_a),
            "41627035aeae4e3d0aea78e551de16706797be6d1dd64d1ad08b5466ff6129d0c3"
        );
        assert_eq!(
            hex::encode(auth.client_confirm),
            "f47aba9ad8a9e3eaeb19aa3be21d0cfb80664b8b4f9dd17ccba3bcb054c99bd9"
        );
        assert_eq!(
            host.on_client_auth(&ca[2..]).unwrap_err(),
            AuthFailReason::BadMac
        );
        // Host state is terminal after a failure.
        assert_eq!(
            host.on_client_auth(&ca[2..]).unwrap_err(),
            AuthFailReason::Malformed
        );
    }

    #[test]
    fn tv2_neg_expected_confirm_value() {
        // The confirmation the host expects for the wrong-code transcript.
        let wrong_msg_a = h("41627035aeae4e3d0aea78e551de16706797be6d1dd64d1ad08b5466ff6129d0c3");
        let pw = password_bytes(SID, &code());
        let (st_b, _) = spake_start_b(&pw, &mut FixedRng::from_hex32(HOST_SCALAR));
        let k = st_b.finish(&wrong_msg_a).unwrap();
        let th = transcript_hash(&h(CH_FRAME)[2..], &h(SH_FRAME)[2..], &wrong_msg_a);
        let ks = KeySchedule::derive(SID, &k, &th).unwrap();
        assert_eq!(
            hex::encode(ks.client_confirm(&th)),
            "83c117a83a542c92835879e301ea567cccff37a391d5f4e8cc7d1284a1221763"
        );
        assert!(!ks.verify_client_confirm(
            &th,
            &h("f47aba9ad8a9e3eaeb19aa3be21d0cfb80664b8b4f9dd17ccba3bcb054c99bd9")
        ));
    }

    /// §20.1 item 3: a reflected msg_b is rejected as MALFORMED (crate Error::BadSide).
    #[test]
    fn tv2_neg_reflected_msg_b_is_malformed() {
        let mut host = HostHandshake::new(SID, 0x001f, "Desk", &code()).unwrap();
        host.on_client_hello(&h(CH_FRAME)[2..]).unwrap();
        let sh = host
            .server_hello_frame(3, &mut FixedRng::from_hex32(HOST_SCALAR))
            .unwrap();
        let sh = ServerHello::parse(&sh[2..]).unwrap();
        let reflected = ClientAuth {
            msg_a: sh.msg_b,
            client_confirm: [0u8; 32],
        };
        assert_eq!(
            host.on_client_auth(&reflected.encode()).unwrap_err(),
            AuthFailReason::Malformed
        );
        // Directly against the crate as well.
        let pw = password_bytes(SID, &code());
        let (st_b, msg_b) = spake_start_b(&pw, &mut FixedRng::from_hex32(HOST_SCALAR));
        assert_eq!(st_b.finish(&msg_b).unwrap_err(), spake2::Error::BadSide);
    }

    /// A host that sets the reserved host_caps bits 6-15 must still pair: the peer hashes the
    /// SERVER_HELLO body as received, exactly like the host does.
    #[test]
    fn th_uses_server_hello_as_received_with_reserved_caps_bits() {
        let pw = password_bytes(SID, &code());
        let (st_b, msg_b) = spake_start_b(&pw, &mut FixedRng::from_hex32(HOST_SCALAR));
        let mut sh = ServerHello {
            session_id: SID,
            peer_id: 3,
            host_caps: 0x001f,
            msg_b: to_msg(&msg_b).unwrap(),
            name: "Desk".into(),
        }
        .encode()
        .unwrap();
        sh[11..13].copy_from_slice(&0xFFDFu16.to_be_bytes()); // reserved bits set
        let mut peer = PeerHandshake::new("Pixel", 0x003f, DeviceKind::Android, code()).unwrap();
        let ch = peer.client_hello_frame().unwrap();
        let ca = peer
            .on_server_hello(&sh, &mut FixedRng::from_hex32(PEER_SCALAR))
            .unwrap();
        let auth = ClientAuth::parse(&ca[2..]).unwrap();
        // Host side: transcript over the bytes it actually sent.
        let k = st_b.finish(&auth.msg_a).unwrap();
        let th = transcript_hash(&ch[2..], &sh, &auth.msg_a);
        let ks = KeySchedule::derive(SID, &k, &th).unwrap();
        assert!(
            ks.verify_client_confirm(&th, &auth.client_confirm),
            "peer TH must match host TH"
        );
        // A re-encoded (masked) body would give a different TH.
        let masked = ServerHello::parse(&sh).unwrap().encode().unwrap();
        assert_ne!(masked, sh);
        assert_ne!(transcript_hash(&ch[2..], &masked, &auth.msg_a), th);
        let sa = ServerAuth {
            server_confirm: ks.server_confirm(&th),
        };
        let est = peer.on_server_auth(&sa.encode()).unwrap();
        assert_eq!(
            est.remote_caps, 0x001f,
            "reserved bits are ignored, not reported"
        );
        assert_eq!(hex::encode(est.keys.k_h2p), hex::encode(ks.k_h2p));
    }

    #[test]
    fn peer_rejects_bad_server_confirm_silently() {
        let mut peer = PeerHandshake::new("Pixel", 0x003f, DeviceKind::Android, code()).unwrap();
        peer.client_hello_frame().unwrap();
        peer.on_server_hello(&h(SH_FRAME)[2..], &mut FixedRng::from_hex32(PEER_SCALAR))
            .unwrap();
        let mut bad = h(SA_FRAME);
        bad[10] ^= 1;
        assert_eq!(
            peer.on_server_auth(&bad[2..]).unwrap_err(),
            PeerFailure::CloseSilently
        );
        assert_eq!(PeerFailure::CloseSilently.error_code(), -8);
    }

    #[test]
    fn peer_handles_auth_fail_from_host() {
        let mut peer = PeerHandshake::new("Pixel", 0x003f, DeviceKind::Android, code()).unwrap();
        peer.client_hello_frame().unwrap();
        let r = peer
            .on_server_hello(
                &auth_fail_body(AuthFailReason::Busy),
                &mut FixedRng::from_hex32(PEER_SCALAR),
            )
            .unwrap_err();
        assert_eq!(r, PeerFailure::HostRejected(AuthFailReason::Busy));
        assert_eq!(r.error_code(), -9);
        assert_eq!(
            hex::encode(auth_fail_frame(AuthFailReason::BadMac)),
            "00020502"
        );
    }

    #[test]
    fn hostile_handshake_inputs_never_panic() {
        let ch = h(CH_FRAME);
        let body = &ch[2..];
        // Every truncation of CLIENT_HELLO is rejected as MALFORMED.
        for n in 0..body.len() {
            let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
            assert_eq!(
                host.on_client_hello(&body[..n]).unwrap_err(),
                AuthFailReason::Malformed
            );
        }
        // Oversized (trailing byte).
        let mut long = body.to_vec();
        long.push(0);
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        assert_eq!(
            host.on_client_hello(&long).unwrap_err(),
            AuthFailReason::Malformed
        );
        // Bad version → BAD_VERSION.
        let mut v2 = body.to_vec();
        v2[5] = 2;
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        assert_eq!(
            host.on_client_hello(&v2).unwrap_err(),
            AuthFailReason::BadVersion
        );
        // Bad type, bad magic, bad device kind, name too long, bad UTF-8.
        for (off, val) in [(0usize, 0x02u8), (1, 0x00), (8, 3), (8, 0), (9, 33)] {
            let mut m = body.to_vec();
            m[off] = val;
            let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
            assert_eq!(
                host.on_client_hello(&m).unwrap_err(),
                AuthFailReason::Malformed,
                "off {off}"
            );
        }
        let mut m = body.to_vec();
        m[10] = 0xff;
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        assert_eq!(
            host.on_client_hello(&m).unwrap_err(),
            AuthFailReason::Malformed
        );
        // Reserved caps bits are masked, not rejected.
        let mut m = body.to_vec();
        m[6] = 0xff;
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        assert_eq!(host.on_client_hello(&m).unwrap().caps, 0x3f);

        // CLIENT_AUTH truncated / oversized / wrong type, in the right state.
        let ca = h(CA_FRAME);
        for bad in [
            ca[2..40].to_vec(),
            [&ca[2..], &[0u8][..]].concat(),
            vec![],
            vec![0x04; 66],
        ] {
            let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
            host.on_client_hello(body).unwrap();
            host.server_hello_frame(3, &mut FixedRng::from_hex32(HOST_SCALAR))
                .unwrap();
            assert_eq!(
                host.on_client_auth(&bad).unwrap_err(),
                AuthFailReason::Malformed
            );
        }
        // Corrupt point → MALFORMED (crate CorruptMessage or BAD_MAC is acceptable only if it
        // decodes; force a non-point by all-0xff y coordinate).
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        host.on_client_hello(body).unwrap();
        host.server_hello_frame(3, &mut FixedRng::from_hex32(HOST_SCALAR))
            .unwrap();
        let mut corrupt = ca[2..].to_vec();
        for b in &mut corrupt[2..34] {
            *b = 0xff;
        }
        let r = host.on_client_auth(&corrupt).unwrap_err();
        assert!(matches!(
            r,
            AuthFailReason::Malformed | AuthFailReason::BadMac
        ));
        // Wrong order: CLIENT_AUTH before CLIENT_HELLO.
        let mut host = HostHandshake::new(SID, 0x1f, "Desk", &code()).unwrap();
        assert_eq!(
            host.on_client_auth(&ca[2..]).unwrap_err(),
            AuthFailReason::Malformed
        );

        // SERVER_HELLO hostile variants on the peer.
        let sh = h(SH_FRAME);
        for n in 0..sh.len() - 2 {
            let mut peer = PeerHandshake::new("Pixel", 0x3f, DeviceKind::Android, code()).unwrap();
            peer.client_hello_frame().unwrap();
            assert!(peer
                .on_server_hello(&sh[2..2 + n], &mut FixedRng::from_hex32(PEER_SCALAR))
                .is_err());
        }
        for (off, val) in [
            (6usize, 0u8),
            (7, 0),
            (8, 0),
            (9, 0),
            (10, 0),
            (10, 7),
            (13, 0x41),
            (13, 0x00),
        ] {
            let mut m = sh[2..].to_vec();
            if off == 6 {
                m[6..10].copy_from_slice(&[0, 0, 0, 0]);
            } else {
                m[off] = val;
            }
            let mut peer = PeerHandshake::new("Pixel", 0x3f, DeviceKind::Android, code()).unwrap();
            peer.client_hello_frame().unwrap();
            let r = peer.on_server_hello(&m, &mut FixedRng::from_hex32(PEER_SCALAR));
            if off == 7 || off == 8 || off == 9 {
                // session_id bytes changed but still non-zero: valid hello, handshake proceeds.
                continue;
            }
            assert!(r.is_err(), "off {off}");
        }
    }

    #[test]
    fn frame_decoder_bounds() {
        let mut d = FrameDecoder::new();
        d.push(&[0x00]).unwrap();
        assert_eq!(d.next_frame().unwrap(), None);
        d.push(&[0x00]).unwrap();
        assert_eq!(d.next_frame(), Err(Error::BadLength)); // zero-length frame
        let mut d = FrameDecoder::new();
        d.push(&[0x10, 0x01]).unwrap(); // 4097
        assert_eq!(d.next_frame(), Err(Error::BadLength));
        let mut d = FrameDecoder::new();
        d.push(&[0x10, 0x00]).unwrap(); // 4096 ok but incomplete
        assert_eq!(d.next_frame().unwrap(), None);
        d.push(&vec![7u8; 4096]).unwrap();
        assert_eq!(d.next_frame().unwrap().unwrap().len(), 4096);
        assert_eq!(d.buffered(), 0);
        assert!(FrameDecoder::new()
            .push(&vec![0u8; FrameDecoder::MAX_BUFFERED + 1])
            .is_err());
        assert!(encode_frame(&[]).is_err());
        assert!(encode_frame(&vec![0u8; 4097]).is_err());
        // Two frames back to back.
        let mut d = FrameDecoder::new();
        d.push(&[0, 1, 0xaa, 0, 2, 0xbb, 0xcc]).unwrap();
        assert_eq!(d.next_frame().unwrap().unwrap(), vec![0xaa]);
        assert_eq!(d.next_frame().unwrap().unwrap(), vec![0xbb, 0xcc]);
        assert_eq!(d.next_frame().unwrap(), None);
    }

    #[test]
    fn pairing_code_parse_and_generate() {
        assert!(PairingCode::parse("12345").is_err());
        assert!(PairingCode::parse("1234567").is_err());
        assert!(PairingCode::parse("12a456").is_err());
        assert!(PairingCode::parse("١٢٣٤٥٦").is_err());
        assert_eq!(
            PairingCode::parse("000042").unwrap().to_display_string(),
            "000042"
        );
        assert_eq!(format!("{:?}", code()), "PairingCode(******)");
        let mut rng = rand_core::OsRng;
        for _ in 0..100 {
            let c = PairingCode::generate(&mut rng);
            assert!(c.digits().iter().all(u8::is_ascii_digit));
        }
    }
}
