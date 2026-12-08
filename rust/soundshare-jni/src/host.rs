//! Host engine core (SPEC §2, §5-§10, §12, §16.8): pairing policy, roles, encrypted control,
//! per-peer audio fan-out, clock responder, discovery replies, the file source (Phase 2) and the
//! capture source behind `nativeHostSubmitPcm` (drift-corrected by core's `capture_clock`).
//!
//! Sans-I/O: time comes from an injected [`Clock`] and bytes leave through [`PeerLink`], so the
//! socket shell (`host_io`) and the deterministic tests (JCF1-JCF3) drive the same code.

use std::collections::{BTreeMap, VecDeque};
use std::net::{Ipv4Addr, SocketAddrV4};
use std::sync::{Arc, Mutex, MutexGuard};

use rand_core::OsRng;
use soundshare_core::audio::{Mode, MSG_AUDIO_SUBSCRIBE};
use soundshare_core::cal_analysis::offsets_from_report;
use soundshare_core::calib::CalSchedule;
use soundshare_core::capture_clock::{CaptureClockParams, CaptureDriftCorrector, BLOCK_FRAMES};
use soundshare_core::clock::{ClockReq, ClockResponder, MSG_CLOCK_REQ, MSG_CLOCK_RESP};
use soundshare_core::control::{ControlMsg, SessionConfig, Telemetry};
use soundshare_core::discovery::{parse_request, Reply};
use soundshare_core::dsp::chain::{HostChain, HostChainConfig, RoleOutputs};
use soundshare_core::dsp::Frame6;
use soundshare_core::envelope::{peek_datagram, Direction, SecureChannel, Side, StreamId};
use soundshare_core::error::code::*;
use soundshare_core::error::AuthFailReason;
use soundshare_core::handshake::{caps, Established, HostHandshake};
use soundshare_core::limits::{
    KEEPALIVE_INTERVAL_US, NUM_ROLES, PLAYOUT_DELAY_MS_DEFAULT, POST_AUTH_READ_TIMEOUT_US,
    PROTO_VER, ROLE_NONE, STREAM_START_LEAD_US,
};
use soundshare_core::net::{DiscoveryLimiter, TagFailGuard, UdpDestination};
use soundshare_core::pairing::{AcceptDecision, PairingPolicy};
use soundshare_core::roles::{DenyReason, RoleTable};
use soundshare_core::source::{FileSource, SourceBlock, SourceSrc};
use soundshare_core::tx::{OutPacket, Packetizer};

use crate::cal_inject::CalInjection;
use crate::clock::Clock;
use crate::events::{peer_event, state, Event, EventSink};
use crate::fault::ClockFaultMonitor;

/// Transport to one authenticated peer.
pub trait PeerLink: Send + Sync {
    /// Sends one complete TCP 5010 frame. `false` = the connection is broken.
    fn send_ctrl(&self, frame: &[u8]) -> bool;
    /// Sends one UDP 5011/5012 datagram to `to`.
    fn send_udp(&self, stream: StreamId, to: SocketAddrV4, dgram: &[u8]) -> bool;
    /// Closes the TCP connection (the connection thread then ends).
    fn close(&self);
}

/// `nativeCreateHost` parameters.
#[derive(Debug, Clone)]
pub struct HostConfig {
    pub name: String,
    pub mode: Mode,
    pub bass_mgmt: bool,
    pub upmix: bool,
}

/// STREAM_STOP reasons (§7).
pub mod stop_reason {
    pub const USER: u8 = 0;
    pub const SOURCE_ENDED: u8 = 1;
    pub const ERROR: u8 = 2;
    pub const RECONFIGURE: u8 = 3;
}

struct HostPeer {
    ip: Ipv4Addr,
    name: String,
    chan: SecureChannel,
    link: Arc<dyn PeerLink>,
    dest: UdpDestination,
    clock_dest: Option<SocketAddrV4>,
    responder: ClockResponder,
    last_rx_us: u64,
    last_ka_us: u64,
    role_offset_us: i32,
    telemetry: Option<Telemetry>,
    /// CLIENT_HELLO caps (MIC_CALIBRATOR gates calibration, §13).
    caps: u16,
    /// One-shot diagnostics (logcat): first AUDIO_SUBSCRIBE seen / "no subscribe" warned.
    logged_subscribe: bool,
    warned_no_subscribe: bool,
}

struct FileFeed {
    src: FileSource,
    conv: Option<SourceSrc>,
    fifo: [VecDeque<i32>; NUM_ROLES],
    /// Paused by the host user: the epoch keeps running on digital silence, so speakers stay
    /// locked, and the file resumes where it stopped.
    paused: bool,
    /// File frames packetized so far (wire rate, 48 kHz): the playback position.
    played: u64,
    /// The file's length at the wire rate, if its container declares one.
    total: Option<u64>,
}

struct CaptureFeed {
    corrector: CaptureDriftCorrector,
    channels: usize,
    frames_submitted: u64,
    monitor: ClockFaultMonitor,
    pull_buf: Vec<f64>,
}

enum Feed {
    File(Box<FileFeed>),
    Capture(Box<CaptureFeed>),
    /// Digital silence paced by CLOCK_MONOTONIC: carries a calibration when no source plays
    /// (or after a file ended mid-calibration). Ends once the calibration is over.
    Silence,
}

/// CAL_ABORT reasons (§7), as used by both hosts (§13):
/// refusals carry `cal_id 0` with BUSY (busy, no stream, no assigned roles) or MIC_ERROR (the
/// requester has no MIC_CALIBRATOR); TIMEOUT = the report deadline passed; USER = the setup
/// changed mid-calibration (a slot peer left, roles changed, or the stream stopped before the
/// capture ended).
pub mod abort_reason {
    pub const BUSY: u8 = 1;
    pub const TIMEOUT: u8 = 2;
    pub const MIC_ERROR: u8 = 3;
    pub const USER: u8 = 4;
}

/// `capture_start − start_pts` is rounded up to a multiple of this (6 samples), so every chirp
/// and the silence window start exactly on a sample (no up-to-20.8 µs quantization per role).
pub const CAL_ALIGN_US: u64 = 125;

/// The §13 schedule for an epoch starting at `start_pts_us`: `capture_start = now + 1.5 s`,
/// rounded up (by < 125 µs) so that `capture_start − start_pts` is a multiple of 125 µs.
pub fn aligned_schedule(
    now_us: u64,
    start_pts_us: u64,
    slots: usize,
) -> soundshare_core::Result<CalSchedule> {
    let base = now_us
        .checked_add(soundshare_core::limits::CAL_ARM_LEAD_US)
        .ok_or(soundshare_core::Error::InvalidArg(
            "host_now_us out of range",
        ))?;
    let rem = base.saturating_sub(start_pts_us) % CAL_ALIGN_US;
    let start = if base > start_pts_us && rem != 0 {
        base + (CAL_ALIGN_US - rem)
    } else {
        base
    };
    CalSchedule::from_start(start, slots)
}

/// `onCalibrationResult.status` for an abort: this base plus the reason (as on the peer).
pub const CAL_STATUS_ABORT_BASE: i32 = 16;

/// One running host calibration (§13).
struct CalSession {
    cal_id: u32,
    calibrator: u8,
    epoch: u32,
    sched: CalSchedule,
    /// CAL_ARM `(role, chirp_pts_us)`, role-index order.
    arm_slots: Vec<(u8, u64)>,
    /// `(role, peer_id)` holding each slot role at arm time.
    slot_peers: Vec<(u8, u8)>,
    inject: CalInjection,
}

