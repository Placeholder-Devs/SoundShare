//! Peer (speaker) engine (SPEC §2, §4-§11): discovery, SPAKE2 pairing, encrypted control,
//! UDP audio + clock sync, and AAudio playback through core's `Playout`.
//!
//! Threads per connected session: `ss51-peer` (TCP control), `ss51-audio` (UDP 5011 receive and
//! subscribe), `ss51-clock` (UDP 5012 Min-RTT Kalman client) and `ss51-render` (Playout render,
//! AAudio timestamps → RA6 gate → PLL). All protocol logic is core's.

use std::net::{Ipv4Addr, SocketAddrV4, UdpSocket};
use std::os::unix::io::AsRawFd;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU32, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, Sender, TryRecvError};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use rand_core::OsRng;
use soundshare_core::audio::{
    AudioSubscribe, StreamContext, MSG_AUDIO_DATA, MSG_AUDIO_PARITY, MSG_AUDIO_SUBSCRIBE,
};
use soundshare_core::clock::{ClockClient, ClockResp, KalmanParams, MSG_CLOCK_REQ, MSG_CLOCK_RESP};
use soundshare_core::control::{
    check_stream_start_plausible, ControlMsg, SessionConfig, Telemetry, BYE_PROTOCOL_ERROR,
};
use soundshare_core::envelope::{Direction, SecureChannel, Side, StreamId};
use soundshare_core::error::code::*;
use soundshare_core::handshake::{
    auth_fail_frame, DeviceKind, PairingCode, PeerFailure, PeerHandshake, ServerHello,
};
use soundshare_core::limits::{
    HANDSHAKE_TIMEOUT_US, KEEPALIVE_INTERVAL_US, POST_AUTH_READ_TIMEOUT_US, ROLE_NONE,
    SUBSCRIBE_INTERVAL_US, UDP_MAX_DATAGRAM, UDP_RECV_BUF,
};

use crate::audio_out::AudioOut;
use crate::clock::{Clock, MonoClock};
use crate::conn::{configure_stream, write_frame, ConnError, FrameReader};
use crate::events::{state, Event, EventSink};
use crate::peer_audio::{LocalOffsets, PeerAudio};
use crate::ts::{TsGate, TsVerdict};

/// Clock filter snapshot shared with the render and control threads.
#[derive(Debug, Clone, Copy, Default)]
pub struct ClockSnap {
    pub theta_us: Option<f64>,
    pub sigma_us: f64,
    pub skew_ppm: f64,
    pub locked: bool,
    pub rtt_us: i64,
}

/// Commands from Java to the session thread.
#[derive(Debug)]
enum Cmd {
    RequestRole(u8),
    RequestCalibration,
    /// Send this control message (e.g. CAL_REPORT / CAL_ABORT from the analysis thread).
    Control(ControlMsg),
}

/// State shared by every thread of one peer engine.
pub struct PeerShared {
    sink: Arc<dyn EventSink>,
    state: AtomicI32,
    role: AtomicI32,
    epoch: AtomicU32,
    udp_auth_fail: AtomicU32,
    /// Estimated latency (µs) from rendering a sample to its presentation.
    out_latency_us: AtomicU64,
    clock: Mutex<ClockSnap>,
    audio: Mutex<Option<PeerAudio>>,
    offsets: Mutex<LocalOffsets>,
    chan_stats_auth_fail: AtomicU32,
    /// Offset-change commands to the render thread (§16.10), present while it runs.
    offset_cmd: Mutex<Option<std::sync::mpsc::SyncSender<LocalOffsets>>>,
    /// The current CAL_ARM (calibrator), converted to the local clock (§13).
    cal: Mutex<Option<crate::peer_cal::ArmInfo>>,
    #[cfg(not(target_os = "android"))]
    tap: Mutex<Option<Arc<crate::audio_out::PlaybackTap>>>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

impl PeerShared {
    fn set_state(&self, st: i32, err: i32) {
        self.state.store(st, Ordering::Release);
        self.sink.emit(Event::StateChanged {
            state: st,
            error: err,
        });
    }
    fn clock(&self) -> ClockSnap {
        *lock(&self.clock)
    }

    /// Records the desired offsets and hands the change to the render thread (§16.10), which
    /// applies it as one D22 step before its next block. Without a render thread (no playback
    /// yet) only the schedule is updated. Never holds `offsets` and `audio` together.
    fn post_offsets(&self, o: LocalOffsets) {
        *lock(&self.offsets) = o;
        let sent = lock(&self.offset_cmd).as_ref().map(|tx| tx.try_send(o));
        match sent {
            // Full: the render thread reconciles with `offsets` before every block anyway.
            Some(Ok(())) | Some(Err(std::sync::mpsc::TrySendError::Full(_))) => {}
            None | Some(Err(std::sync::mpsc::TrySendError::Disconnected(_))) => {
                if let Some(a) = lock(&self.audio).as_mut() {
                    a.set_offsets(o);
                }
            }
        }
    }

    /// Host-driven role offset (ROLE_ASSIGN, CAL_RESULT): D23 reduces the nudge first.
    fn host_role_offset(&self, role_offset_us: i32) {
        let cur = *lock(&self.offsets);
        if cur.role_offset_us == role_offset_us {
            return;
        }
        let o = LocalOffsets {
            role_offset_us,
            nudge_us: crate::peer_audio::reduce_nudge(cur.nudge_us, role_offset_us),
            device_latency_us: cur.device_latency_us,
        };
        if crate::peer_audio::offsets_valid(o) {
            self.post_offsets(o);
        }
    }
}

struct SessionHandle {
    stop: Arc<AtomicBool>,
    cmd: Sender<Cmd>,
    thread: Option<JoinHandle<()>>,
}

struct DiscoveryHandle {
    stop: Arc<AtomicBool>,
    thread: Option<JoinHandle<()>>,
}

/// One `nativeCreatePeer` engine.
pub struct PeerEngine {
    name: String,
    caps: u16,
    shared: Arc<PeerShared>,
    session: Mutex<Option<SessionHandle>>,
    discovery: Mutex<Option<DiscoveryHandle>>,
}

fn join_bounded(h: JoinHandle<()>, limit: Duration) {
    let t0 = Instant::now();
    while !h.is_finished() && t0.elapsed() < limit {
        std::thread::sleep(Duration::from_millis(5));
    }
    if h.is_finished() {
        let _ = h.join();
    }
}

/// Spawns a named thread whose panics become `onStateChanged(ERROR, ERR_PANIC)` (§16.7).
fn spawn_guarded<F>(name: &str, sh: Arc<PeerShared>, f: F) -> Option<JoinHandle<()>>
where
    F: FnOnce() + Send + 'static,
{
    std::thread::Builder::new()
        .name(name.into())
        .spawn(move || {
            if std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).is_err() {
                log::error!("native thread panicked");
                sh.set_state(state::ERROR, ERR_PANIC);
            }
        })
        .ok()
}

