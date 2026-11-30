//! Secure envelope (SPEC §6): 20-byte header used verbatim as AAD, ChaCha20-Poly1305 with the
//! nonce `stream || dir || peer_id || 0x00 || be64(seq)`, per-(session, dir, stream) seq
//! counters, the exact-next TCP rule and the W = 256 UDP sliding replay window.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use chacha20poly1305::aead::{Aead, KeyInit, Payload};
use chacha20poly1305::{ChaCha20Poly1305, Key, Nonce};

use crate::error::{Error, Result};
use crate::handshake::{valid_peer_id, Established, TrafficKeys};
use crate::limits::{
    CTRL_PLAINTEXT_MAX, ENVELOPE_OVERHEAD, ENVELOPE_VERSION, MAGIC, REPLAY_WINDOW,
    SECURE_HEADER_LEN, SEQ_LIMIT, TAG_LEN, TCP_FRAME_MAX, UDP_MAX_DATAGRAM,
};
use crate::wire::{Reader, Writer};

/// Envelope stream byte (SPEC §6.1).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum StreamId {
    /// TCP 5010 control.
    Ctrl = 0x01,
    /// UDP 5011 audio + parity + subscribe.
    Audio = 0x02,
    /// UDP 5012 clock.
    Clock = 0x03,
}

impl StreamId {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            0x01 => Some(Self::Ctrl),
            0x02 => Some(Self::Audio),
            0x03 => Some(Self::Clock),
            _ => None,
        }
    }
    fn index(self) -> usize {
        match self {
            Self::Ctrl => 0,
            Self::Audio => 1,
            Self::Clock => 2,
        }
    }
}

/// Direction byte in the nonce.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum Direction {
    HostToPeer = 0x00,
    PeerToHost = 0x01,
}

/// Which side of the session this endpoint is.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Side {
    Host,
    Peer,
}

impl Side {
    fn tx_dir(self) -> Direction {
        match self {
            Side::Host => Direction::HostToPeer,
            Side::Peer => Direction::PeerToHost,
        }
    }
    fn rx_dir(self) -> Direction {
        match self {
            Side::Host => Direction::PeerToHost,
            Side::Peer => Direction::HostToPeer,
        }
    }
}

/// The 20-byte secure header (SPEC §6.1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SecureHeader {
    pub stream: StreamId,
    pub msg_type: u8,
    pub peer_id: u8,
    pub session_id: u32,
    pub seq: u64,
}

impl SecureHeader {
    pub fn encode(&self) -> [u8; SECURE_HEADER_LEN] {
        let mut w = Writer::with_capacity(SECURE_HEADER_LEN);
        w.u32(MAGIC)
            .u8(ENVELOPE_VERSION)
            .u8(self.stream as u8)
            .u8(self.msg_type)
            .u8(self.peer_id)
            .u32(self.session_id)
            .u64(self.seq);
        let v = w.into_vec();
        let mut out = [0u8; SECURE_HEADER_LEN];
        out.copy_from_slice(&v);
        out
    }

    /// Parses and validates magic, version, stream and peer_id range. Does not authenticate.
    pub fn parse(buf: &[u8]) -> Result<Self> {
        let mut r = Reader::new(buf);
        if r.u32()? != MAGIC {
            return Err(Error::BadMagic);
        }
        let v = r.u8()?;
        if v != ENVELOPE_VERSION {
            return Err(Error::BadVersion(v));
        }
        let stream = StreamId::from_u8(r.u8()?).ok_or(Error::BadField("stream"))?;
        let msg_type = r.u8()?;
        let peer_id = r.u8()?;
        if !valid_peer_id(peer_id) {
            return Err(Error::BadField("peer_id"));
        }
        let session_id = r.u32()?;
        let seq = r.u64()?;
        if seq >= SEQ_LIMIT {
            return Err(Error::BadField("seq"));
        }
        Ok(Self {
            stream,
            msg_type,
            peer_id,
            session_id,
            seq,
        })
    }
}

/// `nonce = stream u8 || dir u8 || peer_id u8 || 0x00 || seq u64` (SPEC §6.2).
pub fn nonce(stream: StreamId, dir: Direction, peer_id: u8, seq: u64) -> [u8; 12] {
    let mut n = [0u8; 12];
    n[0] = stream as u8;
    n[1] = dir as u8;
    n[2] = peer_id;
    n[3] = 0;
    n[4..].copy_from_slice(&seq.to_be_bytes());
    n
}

