//! Phase 3 calibration analysis (SPEC §13 "Analysis (core)", D20 leading-edge detector): an
//! FFT matched filter per slot over the half-open window `[chirp_local − 50 ms,
//! chirp_local + 350 ms)`, the analytic-signal envelope, the earliest candidate within 6 dB of
//! the window peak with SNR ≥ 15 dB, parabolic refinement, status, `arrival_host_us =
//! arrival_local_us + θ`, and the CAL_REPORT / host-side offset helpers.
//!
//! Pure and deterministic; work is bounded: at most 6 slots, at most 240 000 input samples,
//! one fixed-size (32 768-point) forward and inverse FFT per slot.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::sync::Arc;

use rustfft::num_complex::Complex;
use rustfft::{Fft, FftPlanner};

use crate::calib::{chirp, compute_offsets, SlotInput, SlotResult, CHIRP_SAMPLES};
use crate::control::{CalReportEntry, ControlMsg};
use crate::error::{Error, Result};
use crate::limits::{
    CAL_MAX_SAMPLES, CAL_MAX_SLOTS, CAL_WINDOW_POST_US, CAL_WINDOW_PRE_US, NUM_ROLES,
};

const _: () = assert!((CAL_WINDOW_PRE_US + CAL_WINDOW_POST_US) * 48 / 1000 == WINDOW_LAGS as u64);

/// Capture sample rate (48 kHz mono, SPEC §13).
pub const CAL_RATE_HZ: f64 = 48_000.0;
/// `W`: window lags (400 ms at 48 kHz).
pub const WINDOW_LAGS: usize = 19_200;
/// Input samples per window: `W + 4799`.
const INPUT_LEN: usize = WINDOW_LAGS + CHIRP_SAMPLES - 1;
/// `N`: the smallest power of two ≥ `(W + 4799) + 4799` (no circular wrap).
pub const FFT_LEN: usize = 32_768;
/// Local-maximum half-neighbourhood (±8 samples).
pub const LOCAL_MAX_HALF: usize = 8;
/// Candidates must be within this of the window's envelope peak, dB.
pub const CANDIDATE_DB: f64 = 6.0;
/// Candidates must have at least this SNR, dB.
pub const SNR_MIN_DB: f64 = 15.0;
/// Ambiguity: another candidate closer than this (2 ms) …
pub const AMBIGUOUS_SAMPLES: usize = 96;
/// … and within this level difference, dB.
pub const AMBIGUOUS_DB: f64 = 6.0;

const _: () = assert!(INPUT_LEN + CHIRP_SAMPLES - 1 <= FFT_LEN);
const _: () = assert!(FFT_LEN / 2 < INPUT_LEN + CHIRP_SAMPLES - 1);

/// CAL_REPORT status (SPEC §7).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum CalStatus {
    Ok = 0,
    NotFound = 1,
    Ambiguous = 2,
}

/// Result for one slot.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct SlotAnalysis {
    pub role: u8,
    pub chirp_pts_us: u64,
    pub status: CalStatus,
    /// Capture index of lag 0 (`s0`); `None` if not representable (absurd θ).
    pub s0: Option<i64>,
    /// Detected lag `k* + δ` within the window (the global peak's lag for status 1).
    pub lag: f64,
    /// `arrival_local_us + θ` on the host clock, µs. `None` only when `s0` is `None`.
    pub arrival_host_us: Option<f64>,
    /// `snr(k*)` in dB (the global peak's for status 1); `−inf` when undefined.
    pub snr_db: f64,
}

impl SlotAnalysis {
    /// The CAL_REPORT entry: `arrival_host_us` rounded to µs (0 when absent or negative) and
    /// `snr_db_x10 = clamp(round_half_even(10·snr), 0, 65 535)` (0 when undefined).
    pub fn to_report_entry(&self) -> CalReportEntry {
        let arrival = self
            .arrival_host_us
            .filter(|a| a.is_finite())
            .map_or(0, |a| a.round().clamp(0.0, u64::MAX as f64) as u64);
        let x10 = (self.snr_db * 10.0).round_ties_even();
        let snr = if x10.is_nan() {
            0
        } else {
            x10.clamp(0.0, f64::from(u16::MAX)) as u16
        };
        CalReportEntry {
            role: self.role,
            arrival_host_us: arrival,
            snr_db_x10: snr,
            status: self.status as u8,
        }
    }
}

/// Detection outcome on one window's envelope (D20 steps 4-9).
#[derive(Debug, Clone, PartialEq)]
pub(crate) struct Detection {
    pub status: CalStatus,
    /// `k* + δ` (status 0/2), or the global peak's index (status 1).
    pub lag: f64,
    pub snr_db: f64,
    pub candidates: Vec<usize>,
}

/// `noise = median(A²)`; for even `W` the mean of the two middle values.
fn noise_floor(a: &[f64]) -> f64 {
    let mut v: Vec<f64> = a.iter().map(|x| x * x).collect();
    v.sort_by(f64::total_cmp);
    let n = v.len();
    if n == 0 {
        return 0.0;
    }
    let hi = v.get(n / 2).copied().unwrap_or(0.0);
    let lo = v.get((n - 1) / 2).copied().unwrap_or(0.0);
    0.5 * (lo + hi)
}

