//! A loopback test PEER built only from soundshare-core's peer-side API (`PeerHandshake`,
//! `SecureChannel` as `Side::Peer`, `ControlMsg`, `ClockClient`, the audio codecs). It talks
//! to the Linux host over real sockets, so every exchange is wire-parity evidence.
#![allow(dead_code)]

use std::io::{Read, Write};
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{channel, Receiver};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use rand_core::OsRng;
use soundshare_core::audio::{AudioSubscribe, MSG_AUDIO_SUBSCRIBE};
use soundshare_core::control::{ControlMsg, SessionConfig};
use soundshare_core::envelope::{Direction, Opened, SecureChannel, Side, StreamId};
use soundshare_core::error::AuthFailReason;
use soundshare_core::handshake::{
    caps, encode_frame, parse_auth_fail, ClientAuth, DeviceKind, Established, FrameDecoder,
    PairingCode, PeerFailure, PeerHandshake, ServerHello, MSG_AUTH_FAIL,
};
use soundshare_linux::host::{Host, HostConfig, Ports};

pub const CODE: &str = "123456";
pub const LOCALHOST: Ipv4Addr = Ipv4Addr::LOCALHOST;

/// A host on loopback with ephemeral ports, a fixed test code and the test-only loopback
/// allowance (core's policy sees 127.0.0.1 as 10.0.0.1).
pub fn start_host(session: SessionConfig) -> Host {
    let mut cfg = HostConfig::new("Desk", session);
    cfg.bind_ip = LOCALHOST;
    cfg.ports = Ports::EPHEMERAL;
    cfg.advertised_ip = Ipv4Addr::new(192, 168, 1, 20);
    cfg.allow_loopback = true;
    cfg.fixed_code = Some(PairingCode::parse(CODE).unwrap());
    cfg.fixed_session_id = Some(0x1a2b_3c4d);
    Host::start(cfg).expect("host starts")
}

pub fn now_us() -> u64 {
    soundshare_linux::sys::mono_us()
}

/// Reads one TCP 5010 frame body (blocking, with timeout).
pub fn read_frame(s: &mut TcpStream, dec: &mut FrameDecoder, timeout: Duration) -> Option<Vec<u8>> {
    let end = Instant::now() + timeout;
    let mut buf = [0u8; 4096];
    loop {
        if let Ok(Some(f)) = dec.next_frame() {
            return Some(f);
        }
        let left = end.checked_duration_since(Instant::now())?;
        s.set_read_timeout(Some(left.max(Duration::from_millis(1))))
            .ok()?;
        match s.read(&mut buf) {
            Ok(0) => return None,
            Ok(n) => dec.push(&buf[..n]).ok()?,
            Err(e)
                if matches!(
                    e.kind(),
                    std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
                ) => {}
            Err(_) => return None,
        }
    }
}

/// Outcome of a failed handshake.
#[derive(Debug, PartialEq, Eq)]
pub enum HsFail {
    AuthFail(AuthFailReason),
    Closed,
    BadServerConfirm,
}

/// Full peer-side SPAKE2 handshake (SPEC §5.3) with core's `PeerHandshake`.
pub fn handshake(
    ctrl: u16,
    code: &str,
    name: &str,
) -> Result<(TcpStream, Established, FrameDecoder), HsFail> {
    handshake_at(LOCALHOST, ctrl, code, name)
}

/// [`handshake`] against a host at `ip` (end-to-end runs on the LAN IP).
pub fn handshake_at(
    ip: Ipv4Addr,
    ctrl: u16,
    code: &str,
    name: &str,
) -> Result<(TcpStream, Established, FrameDecoder), HsFail> {
    handshake_caps(ip, ctrl, code, name, PEER_CAPS)
}

/// Capabilities the test peers announce by default.
pub const PEER_CAPS: u16 =
    caps::PCM16 | caps::PCM24 | caps::FLAC16 | caps::FLAC24 | caps::AAUDIO_TIMESTAMP;

