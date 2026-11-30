//! Peer drift PLL (SPEC §11.2): every 100 ms the AAudio timestamp gives the presentation
//! error `e_us` (positive = playing late). `e_f += 0.2(e − e_f)`, PI control in ppm, ratio
//! clamped to [0.999, 1.001], hard resync beyond 20 ms (the integrator is retained, D15),
//! lock = |e_f| < 500 µs held for 2 s.
//!
//! Integrator seeding and refinement (§11.2.1, D15): a SEEDING phase collects a least-squares
//! fit of AAudio `framePosition` vs `timeNanos` (shared [`LinearClockFit`]) and waits for the
//! Kalman skew, then preloads `I` with `u* = skew_ppm − dac_ppm`, zeroes the phase with a hard
//! resync, refines the seed once a second until 10 s (REFINING) and hands over to the plain PI
//! loop (TRACKING). Gains and limits are unchanged.

use std::collections::VecDeque;

use crate::clock_fit::LinearClockFit;

/// Tolerance for comparing `elapsed` (a sum of `dt_s`) against the schedule boundaries.
const ELAPSED_EPS: f64 = 1e-9;

/// PLL constants (SPEC §11.2 defaults).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PllParams {
    /// Proportional gain, ppm per ms of error.
    pub kp_ppm_per_ms: f64,
    /// Integral gain, ppm per (ms·s).
    pub ki_ppm_per_ms_s: f64,
    /// Error low-pass coefficient.
    pub ef_alpha: f64,
    /// `|Ki·I| ≤` this, ppm.
    pub integ_limit_ppm: f64,
    /// Total ppm clamp.
    pub ppm_limit: f64,
    pub ratio_min: f64,
    pub ratio_max: f64,
    /// Hard resync threshold on |e_f|, µs.
    pub resync_us: f64,
    /// Lock threshold on |e_f|, µs.
    pub lock_us: f64,
    /// Lock hold time, s.
    pub lock_hold_s: f64,
    /// Jitter-buffer capacity `C = (playout_delay_ms + 100)·1000` µs (§11.2.4): confirmed steps
    /// beyond it re-anchor (late) or insert at most `C` of silence (early). jni sets it from
    /// SESSION_CONFIG.
    pub capacity_us: f64,
}

impl Default for PllParams {
    fn default() -> Self {
        Self {
            kp_ppm_per_ms: 20.0,
            ki_ppm_per_ms_s: 2.0,
            ef_alpha: 0.2,
            integ_limit_ppm: 500.0,
            ppm_limit: 1000.0,
            ratio_min: 0.999,
            ratio_max: 1.001,
            resync_us: 20_000.0,
            lock_us: 500.0,
            lock_hold_s: 2.0,
            capacity_us: 250_000.0,
        }
    }
}

/// Seeding parameters (SPEC §11.2.1 defaults).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SeedParams {
    /// Earliest SEEDING exit, s.
    pub min_s: f64,
    /// Latest SEEDING exit, s.
    pub max_s: f64,
    pub min_points: usize,
    pub min_span_s: f64,
    pub fallback_min_points: usize,
    pub fallback_min_span_s: f64,
    pub refine_every_s: f64,
    /// Elapsed since `start_seeding` at which REFINING ends, s.
    pub refine_end_s: f64,
    /// `|u| ≤` this, ppm (= `integ_limit_ppm`).
    pub seed_limit_ppm: f64,
    /// Hard resyncs (REFINING/TRACKING) within `reseed_window_s` that trigger a re-seed.
    pub reseed_resyncs: u32,
    pub reseed_window_s: f64,
}

impl Default for SeedParams {
    fn default() -> Self {
        Self {
            min_s: 1.5,
            max_s: 3.0,
            min_points: 8,
            min_span_s: 1.0,
            fallback_min_points: 2,
            fallback_min_span_s: 0.5,
            refine_every_s: 1.0,
            refine_end_s: 10.0,
            seed_limit_ppm: 500.0,
            reseed_resyncs: 3,
            reseed_window_s: 60.0,
        }
    }
}

/// PLL phase (SPEC §11.2.1).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PllState {
    Seeding,
    Refining,
    Tracking,
}

/// How the integrator was seeded.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SeedQuality {
    /// DAC fit and Kalman skew.
    Full,
    /// DAC fit only (skew term taken as 0); upgraded to Full once skew arrives while REFINING.
    DacOnly,
    /// No usable fit: `u0 = 0`, the plain §11.2 loop.
    None,
}

/// What a hard resync is for (SPEC §11.2.4).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ResyncKind {
    /// Phase zeroing on SEEDING exit (§11.2.1). Never counts toward re-seeding.
    PhaseZero,
    /// `|e_f| > 20 ms` reached through the filter. Counts toward re-seeding (REFINING/TRACKING).
    Gradual,
    /// Confirmed step with `|e| ≤ C`: crossfaded drop/insert.
    Step,
    /// Confirmed step `e > C`: O(1) re-anchor forward (bounded skip, 2 ms crossfade).
    Reanchor,
    /// Confirmed step `e < −C`: insert exactly `C_samples` of faded silence.
    CappedInsert,
}

/// Result of one PLL update.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct PllUpdate {
    /// Input samples consumed per output sample.
    pub ratio: f64,
    /// Control output, ppm (TELEMETRY `pll_ppm_x100 = round(ppm × 100)`).
    pub ppm: f64,
    /// Hard resync: drop (positive) or insert (negative) this many input samples with a 2 ms
    /// raised-cosine crossfade.
    pub resync_samples: Option<i64>,
    pub locked: bool,
    /// Filtered error after this update, µs.
    pub e_f_us: f64,
    /// State after this update.
    pub state: PllState,
    /// `Some` iff `resync_samples` is `Some`.
    pub resync_kind: Option<ResyncKind>,
    /// The §11.2.4 plausibility gate held this measurement (ratio/ppm unchanged, no resync).
    pub held: bool,
}