/// Seals `plaintext` under `key` → `header || ciphertext || tag`.
pub fn seal(
    key: &[u8; 32],
    dir: Direction,
    hdr: &SecureHeader,
    plaintext: &[u8],
) -> Result<Vec<u8>> {
    if hdr.seq >= SEQ_LIMIT {
        return Err(Error::SeqExhausted);
    }
    let aad = hdr.encode();
    let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
    let n = nonce(hdr.stream, dir, hdr.peer_id, hdr.seq);
    let ct = cipher
        .encrypt(
            Nonce::from_slice(&n),
            Payload {
                msg: plaintext,
                aad: &aad,
            },
        )
        .map_err(|_| Error::Internal("aead encrypt"))?;
    let mut out = Vec::with_capacity(SECURE_HEADER_LEN + ct.len());
    out.extend_from_slice(&aad);
    out.extend_from_slice(&ct);
    Ok(out)
}

/// Opens an envelope under `key` (no replay logic). Returns the header and plaintext.
pub fn open(key: &[u8; 32], dir: Direction, env: &[u8]) -> Result<(SecureHeader, Vec<u8>)> {
    if env.len() < ENVELOPE_OVERHEAD {
        return Err(Error::Truncated);
    }
    let hdr = SecureHeader::parse(env)?;
    let (aad, body) = env.split_at(SECURE_HEADER_LEN);
    let cipher = ChaCha20Poly1305::new(Key::from_slice(key));
    let n = nonce(hdr.stream, dir, hdr.peer_id, hdr.seq);
    let pt = cipher
        .decrypt(Nonce::from_slice(&n), Payload { msg: body, aad })
        .map_err(|_| Error::BadTag)?;
    Ok((hdr, pt))
}

/// UDP sliding replay window, W = 256 (SPEC §6.3).
#[derive(Debug, Clone, Default)]
pub struct ReplayWindow {
    /// Highest authenticated seq, if any.
    highest: Option<u64>,
    /// Bit `i` set ⇔ `highest - i` was accepted (i in 0..256).
    bits: [u64; 4],
}

impl ReplayWindow {
    pub fn new() -> Self {
        Self::default()
    }

    /// Would `seq` be accepted? Does not modify state.
    pub fn check(&self, seq: u64) -> bool {
        let Some(h) = self.highest else {
            return true;
        };
        if seq > h {
            return true;
        }
        let d = h - seq;
        if d >= REPLAY_WINDOW {
            return false;
        }
        !self.bit(d as usize)
    }

    /// Checks and, if accepted, records `seq`. Call only after the tag verified.
    pub fn accept(&mut self, seq: u64) -> bool {
        if !self.check(seq) {
            return false;
        }
        match self.highest {
            None => {
                self.bits = [0; 4];
                self.highest = Some(seq);
                self.set_bit(0);
            }
            Some(h) if seq > h => {
                self.shift((seq - h).min(REPLAY_WINDOW) as usize);
                self.highest = Some(seq);
                self.set_bit(0);
            }
            Some(h) => self.set_bit((h - seq) as usize),
        }
        true
    }

    /// Highest accepted seq.
    pub fn highest(&self) -> Option<u64> {
        self.highest
    }

    fn bit(&self, i: usize) -> bool {
        self.bits
            .get(i / 64)
            .is_some_and(|w| (w >> (i % 64)) & 1 == 1)
    }

    fn set_bit(&mut self, i: usize) {
        if let Some(w) = self.bits.get_mut(i / 64) {
            *w |= 1u64 << (i % 64);
        }
    }

    /// Shift towards older positions by `n` (bit i moves to i + n).
    fn shift(&mut self, n: usize) {
        if n >= 256 {
            self.bits = [0; 4];
            return;
        }
        let words = n / 64;
        let bits = n % 64;
        let old = self.bits;
        let mut new = [0u64; 4];
        for (i, slot) in new.iter_mut().enumerate() {
            let Some(src) = i.checked_sub(words) else {
                continue;
            };
            let lo = old.get(src).copied().unwrap_or(0);
            let mut v = if bits == 0 { lo } else { lo << bits };
            if bits != 0 {
                if let Some(prev) = src.checked_sub(1).and_then(|p| old.get(p)) {
                    v |= prev >> (64 - bits);
                }
            }
            *slot = v;
        }
        self.bits = new;
    }
}

