//! The authenticated surround host (SPEC §3-§7, §10, §14): TCP 5010 pairing (core
//! `HostHandshake` + `PairingPolicy`) and encrypted control, UDP 5011 audio fan-out and
//! `AUDIO_SUBSCRIBE`, UDP 5012 clock responder, UDP 5013 discovery responder. Every wire codec,
//! the crypto and every policy decision is soundshare-core's; this module owns sockets, threads
//! and the peer table only.

pub mod cal;
mod tcp;
mod udp;

pub use cal::{abort_reason, CalPlan, CalView};

use std::collections::{BTreeMap, HashMap, VecDeque};
use std::net::{Ipv4Addr, Shutdown, SocketAddrV4, TcpListener, TcpStream, UdpSocket};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::JoinHandle;
use std::time::Duration;

use rand_core::OsRng;
use soundshare_core::audio::Mode;
use soundshare_core::clock::ClockResponder;
use soundshare_core::control::{ControlMsg, SessionConfig, Telemetry};
use soundshare_core::envelope::{SecureChannel, StreamId};
use soundshare_core::error::code;
use soundshare_core::handshake::{caps, DeviceKind, PairingCode};
use soundshare_core::limits::{
    MAX_PEERS, NUM_ROLES, PORT_AUDIO, PORT_CLOCK, PORT_CTRL, PORT_DISCOVERY, ROLE_NONE,
};
use soundshare_core::net::{is_allowed_source, DiscoveryLimiter, TagFailGuard, UdpDestination};
use soundshare_core::pairing::PairingPolicy;
use soundshare_core::roles::{state as role_state, RoleTable};
use soundshare_core::tx::OutPacket;

use crate::engine::Fanout;
use crate::sys::mono_us;

/// The four host ports. Production uses [`Ports::SPEC`] (5010-5013); tests bind ephemeral ports.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Ports {
    pub ctrl: u16,
    pub audio: u16,
    pub clock: u16,
    pub discovery: u16,
}

impl Ports {
    /// SPEC §1.2 / §3.
    pub const SPEC: Ports = Ports {
        ctrl: PORT_CTRL,
        audio: PORT_AUDIO,
        clock: PORT_CLOCK,
        discovery: PORT_DISCOVERY,
    };
    /// Ephemeral ports (tests only).
    pub const EPHEMERAL: Ports = Ports {
        ctrl: 0,
        audio: 0,
        clock: 0,
        discovery: 0,
    };
}

/// Host configuration.
#[derive(Debug, Clone)]
pub struct HostConfig {
    /// Host name (≤ 32 bytes; filtered for discovery).
    pub name: String,
    /// SESSION_CONFIG sent to every peer (mode, playout delay, bass_mgmt, upmix).
    pub session: SessionConfig,
    /// SERVER_HELLO host_caps.
    pub host_caps: u16,
    /// Bind address (SPEC §3: `0.0.0.0`).
    pub bind_ip: Ipv4Addr,
    pub ports: Ports,
    /// The LAN IP shown in the TUI and advertised in discovery replies (informational, §4).
    pub advertised_ip: Ipv4Addr,
    /// TEST ONLY (never set by the CLI): also accept 127/8 sources. Loopback addresses are
    /// mapped to `10.<b>.<c>.<d>` before core's pairing/discovery policy sees them, because core
    /// (correctly) rejects non-private sources.
    pub allow_loopback: bool,
    /// TEST ONLY: fixed pairing code instead of a CSPRNG draw.
    pub fixed_code: Option<PairingCode>,
    /// TEST ONLY: fixed session ID.
    pub fixed_session_id: Option<u32>,
}

impl HostConfig {
    pub fn new(name: &str, session: SessionConfig) -> Self {
        Self {
            name: soundshare_core::wire::truncate_name(name),
            session,
            host_caps: caps::PCM16 | caps::PCM24 | caps::FLAC16 | caps::FLAC24,
            bind_ip: Ipv4Addr::UNSPECIFIED,
            ports: Ports::SPEC,
            advertised_ip: Ipv4Addr::UNSPECIFIED,
            allow_loopback: false,
            fixed_code: None,
            fixed_session_id: None,
        }
    }
}

/// Error starting the host (SPEC §1.2: `EADDRINUSE` → `ERR_PORT_IN_USE`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StartError {
    /// §16.4 error code.
    pub code: i32,
    pub message: String,
}

impl std::fmt::Display for StartError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.message)
    }
}