/// The D20 detector on the envelope `a` (length `W`). Pure and deterministic.
pub(crate) fn detect(a: &[f64]) -> Detection {
    let w = a.len();
    let at = |k: usize| a.get(k).copied().unwrap_or(0.0);
    let noise = noise_floor(a);
    // snr(k) = 10·log10(A[k]²/noise); undefined (−inf) when either term is not positive.
    let snr = |k: usize| {
        let v = at(k);
        if noise > 0.0 && v > 0.0 {
            10.0 * (v * v / noise).log10()
        } else {
            f64::NEG_INFINITY
        }
    };
    // Global peak (earliest on ties).
    let (kpk, a_max) =
        a.iter()
            .copied()
            .enumerate()
            .fold((0usize, f64::NEG_INFINITY), |b, (i, v)| {
                if v > b.1 {
                    (i, v)
                } else {
                    b
                }
            });
    // Step 5: local maximum over ±8 (strict on the left, ≥ on the right).
    let is_lmax = |k: usize| {
        let v = at(k);
        (1..=LOCAL_MAX_HALF).all(|d| {
            let left = k.checked_sub(d).map_or(true, |i| v > at(i));
            let right = k + d >= w || v >= at(k + d);
            left && right
        })
    };
    // Step 6: candidates.
    let thr = a_max * 10f64.powf(-CANDIDATE_DB / 20.0);
    let candidates: Vec<usize> = (0..w)
        .filter(|&k| at(k) >= thr && is_lmax(k) && snr(k) >= SNR_MIN_DB)
        .collect();
    // Step 7: leading edge.
    let Some(&ks) = candidates.first() else {
        return Detection {
            status: CalStatus::NotFound,
            lag: kpk as f64,
            snr_db: snr(kpk),
            candidates,
        };
    };
    // Step 8: parabolic refinement (δ = 0 at the edges or if the denominator is ≥ 0).
    let mut delta = 0.0;
    if ks > 0 && ks + 1 < w {
        let (l, c, r) = (at(ks - 1), at(ks), at(ks + 1));
        let den = l - 2.0 * c + r;
        if den < 0.0 {
            delta = (0.5 * (l - r) / den).clamp(-0.5, 0.5);
        }
    }
    // Step 9: ambiguity.
    let ambiguous = candidates.iter().any(|&c| {
        c != ks
            && c.abs_diff(ks) < AMBIGUOUS_SAMPLES
            && (20.0 * (at(c) / at(ks)).log10()).abs() <= AMBIGUOUS_DB
    });
    Detection {
        status: if ambiguous {
            CalStatus::Ambiguous
        } else {
            CalStatus::Ok
        },
        lag: ks as f64 + delta,
        snr_db: snr(ks),
        candidates,
    }
}

/// `s0 = ceil((chirp_local_ns − 50 000 000 − first_ns) · 48 000 / 10⁹)` evaluated exactly:
/// `chirp_local_ns = (chirp_pts_us − θ)·1000`, with θ's sub-ns fraction handled separately so
/// integer-ns inputs never round across an integer boundary. `None` if not representable.
pub fn window_s0(chirp_pts_us: u64, theta_us: f64, first_ns: i64) -> Option<i64> {
    if !theta_us.is_finite() {
        return None;
    }
    let theta_ns = theta_us * 1000.0;
    if theta_ns.abs() > 1e30 {
        return None;
    }
    let t_floor = theta_ns.floor();
    let frac = theta_ns - t_floor; // in [0, 1)
    let d = i128::from(chirp_pts_us) * 1000
        - t_floor as i128
        - i128::from(CAL_WINDOW_PRE_US) * 1000
        - i128::from(first_ns);
    // value = (d − frac)·48/10⁶; ceil(y/M) = −floor(−y/M), −y = −48·d + 48·frac.
    let m: i128 = 1_000_000;
    let a = d.checked_mul(-48)?;
    let f = 48.0 * frac; // [0, 48) < M
    let mut q = a.div_euclid(m);
    if a.rem_euclid(m) as f64 + f >= m as f64 {
        q += 1;
    }
    i64::try_from(-q).ok()
}

/// Reusable analyser (holds the FFT plans and the reference chirp spectrum).
pub struct CalAnalyzer {
    fwd: Arc<dyn Fft<f64>>,
    inv: Arc<dyn Fft<f64>>,
    ref_spec: Vec<Complex<f64>>,
    scratch: Vec<Complex<f64>>,
    buf: Vec<Complex<f64>>,
}

impl Default for CalAnalyzer {
    fn default() -> Self {
        Self::new()
    }
}

impl core::fmt::Debug for CalAnalyzer {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("CalAnalyzer").finish_non_exhaustive()
    }
}

