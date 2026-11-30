//! Capture-side drift correction (SPEC §8.7, D13): maps a capture clock that is not tied to
//! CLOCK_MONOTONIC onto exactly 48 kHz of host CLOCK_MONOTONIC.
//!
//! Model: a least-squares fit `F(t) = a + b·t` of input frame position vs host monotonic time.
//! Output frame `n` (= `stream_pos`) is the input evaluated at `p(n) = F(anchor_ns + n·10⁹/48000)`.
//! A per-block (4800 output frames) control law drives the resampler's actual input position
//! `q(n)` onto `p(n)`. Pure logic: no I/O, no threads, no `unsafe`, deterministic.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::VecDeque;
use std::sync::Arc;

use crate::clock_fit::LinearClockFit;
use crate::conceal::FadeTable;
use crate::error::{Error, Result};
use crate::limits::{FADE_SAMPLES, SAMPLE_RATE};
use crate::resampler::{Resampler, SincTable};

/// Output frames per control block (100 ms).
pub const BLOCK_FRAMES: u64 = 4800;
/// Consecutive outlier rejections after which the fit restarts from the new point.
pub const REFIT_AFTER_REJECTS: u32 = crate::clock_fit::REFIT_AFTER_REJECTS;
/// Unconsumed input kept at most (seconds of nominal rate); older frames are dropped and read
/// as silence.
pub const MAX_PENDING_S: u32 = 2;
/// Consumed input kept as history for "repeat" resyncs (seconds of nominal rate).
pub const HISTORY_S: u32 = 1;

/// Corrector parameters (SPEC §8.7).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CaptureClockParams {
    /// Source nominal rate: 48 000 for AudioRecord and the PipeWire sink; 8 000..=48 000
    /// (W-B, D17: higher rates use the file path).
    pub nominal_rate_hz: u32,
    /// At most one accepted timestamp per this many ms of mono time; extras are ignored.
    pub update_interval_ms: u32,
    /// Least-squares window (points older than this are dropped), s. 30 s: capture-only
    /// default (D16).
    pub window_s: f64,
    /// Maximum fit points. 512 (≥ the 300 points a 30 s window holds at 1 point / 100 ms):
    /// capture-only default (D16).
    pub max_points: usize,
    /// Until the points span this, the slope is `nominal_rate_hz` (intercept-only fit), s.
    pub min_span_s: f64,
    /// A point whose |residual| vs the current fit exceeds this is rejected, µs.
    pub outlier_us: f64,
    /// Phase-correction time constant, s.
    pub phase_tc_s: f64,
    /// Clamp of the ratio around nominal, ppm.
    pub ppm_limit: f64,
    /// Hard-resync threshold on |phase_err_us|.
    pub resync_us: f64,
}

impl Default for CaptureClockParams {
    fn default() -> Self {
        Self {
            nominal_rate_hz: 48_000,
            update_interval_ms: 100,
            window_s: 30.0,
            max_points: 512,
            min_span_s: 1.0,
            outlier_us: 2_000.0,
            phase_tc_s: 2.0,
            ppm_limit: 1_000.0,
            resync_us: 20_000.0,
        }
    }
}

/// Corrector status (SPEC §8.7).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct CaptureClockStatus {
    /// Fitted `b`, or nominal while the fit spans less than `min_span_s`.
    pub rate_hz: f64,
    /// `(rate_hz / nominal_rate_hz − 1) · 1e6`, unclamped.
    pub ppm: f64,
    /// Input frames consumed per output frame for the current block.
    pub ratio: f64,
    /// `(p(n) − q(n)) / rate_hz · 1e6` at the last block boundary.
    pub phase_err_us: f64,
    /// `span ≥ min_span_s && |ppm| ≤ ppm_limit`.
    pub locked: bool,
    /// `|ppm| > ppm_limit` (the ratio is being clamped).
    pub clock_fault: bool,
    pub resyncs: u64,
    pub rejected_points: u64,
    /// Rule 2 outlier restarts + rule 5 recoveries (D17).
    pub fit_restarts: u64,
}

/// One set of per-channel resamplers reading input from frame cursor `rd`.
#[derive(Debug, Clone)]
struct Path {
    res: Vec<Resampler>,
    /// Next input frame to push into the resamplers.
    rd: i64,
}

/// Capture clock → 48 kHz CLOCK_MONOTONIC corrector (SPEC §8.7).
pub struct CaptureDriftCorrector {
    p: CaptureClockParams,
    ch: usize,
    anchor_ns: i64,
    r_nom: f64,
    table: Arc<SincTable>,
    half: i64,
    fade: FadeTable,
    // Input store: interleaved frames [buf_start, buf_end).
    buf: VecDeque<f64>,
    buf_start: i64,
    buf_end: i64,
    // Fit (shared with the PLL seeding, §11.2.1).
    fit: LinearClockFit,
    // Output.
    started: bool,
    n: u64,
    next_block: u64,
    frac: f64,
    ratio: f64,
    path: Path,
    old: Option<(Path, usize)>,
    // Status.
    phase_err_us: f64,
    resyncs: u64,
    /// Rule 6: constant added to the fit's `p(n)` at the last fit restart.
    p_offset: f64,
    /// Rule 5 rejections (rule 2 rejections are counted inside the fit).
    plausibility_rejected: u64,
    /// Rule 5 recovery candidates: consecutive (b)/(c) rejections.
    chain: Vec<(u64, i64)>,
    recoveries: u64,
}

/// Consecutive consistent rule-5 rejections that restart the fit (§8.7 rule 5).
const RECOVERY_POINTS: usize = 5;

fn finite_pos(v: f64) -> bool {
    v.is_finite() && v > 0.0
}