impl std::error::Error for StartError {}

fn bind_err(port: u16, e: &std::io::Error) -> StartError {
    if e.kind() == std::io::ErrorKind::AddrInUse {
        StartError {
            code: code::ERR_PORT_IN_USE,
            message: format!("Port {port} is in use by another app."),
        }
    } else {
        StartError {
            code: code::ERR_IO,
            message: format!("Cannot bind port {port}: {e}"),
        }
    }
}

/// Current stream epoch (what late joiners receive in STREAM_START).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StreamInfo {
    pub epoch: u32,
    pub start_pts_us: u64,
    pub mode: Mode,
}

/// Peer state shared by the TCP, UDP and engine threads. Lock order everywhere:
/// `Shared::st` → `Peer::chan` → `Peer::writer`.
pub(crate) struct Peer {
    pub id: u8,
    pub ip: Ipv4Addr,
    pub name: String,
    pub caps: u16,
    pub kind: Option<DeviceKind>,
    pub chan: Mutex<SecureChannel>,
    pub writer: Mutex<TcpStream>,
    pub udp: Mutex<PeerUdp>,
    pub telemetry: Mutex<Option<Telemetry>>,
    pub closing: AtomicBool,
    pub audio_sent: AtomicU64,
    pub role_offset_us: AtomicI32,
}

pub(crate) struct PeerUdp {
    pub dest: UdpDestination,
    pub clock: ClockResponder,
}

pub(crate) fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl Peer {
    /// Seals and writes one control message (SPEC §7). On failure the peer is closed.
    pub fn send(&self, msg: &ControlMsg) -> bool {
        let ok = (|| {
            let pt = msg.encode().ok()?;
            let mut ch = lock(&self.chan);
            let frame = ch.seal_ctrl_frame(msg.msg_type(), &pt).ok()?;
            let mut w = lock(&self.writer);
            std::io::Write::write_all(&mut *w, &frame).ok()
        })()
        .is_some();
        if !ok {
            self.close();
        }
        ok
    }

    /// Marks the peer closing and shuts the socket down; its session thread cleans up.
    pub fn close(&self) {
        self.closing.store(true, Ordering::SeqCst);
        let _ = lock(&self.writer).shutdown(Shutdown::Both);
    }
}

pub(crate) struct HostState {
    pub policy: PairingPolicy,
    pub roles: RoleTable,
    pub peers: BTreeMap<u8, Arc<Peer>>,
    pub session: SessionConfig,
    pub stream: Option<StreamInfo>,
    pub discovery: DiscoveryLimiter,
    pub tag_guard: TagFailGuard,
    /// Role remembered per peer name, restored on rejoin (§7 "a remembered role").
    pub remembered: HashMap<String, u8>,
    pub events: VecDeque<String>,
    pub status: Option<String>,
    /// Capture clock `(ppm, locked, clock_fault)` from the engine (PipeWire source only).
    pub capture_clock: Option<(f64, bool, bool)>,
    /// Counters (diagnostics/TUI).
    pub auth_failures: u64,
    pub code_rotations: u64,
    /// Phase 3 (§13): the active calibration, the next cal_id, the last outcome line and the
    /// last per-role results.
    pub calibration: Option<cal::Calibration>,
    pub next_cal_id: u32,
    pub cal_last: Option<String>,
    pub cal_results: Vec<(u8, soundshare_core::calib::SlotResult)>,
}

impl HostState {
    pub fn event(&mut self, s: String) {
        log::info!("{s}");
        if self.events.len() >= 64 {
            self.events.pop_front();
        }
        self.events.push_back(s);
    }

    /// ROSTER states: playing while streaming with a role, else standby (§7).
    fn refresh_states(&mut self) {
        let streaming = self.stream.is_some();
        let ids: Vec<u8> = self.peers.keys().copied().collect();
        for id in ids {
            let r = self.roles.role_of(id).unwrap_or(ROLE_NONE);
            let s = if self.cal_involves(id) {
                role_state::CALIBRATING
            } else if streaming && r != ROLE_NONE {
                role_state::PLAYING
            } else {
                role_state::STANDBY
            };
            self.roles.set_state(id, s);
        }
    }

    /// Re-sends ROSTER to every peer (§7: whenever membership or roles change).
    pub fn broadcast_roster(&mut self) {
        self.refresh_states();
        let msg = ControlMsg::Roster(self.roles.roster());
        for p in self.peers.values() {
            p.send(&msg);
        }
    }