impl CalAnalyzer {
    pub fn new() -> Self {
        let mut planner = FftPlanner::<f64>::new();
        let fwd = planner.plan_fft_forward(FFT_LEN);
        let inv = planner.plan_fft_inverse(FFT_LEN);
        let scratch_len = fwd
            .get_inplace_scratch_len()
            .max(inv.get_inplace_scratch_len());
        let mut scratch = vec![Complex::new(0.0, 0.0); scratch_len];
        let mut ref_spec = vec![Complex::new(0.0, 0.0); FFT_LEN];
        for (d, s) in ref_spec.iter_mut().zip(chirp()) {
            *d = Complex::new(s, 0.0);
        }
        fwd.process_with_scratch(&mut ref_spec, &mut scratch);
        Self {
            fwd,
            inv,
            ref_spec,
            scratch,
            buf: vec![Complex::new(0.0, 0.0); FFT_LEN],
        }
    }

    /// Analyses one uninterrupted 48 kHz mono 16-bit capture (`nativeSubmitCalibrationCapture`).
    ///
    /// - `pcm`: 1..=240 000 samples; `x = pcm / 32768`.
    /// - `first_sample_mono_ns`: local CLOCK_MONOTONIC time of `pcm[0]`.
    /// - `theta_us`: Kalman offset θ (host − peer), finite.
    /// - `slots`: the CAL_ARM `(role, chirp_pts_us)` list (host time), 1..=6, roles 0..=5.
    ///
    /// Returns one [`SlotAnalysis`] per slot, in CAL_ARM order. Samples outside the capture
    /// read as 0, so a window outside it yields status 1 (not found).
    pub fn analyze(
        &mut self,
        pcm: &[i16],
        first_sample_mono_ns: i64,
        theta_us: f64,
        slots: &[(u8, u64)],
    ) -> Result<Vec<SlotAnalysis>> {
        let x: Vec<f64> = pcm.iter().map(|&s| f64::from(s) / 32_768.0).collect();
        self.analyze_f64(&x, first_sample_mono_ns, theta_us, slots)
    }

    /// As [`Self::analyze`] for float samples already scaled to ±1 (e.g. a Linux capture).
    /// Non-finite samples → `Err(InvalidArg)`.
    pub fn analyze_f32(
        &mut self,
        pcm: &[f32],
        first_sample_mono_ns: i64,
        theta_us: f64,
        slots: &[(u8, u64)],
    ) -> Result<Vec<SlotAnalysis>> {
        if pcm.iter().any(|s| !s.is_finite()) {
            return Err(Error::InvalidArg("non-finite calibration sample"));
        }
        let x: Vec<f64> = pcm.iter().map(|&s| f64::from(s)).collect();
        self.analyze_f64(&x, first_sample_mono_ns, theta_us, slots)
    }

    fn analyze_f64(
        &mut self,
        x: &[f64],
        first_ns: i64,
        theta_us: f64,
        slots: &[(u8, u64)],
    ) -> Result<Vec<SlotAnalysis>> {
        if x.is_empty() {
            return Err(Error::InvalidArg("empty calibration capture"));
        }
        if x.len() > CAL_MAX_SAMPLES {
            return Err(Error::InvalidArg(
                "calibration capture longer than 240 000 samples",
            ));
        }
        if slots.is_empty() || slots.len() > CAL_MAX_SLOTS {
            return Err(Error::InvalidArg("calibration slot count must be 1..6"));
        }
        if slots.iter().any(|(r, _)| usize::from(*r) >= NUM_ROLES) {
            return Err(Error::InvalidArg("calibration role out of range"));
        }
        if !theta_us.is_finite() {
            return Err(Error::InvalidArg("clock offset not finite"));
        }
        let mut env = vec![0.0f64; WINDOW_LAGS];
        let mut out = Vec::with_capacity(slots.len());
        for &(role, chirp_pts_us) in slots {
            let s0 = window_s0(chirp_pts_us, theta_us, first_ns);
            let overlaps = s0.is_some_and(|s| {
                i128::from(s) + INPUT_LEN as i128 > 0 && i128::from(s) < x.len() as i128
            });
            let d = if overlaps {
                self.envelope(x, s0.unwrap_or(0), &mut env);
                detect(&env)
            } else {
                // No overlap with the capture: the input is all zeros (step 1).
                env.fill(0.0);
                detect(&env)
            };
            let arrival_host_us = s0.map(|s| {
                let local_ns = first_ns as f64 + (s as f64 + d.lag) * (1e9 / CAL_RATE_HZ);
                local_ns / 1000.0 + theta_us
            });
            out.push(SlotAnalysis {
                role,
                chirp_pts_us,
                status: d.status,
                s0,
                lag: d.lag,
                arrival_host_us,
                snr_db: d.snr_db,
            });
        }
        Ok(out)
    }