/// Minimum plaintext size per received `(stream, msg_type)` for the given receiving side, or
/// `None` if that type must never arrive at that side (dropped before decryption, SPEC §6.4).
pub fn min_plaintext(side: Side, stream: StreamId, msg_type: u8) -> Option<usize> {
    use crate::audio::{MSG_AUDIO_DATA, MSG_AUDIO_PARITY, MSG_AUDIO_SUBSCRIBE};
    use crate::clock::{MSG_CLOCK_REQ, MSG_CLOCK_RESP};
    match (side, stream, msg_type) {
        (_, StreamId::Ctrl, _) => Some(0),
        (Side::Peer, StreamId::Audio, MSG_AUDIO_DATA) => Some(crate::limits::AUDIO_HEADER_LEN),
        (Side::Peer, StreamId::Audio, MSG_AUDIO_PARITY) => {
            Some(crate::limits::PARITY_HEADER_LEN + crate::limits::FEC_REGION_HEADER)
        }
        (Side::Host, StreamId::Audio, MSG_AUDIO_SUBSCRIBE) => {
            Some(crate::audio::AudioSubscribe::LEN)
        }
        (Side::Host, StreamId::Clock, MSG_CLOCK_REQ) => Some(crate::clock::ClockReq::LEN),
        (Side::Peer, StreamId::Clock, MSG_CLOCK_RESP) => Some(crate::clock::ClockResp::LEN),
        _ => None,
    }
}

/// Peeks at the unauthenticated header of a received datagram so a host can find the peer
/// (by `peer_id`) before calling [`SecureChannel::open`]. Applies the size rules of §3/§6.4.
pub fn peek_datagram(side: Side, expected: StreamId, datagram: &[u8]) -> Result<SecureHeader> {
    if datagram.len() > UDP_MAX_DATAGRAM {
        return Err(Error::Oversized);
    }
    let hdr = SecureHeader::parse(datagram)?;
    if hdr.stream != expected {
        return Err(Error::BadField("stream"));
    }
    let min = min_plaintext(side, hdr.stream, hdr.msg_type).ok_or(Error::BadType(hdr.msg_type))?;
    if datagram.len() < ENVELOPE_OVERHEAD + min {
        return Err(Error::Truncated);
    }
    Ok(hdr)
}

/// Counters a channel maintains (feed TELEMETRY `auth_fail`).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct ChannelStats {
    pub auth_fail: u32,
    pub replay: u32,
}

/// An authenticated, decrypted envelope.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Opened {
    pub msg_type: u8,
    pub seq: u64,
    pub plaintext: Vec<u8>,
}

/// Per-peer-session crypto state on either side: keys, tx seq counters for the three streams,
/// the exact-next TCP rx seq and two UDP replay windows.
pub struct SecureChannel {
    side: Side,
    session_id: u32,
    peer_id: u8,
    tx_cipher: ChaCha20Poly1305,
    rx_cipher: ChaCha20Poly1305,
    tx_seq: [u64; 3],
    rx_ctrl_next: u64,
    rx_audio: ReplayWindow,
    rx_clock: ReplayWindow,
    stats: ChannelStats,
}

impl core::fmt::Debug for SecureChannel {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("SecureChannel")
            .field("side", &self.side)
            .field("peer_id", &self.peer_id)
            .field("tx_seq", &self.tx_seq)
            .field("stats", &self.stats)
            .finish_non_exhaustive()
    }
}

impl SecureChannel {
    pub fn new(side: Side, session_id: u32, peer_id: u8, keys: &TrafficKeys) -> Result<Self> {
        if session_id == 0 || !valid_peer_id(peer_id) {
            return Err(Error::InvalidArg("session_id/peer_id"));
        }
        let (tx_key, rx_key) = match side {
            Side::Host => (&keys.k_h2p, &keys.k_p2h),
            Side::Peer => (&keys.k_p2h, &keys.k_h2p),
        };
        Ok(Self {
            side,
            session_id,
            peer_id,
            tx_cipher: ChaCha20Poly1305::new(Key::from_slice(tx_key)),
            rx_cipher: ChaCha20Poly1305::new(Key::from_slice(rx_key)),
            tx_seq: [0; 3],
            rx_ctrl_next: 0,
            rx_audio: ReplayWindow::new(),
            rx_clock: ReplayWindow::new(),
            stats: ChannelStats::default(),
        })
    }

    pub fn from_established(side: Side, est: &Established) -> Result<Self> {
        Self::new(side, est.session_id, est.peer_id, &est.keys)
    }

