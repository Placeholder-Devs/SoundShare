//! Host socket shell around [`HostCore`] (SPEC §3, §5.5, §14): binds 5010-5013 on 0.0.0.0,
//! runs the accept loop (1 s-bounded polling with a running flag), one thread per connection
//! (handshake, then encrypted control), the UDP 5011/5012/5013 receivers and a 5 ms tick.

use std::io;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpListener, TcpStream, UdpSocket};
use std::os::unix::io::AsRawFd;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use rand_core::OsRng;
use soundshare_core::envelope::StreamId;
use soundshare_core::error::code::*;
use soundshare_core::error::AuthFailReason;
use soundshare_core::handshake::auth_fail_frame;
use soundshare_core::limits::{
    HANDSHAKE_TIMEOUT_US, PORT_DISCOVERY, UDP_MAX_DATAGRAM, UDP_RECV_BUF,
};

use crate::clock::{Clock, MonoClock};
use crate::conn::{configure_stream, write_frame, ConnError, FrameReader};
use crate::events::{state, Event, EventSink};
use crate::host::{HostConfig, HostCore, PeerLink};

struct SocketLink {
    tcp: Mutex<TcpStream>,
    audio: Arc<UdpSocket>,
    clock: Arc<UdpSocket>,
}

impl PeerLink for SocketLink {
    fn send_ctrl(&self, frame: &[u8]) -> bool {
        let s = self.tcp.lock().unwrap_or_else(|p| p.into_inner());
        write_frame(&s, frame).is_ok()
    }
    fn send_udp(&self, stream: StreamId, to: SocketAddrV4, d: &[u8]) -> bool {
        let sock = if stream == StreamId::Clock {
            &self.clock
        } else {
            &self.audio
        };
        sock.send_to(d, to).is_ok()
    }
    fn close(&self) {
        let s = self.tcp.lock().unwrap_or_else(|p| p.into_inner());
        let _ = s.shutdown(std::net::Shutdown::Both);
    }
}

struct HostIo {
    stop: Arc<AtomicBool>,
    threads: Vec<JoinHandle<()>>,
    ports: crate::Ports,
}

/// One `nativeCreateHost` engine.
pub struct HostEngine {
    core: Arc<HostCore>,
    sink: Arc<dyn EventSink>,
    io: Mutex<Option<HostIo>>,
}

fn bind_err(e: &io::Error) -> i32 {
    match e.kind() {
        io::ErrorKind::AddrInUse => ERR_PORT_IN_USE,
        io::ErrorKind::PermissionDenied => ERR_NO_NETWORK,
        _ => ERR_IO,
    }
}

fn is_timeout(e: &io::Error) -> bool {
    matches!(
        e.kind(),
        io::ErrorKind::WouldBlock | io::ErrorKind::TimedOut | io::ErrorKind::Interrupted
    )
}

fn spawn_guarded<F>(name: &str, sink: Arc<dyn EventSink>, f: F) -> Option<JoinHandle<()>>
where
    F: FnOnce() + Send + 'static,
{
    std::thread::Builder::new()
        .name(name.into())
        .spawn(move || {
            if std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).is_err() {
                log::error!("native host thread panicked");
                sink.emit(Event::StateChanged {
                    state: state::ERROR,
                    error: ERR_PANIC,
                });
            }
        })
        .ok()
}

fn udp_bind(port: u16, net: u64) -> Result<UdpSocket, i32> {
    let s = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, port))
        .map_err(|e| bind_err(&e))?;
    crate::sys::bind_fd_to_network(net, s.as_raw_fd()).map_err(|_| ERR_NO_NETWORK)?;
    s.set_read_timeout(Some(Duration::from_millis(200)))
        .map_err(|_| ERR_IO)?;
    Ok(s)
}

impl HostEngine {
    pub fn new(cfg: HostConfig, sink: Arc<dyn EventSink>) -> Result<Self, i32> {
        let clock: Arc<dyn Clock> = Arc::new(MonoClock);
        Ok(Self {
            core: Arc::new(HostCore::new(cfg, sink.clone(), clock)?),
            sink,
            io: Mutex::new(None),
        })
    }

    pub fn core(&self) -> &HostCore {
        &self.core
    }

    /// `nativeHostStart`: binds 5010-5013 (`ERR_PORT_IN_USE` on EADDRINUSE). While already
    /// hosting it only re-arms the capture source (§16.8 "until a new stream is started").
    pub fn start(&self, net: u64) -> i32 {
        match self.start_with_ports(net, crate::Ports::SPEC) {
            Ok(_) => OK,
            Err(e) => e,
        }
    }