    /// D20 steps 1-3: `A[k] = |IFFT(analytic(FFT(x) · conj(FFT(c))))[k]|` for `k < W`.
    fn envelope(&mut self, x: &[f64], s0: i64, env: &mut [f64]) {
        let buf = &mut self.buf;
        for (i, b) in buf.iter_mut().enumerate() {
            let v = if i < INPUT_LEN {
                usize::try_from(s0.saturating_add(i as i64))
                    .ok()
                    .and_then(|p| x.get(p))
                    .copied()
                    .unwrap_or(0.0)
            } else {
                0.0
            };
            *b = Complex::new(v, 0.0);
        }
        self.fwd.process_with_scratch(buf, &mut self.scratch);
        let half = FFT_LEN / 2;
        for (k, (b, r)) in buf.iter_mut().zip(&self.ref_spec).enumerate() {
            let p = *b * r.conj();
            *b = if k == 0 || k == half {
                p
            } else if k < half {
                p * 2.0
            } else {
                Complex::new(0.0, 0.0)
            };
        }
        self.inv.process_with_scratch(buf, &mut self.scratch);
        let scale = 1.0 / FFT_LEN as f64;
        for (e, b) in env.iter_mut().zip(buf.iter()) {
            *e = b.norm() * scale;
        }
    }
}

/// One-shot convenience wrapper around [`CalAnalyzer::analyze`].
pub fn analyze_capture(
    pcm: &[i16],
    first_sample_mono_ns: i64,
    theta_us: f64,
    slots: &[(u8, u64)],
) -> Result<Vec<SlotAnalysis>> {
    CalAnalyzer::new().analyze(pcm, first_sample_mono_ns, theta_us, slots)
}

/// The CAL_REPORT for `cal_id` (1..=6 analyses, in CAL_ARM order).
pub fn cal_report(cal_id: u32, analyses: &[SlotAnalysis]) -> Result<ControlMsg> {
    if analyses.is_empty() || analyses.len() > CAL_MAX_SLOTS {
        return Err(Error::InvalidArg("CAL_REPORT needs 1..6 slots"));
    }
    Ok(ControlMsg::CalReport {
        cal_id,
        entries: analyses.iter().map(SlotAnalysis::to_report_entry).collect(),
    })
}

/// Host side (§13 Result): turns a CAL_REPORT into per-role CAL_RESULT values via
/// [`compute_offsets`]. `arm_slots` are the CAL_ARM `(role, chirp_pts_us)`; `old_offsets`
/// the current `(role, role_offset_us)`. Report entries are matched by role; only status 0
/// counts; missing, duplicate-later or unknown-role entries are ignored. Returns
/// `(role, SlotResult)` in CAL_ARM order.
pub fn offsets_from_report(
    arm_slots: &[(u8, u64)],
    report: &[CalReportEntry],
    old_offsets: &[(u8, i32)],
) -> Vec<(u8, SlotResult)> {
    let inputs: Vec<SlotInput> = arm_slots
        .iter()
        .map(|&(role, chirp_pts_us)| SlotInput {
            chirp_pts_us,
            arrival_host_us: report
                .iter()
                .find(|e| e.role == role)
                .filter(|e| e.status == CalStatus::Ok as u8)
                .map(|e| e.arrival_host_us),
            old_offset_us: old_offsets.iter().find(|o| o.0 == role).map_or(0, |o| o.1),
        })
        .collect();
    arm_slots
        .iter()
        .map(|s| s.0)
        .zip(compute_offsets(&inputs))
        .collect()
}

/// Host time (µs) → local CLOCK_MONOTONIC ns for `onCalibrationArm` (§16.3): `peer = host − θ`.
pub fn host_us_to_local_ns(host_us: u64, theta_us: f64) -> Option<i64> {
    let v = (host_us as f64 - theta_us) * 1000.0;
    (v.is_finite() && v >= i64::MIN as f64 && v <= i64::MAX as f64).then(|| v.round() as i64)
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::panic,
    clippy::too_many_arguments,
    clippy::needless_range_loop
)]
mod tests {
    use super::*;
    use crate::calib::{CalSchedule, CHIRP_F0, CHIRP_F1, CHIRP_FADE};
    use crate::dsp::dither::XorShift64Star;

    /// §13 Signal formula at fractional sample position `u` (0 outside `[0, 4799]`), with the
    /// window `w(u)` as a continuous function.
    fn chirp_at(u: f64) -> f64 {
        let n_ch = CHIRP_SAMPLES as f64;
        if !(0.0..=n_ch - 1.0).contains(&u) {
            return 0.0;
        }
        let fade = CHIRP_FADE as f64;
        let w = if u < fade {
            0.5 * (1.0 - (core::f64::consts::PI * u / fade).cos())
        } else if u >= n_ch - fade {
            0.5 * (1.0 - (core::f64::consts::PI * (n_ch - 1.0 - u) / fade).cos())
        } else {
            1.0
        };
        let t = u / CAL_RATE_HZ;
        let k = (n_ch / CAL_RATE_HZ) / (CHIRP_F1 / CHIRP_F0).ln();
        0.5 * w * (2.0 * core::f64::consts::PI * CHIRP_F0 * k * ((t / k).exp() - 1.0)).sin()
    }

    fn gauss(r: &mut XorShift64Star) -> f64 {
        let u1 = r.next_f64();
        let u2 = r.next_f64();
        (-2.0 * (1.0 - u1).ln()).sqrt() * (2.0 * core::f64::consts::PI * u2).cos()
    }

    fn to_pcm16(v: &[f64]) -> Vec<i16> {
        v.iter()
            .map(|x| (x * 32_768.0).round_ties_even().clamp(-32_768.0, 32_767.0) as i16)
            .collect()
    }