    pub fn broadcast(&self, msg: &ControlMsg) {
        for p in self.peers.values() {
            p.send(msg);
        }
    }
}

pub(crate) struct Shared {
    pub cfg: HostConfig,
    pub running: AtomicBool,
    pub st: Mutex<HostState>,
    pub audio_sock: UdpSocket,
    pub ports: Ports,
}

impl Shared {
    /// SPEC §3 source filter (plus the test-only loopback allowance).
    pub fn source_allowed(&self, ip: Ipv4Addr) -> bool {
        is_allowed_source(ip) || (self.cfg.allow_loopback && ip.is_loopback())
    }

    /// The IP core's policy sees (identity in production; loopback → 10/8 in tests).
    pub fn policy_ip(&self, ip: Ipv4Addr) -> Ipv4Addr {
        if self.cfg.allow_loopback && ip.is_loopback() {
            let o = ip.octets();
            Ipv4Addr::new(10, o[1], o[2], o[3])
        } else {
            ip
        }
    }

    pub fn state(&self) -> MutexGuard<'_, HostState> {
        lock(&self.st)
    }

    pub fn running(&self) -> bool {
        self.running.load(Ordering::SeqCst)
    }

    /// Removes a peer after its TCP connection ended (§5.5: frees the slot, stops fan-out).
    pub fn remove_peer(&self, id: u8, why: &str) {
        let mut st = self.state();
        if let Some(p) = st.peers.remove(&id) {
            st.roles.remove_peer(id);
            st.policy.release_peer_id(id);
            st.event(format!("peer {id} ({}) left: {why}", p.name));
            st.cal_peer_left(id);
            st.broadcast_roster();
        }
    }
}

/// One roster row for the TUI.
#[derive(Debug, Clone)]
pub struct PeerSnapshot {
    pub peer_id: u8,
    pub name: String,
    pub ip: Ipv4Addr,
    pub role: u8,
    pub state: u8,
    pub caps: u16,
    pub kind: Option<DeviceKind>,
    pub telemetry: Option<Telemetry>,
    pub audio_sent: u64,
    pub subscribed: bool,
    /// Host-authoritative role offset (ROLE_ASSIGN / CAL_RESULT), µs.
    pub role_offset_us: i32,
}

/// Everything the TUI shows.
#[derive(Debug, Clone)]
pub struct HostSnapshot {
    /// Pairing code (display only; never log).
    pub code: String,
    pub session_id: u32,
    pub session: SessionConfig,
    pub stream: Option<StreamInfo>,
    pub pairing_open: bool,
    pub peers: Vec<PeerSnapshot>,
    pub status: Option<String>,
    pub events: Vec<String>,
    pub ports: Ports,
    pub advertised_ip: Ipv4Addr,
    pub auth_failures: u64,
    pub capture_clock: Option<(f64, bool, bool)>,
    /// Active calibration (§13), if any.
    pub calibration: Option<CalView>,
    /// Outcome of the last calibration.
    pub cal_last: Option<String>,
    /// Host time of the snapshot (for the TUI's calibration countdown).
    pub now_us: u64,
}

/// Cloneable handle used by the engine, the TUI and tests.
#[derive(Clone)]
pub struct HostHandle {
    pub(crate) shared: Arc<Shared>,
}

impl HostHandle {
    pub fn ports(&self) -> Ports {
        self.shared.ports
    }

    pub fn session_id(&self) -> u32 {
        self.shared.state().policy.session_id()
    }

    /// The current pairing code (display only; never log).
    pub fn code(&self) -> PairingCode {
        self.shared.state().policy.code().clone()
    }

    pub fn snapshot(&self) -> HostSnapshot {
        let now = mono_us();
        let st = self.shared.state();
        let roster = st.roles.roster();
        let peers = st
            .peers
            .values()
            .map(|p| {
                let r = roster.iter().find(|e| e.peer_id == p.id);
                PeerSnapshot {
                    peer_id: p.id,
                    name: p.name.clone(),
                    ip: p.ip,
                    role: r.map_or(ROLE_NONE, |e| e.role),
                    state: r.map_or(0, |e| e.state),
                    caps: p.caps,
                    kind: p.kind,
                    telemetry: *lock(&p.telemetry),
                    audio_sent: p.audio_sent.load(Ordering::Relaxed),
                    subscribed: lock(&p.udp).dest.target(now).is_some(),
                    role_offset_us: p.role_offset_us.load(Ordering::Relaxed),
                }
            })
            .collect();
        HostSnapshot {
            code: st.policy.code().to_display_string(),
            session_id: st.policy.session_id(),
            session: st.session,
            stream: st.stream,
            pairing_open: st.policy.accepting_new_peers(),
            peers,
            status: st.status.clone(),
            events: st.events.iter().cloned().collect(),
            ports: self.shared.ports,
            advertised_ip: self.shared.cfg.advertised_ip,
            auth_failures: st.auth_failures,
            capture_clock: st.capture_clock,
            calibration: st.calibration.as_ref().map(cal::Calibration::view),
            cal_last: st.cal_last.clone(),
            now_us: now,
        }
    }