struct Stream {
    epoch: u32,
    start_pts_us: u64,
    mode: Mode,
    packetizers: Vec<Packetizer>,
    chain: HostChain,
    chain_cfg: HostChainConfig,
    produced: u64,
    feed: Feed,
}

struct HostState {
    cfg: SessionConfig,
    policy: Option<PairingPolicy>,
    roles: RoleTable,
    peers: BTreeMap<u8, HostPeer>,
    stream: Option<Stream>,
    next_epoch: u32,
    capture_faulted: bool,
    state: i32,
    discovery: DiscoveryLimiter,
    tag_guard: TagFailGuard,
    cal: Option<CalSession>,
    next_cal_id: u32,
    #[cfg(test)]
    fault_script: Option<VecDeque<bool>>,
    #[cfg(test)]
    fault_log: Vec<bool>,
}

/// Host engine core. All methods are callable from any thread; none blocks on I/O while
/// holding the state lock except bounded `PeerLink` writes.
pub struct HostCore {
    cfg: HostConfig,
    sink: Arc<dyn EventSink>,
    clock: Arc<dyn Clock>,
    st: Mutex<HostState>,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

/// Host capabilities announced in SERVER_HELLO.
pub const HOST_CAPS: u16 = caps::PCM16 | caps::PCM24 | caps::FLAC16 | caps::FLAC24;

const FILE_LEAD_US: u64 = 10_000;
const MAX_DECODES_PER_TICK: usize = 32;

impl HostCore {
    pub fn new(
        cfg: HostConfig,
        sink: Arc<dyn EventSink>,
        clock: Arc<dyn Clock>,
    ) -> Result<Self, i32> {
        if cfg.name.len() > soundshare_core::limits::NAME_MAX {
            return Err(ERR_INVALID_ARG);
        }
        let sc = SessionConfig::new(cfg.mode, PLAYOUT_DELAY_MS_DEFAULT, cfg.bass_mgmt, cfg.upmix);
        Ok(Self {
            cfg,
            sink,
            clock,
            st: Mutex::new(HostState {
                cfg: sc,
                policy: None,
                roles: RoleTable::new(),
                peers: BTreeMap::new(),
                stream: None,
                next_epoch: 1,
                capture_faulted: false,
                state: state::IDLE,
                discovery: DiscoveryLimiter::default(),
                tag_guard: TagFailGuard::default(),
                cal: None,
                next_cal_id: 1,
                #[cfg(test)]
                fault_script: None,
                #[cfg(test)]
                fault_log: Vec::new(),
            }),
        })
    }

    pub fn now_us(&self) -> u64 {
        self.clock.now_us()
    }

    fn set_state(&self, st: &mut HostState, s: i32, err: i32) {
        st.state = s;
        self.sink.emit(Event::StateChanged {
            state: s,
            error: err,
        });
    }

    pub fn is_hosting(&self) -> bool {
        lock(&self.st).policy.is_some()
    }

    /// `nativeHostStart` (after sockets are bound): new session ID and pairing code. Called
    /// again while hosting it re-arms a capture source stopped by the clock-fault rule (§16.8).
    pub fn begin_hosting(&self) -> i32 {
        let mut st = lock(&self.st);
        st.capture_faulted = false;
        if st.policy.is_some() {
            return OK;
        }
        let policy = PairingPolicy::new(&mut OsRng);
        let code = policy.code().to_display_string();
        st.policy = Some(policy);
        self.sink.emit(Event::PairingCode(code));
        self.set_state(&mut st, state::HOST_LISTENING, OK);
        OK
    }

    /// `nativeHostStop`: ends the stream, says BYE to every peer and forgets the session.
    pub fn end_hosting(&self) {
        let mut st = lock(&self.st);
        if st.stream.is_some() {
            self.stop_stream_locked(&mut st, stop_reason::USER);
        }
        let ids: Vec<u8> = st.peers.keys().copied().collect();
        for id in ids {
            self.send_ctrl_locked(&mut st, id, &ControlMsg::Bye { reason: 1 });
            if let Some(p) = st.peers.remove(&id) {
                p.link.close();
            }
            st.roles.remove_peer(id);
        }
        st.policy = None;
        st.capture_faulted = false;
        if st.state != state::IDLE {
            self.set_state(&mut st, state::IDLE, OK);
        }
    }

    pub fn session_id(&self) -> Option<u32> {
        lock(&self.st)
            .policy
            .as_ref()
            .map(PairingPolicy::session_id)
    }

    // ---------------------------------------------------------------- handshake support

    /// Admission control on `accept()` (§5.5, §14).
    pub fn admit(&self, ip: Ipv4Addr) -> bool {
        let now = self.now_us();
        let mut st = lock(&self.st);
        match st.policy.as_mut() {
            Some(p) => p.on_accept(ip, now) == AcceptDecision::Proceed,
            None => false,
        }
    }

    /// Must follow every successful [`Self::admit`].
    pub fn handshake_ended(&self, ip: Ipv4Addr) {
        if let Some(p) = lock(&self.st).policy.as_mut() {
            p.handshake_ended(ip);
        }
    }

    /// A handshake bound to the current session and code.
    pub fn new_handshake(&self) -> Option<HostHandshake> {
        let st = lock(&self.st);
        let p = st.policy.as_ref()?;
        HostHandshake::new(p.session_id(), HOST_CAPS, &self.cfg.name, p.code()).ok()
    }

    pub fn reserve_peer_id(&self) -> Result<u8, AuthFailReason> {
        match lock(&self.st).policy.as_mut() {
            Some(p) => p.reserve_peer_id(),
            None => Err(AuthFailReason::NotPairing),
        }
    }

    pub fn release_peer_id(&self, id: u8) {
        if let Some(p) = lock(&self.st).policy.as_mut() {
            p.release_peer_id(id);
        }
    }

    /// One failed key confirmation (`AUTH_FAIL BAD_MAC`): rotation and IP bans (§5.1).
    pub fn on_confirm_failure(&self, ip: Ipv4Addr, peer_id: u8) {
        let now = self.now_us();
        let mut st = lock(&self.st);
        let Some(p) = st.policy.as_mut() else { return };
        let out = p.on_confirm_failure(ip, now, &mut OsRng);
        let code = out.rotated.then(|| p.code().to_display_string());
        drop(st);
        if let Some(c) = code {
            self.sink.emit(Event::PairingCode(c));
        }
        self.sink.emit(Event::PeerEvent {
            peer_id: i32::from(peer_id),
            event: peer_event::AUTH_FAILED,
            role: i32::from(ROLE_NONE),
            name: String::new(),
        });
    }