/// [`handshake_at`] with explicit capabilities (e.g. MIC_CALIBRATOR).
pub fn handshake_caps(
    ip: Ipv4Addr,
    ctrl: u16,
    code: &str,
    name: &str,
    peer_caps: u16,
) -> Result<(TcpStream, Established, FrameDecoder), HsFail> {
    let mut s = TcpStream::connect(SocketAddrV4::new(ip, ctrl)).map_err(|_| HsFail::Closed)?;
    s.set_nodelay(true).ok();
    let mut hs = PeerHandshake::new(
        name,
        peer_caps,
        DeviceKind::Android,
        PairingCode::parse(code).unwrap(),
    )
    .unwrap();
    s.write_all(&hs.client_hello_frame().unwrap())
        .map_err(|_| HsFail::Closed)?;
    let mut dec = FrameDecoder::new();
    let sh = read_frame(&mut s, &mut dec, Duration::from_secs(6)).ok_or(HsFail::Closed)?;
    let ca = hs.on_server_hello(&sh, &mut OsRng).map_err(map_fail)?;
    s.write_all(&ca).map_err(|_| HsFail::Closed)?;
    let sa = read_frame(&mut s, &mut dec, Duration::from_secs(6)).ok_or(HsFail::Closed)?;
    let est = hs.on_server_auth(&sa).map_err(map_fail)?;
    Ok((s, est, dec))
}

fn map_fail(f: PeerFailure) -> HsFail {
    match f {
        PeerFailure::HostRejected(r) => HsFail::AuthFail(r),
        PeerFailure::SendAndClose(r) => HsFail::AuthFail(r),
        PeerFailure::CloseSilently => HsFail::BadServerConfirm,
    }
}

/// A reflected `msg_b`: CLIENT_AUTH carries the host's own SPAKE2 message (SPEC §18).
pub fn reflected_msg_b(ctrl: u16) -> Option<AuthFailReason> {
    let mut s = TcpStream::connect(SocketAddrV4::new(LOCALHOST, ctrl)).ok()?;
    let mut hs = PeerHandshake::new(
        "Evil",
        caps::PCM16,
        DeviceKind::Android,
        PairingCode::parse(CODE).unwrap(),
    )
    .unwrap();
    s.write_all(&hs.client_hello_frame().unwrap()).ok()?;
    let mut dec = FrameDecoder::new();
    let sh = read_frame(&mut s, &mut dec, Duration::from_secs(6))?;
    let hello = ServerHello::parse(&sh).ok()?;
    let auth = ClientAuth {
        msg_a: hello.msg_b,
        client_confirm: [0u8; 32],
    };
    s.write_all(&encode_frame(&auth.encode()).unwrap()).ok()?;
    let body = read_frame(&mut s, &mut dec, Duration::from_secs(6))?;
    (body.first() == Some(&MSG_AUTH_FAIL))
        .then(|| parse_auth_fail(&body).ok())
        .flatten()
}

/// An authenticated test peer with a control reader thread, 1 s KEEPALIVE + AUDIO_SUBSCRIBE
/// and an audio receiver thread.
pub struct TestPeer {
    pub peer_id: u8,
    pub session_id: u32,
    pub chan: Arc<Mutex<SecureChannel>>,
    tcp: Arc<Mutex<TcpStream>>,
    pub ctrl: Receiver<(Instant, ControlMsg)>,
    /// Control messages received but not yet consumed by `expect`, in arrival order. The spec
    /// allows several h→p messages in either order (e.g. STREAM_START in the §7 join sequence
    /// vs a ROLE_ASSIGN answering ROLE_REQUEST), so `expect` must never discard what it skips.
    backlog: Mutex<std::collections::VecDeque<(Instant, ControlMsg)>>,
    pub closed: Arc<AtomicBool>,
    pub audio: UdpSocket,
    pub audio_in: Arc<Mutex<Vec<(Instant, Opened)>>>,
    pub audio_raw: Arc<Mutex<Vec<Vec<u8>>>>,
    pub subscribe: Arc<AtomicBool>,
    stop: Arc<AtomicBool>,
    ports: Ports,
    ip: Ipv4Addr,
}

impl TestPeer {
    pub fn connect(ports: Ports, name: &str) -> TestPeer {
        Self::connect_at(LOCALHOST, ports, CODE, name)
    }

    /// Authenticated loopback peer announcing `peer_caps`.
    pub fn connect_caps(ports: Ports, name: &str, peer_caps: u16) -> TestPeer {
        let (s, est, dec) =
            handshake_caps(LOCALHOST, ports.ctrl, CODE, name, peer_caps).expect("handshake");
        Self::from_session_at(LOCALHOST, ports, s, est, dec)
    }

    /// Authenticated peer against a host at `ip` with `code`.
    pub fn connect_at(ip: Ipv4Addr, ports: Ports, code: &str, name: &str) -> TestPeer {
        let (s, est, dec) = handshake_at(ip, ports.ctrl, code, name).expect("handshake");
        Self::from_session_at(ip, ports, s, est, dec)
    }