impl PeerEngine {
    pub fn new(name: &str, caps: i32, sink: Arc<dyn EventSink>) -> Result<Self, i32> {
        if name.len() > soundshare_core::limits::NAME_MAX {
            return Err(ERR_INVALID_ARG);
        }
        let caps = u16::try_from(caps).map_err(|_| ERR_INVALID_ARG)?;
        if caps & !soundshare_core::handshake::caps::DEFINED != 0 {
            return Err(ERR_INVALID_ARG);
        }
        Ok(Self {
            name: name.to_owned(),
            caps,
            shared: Arc::new(PeerShared {
                sink,
                state: AtomicI32::new(state::IDLE),
                role: AtomicI32::new(i32::from(ROLE_NONE)),
                epoch: AtomicU32::new(0),
                udp_auth_fail: AtomicU32::new(0),
                out_latency_us: AtomicU64::new(30_000),
                clock: Mutex::new(ClockSnap::default()),
                audio: Mutex::new(None),
                offsets: Mutex::new(LocalOffsets::default()),
                chan_stats_auth_fail: AtomicU32::new(0),
                cal: Mutex::new(None),
                offset_cmd: Mutex::new(None),
                #[cfg(not(target_os = "android"))]
                tap: Mutex::new(None),
            }),
            session: Mutex::new(None),
            discovery: Mutex::new(None),
        })
    }

    pub fn start_discovery(&self, net: u64, timeout_ms: i32) -> i32 {
        if !(100..=60_000).contains(&timeout_ms) {
            return ERR_INVALID_ARG;
        }
        self.stop_discovery();
        let stop = Arc::new(AtomicBool::new(false));
        let sh = self.shared.clone();
        let st = stop.clone();
        let prev = sh.state.load(Ordering::Acquire);
        let idle = matches!(
            prev,
            state::IDLE | state::DISCONNECTED | state::ERROR | state::DISCOVERING
        );
        if idle {
            sh.set_state(state::DISCOVERING, OK);
        }
        let sink = sh.sink.clone();
        let sh2 = sh.clone();
        let t = spawn_guarded("ss51-disc", sh.clone(), move || {
            let r = crate::discovery::run_scan(
                sink,
                net,
                Duration::from_millis(timeout_ms as u64),
                st.clone(),
            );
            if idle && sh2.state.load(Ordering::Acquire) == state::DISCOVERING {
                sh2.set_state(state::IDLE, if r.is_ok() { OK } else { ERR_IO });
            }
        });
        if t.is_none() {
            return ERR_INTERNAL;
        }
        *lock(&self.discovery) = Some(DiscoveryHandle { stop, thread: t });
        OK
    }

    pub fn stop_discovery(&self) -> i32 {
        let h = lock(&self.discovery).take();
        if let Some(mut h) = h {
            h.stop.store(true, Ordering::Release);
            if let Some(t) = h.thread.take() {
                join_bounded(t, Duration::from_millis(500));
            }
        }
        OK
    }

    /// `nativeConnect` (the §1.2 fixed ports).
    pub fn connect(&self, host: &str, code6: &str, net: u64) -> i32 {
        self.connect_with_ports(host, code6, net, crate::Ports::SPEC)
    }

    /// [`Self::connect`] to a host on an explicit port set (tests; production uses SPEC).
    pub fn connect_with_ports(
        &self,
        host: &str,
        code6: &str,
        net: u64,
        ports: crate::Ports,
    ) -> i32 {
        let Ok(ip) = host.parse::<Ipv4Addr>() else {
            return ERR_INVALID_ARG;
        };
        if !soundshare_core::net::is_allowed_source(ip) && !cfg!(test) {
            return ERR_INVALID_ARG;
        }
        let Ok(code) = PairingCode::parse(code6) else {
            return ERR_INVALID_ARG;
        };
        {
            let s = lock(&self.session);
            if let Some(h) = s.as_ref() {
                if h.thread.as_ref().is_some_and(|t| !t.is_finished()) {
                    return ERR_INVALID_STATE;
                }
            }
        }
        self.disconnect();
        self.stop_discovery();
        let stop = Arc::new(AtomicBool::new(false));
        let (tx, rx) = mpsc::channel();
        let sh = self.shared.clone();
        let ctx = SessionCtx {
            sh: sh.clone(),
            host: ip,
            code,
            net,
            name: self.name.clone(),
            caps: self.caps,
            stop: stop.clone(),
            clock: Arc::new(MonoClock),
            ports,
        };
        sh.set_state(state::CONNECTING, OK);
        let t = spawn_guarded("ss51-peer", sh, move || run_session(ctx, rx));
        if t.is_none() {
            return ERR_INTERNAL;
        }
        *lock(&self.session) = Some(SessionHandle {
            stop,
            cmd: tx,
            thread: t,
        });
        OK
    }

    pub fn disconnect(&self) -> i32 {
        let h = lock(&self.session).take();
        if let Some(mut h) = h {
            h.stop.store(true, Ordering::Release);
            if let Some(t) = h.thread.take() {
                join_bounded(t, Duration::from_millis(1500));
            }
        }
        OK
    }

    fn send_cmd(&self, c: Cmd) -> i32 {
        let s = lock(&self.session);
        let ok = matches!(
            self.shared.state.load(Ordering::Acquire),
            state::CONNECTED | state::STREAMING | state::CALIBRATING
        );
        match s.as_ref() {
            Some(h) if ok => {
                if h.cmd.send(c).is_ok() {
                    OK
                } else {
                    ERR_INVALID_STATE
                }
            }
            _ => ERR_INVALID_STATE,
        }
    }

    pub fn request_role(&self, role: i32) -> i32 {
        let valid = (0..=5).contains(&role) || role == i32::from(ROLE_NONE);
        if !valid {
            return ERR_INVALID_ARG;
        }
        self.send_cmd(Cmd::RequestRole(role as u8))
    }

    /// The Rust function behind `nativeSubmitCalibrationCapture` (§16.2, §13): checks the one
    /// uninterrupted capture against the current CAL_ARM, then runs core's analyser on a native
    /// worker thread (never the callback thread) and sends CAL_REPORT through the session.
    pub fn submit_calibration(&self, cal_id: i32, pcm: Vec<i16>, first_sample_mono_ns: i64) -> i32 {
        let sender = match lock(&self.session).as_ref() {
            Some(h) => h.cmd.clone(),
            None => return ERR_INVALID_STATE,
        };
        let theta = self.shared.clock().theta_us;
        let (slots, cid, checked) = {
            let mut g = lock(&self.shared.cal);
            let r = crate::peer_cal::check_submit(
                g.as_ref(),
                cal_id,
                pcm.len(),
                first_sample_mono_ns,
                theta,
            );
            let consume = r.is_ok() || r.is_err_and(|e| e.abort);
            let info = g.as_mut().map(|a| {
                if consume {
                    a.consumed = true;
                }
                (a.slots.clone(), a.cal_id)
            });
            match info {
                Some((slots, cid)) => (slots, cid, r),
                None => return ERR_INVALID_STATE,
            }
        };
        let theta = match checked {
            Ok(t) => t,
            Err(rej) => {
                if rej.abort {
                    let _ = sender.send(Cmd::Control(ControlMsg::CalAbort {
                        cal_id: cid,
                        reason: crate::peer_cal::ABORT_MIC_ERROR,
                    }));
                }
                return rej.code;
            }
        };
        let tx = sender.clone();
        let t = spawn_guarded("ss51-cal", self.shared.clone(), move || {
            let mut analyzer = soundshare_core::cal_analysis::CalAnalyzer::new();
            let msg = analyzer
                .analyze(&pcm, first_sample_mono_ns, theta, &slots)
                .and_then(|a| soundshare_core::cal_analysis::cal_report(cid, &a))
                .unwrap_or(ControlMsg::CalAbort {
                    cal_id: cid,
                    reason: crate::peer_cal::ABORT_MIC_ERROR,
                });
            let _ = tx.send(Cmd::Control(msg));
        });
        if t.is_none() {
            let _ = sender.send(Cmd::Control(ControlMsg::CalAbort {
                cal_id: cid,
                reason: crate::peer_cal::ABORT_MIC_ERROR,
            }));
            return ERR_INTERNAL;
        }
        OK
    }