/// The PI drift controller with integrator seeding.
#[derive(Debug, Clone)]
pub struct DriftPll {
    params: PllParams,
    seed: SeedParams,
    e_f: f64,
    integ: f64,
    started: bool,
    lock_time_s: f64,
    ratio: f64,
    ppm: f64,
    state: PllState,
    /// Time since `start_seeding`, summed from `dt_s`.
    elapsed: f64,
    /// Time since construction, summed from `dt_s` (re-seed sliding window).
    clock_s: f64,
    fit: LinearClockFit,
    quality: Option<SeedQuality>,
    u_applied: Option<f64>,
    next_refine_m: u32,
    resync_times: VecDeque<f64>,
    /// Pending candidate step from the immediately preceding poll (§11.2.4 gate).
    candidate: Option<f64>,
    glitches: u64,
    /// Test-only: run the §11.2.3 loop without the gate (RA5 invariance check).
    #[cfg(test)]
    no_gate: bool,
}

impl Default for DriftPll {
    fn default() -> Self {
        Self::new(PllParams::default())
    }
}

fn dac_fit() -> LinearClockFit {
    // SPEC §11.2.1: PLL seeding uses (10 s, 128, 50 ms, 2 ms, 48 000).
    LinearClockFit::new(10.0, 128, 50, 2_000.0, 48_000)
}

impl DriftPll {
    /// `new(p) == with_seed_params(p, SeedParams::default())`, starting in SEEDING.
    pub fn new(params: PllParams) -> Self {
        Self::with_seed_params(params, SeedParams::default())
    }

    pub fn with_seed_params(params: PllParams, seed: SeedParams) -> Self {
        Self {
            params,
            seed,
            e_f: 0.0,
            integ: 0.0,
            started: false,
            lock_time_s: 0.0,
            ratio: 1.0,
            ppm: 0.0,
            state: PllState::Seeding,
            elapsed: 0.0,
            clock_s: 0.0,
            fit: dac_fit(),
            quality: None,
            u_applied: None,
            next_refine_m: 2,
            resync_times: VecDeque::new(),
            candidate: None,
            glitches: 0,
            #[cfg(test)]
            no_gate: false,
        }
    }

    /// Full reset (I = 0, e_f unset, fit cleared, resync history cleared), elapsed = 0,
    /// state = Seeding.
    pub fn start_seeding(&mut self) {
        self.integ = 0.0;
        self.e_f = 0.0;
        self.started = false;
        self.lock_time_s = 0.0;
        self.ppm = 0.0;
        self.ratio = 1.0;
        self.fit.clear();
        self.resync_times.clear();
        self.elapsed = 0.0;
        self.state = PllState::Seeding;
        self.quality = None;
        self.u_applied = None;
        self.next_refine_m = 2;
        self.candidate = None;
    }

    /// New STREAM_START epoch on the same session and AAudio stream: e_f unset, lock timer = 0;
    /// `I` and the state are kept (the drift estimate is still valid).
    pub fn on_new_epoch(&mut self) {
        self.e_f = 0.0;
        self.started = false;
        self.lock_time_s = 0.0;
        self.candidate = None;
    }

    /// Candidate steps that the next poll did not confirm (§11.2.4).
    pub fn glitches(&self) -> u64 {
        self.glitches
    }

    /// §11.2.5: an intentional timeline step discards a pending §11.2.4 candidate WITHOUT
    /// counting a glitch (its timeline no longer exists). Nothing else changes.
    pub(crate) fn discard_candidate(&mut self) {
        self.candidate = None;
    }

    /// The integrator (tests only: bit-identity checks across an offset step).
    #[cfg(test)]
    pub(crate) fn integ_for_tests(&self) -> f64 {
        self.integ
    }

    /// `C_samples = round(capacity_us × 0.048)`.
    pub fn capacity_samples(&self) -> i64 {
        let c = self.params.capacity_us;
        if c.is_finite() && c > 0.0 {
            (c * 0.048).round() as i64
        } else {
            0
        }
    }

    pub fn state(&self) -> PllState {
        self.state
    }

    /// `None` while Seeding.
    pub fn seed_quality(&self) -> Option<SeedQuality> {
        self.quality
    }

    /// Last applied seed `u` (seed or refinement), ppm.
    pub fn seed_ppm(&self) -> Option<f64> {
        self.u_applied
    }

    fn sanitize_dt(dt_s: f64) -> f64 {
        if dt_s.is_finite() && dt_s > 0.0 {
            dt_s
        } else {
            0.0
        }
    }

    fn filter(&mut self, e_us: f64) {
        if self.started {
            self.e_f += self.params.ef_alpha * (e_us - self.e_f);
        } else {
            // First measurement after start: taken as is, so a startup offset is corrected
            // immediately by the hard resync.
            self.e_f = e_us;
            self.started = true;
        }
    }

    fn integ_limit(&self) -> f64 {
        if self.params.ki_ppm_per_ms_s > 0.0 {
            self.params.integ_limit_ppm * 1000.0 / self.params.ki_ppm_per_ms_s
        } else {
            0.0
        }
    }

    /// `I` such that the integrator's output is `u` ppm.
    fn integ_for(&self, u_ppm: f64) -> f64 {
        if self.params.ki_ppm_per_ms_s > 0.0 {
            1000.0 * u_ppm / self.params.ki_ppm_per_ms_s
        } else {
            0.0
        }
    }

    fn set_output(&mut self, ppm: f64) {
        let p = self.params;
        self.ppm = if ppm.is_finite() {
            ppm.clamp(-p.ppm_limit, p.ppm_limit)
        } else {
            0.0
        };
        self.ratio = (1.0 + self.ppm * 1e-6).clamp(p.ratio_min, p.ratio_max);
    }

    /// The bare §11.2 PI step (no seeding logic). A hard resync retains `I` (D15): it resets
    /// `e_f` and the lock timer, and that step outputs `clamp(Ki·I/1000, ±1000)`.
    pub fn update(&mut self, e_us: f64, dt_s: f64) -> PllUpdate {
        let dt = Self::sanitize_dt(dt_s);
        if !e_us.is_finite() {
            return self.snapshot(None);
        }
        self.filter(e_us);
        self.pi_after_filter(dt)
    }

    fn pi_after_filter(&mut self, dt: f64) -> PllUpdate {
        let p = self.params;
        if self.e_f.abs() > p.resync_us {
            let n = (self.e_f * 0.048).round() as i64;
            self.e_f = 0.0;
            self.lock_time_s = 0.0;
            self.set_output(p.ki_ppm_per_ms_s * self.integ / 1000.0);
            return self.snapshot_kind(Some(n), Some(ResyncKind::Gradual));
        }
        self.integ += self.e_f * dt;
        let lim = self.integ_limit();
        self.integ = self.integ.clamp(-lim, lim);
        self.set_output(
            p.kp_ppm_per_ms * self.e_f / 1000.0 + p.ki_ppm_per_ms_s * self.integ / 1000.0,
        );
        if self.e_f.abs() < p.lock_us {
            self.lock_time_s += dt;
        } else {
            self.lock_time_s = 0.0;
        }
        self.snapshot(None)
    }