    /// D20 test capture: `0.001·g_n + Σ gain_i·x(n − τ_i)`, g from xorshift64* seeded
    /// 0x5353_3531_4341_4C31, length W + 2·4800 (as the reference model).
    fn ca_capture(arrivals: &[(f64, f64)]) -> Vec<i16> {
        let mut r = XorShift64Star::new(0x5353_3531_4341_4C31);
        let len = WINDOW_LAGS + 2 * CHIRP_SAMPLES;
        let v: Vec<f64> = (0..len)
            .map(|n| {
                let mut s = 0.001 * gauss(&mut r);
                for &(tau, gain) in arrivals {
                    s += gain * chirp_at(n as f64 - tau);
                }
                s
            })
            .collect();
        to_pcm16(&v)
    }

    /// Runs one slot with s0 = 0 (θ = 0, first_ns = 0, chirp_pts = 50 ms) through both the
    /// public API and the internal envelope/detector (for the candidate list).
    fn ca_run(arrivals: &[(f64, f64)]) -> (SlotAnalysis, Detection) {
        let pcm = ca_capture(arrivals);
        let mut an = CalAnalyzer::new();
        let res = an.analyze(&pcm, 0, 0.0, &[(0, 50_000)]).unwrap();
        let a = res[0];
        assert_eq!(a.s0, Some(0));
        let x: Vec<f64> = pcm.iter().map(|&s| f64::from(s) / 32_768.0).collect();
        let mut env = vec![0.0; WINDOW_LAGS];
        an.envelope(&x, 0, &mut env);
        let d = detect(&env);
        assert_eq!((d.status, d.lag.to_bits()), (a.status, a.lag.to_bits()));
        (a, d)
    }

    const T0: f64 = 4800.37;

    fn db(x: f64) -> f64 {
        10f64.powf(x / 20.0)
    }

    /// CA1: reflection +3 dB at +4 ms → status 0, lag t₀ ± 1 (model 4800.360).
    #[test]
    fn ca1_stronger_reflection_after_direct() {
        let (a, d) = ca_run(&[(T0, 0.1), (T0 + 192.0, 0.1 * db(3.0))]);
        eprintln!(
            "CA1: status {:?} lag {:.3} (err {:+.3}; model 4800.360) snr {:.1} dB cands {:?}",
            a.status,
            a.lag,
            a.lag - T0,
            a.snr_db,
            d.candidates
        );
        assert_eq!(a.status, CalStatus::Ok);
        assert!((a.lag - T0).abs() <= 1.0);
    }

    /// CA2: single arrival → status 0, lag t₀ ± 1, exactly one candidate (model 4800.362).
    #[test]
    fn ca2_single_arrival() {
        let (a, d) = ca_run(&[(T0, 0.1)]);
        eprintln!(
            "CA2: status {:?} lag {:.3} (err {:+.3}; model 4800.362) snr {:.1} dB cands {:?}",
            a.status,
            a.lag,
            a.lag - T0,
            a.snr_db,
            d.candidates
        );
        assert_eq!(a.status, CalStatus::Ok);
        assert!((a.lag - T0).abs() <= 1.0);
        assert_eq!(d.candidates.len(), 1);
    }

    /// CA3: direct −12 dB, reflection at +4 ms → status 0, lag (t₀ + 192) ± 1 (model 4992.364).
    #[test]
    fn ca3_direct_below_6db_reports_reflection() {
        let (a, d) = ca_run(&[(T0, 0.1 * db(-12.0)), (T0 + 192.0, 0.1)]);
        eprintln!(
            "CA3: status {:?} lag {:.3} (err {:+.3}; model 4992.364) cands {:?}",
            a.status,
            a.lag,
            a.lag - T0 - 192.0,
            d.candidates
        );
        assert_eq!(a.status, CalStatus::Ok);
        assert!((a.lag - (T0 + 192.0)).abs() <= 1.0);
    }

    /// CA4: late onset at 14 400.6 → status 0, lag ± 1 (model 14 400.605).
    #[test]
    fn ca4_late_onset() {
        let (a, _) = ca_run(&[(14_400.6, 0.1)]);
        eprintln!(
            "CA4: status {:?} lag {:.3} (err {:+.3}; model 14400.605)",
            a.status,
            a.lag,
            a.lag - 14_400.6
        );
        assert_eq!(a.status, CalStatus::Ok);
        assert!((a.lag - 14_400.6).abs() <= 1.0);
    }

    /// CA5: equal strength 1 ms apart → status 2 (ambiguous).
    #[test]
    fn ca5_equal_arrivals_1ms_apart_are_ambiguous() {
        let (a, d) = ca_run(&[(T0, 0.1), (T0 + 48.0, 0.1)]);
        eprintln!(
            "CA5: status {:?} lag {:.3} cands {:?}",
            a.status, a.lag, d.candidates
        );
        assert_eq!(a.status, CalStatus::Ambiguous);
        assert_eq!(a.to_report_entry().status, 2);
    }