    /// Test hook (non-Android): records everything this peer's null sink plays, with its
    /// presentation timeline, so tests can synthesize a microphone capture.
    #[cfg(not(target_os = "android"))]
    pub fn enable_playback_tap(&self) -> Arc<crate::audio_out::PlaybackTap> {
        let t = Arc::new(crate::audio_out::PlaybackTap::default());
        *lock(&self.shared.tap) = Some(t.clone());
        t
    }

    pub fn request_calibration(&self) -> i32 {
        if self.caps & soundshare_core::handshake::caps::MIC_CALIBRATOR == 0 {
            return ERR_UNSUPPORTED;
        }
        self.send_cmd(Cmd::RequestCalibration)
    }

    /// `nativeSetOffsets` (§16.2): range-checked including D23 (`role_offset + nudge ≤
    /// 100 ms`); over the limit → `ERR_INVALID_ARG` and nothing changes. A change of `S` is
    /// applied as one immediate step by the render thread (D22).
    pub fn set_offsets(&self, nudge_us: i32, device_latency_us: i32) -> i32 {
        let cur = *lock(&self.shared.offsets);
        let o = LocalOffsets {
            nudge_us,
            device_latency_us,
            ..cur
        };
        if !crate::peer_audio::offsets_valid(o) {
            return ERR_INVALID_ARG;
        }
        if o != cur {
            self.shared.post_offsets(o);
        }
        OK
    }

    /// The offsets currently requested (diagnostics/tests).
    pub fn offsets(&self) -> LocalOffsets {
        *lock(&self.shared.offsets)
    }

    /// True while a D22 offset step is queued or not yet fully rendered (or a posted change
    /// has not reached the playout yet).
    pub fn offset_step_pending(&self) -> bool {
        let want = *lock(&self.shared.offsets);
        lock(&self.shared.audio)
            .as_ref()
            .is_some_and(|a| a.playout.offset_step_pending() || a.offsets != want)
    }

    /// §16.5 telemetry (no allocation).
    pub fn telemetry(&self, out: &mut [i64; 16]) {
        let sh = &self.shared;
        let c = sh.clock();
        let (ppm, buf_ms, stats, pll_locked) = match lock(&sh.audio).as_ref() {
            Some(a) => (
                a.playout.pll().ppm(),
                a.src.rx().map(|r| r.buffer_ms()).unwrap_or(0),
                a.src.stats(),
                a.playout.pll().locked(),
            ),
            None => (0.0, 0, Default::default(), false),
        };
        *out = [
            i64::from(sh.state.load(Ordering::Acquire)),
            i64::from(sh.role.load(Ordering::Acquire)),
            c.rtt_us,
            c.theta_us.map(|t| t.round() as i64).unwrap_or(0),
            c.sigma_us.round() as i64,
            (ppm * 100.0).round() as i64,
            i64::from(buf_ms),
            i64::from(stats.pkts_received),
            i64::from(stats.fec_recovered),
            i64::from(stats.lost),
            i64::from(stats.late),
            i64::from(
                sh.udp_auth_fail
                    .load(Ordering::Acquire)
                    .saturating_add(sh.chan_stats_auth_fail.load(Ordering::Acquire)),
            ),
            i64::from(c.locked),
            i64::from(pll_locked),
            0,
            i64::from(sh.epoch.load(Ordering::Acquire)),
        ];
    }

    /// PLL diagnostics `(state, seed quality, seed ppm, glitches)` of the current playout, if
    /// any (tests and logs; not part of the JNI ABI).
    pub fn pll_status(
        &self,
    ) -> Option<(
        soundshare_core::pll::PllState,
        Option<soundshare_core::pll::SeedQuality>,
        Option<f64>,
        u64,
    )> {
        lock(&self.shared.audio).as_ref().map(|a| {
            let p = a.playout.pll();
            (p.state(), p.seed_quality(), p.seed_ppm(), p.glitches())
        })
    }

    /// Receiver statistics summed over the session's epochs (diagnostics; not in the ABI).
    pub fn rx_stats(&self) -> Option<soundshare_core::rx::RxStats> {
        lock(&self.shared.audio).as_ref().map(|a| a.src.stats())
    }

    /// `(local playout cursor, receiver read_pos, last PLL e_f µs, last resync kind)` of the
    /// current epoch (diagnostics; not in the ABI).
    pub fn epoch_debug(&self) -> Option<(i64, Option<u64>, f64, String)> {
        lock(&self.shared.audio).as_ref().map(|a| {
            (
                a.src.local_cursor(),
                a.src.rx().map(|r| r.read_pos()),
                a.playout.pll().e_f_us(),
                format!("{:?}", a.last_update.map(|u| (u.resync_kind, u.held))),
            )
        })
    }

    /// Stops everything (bounded joins).
    pub fn shutdown(&self) {
        self.stop_discovery();
        self.disconnect();
    }
}

struct SessionCtx {
    sh: Arc<PeerShared>,
    host: Ipv4Addr,
    code: PairingCode,
    net: u64,
    name: String,
    caps: u16,
    stop: Arc<AtomicBool>,
    clock: Arc<dyn Clock>,
    ports: crate::Ports,
}

/// How one connection ended.
enum End {
    UserStop,
    HostBye(i32),
    /// Handshake failed: never retried automatically (§5.1).
    AuthFailed(i32),
    /// Lost after authentication: may reconnect to the same session.
    Lost(i32),
    Fatal(i32),
}