    fn dac_ppm(&self) -> Option<f64> {
        self.fit.rate_hz().map(|r| (r / 48_000.0 - 1.0) * 1e6)
    }

    fn seed_u(&self, skew_ppm: Option<f64>, dac_ppm: f64) -> f64 {
        let lim = self.seed.seed_limit_ppm;
        let u = skew_ppm.unwrap_or(0.0) - dac_ppm;
        if u.is_finite() {
            u.clamp(-lim, lim)
        } else {
            0.0
        }
    }

    /// The single entry point used every 100 ms (SPEC §11.2.1). `aaudio_ts` =
    /// `(framePosition, timeNanos)` from `AAudioStream_getTimestamp(CLOCK_MONOTONIC)`, `None`
    /// if it failed; `skew_ppm` = the Kalman skew, only while `clock_locked`.
    pub fn poll(
        &mut self,
        e_us: f64,
        dt_s: f64,
        aaudio_ts: Option<(u64, i64)>,
        skew_ppm: Option<f64>,
    ) -> PllUpdate {
        let dt = Self::sanitize_dt(dt_s);
        self.elapsed += dt;
        self.clock_s += dt;
        let skew_ppm = skew_ppm.filter(|s| s.is_finite());
        if !e_us.is_finite() {
            // W-1: a non-finite measurement breaks a pending candidate step (it is discarded as
            // a glitch), so wild → NaN → wild can never confirm a step.
            if self.candidate.take().is_some() {
                self.glitches = self.glitches.saturating_add(1);
            }
            return self.snapshot(None);
        }
        // §11.2.4 plausibility gate, before the e_f filter, in every state.
        if let Some(upd) = self.gate(e_us) {
            return upd;
        }
        if self.state != PllState::Tracking {
            if let Some((f, t)) = aaudio_ts {
                // A timestamp going backwards is simply not added to the fit.
                let _ = self.fit.observe(f, t);
            }
        }
        match self.state {
            PllState::Seeding => self.poll_seeding(e_us, skew_ppm),
            PllState::Refining => {
                self.refine(skew_ppm);
                self.filter(e_us);
                let upd = self.pi_after_filter(dt);
                if self.elapsed >= self.seed.refine_end_s - ELAPSED_EPS {
                    self.fit.clear();
                    self.state = PllState::Tracking;
                }
                self.after_pi(upd)
            }
            PllState::Tracking => {
                self.filter(e_us);
                let upd = self.pi_after_filter(dt);
                self.after_pi(upd)
            }
        }
    }

    /// §11.2.4: `dev = |e − e_f|` (or `|e|` with `e_f` unset). `dev > G` makes `e` a candidate
    /// step: held unless the preceding poll's candidate `h` confirms it (`|e − h| ≤ G`), in
    /// which case the step is acted on. Returns `None` for normal processing.
    fn gate(&mut self, e_us: f64) -> Option<PllUpdate> {
        #[cfg(test)]
        if self.no_gate {
            return None;
        }
        let g = self.params.resync_us;
        let dev = if self.started {
            (e_us - self.e_f).abs()
        } else {
            e_us.abs()
        };
        if dev <= g {
            if self.candidate.take().is_some() {
                self.glitches = self.glitches.saturating_add(1);
            }
            return None;
        }
        match self.candidate.take() {
            Some(h) if (e_us - h).abs() <= g => Some(self.act_on_step(e_us)),
            prev => {
                if prev.is_some() {
                    self.glitches = self.glitches.saturating_add(1);
                }
                self.candidate = Some(e_us);
                // Held: ratio/ppm unchanged, no resync; e_f, I, lock timer and fit untouched.
                Some(PllUpdate {
                    held: true,
                    ..self.snapshot(None)
                })
            }
        }
    }

    /// Confirmed step `e`: Step (`|e| ≤ C`), Reanchor (`e > C`) or CappedInsert (`e < −C`).
    /// `e_f` and the lock timer go to 0; `I`, the state and the seeding fit are kept; it never
    /// counts toward re-seeding. The output ratio/ppm are unchanged for this poll.
    fn act_on_step(&mut self, e_us: f64) -> PllUpdate {
        let c = self.params.capacity_us;
        let n = (e_us * 0.048).round() as i64;
        let (kind, n) = if e_us.abs() <= c {
            (ResyncKind::Step, n)
        } else if e_us > 0.0 {
            (ResyncKind::Reanchor, n)
        } else {
            (ResyncKind::CappedInsert, -self.capacity_samples())
        };
        self.e_f = 0.0;
        self.started = true;
        self.lock_time_s = 0.0;
        self.snapshot_kind(Some(n), Some(kind))
    }

    fn poll_seeding(&mut self, e_us: f64, skew_ppm: Option<f64>) -> PllUpdate {
        let s = self.seed;
        self.filter(e_us);
        let mut resync = None;
        let mut kind = None;
        if self.e_f.abs() > self.params.resync_us {
            // Startup hard resync (does not count toward re-seeding).
            resync = Some((self.e_f * 0.048).round() as i64);
            kind = Some(ResyncKind::Gradual);
            self.e_f = 0.0;
        }
        let n = self.fit.len();
        let span = self.fit.span_s();
        let dac = self.dac_ppm();
        let full = self.elapsed >= s.min_s - ELAPSED_EPS
            && n >= s.min_points
            && span >= s.min_span_s
            && skew_ppm.is_some()
            && dac.is_some();
        if full || self.elapsed >= s.max_s - ELAPSED_EPS {
            let (quality, u0) = match dac {
                Some(d)
                    if full || (n >= s.fallback_min_points && span >= s.fallback_min_span_s) =>
                {
                    let q = if skew_ppm.is_some() {
                        SeedQuality::Full
                    } else {
                        SeedQuality::DacOnly
                    };
                    (q, self.seed_u(skew_ppm, d))
                }
                _ => (SeedQuality::None, 0.0),
            };
            let lim = self.integ_limit();
            self.integ = self.integ_for(u0).clamp(-lim, lim);
            // Phase zeroing (does not count toward re-seeding); skipped if 0.
            let zero = (self.e_f * 0.048).round() as i64;
            if zero != 0 {
                resync = Some(resync.unwrap_or(0).saturating_add(zero));
                kind = kind.or(Some(ResyncKind::PhaseZero));
            }
            self.e_f = 0.0;
            self.quality = Some(quality);
            self.u_applied = Some(u0);
            self.next_refine_m = 2;
            self.state = if quality == SeedQuality::None {
                PllState::Tracking
            } else {
                PllState::Refining
            };
        }
        // SEEDING (and its exit poll) outputs ratio 1.0; the PI starts on the next poll.
        self.lock_time_s = 0.0;
        self.set_output(0.0);
        self.snapshot_kind(resync, kind)
    }