impl CaptureDriftCorrector {
    /// Channels 1..=6 (else `InvalidArg`); nominal rate outside 8 000..=48 000 → `Unsupported`.
    pub fn new(params: CaptureClockParams, channels: usize, anchor_ns: i64) -> Result<Self> {
        if !(1..=6).contains(&channels) {
            return Err(Error::InvalidArg("channels must be 1..=6"));
        }
        if !(8_000..=48_000).contains(&params.nominal_rate_hz) {
            return Err(Error::Unsupported("capture nominal rate"));
        }
        if params.update_interval_ms == 0
            || params.max_points < 2
            || !finite_pos(params.window_s)
            || !finite_pos(params.min_span_s)
            || !finite_pos(params.outlier_us)
            || !finite_pos(params.phase_tc_s)
            || !(params.ppm_limit.is_finite() && params.ppm_limit >= 0.0 && params.ppm_limit < 1e6)
            || !finite_pos(params.resync_us)
        {
            return Err(Error::InvalidArg("capture clock params"));
        }
        let mut fit = LinearClockFit::new(
            params.window_s,
            params.max_points,
            params.update_interval_ms,
            params.outlier_us,
            params.nominal_rate_hz,
        );
        fit.set_slope_min_span_s(params.min_span_s);
        let table = Arc::new(SincTable::default_pll());
        let taps = table.taps();
        let r_nom = f64::from(params.nominal_rate_hz) / f64::from(SAMPLE_RATE);
        Ok(Self {
            p: params,
            ch: channels,
            anchor_ns,
            r_nom,
            half: (taps / 2) as i64,
            path: Path {
                res: (0..channels)
                    .map(|_| Resampler::new(table.clone()))
                    .collect(),
                rd: 0,
            },
            table,
            fade: FadeTable::default(),
            buf: VecDeque::new(),
            buf_start: 0,
            buf_end: 0,
            fit,
            started: false,
            n: 0,
            next_block: 0,
            frac: 0.0,
            ratio: r_nom,
            old: None,
            phase_err_us: 0.0,
            resyncs: 0,
            p_offset: 0.0,
            plausibility_rejected: 0,
            chain: Vec::with_capacity(RECOVERY_POINTS),
            recoveries: 0,
        })
    }

    // ---------------------------------------------------------------- fit

    fn rel_s(&self, t_ns: i64) -> f64 {
        self.fit.rel_time_s(t_ns)
    }

    fn nominal(&self) -> f64 {
        f64::from(self.p.nominal_rate_hz)
    }

    /// `b`: the fitted slope once the points span `min_span_s`, else nominal (§8.7).
    fn rate(&self) -> f64 {
        if self.fit.span_s() >= self.p.min_span_s {
            self.fit.rate_hz().unwrap_or_else(|| self.nominal())
        } else {
            self.nominal()
        }
    }

    /// `F(x)` for a time relative to the fit origin; `None` without points.
    fn eval_rel(&self, x: f64) -> Option<f64> {
        self.fit.eval_rel_with_slope(x, self.rate())
    }

    /// Input frame `frame_pos` was captured at CLOCK_MONOTONIC `mono_ns`.
    ///
    /// §8.7 rule 5 plausibility: `Err(InvalidArg)` with only `rejected_points` changed if
    /// (a) `frame_pos` is more than 1 s beyond the pushed input, (b) it goes backwards against
    /// the last accepted point (`frame_pos < f0` or `mono_ns ≤ t0`), or (c) it implies a rate more
    /// than 1 % off nominal over ≥ 100 ms of frames. 5 consecutive (b)/(c) rejections that are
    /// strictly increasing, pass (a) and pass (c) pairwise restart the fit from them (a genuine
    /// timestamp-domain jump). At most one point per `update_interval_ms` is accepted; extras
    /// are ignored (`Ok`). Rule 2 outliers are rejected silently (`Ok`).
    pub fn observe(&mut self, frame_pos: u64, mono_ns: i64) -> Result<()> {
        let pushed = u64::try_from(self.buf_end).unwrap_or(0);
        if frame_pos > pushed.saturating_add(u64::from(self.p.nominal_rate_hz)) {
            self.plausibility_rejected = self.plausibility_rejected.saturating_add(1);
            self.chain.clear();
            return Err(Error::InvalidArg(
                "capture timestamp beyond the pushed input",
            ));
        }
        if let Some((f0, t0)) = self.fit.last_accepted() {
            let backwards = frame_pos < f0 || mono_ns <= t0;
            if backwards || self.rate_implausible((f0, t0), (frame_pos, mono_ns)) {
                self.plausibility_rejected = self.plausibility_rejected.saturating_add(1);
                self.recovery_candidate(frame_pos, mono_ns);
                return Err(Error::InvalidArg(if backwards {
                    "capture timestamp went backwards"
                } else {
                    "capture timestamp rate implausible"
                }));
            }
        }
        self.chain.clear();
        let restarts = self.fit.restarts();
        let r = self.fit.observe(frame_pos, mono_ns).map(|_| ());
        if self.fit.restarts() != restarts {
            self.rebase();
        }
        r
    }

    /// Rule 5 (c): `Δframe ≥ nominal/10` and `|rate/nominal − 1| > 1 %`.
    fn rate_implausible(&self, (f0, t0): (u64, i64), (f, t): (u64, i64)) -> bool {
        let nominal = u64::from(self.p.nominal_rate_hz);
        let Some(df) = f.checked_sub(f0) else {
            return false;
        };
        if df < nominal / 10 {
            return false;
        }
        let dt_ns = i128::from(t) - i128::from(t0);
        if dt_ns <= 0 {
            return true;
        }
        let rate = df as f64 / (dt_ns as f64 * 1e-9);
        let dev = (rate / nominal as f64 - 1.0).abs();
        dev.is_nan() || dev > 0.01
    }

    fn recovery_candidate(&mut self, f: u64, t: i64) {
        if let Some(&(lf, lt)) = self.chain.last() {
            let consistent = f > lf && t > lt && !self.rate_implausible((lf, lt), (f, t));
            if !consistent {
                self.chain.clear();
            }
        }
        self.chain.push((f, t));
        if self.chain.len() >= RECOVERY_POINTS {
            let pts = core::mem::take(&mut self.chain);
            self.fit.restart_with(&pts);
            self.recoveries = self.recoveries.saturating_add(1);
            self.rebase();
        }
    }

    /// §8.7 rule 6: on a fit restart, re-base so that `p(n) = q(n)`; no resync, the phase error
    /// restarts from 0.
    fn rebase(&mut self) {
        if !self.started {
            self.p_offset = 0.0;
            return;
        }
        if let Some(p_fit) = self.p_fit() {
            let off = self.q_now() - p_fit;
            if off.is_finite() {
                self.p_offset = off;
                self.phase_err_us = 0.0;
            }
        }
    }

    // ---------------------------------------------------------------- input

    /// Appends interleaved input frames in [-1, 1). `len % channels != 0` → `InvalidArg`.
    pub fn push(&mut self, interleaved: &[f64]) -> Result<()> {
        if interleaved.len() % self.ch != 0 {
            return Err(Error::InvalidArg("push length not a multiple of channels"));
        }
        self.buf.extend(
            interleaved
                .iter()
                .map(|&v| if v.is_finite() { v } else { 0.0 }),
        );
        self.buf_end = self
            .buf_end
            .saturating_add((interleaved.len() / self.ch) as i64);
        self.trim();
        Ok(())
    }