fn run_session(ctx: SessionCtx, cmds: Receiver<Cmd>) {
    let mut authed: Option<u32> = None;
    let mut attempts = 0u32;
    loop {
        let end = run_connection(&ctx, &cmds, &mut authed);
        teardown_audio(&ctx.sh);
        match end {
            End::UserStop => {
                ctx.sh.set_state(state::DISCONNECTED, OK);
                return;
            }
            End::HostBye(e) | End::AuthFailed(e) | End::Fatal(e) => {
                ctx.sh.set_state(state::DISCONNECTED, e);
                return;
            }
            End::Lost(e) => {
                attempts += 1;
                if authed.is_none() || attempts > 5 {
                    ctx.sh.set_state(state::DISCONNECTED, e);
                    return;
                }
                ctx.sh.set_state(state::CONNECTING, e);
                let wait = Duration::from_millis(500u64 << attempts.min(4));
                let t0 = Instant::now();
                while t0.elapsed() < wait {
                    if ctx.stop.load(Ordering::Acquire) {
                        ctx.sh.set_state(state::DISCONNECTED, OK);
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
            }
        }
    }
}

fn clear_arm(sh: &PeerShared, cal_id: u32) {
    let mut g = lock(&sh.cal);
    if g.as_ref()
        .is_some_and(|a| a.cal_id == cal_id || cal_id == 0)
    {
        *g = None;
    }
}

fn teardown_audio(sh: &PeerShared) {
    *lock(&sh.cal) = None;
    *lock(&sh.audio) = None;
    sh.epoch.store(0, Ordering::Release);
}

fn conn_err_code(e: &ConnError) -> i32 {
    match e {
        ConnError::Timeout => ERR_TIMEOUT,
        _ => ERR_IO,
    }
}

/// Per-connection threads (UDP audio, clock, render), stopped when the connection ends.
struct Workers {
    stop: Arc<AtomicBool>,
    threads: Vec<JoinHandle<()>>,
}

impl Drop for Workers {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        for t in self.threads.drain(..) {
            join_bounded(t, Duration::from_millis(400));
        }
    }
}

fn udp_socket(net: u64, remote: SocketAddrV4) -> std::io::Result<UdpSocket> {
    let s = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0))?;
    crate::sys::bind_fd_to_network(net, s.as_raw_fd())?;
    // connect() also filters: only datagrams from the host's port reach us (§3).
    s.connect(remote)?;
    Ok(s)
}

fn handshake(
    ctx: &SessionCtx,
    reader: &mut FrameReader,
    authed: Option<u32>,
) -> Result<soundshare_core::handshake::Established, End> {
    let deadline = Instant::now() + Duration::from_micros(HANDSHAKE_TIMEOUT_US);
    let mut hs = PeerHandshake::new(&ctx.name, ctx.caps, DeviceKind::Android, ctx.code.clone())
        .map_err(|e| End::Fatal(e.code()))?;
    let ch = hs.client_hello_frame().map_err(|e| End::Fatal(e.code()))?;
    write_frame(reader.stream(), &ch).map_err(|_| End::Lost(ERR_IO))?;
    let body = reader
        .read_frame_until(deadline)
        .map_err(|e| End::AuthFailed(conn_err_code(&e)))?;
    if let Some(sid) = authed {
        // Automatic reconnect only to the session we already authenticated with (§5.1): check
        // before sending any guess.
        if let Ok(sh) = ServerHello::parse(&body) {
            if sh.session_id != sid {
                return Err(End::AuthFailed(ERR_AUTH_FAILED));
            }
        }
    }
    let fail = |f: PeerFailure, r: &FrameReader| {
        if let PeerFailure::SendAndClose(reason) = f {
            let _ = write_frame(r.stream(), &auth_fail_frame(reason));
        }
        End::AuthFailed(f.error_code())
    };
    let auth = match hs.on_server_hello(&body, &mut OsRng) {
        Ok(a) => a,
        Err(f) => return Err(fail(f, reader)),
    };
    write_frame(reader.stream(), &auth).map_err(|_| End::AuthFailed(ERR_IO))?;
    let body = reader
        .read_frame_until(deadline)
        .map_err(|e| End::AuthFailed(conn_err_code(&e)))?;
    hs.on_server_auth(&body).map_err(|f| fail(f, reader))
}

fn run_connection(ctx: &SessionCtx, cmds: &Receiver<Cmd>, authed: &mut Option<u32>) -> End {
    let sh = &ctx.sh;
    // Cancellable, so Stop during a connect returns at once (not after the TCP timeout).
    let stream = match crate::sys::tcp_connect_cancellable(
        SocketAddrV4::new(ctx.host, ctx.ports.ctrl),
        ctx.net,
        Duration::from_secs(5),
        Some(&ctx.stop),
    ) {
        Ok(s) => s,
        Err(_) if ctx.stop.load(Ordering::Acquire) => return End::UserStop,
        Err(e) => {
            let code = match e.kind() {
                std::io::ErrorKind::TimedOut => ERR_TIMEOUT,
                std::io::ErrorKind::PermissionDenied => ERR_NO_NETWORK,
                _ => ERR_IO,
            };
            return if authed.is_some() {
                End::Lost(code)
            } else {
                End::Fatal(code)
            };
        }
    };
    configure_stream(&stream);
    let mut reader = FrameReader::new(stream);
    sh.set_state(state::AUTHENTICATING, OK);
    let est = match handshake(ctx, &mut reader, *authed) {
        Ok(e) => e,
        Err(End::Lost(c)) if authed.is_none() => return End::Fatal(c),
        Err(e) => return e,
    };
    *authed = Some(est.session_id);
    log::info!("connected to the host as peer {}", est.peer_id);
    let chan = match SecureChannel::from_established(Side::Peer, &est) {
        Ok(c) => Arc::new(Mutex::new(c)),
        Err(e) => return End::Fatal(e.code()),
    };
    drop(est);
    sh.role.store(i32::from(ROLE_NONE), Ordering::Release);
    sh.set_state(state::CONNECTED, OK);

    let wstop = Arc::new(AtomicBool::new(false));
    let mut workers = Workers {
        stop: wstop.clone(),
        threads: Vec::new(),
    };
    let audio_sock = udp_socket(ctx.net, SocketAddrV4::new(ctx.host, ctx.ports.audio));
    let clock_sock = udp_socket(ctx.net, SocketAddrV4::new(ctx.host, ctx.ports.clock));
    let (Ok(audio_sock), Ok(clock_sock)) = (audio_sock, clock_sock) else {
        return End::Fatal(ERR_IO);
    };
    {
        let (c, s, st, cl) = (chan.clone(), sh.clone(), wstop.clone(), ctx.clock.clone());
        if let Some(t) = spawn_guarded("ss51-clock", sh.clone(), move || {
            clock_loop(clock_sock, c, s, st, cl)
        }) {
            workers.threads.push(t);
        }
    }
    {
        let (c, s, st, cl) = (chan.clone(), sh.clone(), wstop.clone(), ctx.clock.clone());
        if let Some(t) = spawn_guarded("ss51-audio", sh.clone(), move || {
            audio_loop(audio_sock, c, s, st, cl)
        }) {
            workers.threads.push(t);
        }
    }
    let _ = reader
        .stream()
        .set_read_timeout(Some(Duration::from_millis(100)));
    let mut ctl = Control {
        ctx,
        chan,
        cfg: None,
        pending: None,
        render_started: false,
        last_rx: ctx.clock.now_us(),
        last_ka: 0,
        last_telem: ctx.clock.now_us(),
    };
    let end = ctl.run(&mut reader, cmds, &mut workers, &wstop);
    let _ = reader.stream().shutdown(std::net::Shutdown::Both);
    drop(workers);
    end
}

struct Control<'a> {
    ctx: &'a SessionCtx,
    chan: Arc<Mutex<SecureChannel>>,
    cfg: Option<SessionConfig>,
    /// STREAM_START waiting for the first clock estimate.
    pending: Option<StreamContext>,
    render_started: bool,
    last_rx: u64,
    last_ka: u64,
    last_telem: u64,
}