    /// New code, same session (§5.1 "and also when the user asks").
    pub fn rotate_code(&self) {
        let mut st = self.shared.state();
        st.policy.rotate_code(&mut OsRng);
        st.code_rotations += 1;
        st.event("pairing code rotated".into());
    }

    pub fn set_pairing_open(&self, open: bool) {
        let mut st = self.shared.state();
        st.policy.set_pairing_open(open);
        st.event(format!("pairing {}", if open { "open" } else { "closed" }));
    }

    /// Kicks a peer: BYE reason 2, then close (§7, §14 residual-risk mitigation).
    pub fn kick(&self, peer_id: u8) -> bool {
        let p = self.shared.state().peers.get(&peer_id).cloned();
        match p {
            Some(p) => {
                p.send(&ControlMsg::Bye { reason: 2 });
                p.close();
                true
            }
            None => false,
        }
    }

    /// Host-authoritative role assignment from the TUI (`role` 0..5 or 0xFF = standby). A
    /// current holder of `role` is moved to standby first (roles stay unique, §7).
    pub fn assign_role(&self, peer_id: u8, role: u8) -> bool {
        let mut st = self.shared.state();
        let Some(peer) = st.peers.get(&peer_id).cloned() else {
            return false;
        };
        if role == ROLE_NONE {
            st.roles.set_standby(peer_id);
        } else {
            if usize::from(role) >= NUM_ROLES {
                return false;
            }
            if let Some(h) = st.roles.holder(role).filter(|h| *h != peer_id) {
                st.roles.set_standby(h);
                if let Some(hp) = st.peers.get(&h).cloned() {
                    hp.send(&ControlMsg::RoleAssign {
                        role: ROLE_NONE,
                        role_offset_us: hp.role_offset_us.load(Ordering::Relaxed),
                    });
                }
            }
            if st.roles.request(peer_id, role).is_err() {
                return false;
            }
        }
        st.remembered.insert(peer.name.clone(), role);
        st.cal_roles_changed();
        peer.send(&ControlMsg::RoleAssign {
            role,
            role_offset_us: peer.role_offset_us.load(Ordering::Relaxed),
        });
        st.event(format!("peer {peer_id} → {}", role_name(role)));
        st.broadcast_roster();
        true
    }

    pub fn peer_count(&self) -> usize {
        self.shared.state().peers.len()
    }

    /// Starts a calibration (TUI `c`, §13/§18) with `calibrator`'s mic, or with the first
    /// peer announcing MIC_CALIBRATOR when `None`. `Err` = the CAL_ABORT reason.
    pub fn start_calibration(&self, calibrator: Option<u8>) -> Result<u32, u8> {
        let mut st = self.shared.state();
        let id = match calibrator {
            Some(id) => id,
            None => st
                .peers
                .values()
                .find(|p| p.caps & soundshare_core::handshake::caps::MIC_CALIBRATOR != 0)
                .map(|p| p.id)
                .ok_or(abort_reason::MIC_ERROR)?,
        };
        let r = st.cal_start(id, mono_us());
        if let Err(reason) = r {
            st.event(format!("calibration not started (reason {reason})"));
        }
        r
    }

    /// Operator abort (CAL_ABORT reason 4).
    pub fn abort_calibration(&self) {
        self.shared
            .state()
            .cal_abort(abort_reason::USER, "aborted by the operator");
    }

    /// The last calibration's per-role results `(role, SlotResult)`.
    pub fn calibration_results(&self) -> Vec<(u8, soundshare_core::calib::SlotResult)> {
        self.shared.state().cal_results.clone()
    }

    /// Is a calibration active?
    pub fn calibrating(&self) -> bool {
        self.shared.state().calibration.is_some()
    }