    /// Registers an authenticated peer and sends SESSION_CONFIG, ROLE_ASSIGN (standby),
    /// ROSTER and, if streaming, STREAM_START (§7).
    pub fn attach_peer(
        &self,
        est: &Established,
        ip: Ipv4Addr,
        link: Arc<dyn PeerLink>,
    ) -> Result<u8, i32> {
        let chan = SecureChannel::from_established(Side::Host, est).map_err(|e| e.code())?;
        let now = self.now_us();
        let mut st = lock(&self.st);
        let id = est.peer_id;
        let marked = st.policy.as_mut().is_some_and(|p| p.mark_authenticated(id));
        if !marked {
            return Err(ERR_INVALID_STATE);
        }
        let name = soundshare_core::wire::display_safe_name(&est.remote_name);
        st.roles.add_peer(id, &name);
        st.peers.insert(
            id,
            HostPeer {
                ip,
                name: name.clone(),
                chan,
                link,
                dest: UdpDestination::new(ip),
                clock_dest: None,
                responder: ClockResponder::default(),
                last_rx_us: now,
                last_ka_us: now,
                role_offset_us: 0,
                telemetry: None,
                caps: est.remote_caps,
                logged_subscribe: false,
                warned_no_subscribe: false,
            },
        );
        log::info!("peer {id} joined ({} connected)", st.peers.len());
        let cfg = st.cfg;
        self.send_ctrl_locked(&mut st, id, &ControlMsg::SessionConfig(cfg));
        self.send_ctrl_locked(
            &mut st,
            id,
            &ControlMsg::RoleAssign {
                role: ROLE_NONE,
                role_offset_us: 0,
            },
        );
        if let Some(s) = st.stream.as_ref() {
            let m = ControlMsg::StreamStart {
                stream_epoch: s.epoch,
                start_pts_us: s.start_pts_us,
                mode: s.mode,
            };
            self.send_ctrl_locked(&mut st, id, &m);
        }
        self.broadcast_roster_locked(&mut st);
        drop(st);
        self.sink.emit(Event::PeerEvent {
            peer_id: i32::from(id),
            event: peer_event::JOINED,
            role: i32::from(ROLE_NONE),
            name,
        });
        Ok(id)
    }

    // ---------------------------------------------------------------- control plane

    fn send_ctrl_locked(&self, st: &mut HostState, id: u8, m: &ControlMsg) -> bool {
        let Some(p) = st.peers.get_mut(&id) else {
            return false;
        };
        let Ok(pt) = m.encode() else { return false };
        match p.chan.seal_ctrl_frame(m.msg_type(), &pt) {
            Ok(f) => p.link.send_ctrl(&f),
            Err(_) => false,
        }
    }

    fn broadcast_locked(&self, st: &mut HostState, m: &ControlMsg) {
        let ids: Vec<u8> = st.peers.keys().copied().collect();
        for id in ids {
            self.send_ctrl_locked(st, id, m);
        }
    }

    fn broadcast_roster_locked(&self, st: &mut HostState) {
        let roster = st.roles.roster();
        let ev = Event::Roster {
            peer_ids: roster.iter().map(|e| i32::from(e.peer_id)).collect(),
            roles: roster.iter().map(|e| i32::from(e.role)).collect(),
            names: roster.iter().map(|e| e.name.clone()).collect(),
        };
        self.broadcast_locked(st, &ControlMsg::Roster(roster));
        self.sink.emit(ev);
    }

    fn remove_peer_locked(&self, st: &mut HostState, id: u8, bye: Option<u8>) {
        if let Some(r) = bye {
            self.send_ctrl_locked(st, id, &ControlMsg::Bye { reason: r });
        }
        let role = st.roles.role_of(id).unwrap_or(ROLE_NONE);
        let was_calibrator = st.cal.as_ref().is_some_and(|c| c.calibrator == id);
        let was_slot = st
            .cal
            .as_ref()
            .is_some_and(|c| c.slot_peers.iter().any(|s| s.1 == id));
        if let Some(p) = st.peers.remove(&id) {
            p.link.close();
            st.roles.remove_peer(id);
            if let Some(pol) = st.policy.as_mut() {
                pol.release_peer_id(id);
            }
            if was_calibrator {
                // H3: the calibrator left, so cancel with nothing sent (it is already gone).
                self.abort_cal_locked(st, abort_reason::USER, false);
            } else if was_slot {
                // H2: a slot speaker left; its chirp is gone and the setup changed.
                self.abort_cal_locked(st, abort_reason::USER, true);
            }
            self.broadcast_roster_locked(st);
            self.sink.emit(Event::PeerEvent {
                peer_id: i32::from(id),
                event: peer_event::LEFT,
                role: i32::from(role),
                name: p.name,
            });
        }
    }

    /// The connection thread saw its TCP connection end.
    pub fn peer_disconnected(&self, id: u8) {
        let mut st = lock(&self.st);
        self.remove_peer_locked(&mut st, id, None);
    }

    pub fn has_peer(&self, id: u8) -> bool {
        lock(&self.st).peers.contains_key(&id)
    }

    /// One received TCP 5010 frame body (a secure envelope). Returns `false` to close.
    pub fn on_ctrl_frame(&self, id: u8, env: &[u8]) -> bool {
        let now = self.now_us();
        let mut st = lock(&self.st);
        let Some(p) = st.peers.get_mut(&id) else {
            return false;
        };
        let o = match p.chan.open(StreamId::Ctrl, env) {
            Ok(o) => o,
            Err(_) => {
                // §6.3: every TCP envelope error closes the connection.
                self.remove_peer_locked(&mut st, id, None);
                return false;
            }
        };
        p.last_rx_us = now;
        let msg = match ControlMsg::parse(Direction::PeerToHost, o.msg_type, &o.plaintext) {
            Ok(Some(m)) => m,
            Ok(None) => return true,
            Err(_) => {
                self.remove_peer_locked(
                    &mut st,
                    id,
                    Some(soundshare_core::control::BYE_PROTOCOL_ERROR),
                );
                return false;
            }
        };
        match msg {
            ControlMsg::RoleRequest { role } => {
                let before = st.roles.role_of(id);
                match st.roles.request(id, role) {
                    Ok(r) => {
                        log::info!("peer {id} took role {r}");
                        if st.cal.is_some() && before != Some(r) {
                            // Roles changed mid-calibration: the slots no longer match.
                            self.abort_cal_locked(&mut st, abort_reason::USER, true);
                        }
                        let off = st.peers.get(&id).map(|p| p.role_offset_us).unwrap_or(0);
                        self.send_ctrl_locked(
                            &mut st,
                            id,
                            &ControlMsg::RoleAssign {
                                role: r,
                                role_offset_us: off,
                            },
                        );
                        if st.stream.is_some() {
                            st.roles
                                .set_state(id, soundshare_core::roles::state::PLAYING);
                        }
                        self.broadcast_roster_locked(&mut st);
                        let name = st
                            .peers
                            .get(&id)
                            .map(|p| p.name.clone())
                            .unwrap_or_default();
                        self.sink.emit(Event::PeerEvent {
                            peer_id: i32::from(id),
                            event: peer_event::ROLE_CHANGED,
                            role: i32::from(r),
                            name,
                        });
                    }
                    Err(reason) => {
                        let reason = match reason {
                            DenyReason::Taken => 1,
                            DenyReason::Invalid => 2,
                        };
                        self.send_ctrl_locked(
                            &mut st,
                            id,
                            &ControlMsg::RoleDenied { role, reason },
                        );
                    }
                }
                true
            }
            ControlMsg::Telemetry(t) => {
                if let Some(p) = st.peers.get_mut(&id) {
                    p.telemetry = Some(t);
                }
                true
            }
            ControlMsg::CalRequest => {
                // §13: CAL_ARM to the requester, or a refusal with cal_id 0.
                if let Err((_, reason)) = self.start_cal_locked(&mut st, id) {
                    self.send_ctrl_locked(&mut st, id, &ControlMsg::CalAbort { cal_id: 0, reason });
                }
                true
            }
            ControlMsg::CalReport { cal_id, entries } => {
                let ours = st
                    .cal
                    .as_ref()
                    .is_some_and(|c| c.cal_id == cal_id && c.calibrator == id);
                if ours {
                    self.finish_cal_locked(&mut st, &entries);
                }
                true
            }
            ControlMsg::CalAbort { cal_id, reason } => {
                let ours = st
                    .cal
                    .as_ref()
                    .is_some_and(|c| c.cal_id == cal_id && c.calibrator == id);
                if ours {
                    self.abort_cal_locked(&mut st, reason, false);
                }
                true
            }
            ControlMsg::Keepalive { .. } => true,
            ControlMsg::Bye { .. } => {
                self.remove_peer_locked(&mut st, id, None);
                false
            }
            _ => true,
        }
    }