    /// [`Self::start`] on an explicit port set; returns the ports actually bound. Production
    /// always passes [`crate::Ports::SPEC`]; tests pass [`crate::Ports::EPHEMERAL`].
    pub fn start_with_ports(&self, net: u64, ports: crate::Ports) -> Result<crate::Ports, i32> {
        let mut io = self.io.lock().unwrap_or_else(|p| p.into_inner());
        if let Some(cur) = io.as_ref() {
            let rc = self.core.begin_hosting();
            return if rc == OK { Ok(cur.ports) } else { Err(rc) };
        }
        let listener = TcpListener::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, ports.ctrl))
            .map_err(|e| bind_err(&e))?;
        if crate::sys::bind_fd_to_network(net, listener.as_raw_fd()).is_err()
            || listener.set_nonblocking(true).is_err()
        {
            return Err(ERR_NO_NETWORK);
        }
        let (audio, clock, disc) = match (
            udp_bind(ports.audio, net),
            udp_bind(ports.clock, net),
            udp_bind(ports.discovery, net),
        ) {
            (Ok(a), Ok(c), Ok(d)) => (Arc::new(a), Arc::new(c), d),
            (Err(e), _, _) | (_, Err(e), _) | (_, _, Err(e)) => return Err(e),
        };
        let port_of_udp = |s: &UdpSocket| s.local_addr().map(|a| a.port()).unwrap_or(0);
        let bound = crate::Ports {
            ctrl: listener.local_addr().map(|a| a.port()).unwrap_or(0),
            audio: port_of_udp(&audio),
            clock: port_of_udp(&clock),
            discovery: port_of_udp(&disc),
        };
        let stop = Arc::new(AtomicBool::new(false));
        let mut threads = Vec::new();
        let rc = self.core.begin_hosting();
        if rc != OK {
            return Err(rc);
        }
        {
            let (core, stop, a, c) = (
                self.core.clone(),
                stop.clone(),
                audio.clone(),
                clock.clone(),
            );
            let sink = self.sink.clone();
            threads.extend(spawn_guarded("ss51-accept", self.sink.clone(), move || {
                accept_loop(listener, core, stop, a, c, net, sink)
            }));
        }
        {
            let (core, stop, s) = (self.core.clone(), stop.clone(), audio);
            threads.extend(spawn_guarded(
                "ss51-h-audio",
                self.sink.clone(),
                move || udp_loop(&s, &stop, |src, d| core.on_audio_datagram(src, d)),
            ));
        }
        {
            let (core, stop, s) = (self.core.clone(), stop.clone(), clock);
            threads.extend(spawn_guarded(
                "ss51-h-clock",
                self.sink.clone(),
                move || {
                    let c2 = core.clone();
                    udp_loop(&s, &stop, move |src, d| {
                        // t2 at socket read, before decryption (§10). recv returned just now.
                        let t2 = c2.now_us();
                        c2.on_clock_datagram(src, d, t2)
                    })
                },
            ));
        }
        {
            let (core, stop) = (self.core.clone(), stop.clone());
            threads.extend(spawn_guarded("ss51-h-disc", self.sink.clone(), move || {
                let s = disc;
                udp_loop(&s, &stop, |src, d| {
                    let local = local_ip_towards(*src.ip()).unwrap_or(Ipv4Addr::UNSPECIFIED);
                    if let Some(r) = core.discovery_reply(*src.ip(), d, local) {
                        let _ = s.send_to(r.as_bytes(), src);
                    }
                })
            }));
        }
        {
            let (core, stop) = (self.core.clone(), stop.clone());
            threads.extend(spawn_guarded("ss51-host", self.sink.clone(), move || {
                while !stop.load(Ordering::Acquire) {
                    core.tick();
                    std::thread::sleep(Duration::from_millis(5));
                }
            }));
        }
        *io = Some(HostIo {
            stop,
            threads,
            ports: bound,
        });
        Ok(bound)
    }

    /// `nativeHostStop`: STREAM_STOP + BYE to every peer, closes all sockets (joins ≤ 2 s).
    pub fn stop(&self) -> i32 {
        let io = self.io.lock().unwrap_or_else(|p| p.into_inner()).take();
        self.core.end_hosting();
        if let Some(mut io) = io {
            io.stop.store(true, Ordering::Release);
            let t0 = Instant::now();
            for t in io.threads.drain(..) {
                while !t.is_finished() && t0.elapsed() < Duration::from_secs(2) {
                    std::thread::sleep(Duration::from_millis(5));
                }
                if t.is_finished() {
                    let _ = t.join();
                }
            }
        }
        OK
    }
}

/// Local IPv4 address the kernel would use to reach `dst` (discovery `<ipv4>`, informational).
fn local_ip_towards(dst: Ipv4Addr) -> Option<Ipv4Addr> {
    let s = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0)).ok()?;
    s.connect(SocketAddrV4::new(dst, PORT_DISCOVERY)).ok()?;
    match s.local_addr().ok()? {
        SocketAddr::V4(a) => Some(*a.ip()),
        SocketAddr::V6(_) => None,
    }
}

fn udp_loop(s: &UdpSocket, stop: &AtomicBool, mut f: impl FnMut(SocketAddrV4, &[u8])) {
    let mut buf = [0u8; UDP_RECV_BUF];
    while !stop.load(Ordering::Acquire) {
        match s.recv_from(&mut buf) {
            Ok((n, SocketAddr::V4(src))) => {
                if n > UDP_MAX_DATAGRAM || !soundshare_core::net::is_allowed_source(*src.ip()) {
                    continue;
                }
                if let Some(d) = buf.get(..n) {
                    f(src, d);
                }
            }
            Ok(_) => {}
            Err(e) if is_timeout(&e) => {}
            Err(_) => std::thread::sleep(Duration::from_millis(50)),
        }
    }
}

