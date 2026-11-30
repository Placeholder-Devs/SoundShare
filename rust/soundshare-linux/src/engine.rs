//! The host audio engine: stream epochs (SPEC §7, §8.1), the host DSP chain (core
//! `HostChain`: §12 bass management, upmix, dither, bit-exact path), one core `Packetizer` per
//! wire role (§8.2-§8.4, §9), fan-out to the peer holding each role, the D10 local LFE, and the
//! W-2 sustained-clock-fault stop (§8.7, §18, D18) at the single hook marked `W-2 HOOK`.
//!
//! Time is always passed in (`now_us`, capture `mono_ns`), so the engine runs in simulated time
//! in tests and on CLOCK_MONOTONIC in production (`run_engine`).

use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, TryRecvError};
use std::sync::Arc;
use std::time::Duration;

use soundshare_core::audio::Mode;
use soundshare_core::control::SessionConfig;
use soundshare_core::dsp::chain::RoleOutputs;
use soundshare_core::dsp::{Frame6, HostChain, HostChainConfig};
use soundshare_core::limits::{NUM_ROLES, SAMPLE_RATE, STREAM_START_LEAD_US};
use soundshare_core::source::SourceBlock;
use soundshare_core::tx::{OutPacket, Packetizer};
use soundshare_core::{Error, Result};

use crate::capture::{CaptureStage, ClockFault};
use crate::fault::clock_fault_message;
use crate::host::{CalPlan, StreamInfo};
use crate::source::{silence, FrameSource, SourceRead};

/// STREAM_STOP reasons (§7).
pub mod stop_reason {
    pub const USER: u8 = 0;
    pub const SOURCE_ENDED: u8 = 1;
    pub const ERROR: u8 = 2;
    pub const RECONFIGURE: u8 = 3;
}

/// Where the engine's output goes: the network host in production, mocks in tests.
pub trait Fanout: Send {
    /// Bit `r` set ⇔ an authenticated peer holds wire role `r`.
    fn held_roles(&self) -> u8;
    /// Seals and sends one role's plaintexts to the peer holding it (if subscribed).
    fn send_audio(&self, role: u8, pkts: &[OutPacket]);
    /// Records the epoch and sends STREAM_START to every peer.
    fn stream_started(&self, info: StreamInfo);
    /// Clears the epoch and sends STREAM_STOP to every peer.
    fn stream_stopped(&self, epoch: u32, reason: u8);
    /// Sends SESSION_CONFIG to every peer.
    fn session_config_changed(&self, cfg: SessionConfig);
    /// TUI status line (the W-2 message), `None` to clear.
    fn set_status(&self, line: Option<String>);
    /// Capture clock status for the TUI (PipeWire source only).
    fn capture_clock(&self, _ppm: f64, _locked: bool, _clock_fault: bool) {}
    /// The active Phase 3 calibration plan (§13), if any.
    fn cal_plan(&self) -> Option<Arc<CalPlan>> {
        None
    }
}

/// The D10 local LFE output (`--local-output`): receives the <140 Hz `LFE_out` whenever no peer
/// holds the LFE role, stamped with its wire timeline so it plays at pts on host time.
pub trait LocalOut: Send {
    /// `samples` start at `stream_pos` of the epoch starting at `start_pts_us`; integers at
    /// `bits`.
    fn push_lfe(&mut self, start_pts_us: u64, stream_pos: u64, samples: &[i32], bits: u32);
}

/// What kind of source feeds the engine.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SourceKind {
    /// A clocked capture (the PipeWire sink): goes through core's `CaptureDriftCorrector`.
    Capture { channels: usize },
    /// A CLOCK_MONOTONIC-paced source (WAV, stdin, file): no corrector.
    Paced { stereo: bool },
}

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct EngineConfig {
    pub session_id: u32,
    pub session: SessionConfig,
    /// `--local-output` (D10).
    pub local_output: bool,
}

#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct EngineStats {
    pub epochs_started: u64,
    pub data_packets: u64,
    pub parity_packets: u64,
    pub packets_sent_to_peers: u64,
    pub clock_faults: u64,
    pub underrun_frames: u64,
    pub frames: u64,
    pub clips: u64,
}