    fn min_rd(&self) -> i64 {
        match &self.old {
            Some((o, _)) => o.rd.min(self.path.rd),
            None => self.path.rd,
        }
    }

    fn drop_front(&mut self, frames: i64) {
        let k = usize::try_from(frames.max(0))
            .unwrap_or(0)
            .saturating_mul(self.ch)
            .min(self.buf.len());
        self.buf.drain(..k);
        self.buf_start = self.buf_start.saturating_add((k / self.ch) as i64);
    }

    /// §8.7 rule 4: at most 2 s of unconsumed input plus 1 s of consumed history (frames at
    /// the nominal rate). A push beyond the unconsumed cap discards the oldest unconsumed
    /// frames; reads of discarded or older positions yield silence.
    fn trim(&mut self) {
        let nominal = i64::from(self.p.nominal_rate_hz);
        let max_unconsumed = nominal * i64::from(MAX_PENDING_S);
        let consumed_to = if self.started {
            self.min_rd().max(self.buf_start)
        } else {
            self.buf_start
        };
        if self.buf_end - consumed_to > max_unconsumed {
            let new_start = self.buf_end - max_unconsumed;
            self.drop_front(new_start - self.buf_start);
        }
        if self.started {
            let keep_from = self.min_rd().saturating_sub(nominal * i64::from(HISTORY_S));
            if keep_from > self.buf_start {
                self.drop_front(keep_from - self.buf_start);
            }
        }
    }

    fn frame(&self, f: i64, c: usize) -> f64 {
        if f < self.buf_start || f >= self.buf_end {
            return 0.0; // below 0, already discarded, or not yet pushed: silence
        }
        let idx = usize::try_from(f - self.buf_start)
            .ok()
            .and_then(|i| i.checked_mul(self.ch))
            .and_then(|i| i.checked_add(c));
        idx.and_then(|i| self.buf.get(i)).copied().unwrap_or(0.0)
    }

    fn feed(&self, path: &mut Path) {
        let f = path.rd;
        for (c, r) in path.res.iter_mut().enumerate() {
            r.push(self.frame(f, c));
        }
        path.rd = path.rd.saturating_add(1);
    }

    /// A path whose interpolation point is input position `q` (newest = rd − 1, point at
    /// rd − 1 − taps/2 + frac), primed with the `taps` frames before `rd`.
    fn primed_path(&self, rd: i64) -> Path {
        let mut path = Path {
            res: (0..self.ch)
                .map(|_| Resampler::new(self.table.clone()))
                .collect(),
            rd: rd.saturating_sub(2 * self.half),
        };
        while path.rd < rd {
            self.feed(&mut path);
        }
        path
    }

    // ---------------------------------------------------------------- control

    /// `q(n)`: the input position the resampler uses for the next output.
    fn q_now(&self) -> f64 {
        self.path.rd.saturating_sub(1 + self.half) as f64 + self.frac
    }

    /// `p(n)` of the current fit alone (no rule-6 offset); `None` without timestamps.
    fn p_fit(&self) -> Option<f64> {
        let x = self.rel_s(self.anchor_ns) + self.n as f64 / f64::from(SAMPLE_RATE);
        self.eval_rel(x)
    }

    /// `p(n)` for the next output frame, including the rule-6 re-base offset; `None` without
    /// timestamps (then `p(n) = n·r_nom` = `q(n)` by construction, rule 3).
    fn p_now(&self) -> Option<f64> {
        self.p_fit().map(|p| p + self.p_offset)
    }

    /// `q` of the crossfade's old path, if one is active.
    fn q_old(&self) -> Option<f64> {
        self.old
            .as_ref()
            .map(|(o, _)| o.rd.saturating_sub(1 + self.half) as f64 + self.frac)
    }

    fn try_start(&mut self) -> bool {
        let q0 = self.p_now().unwrap_or(0.0);
        if !q0.is_finite() {
            return false;
        }
        let fl = q0.floor();
        let rd = (fl as i64).saturating_add(self.half + 1);
        if rd > self.buf_end {
            return false; // input for q(0) + taps/2 not pushed yet
        }
        self.path = self.primed_path(rd);
        self.frac = q0 - fl;
        self.started = true;
        self.n = 0;
        self.next_block = 0;
        true
    }

    fn control(&mut self) {
        let lo = self.r_nom * (1.0 - self.p.ppm_limit * 1e-6);
        let hi = self.r_nom * (1.0 + self.p.ppm_limit * 1e-6);
        let Some(p) = self.p_now() else {
            self.ratio = self.r_nom;
            self.phase_err_us = 0.0;
            return;
        };
        let rate = self.rate();
        let mut e = p - self.q_now();
        self.phase_err_us = e / rate * 1e6;
        if self.fit.len() <= 1 {
            // Open loop: exactly nominal.
            self.ratio = self.r_nom;
            return;
        }
        if self.phase_err_us.abs() > self.p.resync_us {
            if let Some(k) = self.resync(e.round() as i64) {
                self.resyncs = self.resyncs.saturating_add(1);
                e -= k as f64;
                self.phase_err_us = e / rate * 1e6;
            }
        }
        let r_ff = rate / f64::from(SAMPLE_RATE);
        let ratio = r_ff + e / (self.p.phase_tc_s * f64::from(SAMPLE_RATE));
        self.ratio = if ratio.is_finite() {
            ratio.clamp(lo, hi)
        } else {
            self.r_nom
        };
    }

    /// Drops (k > 0) or repeats (k < 0) `|k|` input frames with a 2 ms raised-cosine crossfade.
    /// D17: a drop never exceeds the pushed-but-unconsumed input, and a repeat never exceeds
    /// the retained history (less one resampler window, so the new path primes from real data).
    fn resync(&mut self, k: i64) -> Option<i64> {
        if self.old.is_some() {
            return None;
        }
        let k = if k > 0 {
            k.min(self.buf_end.saturating_sub(self.path.rd).max(0))
        } else {
            let history = self
                .path
                .rd
                .saturating_sub(self.buf_start)
                .saturating_sub(2 * self.half)
                .max(0);
            k.max(-history)
        };
        if k == 0 {
            return None;
        }
        let new_rd = self.path.rd.saturating_add(k);
        let fresh = self.primed_path(new_rd);
        let old = core::mem::replace(&mut self.path, fresh);
        self.old = Some((old, 0));
        Some(k)
    }