    /// At the first poll with `elapsed ≥ m·refine_every_s`, m = 2..=10: re-estimate `u`.
    fn refine(&mut self, skew_ppm: Option<f64>) {
        let s = self.seed;
        if s.refine_every_s <= 0.0 {
            return;
        }
        let last_m = (s.refine_end_s / s.refine_every_s + ELAPSED_EPS).floor() as u32;
        if self.next_refine_m > last_m
            || self.elapsed < f64::from(self.next_refine_m) * s.refine_every_s - ELAPSED_EPS
        {
            return;
        }
        // Skip every boundary already passed (one refinement per poll).
        let reached = ((self.elapsed + ELAPSED_EPS) / s.refine_every_s).floor() as u32;
        self.next_refine_m = reached.min(last_m).saturating_add(1);
        let Some(dac) = self.dac_ppm() else {
            return;
        };
        let u_new = self.seed_u(skew_ppm, dac);
        let u_old = self.u_applied.unwrap_or(0.0);
        let lim = self.integ_limit();
        self.integ = (self.integ + self.integ_for(u_new - u_old)).clamp(-lim, lim);
        self.u_applied = Some(u_new);
        if skew_ppm.is_some() && self.quality == Some(SeedQuality::DacOnly) {
            self.quality = Some(SeedQuality::Full);
        }
    }

    /// Re-seed rule: `reseed_resyncs` REFINING/TRACKING hard resyncs within any sliding
    /// `reseed_window_s` → `start_seeding()`. The re-seed poll outputs ratio 1.0.
    fn after_pi(&mut self, upd: PllUpdate) -> PllUpdate {
        if upd.resync_samples.is_none() {
            return PllUpdate {
                state: self.state,
                ..upd
            };
        }
        let now = self.clock_s;
        let win = self.seed.reseed_window_s;
        while self
            .resync_times
            .front()
            .is_some_and(|&t| now - t >= win - ELAPSED_EPS)
        {
            self.resync_times.pop_front();
        }
        self.resync_times.push_back(now);
        if self.resync_times.len() >= self.seed.reseed_resyncs.max(1) as usize {
            self.start_seeding();
            return self.snapshot_kind(upd.resync_samples, upd.resync_kind);
        }
        PllUpdate {
            state: self.state,
            ..upd
        }
    }

    fn snapshot(&self, resync_samples: Option<i64>) -> PllUpdate {
        self.snapshot_kind(resync_samples, None)
    }

    fn snapshot_kind(&self, resync_samples: Option<i64>, kind: Option<ResyncKind>) -> PllUpdate {
        PllUpdate {
            ratio: self.ratio,
            ppm: self.ppm,
            resync_samples,
            locked: self.locked(),
            e_f_us: self.e_f,
            state: self.state,
            resync_kind: resync_samples.and(kind),
            held: false,
        }
    }

    pub fn ratio(&self) -> f64 {
        self.ratio
    }
    pub fn ppm(&self) -> f64 {
        self.ppm
    }
    /// `pll_locked`.
    pub fn locked(&self) -> bool {
        self.lock_time_s >= self.params.lock_hold_s
    }
    pub fn e_f_us(&self) -> f64 {
        self.e_f
    }
    /// Restart from scratch (new instance with the same parameters, in SEEDING).
    pub fn reset(&mut self) {
        *self = Self::with_seed_params(self.params, self.seed);
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::panic, clippy::indexing_slicing)]
mod tests {
    use super::*;
    use crate::dsp::dither::XorShift64Star;

    // ------------------------------------------------------------------ §11.2.3 harness copy
    // (lib-internal so RA5 can run the same loop with the gate disabled).

    #[derive(Clone, Copy, PartialEq)]
    enum Event {
        None,
        Wild,
        Fwd,
        Back,
        /// RA7: +5 s at j = 500, NaN at j = 501, +5 s at j = 502.
        Ra7,
    }

    struct HarnessOut {
        traj: Vec<f64>,
        meas: Vec<f64>,
        kinds: Vec<(u32, ResyncKind, i64)>,
        held: Vec<u32>,
        glitches: u64,
        /// (I before, I after) for every Step / Reanchor / CappedInsert poll.
        i_steps: Vec<(f64, f64)>,
        i_at_event: Option<(f64, f64)>,
        max_pending: i64,
        /// Per poll: (j, held, resync_kind, glitches after the poll).
        polls: Vec<(u32, bool, Option<ResyncKind>, u64)>,
    }

    fn gauss(r: &mut XorShift64Star) -> f64 {
        let u1 = r.next_f64();
        let u2 = r.next_f64();
        (-2.0 * (1.0 - u1).ln()).sqrt() * (2.0 * core::f64::consts::PI * u2).cos()
    }