impl Control<'_> {
    fn send(&self, r: &FrameReader, m: &ControlMsg) -> Result<(), End> {
        let pt = m.encode().map_err(|e| End::Fatal(e.code()))?;
        let frame = lock(&self.chan)
            .seal_ctrl_frame(m.msg_type(), &pt)
            .map_err(|e| End::Fatal(e.code()))?;
        write_frame(r.stream(), &frame).map_err(|_| End::Lost(ERR_IO))
    }

    fn run(
        &mut self,
        r: &mut FrameReader,
        cmds: &Receiver<Cmd>,
        workers: &mut Workers,
        wstop: &Arc<AtomicBool>,
    ) -> End {
        let mut frames = Vec::new();
        loop {
            if self.ctx.stop.load(Ordering::Acquire) {
                let _ = self.send(r, &ControlMsg::Bye { reason: 0 });
                return End::UserStop;
            }
            loop {
                match cmds.try_recv() {
                    Ok(Cmd::RequestRole(role)) => {
                        if let Err(e) = self.send(r, &ControlMsg::RoleRequest { role }) {
                            return e;
                        }
                    }
                    Ok(Cmd::Control(m)) => {
                        if let Err(e) = self.send(r, &m) {
                            return e;
                        }
                    }
                    Ok(Cmd::RequestCalibration) => {
                        if let Err(e) = self.send(r, &ControlMsg::CalRequest) {
                            return e;
                        }
                    }
                    Err(TryRecvError::Empty) => break,
                    Err(TryRecvError::Disconnected) => return End::UserStop,
                }
            }
            let now = self.ctx.clock.now_us();
            if now.saturating_sub(self.last_ka) >= KEEPALIVE_INTERVAL_US {
                self.last_ka = now;
                if let Err(e) = self.send(r, &ControlMsg::Keepalive { mono_us: now }) {
                    return e;
                }
            }
            if now.saturating_sub(self.last_telem) >= 1_000_000 {
                self.last_telem = now;
                let t = self.telemetry_msg();
                if let Err(e) = self.send(r, &ControlMsg::Telemetry(t)) {
                    return e;
                }
            }
            if now.saturating_sub(self.last_rx) >= POST_AUTH_READ_TIMEOUT_US {
                return End::Lost(ERR_TIMEOUT);
            }
            if let Some(p) = self.pending {
                if self.try_begin(p) {
                    self.pending = None;
                }
            }
            frames.clear();
            if let Err(e) = r.poll(&mut frames) {
                return match e {
                    ConnError::Framing => End::Fatal(ERR_IO),
                    other => End::Lost(conn_err_code(&other)),
                };
            }
            for f in frames.drain(..) {
                self.last_rx = self.ctx.clock.now_us();
                let opened = lock(&self.chan).open(StreamId::Ctrl, &f);
                let o = match opened {
                    Ok(o) => o,
                    Err(e) => {
                        // §6.3: on TCP every envelope error is fatal.
                        self.ctx
                            .sh
                            .chan_stats_auth_fail
                            .store(lock(&self.chan).stats().auth_fail, Ordering::Release);
                        return End::Fatal(e.code());
                    }
                };
                let msg = match ControlMsg::parse(Direction::HostToPeer, o.msg_type, &o.plaintext) {
                    Ok(Some(m)) => m,
                    Ok(None) => continue,
                    Err(_) => {
                        let _ = self.send(
                            r,
                            &ControlMsg::Bye {
                                reason: BYE_PROTOCOL_ERROR,
                            },
                        );
                        return End::Fatal(ERR_IO);
                    }
                };
                if let Some(end) = self.handle(r, msg, workers, wstop) {
                    return end;
                }
            }
        }
    }

    fn telemetry_msg(&self) -> Telemetry {
        let sh = &self.ctx.sh;
        let c = sh.clock();
        let (ppm, buf_ms, st) = match lock(&sh.audio).as_ref() {
            Some(a) => (
                a.playout.pll().ppm(),
                a.src.rx().map(|r| r.buffer_ms()).unwrap_or(0),
                a.src.stats(),
            ),
            None => (0.0, 0, Default::default()),
        };
        Telemetry {
            rtt_us: u32::try_from(c.rtt_us.max(0)).unwrap_or(u32::MAX),
            offset_us: c.theta_us.map(|t| t.round() as i64).unwrap_or(0),
            offset_sigma_us: c.sigma_us.clamp(0.0, f64::from(u32::MAX)) as u32,
            pll_ppm_x100: (ppm * 100.0).round() as i32,
            buffer_ms: buf_ms,
            pkts_received: st.pkts_received,
            fec_recovered: st.fec_recovered,
            lost: st.lost,
            late: st.late,
            auth_fail: sh
                .udp_auth_fail
                .load(Ordering::Acquire)
                .saturating_add(lock(&self.chan).stats().auth_fail),
        }
    }

    /// Starts the epoch once θ is known. Returns false to retry later.
    fn try_begin(&mut self, p: StreamContext) -> bool {
        let sh = &self.ctx.sh;
        let Some(theta) = sh.clock().theta_us else {
            return false;
        };
        let Some(cfg) = self.cfg else { return true };
        let now = self.ctx.clock.now_us() as f64;
        let dac = now + sh.out_latency_us.load(Ordering::Acquire) as f64;
        let mut g = lock(&sh.audio);
        let offsets = *lock(&sh.offsets);
        let need_new = g
            .as_ref()
            .map_or(true, |a| a.playout_delay_ms != cfg.playout_delay_ms);
        if need_new {
            *g = Some(PeerAudio::new(cfg.playout_delay_ms, offsets));
        }
        if let Some(a) = g.as_mut() {
            let started = a.begin_epoch(p, dac, theta).is_ok() || {
                // Virtual timeline cannot absorb this epoch: start a fresh playout.
                *a = PeerAudio::new(cfg.playout_delay_ms, offsets);
                a.begin_epoch(p, dac, theta).is_ok()
            };
            if started {
                sh.epoch.store(p.epoch, Ordering::Release);
                sh.set_state(state::STREAMING, OK);
            }
        }
        true
    }

    fn handle(
        &mut self,
        r: &FrameReader,
        msg: ControlMsg,
        workers: &mut Workers,
        wstop: &Arc<AtomicBool>,
    ) -> Option<End> {
        let sh = self.ctx.sh.clone();
        match msg {
            ControlMsg::SessionConfig(c) => {
                self.cfg = Some(c);
            }
            ControlMsg::RoleAssign {
                role,
                role_offset_us,
            } => {
                sh.host_role_offset(role_offset_us);
                log::info!("role assigned: {role} (offset {role_offset_us} µs)");
                sh.role.store(i32::from(role), Ordering::Release);
                sh.sink.emit(Event::RoleChanged {
                    role: i32::from(role),
                    role_offset_us,
                });
            }
            ControlMsg::RoleDenied { reason, .. } => {
                let err = if reason == 1 {
                    ERR_ROLE_TAKEN
                } else {
                    ERR_INVALID_ARG
                };
                sh.sink.emit(Event::StateChanged {
                    state: sh.state.load(Ordering::Acquire),
                    error: err,
                });
            }
            ControlMsg::Roster(entries) => {
                sh.sink.emit(Event::Roster {
                    peer_ids: entries.iter().map(|e| i32::from(e.peer_id)).collect(),
                    roles: entries.iter().map(|e| i32::from(e.role)).collect(),
                    names: entries
                        .iter()
                        .map(|e| soundshare_core::wire::display_safe_name(&e.name))
                        .collect(),
                });
            }
            ControlMsg::StreamStart {
                stream_epoch,
                start_pts_us,
                mode,
            } => {
                let Some(cfg) = self.cfg else {
                    let _ = self.send(
                        r,
                        &ControlMsg::Bye {
                            reason: BYE_PROTOCOL_ERROR,
                        },
                    );
                    return Some(End::Fatal(ERR_INVALID_STATE));
                };
                let c = sh.clock();
                let theta = c.theta_us.unwrap_or(0.0);
                if check_stream_start_plausible(
                    start_pts_us,
                    self.ctx.clock.now_us(),
                    theta,
                    cfg.playout_delay_ms,
                    c.locked,
                )
                .is_err()
                {
                    let _ = self.send(
                        r,
                        &ControlMsg::Bye {
                            reason: BYE_PROTOCOL_ERROR,
                        },
                    );
                    return Some(End::Fatal(ERR_INVALID_STATE));
                }
                if let Some(a) = lock(&sh.audio).as_mut() {
                    a.end_epoch();
                }
                let p = StreamContext {
                    mode,
                    epoch: stream_epoch,
                    start_pts_us,
                };
                if !self.render_started {
                    self.render_started = true;
                    let (s, st) = (sh.clone(), wstop.clone());
                    if let Some(t) =
                        spawn_guarded("ss51-render", sh.clone(), move || render_loop(s, st))
                    {
                        workers.threads.push(t);
                    }
                }
                log::info!(
                    "STREAM_START epoch {stream_epoch} (clock locked: {})",
                    sh.clock().locked
                );
                if !self.try_begin(p) {
                    log::info!("epoch {stream_epoch} waits for the first clock sync");
                    self.pending = Some(p);
                }
            }
            ControlMsg::StreamStop { stream_epoch, .. } => {
                if self.pending.is_some_and(|p| p.epoch == stream_epoch) {
                    self.pending = None;
                }
                let mut g = lock(&sh.audio);
                if let Some(a) = g.as_mut() {
                    if a.epoch == Some(stream_epoch) {
                        a.end_epoch();
                        drop(g);
                        sh.epoch.store(0, Ordering::Release);
                        sh.set_state(state::CONNECTED, OK);
                    }
                }
            }
            ControlMsg::CalArm {
                cal_id,
                capture_start_pts_us,
                capture_ms,
                slots,
            } => {
                let theta = sh.clock().theta_us;
                let arm = crate::peer_cal::ArmInfo::new(
                    cal_id,
                    capture_start_pts_us,
                    capture_ms,
                    slots.clone(),
                    theta,
                );
                let chirps: Option<Vec<i64>> = theta.and_then(|t| {
                    slots
                        .iter()
                        .map(|s| soundshare_core::cal_analysis::host_us_to_local_ns(s.1, t))
                        .collect()
                });
                match (arm, chirps) {
                    (Some(arm), Some(chirps)) => {
                        let start = arm.start_local_ns;
                        *lock(&sh.cal) = Some(arm);
                        sh.set_state(state::CALIBRATING, OK);
                        sh.sink.emit(Event::CalibrationArm {
                            cal_id: cal_id as i32,
                            capture_start_mono_ns: start,
                            duration_ms: i32::from(capture_ms),
                            roles: slots.iter().map(|s| i32::from(s.0)).collect(),
                            chirp_mono_ns: chirps,
                        });
                    }
                    _ => {
                        // Clock not synchronized: the capture could not be placed.
                        if let Err(e) = self.send(
                            r,
                            &ControlMsg::CalAbort {
                                cal_id,
                                reason: crate::peer_cal::ABORT_MIC_ERROR,
                            },
                        ) {
                            return Some(e);
                        }
                    }
                }
            }
            ControlMsg::CalResult {
                cal_id,
                role_offset_us,
                status,
            } => {
                if status == 0 {
                    sh.host_role_offset(role_offset_us);
                }
                clear_arm(&sh, cal_id);
                sh.sink.emit(Event::CalibrationResult {
                    cal_id: cal_id as i32,
                    role_offset_us,
                    status: i32::from(status),
                });
                self.restore_state();
            }
            ControlMsg::CalAbort { cal_id, reason } => {
                clear_arm(&sh, cal_id);
                sh.sink.emit(Event::CalibrationResult {
                    cal_id: cal_id as i32,
                    role_offset_us: lock(&sh.offsets).role_offset_us,
                    status: CAL_STATUS_ABORT_BASE + i32::from(reason),
                });
                self.restore_state();
            }
            ControlMsg::Bye { reason } => {
                return Some(End::HostBye(match reason {
                    0 | 1 => OK,
                    2 => ERR_INVALID_STATE,
                    _ => ERR_IO,
                }));
            }
            ControlMsg::Keepalive { .. } => {}
            // Peer→host types never parse in this direction.
            _ => {}
        }
        None
    }

    fn restore_state(&self) {
        let sh = &self.ctx.sh;
        let st = if sh.epoch.load(Ordering::Acquire) != 0 {
            state::STREAMING
        } else {
            state::CONNECTED
        };
        sh.set_state(st, OK);
    }
}