    /// Kicks a peer (`nativeHostKick`): BYE reason 2 and close.
    pub fn kick(&self, id: u8) -> i32 {
        let mut st = lock(&self.st);
        if !st.peers.contains_key(&id) {
            return ERR_INVALID_ARG;
        }
        self.remove_peer_locked(&mut st, id, Some(2));
        OK
    }

    /// `nativeHostRotateCode`.
    pub fn rotate_code(&self) -> i32 {
        let mut st = lock(&self.st);
        let Some(p) = st.policy.as_mut() else {
            return ERR_INVALID_STATE;
        };
        let c = p.rotate_code(&mut OsRng).to_display_string();
        drop(st);
        self.sink.emit(Event::PairingCode(c));
        OK
    }

    // ---------------------------------------------------------------- UDP

    /// UDP 5011: AUDIO_SUBSCRIBE from a peer.
    pub fn on_audio_datagram(&self, src: SocketAddrV4, d: &[u8]) {
        let now = self.now_us();
        let mut st = lock(&self.st);
        if st.tag_guard.is_ignored(*src.ip(), now) {
            return;
        }
        let Ok(h) = peek_datagram(Side::Host, StreamId::Audio, d) else {
            return;
        };
        let sid = st.policy.as_ref().map(PairingPolicy::session_id);
        if Some(h.session_id) != sid {
            return;
        }
        let Some(p) = st.peers.get_mut(&h.peer_id) else {
            return;
        };
        if !p.dest.source_ok(*src.ip()) {
            return;
        }
        match p.chan.open(StreamId::Audio, d) {
            Ok(o) if o.msg_type == MSG_AUDIO_SUBSCRIBE => {
                p.dest.on_subscribe(src, now);
                if !p.logged_subscribe {
                    p.logged_subscribe = true;
                    log::info!("peer {} subscribed to audio", h.peer_id);
                }
            }
            Ok(_) => {}
            Err(soundshare_core::Error::BadTag) => st.tag_guard.record_failure(*src.ip(), now),
            Err(_) => {}
        }
    }

    /// UDP 5012: CLOCK_REQ → CLOCK_RESP (`t2_us` taken at socket read, before decryption).
    pub fn on_clock_datagram(&self, src: SocketAddrV4, d: &[u8], t2_us: u64) {
        let mut st = lock(&self.st);
        if st.tag_guard.is_ignored(*src.ip(), t2_us) {
            return;
        }
        let Ok(h) = peek_datagram(Side::Host, StreamId::Clock, d) else {
            return;
        };
        let sid = st.policy.as_ref().map(PairingPolicy::session_id);
        if Some(h.session_id) != sid {
            return;
        }
        let Some(p) = st.peers.get_mut(&h.peer_id) else {
            return;
        };
        if p.ip != *src.ip() {
            return;
        }
        let o = match p.chan.open(StreamId::Clock, d) {
            Ok(o) => o,
            Err(soundshare_core::Error::BadTag) => {
                st.tag_guard.record_failure(*src.ip(), t2_us);
                return;
            }
            Err(_) => return,
        };
        if o.msg_type != MSG_CLOCK_REQ {
            return;
        }
        let Ok(req) = ClockReq::parse(&o.plaintext) else {
            return;
        };
        let Some((t1, t2)) = p.responder.accept(&req, t2_us) else {
            return;
        };
        p.clock_dest = Some(src);
        let t3 = self.clock.now_us();
        let resp = ClockResponder::respond(t1, t2, t3);
        if let Ok(out) = p.chan.seal(StreamId::Clock, MSG_CLOCK_RESP, &resp.encode()) {
            p.link.send_udp(StreamId::Clock, src, &out);
        }
    }

    /// UDP 5013: the discovery reply to send, if any (§4).
    pub fn discovery_reply(&self, src: Ipv4Addr, req: &[u8], local_ip: Ipv4Addr) -> Option<String> {
        parse_request(req)?;
        let now = self.now_us();
        let mut st = lock(&self.st);
        let (sid, pairing) = {
            let p = st.policy.as_ref()?;
            (p.session_id(), p.accepting_new_peers())
        };
        if !st.discovery.allow(src, now) {
            return None;
        }
        Some(
            Reply {
                proto_ver: PROTO_VER,
                advertised_ip: local_ip,
                session_id: sid,
                pairing,
                name: self.cfg.name.clone(),
            }
            .encode(),
        )
    }

    // ---------------------------------------------------------------- periodic

    /// Keepalives, read timeouts and file pacing. Call every few ms.
    pub fn tick(&self) {
        let now = self.now_us();
        let mut st = lock(&self.st);
        let ids: Vec<u8> = st.peers.keys().copied().collect();
        for id in ids {
            let (ka_due, dead) = match st.peers.get(&id) {
                Some(p) => (
                    now.saturating_sub(p.last_ka_us) >= KEEPALIVE_INTERVAL_US,
                    now.saturating_sub(p.last_rx_us) >= POST_AUTH_READ_TIMEOUT_US,
                ),
                None => continue,
            };
            if dead {
                self.remove_peer_locked(&mut st, id, None);
                continue;
            }
            if ka_due {
                if let Some(p) = st.peers.get_mut(&id) {
                    p.last_ka_us = now;
                }
                if !self.send_ctrl_locked(&mut st, id, &ControlMsg::Keepalive { mono_us: now }) {
                    self.remove_peer_locked(&mut st, id, None);
                }
            }
        }
        if st
            .cal
            .as_ref()
            .is_some_and(|c| now >= c.sched.report_deadline_us)
        {
            // §13 Timeout: no CAL_REPORT by capture_start + capture_ms + 5 s.
            self.abort_cal_locked(&mut st, abort_reason::TIMEOUT, true);
        }
        let paced = matches!(
            st.stream.as_ref().map(|s| &s.feed),
            Some(Feed::File(_) | Feed::Silence)
        );
        if paced {
            self.pump_file_locked(&mut st, now);
        }
    }

    // ---------------------------------------------------------------- streaming

    fn chain_config(&self, st: &HostState, stereo: bool) -> HostChainConfig {
        HostChainConfig {
            session_id: st
                .policy
                .as_ref()
                .map(PairingPolicy::session_id)
                .unwrap_or(1),
            bits: st.cfg.mode.bits(),
            bass_mgmt: st.cfg.bass_mgmt,
            upmix: st.cfg.upmix,
            lfe_destination: st.roles.lfe_present(),
            stereo_source: stereo,
            gain: 1.0,
        }
    }