    #[allow(clippy::too_many_arguments)]
    fn harness(
        dac: f64,
        skew_t: f64,
        lock_at: f64,
        j_us: f64,
        k: u64,
        seeding: bool,
        gate: bool,
        event: Event,
    ) -> HarnessOut {
        let mut rt = XorShift64Star::new(0x5353_3531_504C_4C31u64.wrapping_add(k));
        let mut rj = XorShift64Star::new(0x5353_3531_5453_4A31u64.wrapping_add(k));
        let d = skew_t - dac;
        let mut pll = DriftPll {
            no_gate: !gate,
            ..DriftPll::default()
        };
        if seeding {
            pll.start_seeding();
        }
        let cap = pll.capacity_samples();
        let (mut e_true, mut u) = (0.0f64, 0.0f64);
        let mut o = HarnessOut {
            traj: Vec::new(),
            meas: Vec::new(),
            kinds: Vec::new(),
            held: Vec::new(),
            glitches: 0,
            i_steps: Vec::new(),
            i_at_event: None,
            max_pending: 0,
            polls: Vec::new(),
        };
        let (mut skip, mut pending) = (0u32, 0i64);
        let mut i_event_start = None;
        for j in 1..=3000u32 {
            let t = f64::from(j) * 0.1;
            e_true += (d - u) * 0.1;
            if j == 500 {
                match event {
                    Event::Fwd => e_true += 3_000_000.0,
                    Event::Back => e_true -= 3_100_000.0,
                    _ => {}
                }
                i_event_start = Some(pll.integ);
            }
            let mut e = e_true + 150.0 * gauss(&mut rt);
            if event == Event::Wild && j == 500 {
                e = -5_000_000_000.0;
            }
            if event == Event::Ra7 {
                match j {
                    500 | 502 => e = 5_000_000.0,
                    501 => e = f64::NAN,
                    _ => {}
                }
            }
            let v = rj.next_f64();
            let frame = (48_000.0 * (1.0 + dac * 1e-6) * t).round_ties_even() as u64;
            let time_ns = (t * 1e9 + j_us * 1000.0 * (2.0 * v - 1.0)).round_ties_even() as i64;
            let skew = (t >= lock_at).then_some(skew_t + 2.0);
            o.meas.push(e);
            if skip > 0 {
                // Inserted silence still pending: Playout does not poll (§11.2.4).
                skip -= 1;
                pending = (pending - 4800).max(0);
                o.traj.push(e_true);
                continue;
            }
            let i_before = pll.integ;
            let upd = if seeding {
                pll.poll(e, 0.1, Some((frame, time_ns)), skew)
            } else {
                pll.update(e, 0.1)
            };
            if upd.held {
                o.held.push(j);
            }
            o.polls.push((j, upd.held, upd.resync_kind, pll.glitches()));
            if let (Some(n), Some(kind)) = (upd.resync_samples, upd.resync_kind) {
                e_true -= n as f64 / 0.048;
                o.kinds.push((j, kind, n));
                if matches!(
                    kind,
                    ResyncKind::Step | ResyncKind::Reanchor | ResyncKind::CappedInsert
                ) {
                    o.i_steps.push((i_before, pll.integ));
                }
                if kind == ResyncKind::CappedInsert {
                    assert_eq!(pending, 0, "a second insert while one is pending");
                    pending = -n;
                    o.max_pending = o.max_pending.max(pending);
                    assert!(pending <= cap);
                    skip = n.unsigned_abs().div_ceil(4800) as u32;
                }
                if kind == ResyncKind::Step && i_event_start.is_some() && o.i_at_event.is_none() {
                    o.i_at_event = i_event_start.map(|a| (a, pll.integ));
                }
            }
            u = upd.ppm;
            o.traj.push(e_true);
        }
        o.glitches = pll.glitches();
        o
    }

    fn p95_from(o: &HarnessOut, from_s: f64) -> f64 {
        let mut a: Vec<f64> = o
            .traj
            .iter()
            .enumerate()
            .filter(|(i, _)| f64::from(*i as u32 + 1) * 0.1 >= from_s - 1e-9)
            .map(|(_, e)| e.abs())
            .collect();
        a.sort_by(f64::total_cmp);
        a[((0.95 * a.len() as f64).ceil() as usize) - 1]
    }

    fn max_from(o: &HarnessOut, from_s: f64) -> f64 {
        o.traj
            .iter()
            .enumerate()
            .filter(|(i, _)| f64::from(*i as u32 + 1) * 0.1 >= from_s - 1e-9)
            .map(|(_, e)| e.abs())
            .fold(0.0, f64::max)
    }

    fn non_phase_zero(o: &HarnessOut) -> Vec<(u32, ResyncKind, i64)> {
        o.kinds
            .iter()
            .copied()
            .filter(|k| k.1 != ResyncKind::PhaseZero)
            .collect()
    }

    /// RA1: a single wild sample (e = −5e9 µs at j = 500) is held, counted as one glitch, and
    /// causes no resync; PG1 criteria still hold.
    #[test]
    fn ra1_single_wild_sample() {
        let o = harness(-20.0, 30.0, 0.0, 20.0, 0, true, true, Event::Wild);
        let (p95, m2) = (p95_from(&o, 10.0), max_from(&o, 2.0));
        eprintln!("RA1: held {:?}, glitches {}, resyncs {:?}, p95 {p95:.1} max2 {m2:.1} (model 51.0 / 52.6)", o.held, o.glitches, non_phase_zero(&o));
        assert_eq!(o.held, vec![500]);
        assert_eq!(o.glitches, 1);
        assert!(non_phase_zero(&o).is_empty());
        assert!(p95 <= 250.0 && m2 <= 500.0);
    }

    /// RA2: forward step +3 s at j = 500 → held, then Reanchor at j = 501 with
    /// n = round(e·0.048); I bit-identical; recovers within the PG bounds.
    #[test]
    fn ra2_forward_step_reanchors() {
        let o = harness(-20.0, 30.0, 0.0, 20.0, 0, true, true, Event::Fwd);
        let ev = non_phase_zero(&o);
        let (mx, p95) = (max_from(&o, 52.2), p95_from(&o, 60.0));
        eprintln!("RA2: held {:?}, events {ev:?}, max|e| t>=52.2 {mx:.1} (model 79.4), p95 t>=60 {p95:.1} (model 72.2)", o.held);
        assert!(o.held.contains(&500));
        assert_eq!(ev.len(), 1);
        let (j, kind, n) = ev[0];
        assert_eq!((j, kind), (501, ResyncKind::Reanchor));
        assert_eq!(n, (o.meas[500] * 0.048).round() as i64);
        assert!(o.i_steps.iter().all(|(a, b)| a.to_bits() == b.to_bits()));
        assert!(mx <= 500.0, "{mx}");
        assert!(p95 <= 250.0, "{p95}");
    }