/// Interleaved capture samples.
pub enum CaptureSamples<'a> {
    F32(&'a [f32]),
    F64(&'a [f64]),
}

struct Epoch {
    info: StreamInfo,
    anchor_us: u64,
    packetizers: Vec<Packetizer>,
    frames: u64,
    announced: bool,
    capture: Option<CaptureStage>,
    /// Source frame counter at this epoch's first capture buffer. §8.7 counts `frame_pos` from
    /// the first frame pushed into *this* corrector, so the PipeWire stream's running counter
    /// is rebased per epoch (a restart after `s` creates a fresh corrector).
    capture_base: Option<u64>,
    /// The active calibration resolved to this epoch's stream positions (§13).
    cal: Option<CalPositions>,
}

/// A [`CalPlan`] in stream positions of one epoch. A sample at `stream_pos` p has the §8.1
/// wire pts `start_pts + floor(p·10⁶/48 000)`; a pts window maps to the half-open position
/// range of the samples whose wire pts falls inside it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CalPositions {
    pub cal_id: u32,
    /// Silence window `[s0, s1)` in stream positions.
    pub silence: (u64, u64),
    /// Chirp start position per role (only slot roles have one).
    pub chirp_at: [Option<u64>; NUM_ROLES],
}

/// §8.1 wire pts of `stream_pos` (saturating).
pub fn wire_pts(start_pts_us: u64, pos: u64) -> u64 {
    let d = u128::from(pos) * 1_000_000 / u128::from(SAMPLE_RATE);
    start_pts_us.saturating_add(u64::try_from(d).unwrap_or(u64::MAX))
}

/// The first stream position whose wire pts is ≥ `t_us`.
pub fn pos_at_or_after(start_pts_us: u64, t_us: u64) -> u64 {
    if t_us <= start_pts_us {
        return 0;
    }
    let d = u128::from(t_us - start_pts_us);
    let mut p =
        u64::try_from((d * u128::from(SAMPLE_RATE)).div_ceil(1_000_000)).unwrap_or(u64::MAX);
    while p > 0 && wire_pts(start_pts_us, p - 1) >= t_us {
        p -= 1;
    }
    while wire_pts(start_pts_us, p) < t_us {
        p += 1;
    }
    p
}

impl CalPositions {
    pub fn from_plan(plan: &CalPlan, start_pts_us: u64) -> Self {
        let mut chirp_at = [None; NUM_ROLES];
        for &(role, pts) in &plan.chirps {
            if let Some(c) = chirp_at.get_mut(usize::from(role)) {
                *c = Some(pos_at_or_after(start_pts_us, pts));
            }
        }
        Self {
            cal_id: plan.cal_id,
            silence: (
                pos_at_or_after(start_pts_us, plan.silence_us.0),
                pos_at_or_after(start_pts_us, plan.silence_us.1),
            ),
            chirp_at,
        }
    }

    /// Does the packet block `[b, b + len)` overlap the silence window (CAL_SIGNAL)?
    pub fn flags_block(&self, b: u64, len: u64) -> bool {
        b < self.silence.1 && b.saturating_add(len) > self.silence.0
    }
}

pub struct Engine<F: Fanout> {
    cfg: EngineConfig,
    fanout: F,
    kind: SourceKind,
    next_epoch: u32,
    epoch: Option<Epoch>,
    chain: Option<HostChain>,
    local: Option<Box<dyn LocalOut>>,
    out: RoleOutputs,
    pkts: Vec<OutPacket>,
    frames_buf: Vec<Frame6>,
    /// `chirp_int(bits)` cache for the session depth.
    chirp: Vec<i32>,
    chirp_bits: u32,
    stats: EngineStats,
}

impl<F: Fanout> Engine<F> {
    pub fn new(
        cfg: EngineConfig,
        fanout: F,
        kind: SourceKind,
        local: Option<Box<dyn LocalOut>>,
    ) -> Self {
        Self {
            cfg,
            fanout,
            kind,
            next_epoch: 1,
            epoch: None,
            chain: None,
            local,
            out: Default::default(),
            pkts: Vec::new(),
            frames_buf: Vec::new(),
            chirp: Vec::new(),
            chirp_bits: 0,
            stats: EngineStats::default(),
        }
    }