    /// Creates the epoch state. STREAM_START is sent by the caller once the feed is ready.
    fn new_stream(
        &self,
        st: &mut HostState,
        stereo: bool,
        feed: Feed,
        start_pts_us: u64,
    ) -> Result<Stream, i32> {
        let epoch = st.next_epoch;
        let mode = st.cfg.mode;
        let mut packetizers = Vec::with_capacity(NUM_ROLES);
        for _ in 0..NUM_ROLES {
            packetizers.push(Packetizer::new(mode, epoch, start_pts_us).map_err(|e| e.code())?);
        }
        let chain_cfg = self.chain_config(st, stereo);
        let chain = HostChain::new(chain_cfg).map_err(|e| e.code())?;
        Ok(Stream {
            epoch,
            start_pts_us,
            mode,
            packetizers,
            chain,
            chain_cfg,
            produced: 0,
            feed,
        })
    }

    fn start_pts(&self, st: &HostState, now: u64) -> u64 {
        now + u64::from(st.cfg.playout_delay_ms) * 1000 + STREAM_START_LEAD_US
    }

    fn announce_stream_locked(&self, st: &mut HostState, s: Stream) {
        log::info!(
            "stream start epoch {} ({} peers, {} with a role)",
            s.epoch,
            st.peers.len(),
            st.roles.assigned_roles().len()
        );
        st.next_epoch = st.next_epoch.saturating_add(1);
        let m = ControlMsg::StreamStart {
            stream_epoch: s.epoch,
            start_pts_us: s.start_pts_us,
            mode: s.mode,
        };
        st.stream = Some(s);
        st.capture_faulted = false;
        self.broadcast_locked(st, &m);
        let ids: Vec<u8> = st.peers.keys().copied().collect();
        for id in ids {
            if st.roles.role_of(id).is_some_and(|r| r != ROLE_NONE) {
                st.roles
                    .set_state(id, soundshare_core::roles::state::PLAYING);
            }
        }
        self.set_state(st, state::HOST_STREAMING, OK);
    }

    /// Sends the role packets of one processed block to the peers holding those roles.
    fn send_role_packets(&self, st: &mut HostState, role: usize, pkts: &[OutPacket], now: u64) {
        let Some(holder) = st.roles.holder(role as u8) else {
            return;
        };
        let Some(p) = st.peers.get_mut(&holder) else {
            return;
        };
        let Some(to) = p.dest.target(now) else {
            if !p.warned_no_subscribe && !pkts.is_empty() {
                p.warned_no_subscribe = true;
                log::warn!(
                    "peer {holder} holds role {role} but no AUDIO_SUBSCRIBE arrived: no audio sent \
                     (UDP 5011 blocked between the phones?)"
                );
            }
            return;
        };
        for pk in pkts {
            if let Ok(d) = p.chan.seal(StreamId::Audio, pk.msg_type, &pk.plaintext) {
                p.link.send_udp(StreamId::Audio, to, &d);
            }
        }
    }

    /// Feeds per-role integer samples into the packetizers and fans the packets out. During a
    /// calibration the §13 overlay (chirps + forced silence) replaces the window's samples, and
    /// every packet overlapping the window carries `CAL_SIGNAL`.
    fn packetize_locked(&self, st: &mut HostState, mut outs: RoleOutputs, now: u64) {
        let mut pkts: Vec<Vec<OutPacket>> = (0..NUM_ROLES).map(|_| Vec::new()).collect();
        let HostState { stream, cal, .. } = st;
        if let Some(s) = stream.as_mut() {
            let base = s.produced;
            let len = outs.first().map(|v| v.len() as u64).unwrap_or(0);
            let inj = cal
                .as_ref()
                .filter(|c| c.epoch == s.epoch)
                .map(|c| &c.inject);
            if let Some(inj) = inj {
                inj.apply(base, &mut outs);
            }
            // Split at the flag boundaries (packet-aligned), so the flag is set exactly on the
            // packets that overlap the window.
            let mut cuts = vec![0u64, len];
            if let Some(inj) = inj {
                for b in [inj.flag_from, inj.flag_to] {
                    if b > base && b < base + len {
                        cuts.push(b - base);
                    }
                }
            }
            cuts.sort_unstable();
            cuts.dedup();
            for w in cuts.windows(2) {
                let (a, b) = (w[0], w[1]);
                let flagged = inj.is_some_and(|i| base + a >= i.flag_from && base + a < i.flag_to);
                for (r, samples) in outs.iter().enumerate() {
                    if let (Some(pz), Some(out), Some(seg)) = (
                        s.packetizers.get_mut(r),
                        pkts.get_mut(r),
                        samples.get(a as usize..b as usize),
                    ) {
                        pz.set_cal_signal(flagged);
                        let _ = pz.push(seg, out);
                    }
                }
            }
            s.produced += len;
        }
        for (r, p) in pkts.iter().enumerate() {
            self.send_role_packets(st, r, p, now);
        }
    }

    /// Rebuilds the chain when the LFE destination appears or disappears (§12.3).
    fn refresh_chain_locked(&self, st: &mut HostState) {
        let lfe = st.roles.lfe_present();
        if let Some(s) = st.stream.as_mut() {
            if s.chain_cfg.lfe_destination != lfe {
                s.chain_cfg.lfe_destination = lfe;
                if let Ok(c) = HostChain::new(s.chain_cfg) {
                    s.chain = c;
                }
            }
        }
    }

    /// Ends the epoch: flushes every packetizer (final partial group + parity, §9.1), then
    /// STREAM_STOP to every peer (§7). Does not emit a state callback.
    fn stop_stream_locked(&self, st: &mut HostState, reason: u8) {
        let now = self.now_us();
        let capture_running = st.cal.as_ref().is_some_and(|c| {
            now < c.sched.capture_start_pts_us + u64::from(c.sched.capture_ms) * 1000
        });
        if capture_running {
            // The epoch carrying the chirps ends before the capture did.
            self.abort_cal_locked(st, abort_reason::USER, true);
        }
        let Some(mut s) = st.stream.take() else {
            return;
        };
        let mut pkts: Vec<Vec<OutPacket>> = (0..NUM_ROLES).map(|_| Vec::new()).collect();
        for (pz, out) in s.packetizers.iter_mut().zip(pkts.iter_mut()) {
            let _ = pz.finish(out);
        }
        for (r, p) in pkts.iter().enumerate() {
            self.send_role_packets(st, r, p, now);
        }
        self.broadcast_locked(
            st,
            &ControlMsg::StreamStop {
                stream_epoch: s.epoch,
                reason,
            },
        );
        let ids: Vec<u8> = st.peers.keys().copied().collect();
        for id in ids {
            st.roles
                .set_state(id, soundshare_core::roles::state::STANDBY);
        }
        st.state = state::HOST_LISTENING;
    }

    /// `nativeHostSetPaused`: pauses or resumes the current file. While paused the stream
    /// carries digital silence (same epoch, speakers stay locked); audio already sent still
    /// plays out, so the change is heard after the playout delay. No file playing →
    /// `ERR_INVALID_STATE`.
    pub fn set_paused(&self, paused: bool) -> i32 {
        let mut st = lock(&self.st);
        match st.stream.as_mut().map(|s| &mut s.feed) {
            Some(Feed::File(f)) => {
                if f.paused != paused {
                    log::info!("source file {}", if paused { "paused" } else { "resumed" });
                }
                f.paused = paused;
                OK
            }
            _ => ERR_INVALID_STATE,
        }
    }