    /// RA3: backward step −3.1 s at j = 500 → exactly 12 CappedInserts of −12 000, then one
    /// Step with |e| ≤ C; ≤ 12 000 samples pending; I unchanged; recovers within 500 µs.
    #[test]
    fn ra3_backward_step_capped_inserts() {
        let o = harness(-20.0, 30.0, 0.0, 20.0, 0, true, true, Event::Back);
        let ev = non_phase_zero(&o);
        let capped: Vec<_> = ev
            .iter()
            .filter(|k| k.1 == ResyncKind::CappedInsert)
            .collect();
        let steps: Vec<_> = ev.iter().filter(|k| k.1 == ResyncKind::Step).collect();
        let step_j = steps.first().map_or(0, |s| s.0);
        let mx = max_from(&o, f64::from(step_j) * 0.1 + 2.0);
        eprintln!(
            "RA3: {} capped inserts {:?}, steps {steps:?} (model 12 × −12000, Step n = −4814 at 56.1 s), other {:?}, max pending {}, I {:?}, max|e| 2 s after the step {mx:.1} (model 294.0)",
            capped.len(),
            capped.iter().map(|k| k.2).collect::<std::collections::BTreeSet<_>>(),
            ev.iter().filter(|k| !matches!(k.1, ResyncKind::CappedInsert | ResyncKind::Step)).collect::<Vec<_>>(),
            o.max_pending,
            o.i_at_event
        );
        assert_eq!(capped.len(), 12);
        assert!(capped.iter().all(|k| k.2 == -12_000));
        assert_eq!(steps.len(), 1);
        assert!(steps[0].2.unsigned_abs() <= 12_000);
        assert!(
            capped.iter().all(|k| k.0 < step_j),
            "Step comes after the inserts"
        );
        assert_eq!(ev.len(), 13, "no other resyncs");
        assert!(o.max_pending <= 12_000);
        let (a, b) = o.i_at_event.unwrap();
        assert_eq!(a.to_bits(), b.to_bits(), "I unchanged across the event");
        assert!(mx <= 500.0, "{mx}");
    }

    /// W-1: wild → NaN → wild must not confirm a step: the NaN discards the pending candidate
    /// (one glitch). A later genuinely confirmed pair still acts.
    #[test]
    fn non_finite_sample_breaks_a_pending_candidate() {
        let mut p = DriftPll::default();
        for _ in 0..40 {
            p.poll(0.0, 0.1, None, Some(0.0));
        }
        let (integ, ratio) = (p.integ, p.ratio());
        let a = p.poll(5_000_000.0, 0.1, None, Some(0.0));
        assert!(a.held && a.resync_samples.is_none());
        let b = p.poll(f64::NAN, 0.1, None, Some(0.0));
        assert!(!b.held && b.resync_kind.is_none());
        assert_eq!(
            p.glitches(),
            1,
            "the NaN discards the candidate as a glitch"
        );
        assert_eq!(
            (p.integ.to_bits(), p.ratio().to_bits()),
            (integ.to_bits(), ratio.to_bits())
        );
        let c = p.poll(5_000_000.0, 0.1, None, Some(0.0));
        assert!(c.held, "a fresh candidate, not a confirmation");
        assert!(c.resync_kind.is_none() && c.resync_samples.is_none());
        // A genuinely confirmed pair still re-anchors.
        let d = p.poll(5_000_000.0, 0.1, None, Some(0.0));
        assert_eq!(d.resync_kind, Some(ResyncKind::Reanchor));
        assert_eq!(d.resync_samples, Some(240_000));
        assert_eq!(p.glitches(), 1);
        // NaN with no pending candidate is not a glitch.
        p.poll(f64::NAN, 0.1, None, Some(0.0));
        assert_eq!(p.glitches(), 1);
    }

    /// RA7 (D18): PG1 harness, k = 0; +5 s at j = 500, NaN at j = 501, +5 s at j = 502.
    /// j = 500 held; j = 501 no update, not held, glitches = 1; j = 502 held as a new
    /// candidate; j = 503 (normal) discards it, glitches = 2; no step kinds; PG1 criteria hold.
    #[test]
    fn ra7_wild_nan_wild_never_confirms() {
        let o = harness(-20.0, 30.0, 0.0, 20.0, 0, true, true, Event::Ra7);
        let at = |j: u32| *o.polls.iter().find(|p| p.0 == j).unwrap();
        let steps: Vec<_> = o
            .kinds
            .iter()
            .filter(|k| {
                matches!(
                    k.1,
                    ResyncKind::Step | ResyncKind::Reanchor | ResyncKind::CappedInsert
                )
            })
            .collect();
        let (p95, m2) = (p95_from(&o, 10.0), max_from(&o, 2.0));
        eprintln!(
            "RA7: j500 {:?}, j501 {:?}, j502 {:?}, j503 {:?}; held at {:?}, glitches {}, steps {steps:?}, p95 {p95:.1} max2 {m2:.1} (model at 120 s: held [500, 502], 2 glitches, no steps, 51.0 / 52.6)",
            at(500), at(501), at(502), at(503), o.held, o.glitches
        );
        assert_eq!(at(500), (500, true, None, 0));
        assert_eq!(
            at(501),
            (501, false, None, 1),
            "NaN: no update, candidate discarded"
        );
        assert_eq!(at(502), (502, true, None, 1), "a NEW candidate");
        assert_eq!(at(503), (503, false, None, 2), "normal sample discards it");
        assert_eq!(o.held, vec![500, 502]);
        assert_eq!(o.glitches, 2);
        assert!(steps.is_empty());
        assert!(p95 <= 250.0 && m2 <= 500.0, "{p95} {m2}");
    }

    /// RA5: every §11.2.3 case with the gate active is bit-identical to the gate-less loop,
    /// with no held sample, glitch or step.
    #[test]
    fn ra5_gate_invariance() {
        let cases: [(&str, f64, f64, f64, f64, bool); 10] = [
            ("PG1", -20.0, 30.0, 0.0, 20.0, true),
            ("PG2", 35.0, -15.0, 0.0, 20.0, true),
            ("PG3", 0.0, 0.0, 0.0, 20.0, true),
            ("PG4", -300.0, 150.0, 0.0, 20.0, true),
            ("PG5", 300.0, -150.0, 0.0, 20.0, true),
            ("PG6", -20.0, 30.0, 2.2, 20.0, true),
            ("PG7", -20.0, 30.0, 0.0, 100.0, true),
            ("PR1", -600.0, 400.0, 0.0, 20.0, true),
            ("PR2", 600.0, -400.0, 0.0, 20.0, true),
            ("PS", -20.0, 30.0, 0.0, 20.0, false),
        ];
        for (id, dac, skew, lock, j, seeding) in cases {
            for k in 0..8 {
                let on = harness(dac, skew, lock, j, k, seeding, true, Event::None);
                let off = harness(dac, skew, lock, j, k, seeding, false, Event::None);
                assert!(
                    on.held.is_empty() && on.glitches == 0,
                    "{id} k={k}: held/glitch"
                );
                assert!(
                    on.kinds
                        .iter()
                        .all(|x| matches!(x.1, ResyncKind::PhaseZero | ResyncKind::Gradual)),
                    "{id} k={k}: a step kind appeared"
                );
                assert_eq!(on.traj.len(), off.traj.len());
                assert!(
                    on.traj
                        .iter()
                        .zip(&off.traj)
                        .all(|(a, b)| a.to_bits() == b.to_bits()),
                    "{id} k={k}: trajectory differs"
                );
                assert_eq!(on.kinds, off.kinds);
            }
            eprintln!("RA5 {id}: 8 seeds bit-identical with/without the gate");
        }
    }

