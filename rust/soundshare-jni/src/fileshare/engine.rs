//! The File Share engine (FILESHARE_SYNC_SPEC §2, §4, §5): one per session, host or peer.
//!
//! - Pairing and encryption are the surround ones, unchanged: SPAKE2 with the host's 6-digit
//!   code (core `handshake`, `pairing`), then the §6 envelope on TCP 5014 (control and file
//!   transfer) and UDP 5015 (clock). FS2 is told apart by its ports and the `SSF2` marker in
//!   FS_SESSION_INFO, the first encrypted message.
//! - Timing is the surround engine's: the Min-RTT Kalman clock (θ, skew), one seeded drift PLL
//!   per device against AAudio timestamps, and the host's [`FsScheduler`] timeline. The host is
//!   just the device whose clock defines host time (θ = 0); it plays through the same pipeline.
//! - Files: every device keeps a complete, SHA-256-verified copy of every queued track. The host
//!   stores all of them and relays: a peer uploads what it adds, the host sends each file to
//!   every peer that lacks it (current track first).
//!
//! Threads: accept (host), one reader + one writer per connection, clock (UDP), tick (20 ms),
//! render (owns the AAudio stream). Locks: `st` (session state), then `player`; never the other
//! way round.

use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::io::Write as _;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, TcpListener, TcpStream, UdpSocket};
use std::os::unix::fs::FileExt;
use std::os::unix::io::AsRawFd;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use rand_core::{OsRng, RngCore};
use sha2::{Digest, Sha256};
use soundshare_core::clock::{
    ClockClient, ClockReq, ClockResp, ClockResponder, KalmanParams, MSG_CLOCK_REQ, MSG_CLOCK_RESP,
};
use soundshare_core::envelope::{peek_datagram, SecureChannel, Side, StreamId};
use soundshare_core::error::code::*;
use soundshare_core::error::AuthFailReason;
use soundshare_core::fileshare::msg::{action, reject, FsMsg, PeerEntry, QueueItem};
use soundshare_core::fileshare::stereo::ChannelMode;
use soundshare_core::fileshare::timeline::{
    FsScheduler, PlayState, TimelineParams, TrackId, TrackTimeline, PREV_RESTART_SAMPLES,
};
use soundshare_core::fileshare::{
    FS_CHUNK, FS_MAX_FILE, FS_MAX_QUEUE, FS_PORT_CLOCK, FS_PORT_CTRL,
};
use soundshare_core::handshake::{
    auth_fail_frame, caps, DeviceKind, HostHandshake, PairingCode, PeerFailure, PeerHandshake,
    ServerHello,
};
use soundshare_core::limits::{
    HANDSHAKE_TIMEOUT_US, KEEPALIVE_INTERVAL_US, POST_AUTH_READ_TIMEOUT_US, UDP_MAX_DATAGRAM,
    UDP_RECV_BUF,
};
use soundshare_core::net::TagFailGuard;
use soundshare_core::pairing::{AcceptDecision, PairingPolicy};

use super::player::{Player, TrackFile};
use crate::audio_out::AudioOut;
use crate::clock::{Clock, MonoClock};
use crate::conn::{configure_stream, write_frame, ConnError, FrameReader};
use crate::ts::{TsGate, TsVerdict};

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

/// Session states reported in [`ev::STATE`].
pub mod fs_state {
    pub const IDLE: i32 = 0;
    pub const HOSTING: i32 = 1;
    pub const CONNECTING: i32 = 2;
    pub const AUTHENTICATING: i32 = 3;
    pub const CONNECTED: i32 = 4;
    pub const DISCONNECTED: i32 = 5;
}

/// Event kinds of the single Java callback `onFsEvent(kind, a, b, s, data)`.
pub mod ev {
    /// a = state, b = error.
    pub const STATE: i32 = 1;
    /// s = the 6-digit code (host).
    pub const CODE: i32 = 2;
    /// data = queue snapshot (see `encode_queue_snapshot`).
    pub const QUEUE: i32 = 3;
    /// a = play state, b = anchor position (ms), s = track hex ("" = none).
    pub const TIMELINE: i32 = 4;
    /// data = FS_PEERS plaintext (connected devices).
    pub const PEERS: i32 = 5;
    /// s = track hex, a = percent, b = bytes so far.
    pub const PROGRESS: i32 = 6;
    /// s = a short message for the user.
    pub const MESSAGE: i32 = 7;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct FsEvent {
    pub kind: i32,
    pub a: i32,
    pub b: i64,
    pub s: String,
    pub data: Vec<u8>,
}

pub trait FsSink: Send + Sync {
    fn emit(&self, e: FsEvent);
}

/// Records events (tests).
#[derive(Default)]
pub struct RecordingFsSink(pub Mutex<Vec<FsEvent>>);

impl FsSink for RecordingFsSink {
    fn emit(&self, e: FsEvent) {
        lock(&self.0).push(e);
    }
}

/// FS2 port pair. Production uses [`FsPorts::SPEC`]; tests bind ephemeral ports.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FsPorts {
    pub ctrl: u16,
    pub clock: u16,
}

impl FsPorts {
    pub const SPEC: FsPorts = FsPorts {
        ctrl: FS_PORT_CTRL,
        clock: FS_PORT_CLOCK,
    };
    pub const EPHEMERAL: FsPorts = FsPorts { ctrl: 0, clock: 0 };
}

pub fn hex(id: &[u8]) -> String {
    id.iter().map(|b| format!("{b:02x}")).collect()
}

pub fn parse_hex16(s: &str) -> Option<TrackId> {
    if s.len() != 32 {
        return None;
    }
    let mut out = [0u8; 16];
    for (i, o) in out.iter_mut().enumerate() {
        *o = u8::from_str_radix(s.get(2 * i..2 * i + 2)?, 16).ok()?;
    }
    Some(out)
}

/// A file this device has (or is receiving).
struct Local {
    file: Option<Arc<std::fs::File>>,
    path: Option<PathBuf>,
    ext: Option<String>,
    complete: bool,
}

impl Local {
    fn track_file(&self) -> Option<TrackFile> {
        if !self.complete {
            return None;
        }
        Some(TrackFile {
            file: self.file.clone()?,
            ext: self.ext.clone(),
            path: self.path.clone(),
        })
    }
}

/// Incoming transfer.
struct Incoming {
    id: TrackId,
    size: u64,
    sha256: [u8; 32],
    file: std::fs::File,
    part: PathBuf,
    done: u64,
    hasher: Sha256,
    last_progress: u64,
}

enum Out {
    Msg(FsMsg),
    Upload(TrackId),
    Accepted(u32),
    Rejected(u32),
    Close,
}

/// One authenticated connection (host: to a peer; peer: to the host).
struct Conn {
    peer_id: u8,
    ip: Ipv4Addr,
    name: String,
    chan: Arc<Mutex<SecureChannel>>,
    tx: Sender<Out>,
    /// Tracks this connection's device has complete (host side).
    ready: HashSet<TrackId>,
    /// Tracks already queued for upload on this connection.
    offered: HashSet<TrackId>,
    synced: bool,
    responder: ClockResponder,
    clock_dest: Option<SocketAddrV4>,
    last_rx_us: u64,
    last_ka_us: u64,
    closing: Arc<AtomicBool>,
}

#[derive(Clone, Copy, Debug, Default)]
struct ClockSnap {
    theta_us: Option<f64>,
    sigma_us: f64,
    skew_ppm: f64,
    locked: bool,
    rtt_us: i64,
}

struct St {
    queue: Vec<QueueItem>,
    local: HashMap<TrackId, Local>,
    timeline: TrackTimeline,
    state: i32,
    // ---- host
    sched: FsScheduler,
    policy: Option<PairingPolicy>,
    conns: BTreeMap<u8, Conn>,
    pending_play: Option<TrackId>,
    /// Epoch for which the end-of-track action was taken.
    advanced_epoch: u32,
    tag_guard: TagFailGuard,
    // ---- both
    incoming: HashMap<(u8, u32), Incoming>,
    next_xfer: u32,
    host_name: String,
    last_report_us: u64,
}

struct Inner {
    host: bool,
    name: String,
    cache: PathBuf,
    sink: Arc<dyn FsSink>,
    clock: Arc<dyn Clock>,
    stop: AtomicBool,
    st: Mutex<St>,
    player: Mutex<Option<Player>>,
    snap: Mutex<ClockSnap>,
    mode: AtomicI32,
    /// Output-side latency (a frame rendered now → presented), µs, from AAudio timestamps.
    out_latency_us: AtomicU64,
    /// `out_latency_us` holds a measurement of the current output stream.
    latency_valid: AtomicBool,
    /// Peer: the session id it authenticated with (reconnects only to that one).
    authed_session: Mutex<Option<u32>>,
    /// Free bytes in `cache` as last reported by the app (`u64::MAX` = unknown).
    free_bytes: AtomicU64,
    /// Peer: the host ended the session (FS_BYE): do not reconnect.
    host_left: AtomicBool,
    /// Test hook: records what the null sink plays (non-Android).
    #[cfg(not(target_os = "android"))]
    tap: Mutex<Option<Arc<crate::audio_out::PlaybackTap>>>,
}

/// Host lead times (D-FS11).
const PARAMS: TimelineParams = TimelineParams {
    l_play_us: 250_000,
    l_pause_us: 60_000,
    l_track_us: 500_000,
};

pub struct FsEngine {
    inner: Arc<Inner>,
    threads: Mutex<Vec<JoinHandle<()>>>,
}