    pub fn fanout(&self) -> &F {
        &self.fanout
    }
    pub fn stats(&self) -> EngineStats {
        self.stats
    }
    pub fn session(&self) -> SessionConfig {
        self.cfg.session
    }
    pub fn is_streaming(&self) -> bool {
        self.epoch.is_some()
    }
    /// The current epoch once STREAM_START has been sent.
    pub fn stream_info(&self) -> Option<StreamInfo> {
        self.epoch.as_ref().filter(|e| e.announced).map(|e| e.info)
    }
    /// Frames emitted in the current epoch (= next `stream_pos`).
    pub fn stream_pos(&self) -> Option<u64> {
        self.epoch.as_ref().map(|e| e.frames)
    }
    /// The capture stage of the current epoch (status for the TUI).
    pub fn capture(&self) -> Option<&CaptureStage> {
        self.epoch.as_ref().and_then(|e| e.capture.as_ref())
    }

    /// Starts a new epoch at host time `now_us` (`s` key; a no-op while streaming, §18).
    /// `start_pts_us = now + playout_delay + 50 ms` (§8.1). For a capture source the corrector
    /// is created with `anchor_ns = now` (§8.7) and STREAM_START is sent only after its first
    /// accepted `observe()`. Returns false if already streaming or the epoch cannot start.
    pub fn start(&mut self, now_us: u64) -> bool {
        if self.epoch.is_some() {
            return false;
        }
        let epoch = self.next_epoch;
        let mode = self.cfg.session.mode;
        let start_pts_us = now_us
            .saturating_add(u64::from(self.cfg.session.playout_delay_ms) * 1000)
            .saturating_add(STREAM_START_LEAD_US);
        let packetizers: Result<Vec<Packetizer>> = (0..NUM_ROLES)
            .map(|_| Packetizer::new(mode, epoch, start_pts_us))
            .collect();
        let Ok(packetizers) = packetizers else {
            return false;
        };
        let capture = match self.kind {
            SourceKind::Capture { channels } => {
                let anchor_ns = i64::try_from(now_us).unwrap_or(i64::MAX / 1000) * 1000;
                match CaptureStage::new(channels, anchor_ns) {
                    Ok(c) => Some(c),
                    Err(e) => {
                        log::error!("capture corrector: {e}");
                        return false;
                    }
                }
            }
            SourceKind::Paced { .. } => None,
        };
        self.next_epoch = epoch.saturating_add(1);
        let announced = capture.is_none();
        let info = StreamInfo {
            epoch,
            start_pts_us,
            mode,
        };
        self.epoch = Some(Epoch {
            info,
            anchor_us: now_us,
            packetizers,
            frames: 0,
            announced,
            capture,
            capture_base: None,
            cal: None,
        });
        self.chain = None; // depth may have changed; rebuilt on first use
        self.stats.epochs_started += 1;
        if announced {
            self.fanout.stream_started(info);
        }
        true
    }

    /// Ends the epoch: flushes each packetizer (padded last block + final partial parity, §9.1),
    /// then STREAM_STOP. Nothing more is sent for that epoch afterwards.
    pub fn stop(&mut self, reason: u8) {
        let Some(mut ep) = self.epoch.take() else {
            return;
        };
        if ep.announced {
            let held = self.fanout.held_roles();
            let blk = ep.info.mode.packet_samples() as u64;
            let b = ep.frames - ep.frames % blk;
            let flag = ep.cal.as_ref().is_some_and(|c| c.flags_block(b, blk));
            for (r, pk) in ep.packetizers.iter_mut().enumerate() {
                self.pkts.clear();
                pk.set_cal_signal(flag);
                if pk.finish(&mut self.pkts).is_ok() && held & (1 << r) != 0 {
                    self.fanout.send_audio(r as u8, &self.pkts);
                }
            }
            self.fanout.stream_stopped(ep.info.epoch, reason);
        }
    }

    /// Mode toggle (§7): `STREAM_STOP reason 3` → `SESSION_CONFIG` → `STREAM_START epoch+1`.
    pub fn set_mode(&mut self, mode: Mode, now_us: u64) {
        if mode == self.cfg.session.mode {
            return;
        }
        let was = self.is_streaming();
        if was {
            self.stop(stop_reason::RECONFIGURE);
        }
        self.cfg.session.mode = mode;
        self.fanout.session_config_changed(self.cfg.session);
        if was {
            self.start(now_us);
        }
    }