/// `onCalibrationResult.status` for CAL_ABORT: this base plus the abort reason (1..4).
pub const CAL_STATUS_ABORT_BASE: i32 = 16;

fn is_timeout(e: &std::io::Error) -> bool {
    matches!(
        e.kind(),
        std::io::ErrorKind::WouldBlock
            | std::io::ErrorKind::TimedOut
            | std::io::ErrorKind::Interrupted
    )
}

fn clock_loop(
    sock: UdpSocket,
    chan: Arc<Mutex<SecureChannel>>,
    sh: Arc<PeerShared>,
    stop: Arc<AtomicBool>,
    clock: Arc<dyn Clock>,
) {
    let mut client = ClockClient::new(KalmanParams::default(), clock.now_us());
    let mut buf = [0u8; UDP_RECV_BUF];
    while !stop.load(Ordering::Acquire) {
        let now = clock.now_us();
        if let Some(req) = client.poll(now) {
            let sealed = lock(&chan).seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode());
            if let Ok(d) = sealed {
                let _ = sock.send(&d);
            }
        }
        let wait = client.period_us(now).clamp(5_000, 50_000);
        let _ = sock.set_read_timeout(Some(Duration::from_micros(wait)));
        match sock.recv(&mut buf) {
            Ok(n) => {
                let t4 = clock.now_us();
                if n > UDP_MAX_DATAGRAM {
                    continue;
                }
                let Some(d) = buf.get(..n) else { continue };
                let opened = lock(&chan).open(StreamId::Clock, d);
                match opened {
                    Ok(o) if o.msg_type == MSG_CLOCK_RESP => {
                        if let Ok(resp) = ClockResp::parse(&o.plaintext) {
                            if client.on_response(&resp, t4).is_some() {
                                let f = client.filter();
                                *lock(&sh.clock) = ClockSnap {
                                    theta_us: f.offset_us(),
                                    sigma_us: f.sigma_us(),
                                    skew_ppm: f.skew_ppm(),
                                    locked: f.locked(),
                                    rtt_us: f.last_rtt_us(),
                                };
                            }
                        }
                    }
                    Err(soundshare_core::Error::BadTag) => {
                        sh.udp_auth_fail.fetch_add(1, Ordering::AcqRel);
                    }
                    _ => {}
                }
            }
            Err(e) if is_timeout(&e) => {}
            Err(_) => std::thread::sleep(Duration::from_millis(50)),
        }
    }
}