    /// CA6: noise only → status 1 (not found); the global peak's SNR (model max 12.9 dB).
    #[test]
    fn ca6_noise_only_not_found() {
        let (a, d) = ca_run(&[]);
        eprintln!(
            "CA6: status {:?} global peak lag {:.0} snr {:.1} dB (model 12.9) cands {:?}",
            a.status, a.lag, a.snr_db, d.candidates
        );
        assert_eq!(a.status, CalStatus::NotFound);
        assert!(d.candidates.is_empty());
        assert!(a.snr_db < SNR_MIN_DB);
        assert_eq!(
            a.lag.fract(),
            0.0,
            "status 1 reports the unrefined global peak"
        );
        assert_eq!(
            a.to_report_entry().snr_db_x10,
            (a.snr_db * 10.0).round_ties_even() as u16
        );
    }

    /// (b) an arrival too weak for the 15 dB test is not found; one 3 ms apart within 6 dB is
    /// not ambiguous (only < 2 ms counts).
    #[test]
    fn classification_extras() {
        let (weak, _) = ca_run(&[(T0, 0.000_05)]);
        eprintln!(
            "weak arrival: status {:?} snr {:.1} dB",
            weak.status, weak.snr_db
        );
        assert_eq!(weak.status, CalStatus::NotFound);
        let (sep, d) = ca_run(&[(T0, 0.1), (T0 + 144.0, 0.1)]);
        assert_eq!(sep.status, CalStatus::Ok, "{:?}", d.candidates);
        assert!((sep.lag - T0).abs() <= 1.0);
    }

    /// (c) window edges: s0 is the exact ceiling (window start inclusive); lags 0 and W − 1
    /// are inside the window; an arrival wholly past the window input is not found.
    #[test]
    fn window_edges_half_open() {
        // Start exactly on a sample → that sample; 1 ns later → the next one.
        assert_eq!(window_s0(50_000, 0.0, 0), Some(0));
        assert_eq!(window_s0(50_000, -0.000_001, 0), Some(1)); // 1 ps later: next sample
        assert_eq!(window_s0(50_000, 0.000_001, 0), Some(0)); // 1 ps earlier: same sample
        assert_eq!(window_s0(50_001, 0.0, 0), Some(1)); // 1 µs = 0.048 samples → ceil 1
        assert_eq!(window_s0(50_000, 0.0, -20_833), Some(1)); // 0.99998 samples → 1
        assert_eq!(window_s0(50_000, 0.0, -20_834), Some(2)); // 1.00003 samples → 2
                                                              // TV11-scale values: (10 000 450 000 µs − θ)·48 000/10⁶ − first_ns·48/10⁶, exactly.
        let theta = 4_000_002_998.25;
        let first_ns = 6_000_000_000_000_i64;
        let s0 = window_s0(10_000_500_000, theta, first_ns).unwrap();
        let exact_num: i128 =
            (10_000_450_000_000_i128 - 4_000_002_998_250 - i128::from(first_ns)) * 48;
        let want =
            exact_num.div_euclid(1_000_000) + i128::from(exact_num.rem_euclid(1_000_000) != 0);
        assert_eq!(i128::from(s0), want);
        for (tau, want_lag) in [
            (0.0, 0.0),
            ((WINDOW_LAGS - 1) as f64, (WINDOW_LAGS - 1) as f64),
        ] {
            let (a, _) = ca_run(&[(tau, 0.1)]);
            eprintln!(
                "edge arrival at {tau}: status {:?} lag {:.3}",
                a.status, a.lag
            );
            assert_eq!(a.status, CalStatus::Ok);
            assert!((a.lag - want_lag).abs() <= 1.0);
        }
        let (past, _) = ca_run(&[((WINDOW_LAGS + CHIRP_SAMPLES) as f64, 0.1)]);
        assert_eq!(past.status, CalStatus::NotFound);
    }

    struct Speaker {
        dist_m: f64,
        play_lag_us: f64,
        gain: f64,
        refl: [(f64, f64); 3], // (delay µs, gain dB rel. direct)
    }