fn spawn(name: &str, f: impl FnOnce() + Send + 'static) -> Option<JoinHandle<()>> {
    std::thread::Builder::new()
        .name(name.into())
        .spawn(move || {
            if std::panic::catch_unwind(std::panic::AssertUnwindSafe(f)).is_err() {
                log::error!("panic in File Share thread");
            }
        })
        .ok()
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

fn is_timeout(e: &std::io::Error) -> bool {
    matches!(
        e.kind(),
        std::io::ErrorKind::WouldBlock
            | std::io::ErrorKind::TimedOut
            | std::io::ErrorKind::Interrupted
    )
}

/// Encodes the queue for Java: `u16 count`, then per item the QUEUE_ADD plaintext prefixed by
/// its u16 length, `u8 local_ready`, and the local path (u16 length + UTF-8; empty if none).
pub fn encode_queue_snapshot(items: &[(QueueItem, bool, String)]) -> Vec<u8> {
    let mut v = Vec::new();
    v.extend_from_slice(&(items.len().min(usize::from(u16::MAX)) as u16).to_be_bytes());
    for (it, ready, path) in items.iter().take(usize::from(u16::MAX)) {
        let Ok(pt) = FsMsg::QueueAdd(it.clone()).encode() else {
            continue;
        };
        v.extend_from_slice(&(pt.len() as u16).to_be_bytes());
        v.extend_from_slice(&pt);
        v.push(u8::from(*ready));
        let pb = path.as_bytes();
        let n = pb.len().min(4096);
        v.extend_from_slice(&(n as u16).to_be_bytes());
        v.extend_from_slice(pb.get(..n).unwrap_or(&[]));
    }
    v
}

impl Inner {
    fn now(&self) -> u64 {
        self.clock.now_us()
    }

    /// Host time now (θ = 0 on the host).
    fn host_now(&self) -> Option<u64> {
        if self.host {
            return Some(self.now());
        }
        let t = lock(&self.snap).theta_us?;
        let v = self.now() as f64 + t;
        (v.is_finite() && v >= 0.0).then_some(v as u64)
    }

    fn emit(&self, kind: i32, a: i32, b: i64, s: String, data: Vec<u8>) {
        self.sink.emit(FsEvent {
            kind,
            a,
            b,
            s,
            data,
        });
    }

    fn set_state(&self, st: &mut St, s: i32, err: i32) {
        st.state = s;
        self.emit(ev::STATE, s, i64::from(err), String::new(), Vec::new());
    }

    fn emit_queue(&self, st: &St) {
        let items: Vec<(QueueItem, bool, String)> = st
            .queue
            .iter()
            .map(|it| {
                let l = st.local.get(&it.id);
                let ready = l.is_some_and(|l| l.complete);
                let path = l
                    .and_then(|l| l.path.as_ref())
                    .map(|p| p.to_string_lossy().into_owned())
                    .unwrap_or_default();
                (it.clone(), ready, path)
            })
            .collect();
        self.emit(
            ev::QUEUE,
            0,
            0,
            String::new(),
            encode_queue_snapshot(&items),
        );
    }

    fn emit_timeline(&self, t: &TrackTimeline) {
        let s = if t.has_track() {
            hex(&t.track)
        } else {
            String::new()
        };
        let pos_ms = i64::try_from(t.anchor_pos / 48).unwrap_or(i64::MAX);
        self.emit(ev::TIMELINE, t.state as i32, pos_ms, s, Vec::new());
    }

    fn emit_peers(&self, st: &St) {
        let list = peers_list(st);
        if let Ok(pt) = FsMsg::Peers(list).encode() {
            self.emit(ev::PEERS, st.conns.len() as i32, 0, String::new(), pt);
        }
    }

    fn message(&self, s: &str) {
        self.emit(ev::MESSAGE, 0, 0, s.to_owned(), Vec::new());
    }

    /// Applies the session timeline to this device's player.
    fn apply_local(&self, st: &St) {
        let tl = st.timeline;
        let file = st.local.get(&tl.track).and_then(Local::track_file);
        if let Some(p) = lock(&self.player).as_mut() {
            p.apply(&tl, file);
        }
    }

    fn send(&self, st: &St, peer_id: u8, m: FsMsg) {
        if let Some(c) = st.conns.get(&peer_id) {
            let _ = c.tx.send(Out::Msg(m));
        }
    }

    fn broadcast(&self, st: &St, m: &FsMsg) {
        for c in st.conns.values() {
            let _ = c.tx.send(Out::Msg(m.clone()));
        }
    }

    // ------------------------------------------------------------ host: timeline decisions

    /// Installs a new host timeline: broadcast, apply locally, tell the UI.
    fn host_commit(&self, st: &mut St, tl: TrackTimeline) {
        st.timeline = tl;
        st.pending_play = None;
        self.broadcast(st, &FsMsg::Timeline(tl));
        self.apply_local(st);
        self.emit_timeline(&tl);
        if tl.has_track() {
            self.prioritize_uploads(st, tl.track);
        }
    }

    fn queue_index(st: &St, id: &TrackId) -> Option<usize> {
        st.queue.iter().position(|q| q.id == *id)
    }

    fn host_has(st: &St, id: &TrackId) -> bool {
        st.local.get(id).is_some_and(|l| l.complete)
    }

    fn host_play_track(&self, st: &mut St, id: TrackId, now: u64) {
        if Self::queue_index(st, &id).is_none() {
            return;
        }
        if !Self::host_has(st, &id) {
            // Still uploading from the device that added it: play when it arrives.
            st.pending_play = Some(id);
            self.message("Waiting for the song to arrive from the phone that added it…");
            return;
        }
        if let Some(tl) = st.sched.change_track(now, id) {
            self.host_commit(st, tl);
        }
    }

    fn host_request(&self, st: &mut St, act: u8, id: TrackId, pos48: u64) {
        let now = self.now();
        let cur = *st.sched.current();
        let tl = match act {
            action::PLAY | action::TOGGLE => {
                if act == action::TOGGLE && cur.state == PlayState::Playing {
                    st.sched.pause(now)
                } else if cur.has_track() {
                    st.sched.play(now)
                } else {
                    if let Some(first) = st.queue.first().map(|q| q.id) {
                        self.host_play_track(st, first, now);
                    }
                    None
                }
            }
            action::PAUSE => st.sched.pause(now),
            action::SEEK => st.sched.seek(now, pos48),
            action::TRACK => {
                self.host_play_track(st, id, now);
                None
            }
            action::NEXT | action::PREV => {
                if st.queue.is_empty() {
                    None
                } else {
                    let n = st.queue.len();
                    let i = Self::queue_index(st, &cur.track);
                    if act == action::PREV
                        && cur.has_track()
                        && cur.pos_at(now) > PREV_RESTART_SAMPLES
                    {
                        st.sched.seek(now, 0)
                    } else {
                        let j = match (i, act) {
                            (Some(i), action::NEXT) => (i + 1) % n,
                            (Some(i), _) => (i + n - 1) % n,
                            (None, _) => 0,
                        };
                        if let Some(next) = st.queue.get(j).map(|q| q.id) {
                            self.host_play_track(st, next, now);
                        }
                        None
                    }
                }
            }
            action::STOP => st.sched.stop(now),
            _ => None,
        };
        if let Some(tl) = tl {
            self.host_commit(st, tl);
        }
    }

    /// End of track (host tick): gapless auto-advance when every device has the next track,
    /// otherwise a normal track change at the end; the last track rewinds paused (legacy).
    fn host_end_of_track(&self, st: &mut St) {
        let tl = st.timeline;
        if tl.state != PlayState::Playing || st.advanced_epoch == tl.epoch {
            return;
        }
        let (len, finished) = {
            let g = lock(&self.player);
            let Some(p) = g.as_ref() else { return };
            let len = p.len48_of(tl.epoch);
            let finished = p
                .current()
                .is_some_and(|c| c.epoch == tl.epoch && (c.finished || c.failed));
            (len, finished)
        };
        let now = self.now();
        let next = Self::queue_index(st, &tl.track)
            .and_then(|i| st.queue.get(i + 1))
            .map(|q| q.id);
        if let (Some(len), Some(next)) = (len, next) {
            let Some(end) = tl.end_host_us(len) else {
                return;
            };
            let all_ready =
                Self::host_has(st, &next) && st.conns.values().all(|c| c.ready.contains(&next));
            if all_ready && now.saturating_add(PARAMS.l_track_us + 200_000) >= end {
                st.advanced_epoch = tl.epoch;
                if let Some(t2) = st.sched.auto_advance(next, len) {
                    self.host_commit(st, t2);
                }
                return;
            }
            if now >= end {
                st.advanced_epoch = tl.epoch;
                self.host_play_track(st, next, now);
            }
            return;
        }
        let ended = finished
            || len
                .and_then(|l| tl.end_host_us(l))
                .is_some_and(|e| now >= e);
        if ended {
            st.advanced_epoch = tl.epoch;
            match next {
                Some(n) => self.host_play_track(st, n, now),
                None => {
                    if let Some(t2) = st.sched.select_paused(now, tl.track) {
                        self.host_commit(st, t2);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ host: queue and files

    fn host_queue_add(&self, st: &mut St, it: QueueItem) -> bool {
        if st.queue.len() >= FS_MAX_QUEUE || Self::queue_index(st, &it.id).is_some() {
            return false;
        }
        st.queue.push(it.clone());
        self.broadcast(st, &FsMsg::QueueAdd(it.clone()));
        self.emit_queue(st);
        if Self::host_has(st, &it.id) {
            let ids: Vec<u8> = st.conns.keys().copied().collect();
            for id in ids {
                self.queue_upload(st, id, it.id);
            }
        }
        true
    }

    fn host_queue_remove(&self, st: &mut St, id: TrackId) {
        let Some(i) = Self::queue_index(st, &id) else {
            return;
        };
        st.queue.remove(i);
        self.broadcast(st, &FsMsg::QueueRemove { id });
        if st.timeline.track == id {
            let now = self.now();
            let next = st
                .queue
                .get(i.min(st.queue.len().saturating_sub(1)))
                .map(|q| q.id);
            match next {
                Some(n) if st.timeline.state == PlayState::Playing => {
                    self.host_play_track(st, n, now)
                }
                _ => {
                    if let Some(t) = st.sched.stop(now) {
                        self.host_commit(st, t);
                    }
                }
            }
        }
        self.emit_queue(st);
    }

    fn host_queue_move(&self, st: &mut St, id: TrackId, to: u16) {
        let Some(i) = Self::queue_index(st, &id) else {
            return;
        };
        let it = st.queue.remove(i);
        let to = usize::from(to).min(st.queue.len());
        st.queue.insert(to, it);
        self.broadcast(st, &FsMsg::QueueMove { id, to: to as u16 });
        self.emit_queue(st);
    }

    fn queue_upload(&self, st: &mut St, peer_id: u8, id: TrackId) {
        if let Some(c) = st.conns.get_mut(&peer_id) {
            if !c.ready.contains(&id) && c.offered.insert(id) {
                let _ = c.tx.send(Out::Upload(id));
            }
        }
    }

    /// Host: offers every complete track to every peer that lacks it, `first` first.
    fn prioritize_uploads(&self, st: &mut St, first: TrackId) {
        if !self.host {
            return;
        }
        let mut order: Vec<TrackId> = Vec::new();
        if let Some(i) = Self::queue_index(st, &first) {
            order.push(first);
            if let Some(n) = st.queue.get(i + 1) {
                order.push(n.id);
            }
        }
        order.extend(st.queue.iter().map(|q| q.id));
        let ids: Vec<u8> = st.conns.keys().copied().collect();
        for t in order {
            if !Self::host_has(st, &t) {
                continue;
            }
            for &p in &ids {
                self.queue_upload(st, p, t);
            }
        }
    }

    /// A track became complete on this device (added locally or received and verified).
    fn on_local_complete(&self, st: &mut St, id: TrackId) {
        self.emit_queue(st);
        if self.host {
            if st.pending_play == Some(id) {
                let now = self.now();
                self.host_play_track(st, id, now);
            }
            let ids: Vec<u8> = st.conns.keys().copied().collect();
            for p in ids {
                self.queue_upload(st, p, id);
            }
        } else {
            self.send(st, 0, FsMsg::Ready { id });
        }
        if st.timeline.track == id {
            self.apply_local(st);
        }
    }

    // ------------------------------------------------------------ messages from a connection

    fn on_msg(&self, peer_id: u8, m: FsMsg) -> bool {
        let mut st = lock(&self.st);
        if let Some(c) = st.conns.get_mut(&peer_id) {
            c.last_rx_us = self.now();
        }
        match m {
            FsMsg::Keepalive { .. } => {}
            FsMsg::Bye { .. } => {
                if !self.host {
                    self.host_left.store(true, Ordering::Release);
                    self.message("The host ended the session");
                }
                return false;
            }
            FsMsg::FileOffer {
                xfer,
                id,
                size,
                sha256,
            } => self.on_offer(&mut st, peer_id, xfer, id, size, sha256),
            FsMsg::FileData { xfer, offset, data } => {
                return self.on_data(&mut st, peer_id, xfer, offset, &data)
            }
            FsMsg::FileAccept { xfer } => {
                if let Some(c) = st.conns.get(&peer_id) {
                    let _ = c.tx.send(Out::Accepted(xfer));
                }
            }
            FsMsg::FileReject { xfer, reason } => {
                if let Some(c) = st.conns.get(&peer_id) {
                    let _ = c.tx.send(Out::Rejected(xfer));
                }
                if reason == reject::HAVE {
                    // The receiver already has it (sends READY too).
                }
            }
            FsMsg::FileDone { .. } => {}
            _ if self.host => self.on_host_msg(&mut st, peer_id, m),
            _ => self.on_peer_msg(&mut st, m),
        }
        true
    }

    fn on_host_msg(&self, st: &mut St, peer_id: u8, m: FsMsg) {
        match m {
            FsMsg::Request { action, id, pos48 } => self.host_request(st, action, id, pos48),
            FsMsg::Ready { id } => {
                if let Some(c) = st.conns.get_mut(&peer_id) {
                    c.ready.insert(id);
                }
                self.emit_peers(st);
            }
            FsMsg::QueueAdd(mut it) => {
                it.owner = peer_id;
                if it.size == 0 || it.size > FS_MAX_FILE {
                    return;
                }
                self.host_queue_add(st, it);
            }
            FsMsg::QueueRemove { id } => self.host_queue_remove(st, id),
            FsMsg::QueueMove { id, to } => self.host_queue_move(st, id, to),
            FsMsg::SyncReport { locked, .. } => {
                let changed = st.conns.get_mut(&peer_id).is_some_and(|c| {
                    let ch = c.synced != locked;
                    c.synced = locked;
                    ch
                });
                if changed {
                    self.broadcast_peers(st);
                }
            }
            _ => {}
        }
    }

    fn on_peer_msg(&self, st: &mut St, m: FsMsg) {
        match m {
            FsMsg::SessionInfo { host_name } => {
                st.host_name = soundshare_core::wire::display_safe_name(&host_name);
            }
            FsMsg::QueueReset => {
                st.queue.clear();
                self.emit_queue(st);
            }
            FsMsg::QueueAdd(it) => {
                if st.queue.len() < FS_MAX_QUEUE && Self::queue_index(st, &it.id).is_none() {
                    // A file we already have from an earlier session or our own add.
                    st.queue.push(it.clone());
                    let have = st.local.get(&it.id).is_some_and(|l| l.complete);
                    if have {
                        self.send(st, 0, FsMsg::Ready { id: it.id });
                    }
                    self.emit_queue(st);
                }
            }
            FsMsg::QueueRemove { id } => {
                if let Some(i) = Self::queue_index(st, &id) {
                    st.queue.remove(i);
                    self.emit_queue(st);
                }
            }
            FsMsg::QueueMove { id, to } => {
                if let Some(i) = Self::queue_index(st, &id) {
                    let it = st.queue.remove(i);
                    let to = usize::from(to).min(st.queue.len());
                    st.queue.insert(to, it);
                    self.emit_queue(st);
                }
            }
            FsMsg::Timeline(t) => {
                st.timeline = t;
                self.apply_local(st);
                self.emit_timeline(&t);
            }
            FsMsg::Peers(list) => {
                if let Ok(pt) = FsMsg::Peers(list.clone()).encode() {
                    self.emit(ev::PEERS, list.len() as i32, 0, st.host_name.clone(), pt);
                }
            }
            _ => {}
        }
    }

    fn broadcast_peers(&self, st: &St) {
        let m = FsMsg::Peers(peers_list(st));
        self.broadcast(st, &m);
        self.emit_peers(st);
    }

    // ------------------------------------------------------------ receiving files

    fn on_offer(&self, st: &mut St, from: u8, xfer: u32, id: TrackId, size: u64, sha: [u8; 32]) {
        let reply = |st: &St, m: FsMsg| self.send(st, from, m);
        let Some(item) = st.queue.iter().find(|q| q.id == id).cloned() else {
            reply(
                st,
                FsMsg::FileReject {
                    xfer,
                    reason: reject::UNKNOWN_TRACK,
                },
            );
            return;
        };
        if st.local.get(&id).is_some_and(|l| l.complete) {
            reply(
                st,
                FsMsg::FileReject {
                    xfer,
                    reason: reject::HAVE,
                },
            );
            if !self.host {
                self.send(st, 0, FsMsg::Ready { id });
            } else if let Some(c) = st.conns.get_mut(&from) {
                c.ready.insert(id);
            }
            return;
        }
        if size != item.size || sha != item.sha256 || size > FS_MAX_FILE {
            reply(
                st,
                FsMsg::FileReject {
                    xfer,
                    reason: reject::TOO_BIG,
                },
            );
            return;
        }
        if st.incoming.values().any(|i| i.id == id) {
            reply(
                st,
                FsMsg::FileReject {
                    xfer,
                    reason: reject::BUSY,
                },
            );
            return;
        }
        if !space_ok(self.free_bytes.load(Ordering::Acquire), size) {
            reply(
                st,
                FsMsg::FileReject {
                    xfer,
                    reason: reject::NO_SPACE,
                },
            );
            self.message("Not enough free space to receive a song");
            return;
        }
        let part = self.cache.join(format!("fileshare_{}.part", hex(&id)));
        let file = match std::fs::File::create(&part) {
            Ok(f) => f,
            Err(_) => {
                reply(
                    st,
                    FsMsg::FileReject {
                        xfer,
                        reason: reject::NO_SPACE,
                    },
                );
                return;
            }
        };
        st.incoming.insert(
            (from, xfer),
            Incoming {
                id,
                size,
                sha256: sha,
                file,
                part,
                done: 0,
                hasher: Sha256::new(),
                last_progress: 0,
            },
        );
        reply(st, FsMsg::FileAccept { xfer });
    }

    /// Returns false to drop the connection (protocol violation).
    fn on_data(&self, st: &mut St, from: u8, xfer: u32, offset: u64, data: &[u8]) -> bool {
        let key = (from, xfer);
        let Some(inc) = st.incoming.get_mut(&key) else {
            return true; // cancelled or unknown: ignore
        };
        if offset != inc.done || inc.done + data.len() as u64 > inc.size {
            let inc = st.incoming.remove(&key);
            if let Some(i) = inc {
                let _ = std::fs::remove_file(&i.part);
            }
            return false;
        }
        if inc.file.write_all(data).is_err() {
            if let Some(i) = st.incoming.remove(&key) {
                let _ = std::fs::remove_file(&i.part);
            }
            self.send(st, from, FsMsg::FileDone { xfer, ok: false });
            self.message("Could not save a received song (storage full?)");
            return true;
        }
        inc.hasher.update(data);
        inc.done += data.len() as u64;
        let (id, done, size) = (inc.id, inc.done, inc.size);
        if done - inc.last_progress >= 256 * 1024 || done == size {
            inc.last_progress = done;
            let pct = (done.saturating_mul(100) / size.max(1)) as i32;
            self.emit(ev::PROGRESS, pct, done as i64, hex(&id), Vec::new());
        }
        if done < size {
            return true;
        }
        let Some(inc) = st.incoming.remove(&key) else {
            return true;
        };
        let digest: [u8; 32] = inc.hasher.finalize().into();
        let _ = inc.file.sync_all();
        drop(inc.file);
        if digest != inc.sha256 {
            let _ = std::fs::remove_file(&inc.part);
            self.send(st, from, FsMsg::FileDone { xfer, ok: false });
            self.message("A received song was corrupted and was discarded");
            return true;
        }
        let ext = st
            .queue
            .iter()
            .find(|q| q.id == id)
            .map(|q| ext_for(&q.name, &q.mime))
            .unwrap_or_else(|| "bin".to_owned());
        let path = self.cache.join(format!("fileshare_{}.{ext}", hex(&id)));
        if std::fs::rename(&inc.part, &path).is_err() {
            let _ = std::fs::remove_file(&inc.part);
            self.send(st, from, FsMsg::FileDone { xfer, ok: false });
            return true;
        }
        let file = std::fs::File::open(&path).ok().map(Arc::new);
        st.local.insert(
            id,
            Local {
                complete: file.is_some(),
                file,
                path: Some(path),
                ext: Some(ext),
            },
        );
        self.send(st, from, FsMsg::FileDone { xfer, ok: true });
        if self.host {
            if let Some(c) = st.conns.get_mut(&from) {
                c.ready.insert(id);
            }
        }
        self.on_local_complete(st, id);
        true
    }
}

fn peers_list(st: &St) -> Vec<PeerEntry> {
    st.conns
        .values()
        .map(|c| PeerEntry {
            peer_id: c.peer_id,
            name: c.name.clone(),
            synced: c.synced,
        })
        .collect()
}

/// `size + 64 MiB ≤ free space` (FILESHARE_SYNC_SPEC §4.3); unknown free space passes (a write
/// failure still aborts the transfer cleanly).
fn space_ok(free: u64, size: u64) -> bool {
    free == u64::MAX || size.saturating_add(64 << 20) <= free
}

/// File extension from the name, else from the MIME type (decoder hint and cache name).
pub fn ext_for(name: &str, mime: &str) -> String {
    let from_name = name
        .rsplit_once('.')
        .map(|(_, e)| e.to_ascii_lowercase())
        .filter(|e| (1..=5).contains(&e.len()) && e.chars().all(|c| c.is_ascii_alphanumeric()));
    if let Some(e) = from_name {
        return e;
    }
    match mime {
        "audio/flac" | "audio/x-flac" => "flac",
        "audio/mpeg" | "audio/mp3" => "mp3",
        "audio/wav" | "audio/x-wav" | "audio/wave" => "wav",
        "audio/ogg" | "audio/vorbis" => "ogg",
        "audio/opus" => "opus",
        "audio/mp4" | "audio/m4a" | "audio/x-m4a" | "audio/aac" => "m4a",
        "audio/x-matroska" => "mka",
        _ => "bin",
    }
    .to_owned()
}

// ================================================================== connection I/O

fn send_sealed(stream: &TcpStream, chan: &Mutex<SecureChannel>, m: &FsMsg) -> bool {
    let Ok(pt) = m.encode() else { return true };
    let frame = lock(chan).seal_ctrl_frame(m.msg_type(), &pt);
    match frame {
        Ok(f) => write_frame(stream, &f).is_ok(),
        Err(_) => false,
    }
}

struct Upload {
    xfer: u32,
    file: Arc<std::fs::File>,
    size: u64,
    offset: u64,
    started: bool,
    since: Instant,
}

/// Writer thread of one connection: seals and writes every frame in order; file chunks are
/// sent between control messages, one transfer at a time.
fn writer_loop(
    inner: Arc<Inner>,
    peer_id: u8,
    stream: TcpStream,
    chan: Arc<Mutex<SecureChannel>>,
    rx: Receiver<Out>,
    closing: Arc<AtomicBool>,
) {
    let mut pending: VecDeque<TrackId> = VecDeque::new();
    let mut active: Option<Upload> = None;
    let mut buf = vec![0u8; FS_CHUNK];
    'outer: while !inner.stop.load(Ordering::Acquire) && !closing.load(Ordering::Acquire) {
        let wait = if active.as_ref().is_some_and(|u| u.started) {
            Duration::from_millis(0)
        } else {
            Duration::from_millis(50)
        };
        let first = match rx.recv_timeout(wait) {
            Ok(o) => Some(o),
            Err(RecvTimeoutError::Timeout) => None,
            Err(RecvTimeoutError::Disconnected) => break,
        };
        let mut batch: Vec<Out> = first.into_iter().collect();
        while let Ok(o) = rx.try_recv() {
            batch.push(o);
        }
        for o in batch {
            match o {
                Out::Msg(m) => {
                    if !send_sealed(&stream, &chan, &m) {
                        break 'outer;
                    }
                }
                Out::Upload(id) => pending.push_back(id),
                Out::Accepted(x) => {
                    if let Some(u) = active.as_mut().filter(|u| u.xfer == x) {
                        u.started = true;
                    }
                }
                Out::Rejected(x) => {
                    if active.as_ref().is_some_and(|u| u.xfer == x) {
                        active = None;
                    }
                }
                Out::Close => break 'outer,
            }
        }
        if active.is_none() {
            while let Some(id) = pending.pop_front() {
                let (file, size, sha, xfer) = {
                    let mut st = lock(&inner.st);
                    let peer_has = st
                        .conns
                        .get(&peer_id)
                        .is_some_and(|c| c.ready.contains(&id));
                    let item = st.queue.iter().find(|q| q.id == id).cloned();
                    let file = st
                        .local
                        .get(&id)
                        .filter(|l| l.complete)
                        .and_then(|l| l.file.clone());
                    st.next_xfer = st.next_xfer.wrapping_add(1).max(1);
                    match (item, file, peer_has) {
                        (Some(it), Some(f), false) => (f, it.size, it.sha256, st.next_xfer),
                        _ => continue,
                    }
                };
                let offer = FsMsg::FileOffer {
                    xfer,
                    id,
                    size,
                    sha256: sha,
                };
                if !send_sealed(&stream, &chan, &offer) {
                    break 'outer;
                }
                active = Some(Upload {
                    xfer,
                    file,
                    size,
                    offset: 0,
                    started: false,
                    since: Instant::now(),
                });
                break;
            }
        }
        if let Some(u) = active.as_mut() {
            if !u.started {
                if u.since.elapsed() > Duration::from_secs(15) {
                    active = None;
                }
                continue;
            }
            // A few chunks per round, then look at control again.
            for _ in 0..8 {
                let left = u.size - u.offset;
                if left == 0 {
                    break;
                }
                let n = (left.min(FS_CHUNK as u64)) as usize;
                let Some(chunk) = buf.get_mut(..n) else { break };
                if u.file.read_exact_at(chunk, u.offset).is_err() {
                    log::warn!("File Share: reading a shared file failed");
                    u.offset = u.size;
                    break;
                }
                let m = FsMsg::FileData {
                    xfer: u.xfer,
                    offset: u.offset,
                    data: chunk.to_vec(),
                };
                if !send_sealed(&stream, &chan, &m) {
                    break 'outer;
                }
                u.offset += n as u64;
            }
            if u.offset >= u.size {
                active = None;
            }
        }
    }
    closing.store(true, Ordering::Release);
    let _ = stream.shutdown(std::net::Shutdown::Both);
}

/// Reader loop of one connection (runs on the connection's own thread).
fn reader_loop(
    inner: &Arc<Inner>,
    peer_id: u8,
    mut r: FrameReader,
    chan: &Arc<Mutex<SecureChannel>>,
    closing: &AtomicBool,
) -> i32 {
    let _ = r
        .stream()
        .set_read_timeout(Some(Duration::from_millis(100)));
    let mut frames = Vec::new();
    while !inner.stop.load(Ordering::Acquire) && !closing.load(Ordering::Acquire) {
        frames.clear();
        if let Err(e) = r.poll(&mut frames) {
            return match e {
                ConnError::Timeout => ERR_TIMEOUT,
                _ => ERR_IO,
            };
        }
        for f in frames.drain(..) {
            let opened = lock(chan).open(StreamId::Ctrl, &f);
            let Ok(o) = opened else {
                return ERR_AUTH_FAILED; // §6.3: every TCP envelope error is fatal
            };
            match FsMsg::parse(o.msg_type, &o.plaintext) {
                Ok(Some(m)) => {
                    if !inner.on_msg(peer_id, m) {
                        return OK;
                    }
                }
                Ok(None) => {}
                Err(_) => return ERR_IO,
            }
        }
    }
    OK
}

// ================================================================== engine

impl FsEngine {
    pub fn new(host: bool, name: &str, cache_dir: PathBuf, sink: Arc<dyn FsSink>) -> Self {
        Self::with_clock(host, name, cache_dir, sink, Arc::new(MonoClock))
    }

    pub fn with_clock(
        host: bool,
        name: &str,
        cache_dir: PathBuf,
        sink: Arc<dyn FsSink>,
        clock: Arc<dyn Clock>,
    ) -> Self {
        let _ = std::fs::create_dir_all(&cache_dir);
        Self {
            inner: Arc::new(Inner {
                host,
                name: soundshare_core::wire::truncate_name(name),
                cache: cache_dir,
                sink,
                clock,
                stop: AtomicBool::new(false),
                st: Mutex::new(St {
                    queue: Vec::new(),
                    local: HashMap::new(),
                    timeline: TrackTimeline::default(),
                    state: fs_state::IDLE,
                    sched: FsScheduler::new(PARAMS),
                    policy: None,
                    conns: BTreeMap::new(),
                    pending_play: None,
                    advanced_epoch: 0,
                    tag_guard: TagFailGuard::default(),
                    incoming: HashMap::new(),
                    next_xfer: 0,
                    host_name: String::new(),
                    last_report_us: 0,
                }),
                player: Mutex::new(None),
                snap: Mutex::new(ClockSnap::default()),
                mode: AtomicI32::new(0),
                out_latency_us: AtomicU64::new(40_000),
                latency_valid: AtomicBool::new(false),
                authed_session: Mutex::new(None),
                free_bytes: AtomicU64::new(u64::MAX),
                host_left: AtomicBool::new(false),
                #[cfg(not(target_os = "android"))]
                tap: Mutex::new(None),
            }),
            threads: Mutex::new(Vec::new()),
        }
    }

    pub fn is_host(&self) -> bool {
        self.inner.host
    }

    fn push_thread(&self, h: Option<JoinHandle<()>>) {
        if let Some(h) = h {
            lock(&self.threads).push(h);
        }
    }

    /// Host: binds TCP `ports.ctrl` and UDP `ports.clock`, shows a code, starts playback.
    pub fn start_host(&self, net: u64, ports: FsPorts) -> Result<FsPorts, i32> {
        if !self.inner.host {
            return Err(ERR_INVALID_STATE);
        }
        let listener = TcpListener::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, ports.ctrl))
            .map_err(|_| ERR_PORT_IN_USE)?;
        let udp = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, ports.clock))
            .map_err(|_| ERR_PORT_IN_USE)?;
        let _ = crate::sys::bind_fd_to_network(net, listener.as_raw_fd());
        let _ = crate::sys::bind_fd_to_network(net, udp.as_raw_fd());
        let bound = FsPorts {
            ctrl: listener
                .local_addr()
                .map(|a| a.port())
                .unwrap_or(ports.ctrl),
            clock: udp.local_addr().map(|a| a.port()).unwrap_or(ports.clock),
        };
        let _ = listener.set_nonblocking(true);
        let _ = udp.set_read_timeout(Some(Duration::from_millis(100)));
        let code = {
            let mut st = lock(&self.inner.st);
            let p = PairingPolicy::new(&mut OsRng);
            let code = p.code().to_display_string();
            st.policy = Some(p);
            self.inner.set_state(&mut st, fs_state::HOSTING, OK);
            code
        };
        self.inner.emit(ev::CODE, 0, 0, code, Vec::new());
        let i = self.inner.clone();
        self.push_thread(spawn("fs-accept", move || accept_loop(i, listener, net)));
        let i = self.inner.clone();
        let udp = Arc::new(udp);
        self.push_thread(spawn("fs-clock", move || host_clock_loop(i, udp)));
        self.start_common();
        Ok(bound)
    }

    /// Peer: connects to `host` with the 6-digit `code`.
    pub fn connect(&self, host: Ipv4Addr, code: &str, net: u64, ports: FsPorts) -> i32 {
        if self.inner.host {
            return ERR_INVALID_STATE;
        }
        let Ok(code) = PairingCode::parse(code) else {
            return ERR_INVALID_ARG;
        };
        {
            let mut st = lock(&self.inner.st);
            self.inner.set_state(&mut st, fs_state::CONNECTING, OK);
        }
        let i = self.inner.clone();
        self.push_thread(spawn("fs-session", move || {
            peer_session(i, host, code, net, ports)
        }));
        self.start_common();
        OK
    }

    fn start_common(&self) {
        let i = self.inner.clone();
        self.push_thread(spawn("fs-tick", move || tick_loop(i)));
        let i = self.inner.clone();
        self.push_thread(spawn("fs-render", move || render_loop(i)));
    }

    /// Stops every thread (≤ ~2 s) and deletes received cache files.
    pub fn stop(&self) {
        self.inner.stop.store(true, Ordering::Release);
        {
            let st = lock(&self.inner.st);
            for c in st.conns.values() {
                let _ = c.tx.send(Out::Msg(FsMsg::Bye { reason: 0 }));
                let _ = c.tx.send(Out::Close);
            }
        }
        let threads: Vec<_> = lock(&self.threads).drain(..).collect();
        for t in threads {
            join_bounded(t, Duration::from_millis(1500));
        }
        if let Some(p) = lock(&self.inner.player).as_mut() {
            p.clear();
        }
        *lock(&self.inner.player) = None;
        let mut st = lock(&self.inner.st);
        st.conns.clear();
        for (_, inc) in st.incoming.drain() {
            let _ = std::fs::remove_file(&inc.part);
        }
        let paths: Vec<PathBuf> = st
            .local
            .values()
            .filter_map(|l| l.path.clone())
            .filter(|p| p.starts_with(&self.inner.cache))
            .collect();
        for p in paths {
            let _ = std::fs::remove_file(p);
        }
        if st.state != fs_state::DISCONNECTED {
            self.inner.set_state(&mut st, fs_state::DISCONNECTED, OK);
        }
    }

    /// Adds a local file to the queue. Hashing runs in the background; the track appears in
    /// the queue (and goes to the other devices) when it is done. Returns the new track id.
    pub fn add_local_track(
        &self,
        file: std::fs::File,
        mut item: QueueItem,
    ) -> Result<TrackId, i32> {
        let size = file.metadata().map(|m| m.len()).map_err(|_| ERR_IO)?;
        if size == 0 || size > FS_MAX_FILE {
            return Err(ERR_UNSUPPORTED);
        }
        let mut id = [0u8; 16];
        OsRng.fill_bytes(&mut id);
        item.id = id;
        item.size = size;
        let file = Arc::new(file);
        let inner = self.inner.clone();
        let spawned = spawn("fs-hash", move || {
            let mut h = Sha256::new();
            let mut buf = vec![0u8; 256 * 1024];
            let mut off = 0u64;
            while off < size {
                let n = ((size - off).min(buf.len() as u64)) as usize;
                let Some(b) = buf.get_mut(..n) else { return };
                if file.read_exact_at(b, off).is_err() {
                    inner.message("Could not read that song");
                    return;
                }
                h.update(&*b);
                off += n as u64;
            }
            item.sha256 = h.finalize().into();
            let ext = ext_for(&item.name, &item.mime);
            let mut st = lock(&inner.st);
            st.local.insert(
                id,
                Local {
                    file: Some(file),
                    path: None,
                    ext: Some(ext),
                    complete: true,
                },
            );
            if inner.host {
                item.owner = 0;
                inner.host_queue_add(&mut st, item);
                inner.on_local_complete(&mut st, id);
            } else {
                // Our copy is complete; the host asks for it with its own offer flow: we
                // announce the item and then upload it.
                st.queue.push(item.clone());
                inner.emit_queue(&st);
                inner.send(&st, 0, FsMsg::QueueAdd(item));
                if let Some(c) = st.conns.get(&0) {
                    let _ = c.tx.send(Out::Upload(id));
                }
            }
        });
        if spawned.is_none() {
            return Err(ERR_INTERNAL);
        }
        Ok(id)
    }

    /// Playback control (`action::*`). The host decides; a peer asks the host.
    pub fn request(&self, act: u8, id: TrackId, pos48: u64) -> i32 {
        if !(action::PLAY..=action::STOP).contains(&act) {
            return ERR_INVALID_ARG;
        }
        let mut st = lock(&self.inner.st);
        if self.inner.host {
            self.inner.host_request(&mut st, act, id, pos48);
            OK
        } else if st.conns.contains_key(&0) {
            self.inner.send(
                &st,
                0,
                FsMsg::Request {
                    action: act,
                    id,
                    pos48,
                },
            );
            OK
        } else {
            ERR_INVALID_STATE
        }
    }

    pub fn remove(&self, id: TrackId) -> i32 {
        let mut st = lock(&self.inner.st);
        if self.inner.host {
            self.inner.host_queue_remove(&mut st, id);
        } else {
            self.inner.send(&st, 0, FsMsg::QueueRemove { id });
        }
        OK
    }

    pub fn move_to(&self, id: TrackId, to: u16) -> i32 {
        let mut st = lock(&self.inner.st);
        if self.inner.host {
            self.inner.host_queue_move(&mut st, id, to);
        } else {
            self.inner.send(&st, 0, FsMsg::QueueMove { id, to });
        }
        OK
    }

    /// The app reports the cache directory's usable space (Java `File.getUsableSpace`).
    pub fn set_free_bytes(&self, free: u64) {
        self.inner.free_bytes.store(free, Ordering::Release);
    }

    pub fn set_channel_mode(&self, mode: i32) -> i32 {
        let Some(m) = ChannelMode::from_i32(mode) else {
            return ERR_INVALID_ARG;
        };
        self.inner.mode.store(m as i32, Ordering::Release);
        OK
    }

    /// Audible track position in ms (host timeline at host-now), or −1.
    pub fn position_ms(&self) -> i64 {
        let st = lock(&self.inner.st);
        let tl = st.timeline;
        drop(st);
        if !tl.has_track() {
            return -1;
        }
        let Some(now) = self.inner.host_now() else {
            return -1;
        };
        i64::try_from(tl.pos_at(now) / 48).unwrap_or(-1)
    }

    /// Status for the UI: `[state, play_state, position_ms, devices, clock_locked, rtt_us,
    /// sigma_us, pll_ppm×100, underrun_frames, pll_locked, queue_len, track_index]`.
    pub fn status(&self, out: &mut [i64; 12]) {
        let st = lock(&self.inner.st);
        let tl = st.timeline;
        out[0] = i64::from(st.state);
        out[1] = tl.state as i64;
        out[3] = st.conns.len() as i64;
        out[10] = st.queue.len() as i64;
        out[11] = Inner::queue_index(&st, &tl.track).map_or(-1, |i| i as i64);
        drop(st);
        out[2] = self.position_ms();
        let c = *lock(&self.inner.snap);
        out[4] = i64::from(self.inner.host || c.locked);
        out[5] = c.rtt_us;
        out[6] = c.sigma_us as i64;
        let g = lock(&self.inner.player);
        if let Some(p) = g.as_ref() {
            out[7] = (p.playout.pll().ppm() * 100.0).round() as i64;
            out[8] = p.underrun_frames as i64;
            out[9] = i64::from(p.playout.pll().locked());
        }
    }

    /// Test hook (non-Android): record everything this device plays. Call before starting.
    #[cfg(not(target_os = "android"))]
    pub fn enable_playback_tap(&self) -> Arc<crate::audio_out::PlaybackTap> {
        let t = Arc::new(crate::audio_out::PlaybackTap::default());
        *lock(&self.inner.tap) = Some(t.clone());
        t
    }

    /// Test hook: the audible-path state of this device's player.
    pub fn debug_player(&self) -> Option<(u64, bool, f64)> {
        let g = lock(&self.inner.player);
        g.as_ref().map(|p| {
            (
                p.cursor(),
                p.playout.pll().locked(),
                p.playout.pll().e_f_us(),
            )
        })
    }

    /// Test hook: the current timeline.
    pub fn timeline(&self) -> TrackTimeline {
        lock(&self.inner.st).timeline
    }

    /// Test hook: tracks this device has complete.
    pub fn complete_tracks(&self) -> Vec<TrackId> {
        lock(&self.inner.st)
            .local
            .iter()
            .filter(|(_, l)| l.complete)
            .map(|(k, _)| *k)
            .collect()
    }

    /// Test hook: connected devices (host) or 1 when connected (peer).
    pub fn connections(&self) -> usize {
        lock(&self.inner.st).conns.len()
    }
}

impl Drop for FsEngine {
    fn drop(&mut self) {
        self.stop();
    }
}

// ================================================================== host threads

fn accept_loop(inner: Arc<Inner>, l: TcpListener, net: u64) {
    while !inner.stop.load(Ordering::Acquire) {
        match l.accept() {
            Ok((s, SocketAddr::V4(src))) => {
                let ip = *src.ip();
                let ok = {
                    let now = inner.now();
                    let mut st = lock(&inner.st);
                    st.policy
                        .as_mut()
                        .is_some_and(|p| p.on_accept(ip, now) == AcceptDecision::Proceed)
                };
                if !ok {
                    drop(s);
                    continue;
                }
                let i = inner.clone();
                if spawn("fs-conn", move || host_connection(i, s, ip, net)).is_none() {
                    if let Some(p) = lock(&inner.st).policy.as_mut() {
                        p.handshake_ended(ip);
                    }
                }
            }
            Ok(_) => {}
            Err(e) if is_timeout(&e) => std::thread::sleep(Duration::from_millis(50)),
            Err(_) => std::thread::sleep(Duration::from_millis(100)),
        }
    }
}

fn host_connection(inner: Arc<Inner>, s: TcpStream, ip: Ipv4Addr, net: u64) {
    let ended = |inner: &Inner| {
        if let Some(p) = lock(&inner.st).policy.as_mut() {
            p.handshake_ended(ip);
        }
    };
    let _ = s.set_nonblocking(false);
    configure_stream(&s);
    let _ = crate::sys::bind_fd_to_network(net, s.as_raw_fd());
    let Ok(wr) = s.try_clone() else {
        ended(&inner);
        return;
    };
    let mut r = FrameReader::new(s);
    let deadline = Instant::now() + Duration::from_micros(HANDSHAKE_TIMEOUT_US);
    let fail = |reason: AuthFailReason| {
        let _ = write_frame(&wr, &auth_fail_frame(reason));
    };
    let hs_result = (|| -> Result<soundshare_core::handshake::Established, ()> {
        let body = r
            .read_frame_until(deadline)
            .map_err(|_| fail(AuthFailReason::Timeout))?;
        let mut hs = {
            let st = lock(&inner.st);
            let p = st.policy.as_ref().ok_or(())?;
            HostHandshake::new(p.session_id(), caps::PCM16, &inner.name, p.code())
                .map_err(|_| ())?
        };
        hs.on_client_hello(&body).map_err(fail)?;
        let id = lock(&inner.st)
            .policy
            .as_mut()
            .ok_or(())
            .and_then(|p| p.reserve_peer_id().map_err(&fail))?;
        let release = |inner: &Inner| {
            if let Some(p) = lock(&inner.st).policy.as_mut() {
                p.release_peer_id(id);
            }
        };
        let hello = match hs.server_hello_frame(id, &mut OsRng) {
            Ok(f) => f,
            Err(reason) => {
                release(&inner);
                fail(reason);
                return Err(());
            }
        };
        if write_frame(&wr, &hello).is_err() {
            release(&inner);
            return Err(());
        }
        let body = match r.read_frame_until(deadline) {
            Ok(b) => b,
            Err(_) => {
                release(&inner);
                fail(AuthFailReason::Timeout);
                return Err(());
            }
        };
        match hs.on_client_auth(&body) {
            Ok((sa, est)) => {
                if write_frame(&wr, &sa).is_err() {
                    release(&inner);
                    return Err(());
                }
                Ok(est)
            }
            Err(reason) => {
                if reason == AuthFailReason::BadMac {
                    let now = inner.now();
                    let mut st = lock(&inner.st);
                    let rotated = st
                        .policy
                        .as_mut()
                        .map(|p| {
                            let out = p.on_confirm_failure(ip, now, &mut OsRng);
                            out.rotated.then(|| p.code().to_display_string())
                        })
                        .unwrap_or(None);
                    drop(st);
                    if let Some(c) = rotated {
                        inner.emit(ev::CODE, 0, 0, c, Vec::new());
                    }
                }
                release(&inner);
                fail(reason);
                Err(())
            }
        }
    })();
    ended(&inner);
    let Ok(est) = hs_result else { return };
    let Ok(chan) = SecureChannel::from_established(Side::Host, &est) else {
        return;
    };
    let peer_id = est.peer_id;
    let name = soundshare_core::wire::display_safe_name(&est.remote_name);
    drop(est);
    let chan = Arc::new(Mutex::new(chan));
    let (tx, rx) = mpsc::channel::<Out>();
    let closing = Arc::new(AtomicBool::new(false));
    {
        let mut st = lock(&inner.st);
        let marked = st
            .policy
            .as_mut()
            .is_some_and(|p| p.mark_authenticated(peer_id));
        if !marked {
            return;
        }
        let now = inner.now();
        st.conns.insert(
            peer_id,
            Conn {
                peer_id,
                ip,
                name: name.clone(),
                chan: chan.clone(),
                tx: tx.clone(),
                ready: HashSet::new(),
                offered: HashSet::new(),
                synced: false,
                responder: ClockResponder::default(),
                clock_dest: None,
                last_rx_us: now,
                last_ka_us: now,
                closing: closing.clone(),
            },
        );
        // Welcome: session info, the queue, the timeline, the device list; then the files.
        let _ = tx.send(Out::Msg(FsMsg::SessionInfo {
            host_name: inner.name.clone(),
        }));
        let _ = tx.send(Out::Msg(FsMsg::QueueReset));
        for it in &st.queue {
            let _ = tx.send(Out::Msg(FsMsg::QueueAdd(it.clone())));
        }
        let _ = tx.send(Out::Msg(FsMsg::Timeline(st.timeline)));
        let cur = st.timeline.track;
        inner.prioritize_uploads(&mut st, cur);
        inner.broadcast_peers(&st);
        log::info!("File Share: {name} joined as peer {peer_id}");
    }
    let Ok(ws) = r.stream().try_clone() else {
        return;
    };
    let (i2, c2, cl2) = (inner.clone(), chan.clone(), closing.clone());
    let writer = spawn("fs-write", move || {
        writer_loop(i2, peer_id, ws, c2, rx, cl2)
    });
    let _ = reader_loop(&inner, peer_id, r, &chan, &closing);
    closing.store(true, Ordering::Release);
    let _ = tx.send(Out::Close);
    if let Some(w) = writer {
        join_bounded(w, Duration::from_millis(1500));
    }
    let mut st = lock(&inner.st);
    st.conns.remove(&peer_id);
    st.incoming.retain(|(p, _), inc| {
        let keep = *p != peer_id;
        if !keep {
            let _ = std::fs::remove_file(&inc.part);
        }
        keep
    });
    if let Some(p) = st.policy.as_mut() {
        p.release_peer_id(peer_id);
    }
    inner.broadcast_peers(&st);
    log::info!("File Share: peer {peer_id} left");
}

fn host_clock_loop(inner: Arc<Inner>, s: Arc<UdpSocket>) {
    let mut buf = [0u8; UDP_RECV_BUF];
    while !inner.stop.load(Ordering::Acquire) {
        let (n, src) = match s.recv_from(&mut buf) {
            Ok((n, SocketAddr::V4(a))) => (n, a),
            Ok(_) => continue,
            Err(e) if is_timeout(&e) => continue,
            Err(_) => {
                std::thread::sleep(Duration::from_millis(50));
                continue;
            }
        };
        let t2 = inner.now();
        if n > UDP_MAX_DATAGRAM {
            continue;
        }
        let Some(d) = buf.get(..n) else { continue };
        let mut st = lock(&inner.st);
        if st.tag_guard.is_ignored(*src.ip(), t2) {
            continue;
        }
        let Ok(h) = peek_datagram(Side::Host, StreamId::Clock, d) else {
            continue;
        };
        let sid = st.policy.as_ref().map(PairingPolicy::session_id);
        if Some(h.session_id) != sid {
            continue;
        }
        let St {
            conns, tag_guard, ..
        } = &mut *st;
        let Some(c) = conns.get_mut(&h.peer_id) else {
            continue;
        };
        if c.ip != *src.ip() {
            continue;
        }
        let opened = lock(&c.chan).open(StreamId::Clock, d);
        let o = match opened {
            Ok(o) => o,
            Err(soundshare_core::Error::BadTag) => {
                tag_guard.record_failure(*src.ip(), t2);
                continue;
            }
            Err(_) => continue,
        };
        if o.msg_type != MSG_CLOCK_REQ {
            continue;
        }
        let Ok(req) = ClockReq::parse(&o.plaintext) else {
            continue;
        };
        let Some((t1, t2)) = c.responder.accept(&req, t2) else {
            continue;
        };
        c.clock_dest = Some(src);
        let t3 = inner.now();
        let resp = ClockResponder::respond(t1, t2, t3);
        let sealed = lock(&c.chan).seal(StreamId::Clock, MSG_CLOCK_RESP, &resp.encode());
        drop(st);
        if let Ok(out) = sealed {
            let _ = s.send_to(&out, src);
        }
    }
}

// ================================================================== peer threads

fn peer_handshake(
    inner: &Inner,
    r: &mut FrameReader,
    code: &PairingCode,
) -> Result<soundshare_core::handshake::Established, i32> {
    let deadline = Instant::now() + Duration::from_micros(HANDSHAKE_TIMEOUT_US);
    let mut hs = PeerHandshake::new(&inner.name, caps::PCM16, DeviceKind::Android, code.clone())
        .map_err(|e| e.code())?;
    let ch = hs.client_hello_frame().map_err(|e| e.code())?;
    write_frame(r.stream(), &ch).map_err(|_| ERR_IO)?;
    let body = r.read_frame_until(deadline).map_err(|_| ERR_TIMEOUT)?;
    if let Some(sid) = *lock(&inner.authed_session) {
        if ServerHello::parse(&body).is_ok_and(|h| h.session_id != sid) {
            return Err(ERR_AUTH_FAILED);
        }
    }
    let fail = |f: PeerFailure, r: &FrameReader| {
        if let PeerFailure::SendAndClose(reason) = f {
            let _ = write_frame(r.stream(), &auth_fail_frame(reason));
        }
        f.error_code()
    };
    let auth = hs
        .on_server_hello(&body, &mut OsRng)
        .map_err(|f| fail(f, r))?;
    write_frame(r.stream(), &auth).map_err(|_| ERR_IO)?;
    let body = r.read_frame_until(deadline).map_err(|_| ERR_TIMEOUT)?;
    hs.on_server_auth(&body).map_err(|f| fail(f, r))
}

fn peer_session(inner: Arc<Inner>, host: Ipv4Addr, code: PairingCode, net: u64, ports: FsPorts) {
    let mut attempts = 0u32;
    loop {
        let res = peer_connection(&inner, host, &code, net, ports);
        if inner.stop.load(Ordering::Acquire) {
            return;
        }
        if inner.host_left.load(Ordering::Acquire) {
            let mut st = lock(&inner.st);
            inner.set_state(&mut st, fs_state::DISCONNECTED, OK);
            return;
        }
        let authed = lock(&inner.authed_session).is_some();
        let err = match res {
            Ok(()) => OK,
            Err(e) => e,
        };
        attempts += 1;
        log::warn!("File Share: connection to {host} ended (code {err}, attempt {attempts})");
        if !authed || err == ERR_AUTH_FAILED || attempts > 5 {
            let mut st = lock(&inner.st);
            inner.set_state(&mut st, fs_state::DISCONNECTED, err);
            return;
        }
        {
            let mut st = lock(&inner.st);
            inner.set_state(&mut st, fs_state::CONNECTING, err);
        }
        let wait = Duration::from_millis(500u64 << attempts.min(4));
        let t0 = Instant::now();
        while t0.elapsed() < wait {
            if inner.stop.load(Ordering::Acquire) {
                return;
            }
            std::thread::sleep(Duration::from_millis(20));
        }
    }
}

fn peer_connection(
    inner: &Arc<Inner>,
    host: Ipv4Addr,
    code: &PairingCode,
    net: u64,
    ports: FsPorts,
) -> Result<(), i32> {
    let stream = crate::sys::tcp_connect_cancellable(
        SocketAddrV4::new(host, ports.ctrl),
        net,
        Duration::from_secs(5),
        Some(&inner.stop),
    )
    .map_err(|e| match e.kind() {
        std::io::ErrorKind::TimedOut => ERR_TIMEOUT,
        std::io::ErrorKind::PermissionDenied => ERR_NO_NETWORK,
        _ => ERR_IO,
    })?;
    configure_stream(&stream);
    let mut r = FrameReader::new(stream);
    {
        let mut st = lock(&inner.st);
        inner.set_state(&mut st, fs_state::AUTHENTICATING, OK);
    }
    let est = peer_handshake(inner, &mut r, code)?;
    *lock(&inner.authed_session) = Some(est.session_id);
    let chan = SecureChannel::from_established(Side::Peer, &est).map_err(|e| e.code())?;
    drop(est);
    let chan = Arc::new(Mutex::new(chan));
    // Not connect()ed: a host on Wi-Fi and its own hotspot at once answers from its hotspot
    // address, not the one we dialled, and a connected socket would drop every reply. Replies
    // are authenticated by `chan`, so the source address adds no security; we only check the
    // source port.
    let udp = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0)).map_err(|_| ERR_IO)?;
    let _ = crate::sys::bind_fd_to_network(net, udp.as_raw_fd());
    let clock_dest = SocketAddrV4::new(host, ports.clock);
    log::info!(
        "File Share: paired with {host}; clock sync via UDP {clock_dest} from {:?}",
        udp.local_addr()
    );
    let (tx, rx) = mpsc::channel::<Out>();
    let closing = Arc::new(AtomicBool::new(false));
    {
        let mut st = lock(&inner.st);
        let now = inner.now();
        st.conns.insert(
            0,
            Conn {
                peer_id: 0,
                ip: host,
                name: String::new(),
                chan: chan.clone(),
                tx: tx.clone(),
                ready: HashSet::new(),
                offered: HashSet::new(),
                synced: false,
                responder: ClockResponder::default(),
                clock_dest: None,
                last_rx_us: now,
                last_ka_us: now,
                closing: closing.clone(),
            },
        );
        inner.set_state(&mut st, fs_state::CONNECTED, OK);
        // Our own tracks not yet in the host's queue (reconnect) go up again.
        let mine: Vec<QueueItem> = st
            .queue
            .iter()
            .filter(|q| {
                st.local
                    .get(&q.id)
                    .is_some_and(|l| l.complete && l.path.is_none())
            })
            .cloned()
            .collect();
        for it in mine {
            let _ = tx.send(Out::Msg(FsMsg::QueueAdd(it.clone())));
            let _ = tx.send(Out::Upload(it.id));
        }
    }
    let ws = r.stream().try_clone().map_err(|_| ERR_IO)?;
    let (i2, c2, cl2) = (inner.clone(), chan.clone(), closing.clone());
    let writer = spawn("fs-write", move || writer_loop(i2, 0, ws, c2, rx, cl2));
    let (i3, c3, cl3) = (inner.clone(), chan.clone(), closing.clone());
    let clock = spawn("fs-clock", move || peer_clock_loop(i3, udp, clock_dest, c3, cl3));
    let res = reader_loop(inner, 0, r, &chan, &closing);
    closing.store(true, Ordering::Release);
    let _ = tx.send(Out::Close);
    for t in [writer, clock].into_iter().flatten() {
        join_bounded(t, Duration::from_millis(1500));
    }
    let mut st = lock(&inner.st);
    st.conns.remove(&0);
    st.incoming.retain(|_, inc| {
        let _ = std::fs::remove_file(&inc.part);
        false
    });
    drop(st);
    if res == OK {
        Ok(())
    } else {
        Err(res)
    }
}