fn audio_loop(
    sock: UdpSocket,
    chan: Arc<Mutex<SecureChannel>>,
    sh: Arc<PeerShared>,
    stop: Arc<AtomicBool>,
    clock: Arc<dyn Clock>,
) {
    let _ = sock.set_read_timeout(Some(Duration::from_millis(100)));
    let mut buf = [0u8; UDP_RECV_BUF];
    let mut last_sub = 0u64;
    let mut logged_first = false;
    while !stop.load(Ordering::Acquire) {
        let now = clock.now_us();
        if last_sub == 0 || now.saturating_sub(last_sub) >= SUBSCRIBE_INTERVAL_US {
            last_sub = now.max(1);
            let delay = lock(&sh.audio)
                .as_ref()
                .map(|a| a.playout_delay_ms)
                .unwrap_or(150);
            let sub = AudioSubscribe {
                stream_epoch: 0,
                recv_buffer_ms: delay.saturating_add(100),
            };
            if let Ok(d) = lock(&chan).seal(StreamId::Audio, MSG_AUDIO_SUBSCRIBE, &sub.encode()) {
                let _ = sock.send(&d);
            }
        }
        match sock.recv(&mut buf) {
            Ok(n) => {
                if n > UDP_MAX_DATAGRAM {
                    continue;
                }
                let Some(d) = buf.get(..n) else { continue };
                let opened = lock(&chan).open(StreamId::Audio, d);
                match opened {
                    Ok(o) => {
                        let mut g = lock(&sh.audio);
                        if let Some(a) = g.as_mut() {
                            match o.msg_type {
                                MSG_AUDIO_DATA => {
                                    if let Some(rx) = a.rx_for_data(&o.plaintext) {
                                        rx.on_data_plaintext(&o.plaintext);
                                        if !logged_first {
                                            logged_first = true;
                                            log::info!("first audio packet received");
                                        }
                                    }
                                }
                                MSG_AUDIO_PARITY => {
                                    if let Some(rx) = a.src.rx_mut() {
                                        rx.on_parity_plaintext(&o.plaintext);
                                    }
                                }
                                _ => {}
                            }
                        }
                    }
                    Err(soundshare_core::Error::BadTag) => {
                        sh.udp_auth_fail.fetch_add(1, Ordering::AcqRel);
                    }
                    Err(_) => {}
                }
            }
            Err(e) if is_timeout(&e) => {}
            Err(_) => std::thread::sleep(Duration::from_millis(50)),
        }
    }
}

const RENDER_BLOCK: usize = 96;
const TS_POLL_NS: i64 = 100_000_000;

/// Render thread: owns the (non-`Send`) AAudio stream for its whole life.
fn render_loop(sh: Arc<PeerShared>, stop: Arc<AtomicBool>) {
    let mut gate = TsGate::new();
    let mut first_open = true;
    let mut out_gen: u64 = 0;
    let (offset_tx, offset_rx) = std::sync::mpsc::sync_channel::<LocalOffsets>(32);
    *lock(&sh.offset_cmd) = Some(offset_tx);
    let _clear = ClearOnDrop(&sh);
    let mut buf = [0f32; RENDER_BLOCK];
    let mut last_log_ns = 0i64;
    'reopen: while !stop.load(Ordering::Acquire) {
        #[cfg(not(target_os = "android"))]
        let opened = AudioOut::open_tapped(lock(&sh.tap).clone());
        #[cfg(target_os = "android")]
        let opened = AudioOut::open();
        let out = match opened {
            Ok(o) => o,
            Err(code) => {
                log::warn!("audio output (AAudio) open failed: code {code}");
                sh.sink.emit(Event::StateChanged {
                    state: sh.state.load(Ordering::Acquire),
                    error: code,
                });
                for _ in 0..50 {
                    if stop.load(Ordering::Acquire) {
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
                continue;
            }
        };
        gate.reset();
        out_gen += 1;
        log::info!("audio output opened (burst {} frames)", out.burst_frames());
        if !first_open {
            if let Some(a) = lock(&sh.audio).as_mut() {
                // Stream re-open (fault, route change): re-seed the PLL (§11.2.1).
                a.playout.start_seeding();
            }
        }
        first_open = false;
        let target_fill = (out.burst_frames() * 2).max(960);
        let mut next_ts = crate::sys::mono_ns() + TS_POLL_NS;
        while !stop.load(Ordering::Acquire) {
            while out.ring.len() + RENDER_BLOCK <= target_fill {
                // D22: offset changes take effect before the next block (§16.10).
                // Commands are drained; the latest requested value (`offsets`) is applied, which
                // also covers a command dropped on a full channel.
                while offset_rx.try_recv().is_ok() {}
                let want = *lock(&sh.offsets);
                {
                    let mut g = lock(&sh.audio);
                    if let Some(a) = g.as_mut() {
                        if a.offsets != want && a.apply_offset_step(want).is_err() {
                            // Validated before posting, so this cannot happen; never retry forever.
                            log::warn!("offset change rejected by the playout");
                            a.set_offsets(want);
                        }
                    }
                    match g.as_mut() {
                        Some(a) => {
                            if a.bound_out != out_gen {
                                // First render of this playout into this ring (see bound_out).
                                a.frame_off = i64::try_from(a.playout.frames_rendered())
                                    .unwrap_or(i64::MAX)
                                    - i64::try_from(out.ring.written()).unwrap_or(i64::MAX);
                                a.bound_out = out_gen;
                            }
                            a.render(&mut buf);
                        }
                        None => buf.fill(0.0),
                    }
                }
                out.ring.push(&buf);
            }
            let now = crate::sys::mono_ns();
            if now >= next_ts {
                next_ts = now + TS_POLL_NS;
                let ts = out.timestamp();
                let now_ns = crate::sys::mono_ns();
                let dev = out.counters.device_frames.load(Ordering::Acquire);
                match gate.check(ts, now_ns, dev) {
                    TsVerdict::Accept((fp, t)) => {
                        // Latency from "rendered now" to presentation, for epoch alignment.
                        let ahead = dev.saturating_sub(fp) + out.ring.len() as u64;
                        let lat_us = ahead as f64 / 0.048 + ((t - now_ns) as f64 / 1000.0);
                        sh.out_latency_us
                            .store(lat_us.clamp(0.0, 1e6) as u64, Ordering::Release);
                        poll_pll(&sh, &out, out_gen, fp, t);
                    }
                    TsVerdict::Reject => {
                        if now_ns - last_log_ns > 5_000_000_000 {
                            last_log_ns = now_ns;
                            log::warn!(
                                "AAudio timestamp rejected ({} total)",
                                gate.rejected_total()
                            );
                        }
                    }
                    TsVerdict::Reopen => {
                        log::warn!("50 consecutive AAudio timestamp rejections: reopening stream");
                        continue 'reopen;
                    }
                }
            }
            if out.is_disconnected() {
                log::warn!("AAudio stream disconnected: reopening");
                continue 'reopen;
            }
            std::thread::sleep(Duration::from_millis(2));
        }
    }
}

/// Removes the render thread's offset-command sender when the thread ends.
struct ClearOnDrop<'a>(&'a PeerShared);