    /// (a) One capture with 6 chirps at their CalSchedule times, per-speaker acoustic delay
    /// (0.5-6 m), playback error, level, reflections (one stronger than the direct path),
    /// noise, a constant mic latency L_mic and a clock offset θ. The resulting CAL_RESULT
    /// offsets must match the ground truth within ±21 µs (1 sample), whatever L_mic and θ.
    #[test]
    fn l_mic_and_theta_cancel() {
        let speakers = [
            Speaker {
                dist_m: 0.5,
                play_lag_us: 0.0,
                gain: 1.0,
                refl: [(3_300.0, -7.0), (8_100.0, -10.0), (14_600.0, -15.0)],
            },
            Speaker {
                dist_m: 1.7,
                play_lag_us: 3_100.3,
                gain: 0.5,
                refl: [(4_000.0, 2.0), (9_000.0, -9.0), (17_000.0, -14.0)],
            },
            Speaker {
                dist_m: 2.9,
                play_lag_us: -2_200.7,
                gain: 0.25,
                refl: [(2_500.0, -4.0), (6_600.0, -11.0), (12_000.0, -18.0)],
            },
            Speaker {
                dist_m: 3.8,
                play_lag_us: 4_500.1,
                gain: 0.7,
                refl: [(5_200.0, -6.5), (10_400.0, -9.5), (21_000.0, -12.0)],
            },
            Speaker {
                dist_m: 5.0,
                play_lag_us: 900.9,
                gain: 0.1,
                refl: [(3_100.0, 1.0), (7_700.0, -8.0), (15_500.0, -13.0)],
            },
            Speaker {
                dist_m: 6.0,
                play_lag_us: -1_500.2,
                gain: 0.35,
                refl: [(6_000.0, -3.0), (11_000.0, -10.0), (19_000.0, -16.0)],
            },
        ];
        let e_true: Vec<f64> = speakers
            .iter()
            .map(|s| s.play_lag_us + s.dist_m / 343.0 * 1e6)
            .collect();
        let e_max = e_true.iter().copied().fold(f64::MIN, f64::max);
        let truth: Vec<f64> = e_true.iter().map(|e| e_max - e).collect();
        let mut worst: f64 = 0.0;
        for &theta in &[4_000_002_998.25, -1_234_567.5, 0.0] {
            for &l_mic in &[0.0, 12_345.6, 40_000.0, -20_000.0] {
                let cs = 10_000_000_000u64;
                let sched = CalSchedule::from_start(cs, 6).unwrap();
                let arm: Vec<(u8, u64)> =
                    (0..6u8).zip(sched.chirp_pts_us.iter().copied()).collect();
                let first_ns = (cs as i64 - 500_000) * 1000 - (theta * 1000.0) as i64;
                let len = 196_800usize; // 0.5 s pre-roll + 3.5 s + 0.1 s
                let mut r = XorShift64Star::new(0x5353_3531_4341_4C32);
                let mut cap: Vec<f64> = (0..len).map(|_| 0.002 * gauss(&mut r)).collect();
                for (i, s) in speakers.iter().enumerate() {
                    let arr_local_us = arm[i].1 as f64 + e_true[i] + l_mic - theta;
                    let pos = (arr_local_us * 1000.0 - first_ns as f64) * CAL_RATE_HZ / 1e9;
                    let copies = std::iter::once((0.0, 1.0))
                        .chain(s.refl.iter().map(|&(d, g)| (d * 0.048, db(g))));
                    for (dpos, g) in copies {
                        let p = pos + dpos;
                        let lo = p.floor().max(0.0) as usize;
                        for n in lo..(lo + CHIRP_SAMPLES + 2).min(len) {
                            cap[n] += 0.5 * s.gain * g * chirp_at(n as f64 - p);
                        }
                    }
                }
                let pcm = to_pcm16(&cap);
                let res = analyze_capture(&pcm, first_ns, theta, &arm).unwrap();
                for a in &res {
                    assert_eq!(a.status, CalStatus::Ok, "θ {theta} L_mic {l_mic}: {a:?}");
                }
                let report = cal_report(7, &res).unwrap();
                let ControlMsg::CalReport { entries, .. } = &report else {
                    unreachable!()
                };
                let back = ControlMsg::parse(
                    crate::envelope::Direction::PeerToHost,
                    report.msg_type(),
                    &report.encode().unwrap(),
                )
                .unwrap()
                .unwrap();
                assert_eq!(back, report);
                let old: Vec<(u8, i32)> = (0..6).map(|r| (r, 0)).collect();
                let out = offsets_from_report(&arm, entries, &old);
                for (i, (role, sr)) in out.iter().enumerate() {
                    assert_eq!(usize::from(*role), i);
                    assert_eq!(sr.status, 0);
                    let err = f64::from(sr.role_offset_us) - truth[i];
                    worst = worst.max(err.abs());
                    assert!(
                        err.abs() <= 21.0,
                        "θ {theta} L_mic {l_mic} role {i}: offset {} vs truth {:.1}",
                        sr.role_offset_us,
                        truth[i]
                    );
                }
            }
        }
        eprintln!("L_mic/θ cancellation: 12 cases × 6 speakers, worst |offset − truth| = {worst:.2} µs (tolerance 21 µs)");
    }