    pub fn from_session(
        ports: Ports,
        s: TcpStream,
        est: Established,
        dec: FrameDecoder,
    ) -> TestPeer {
        Self::from_session_at(LOCALHOST, ports, s, est, dec)
    }

    pub fn from_session_at(
        ip: Ipv4Addr,
        ports: Ports,
        s: TcpStream,
        est: Established,
        mut dec: FrameDecoder,
    ) -> TestPeer {
        let chan = Arc::new(Mutex::new(
            SecureChannel::from_established(Side::Peer, &est).unwrap(),
        ));
        let closed = Arc::new(AtomicBool::new(false));
        let stop = Arc::new(AtomicBool::new(false));
        let (tx, rx) = channel();
        {
            let mut r = s.try_clone().unwrap();
            let chan = chan.clone();
            let closed = closed.clone();
            std::thread::spawn(move || {
                while let Some(body) = read_frame(&mut r, &mut dec, Duration::from_secs(30)) {
                    let Ok(o) = chan.lock().unwrap().open(StreamId::Ctrl, &body) else {
                        break;
                    };
                    match ControlMsg::parse(Direction::HostToPeer, o.msg_type, &o.plaintext) {
                        Ok(Some(m)) => {
                            if tx.send((Instant::now(), m)).is_err() {
                                break;
                            }
                        }
                        Ok(None) => {}
                        Err(_) => break,
                    }
                }
                closed.store(true, Ordering::SeqCst);
            });
        }
        let audio = UdpSocket::bind(SocketAddrV4::new(ip, 0)).unwrap();
        audio
            .set_read_timeout(Some(Duration::from_millis(100)))
            .unwrap();
        let audio_in = Arc::new(Mutex::new(Vec::new()));
        let audio_raw = Arc::new(Mutex::new(Vec::new()));
        {
            let a = audio.try_clone().unwrap();
            let chan = chan.clone();
            let ai = audio_in.clone();
            let ar = audio_raw.clone();
            let stop = stop.clone();
            std::thread::spawn(move || {
                let mut buf = [0u8; 1500];
                while !stop.load(Ordering::SeqCst) {
                    if let Ok((n, _)) = a.recv_from(&mut buf) {
                        ar.lock().unwrap().push(buf[..n].to_vec());
                        if let Ok(o) = chan.lock().unwrap().open(StreamId::Audio, &buf[..n]) {
                            ai.lock().unwrap().push((Instant::now(), o));
                        }
                    }
                }
            });
        }
        let subscribe = Arc::new(AtomicBool::new(false));
        let peer = TestPeer {
            peer_id: est.peer_id,
            session_id: est.session_id,
            chan,
            tcp: Arc::new(Mutex::new(s)),
            ctrl: rx,
            backlog: Mutex::new(std::collections::VecDeque::new()),
            closed,
            audio,
            audio_in,
            audio_raw,
            subscribe,
            stop,
            ports,
            ip,
        };
        peer.spawn_keepalive();
        // The host writes SERVER_AUTH before it inserts the peer into its table (§7 sends
        // SESSION_CONFIG only after registration). Returning before that lets a test call a
        // host API (assign_role, kick, start_calibration) on a not-yet-registered peer. So every
        // constructor waits for SESSION_CONFIG, which proves registration, without consuming it.
        assert!(
            peer.wait_for(
                |m| matches!(m, ControlMsg::SessionConfig(_)),
                Duration::from_secs(5)
            ),
            "peer {} not registered by the host (no SESSION_CONFIG)",
            peer.peer_id
        );
        peer
    }

    /// Waits until a control message matching `pred` has been received, WITHOUT consuming it
    /// (it stays in the backlog for a later `expect`).
    pub fn wait_for<F: Fn(&ControlMsg) -> bool>(&self, pred: F, timeout: Duration) -> bool {
        let mut backlog = self.backlog.lock().unwrap();
        if backlog.iter().any(|(_, m)| pred(m)) {
            return true;
        }
        let end = Instant::now() + timeout;
        loop {
            let Some(left) = end.checked_duration_since(Instant::now()) else {
                return false;
            };
            match self.ctrl.recv_timeout(left) {
                Ok(item) => {
                    let hit = pred(&item.1);
                    backlog.push_back(item);
                    if hit {
                        return true;
                    }
                }
                Err(_) => return false,
            }
        }
    }