    /// Current role offset of a peer (µs).
    pub fn role_offset(&self, peer_id: u8) -> Option<i32> {
        self.shared
            .state()
            .peers
            .get(&peer_id)
            .map(|p| p.role_offset_us.load(Ordering::Relaxed))
    }

    pub fn status(&self) -> Option<String> {
        self.shared.state().status.clone()
    }
}

/// Wire role name (SL/SR shown with their RL/RR aliases, §0.3).
pub fn role_name(role: u8) -> &'static str {
    match role {
        0 => "FL",
        1 => "FR",
        2 => "FC",
        3 => "LFE",
        4 => "SL (RL)",
        5 => "SR (RR)",
        _ => "standby",
    }
}

impl Fanout for HostHandle {
    fn held_roles(&self) -> u8 {
        let st = self.shared.state();
        st.roles
            .assigned_roles()
            .iter()
            .fold(0u8, |m, (r, _)| m | (1 << r))
    }

    fn send_audio(&self, role: u8, pkts: &[OutPacket]) {
        if pkts.is_empty() {
            return;
        }
        let peer = {
            let st = self.shared.state();
            st.roles
                .holder(role)
                .and_then(|id| st.peers.get(&id).cloned())
        };
        let Some(peer) = peer else { return };
        if peer.closing.load(Ordering::Relaxed) {
            return;
        }
        let Some(target) = lock(&peer.udp).dest.target(mono_us()) else {
            return;
        };
        for p in pkts {
            let env = lock(&peer.chan).seal(StreamId::Audio, p.msg_type, &p.plaintext);
            match env {
                Ok(env) => {
                    if self.shared.audio_sock.send_to(&env, target).is_ok() {
                        peer.audio_sent.fetch_add(1, Ordering::Relaxed);
                    }
                }
                Err(soundshare_core::Error::SeqExhausted) => {
                    // §6.2: a sender reaching 2^63 MUST close the session.
                    peer.close();
                    return;
                }
                Err(e) => log::warn!("audio seal failed: {e}"),
            }
        }
    }

    fn stream_started(&self, info: StreamInfo) {
        let mut st = self.shared.state();
        st.cal_stream_changed(mono_us());
        st.stream = Some(info);
        st.status = None;
        st.broadcast(&ControlMsg::StreamStart {
            stream_epoch: info.epoch,
            start_pts_us: info.start_pts_us,
            mode: info.mode,
        });
        st.event(format!(
            "stream epoch {} started ({:?})",
            info.epoch, info.mode
        ));
        st.broadcast_roster();
    }

    fn stream_stopped(&self, epoch: u32, reason: u8) {
        let mut st = self.shared.state();
        st.cal_stream_changed(mono_us());
        st.stream = None;
        st.broadcast(&ControlMsg::StreamStop {
            stream_epoch: epoch,
            reason,
        });
        st.event(format!("stream epoch {epoch} stopped (reason {reason})"));
        st.broadcast_roster();
    }

    fn session_config_changed(&self, cfg: SessionConfig) {
        let mut st = self.shared.state();
        st.session = cfg;
        st.broadcast(&ControlMsg::SessionConfig(cfg));
    }

    fn set_status(&self, line: Option<String>) {
        self.shared.state().status = line;
    }

    fn cal_plan(&self) -> Option<Arc<CalPlan>> {
        self.shared
            .state()
            .calibration
            .as_ref()
            .map(|c| c.plan.clone())
    }

    fn capture_clock(&self, ppm: f64, locked: bool, clock_fault: bool) {
        self.shared.state().capture_clock = Some((ppm, locked, clock_fault));
    }
}

/// The running host. Dropping it shuts everything down (BYE reason 1 to every peer).
pub struct Host {
    handle: HostHandle,
    threads: Vec<JoinHandle<()>>,
}