    /// (d) hostile inputs: errors, not panics; bounded work.
    #[test]
    fn hostile_inputs() {
        let mut an = CalAnalyzer::new();
        let slot = [(0u8, 50_000u64)];
        assert!(an.analyze(&[], 0, 0.0, &slot).is_err());
        assert!(an
            .analyze(&vec![0; CAL_MAX_SAMPLES + 1], 0, 0.0, &slot)
            .is_err());
        assert!(an.analyze(&vec![0; CAL_MAX_SAMPLES], 0, 0.0, &slot).is_ok());
        for th in [f64::NAN, f64::INFINITY, f64::NEG_INFINITY] {
            assert!(an.analyze(&[0; 100], 0, th, &slot).is_err());
        }
        for bad in [f32::NAN, f32::INFINITY, f32::NEG_INFINITY] {
            assert!(an.analyze_f32(&[0.0, bad, 0.0], 0, 0.0, &slot).is_err());
        }
        assert!(an.analyze(&[0; 100], 0, 0.0, &[]).is_err());
        assert!(an.analyze(&[0; 100], 0, 0.0, &[(0, 0); 7]).is_err());
        assert!(an.analyze(&[0; 100], 0, 0.0, &[(6, 0)]).is_err());
        // Extreme θ / timestamps / pts: not found, no panic.
        for (th, first, pts) in [
            (1e300, 0i64, 50_000u64),
            (-1e18, 0, 50_000),
            (0.0, i64::MIN, u64::MAX),
            (0.0, i64::MAX, 0),
            (1e15, i64::MIN, 0),
        ] {
            let r = an
                .analyze(&[1000; 4800], first, th, &[(0, pts), (5, pts)])
                .unwrap();
            for a in &r {
                assert_eq!(a.status, CalStatus::NotFound, "{th} {first} {pts}: {a:?}");
                let e = a.to_report_entry();
                assert_eq!(e.status, 1);
            }
        }
        // Short buffer, silence, full-scale square wave: no panic.
        for pcm in [
            vec![0i16; 10],
            vec![0i16; 30_000],
            (0..30_000)
                .map(|i| if i % 7 < 3 { 32_767 } else { -32_768 })
                .collect(),
        ] {
            let r = an
                .analyze(&pcm, 0, 0.0, &[(0, 50_000), (1, 550_000), (2, 1_050_000)])
                .unwrap();
            assert_eq!(r.len(), 3);
            for a in &r {
                let _ = a.to_report_entry();
            }
        }
        assert!(cal_report(1, &[]).is_err());
        assert_eq!(host_us_to_local_ns(5, 1e300), None);
        assert_eq!(
            host_us_to_local_ns(10_000_000, 4_000_000.5),
            Some(5_999_999_500)
        );
    }

    /// (e) determinism: two analysers on the same capture give bit-identical results.
    #[test]
    fn deterministic() {
        let pcm = ca_capture(&[(T0, 0.1), (T0 + 300.0, 0.05)]);
        let a = CalAnalyzer::new()
            .analyze(&pcm, 123_456_789, 42.125, &[(0, 50_000 + 42), (3, 60_000)])
            .unwrap();
        let b =
            analyze_capture(&pcm, 123_456_789, 42.125, &[(0, 50_000 + 42), (3, 60_000)]).unwrap();
        for (x, y) in a.iter().zip(&b) {
            assert_eq!(x.status, y.status);
            assert_eq!(x.lag.to_bits(), y.lag.to_bits());
            assert_eq!(x.snr_db.to_bits(), y.snr_db.to_bits());
            assert_eq!(
                x.arrival_host_us.map(f64::to_bits),
                y.arrival_host_us.map(f64::to_bits)
            );
        }
    }

    #[test]
    fn host_offsets_from_report() {
        let arm = [(0u8, 1_000_000u64), (2, 1_500_000), (4, 2_000_000)];
        let report = [
            CalReportEntry {
                role: 4,
                arrival_host_us: 2_010_000,
                snr_db_x10: 300,
                status: 0,
            },
            CalReportEntry {
                role: 0,
                arrival_host_us: 1_004_000,
                snr_db_x10: 300,
                status: 0,
            },
            CalReportEntry {
                role: 2,
                arrival_host_us: 1_501_000,
                snr_db_x10: 300,
                status: 2,
            }, // ambiguous → failed
            CalReportEntry {
                role: 5,
                arrival_host_us: 9,
                snr_db_x10: 0,
                status: 0,
            }, // not armed → ignored
        ];
        let out = offsets_from_report(&arm, &report, &[(2, 777)]);
        assert_eq!(
            out[0],
            (
                0,
                SlotResult {
                    role_offset_us: 6_000,
                    status: 0
                }
            )
        );
        assert_eq!(
            out[1],
            (
                2,
                SlotResult {
                    role_offset_us: 777,
                    status: 1
                }
            )
        );
        assert_eq!(
            out[2],
            (
                4,
                SlotResult {
                    role_offset_us: 0,
                    status: 0
                }
            )
        );
    }

    /// Runtime for a maximum-size capture (240 000 samples, 6 slots).
    #[test]
    fn runtime_max_capture() {
        let mut r = XorShift64Star::new(1);
        let pcm: Vec<i16> = (0..CAL_MAX_SAMPLES)
            .map(|_| (gauss(&mut r) * 300.0) as i16)
            .collect();
        let arm: Vec<(u8, u64)> = (0..6u8)
            .map(|i| (i, 600_000 + 500_000 * u64::from(i)))
            .collect();
        let t = std::time::Instant::now();
        let mut an = CalAnalyzer::new();
        let setup = t.elapsed();
        let t = std::time::Instant::now();
        let res = an.analyze(&pcm, 0, 0.0, &arm).unwrap();
        let el = t.elapsed();
        eprintln!(
            "runtime ({}): analyser setup {setup:?}, 6-slot analysis of {} samples {el:?}",
            if cfg!(debug_assertions) {
                "debug"
            } else {
                "release"
            },
            pcm.len()
        );
        assert_eq!(res.len(), 6);
    }
}