    fn spawn_keepalive(&self) {
        let tcp = self.tcp.clone();
        let chan = self.chan.clone();
        let stop = self.stop.clone();
        let sub = self.subscribe.clone();
        let audio = self.audio.try_clone().unwrap();
        let dst = SocketAddrV4::new(self.ip, self.ports.audio);
        std::thread::spawn(move || {
            while !stop.load(Ordering::SeqCst) {
                let ka = ControlMsg::Keepalive { mono_us: now_us() };
                {
                    // Seal and write under the channel lock: TCP seq must arrive in order.
                    let mut ch = chan.lock().unwrap();
                    if let Ok(f) = ch.seal_ctrl_frame(ka.msg_type(), &ka.encode().unwrap()) {
                        if tcp.lock().unwrap().write_all(&f).is_err() {
                            break;
                        }
                    }
                }
                if sub.load(Ordering::SeqCst) {
                    let pt = AudioSubscribe {
                        stream_epoch: 0,
                        recv_buffer_ms: 150,
                    }
                    .encode();
                    let d = chan
                        .lock()
                        .unwrap()
                        .seal(StreamId::Audio, MSG_AUDIO_SUBSCRIBE, &pt)
                        .unwrap();
                    let _ = audio.send_to(&d, dst);
                }
                for _ in 0..10 {
                    if stop.load(Ordering::SeqCst) {
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(100));
                }
            }
        });
    }

    /// Starts AUDIO_SUBSCRIBE (one immediately, then every second).
    pub fn start_subscribe(&self) {
        let pt = AudioSubscribe {
            stream_epoch: 0,
            recv_buffer_ms: 150,
        }
        .encode();
        let d = self
            .chan
            .lock()
            .unwrap()
            .seal(StreamId::Audio, MSG_AUDIO_SUBSCRIBE, &pt)
            .unwrap();
        self.audio
            .send_to(&d, SocketAddrV4::new(self.ip, self.ports.audio))
            .unwrap();
        self.subscribe.store(true, Ordering::SeqCst);
    }

    pub fn send(&self, m: &ControlMsg) {
        let mut ch = self.chan.lock().unwrap();
        let f = ch
            .seal_ctrl_frame(m.msg_type(), &m.encode().unwrap())
            .unwrap();
        self.tcp.lock().unwrap().write_all(&f).unwrap();
    }

    /// Writes raw bytes on the control connection (replay tests).
    pub fn send_raw(&self, b: &[u8]) {
        let _ = self.tcp.lock().unwrap().write_all(b);
    }

    /// Returns (and consumes) the earliest received control message matching `pred`, waiting
    /// up to `timeout`. Non-matching messages stay queued, in order, for later calls.
    pub fn expect<F: Fn(&ControlMsg) -> bool>(
        &self,
        pred: F,
        timeout: Duration,
    ) -> Option<ControlMsg> {
        let mut backlog = self.backlog.lock().unwrap();
        if let Some(i) = backlog.iter().position(|(_, m)| pred(m)) {
            return backlog.remove(i).map(|(_, m)| m);
        }
        let end = Instant::now() + timeout;
        loop {
            let left = end.checked_duration_since(Instant::now())?;
            match self.ctrl.recv_timeout(left) {
                Ok((_, m)) if pred(&m) => return Some(m),
                Ok(other) => backlog.push_back(other),
                Err(_) => return None,
            }
        }
    }

    /// Every not-yet-consumed control message (the backlog first), plus everything received
    /// within `d`. Each carries its receive time.
    pub fn drain(&self, d: Duration) -> Vec<(Instant, ControlMsg)> {
        let end = Instant::now() + d;
        let mut v: Vec<(Instant, ControlMsg)> = self.backlog.lock().unwrap().drain(..).collect();
        while let Some(left) = end.checked_duration_since(Instant::now()) {
            match self.ctrl.recv_timeout(left) {
                Ok(m) => v.push(m),
                Err(_) => break,
            }
        }
        v
    }

    pub fn host_addr(&self, port: u16) -> SocketAddr {
        SocketAddr::V4(SocketAddrV4::new(self.ip, port))
    }
}

impl Drop for TestPeer {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::SeqCst);
        let _ = self.tcp.lock().unwrap().shutdown(std::net::Shutdown::Both);
    }
}

/// Waits until `f` holds (polling).
pub fn wait_until<F: FnMut() -> bool>(timeout: Duration, mut f: F) -> bool {
    let end = Instant::now() + timeout;
    while Instant::now() < end {
        if f() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    f()
}