    fn ensure_chain(&mut self, held: u8) {
        let lfe_destination = held & (1 << 3) != 0 || self.cfg.local_output;
        let rebuild = self
            .chain
            .as_ref()
            .map_or(true, |c| c.config().lfe_destination != lfe_destination);
        if rebuild {
            let stereo_source = match self.kind {
                SourceKind::Capture { channels } => channels == 2,
                SourceKind::Paced { stereo } => stereo,
            };
            self.chain = HostChain::new(HostChainConfig {
                session_id: self.cfg.session_id,
                bits: self.cfg.session.mode.bits(),
                bass_mgmt: self.cfg.session.bass_mgmt,
                upmix: self.cfg.session.upmix,
                lfe_destination,
                stereo_source,
                gain: 1.0,
            })
            .ok();
        }
    }

    /// Runs one block of 48 kHz wire-order frames through the chain and fans it out.
    pub fn process_block(&mut self, block: &SourceBlock) {
        if self.epoch.as_ref().map_or(true, |e| !e.announced) || block.is_empty() {
            return;
        }
        let held = self.fanout.held_roles();
        self.ensure_chain(held);
        let Some(chain) = self.chain.as_mut() else {
            return;
        };
        for o in self.out.iter_mut() {
            o.clear();
        }
        match block {
            SourceBlock::Int { bits, frames } => {
                if chain.process_int(frames, *bits, &mut self.out).is_err() {
                    let f = block.to_float();
                    chain.process_f64(&f, false, &mut self.out);
                }
            }
            SourceBlock::Float(frames) => chain.process_f64(frames, false, &mut self.out),
        }
        self.stats.clips = chain.clips();
        self.emit(held);
    }

    fn emit(&mut self, held: u8) {
        let Some(ep) = self.epoch.as_mut() else {
            return;
        };
        let n = self.out[0].len() as u64;
        let first_pos = ep.frames;
        // §13: resolve the active calibration plan for this epoch (once per plan).
        let plan = self.fanout.cal_plan().filter(|p| p.epoch == ep.info.epoch);
        match plan {
            Some(p) if ep.cal.as_ref().map(|c| c.cal_id) != Some(p.cal_id) => {
                ep.cal = Some(CalPositions::from_plan(&p, ep.info.start_pts_us));
            }
            Some(_) => {}
            None => ep.cal = None,
        }
        let bits = self.cfg.session.mode.bits();
        if let Some(cal) = ep.cal.as_ref() {
            // After bass management and without dither: exact silence on every role inside
            // the window, and each slot role's integer chirp at its chirp_pts (§13).
            if self.chirp.is_empty() || self.chirp_bits != bits {
                self.chirp = soundshare_core::calib::chirp_int(bits);
                self.chirp_bits = bits;
            }
            let (s0, s1) = cal.silence;
            let lo = first_pos.max(s0);
            let hi = (first_pos + n).min(s1);
            for (r, o) in self.out.iter_mut().enumerate() {
                if lo < hi {
                    for v in &mut o[(lo - first_pos) as usize..(hi - first_pos) as usize] {
                        *v = 0;
                    }
                }
                if let Some(pc) = cal.chirp_at[r] {
                    let c_lo = first_pos.max(pc);
                    let c_hi = (first_pos + n).min(pc + self.chirp.len() as u64);
                    for p in c_lo..c_hi {
                        o[(p - first_pos) as usize] = self.chirp[(p - pc) as usize];
                    }
                }
            }
        }
        let blk = ep.info.mode.packet_samples() as u64;
        for (r, pk) in ep.packetizers.iter_mut().enumerate() {
            self.pkts.clear();
            // CAL_SIGNAL is per packet: push in segments that end on packet boundaries and set
            // the flag for the block each segment completes.
            let mut res = Ok(());
            let mut i = 0u64;
            while i < n && res.is_ok() {
                let p = first_pos + i;
                let b = p - p % blk;
                let end = (b + blk - first_pos).min(n);
                pk.set_cal_signal(ep.cal.as_ref().is_some_and(|c| c.flags_block(b, blk)));
                res = pk.push(&self.out[r][i as usize..end as usize], &mut self.pkts);
                i = end;
            }
            if let Err(e) = res {
                log::warn!("packetizer role {r}: {e}");
                continue;
            }
            for p in &self.pkts {
                if p.msg_type == soundshare_core::audio::MSG_AUDIO_DATA {
                    self.stats.data_packets += 1;
                } else {
                    self.stats.parity_packets += 1;
                }
            }
            if held & (1 << r) != 0 && !self.pkts.is_empty() {
                self.stats.packets_sent_to_peers += self.pkts.len() as u64;
                self.fanout.send_audio(r as u8, &self.pkts);
            }
        }
        // D10: the host plays LFE_out locally whenever no peer holds role 3.
        if self.cfg.local_output && held & (1 << 3) == 0 {
            if let Some(l) = self.local.as_mut() {
                l.push_lfe(
                    ep.info.start_pts_us,
                    first_pos,
                    &self.out[3],
                    self.cfg.session.mode.bits(),
                );
            }
        }
        ep.frames += n;
        self.stats.frames += n;
    }