fn accept_loop(
    l: TcpListener,
    core: Arc<HostCore>,
    stop: Arc<AtomicBool>,
    audio: Arc<UdpSocket>,
    clock: Arc<UdpSocket>,
    net: u64,
    sink: Arc<dyn EventSink>,
) {
    while !stop.load(Ordering::Acquire) {
        match l.accept() {
            Ok((s, SocketAddr::V4(src))) => {
                let ip = *src.ip();
                if !core.admit(ip) {
                    // Banned, non-private source or handshake cap: close on accept (§5.1, §5.5).
                    drop(s);
                    continue;
                }
                let (core, stop, a, c) = (core.clone(), stop.clone(), audio.clone(), clock.clone());
                let spawned = spawn_guarded("ss51-conn", sink.clone(), {
                    let core = core.clone();
                    move || connection(s, ip, core, stop, a, c, net)
                });
                if spawned.is_none() {
                    core.handshake_ended(ip);
                }
            }
            Ok(_) => {}
            Err(e) if is_timeout(&e) => std::thread::sleep(Duration::from_millis(50)),
            Err(_) => std::thread::sleep(Duration::from_millis(100)),
        }
    }
}

/// Calls `handshake_ended` exactly once.
struct HsGuard<'a> {
    core: &'a HostCore,
    ip: Ipv4Addr,
    done: bool,
}

impl HsGuard<'_> {
    fn end(&mut self) {
        if !self.done {
            self.done = true;
            self.core.handshake_ended(self.ip);
        }
    }
}

impl Drop for HsGuard<'_> {
    fn drop(&mut self) {
        self.end();
    }
}

fn connection(
    s: TcpStream,
    ip: Ipv4Addr,
    core: Arc<HostCore>,
    stop: Arc<AtomicBool>,
    audio: Arc<UdpSocket>,
    clock: Arc<UdpSocket>,
    net: u64,
) {
    let mut guard = HsGuard {
        core: &core,
        ip,
        done: false,
    };
    let _ = s.set_nonblocking(false);
    configure_stream(&s);
    let _ = crate::sys::bind_fd_to_network(net, s.as_raw_fd());
    let Ok(wr) = s.try_clone() else { return };
    let mut r = FrameReader::new(s);
    let deadline = Instant::now() + Duration::from_micros(HANDSHAKE_TIMEOUT_US);
    let fail = |reason: AuthFailReason| {
        let _ = write_frame(&wr, &auth_fail_frame(reason));
    };
    let Ok(body) = r.read_frame_until(deadline) else {
        fail(AuthFailReason::Timeout);
        return;
    };
    let Some(mut hs) = core.new_handshake() else {
        fail(AuthFailReason::NotPairing);
        return;
    };
    if let Err(reason) = hs.on_client_hello(&body) {
        fail(reason);
        return;
    }
    let id = match core.reserve_peer_id() {
        Ok(id) => id,
        Err(reason) => {
            fail(reason);
            return;
        }
    };
    let hello = match hs.server_hello_frame(id, &mut OsRng) {
        Ok(f) => f,
        Err(reason) => {
            core.release_peer_id(id);
            fail(reason);
            return;
        }
    };
    if write_frame(&wr, &hello).is_err() {
        core.release_peer_id(id);
        return;
    }
    let body = match r.read_frame_until(deadline) {
        Ok(b) => b,
        Err(e) => {
            core.release_peer_id(id);
            if matches!(e, ConnError::Timeout) {
                fail(AuthFailReason::Timeout);
            }
            return;
        }
    };
    let (sa, est) = match hs.on_client_auth(&body) {
        Ok(v) => v,
        Err(reason) => {
            if reason == AuthFailReason::BadMac {
                core.on_confirm_failure(ip, id);
            }
            core.release_peer_id(id);
            fail(reason);
            return;
        }
    };
    if write_frame(&wr, &sa).is_err() {
        core.release_peer_id(id);
        return;
    }
    guard.end();
    let link = Arc::new(SocketLink {
        tcp: Mutex::new(wr),
        audio,
        clock,
    });
    let id = match core.attach_peer(&est, ip, link.clone()) {
        Ok(id) => id,
        Err(_) => {
            core.release_peer_id(id);
            link.close();
            return;
        }
    };
    drop(est);
    let _ = r
        .stream()
        .set_read_timeout(Some(Duration::from_millis(200)));
    let mut frames = Vec::new();
    while !stop.load(Ordering::Acquire) && core.has_peer(id) {
        frames.clear();
        if r.poll(&mut frames).is_err() {
            core.peer_disconnected(id);
            return;
        }
        for f in frames.drain(..) {
            if !core.on_ctrl_frame(id, &f) {
                link.close();
                return;
            }
        }
    }
}