/// How often the peer clock loop reports its state while not locked.
const CLOCK_DIAG_INTERVAL_US: u64 = 5_000_000;

fn peer_clock_loop(
    inner: Arc<Inner>,
    sock: UdpSocket,
    dest: SocketAddrV4,
    chan: Arc<Mutex<SecureChannel>>,
    closing: Arc<AtomicBool>,
) {
    let mut client = ClockClient::new(KalmanParams::default(), inner.now());
    let mut buf = [0u8; UDP_RECV_BUF];
    // Diagnostics: requests sent, valid replies, and datagrams dropped (wrong port / bad tag).
    let (mut sent, mut replies, mut dropped) = (0u64, 0u64, 0u64);
    let mut last_src: Option<SocketAddr> = None;
    let mut was_locked = false;
    let mut last_diag = inner.now();
    while !inner.stop.load(Ordering::Acquire) && !closing.load(Ordering::Acquire) {
        let now = inner.now();
        if let Some(req) = client.poll(now) {
            if let Ok(d) = lock(&chan).seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode()) {
                if sock.send_to(&d, dest).is_ok() {
                    sent += 1;
                }
            }
        }
        if !was_locked && now.saturating_sub(last_diag) >= CLOCK_DIAG_INTERVAL_US {
            last_diag = now;
            log::warn!(
                "File Share: clock not locked yet: {sent} requests to {dest}, {replies} replies, \
                 {dropped} dropped (last from {last_src:?})"
            );
        }
        let wait = client.period_us(now).clamp(5_000, 50_000);
        let _ = sock.set_read_timeout(Some(Duration::from_micros(wait)));
        match sock.recv_from(&mut buf) {
            Ok((n, src)) => {
                let t4 = inner.now();
                if last_src != Some(src) {
                    if src.ip() != std::net::IpAddr::V4(*dest.ip()) {
                        log::info!("File Share: clock replies come from {src}, not {dest}");
                    }
                    last_src = Some(src);
                }
                if src.port() != dest.port() || n > UDP_MAX_DATAGRAM {
                    dropped += 1;
                    continue;
                }
                let Some(d) = buf.get(..n) else { continue };
                let opened = lock(&chan).open(StreamId::Clock, d);
                let Ok(o) = opened else {
                    dropped += 1;
                    continue;
                };
                if o.msg_type != MSG_CLOCK_RESP {
                    continue;
                }
                let Ok(resp) = ClockResp::parse(&o.plaintext) else {
                    continue;
                };
                replies += 1;
                if client.on_response(&resp, t4).is_some() {
                    let f = client.filter();
                    let locked = f.locked();
                    if locked != was_locked {
                        was_locked = locked;
                        log::info!(
                            "File Share: clock {} (offset {:?} us, sigma {:.0} us, rtt {} us)",
                            if locked { "locked" } else { "lost lock" },
                            f.offset_us().map(|v| v.round()),
                            f.sigma_us(),
                            f.last_rtt_us()
                        );
                    }
                    *lock(&inner.snap) = ClockSnap {
                        theta_us: f.offset_us(),
                        sigma_us: f.sigma_us(),
                        skew_ppm: f.skew_ppm(),
                        locked,
                        rtt_us: f.last_rtt_us(),
                    };
                }
            }
            Err(e) if is_timeout(&e) => {}
            Err(_) => std::thread::sleep(Duration::from_millis(50)),
        }
    }
}