impl Drop for ClearOnDrop<'_> {
    fn drop(&mut self) {
        *lock(&self.0.offset_cmd) = None;
    }
}

fn poll_pll(sh: &PeerShared, out: &AudioOut, out_gen: u64, fp: u64, t_ns: i64) {
    let Some(ring_idx) = out.counters.ring_index_at(fp) else {
        return;
    };
    let c = sh.clock();
    let Some(theta) = c.theta_us else { return };
    let skew = c.locked.then_some(c.skew_ppm);
    let mut g = lock(&sh.audio);
    let Some(a) = g.as_mut() else { return };
    if a.epoch.is_none() || a.bound_out != out_gen {
        return;
    }
    let pf = i64::try_from(ring_idx)
        .unwrap_or(i64::MAX)
        .saturating_add(a.frame_off);
    let Ok(pf) = u64::try_from(pf) else { return };
    let sched = a.sched;
    if let Some(u) = a.playout.on_timestamp(pf, t_ns, theta, skew, &sched) {
        a.last_update = Some(u);
    }
}

#[cfg(test)]
mod offset_tests {
    use super::*;
    use crate::events::NullSink;
    use soundshare_core::audio::Mode;

    fn engine() -> PeerEngine {
        PeerEngine::new("t", 0x3f, Arc::new(NullSink)).unwrap_or_else(|_| panic!("peer"))
    }

    #[test]
    fn set_offsets_rejects_over_the_d23_limit_and_changes_nothing() {
        let p = engine();
        assert_eq!(p.set_offsets(50_001, 0), ERR_INVALID_ARG);
        assert_eq!(p.set_offsets(0, 200_001), ERR_INVALID_ARG);
        assert_eq!(p.set_offsets(4_000, 12_000), OK);
        p.shared.host_role_offset(95_000);
        assert_eq!(p.offsets().nudge_us, 4_000, "95 + 4 ms still fits");
        // 95 ms + 6 ms > 100 ms: refused, previous values kept.
        assert_eq!(p.set_offsets(6_000, 12_000), ERR_INVALID_ARG);
        assert_eq!(
            p.offsets(),
            LocalOffsets {
                role_offset_us: 95_000,
                nudge_us: 4_000,
                device_latency_us: 12_000
            }
        );
        assert_eq!(p.set_offsets(5_000, 12_000), OK);
    }

    #[test]
    fn extreme_offset_inputs_are_rejected_without_panic() {
        let p = engine();
        assert_eq!(p.set_offsets(1_000, 2_000), OK);
        let before = p.offsets();
        assert_eq!(
            p.set_offsets(0, -1),
            ERR_INVALID_ARG,
            "negative device latency"
        );
        for v in [i32::MIN, i32::MIN + 1, i32::MAX, i32::MAX - 1] {
            assert_eq!(p.set_offsets(v, 0), ERR_INVALID_ARG, "nudge {v}");
            assert_eq!(p.set_offsets(0, v), ERR_INVALID_ARG, "device latency {v}");
            assert_eq!(p.set_offsets(v, v), ERR_INVALID_ARG, "both {v}");
            // Host-driven role offsets out of range (the wire parser already rejects them)
            // are ignored too, with no overflow in the D23 reduction.
            p.shared.host_role_offset(v);
            assert_eq!(p.offsets(), before, "value {v}: nothing changed");
        }
        assert_eq!(p.set_offsets(-50_000, 200_000), OK, "still usable");
    }

    #[test]
    fn host_driven_change_reduces_the_nudge_first() {
        let p = engine();
        assert_eq!(p.set_offsets(8_000, 0), OK);
        p.shared.host_role_offset(97_000);
        assert_eq!(
            p.offsets().nudge_us,
            3_000,
            "nudge' = min(nudge, 100 000 − role)"
        );
        assert_eq!(p.offsets().role_offset_us, 97_000);
        // A negative nudge is never raised.
        assert_eq!(p.set_offsets(-2_000, 0), OK);
        p.shared.host_role_offset(100_000);
        assert_eq!(p.offsets().nudge_us, -2_000);
    }

    #[test]
    fn render_thread_applies_offset_commands_as_one_step() {
        let p = engine();
        let sh = p.shared.clone();
        // Before playback exists, only the schedule is updated.
        *lock(&sh.audio) = Some(PeerAudio::new(150, LocalOffsets::default()));
        assert_eq!(p.set_offsets(1_000, 0), OK);
        assert_eq!(
            lock(&sh.audio).as_ref().map(|a| a.sched.nudge_us),
            Some(1_000)
        );
        // Start playback: an epoch plus the render thread (null sink).
        let now = crate::sys::mono_ns() / 1000;
        if let Some(a) = lock(&sh.audio).as_mut() {
            let ctx = StreamContext {
                mode: Mode::Pcm16,
                epoch: 1,
                start_pts_us: now as u64,
            };
            assert!(a.begin_epoch(ctx, now as f64, 0.0).is_ok());
        }
        let stop = Arc::new(AtomicBool::new(false));
        let (s2, st2) = (sh.clone(), stop.clone());
        let t = std::thread::spawn(move || render_loop(s2, st2));
        let t0 = Instant::now();
        while lock(&sh.offset_cmd).is_none() && t0.elapsed() < Duration::from_secs(2) {
            std::thread::sleep(Duration::from_millis(5));
        }
        let rendered_before = lock(&sh.audio)
            .as_ref()
            .map_or(0, |a| a.playout.frames_rendered());
        // A calibration result of +7.3 ms: posted to the render thread, applied before its next
        // block as one crossfaded insert of 350 samples.
        sh.host_role_offset(7_300);
        let t0 = Instant::now();
        let mut saw_pending = false;
        loop {
            {
                let g = lock(&sh.audio);
                let a = g.as_ref().unwrap_or_else(|| panic!("audio"));
                saw_pending |= a.playout.offset_step_pending();
                if a.offsets.role_offset_us == 7_300 && !a.playout.offset_step_pending() {
                    assert_eq!(a.sched.role_offset_us, 7_300);
                    assert_eq!(a.sched.nudge_us, 1_000);
                    assert!(a.playout.frames_rendered() > rendered_before);
                    break;
                }
            }
            assert!(t0.elapsed() < Duration::from_secs(3), "step not applied");
            std::thread::sleep(Duration::from_millis(1));
        }
        assert!(saw_pending || !p.offset_step_pending());
        assert!(!p.offset_step_pending());
        // A nudge from Java while playing goes the same way.
        assert_eq!(p.set_offsets(-4_000, 0), OK);
        let t0 = Instant::now();
        while p.offset_step_pending() && t0.elapsed() < Duration::from_secs(3) {
            std::thread::sleep(Duration::from_millis(1));
        }
        assert_eq!(
            lock(&sh.audio).as_ref().map(|a| a.sched.nudge_us),
            Some(-4_000)
        );
        stop.store(true, Ordering::Release);
        let _ = t.join();
        assert!(
            lock(&sh.offset_cmd).is_none(),
            "sender cleared when the thread ends"
        );
    }
}