    /// `nativeHostGetPlayback`: `(paused, position_ms, duration_ms)` of the current file
    /// (`duration_ms` 0 when the container declares none), or `None` when no file plays.
    pub fn playback(&self) -> Option<(bool, u64, u64)> {
        let st = lock(&self.st);
        match st.stream.as_ref().map(|s| &s.feed) {
            Some(Feed::File(f)) => Some((f.paused, f.played / 48, f.total.unwrap_or(0) / 48)),
            _ => None,
        }
    }

    /// User stop of the current stream (keeps the session).
    pub fn stop_stream(&self) -> i32 {
        let mut st = lock(&self.st);
        if st.stream.is_none() {
            return ERR_INVALID_STATE;
        }
        self.stop_stream_locked(&mut st, stop_reason::USER);
        self.set_state(&mut st, state::HOST_LISTENING, OK);
        OK
    }

    /// `nativeHostSetSourceFile`: opens a file and starts a new epoch from it. Lossless files
    /// go through core's symphonia `FileSource`; a file it can't read is offered to the
    /// platform Dolby decoder (SPEC §12.1a, D24), which is lossy and never bit-perfect. `atmos` selects Atmos
    /// object rendering for Atmos tracks instead of their 5.1 core mix (see `media_ndk`).
    pub fn set_source_file(&self, file: std::fs::File, atmos: bool) -> i32 {
        let spare = file.try_clone().ok();
        let src = match FileSource::open(Box::new(file), None) {
            Ok(s) => s,
            Err(e @ soundshare_core::error::Error::Unsupported(_)) => {
                let opened = spare
                    .ok_or(e.clone())
                    .and_then(|f| crate::media_ndk::open_platform_decoder(f, atmos))
                    .and_then(FileSource::from_external);
                match opened {
                    Ok(s) => {
                        log::info!(
                            "source file: Dolby track via {} (lossy, not bit-perfect)",
                            s.external_decoder().unwrap_or("platform decoder")
                        );
                        s
                    }
                    Err(d) => {
                        log::warn!(
                            "source file rejected: {e}; platform decoder: {d} (code {})",
                            d.code()
                        );
                        return d.code();
                    }
                }
            }
            Err(e) => {
                log::warn!("source file rejected: {e} (code {})", e.code());
                return e.code();
            }
        };
        let conv = if src.sample_rate() != soundshare_core::limits::SAMPLE_RATE {
            match SourceSrc::new(src.sample_rate()) {
                Ok(c) => Some(c),
                Err(e) => return e.code(),
            }
        } else {
            None
        };
        let stereo = src.channel_map().is_stereo();
        let mut st = lock(&self.st);
        if st.policy.is_none() {
            return ERR_INVALID_STATE;
        }
        if st.stream.is_some() {
            self.stop_stream_locked(&mut st, stop_reason::RECONFIGURE);
        }
        let total = src.total_frames().map(|n| {
            (u128::from(n) * u128::from(soundshare_core::limits::SAMPLE_RATE)
                / u128::from(src.sample_rate().max(1))) as u64
        });
        let feed = Feed::File(Box::new(FileFeed {
            src,
            conv,
            fifo: Default::default(),
            paused: false,
            played: 0,
            total,
        }));
        let now = self.now_us();
        let pts = self.start_pts(&st, now);
        match self.new_stream(&mut st, stereo, feed, pts) {
            Ok(s) => {
                self.announce_stream_locked(&mut st, s);
                self.pump_file_locked(&mut st, now);
                OK
            }
            Err(e) => e,
        }
    }

    /// Paces the file source by CLOCK_MONOTONIC: everything up to `now + 10 ms` of stream
    /// time is packetized (packets leave `playout_delay + 50 ms` before their pts).
    fn pump_file_locked(&self, st: &mut HostState, now: u64) {
        self.refresh_chain_locked(st);
        let delay_us = u64::from(st.cfg.playout_delay_ms) * 1000 + STREAM_START_LEAD_US;
        let mut decodes = 0;
        loop {
            let Some(s) = st.stream.as_mut() else { return };
            let anchor = s.start_pts_us.saturating_sub(delay_us);
            let target = (now + FILE_LEAD_US).saturating_sub(anchor) * 48 / 1000;
            if s.produced >= target {
                return;
            }
            if matches!(s.feed, Feed::Silence) {
                let cal_running = st.cal.as_ref().is_some_and(|c| c.epoch == s.epoch);
                if !cal_running {
                    self.stop_stream_locked(st, stop_reason::SOURCE_ENDED);
                    self.set_state(st, state::HOST_LISTENING, OK);
                    return;
                }
                let n = (target - s.produced).min(48_000) as usize;
                let outs: RoleOutputs = std::array::from_fn(|_| vec![0i32; n]);
                self.packetize_locked(st, outs, now);
                continue;
            }
            if matches!(&s.feed, Feed::File(f) if f.paused) {
                let n = (target - s.produced).min(48_000) as usize;
                let outs: RoleOutputs = std::array::from_fn(|_| vec![0i32; n]);
                self.packetize_locked(st, outs, now);
                continue;
            }
            let Feed::File(f) = &mut s.feed else { return };
            let avail = f.fifo.first().map(VecDeque::len).unwrap_or(0) as u64;
            if avail > 0 {
                let n = avail.min(target - s.produced) as usize;
                f.played = f.played.saturating_add(n as u64);
                let outs: RoleOutputs = std::array::from_fn(|r| {
                    f.fifo
                        .get_mut(r)
                        .map(|q| q.drain(..n).collect())
                        .unwrap_or_default()
                });
                self.packetize_locked(st, outs, now);
                continue;
            }
            if decodes >= MAX_DECODES_PER_TICK {
                return;
            }
            decodes += 1;
            match f.src.next_block() {
                Ok(Some(block)) => {
                    let mut outs: RoleOutputs = Default::default();
                    match (&block, f.conv.as_mut()) {
                        (SourceBlock::Int { bits, frames }, None) => {
                            if s.chain.process_int(frames, *bits, &mut outs).is_err() {
                                s.chain.process_f64(&block.to_float(), false, &mut outs);
                            }
                        }
                        (_, Some(conv)) => {
                            let frames = conv.process(&block.to_float());
                            s.chain.process_f64(&frames, false, &mut outs);
                        }
                        (SourceBlock::Float(frames), None) => {
                            s.chain.process_f64(frames, false, &mut outs);
                        }
                    }
                    for (q, o) in f.fifo.iter_mut().zip(outs) {
                        q.extend(o);
                    }
                }
                Ok(None) => {
                    let epoch = s.epoch;
                    if st.cal.as_ref().is_some_and(|c| c.epoch == epoch) {
                        // The file ended mid-calibration: keep the epoch alive with silence.
                        if let Some(s) = st.stream.as_mut() {
                            s.feed = Feed::Silence;
                        }
                        continue;
                    }
                    self.stop_stream_locked(st, stop_reason::SOURCE_ENDED);
                    self.set_state(st, state::HOST_LISTENING, OK);
                    return;
                }
                Err(e) => {
                    self.stop_stream_locked(st, stop_reason::ERROR);
                    self.set_state(st, state::HOST_LISTENING, e.code());
                    return;
                }
            }
        }
    }