    /// Plant: the DAC runs `drift_ppm` fast; the error derivative is `−(drift + ppm)` µs/s.
    fn simulate(drift_ppm: f64, e0_us: f64, seconds: f64, noise_us: f64) -> (DriftPll, Vec<f64>) {
        let mut pll = DriftPll::default();
        let mut e = e0_us;
        let dt = 0.1;
        let mut x = 0x2545_F491_4F6C_DD1Du64;
        let mut trace = Vec::new();
        let steps = (seconds / dt) as usize;
        for _ in 0..steps {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            let n = ((x >> 11) as f64 / (1u64 << 53) as f64 - 0.5) * 2.0 * noise_us;
            let u = pll.update(e + n, dt);
            if let Some(s) = u.resync_samples {
                e -= s as f64 / 0.048;
            }
            // Effective rate error of the ratio actually applied (clamped).
            let applied_ppm = (u.ratio - 1.0) * 1e6;
            e -= (drift_ppm + applied_ppm) * dt;
            trace.push(e);
        }
        (pll, trace)
    }

    /// DoD: PLL lock under 50 ppm crystal drift (both signs), with timestamp jitter.
    #[test]
    fn locks_under_50_ppm_drift() {
        for drift in [50.0, -50.0] {
            let (pll, trace) = simulate(drift, 0.0, 900.0, 100.0);
            let settled = trace
                .iter()
                .rposition(|e| e.abs() >= 500.0)
                .map_or(0, |i| i + 1);
            eprintln!(
                "pll drift {drift} ppm: ratio {:.7}, e_f {:.1} us, peak {:.0} us, within ±500 us for good from t = {:.1} s",
                pll.ratio(),
                pll.e_f_us(),
                trace.iter().fold(0.0f64, |m, v| m.max(v.abs())),
                settled as f64 * 0.1
            );
            assert!(
                pll.locked(),
                "drift {drift}: not locked, e_f {}",
                pll.e_f_us()
            );
            assert!(pll.e_f_us().abs() < 500.0);
            // Steady-state ratio cancels the drift: r ≈ 1 − drift·1e−6.
            let want = 1.0 - drift * 1e-6;
            assert!(
                (pll.ratio() - want).abs() < 5e-6,
                "ratio {} want {want}",
                pll.ratio()
            );
            // Never needed a hard resync from a 0 µs start; the excursion stays bounded.
            let worst = trace.iter().fold(0.0f64, |m, v| m.max(v.abs()));
            assert!(worst < 20_000.0, "worst {worst}");
            let tail = &trace[trace.len() - 600..];
            assert!(
                tail.iter().all(|e| e.abs() < 500.0),
                "tail not within ±500 µs"
            );
        }
    }

    /// D15: a hard resync retains `I`; that step outputs clamp(Ki·I/1000), and the PI resumes
    /// from the retained integrator.
    #[test]
    fn hard_resync_retains_integrator() {
        let mut pll = DriftPll::default();
        for _ in 0..300 {
            pll.update(10_000.0, 0.1); // I = 300 × 0.1 × 10 000 µs·s, clamped at 250 000
        }
        let integ_ppm = 2.0 * pll.integ / 1000.0;
        assert!((integ_ppm - 500.0).abs() < 1e-9);
        let u = pll.update(1.0e6, 0.1); // e_f jumps past 20 ms
        assert!(u.resync_samples.is_some());
        assert_eq!(u.e_f_us, 0.0);
        assert!(!u.locked);
        assert!(
            (u.ppm - 500.0).abs() < 1e-9,
            "resync step outputs Ki·I/1000: {}",
            u.ppm
        );
        assert!((u.ratio - 1.0005).abs() < 1e-12);
        let u = pll.update(0.0, 0.1);
        assert!((u.ppm - 500.0).abs() < 1e-9, "integrator kept after resync");
    }

    fn ts(t: f64, dac_ppm: f64) -> Option<(u64, i64)> {
        Some((
            (48_000.0 * (1.0 + dac_ppm * 1e-6) * t).round() as u64,
            (t * 1e9) as i64,
        ))
    }

    #[test]
    fn seeding_full_dac_only_upgrade_and_none() {
        // Full: exits at 1.5 s with u0 = skew − dac = 30 − (−20) = 50 ppm.
        let mut pll = DriftPll::default();
        pll.start_seeding();
        let mut exit_t = None;
        for j in 1..=30 {
            let t = f64::from(j) * 0.1;
            let u = pll.poll(0.0, 0.1, ts(t, -20.0), Some(30.0));
            if j < 15 {
                assert_eq!((u.state, u.ratio, u.ppm), (PllState::Seeding, 1.0, 0.0));
            }
            if exit_t.is_none() && u.state != PllState::Seeding {
                exit_t = Some(t);
                assert_eq!(u.ratio, 1.0, "exit poll still outputs 1.0");
            }
        }
        assert!((exit_t.unwrap() - 1.5).abs() < 1e-9);
        assert_eq!(pll.seed_quality(), Some(SeedQuality::Full));
        // Whole-frame timestamps over a 1.5 s span quantize the slope to about ±1 ppm.
        assert!(
            (pll.seed_ppm().unwrap() - 50.0).abs() < 2.0,
            "seed {:?} dac {:?}",
            pll.seed_ppm(),
            pll.dac_ppm()
        );
        assert_eq!(pll.state(), PllState::Refining);

        // DacOnly at the 3 s fallback (no skew), upgraded to Full once skew arrives (t ≥ 5 s);
        // TRACKING from 10 s.
        let mut pll = DriftPll::default();
        for j in 1..=120 {
            let t = f64::from(j) * 0.1;
            let skew = (t >= 5.0).then_some(30.0);
            let u = pll.poll(0.0, 0.1, ts(t, -20.0), skew);
            if j == 29 {
                assert_eq!(u.state, PllState::Seeding);
            }
            if j == 30 {
                assert_eq!(u.state, PllState::Refining);
                assert_eq!(pll.seed_quality(), Some(SeedQuality::DacOnly));
                assert!((pll.seed_ppm().unwrap() - 20.0).abs() < 2.0);
            }
            if j == 50 {
                assert_eq!(pll.seed_quality(), Some(SeedQuality::Full));
                assert!((pll.seed_ppm().unwrap() - 50.0).abs() < 2.0);
            }
            if j >= 100 {
                assert_eq!(u.state, PllState::Tracking, "j {j}");
            }
        }

        // None: no timestamps at all → u0 = 0, straight to TRACKING at 3 s.
        let mut pll = DriftPll::default();
        for j in 1..=31 {
            pll.poll(0.0, 0.1, None, Some(30.0));
            if j == 30 {
                assert_eq!(pll.state(), PllState::Tracking);
            }
        }
        assert_eq!(pll.seed_quality(), Some(SeedQuality::None));
        assert_eq!(pll.seed_ppm(), Some(0.0));
    }