    /// Paced sources: emits every frame due at `now_us` (frame `n` is due at
    /// `anchor + n / 48 kHz`, §8.1). Underruns become silence so the timeline stays continuous;
    /// end of stream stops the epoch with reason 1. Returns false at end of stream.
    pub fn pump_paced(&mut self, now_us: u64, src: &mut dyn FrameSource) -> Result<bool> {
        let Some(ep) = self.epoch.as_ref() else {
            return Ok(true);
        };
        let due = (u128::from(now_us.saturating_sub(ep.anchor_us)) * u128::from(SAMPLE_RATE)
            / 1_000_000) as u64;
        loop {
            let Some(done) = self.epoch.as_ref().map(|e| e.frames) else {
                return Ok(true);
            };
            if done >= due {
                return Ok(true);
            }
            let want = (due - done).min(480) as usize;
            match src.read(want) {
                Ok(SourceRead::Block(b)) => self.process_block(&b),
                Ok(SourceRead::Underrun) => {
                    self.stats.underrun_frames += want as u64;
                    self.process_block(&silence(want));
                }
                Ok(SourceRead::Eof) => {
                    self.stop(stop_reason::SOURCE_ENDED);
                    return Ok(false);
                }
                Err(e) => {
                    self.stop(stop_reason::ERROR);
                    return Err(e);
                }
            }
        }
    }

    /// Clocked capture (PipeWire process callback data): `frame_pos` = frames received before
    /// this buffer, `mono_ns` = `pw_time.now` (§8.7, §18). Dropped when no epoch is running
    /// (capture stopped).
    pub fn push_capture(
        &mut self,
        samples: CaptureSamples<'_>,
        frame_pos: u64,
        mono_ns: i64,
    ) -> Result<()> {
        let Some(ep) = self.epoch.as_mut() else {
            return Ok(());
        };
        let Some(cap) = ep.capture.as_mut() else {
            return Err(Error::InvalidState("not a capture source"));
        };
        let base = *ep.capture_base.get_or_insert(frame_pos);
        cap.observe(frame_pos.saturating_sub(base), mono_ns);
        match samples {
            CaptureSamples::F32(s) => cap.push_f32(s)?,
            CaptureSamples::F64(s) => cap.push_f64(s)?,
        }
        if !ep.announced {
            if !cap.has_observed() {
                return Ok(());
            }
            // §8.7: capture running with at least one observe() before STREAM_START.
            ep.announced = true;
            self.fanout.stream_started(ep.info);
        }
        let mut frames = std::mem::take(&mut self.frames_buf);
        frames.clear();
        let fault = self
            .epoch
            .as_mut()
            .and_then(|e| e.capture.as_mut())
            .and_then(|c| c.pull(&mut frames));
        if !frames.is_empty() {
            self.process_block(&SourceBlock::Float(std::mem::take(&mut frames)));
        }
        self.frames_buf = frames;
        if let Some(st) = self.capture().map(CaptureStage::status) {
            self.fanout.capture_clock(st.ppm, st.locked, st.clock_fault);
        }
        if let Some(f) = fault {
            // ===================== W-2 HOOK (SPEC §8.7, §18, D18) =====================
            // The single place the host acts on a sustained capture clock fault: 100
            // consecutive `clock_fault` corrector blocks (10 s) were counted by
            // `fault::ClockFaultMonitor` inside `CaptureStage::pull`.
            self.on_sustained_clock_fault(f);
        }
        Ok(())
    }

    /// W-2 action: one error log, STREAM_STOP reason 2 to every peer, capture stopped (the
    /// epoch and its corrector are dropped, later capture data is discarded), session kept,
    /// fixed TUI line, no automatic restart (`s` starts a new epoch).
    fn on_sustained_clock_fault(&mut self, f: ClockFault) {
        let msg = clock_fault_message(f.ppm);
        log::error!("{msg}");
        self.stats.clock_faults += 1;
        self.stop(stop_reason::ERROR);
        self.fanout.set_status(Some(msg));
    }