impl Host {
    /// Binds 5010-5013 (or the configured ports) and starts the listener threads.
    pub fn start(cfg: HostConfig) -> Result<Host, StartError> {
        let ctrl = TcpListener::bind(SocketAddrV4::new(cfg.bind_ip, cfg.ports.ctrl))
            .map_err(|e| bind_err(cfg.ports.ctrl, &e))?;
        let audio = UdpSocket::bind(SocketAddrV4::new(cfg.bind_ip, cfg.ports.audio))
            .map_err(|e| bind_err(cfg.ports.audio, &e))?;
        let clock = UdpSocket::bind(SocketAddrV4::new(cfg.bind_ip, cfg.ports.clock))
            .map_err(|e| bind_err(cfg.ports.clock, &e))?;
        let disc = UdpSocket::bind(SocketAddrV4::new(cfg.bind_ip, cfg.ports.discovery))
            .map_err(|e| bind_err(cfg.ports.discovery, &e))?;
        let port_of = |a: std::io::Result<std::net::SocketAddr>| a.map(|a| a.port()).unwrap_or(0);
        let ports = Ports {
            ctrl: port_of(ctrl.local_addr()),
            audio: port_of(audio.local_addr()),
            clock: port_of(clock.local_addr()),
            discovery: port_of(disc.local_addr()),
        };
        let io = |e: std::io::Error| StartError {
            code: code::ERR_IO,
            message: e.to_string(),
        };
        ctrl.set_nonblocking(true).map_err(io)?;
        let poll = Some(Duration::from_millis(200));
        for s in [&audio, &clock, &disc] {
            s.set_read_timeout(poll).map_err(io)?;
        }
        let audio_tx = audio.try_clone().map_err(io)?;

        let mut policy = match (&cfg.fixed_code, cfg.fixed_session_id) {
            (Some(c), Some(sid)) => PairingPolicy::with_code(sid, c.clone()),
            (Some(c), None) => PairingPolicy::with_code(
                soundshare_core::pairing::new_session_id(&mut OsRng),
                c.clone(),
            ),
            (None, Some(sid)) => PairingPolicy::with_code(sid, PairingCode::generate(&mut OsRng)),
            (None, None) => PairingPolicy::new(&mut OsRng),
        };
        policy.set_pairing_open(true);
        let st = HostState {
            policy,
            roles: RoleTable::new(),
            peers: BTreeMap::new(),
            session: cfg.session,
            stream: None,
            discovery: DiscoveryLimiter::default(),
            tag_guard: TagFailGuard::default(),
            remembered: HashMap::new(),
            events: VecDeque::new(),
            status: None,
            capture_clock: None,
            auth_failures: 0,
            code_rotations: 0,
            calibration: None,
            next_cal_id: 1,
            cal_last: None,
            cal_results: Vec::new(),
        };
        let shared = Arc::new(Shared {
            cfg,
            running: AtomicBool::new(true),
            st: Mutex::new(st),
            audio_sock: audio_tx,
            ports,
        });
        let mut threads = Vec::new();
        let spawn = |name: &str, f: Box<dyn FnOnce() + Send>| {
            std::thread::Builder::new()
                .name(name.into())
                .spawn(f)
                .map_err(io)
        };
        {
            let s = shared.clone();
            threads.push(spawn(
                "ss51-accept",
                Box::new(move || tcp::accept_loop(&s, &ctrl)),
            )?);
        }
        {
            let s = shared.clone();
            threads.push(spawn(
                "ss51-audio",
                Box::new(move || udp::audio_loop(&s, &audio)),
            )?);
        }
        {
            let s = shared.clone();
            threads.push(spawn(
                "ss51-clock",
                Box::new(move || udp::clock_loop(&s, &clock)),
            )?);
        }
        {
            let s = shared.clone();
            threads.push(spawn(
                "ss51-discovery",
                Box::new(move || udp::discovery_loop(&s, &disc)),
            )?);
        }
        Ok(Host {
            handle: HostHandle { shared },
            threads,
        })
    }

    pub fn handle(&self) -> HostHandle {
        self.handle.clone()
    }

    /// BYE reason 1 to every peer, close everything, join the listener threads.
    pub fn shutdown(&mut self) {
        let sh = &self.handle.shared;
        if sh.running.swap(false, Ordering::SeqCst) {
            let peers: Vec<Arc<Peer>> = sh.state().peers.values().cloned().collect();
            for p in peers {
                p.send(&ControlMsg::Bye { reason: 1 });
                p.close();
            }
        }
        for t in self.threads.drain(..) {
            let _ = t.join();
        }
        // Session threads exit on their own (socket shut down, running = false); wait briefly
        // so the peer table is empty when `shutdown` returns.
        for _ in 0..50 {
            if sh.state().peers.is_empty() {
                break;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
    }
}

impl Drop for Host {
    fn drop(&mut self) {
        self.shutdown();
    }
}

/// Upper bound used by the TUI and tests.
pub const PEER_CAP: usize = MAX_PEERS;