// ================================================================== tick and render

fn tick_loop(inner: Arc<Inner>) {
    while !inner.stop.load(Ordering::Acquire) {
        std::thread::sleep(Duration::from_millis(20));
        let now = inner.now();
        let mut st = lock(&inner.st);
        let mut dead = Vec::new();
        for (id, c) in st.conns.iter_mut() {
            if now.saturating_sub(c.last_rx_us) >= POST_AUTH_READ_TIMEOUT_US {
                dead.push(*id);
                continue;
            }
            if now.saturating_sub(c.last_ka_us) >= KEEPALIVE_INTERVAL_US {
                c.last_ka_us = now;
                let _ = c.tx.send(Out::Msg(FsMsg::Keepalive { mono_us: now }));
            }
        }
        for id in dead {
            if let Some(c) = st.conns.get(&id) {
                c.closing.store(true, Ordering::Release);
                let _ = c.tx.send(Out::Close);
            }
        }
        if inner.host {
            inner.host_end_of_track(&mut st);
        } else if now.saturating_sub(st.last_report_us) >= 1_000_000 {
            st.last_report_us = now;
            let c = *lock(&inner.snap);
            inner.send(
                &st,
                0,
                FsMsg::SyncReport {
                    rtt_us: u32::try_from(c.rtt_us.max(0)).unwrap_or(u32::MAX),
                    sigma_us: c.sigma_us.clamp(0.0, f64::from(u32::MAX)) as u32,
                    locked: c.locked,
                },
            );
        }
    }
}