    #[test]
    fn phase_zeroing_epoch_and_reseed_rules() {
        let mut pll = DriftPll::default();
        let mut zero = None;
        for j in 1..=15 {
            let u = pll.poll(4_000.0, 0.1, ts(f64::from(j) * 0.1, 0.0), Some(0.0));
            if j == 15 {
                zero = u.resync_samples;
            }
        }
        assert_eq!(zero, Some(192), "phase zeroing removes e_f = 4 ms");
        // New epoch keeps I and state; start_seeding resets everything.
        for _ in 0..50 {
            pll.poll(300.0, 0.1, None, Some(0.0));
        }
        let (st, integ) = (pll.state(), pll.integ);
        assert_ne!(integ, 0.0);
        pll.on_new_epoch();
        assert_eq!((pll.state(), pll.integ, pll.e_f_us()), (st, integ, 0.0));
        pll.start_seeding();
        assert_eq!(
            (pll.state(), pll.integ, pll.seed_quality(), pll.seed_ppm()),
            (PllState::Seeding, 0.0, None, None)
        );

        // Re-seed: 3 TRACKING resyncs within 60 s → start_seeding(); spread out → no re-seed.
        let tracking = || {
            let mut p = DriftPll::default();
            for _ in 0..31 {
                p.poll(0.0, 0.1, None, None);
            }
            assert_eq!(p.state(), PllState::Tracking);
            p
        };
        // A Gradual resync is reached through the filter: ramp e by 3 ms per poll, so each
        // sample stays within G of e_f (a jump would be held / handled as a Step instead).
        let gradual = |p: &mut DriftPll| -> PllUpdate {
            for i in 1..200 {
                let u = p.poll(3_000.0 * f64::from(i), 0.1, None, None);
                assert!(!u.held, "ramp sample held");
                if u.resync_samples.is_some() {
                    assert_eq!(u.resync_kind, Some(ResyncKind::Gradual));
                    return u;
                }
            }
            panic!("no gradual resync")
        };
        let mut p = tracking();
        let mut states = Vec::new();
        for i in 0..3 {
            let u = gradual(&mut p);
            states.push(u.state);
            if i < 2 {
                for _ in 0..100 {
                    p.poll(0.0, 0.1, None, None); // 10 s apart
                }
            }
        }
        assert_eq!(
            states,
            vec![PllState::Tracking, PllState::Tracking, PllState::Seeding]
        );
        assert_eq!(p.ppm(), 0.0);
        let mut p = tracking();
        for _ in 0..3 {
            let u = gradual(&mut p);
            assert_eq!(u.state, PllState::Tracking);
            for _ in 0..310 {
                p.poll(0.0, 0.1, None, None); // 31 s apart: never 3 within 60 s
            }
        }
        assert_eq!(p.state(), PllState::Tracking);
        // Hostile inputs.
        let u = p.poll(
            f64::NAN,
            f64::INFINITY,
            Some((u64::MAX, i64::MIN)),
            Some(f64::NAN),
        );
        assert!(u.ratio.is_finite());
        assert!(
            p.poll(0.0, -1.0, Some((0, i64::MAX)), Some(1e300))
                .ppm
                .abs()
                <= 1000.0
        );
    }

    #[test]
    fn hard_resync_on_large_error() {
        let mut pll = DriftPll::default();
        let u = pll.update(30_000.0, 0.1);
        assert_eq!(u.resync_samples, Some(1440));
        assert_eq!(u.ratio, 1.0);
        let u = pll.update(-25_000.0, 0.1);
        // After a resync the filter restarts from 0: 0.2 × −25 ms = −5 ms, no resync yet.
        assert_eq!(u.resync_samples, None);
        assert!((u.e_f_us + 5_000.0).abs() < 1e-9);
        // Startup with a big offset resyncs at once.
        let mut pll = DriftPll::default();
        assert_eq!(pll.update(-100_000.0, 0.0).resync_samples, Some(-4800));
        let (pll, _) = simulate(0.0, 150_000.0, 60.0, 0.0);
        assert!(pll.locked());
    }

    #[test]
    fn ratio_and_integrator_clamps() {
        let mut pll = DriftPll::default();
        for _ in 0..10_000 {
            let u = pll.update(19_000.0, 0.1);
            assert!(u.ratio <= 1.001 && u.ratio >= 0.999);
            assert!(u.ppm.abs() <= 1000.0);
        }
        // Below the 20 ms resync threshold the PI output peaks at Kp·20 + 500 = 900 ppm, so
        // with e = 19 ms it settles at 380 + 500 (integrator clamp) = 880 ppm.
        assert!(
            (pll.ratio() - 1.000_88).abs() < 1e-12,
            "ratio {}",
            pll.ratio()
        );
        assert!(!pll.locked());
        // Garbage input is ignored.
        let u = pll.update(f64::NAN, 0.1);
        assert!((u.ratio - 1.000_88).abs() < 1e-12);
        pll.reset();
        assert_eq!(pll.ratio(), 1.0);
    }
}