    // ---------------------------------------------------------------- output

    /// Writes whole interleaved 48 kHz output frames into `out`; returns frames written. Never
    /// blocks; produces only frames whose input (plus taps/2 look-ahead) has been pushed.
    pub fn pull(&mut self, out: &mut [f64]) -> usize {
        if !self.started && !self.try_start() {
            return 0;
        }
        let max_frames = out.len() / self.ch;
        let mut written = 0;
        while written < max_frames {
            if self.n == self.next_block {
                self.control();
                self.next_block = self.next_block.saturating_add(BLOCK_FRAMES);
            }
            // §8.7 rule 1 (rev 6): produce output n only once every input frame the resampler
            // actually reads for it has been pushed: pushed_frames ≥ floor(q(n)) + taps/2 + 1.
            // p(n) never gates output. During a crossfade the old path is read too (it is ahead
            // of the new one after a repeat), so its q is included.
            let mut m = self.q_now();
            if let Some(qo) = self.q_old() {
                m = m.max(qo);
            }
            if !m.is_finite() {
                break;
            }
            let need_pushed = (m.floor() as i64).saturating_add(self.half + 1);
            if self.buf_end < need_pushed {
                break;
            }
            // Pull the input this output reads (the advance after the previous output is lazy).
            while self.frac >= 1.0 {
                self.frac -= 1.0;
                let mut path = core::mem::replace(
                    &mut self.path,
                    Path {
                        res: Vec::new(),
                        rd: 0,
                    },
                );
                self.feed(&mut path);
                self.path = path;
                if let Some((mut o, i)) = self.old.take() {
                    self.feed(&mut o);
                    self.old = Some((o, i));
                }
            }
            let frac = self.frac;
            let w_old = self.old.as_ref().map(|(_, i)| self.fade.out(*i));
            for c in 0..self.ch {
                let mut v = self.path.res.get_mut(c).map_or(0.0, |r| {
                    r.set_frac(frac);
                    r.current()
                });
                if let (Some((o, _)), Some(w)) = (self.old.as_mut(), w_old) {
                    let vo = o.res.get_mut(c).map_or(0.0, |r| {
                        r.set_frac(frac);
                        r.current()
                    });
                    v = vo * f64::from(w) + v * (1.0 - f64::from(w));
                }
                if let Some(slot) = out.get_mut(written * self.ch + c) {
                    *slot = v;
                }
            }
            if let Some((_, i)) = self.old.as_mut() {
                *i += 1;
                if *i >= FADE_SAMPLES {
                    self.old = None;
                }
            }
            self.frac += self.ratio;
            self.n = self.n.saturating_add(1);
            written += 1;
        }
        self.trim();
        written
    }

    /// Current status.
    pub fn status(&self) -> CaptureClockStatus {
        let rate_hz = self.rate();
        let ppm = (rate_hz / self.nominal() - 1.0) * 1e6;
        let fitted = self.fit.len() >= 2 && self.fit.span_s() >= self.p.min_span_s;
        CaptureClockStatus {
            rate_hz,
            ppm,
            ratio: self.ratio,
            phase_err_us: self.phase_err_us,
            locked: fitted && ppm.abs() <= self.p.ppm_limit,
            clock_fault: fitted && ppm.abs() > self.p.ppm_limit,
            resyncs: self.resyncs,
            rejected_points: self
                .fit
                .rejected()
                .saturating_add(self.plausibility_rejected),
            fit_restarts: self.fit.restarts().saturating_add(self.recoveries),
        }
    }

    /// Unconsumed input frames (pushed but not yet read by the resampler).
    pub fn pending_frames(&self) -> u64 {
        u64::try_from(self.buf_end - self.path.rd.max(self.buf_start)).unwrap_or(0)
    }

    /// Output frames produced so far (= next `stream_pos`).
    pub fn frames_out(&self) -> u64 {
        self.n
    }
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::indexing_slicing,
    clippy::panic,
    clippy::needless_range_loop
)]
mod tests {
    use super::*;
    use crate::dsp::dither::XorShift64Star;

    const T0_NS: i64 = 1_000_000_000; // capture starts at host t = 1 s
    const STEP_NS: i64 = 250_000; // simulation step: 0.25 ms

    #[derive(Clone, Copy)]
    struct Sim {
        d_ppm: f64,
        nominal: u32,
        jitter: bool,
        observe: bool,
        /// Capture-time interval [from, to) (s since capture start) with no `observe` calls.
        gap: Option<(f64, f64)>,
        /// Offset (+ns) applied to observe calls from this host time (s since T0) until one
        /// point has been rejected.
        bump_at: Option<f64>,
        seconds: f64,
        keep_output: bool,
        /// Let `observe` return `Err` (hostile-input tests); otherwise any `Err` fails the test.
        tolerate_obs_err: bool,
    }

    impl Sim {
        fn new(d_ppm: f64, seconds: f64) -> Self {
            Self {
                d_ppm,
                nominal: 48_000,
                jitter: true,
                observe: true,
                gap: None,
                bump_at: None,
                seconds,
                keep_output: false,
                tolerate_obs_err: false,
            }
        }
    }