const RENDER_BLOCK: usize = 96;
const TS_POLL_NS: i64 = 100_000_000;

/// Render thread: owns the stereo AAudio stream for its whole life.
fn render_loop(inner: Arc<Inner>) {
    let mut gate = TsGate::new();
    let mut out_gen: u64 = 0;
    let mut first_open = true;
    let (mut l, mut r) = ([0f32; RENDER_BLOCK], [0f32; RENDER_BLOCK]);
    let mut inter = [0f32; RENDER_BLOCK * 2];
    'reopen: while !inner.stop.load(Ordering::Acquire) {
        #[cfg(not(target_os = "android"))]
        let opened = AudioOut::open_channels_tapped(2, lock(&inner.tap).clone());
        #[cfg(target_os = "android")]
        let opened = AudioOut::open_channels(2);
        let out = match opened {
            Ok(o) => o,
            Err(code) => {
                log::warn!("File Share: audio output open failed: {code}");
                for _ in 0..50 {
                    if inner.stop.load(Ordering::Acquire) {
                        return;
                    }
                    std::thread::sleep(Duration::from_millis(20));
                }
                continue;
            }
        };
        gate.reset();
        out_gen += 1;
        inner.latency_valid.store(false, Ordering::Release);
        if !first_open {
            if let Some(p) = lock(&inner.player).as_mut() {
                p.playout.start_seeding();
            }
        }
        first_open = false;
        let target_fill = (out.burst_frames() * 2).max(960);
        let mut next_ts = crate::sys::mono_ns() + TS_POLL_NS;
        while !inner.stop.load(Ordering::Acquire) {
            maybe_create_player(&inner);
            while out.ring_frames() + RENDER_BLOCK <= target_fill {
                let mode =
                    ChannelMode::from_i32(inner.mode.load(Ordering::Acquire)).unwrap_or_default();
                {
                    let mut g = lock(&inner.player);
                    match g.as_mut() {
                        Some(p) => {
                            if p.bound_out != out_gen {
                                p.frame_off = i64::try_from(p.playout.frames_rendered())
                                    .unwrap_or(i64::MAX)
                                    - i64::try_from(out.ring_frames_written()).unwrap_or(0);
                                p.bound_out = out_gen;
                            }
                            p.mode = mode;
                            p.render(&mut l, &mut r);
                        }
                        None => {
                            l.fill(0.0);
                            r.fill(0.0);
                        }
                    }
                }
                mode.interleave(&l, &r, &mut inter);
                out.ring.push(&inter);
            }
            let now = crate::sys::mono_ns();
            if now >= next_ts {
                next_ts = now + TS_POLL_NS;
                let ts = out.timestamp();
                let now_ns = crate::sys::mono_ns();
                let dev = out.counters.device_frames.load(Ordering::Acquire);
                match gate.check(ts, now_ns, dev) {
                    TsVerdict::Accept((fp, t)) => {
                        let ahead = dev.saturating_sub(fp) + out.ring_frames() as u64;
                        let lat = ahead as f64 / 0.048 + (t - now_ns) as f64 / 1000.0;
                        inner
                            .out_latency_us
                            .store(lat.clamp(0.0, 1e6) as u64, Ordering::Release);
                        inner.latency_valid.store(true, Ordering::Release);
                        poll_pll(&inner, &out, out_gen, fp, t);
                    }
                    TsVerdict::Reject => {}
                    TsVerdict::Reopen => {
                        log::warn!("File Share: AAudio timestamps rejected: reopening");
                        continue 'reopen;
                    }
                }
            }
            if out.is_disconnected() {
                log::warn!("File Share: audio output disconnected: reopening");
                continue 'reopen;
            }
            std::thread::sleep(Duration::from_millis(2));
        }
    }
}