    pub fn peer_id(&self) -> u8 {
        self.peer_id
    }
    pub fn session_id(&self) -> u32 {
        self.session_id
    }
    pub fn stats(&self) -> ChannelStats {
        self.stats
    }
    /// Next tx seq for a stream (diagnostics/tests).
    pub fn next_tx_seq(&self, stream: StreamId) -> u64 {
        self.tx_seq.get(stream.index()).copied().unwrap_or(0)
    }

    /// Seals one envelope with the next seq for `stream`. Enforces §6.4 / §3 size limits.
    pub fn seal(&mut self, stream: StreamId, msg_type: u8, plaintext: &[u8]) -> Result<Vec<u8>> {
        let total = ENVELOPE_OVERHEAD + plaintext.len();
        match stream {
            StreamId::Ctrl if plaintext.len() > CTRL_PLAINTEXT_MAX => return Err(Error::Oversized),
            StreamId::Audio | StreamId::Clock if total > UDP_MAX_DATAGRAM => {
                return Err(Error::Oversized)
            }
            _ => {}
        }
        let slot = self
            .tx_seq
            .get_mut(stream.index())
            .ok_or(Error::Internal("stream index"))?;
        let seq = *slot;
        if seq >= SEQ_LIMIT {
            return Err(Error::SeqExhausted);
        }
        let hdr = SecureHeader {
            stream,
            msg_type,
            peer_id: self.peer_id,
            session_id: self.session_id,
            seq,
        };
        let aad = hdr.encode();
        let n = nonce(stream, self.side.tx_dir(), self.peer_id, seq);
        let ct = self
            .tx_cipher
            .encrypt(
                Nonce::from_slice(&n),
                Payload {
                    msg: plaintext,
                    aad: &aad,
                },
            )
            .map_err(|_| Error::Internal("aead encrypt"))?;
        *slot = seq + 1;
        let mut out = Vec::with_capacity(total);
        out.extend_from_slice(&aad);
        out.extend_from_slice(&ct);
        debug_assert_eq!(out.len(), total);
        Ok(out)
    }

    /// Seals a control message and returns the complete TCP frame (`len u16 || envelope`).
    pub fn seal_ctrl_frame(&mut self, msg_type: u8, plaintext: &[u8]) -> Result<Vec<u8>> {
        let env = self.seal(StreamId::Ctrl, msg_type, plaintext)?;
        crate::handshake::encode_frame(&env)
    }

    /// Validates, decrypts and replay-checks one envelope received on `expected` stream.
    ///
    /// Errors: `BadTag` (count `auth_fail`, drop), `Replay` (drop; on TCP close the
    /// connection), anything else (drop before decryption). On TCP every error is fatal.
    pub fn open(&mut self, expected: StreamId, env: &[u8]) -> Result<Opened> {
        match expected {
            StreamId::Ctrl if env.len() > TCP_FRAME_MAX => return Err(Error::Oversized),
            StreamId::Audio | StreamId::Clock if env.len() > UDP_MAX_DATAGRAM => {
                return Err(Error::Oversized)
            }
            _ => {}
        }
        let hdr = SecureHeader::parse(env)?;
        if hdr.stream != expected {
            return Err(Error::BadField("stream"));
        }
        if hdr.session_id != self.session_id {
            return Err(Error::BadField("session_id"));
        }
        if hdr.peer_id != self.peer_id {
            return Err(Error::BadField("peer_id"));
        }
        let min =
            min_plaintext(self.side, expected, hdr.msg_type).ok_or(Error::BadType(hdr.msg_type))?;
        if env.len() < ENVELOPE_OVERHEAD + min {
            return Err(Error::Truncated);
        }
        let (aad, body) = env.split_at(SECURE_HEADER_LEN);
        let n = nonce(expected, self.side.rx_dir(), self.peer_id, hdr.seq);
        let plaintext = match self
            .rx_cipher
            .decrypt(Nonce::from_slice(&n), Payload { msg: body, aad })
        {
            Ok(p) => p,
            Err(_) => {
                self.stats.auth_fail = self.stats.auth_fail.saturating_add(1);
                return Err(Error::BadTag);
            }
        };
        let fresh = match expected {
            StreamId::Ctrl => {
                if hdr.seq == self.rx_ctrl_next {
                    self.rx_ctrl_next += 1;
                    true
                } else {
                    false
                }
            }
            StreamId::Audio => self.rx_audio.accept(hdr.seq),
            StreamId::Clock => self.rx_clock.accept(hdr.seq),
        };
        if !fresh {
            self.stats.replay = self.stats.replay.saturating_add(1);
            return Err(Error::Replay);
        }
        debug_assert!(plaintext.len() + TAG_LEN + SECURE_HEADER_LEN == env.len());
        Ok(Opened {
            msg_type: hdr.msg_type,
            seq: hdr.seq,
            plaintext,
        })
    }