    /// The Rust function behind `nativeHostSubmitPcm` (§16.2, §8.7, §16.8): interleaved S16
    /// frames captured at `capture_mono_ns` (0 = no timestamp yet).
    pub fn submit_pcm(
        &self,
        pcm: &[i16],
        frames: usize,
        channels: usize,
        capture_mono_ns: i64,
    ) -> i32 {
        if !(channels == 2 || channels == 6) || frames == 0 || frames > 4800 {
            return ERR_INVALID_ARG;
        }
        if pcm.len() < frames * channels {
            return ERR_INVALID_ARG;
        }
        let now = self.now_us();
        let mut st = lock(&self.st);
        if st.policy.is_none() || st.capture_faulted {
            return ERR_INVALID_STATE;
        }
        match st.stream.as_ref().map(|s| &s.feed) {
            Some(Feed::File(_)) => return ERR_INVALID_STATE,
            Some(Feed::Capture(c)) if c.channels != channels => return ERR_INVALID_ARG,
            _ => {}
        }
        if st.stream.is_none() {
            // Stereo capture forces Virtual 5.1 (§17.2 item 4); peers learn it before the epoch.
            let want_upmix = st.cfg.upmix || channels == 2;
            if want_upmix != st.cfg.upmix {
                st.cfg.upmix = want_upmix;
                let c = st.cfg;
                self.broadcast_locked(&mut st, &ControlMsg::SessionConfig(c));
            }
            let pts = self.start_pts(&st, now);
            // Anchor = the host_now of §8.1's start_pts formula (§8.7).
            let anchor_ns = i64::try_from(now).unwrap_or(i64::MAX).saturating_mul(1000);
            let corrector = match CaptureDriftCorrector::new(
                CaptureClockParams::default(),
                channels,
                anchor_ns,
            ) {
                Ok(c) => c,
                Err(e) => return e.code(),
            };
            let feed = Feed::Capture(Box::new(CaptureFeed {
                corrector,
                channels,
                frames_submitted: 0,
                monitor: ClockFaultMonitor::new(),
                pull_buf: vec![0.0; BLOCK_FRAMES as usize * channels],
            }));
            let s = match self.new_stream(&mut st, channels == 2, feed, pts) {
                Ok(s) => s,
                Err(e) => return e,
            };
            st.stream = Some(s);
            // Capture is running with ≥ 1 observe() before STREAM_START (§8.7 "Anchor").
            self.capture_input_locked(&mut st, pcm, frames, channels, capture_mono_ns);
            if let Some(s) = st.stream.take() {
                self.announce_stream_locked(&mut st, s);
            }
        } else {
            self.capture_input_locked(&mut st, pcm, frames, channels, capture_mono_ns);
        }
        self.capture_output_locked(&mut st, now);
        OK
    }

    fn capture_input_locked(
        &self,
        st: &mut HostState,
        pcm: &[i16],
        frames: usize,
        ch: usize,
        mono_ns: i64,
    ) {
        let Some(Feed::Capture(c)) = st.stream.as_mut().map(|s| &mut s.feed) else {
            return;
        };
        if mono_ns != 0 {
            // Rejected points (§8.7 rule 5) are not errors for the caller.
            let _ = c.corrector.observe(c.frames_submitted, mono_ns);
        }
        let input: Vec<f64> = pcm
            .iter()
            .take(frames * ch)
            .map(|&s| f64::from(s) / 32_768.0)
            .collect();
        let _ = c.corrector.push(&input);
        c.frames_submitted += frames as u64;
    }

    fn capture_output_locked(&self, st: &mut HostState, now: u64) {
        self.refresh_chain_locked(st);
        loop {
            let Some(s) = st.stream.as_mut() else { return };
            let Feed::Capture(c) = &mut s.feed else {
                return;
            };
            let ch = c.channels;
            let in_block = c.corrector.frames_out() % BLOCK_FRAMES;
            let want = (BLOCK_FRAMES - in_block) as usize;
            let Some(buf) = c.pull_buf.get_mut(..want * ch) else {
                return;
            };
            let n = c.corrector.pull(buf);
            if n == 0 {
                return;
            }
            let frames: Vec<Frame6> = buf
                .chunks_exact(ch)
                .take(n)
                .map(|f| {
                    let mut o = [0f64; 6];
                    if ch == 2 {
                        o[0] = f.first().copied().unwrap_or(0.0);
                        o[1] = f.get(1).copied().unwrap_or(0.0);
                    } else {
                        for (d, v) in o.iter_mut().zip(f) {
                            *d = *v;
                        }
                    }
                    o
                })
                .collect();
            let mut outs: RoleOutputs = Default::default();
            s.chain.process_f64(&frames, false, &mut outs);
            let block_done = n == want;
            let fault = c.corrector.status().clock_fault;
            self.packetize_locked(st, outs, now);
            if block_done {
                // ===== W-2 HOOK (SPEC §8.7 "Sustained clock fault", §16.8, D18) =====
                // One check per completed corrector block (4800 output frames = 100 ms).
                #[cfg(test)]
                let fault = match st.fault_script.as_mut() {
                    Some(q) => q.pop_front().unwrap_or(fault),
                    None => fault,
                };
                #[cfg(test)]
                st.fault_log.push(fault);
                let fire = match st.stream.as_mut().map(|s| &mut s.feed) {
                    Some(Feed::Capture(c)) => c.monitor.on_block(fault),
                    _ => false,
                };
                if fire {
                    // STREAM_STOP reason 2 to every peer, stop capture, keep the session, no
                    // automatic restart; exactly one onStateChanged(HOST_LISTENING, AUDIO_DEVICE).
                    self.stop_stream_locked(st, stop_reason::ERROR);
                    st.capture_faulted = true;
                    self.set_state(st, state::HOST_LISTENING, ERR_AUDIO_DEVICE);
                    return;
                }
            }
            if !block_done {
                return;
            }
        }
    }

    // ---------------------------------------------------------------- calibration (§13)

    /// `nativeHostStartCalibration`: arms a calibration with `calibrator` as the microphone.
    /// Needs a playing stream and at least one assigned role.
    pub fn start_calibration(&self, calibrator: u8) -> i32 {
        let mut st = lock(&self.st);
        match self.start_cal_locked(&mut st, calibrator) {
            Ok(()) => OK,
            Err((code, _)) => code,
        }
    }