    /// Test hook for LCF3: feeds one scripted corrector-block status through the same monitor
    /// and the same W-2 action as the real capture path.
    #[doc(hidden)]
    pub fn scripted_block_status(&mut self, clock_fault: bool, ppm: f64) {
        let fire = self
            .epoch
            .as_mut()
            .and_then(|e| e.capture.as_mut())
            .is_some_and(|c| c.monitor_mut().on_block(clock_fault));
        if fire {
            self.on_sustained_clock_fault(ClockFault {
                ppm,
                at_stream_pos: self.stream_pos().unwrap_or(0),
            });
        }
    }
}

/// Commands from the TUI to the engine thread.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EngineCmd {
    /// `s`: start a new epoch (no-op while streaming).
    Start,
    /// `x`: stop (STREAM_STOP reason 0).
    Stop,
    SetMode(Mode),
    /// `m`: next mode in pcm16 → pcm24 → flac16 → flac24.
    CycleMode,
}

/// The next mode for the `m` key.
pub fn next_mode(m: Mode) -> Mode {
    match m {
        Mode::Pcm16 => Mode::Pcm24,
        Mode::Pcm24 => Mode::Flac16,
        Mode::Flac16 => Mode::Flac24,
        Mode::Flac24 => Mode::Pcm16,
    }
}

/// Opens a fresh paced source (WAV reopen on `s` after end of stream).
pub type Reopen = Box<dyn FnMut() -> Result<Box<dyn FrameSource>> + Send>;

/// Production input of the engine thread.
pub enum EngineInput {
    Paced {
        src: Box<dyn FrameSource>,
        reopen: Option<Reopen>,
    },
    /// `(frame_pos, pw_time.now ns, interleaved f32)` from the PipeWire process callback.
    Capture(Receiver<(u64, i64, Vec<f32>)>),
}