    #[cfg(test)]
    pub(crate) fn force_tx_seq(&mut self, stream: StreamId, seq: u64) {
        if let Some(s) = self.tx_seq.get_mut(stream.index()) {
            *s = seq;
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn replay_window_spec_example() {
        // §6.3 example: after accepting 0..9.
        let mut w = ReplayWindow::new();
        for s in 0..10 {
            assert!(w.accept(s));
        }
        assert!(!w.accept(5), "duplicate");
        assert!(w.accept(10));
        assert!(w.accept(300));
        assert_eq!(w.highest(), Some(300));
        assert!(!w.accept(44), "too old: floor is 45");
        assert!(w.accept(45));
        assert!(!w.accept(45), "now duplicate");
        assert!(!w.accept(300), "duplicate highest");
        assert!(!w.accept(10), "far too old");
    }

    #[test]
    fn replay_window_reordering_and_shifts() {
        let mut w = ReplayWindow::new();
        assert!(w.accept(1000));
        assert!(w.accept(745)); // H - 255
        assert!(!w.accept(744));
        for s in (746..1000).rev() {
            assert!(w.accept(s));
        }
        for s in 745..=1000 {
            assert!(!w.check(s));
        }
        // Shift by 64 / 63 / 65 / 200 keeps old bits at the right place.
        for step in [63u64, 64, 65, 200] {
            let h = w.highest().unwrap();
            assert!(w.accept(h + step));
            assert!(
                !w.check(h),
                "previous highest must stay marked after shift {step}"
            );
            if step < 255 {
                assert!(w.check(h + 1) || step == 1);
            }
        }
        // Huge jump clears everything.
        let h = w.highest().unwrap();
        assert!(w.accept(h + 10_000));
        assert!(w.check(h + 10_000 - 1));
        assert!(!w.check(h));
    }

    fn keys() -> TrafficKeys {
        TrafficKeys {
            k_h2p: [1u8; 32],
            k_p2h: [2u8; 32],
        }
    }

    #[test]
    fn channel_roundtrip_and_direction_keys() {
        let mut host = SecureChannel::new(Side::Host, 0x1a2b3c4d, 3, &keys()).unwrap();
        let mut peer = SecureChannel::new(Side::Peer, 0x1a2b3c4d, 3, &keys()).unwrap();
        let env = host
            .seal(StreamId::Clock, crate::clock::MSG_CLOCK_RESP, &[9u8; 24])
            .unwrap();
        let o = peer.open(StreamId::Clock, &env).unwrap();
        assert_eq!(o.plaintext, vec![9u8; 24]);
        assert_eq!(o.seq, 0);
        // Replay of the same datagram is dropped and counted.
        assert_eq!(peer.open(StreamId::Clock, &env), Err(Error::Replay));
        assert_eq!(peer.stats().replay, 1);
        // The host cannot open its own h→p envelope (wrong msg type for host side / wrong key).
        assert!(host.open(StreamId::Clock, &env).is_err());
        // Peer → host.
        let env = peer
            .seal(StreamId::Clock, crate::clock::MSG_CLOCK_REQ, &[7u8; 8])
            .unwrap();
        assert_eq!(
            host.open(StreamId::Clock, &env).unwrap().plaintext,
            vec![7u8; 8]
        );
        // Wrong stream for the socket.
        let env = peer
            .seal(StreamId::Clock, crate::clock::MSG_CLOCK_REQ, &[7u8; 8])
            .unwrap();
        assert_eq!(
            host.open(StreamId::Audio, &env),
            Err(Error::BadField("stream"))
        );
    }

    #[test]
    fn channel_rejects_hostile_envelopes() {
        let mut host = SecureChannel::new(Side::Host, 0x1a2b3c4d, 3, &keys()).unwrap();
        let mut peer = SecureChannel::new(Side::Peer, 0x1a2b3c4d, 3, &keys()).unwrap();
        let env = host
            .seal(StreamId::Clock, crate::clock::MSG_CLOCK_RESP, &[0u8; 24])
            .unwrap();
        // Zero-length, every truncation, oversized.
        assert!(peer.open(StreamId::Clock, &[]).is_err());
        for n in 0..env.len() {
            assert!(
                peer.open(StreamId::Clock, &env[..n]).is_err(),
                "truncated {n}"
            );
        }
        assert_eq!(
            peer.open(StreamId::Clock, &vec![0u8; 1473]),
            Err(Error::Oversized)
        );
        // Bad version / magic / session / peer id / msg type.
        for (off, val) in [
            (4usize, 2u8),
            (0, 0),
            (8, 0xff),
            (7, 4),
            (7, 0),
            (7, 7),
            (6, 0x01),
            (5, 9),
        ] {
            let mut m = env.clone();
            m[off] = val;
            assert!(peer.open(StreamId::Clock, &m).is_err(), "off {off}");
        }
        // Bad tag is counted.
        let mut m = env.clone();
        let last = m.len() - 1;
        m[last] ^= 0x80;
        assert_eq!(peer.open(StreamId::Clock, &m), Err(Error::BadTag));
        assert_eq!(peer.stats().auth_fail, 1);
        // The genuine one still opens afterwards (replay state untouched by failures).
        assert!(peer.open(StreamId::Clock, &env).is_ok());
    }

    #[test]
    fn tcp_requires_exact_next_seq() {
        let mut host = SecureChannel::new(Side::Host, 5, 1, &keys()).unwrap();
        let mut peer = SecureChannel::new(Side::Peer, 5, 1, &keys()).unwrap();
        let e0 = host.seal(StreamId::Ctrl, 0x40, &[0u8; 8]).unwrap();
        let e1 = host.seal(StreamId::Ctrl, 0x40, &[1u8; 8]).unwrap();
        assert_eq!(peer.open(StreamId::Ctrl, &e1), Err(Error::Replay)); // skipped seq 0
        assert!(peer.open(StreamId::Ctrl, &e0).is_ok());
        assert!(peer.open(StreamId::Ctrl, &e1).is_ok());
        assert_eq!(peer.open(StreamId::Ctrl, &e1), Err(Error::Replay));
        // Oversized control plaintext.
        assert_eq!(
            host.seal(StreamId::Ctrl, 0x40, &vec![0u8; 4061]),
            Err(Error::Oversized)
        );
        assert!(host.seal(StreamId::Ctrl, 0x40, &vec![0u8; 4060]).is_ok());
        // Oversized UDP.
        assert_eq!(
            host.seal(
                StreamId::Audio,
                crate::audio::MSG_AUDIO_DATA,
                &vec![0u8; 1437]
            ),
            Err(Error::Oversized)
        );
    }

    #[test]
    fn seq_exhaustion_closes() {
        let mut host = SecureChannel::new(Side::Host, 5, 1, &keys()).unwrap();
        host.force_tx_seq(StreamId::Audio, SEQ_LIMIT - 1);
        assert!(host.seal(StreamId::Audio, 1, &[0u8; 32]).is_ok());
        assert_eq!(
            host.seal(StreamId::Audio, 1, &[0u8; 32]),
            Err(Error::SeqExhausted)
        );
        let hdr = SecureHeader {
            stream: StreamId::Audio,
            msg_type: 1,
            peer_id: 1,
            session_id: 5,
            seq: SEQ_LIMIT,
        };
        assert_eq!(
            seal(&[0u8; 32], Direction::HostToPeer, &hdr, &[]),
            Err(Error::SeqExhausted)
        );
    }

    #[test]
    fn peek_enforces_sizes() {
        let mut host = SecureChannel::new(Side::Host, 5, 2, &keys()).unwrap();
        let env = host
            .seal(StreamId::Audio, crate::audio::MSG_AUDIO_DATA, &[0u8; 32])
            .unwrap();
        assert!(peek_datagram(Side::Peer, StreamId::Audio, &env).is_ok());
        assert!(peek_datagram(Side::Host, StreamId::Audio, &env).is_err()); // data never arrives at host
        let env = host
            .seal(StreamId::Audio, crate::audio::MSG_AUDIO_DATA, &[0u8; 31])
            .unwrap();
        assert_eq!(
            peek_datagram(Side::Peer, StreamId::Audio, &env),
            Err(Error::Truncated)
        );
    }
}