    /// `Err((error code, CAL_ABORT refusal reason))`.
    fn start_cal_locked(&self, st: &mut HostState, calibrator: u8) -> Result<(), (i32, u8)> {
        use abort_reason::{BUSY, MIC_ERROR};
        if st.policy.is_none() {
            return Err((ERR_INVALID_STATE, BUSY));
        }
        let Some(p) = st.peers.get(&calibrator) else {
            return Err((ERR_INVALID_ARG, BUSY));
        };
        if p.caps & caps::MIC_CALIBRATOR == 0 {
            return Err((ERR_UNSUPPORTED, MIC_ERROR));
        }
        if st.cal.is_some() {
            return Err((ERR_INVALID_STATE, BUSY));
        }
        // Slots: the assigned roles in role-index order (§13 Schedule).
        let assigned = st.roles.assigned_roles();
        if assigned.is_empty() {
            return Err((ERR_INVALID_STATE, BUSY));
        }
        let now = self.now_us();
        let Some(s) = st.stream.as_ref() else {
            return Err((ERR_INVALID_STATE, BUSY)); // nothing carries the chirps
        };
        let sched =
            aligned_schedule(now, s.start_pts_us, assigned.len()).map_err(|e| (e.code(), BUSY))?;
        let roles: Vec<u8> = assigned.iter().map(|a| a.0).collect();
        let inject = CalInjection::new(
            s.start_pts_us,
            &sched,
            &roles,
            s.mode.bits(),
            s.mode.packet_samples(),
        );
        if s.produced > inject.flag_from {
            // The window's first packet already left (cannot happen with a 1.3 s lead).
            return Err((ERR_INVALID_STATE, BUSY));
        }
        let epoch = s.epoch;
        let cal_id = st.next_cal_id;
        st.next_cal_id = st.next_cal_id.wrapping_add(1).max(1);
        let arm_slots: Vec<(u8, u64)> = roles
            .iter()
            .copied()
            .zip(sched.chirp_pts_us.iter().copied())
            .collect();
        let arm = ControlMsg::CalArm {
            cal_id,
            capture_start_pts_us: sched.capture_start_pts_us,
            capture_ms: sched.capture_ms,
            slots: arm_slots.clone(),
        };
        if !self.send_ctrl_locked(st, calibrator, &arm) {
            return Err((ERR_IO, BUSY));
        }
        self.sink.emit(Event::CalibrationArm {
            cal_id: cal_id as i32,
            capture_start_mono_ns: (sched.capture_start_pts_us as i64).saturating_mul(1000),
            duration_ms: i32::from(sched.capture_ms),
            roles: roles.iter().map(|&r| i32::from(r)).collect(),
            chirp_mono_ns: sched
                .chirp_pts_us
                .iter()
                .map(|&c| (c as i64).saturating_mul(1000))
                .collect(),
        });
        st.cal = Some(CalSession {
            cal_id,
            calibrator,
            epoch,
            sched,
            arm_slots,
            slot_peers: assigned,
            inject,
        });
        st.roles
            .set_state(calibrator, soundshare_core::roles::state::CALIBRATING);
        self.broadcast_roster_locked(st);
        self.set_state(st, state::HOST_CALIBRATING, OK);
        Ok(())
    }

    /// CAL_REPORT → `offsets_from_report` → CAL_RESULT to every slot peer (§13 Result).
    fn finish_cal_locked(
        &self,
        st: &mut HostState,
        entries: &[soundshare_core::control::CalReportEntry],
    ) {
        let Some(c) = st.cal.take() else { return };
        let old: Vec<(u8, i32)> = c
            .slot_peers
            .iter()
            .map(|&(role, pid)| (role, st.peers.get(&pid).map_or(0, |p| p.role_offset_us)))
            .collect();
        let results = offsets_from_report(&c.arm_slots, entries, &old);
        for (role, res) in results {
            let pid = c.slot_peers.iter().find(|s| s.0 == role).map(|s| s.1);
            let still =
                pid.filter(|id| st.peers.contains_key(id) && st.roles.role_of(*id) == Some(role));
            if let Some(id) = still {
                if res.status == 0 {
                    if let Some(p) = st.peers.get_mut(&id) {
                        p.role_offset_us = res.role_offset_us;
                    }
                }
                self.send_ctrl_locked(
                    st,
                    id,
                    &ControlMsg::CalResult {
                        cal_id: c.cal_id,
                        role_offset_us: res.role_offset_us,
                        status: res.status,
                    },
                );
            }
            // Host UI: one result per slot, in CAL_ARM order (after onCalibrationArm).
            self.sink.emit(Event::CalibrationResult {
                cal_id: c.cal_id as i32,
                role_offset_us: res.role_offset_us,
                status: i32::from(res.status),
            });
        }
        self.end_cal_locked(st, c.calibrator);
    }

    /// CAL_ABORT (timeout, calibrator gone, user/epoch end, or relayed from the calibrator).
    fn abort_cal_locked(&self, st: &mut HostState, reason: u8, notify: bool) {
        let Some(c) = st.cal.take() else { return };
        if notify {
            self.send_ctrl_locked(
                st,
                c.calibrator,
                &ControlMsg::CalAbort {
                    cal_id: c.cal_id,
                    reason,
                },
            );
        }
        self.sink.emit(Event::CalibrationResult {
            cal_id: c.cal_id as i32,
            role_offset_us: 0,
            status: CAL_STATUS_ABORT_BASE + i32::from(reason),
        });
        self.end_cal_locked(st, c.calibrator);
    }

    fn end_cal_locked(&self, st: &mut HostState, calibrator: u8) {
        if st.peers.contains_key(&calibrator) {
            let playing =
                st.stream.is_some() && st.roles.role_of(calibrator).is_some_and(|r| r != ROLE_NONE);
            st.roles.set_state(
                calibrator,
                if playing {
                    soundshare_core::roles::state::PLAYING
                } else {
                    soundshare_core::roles::state::STANDBY
                },
            );
            self.broadcast_roster_locked(st);
        }
        let s = if st.stream.is_some() {
            state::HOST_STREAMING
        } else {
            state::HOST_LISTENING
        };
        self.set_state(st, s, OK);
    }

    /// Current per-peer role offsets (tests and UI diagnostics).
    pub fn role_offsets(&self) -> Vec<(u8, u8, i32)> {
        let st = lock(&self.st);
        st.peers
            .iter()
            .map(|(id, p)| {
                (
                    *id,
                    st.roles.role_of(*id).unwrap_or(ROLE_NONE),
                    p.role_offset_us,
                )
            })
            .collect()
    }

    pub fn calibration_active(&self) -> bool {
        lock(&self.st).cal.is_some()
    }

    // ---------------------------------------------------------------- telemetry

    /// §16.5 telemetry for the host.
    pub fn telemetry(&self, out: &mut [i64; 16]) {
        let st = lock(&self.st);
        let (mut pk, mut fec, mut lost, mut late, mut af) = (0i64, 0i64, 0i64, 0i64, 0i64);
        let mut rtt = 0i64;
        for p in st.peers.values() {
            if let Some(t) = &p.telemetry {
                pk += i64::from(t.pkts_received);
                fec += i64::from(t.fec_recovered);
                lost += i64::from(t.lost);
                late += i64::from(t.late);
                af += i64::from(t.auth_fail);
                rtt = rtt.max(i64::from(t.rtt_us));
            }
            af += i64::from(p.chan.stats().auth_fail);
        }
        *out = [
            i64::from(st.state),
            i64::from(ROLE_NONE),
            rtt,
            0,
            0,
            0,
            0,
            pk,
            fec,
            lost,
            late,
            af,
            0,
            0,
            st.peers.len() as i64,
            st.stream.as_ref().map(|s| i64::from(s.epoch)).unwrap_or(0),
        ];
    }

    #[cfg(test)]
    fn set_fault_script(&self, q: VecDeque<bool>) {
        lock(&self.st).fault_script = Some(q);
    }

    #[cfg(test)]
    fn fault_log(&self) -> Vec<bool> {
        lock(&self.st).fault_log.clone()
    }

    #[cfg(test)]
    fn current_epoch(&self) -> Option<u32> {
        lock(&self.st).stream.as_ref().map(|s| s.epoch)
    }
}

#[cfg(test)]
mod tests;