/// The engine thread: runs until `running` is cleared, then stops the stream (BYE is sent by
/// the host shutdown).
pub fn run_engine<F: Fanout>(
    mut engine: Engine<F>,
    mut input: EngineInput,
    cmds: Receiver<EngineCmd>,
    running: Arc<AtomicBool>,
    now_us: fn() -> u64,
) {
    engine.fanout.session_config_changed(engine.cfg.session);
    engine.start(now_us());
    let mut eof = false;
    while running.load(Ordering::SeqCst) {
        loop {
            match cmds.try_recv() {
                Ok(EngineCmd::Start) => {
                    if !engine.is_streaming() {
                        if eof {
                            if let EngineInput::Paced {
                                src,
                                reopen: Some(r),
                            } = &mut input
                            {
                                match r() {
                                    Ok(s) => {
                                        *src = s;
                                        eof = false;
                                    }
                                    Err(e) => log::error!("cannot reopen source: {e}"),
                                }
                            }
                        }
                        if !eof {
                            engine.start(now_us());
                        }
                    }
                }
                Ok(EngineCmd::Stop) => engine.stop(stop_reason::USER),
                Ok(EngineCmd::SetMode(m)) => engine.set_mode(m, now_us()),
                Ok(EngineCmd::CycleMode) => {
                    let m = next_mode(engine.cfg.session.mode);
                    engine.set_mode(m, now_us());
                }
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => break,
            }
        }
        match &mut input {
            EngineInput::Paced { src, .. } => {
                match engine.pump_paced(now_us(), src.as_mut()) {
                    Ok(true) => {}
                    Ok(false) => eof = true,
                    Err(e) => {
                        log::error!("source error: {e}");
                        eof = true;
                    }
                }
                std::thread::sleep(Duration::from_millis(2));
            }
            EngineInput::Capture(rx) => match rx.recv_timeout(Duration::from_millis(50)) {
                Ok((fp, ns, v)) => {
                    if let Err(e) = engine.push_capture(CaptureSamples::F32(&v), fp, ns) {
                        log::warn!("capture: {e}");
                    }
                }
                Err(RecvTimeoutError::Timeout) => {}
                Err(RecvTimeoutError::Disconnected) => {
                    log::error!("capture source ended");
                    engine.stop(stop_reason::ERROR);
                    std::thread::sleep(Duration::from_millis(50));
                }
            },
        }
    }
    engine.stop(stop_reason::USER);
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Mutex;

    #[derive(Default)]
    pub struct Mock {
        pub held: u8,
        pub events: Mutex<Vec<String>>,
        pub audio: Mutex<Vec<(u8, usize)>>,
        pub status: Mutex<Option<String>>,
        pub plan: Mutex<Option<Arc<CalPlan>>>,
        pub data: Mutex<Vec<(u8, Vec<u8>)>>,
    }

    impl Fanout for Arc<Mock> {
        fn held_roles(&self) -> u8 {
            self.held
        }
        fn send_audio(&self, role: u8, pkts: &[OutPacket]) {
            self.audio.lock().unwrap().push((role, pkts.len()));
            let mut d = self.data.lock().unwrap();
            for p in pkts {
                if p.msg_type == soundshare_core::audio::MSG_AUDIO_DATA {
                    d.push((role, p.plaintext.clone()));
                }
            }
        }
        fn cal_plan(&self) -> Option<Arc<CalPlan>> {
            self.plan.lock().unwrap().clone()
        }
        fn stream_started(&self, info: StreamInfo) {
            self.events
                .lock()
                .unwrap()
                .push(format!("start {}", info.epoch));
        }
        fn stream_stopped(&self, epoch: u32, reason: u8) {
            self.events
                .lock()
                .unwrap()
                .push(format!("stop {epoch} {reason}"));
        }
        fn session_config_changed(&self, _cfg: SessionConfig) {
            self.events.lock().unwrap().push("config".into());
        }
        fn set_status(&self, line: Option<String>) {
            *self.status.lock().unwrap() = line;
        }
    }

    fn cfg(mode: Mode) -> EngineConfig {
        EngineConfig {
            session_id: 0x1a2b_3c4d,
            session: SessionConfig::new(mode, 150, true, false),
            local_output: false,
        }
    }

    #[test]
    fn lcf3_engine_scripted_status_stops_exactly_once() {
        let mock = Arc::new(Mock {
            held: 0b11,
            ..Default::default()
        });
        let mut e = Engine::new(
            cfg(Mode::Pcm16),
            mock.clone(),
            SourceKind::Capture { channels: 6 },
            None,
        );
        assert!(e.start(1_000_000));
        // Announce the epoch through the real capture path (one observe).
        e.push_capture(CaptureSamples::F32(&[0.0; 6 * 480]), 0, 1_000_000_000)
            .unwrap();
        for _ in 0..20 {
            for _ in 0..99 {
                e.scripted_block_status(true, 1500.0);
            }
            e.scripted_block_status(false, 0.0);
        }
        assert!(e.is_streaming(), "no stop during the repetitions");
        for _ in 0..100 {
            e.scripted_block_status(true, 1500.0);
        }
        assert!(!e.is_streaming());
        let ev = mock.events.lock().unwrap().clone();
        assert_eq!(ev, vec!["start 1".to_string(), "stop 1 2".to_string()]);
        assert_eq!(
            mock.status.lock().unwrap().as_deref(),
            Some(clock_fault_message(1500.0).as_str())
        );
        // No automatic restart; `s` starts epoch 2 and clears nothing until announced.
        assert!(e.start(20_000_000));
        assert!(!e.start(20_000_001), "s is a no-op while streaming");
    }

    /// §13 injection is identical for a paced (WAV/stdin) source and the PipeWire capture
    /// path (core corrector): exact silence on every role over the window, the slot role's
    /// integer chirp starting exactly at its chirp_pts, CAL_SIGNAL on exactly the packets that
    /// overlap the window.
    fn injection_check(kind: SourceKind) {
        use soundshare_core::audio::{flags, AudioData};
        let mock = Arc::new(Mock {
            held: 0b11,
            ..Default::default()
        });
        let mut e = Engine::new(cfg(Mode::Pcm24), mock.clone(), kind, None);
        let t0 = 10_000_000u64;
        assert!(e.start(t0));
        let capture = matches!(kind, SourceKind::Capture { .. });
        if capture {
            // First observe announces the epoch (§8.7).
            e.push_capture(CaptureSamples::F64(&[0.25; 6 * 480]), 0, (t0 * 1000) as i64)
                .unwrap();
        }
        let info = e.stream_info().unwrap();
        let sp = info.start_pts_us;
        let chirp_pts = sp + 250_000; // a multiple of 125 µs past start_pts → exact sample
        *mock.plan.lock().unwrap() = Some(Arc::new(CalPlan {
            cal_id: 9,
            epoch: info.epoch,
            silence_us: (sp + 100_000, sp + 500_000),
            chirps: vec![(1, chirp_pts)],
        }));
        if capture {
            for i in 1..80u64 {
                let fp = i * 480;
                let ns = (t0 * 1000) as i64 + (fp as i64 * 1_000_000_000 / 48_000);
                e.push_capture(CaptureSamples::F64(&[0.25; 6 * 480]), fp, ns)
                    .unwrap();
            }
        } else {
            struct Const;
            impl FrameSource for Const {
                fn read(&mut self, max: usize) -> Result<SourceRead> {
                    Ok(SourceRead::Block(SourceBlock::Float(vec![[0.25; 6]; max])))
                }
                fn is_stereo(&self) -> bool {
                    false
                }
                fn describe(&self) -> String {
                    String::new()
                }
            }
            e.pump_paced(t0 + 800_000, &mut Const).unwrap();
        }
        let (s0, s1) = (
            pos_at_or_after(sp, sp + 100_000),
            pos_at_or_after(sp, sp + 500_000),
        );
        let pc = pos_at_or_after(sp, chirp_pts);
        assert_eq!(wire_pts(sp, pc), chirp_pts);
        let chirp = soundshare_core::calib::chirp_int(24);
        let mut seen_chirp = 0;
        for (role, pt) in mock.data.lock().unwrap().iter() {
            let p = AudioData::parse(pt).unwrap();
            let mut v = Vec::new();
            soundshare_core::pcm::unpack(24, &p.payload, &mut v).unwrap();
            let n = v.len() as u64;
            let overlaps = p.stream_pos < s1 && p.stream_pos + n > s0;
            assert_eq!(
                p.flags & flags::CAL_SIGNAL != 0,
                overlaps,
                "flag at {}",
                p.stream_pos
            );
            for (i, &x) in v.iter().enumerate() {
                let q = p.stream_pos + i as u64;
                if *role == 1 && (pc..pc + 4800).contains(&q) {
                    assert_eq!(x, chirp[(q - pc) as usize]);
                    seen_chirp += 1;
                } else if (s0..s1).contains(&q) {
                    assert_eq!(x, 0, "silence at {q}");
                } else if !capture || q > 1000 {
                    assert_ne!(x, 0, "program audio outside the window at {q}");
                }
            }
        }
        assert_eq!(seen_chirp, 4800);
    }

    #[test]
    fn calibration_injection_paced_source() {
        injection_check(SourceKind::Paced { stereo: false });
    }

    #[test]
    fn calibration_injection_capture_source() {
        injection_check(SourceKind::Capture { channels: 6 });
    }

    #[test]
    fn mode_toggle_is_stop3_config_start() {
        let mock = Arc::new(Mock::default());
        let mut e = Engine::new(
            cfg(Mode::Pcm24),
            mock.clone(),
            SourceKind::Paced { stereo: false },
            None,
        );
        e.start(0);
        e.set_mode(Mode::Flac16, 1000);
        let ev = mock.events.lock().unwrap().clone();
        assert_eq!(ev, vec!["start 1", "stop 1 3", "config", "start 2"]);
        assert_eq!(e.stream_info().unwrap().mode, Mode::Flac16);
        assert_eq!(next_mode(Mode::Flac24), Mode::Pcm16);
    }

    #[test]
    fn pump_paced_follows_the_clock_and_fills_underruns() {
        struct Never;
        impl FrameSource for Never {
            fn read(&mut self, _: usize) -> Result<SourceRead> {
                Ok(SourceRead::Underrun)
            }
            fn is_stereo(&self) -> bool {
                false
            }
            fn describe(&self) -> String {
                String::new()
            }
        }
        let mock = Arc::new(Mock {
            held: 1,
            ..Default::default()
        });
        let mut e = Engine::new(
            cfg(Mode::Pcm16),
            mock.clone(),
            SourceKind::Paced { stereo: false },
            None,
        );
        e.start(5_000_000);
        e.pump_paced(5_000_000 + 1_000_000, &mut Never).unwrap();
        assert_eq!(e.stream_pos(), Some(48_000));
        assert_eq!(e.stats().underrun_frames, 48_000);
        // 100 PCM16 packets + 25 parity for role 0.
        let sent: usize = mock
            .audio
            .lock()
            .unwrap()
            .iter()
            .filter(|(r, _)| *r == 0)
            .map(|(_, n)| n)
            .sum();
        assert_eq!(sent, 125);
    }
}