    struct Step<'a> {
        /// Host time since capture start, s.
        t: f64,
        /// A 100 ms control block boundary was crossed during this step.
        block: bool,
        c: &'a CaptureDriftCorrector,
    }

    struct RunOut {
        out: Vec<f64>,
        count_at_15: u64,
        count_at_75: u64,
        /// `frames_out()` at every whole host second (index = second).
        per_second: Vec<u64>,
    }

    /// Simulated capture: true clock R = nominal·(1 + d·1e-6) from T0; `observe` every 480
    /// input frames with uniform ±300 µs jitter (xorshift64* seed 0x5353_3531); input is a
    /// 1 kHz −1 dBFS sine of capture time. Pulls everything available after every step.
    fn run(sim: Sim, check: impl FnMut(&Step<'_>)) -> RunOut {
        run_obs(sim, |c, _, f, ts| c.observe(f, ts), check)
    }

    /// As [`run`], with `obs(c, host_t, frame, ts)` making the `observe` call(s).
    fn run_obs(
        sim: Sim,
        mut obs: impl FnMut(&mut CaptureDriftCorrector, f64, u64, i64) -> Result<()>,
        mut check: impl FnMut(&Step<'_>),
    ) -> RunOut {
        let amp = 10f64.powf(-1.0 / 20.0);
        let rate = f64::from(sim.nominal) * (1.0 + sim.d_ppm * 1e-6);
        let anchor_ns = T0_NS + 250_000_000;
        let params = CaptureClockParams {
            nominal_rate_hz: sim.nominal,
            ..CaptureClockParams::default()
        };
        let mut c = CaptureDriftCorrector::new(params, 1, anchor_ns).unwrap();
        let mut rng = XorShift64Star::new(0x5353_3531);
        let mut pushed: u64 = 0;
        let mut out = Vec::new();
        let mut buf = vec![0f64; 4096];
        let mut input = Vec::with_capacity(64);
        let (mut c15, mut c75) = (None, None);
        let mut per_second = vec![0u64];
        let mut bump_done = false;
        let steps = (sim.seconds * 1e9 / STEP_NS as f64) as i64;
        for k in 1..=steps {
            let t_ns = T0_NS + k * STEP_NS;
            let t = (k * STEP_NS) as f64 * 1e-9;
            let captured = ((k * STEP_NS) as f64 * 1e-9 * rate).floor() as u64;
            input.clear();
            while pushed < captured {
                let f = pushed;
                let cap_t = f as f64 / rate; // capture time since T0, s
                if f % 480 == 0 && sim.observe {
                    let jit = if sim.jitter {
                        (rng.next_f64() - 0.5) * 600_000.0
                    } else {
                        0.0
                    };
                    let in_gap = sim.gap.is_some_and(|(a, b)| cap_t >= a && cap_t < b);
                    let mut ts = (T0_NS as f64 + cap_t * 1e9 + jit).round() as i64;
                    if let Some(at) = sim.bump_at {
                        if t >= at && !bump_done {
                            ts += 5_000_000;
                        }
                    }
                    if !in_gap {
                        // Flush samples captured before this frame first.
                        c.push(&input).unwrap();
                        input.clear();
                        let before = c.status().rejected_points;
                        let res = obs(&mut c, t, f, ts);
                        if sim.bump_at.is_none() && !sim.tolerate_obs_err {
                            res.unwrap();
                        }
                        if c.status().rejected_points > before {
                            bump_done = true;
                        }
                    }
                }
                input.push(amp * (2.0 * core::f64::consts::PI * 1000.0 * cap_t).sin());
                pushed += 1;
            }
            c.push(&input).unwrap();
            let blocks_before = c.frames_out().div_ceil(BLOCK_FRAMES);
            loop {
                let n = c.pull(&mut buf);
                if sim.keep_output {
                    out.extend_from_slice(&buf[..n]);
                }
                if n == 0 {
                    break;
                }
            }
            let _ = t_ns;
            if c15.is_none() && t >= 15.0 {
                c15 = Some(c.frames_out());
            }
            if c75.is_none() && t >= 75.0 {
                c75 = Some(c.frames_out());
            }
            if (k * STEP_NS) % 1_000_000_000 == 0 {
                per_second.push(c.frames_out());
            }
            let block = c.frames_out().div_ceil(BLOCK_FRAMES) > blocks_before;
            check(&Step { t, block, c: &c });
        }
        RunOut {
            out,
            count_at_15: c15.unwrap_or(0),
            count_at_75: c75.unwrap_or(0),
            per_second,
        }
    }

    /// Least-squares sine fit at a known frequency; returns residual RMS.
    fn residual_rms(y: &[f64], w: f64) -> f64 {
        let mut m = [[0.0f64; 3]; 3];
        let mut v = [0.0f64; 3];
        for (n, &yn) in y.iter().enumerate() {
            let b = [(w * n as f64).sin(), (w * n as f64).cos(), 1.0];
            for i in 0..3 {
                v[i] += b[i] * yn;
                for j in 0..3 {
                    m[i][j] += b[i] * b[j];
                }
            }
        }
        for i in 0..3 {
            let piv = m[i][i];
            for j in 0..3 {
                m[i][j] /= piv;
            }
            v[i] /= piv;
            for k in 0..3 {
                if k != i {
                    let f = m[k][i];
                    for j in 0..3 {
                        m[k][j] -= f * m[i][j];
                    }
                    v[k] -= f * v[i];
                }
            }
        }
        let mut e2 = 0.0;
        for (n, &yn) in y.iter().enumerate() {
            let fit = v[0] * (w * n as f64).sin() + v[1] * (w * n as f64).cos() + v[2];
            e2 += (yn - fit) * (yn - fit);
        }
        (e2 / y.len() as f64).sqrt()
    }

    /// Runs one drift for 120 s and returns (max |phase_err|, max |ppm − d|, blocks not
    /// locked, block checks, max ratio excursion beyond the clamp, frames in 15..75 s), all
    /// taken at every 100 ms block boundary with t ≥ 15 s.
    fn ct1_case(d: f64) -> (f64, f64, u64, u64, f64, u64) {
        ct1_case_obs(d, |c, _, f, ts| c.observe(f, ts))
    }

    /// [`ct1_case`] with an observe hook.
    fn ct1_case_obs(
        d: f64,
        obs: impl FnMut(&mut CaptureDriftCorrector, f64, u64, i64) -> Result<()>,
    ) -> (f64, f64, u64, u64, f64, u64) {
        let (lo, hi) = (1.0 - 1e-3, 1.0 + 1e-3);
        let (mut max_phase, mut max_dppm, mut over_clamp) = (0.0f64, 0.0f64, 0.0f64);
        let (mut unlocked, mut checks) = (0u64, 0u64);
        let r = run_obs(Sim::new(d, 120.0), obs, |st| {
            if st.block {
                let s = st.c.status();
                over_clamp = over_clamp.max(lo - s.ratio).max(s.ratio - hi);
                if st.t >= 15.0 {
                    checks += 1;
                    max_phase = max_phase.max(s.phase_err_us.abs());
                    max_dppm = max_dppm.max((s.ppm - d).abs());
                    if !s.locked {
                        unlocked += 1;
                    }
                }
            }
        });
        (
            max_phase,
            max_dppm,
            unlocked,
            checks,
            over_clamp,
            r.count_at_75 - r.count_at_15,
        )
    }

    /// CT1 (D16): d ∈ {−900, −200, 0, +200, +900}, 120 s, default params. At every block
    /// boundary with t ≥ 15 s: locked, |phase_err_us| ≤ 250, |ppm − d| ≤ 10; output frames
    /// between host t = 15 s and 75 s = 2 880 000 ± 48.
    #[test]
    fn ct1_tracks_drift() {
        let ds = [-900.0, -200.0, 0.0, 200.0, 900.0];
        let results: Vec<_> = std::thread::scope(|s| {
            let hs: Vec<_> = ds
                .iter()
                .map(|&d| s.spawn(move || (d, ct1_case(d))))
                .collect();
            hs.into_iter().map(|h| h.join().unwrap()).collect()
        });
        let mut fails = Vec::new();
        for (d, (phase, dppm, unlocked, checks, _, produced)) in results {
            eprintln!(
                "CT1 d={d:+}: max|phase_err|={phase:.1} us, max|ppm-d|={dppm:.2}, unlocked {unlocked}/{checks} blocks, frames 15..75 s = {produced}"
            );
            assert!(checks > 1000);
            if phase > 250.0 {
                fails.push(format!("d={d}: |phase_err| {phase:.1} > 250 us"));
            }
            if dppm > 10.0 {
                fails.push(format!("d={d}: |ppm-d| {dppm:.2} > 10"));
            }
            if unlocked > 0 {
                fails.push(format!("d={d}: not locked in {unlocked}/{checks} blocks"));
            }
            if produced.abs_diff(2_880_000) > 48 {
                fails.push(format!("d={d}: {produced} frames in 15..75 s"));
            }
        }
        assert!(fails.is_empty(), "CT1 failures: {fails:#?}");
    }

    /// CT1e (D16): clamp edge d = ±1000, 120 s: ratio inside the clamp at every block, no
    /// panic, 2 880 000 ± 48 frames in 15..75 s. No assertion on locked / ppm / phase.
    #[test]
    fn ct1e_clamp_edge() {
        let results: Vec<_> = std::thread::scope(|s| {
            let hs: Vec<_> = [-1000.0, 1000.0]
                .iter()
                .map(|&d| s.spawn(move || (d, ct1_case(d))))
                .collect();
            hs.into_iter().map(|h| h.join().unwrap()).collect()
        });
        for (d, (phase, dppm, unlocked, checks, over_clamp, produced)) in results {
            eprintln!(
                "CT1e d={d:+} (informational): max|phase_err|={phase:.1} us, max|ppm-d|={dppm:.2}, unlocked {unlocked}/{checks} blocks; frames 15..75 s = {produced}, max clamp excursion {over_clamp:e}"
            );
            assert!(
                over_clamp <= 1e-15,
                "d={d}: ratio outside the clamp by {over_clamp:e}"
            );
            assert!(produced.abs_diff(2_880_000) <= 48, "d={d}: {produced}");
        }
    }

    /// CT9 (D17): CT1 harness, d = +200; at t = 20 s `observe(u64::MAX, i64::MAX)` 5 times:
    /// each is Err(InvalidArg), rejected_points +5, fit_restarts unchanged; the CT1 criteria
    /// still hold at every block with t ≥ 15 s, including the output count.
    #[test]
    fn ct9_hostile_observe() {
        let mut injected = false;
        let mut seen = None;
        let (phase, dppm, unlocked, checks, _, produced) = ct1_case_obs(200.0, |c, t, f, ts| {
            if !injected && t >= 20.0 {
                injected = true;
                let before = c.status();
                for _ in 0..5 {
                    assert!(matches!(
                        c.observe(u64::MAX, i64::MAX),
                        Err(Error::InvalidArg(_))
                    ));
                }
                let after = c.status();
                seen = Some((before, after));
            }
            c.observe(f, ts)
        });
        let (before, after) = seen.expect("injection ran");
        eprintln!(
            "CT9: rejected {} -> {}, fit_restarts {} -> {}; max|phase_err|={phase:.1} us, max|ppm-d|={dppm:.2}, unlocked {unlocked}/{checks}, frames 15..75 s = {produced}",
            before.rejected_points, after.rejected_points, before.fit_restarts, after.fit_restarts
        );
        assert_eq!(after.rejected_points, before.rejected_points + 5);
        assert_eq!(after.fit_restarts, before.fit_restarts);
        assert_eq!(
            CaptureClockStatus {
                rejected_points: before.rejected_points,
                ..after
            },
            before
        );
        assert!(
            phase <= 250.0 && dppm <= 10.0 && unlocked == 0,
            "{phase} {dppm} {unlocked}"
        );
        assert!(produced.abs_diff(2_880_000) <= 48, "{produced}");
    }

    /// CT10 (D17): plausibility categories (a)/(b)/(c) each give Err with only rejected_points
    /// changed; then from t = 30 s every mono_ns is shifted by −2 s: after exactly 5 rejections
    /// fit_restarts == 1, resyncs == 0 over the run, |phase_err_us| ≤ 250 at every block with
    /// t ≥ 36 s, and every 1 s window of host time yields 48 000 ± 48 output frames.
    #[test]
    fn ct10_plausibility_and_recovery() {
        let mut sim = Sim::new(200.0, 120.0);
        sim.tolerate_obs_err = true;
        let mut cats_done = false;
        let mut shift_rejections = 0u32;
        let mut restart_after = None;
        let mut unexpected_err = 0u32;
        let (mut max_phase, mut resyncs) = (0.0f64, 0u64);
        let r = run_obs(
            sim,
            |c, t, f, ts| {
                if !cats_done && t >= 20.0 {
                    cats_done = true;
                    let (f0, t0) = c.fit.last_accepted().unwrap();
                    for (fp, mono, what) in [
                        (f + 48_001, ts, "a: beyond pushed input"),
                        (f0 - 1, ts, "b: backwards frame"),
                        (f0 + 4_896, t0 + 100_000_000, "c: +2 % rate over 100 ms"),
                    ] {
                        let before = c.status();
                        assert!(
                            matches!(c.observe(fp, mono), Err(Error::InvalidArg(_))),
                            "{what}"
                        );
                        let after = c.status();
                        assert_eq!(
                            CaptureClockStatus {
                                rejected_points: before.rejected_points + 1,
                                ..before
                            },
                            after,
                            "{what}"
                        );
                    }
                }
                let ts = if t >= 30.0 { ts - 2_000_000_000 } else { ts };
                let before = c.status();
                let res = c.observe(f, ts);
                if t >= 30.0 && restart_after.is_none() {
                    if res.is_err() {
                        shift_rejections += 1;
                    }
                    if c.status().fit_restarts > before.fit_restarts {
                        restart_after = Some(shift_rejections);
                    }
                } else if res.is_err() {
                    unexpected_err += 1;
                }
                res
            },
            |st| {
                let s = st.c.status();
                resyncs = s.resyncs;
                if st.block && st.t >= 36.0 {
                    max_phase = max_phase.max(s.phase_err_us.abs());
                }
            },
        );
        let windows: Vec<i64> = r
            .per_second
            .windows(2)
            .map(|w| w[1] as i64 - w[0] as i64)
            .collect();
        // Output starts at the anchor (0.25 s), so the first second is partial by construction.
        let worst = windows
            .iter()
            .skip(1)
            .map(|n| (n - 48_000).abs())
            .max()
            .unwrap_or(i64::MAX);
        eprintln!(
            "CT10: fit restart after {restart_after:?} rejections, resyncs {resyncs}, max|phase_err| (t >= 36 s) {max_phase:.1} us, worst 1 s window |frames - 48000| = {worst} (s >= 1), first window {}",
            windows.first().copied().unwrap_or(0)
        );
        assert_eq!(unexpected_err, 0);
        assert_eq!(restart_after, Some(5));
        assert_eq!(resyncs, 0);
        assert!(max_phase <= 250.0, "{max_phase}");
        assert!(worst <= 48, "worst window off by {worst}");
    }

    /// FAIL-1 audit (defensive): extreme anchors push `p(0)`, and so the read cursor, to about
    /// ±4.5e14 frames. Rule 5 bounds the fitted rate, so the cursor cannot actually reach the
    /// i64 limits today; the cursor arithmetic now saturates anyway, and this guards it.
    #[test]
    fn extreme_anchor_never_overflows() {
        for anchor in [i64::MIN, i64::MAX, i64::MIN / 2, i64::MAX / 2] {
            let mut c =
                CaptureDriftCorrector::new(CaptureClockParams::default(), 1, anchor).unwrap();
            let mut out = vec![0.0; 4800];
            for k in 0..30u64 {
                c.push(&[0.25; 4800]).unwrap();
                let _ = c.observe(k * 4800, 1_000_000_000 + k as i64 * 100_000_000);
                let _ = c.pull(&mut out);
                let st = c.status();
                assert!(st.ratio.is_finite() && out.iter().all(|v| v.is_finite()));
            }
        }
    }

    /// CT11 (D17, W-B): nominal 7 999, 48 001, 96 000, 384 000 → Unsupported; 8 000, 44 100,
    /// 48 000 → Ok.
    #[test]
    fn ct11_nominal_range() {
        for (rate, ok) in [
            (7_999u32, false),
            (48_001, false),
            (96_000, false),
            (384_000, false),
            (8_000, true),
            (44_100, true),
            (48_000, true),
        ] {
            let p = CaptureClockParams {
                nominal_rate_hz: rate,
                ..CaptureClockParams::default()
            };
            let r = CaptureDriftCorrector::new(p, 2, 0);
            if ok {
                assert!(r.is_ok(), "{rate}");
            } else {
                assert!(matches!(r, Err(Error::Unsupported(_))), "{rate}");
            }
        }
    }

    /// CT2: d = ±1500, 60 s: clock_fault, ratio inside the clamp, resyncs ≥ 1, pending ≤ 1 s.
    #[test]
    fn ct2_out_of_range_clock() {
        for d in [1500.0, -1500.0] {
            let (lo, hi) = (1.0 - 1e-3, 1.0 + 1e-3);
            let mut max_pending = 0u64;
            let mut last = None;
            run(Sim::new(d, 60.0), |st| {
                let s = st.c.status();
                assert!(
                    s.ratio >= lo - 1e-15 && s.ratio <= hi + 1e-15,
                    "d={d}: ratio {}",
                    s.ratio
                );
                max_pending = max_pending.max(st.c.pending_frames());
                last = Some(s);
            });
            let s = last.unwrap();
            eprintln!("CT2 d={d:+}: {s:?}, max pending {max_pending} frames");
            assert!(s.clock_fault, "d={d}");
            assert!(!s.locked);
            assert!(s.resyncs >= 1, "d={d}: resyncs {}", s.resyncs);
            assert!(max_pending <= 48_000, "d={d}: pending {max_pending}");
        }
    }

    /// CT3: d = 0, no jitter: after 15 s |ratio − 1| ≤ 1e-9; THD+N ≤ −100 dBFS.
    #[test]
    fn ct3_ideal_clock_is_transparent() {
        let mut sim = Sim::new(0.0, 20.0);
        sim.jitter = false;
        sim.keep_output = true;
        let mut max_dev = 0.0f64;
        let r = run(sim, |st| {
            if st.t >= 15.0 {
                max_dev = max_dev.max((st.c.status().ratio - 1.0).abs());
            }
        });
        let start = (15.0 - 0.25) as usize * 48_000;
        let y = &r.out[start..start + 24_000];
        let w = 2.0 * core::f64::consts::PI * 1000.0 / 48_000.0;
        let db = 20.0 * (residual_rms(y, w) / core::f64::consts::FRAC_1_SQRT_2).log10();
        eprintln!("CT3: max|ratio-1| after 15 s = {max_dev:e}, THD+N = {db:.1} dBFS");
        assert!(max_dev <= 1e-9, "ratio deviation {max_dev:e}");
        assert!(db <= -100.0, "THD+N {db:.1} dBFS");
    }

    /// CT4: bad input.
    #[test]
    fn ct4_bad_input() {
        let mut c = CaptureDriftCorrector::new(CaptureClockParams::default(), 2, 0).unwrap();
        assert!(c.push(&[0.0; 3]).is_err());
        assert!(c.push(&[0.0; 4]).is_ok());
        c.observe(4_800, 1_000_000_000).unwrap();
        c.observe(9_600, 1_100_000_000).unwrap();
        // Rule 5: Err(InvalidArg) with only rejected_points changed (+1 each).
        let before = c.status();
        let bumped = |k: u64| CaptureClockStatus {
            rejected_points: before.rejected_points + k,
            ..before
        };
        assert_eq!(
            c.observe(9_599, 1_300_000_000),
            Err(Error::InvalidArg("capture timestamp went backwards"))
        );
        assert_eq!(c.status(), bumped(1));
        assert!(matches!(
            c.observe(14_400, 1_099_999_999),
            Err(Error::InvalidArg(_))
        ));
        assert_eq!(c.status(), bumped(2));
        let before = c.status();
        // Extras within 100 ms are ignored, not errors.
        assert!(c.observe(9_700, 1_150_000_000).is_ok());
        assert_eq!(c.status(), before);
        // Construction checks.
        assert!(matches!(
            CaptureDriftCorrector::new(CaptureClockParams::default(), 0, 0),
            Err(Error::InvalidArg(_))
        ));
        assert!(matches!(
            CaptureDriftCorrector::new(CaptureClockParams::default(), 7, 0),
            Err(Error::InvalidArg(_))
        ));
        for bad in [7_999u32, 384_001] {
            let p = CaptureClockParams {
                nominal_rate_hz: bad,
                ..CaptureClockParams::default()
            };
            assert!(matches!(
                CaptureDriftCorrector::new(p, 2, 0),
                Err(Error::Unsupported(_))
            ));
        }
        // Extreme timestamps never overflow.
        let mut c = CaptureDriftCorrector::new(CaptureClockParams::default(), 1, i64::MIN).unwrap();
        c.observe(0, i64::MIN).unwrap();
        c.observe(u64::MAX, i64::MAX).unwrap_or(());
        let _ = c.status();
        c.push(&[0.1; 100]).unwrap();
        let mut o = [0.0; 64];
        let _ = c.pull(&mut o);

        // One point offset by 5 ms: rejected, ppm change < 1.
        let mut sim = Sim::new(200.0, 20.0);
        sim.bump_at = Some(16.0);
        let mut ppm_before = None;
        let mut rejected_after = 0;
        let mut ppm_jump: f64 = 0.0;
        let mut prev: Option<CaptureClockStatus> = None;
        run(sim, |st| {
            let s = st.c.status();
            if let Some(p) = prev {
                if s.rejected_points > p.rejected_points {
                    ppm_before = Some(p.ppm);
                    ppm_jump = (s.ppm - p.ppm).abs();
                }
            }
            rejected_after = s.rejected_points;
            prev = Some(s);
        });
        eprintln!("CT4: rejected {rejected_after}, ppm change at rejection {ppm_jump:e}");
        assert_eq!(rejected_after, 1);
        assert!(ppm_before.is_some());
        assert!(ppm_jump < 1.0);
    }

    /// CT5 (D16): d = +200, 60 s; `observe` suppressed for capture times t ∈ [30 s, 33 s)
    /// while PCM is still pushed. resyncs == 0 over the whole run; |phase_err_us| ≤ 250 at
    /// every block boundary with t ≥ 15 s (gap included). The start-up transient before 15 s
    /// is excluded by definition.
    #[test]
    fn ct5_timestamp_gap() {
        let mut sim = Sim::new(200.0, 60.0);
        sim.gap = Some((30.0, 33.0));
        let (mut max_phase, mut max_startup, mut max_gap) = (0.0f64, 0.0f64, 0.0f64);
        let mut resyncs = 0;
        run(sim, |st| {
            let s = st.c.status();
            resyncs = s.resyncs;
            if st.block {
                if st.t >= 15.0 {
                    max_phase = max_phase.max(s.phase_err_us.abs());
                    if (30.0..34.0).contains(&st.t) {
                        max_gap = max_gap.max(s.phase_err_us.abs());
                    }
                } else {
                    max_startup = max_startup.max(s.phase_err_us.abs());
                }
            }
        });
        eprintln!(
            "CT5: max|phase_err| (t >= 15 s) {max_phase:.1} us, around the gap {max_gap:.1} us, start-up (t < 15 s, excluded) {max_startup:.1} us, resyncs {resyncs}"
        );
        assert_eq!(resyncs, 0);
        assert!(max_phase <= 250.0, "{max_phase}");
    }

    /// CT6: nominal 44 100 Hz, d = 0: 2 880 000 ± 48 output frames per 60 s; ratio ≈ 0.91875.
    #[test]
    fn ct6_nominal_44k1() {
        let mut sim = Sim::new(0.0, 76.0);
        sim.nominal = 44_100;
        let mut ratio_dev = 0.0f64;
        let r = run(sim, |st| {
            if st.t >= 15.0 {
                ratio_dev = ratio_dev.max((st.c.status().ratio / 0.918_75 - 1.0).abs());
            }
        });
        let produced = r.count_at_75 - r.count_at_15;
        eprintln!("CT6: frames 15..75 s = {produced}, max|ratio/0.91875 - 1| = {ratio_dev:e}");
        assert!(produced.abs_diff(2_880_000) <= 48, "{produced}");
        assert!(ratio_dev <= 50e-6, "ratio deviates by {ratio_dev:e}");
    }

    /// CT7: never `observe`: ratio == r_nom exactly, not locked, nominal output mapping.
    #[test]
    fn ct7_open_loop() {
        for nominal in [48_000u32, 44_100] {
            let p = CaptureClockParams {
                nominal_rate_hz: nominal,
                ..CaptureClockParams::default()
            };
            let r_nom = f64::from(nominal) / 48_000.0;
            let mut c = CaptureDriftCorrector::new(p, 2, 0).unwrap();
            let mut buf = vec![0.0; 2 * 1000];
            let mut produced = 0u64;
            let mut pushed = 0u64;
            for _ in 0..1000 {
                c.push(&[0.25; 2 * 441]).unwrap();
                pushed += 441;
                loop {
                    let n = c.pull(&mut buf);
                    produced += n as u64;
                    if n == 0 {
                        break;
                    }
                }
                let s = c.status();
                assert_eq!(s.ratio, r_nom);
                assert!(!s.locked && !s.clock_fault);
                assert_eq!(s.resyncs, 0);
            }
            // Output n reads input position n·r_nom (q(0) = 0) and needs 32 frames of
            // look-ahead: produced ≈ (pushed − 33) / r_nom.
            let expect = (pushed - 33) as f64 / r_nom;
            eprintln!("CT7 {nominal}: pushed {pushed}, produced {produced}, expected {expect:.1}");
            assert!(
                (produced as f64 - expect).abs() <= 2.0,
                "{produced} vs {expect}"
            );
        }
    }

    /// CT8: two identical runs give bit-identical output.
    #[test]
    fn ct8_deterministic() {
        let mut sim = Sim::new(200.0, 20.0);
        sim.keep_output = true;
        let a = run(sim, |_| {});
        let b = run(sim, |_| {});
        assert!(!a.out.is_empty());
        assert_eq!(a.out.len(), b.out.len());
        assert!(a
            .out
            .iter()
            .zip(&b.out)
            .all(|(x, y)| x.to_bits() == y.to_bits()));
    }
}