/// Creates this device's player once host time is known (the host at once, a peer after its
/// first clock sync) and the output latency was measured: virtual position 0 is then due
/// exactly when the next rendered frame is presented, so the PLL starts on time instead of
/// slewing out an initial offset (SURROUND §11.2.1 alignment).
fn maybe_create_player(inner: &Inner) {
    if lock(&inner.player).is_some() || !inner.latency_valid.load(Ordering::Acquire) {
        return;
    }
    let st = lock(&inner.st);
    let Some(h) = inner.host_now() else { return };
    // The frames already in the ring are presented before the first one we render now.
    let lat = inner.out_latency_us.load(Ordering::Acquire);
    *lock(&inner.player) = Some(Player::new(h.saturating_add(lat)));
    inner.apply_local(&st);
}

fn poll_pll(inner: &Inner, out: &AudioOut, out_gen: u64, fp: u64, t_ns: i64) {
    let Some(ring_idx) = out.counters.ring_index_at(fp) else {
        return;
    };
    let (theta, skew) = if inner.host {
        (0.0, Some(0.0))
    } else {
        let c = *lock(&inner.snap);
        let Some(t) = c.theta_us else { return };
        (t, c.locked.then_some(c.skew_ppm))
    };
    let mut g = lock(&inner.player);
    let Some(p) = g.as_mut() else { return };
    if p.bound_out != out_gen {
        return;
    }
    let pf = i64::try_from(ring_idx)
        .unwrap_or(i64::MAX)
        .saturating_add(p.frame_off);
    let Ok(pf) = u64::try_from(pf) else { return };
    let sched = p.sched;
    let _ = p.playout.on_timestamp(pf, t_ns, theta, skew, &sched);
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn hex_and_ext_helpers() {
        let id = [0xAB; 16];
        assert_eq!(parse_hex16(&hex(&id)), Some(id));
        assert_eq!(parse_hex16("zz"), None);
        assert_eq!(ext_for("Song.FLAC", ""), "flac");
        assert_eq!(ext_for("noext", "audio/mpeg"), "mp3");
        assert_eq!(ext_for("weird.name with space", "audio/mp4"), "m4a");
        assert_eq!(ext_for("x", "application/x"), "bin");
        let it = QueueItem {
            id,
            size: 10,
            ..Default::default()
        };
        let snap = encode_queue_snapshot(&[(it, true, "/a/b".into())]);
        assert_eq!(&snap[..2], &[0, 1]);
    }

    /// A host on Wi-Fi and its own hotspot at once answers clock requests from a different
    /// address than the one the peer dialled. The peer must still accept the (authenticated)
    /// replies; a connect()ed socket dropped them all and the clock never locked.
    #[test]
    fn peer_clock_accepts_replies_from_another_host_address() {
        use soundshare_core::handshake::{Established, TrafficKeys};

        // The dialled address and the address replies come from: same port, different IPs.
        let dialled = UdpSocket::bind("127.0.0.1:0").unwrap();
        let port = dialled.local_addr().unwrap().port();
        let Ok(replier) = UdpSocket::bind(("127.0.0.2", port)) else {
            eprintln!("SKIP: 127.0.0.2 not bindable");
            return;
        };
        dialled
            .set_read_timeout(Some(Duration::from_millis(100)))
            .unwrap();

        let est = || Established {
            session_id: 7,
            peer_id: 1,
            keys: TrafficKeys {
                k_h2p: [3; 32],
                k_p2h: [4; 32],
            },
            remote_caps: 0,
            remote_name: String::new(),
            peer_device_kind: None,
        };
        let host_chan = SecureChannel::from_established(Side::Host, &est()).unwrap();
        let peer_chan =
            Arc::new(Mutex::new(SecureChannel::from_established(Side::Peer, &est()).unwrap()));

        let dir = std::env::temp_dir().join(format!("fs-clock-src-{}", std::process::id()));
        let peer = FsEngine::new(false, "Peer", dir, Arc::new(RecordingFsSink::default()));
        let inner = peer.inner.clone();
        let closing = Arc::new(AtomicBool::new(false));
        let sock = UdpSocket::bind("127.0.0.1:0").unwrap();
        let dest = SocketAddrV4::new(Ipv4Addr::LOCALHOST, port);
        let (i2, cl2) = (inner.clone(), closing.clone());
        let t = std::thread::spawn(move || peer_clock_loop(i2, sock, dest, peer_chan, cl2));

        // Fake host: requests arrive on `dialled`, replies leave from `replier`.
        let mut responder = ClockResponder::default();
        let mut host_chan = host_chan;
        let mut buf = [0u8; 2048];
        let t0 = Instant::now();
        let mut got_offset = false;
        while t0.elapsed() < Duration::from_secs(5) && !got_offset {
            if let Ok((n, src)) = dialled.recv_from(&mut buf) {
                let t2 = inner.now();
                let o = host_chan.open(StreamId::Clock, &buf[..n]).unwrap();
                assert_eq!(o.msg_type, MSG_CLOCK_REQ);
                let req = ClockReq::parse(&o.plaintext).unwrap();
                if let Some((t1, t2)) = responder.accept(&req, t2) {
                    let resp = ClockResponder::respond(t1, t2, inner.now());
                    let out = host_chan
                        .seal(StreamId::Clock, MSG_CLOCK_RESP, &resp.encode())
                        .unwrap();
                    replier.send_to(&out, src).unwrap();
                }
            }
            got_offset = lock(&inner.snap).theta_us.is_some();
        }
        closing.store(true, Ordering::Release);
        t.join().unwrap();
        peer.stop();
        assert!(got_offset, "peer accepted clock replies from another host address");
    }
}
