//! Crate-internal least-squares clock fit shared by the capture-side corrector (SPEC §8.7) and
//! the PLL seeding (§11.2.1): frame position vs CLOCK_MONOTONIC.
//!
//! Shared: monotonicity check, minimum-interval acceptance, the §8.7 outlier rule, window and
//! `max_points` eviction, and the slope. Not shared: intercept/anchor/phase logic.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::VecDeque;

use crate::error::{Error, Result};

/// Consecutive outlier rejections after which the fit restarts from the newest point (the
/// clock really moved, or every point disagrees with a stale fit).
pub(crate) const REFIT_AFTER_REJECTS: u32 = 5;

/// Default span below which outlier residuals use the nominal slope (§8.7 `min_span_s`).
pub(crate) const DEFAULT_SLOPE_MIN_SPAN_S: f64 = 1.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
struct Point {
    t_ns: i64,
    f: u64,
}

/// Least-squares `frame_pos = a + b·t` over a sliding window.
#[derive(Debug, Clone)]
pub(crate) struct LinearClockFit {
    window_ns: i128,
    max_points: usize,
    min_interval_ns: i128,
    outlier_us: f64,
    nominal: f64,
    slope_min_span_s: f64,
    points: VecDeque<Point>,
    ref_ns: i64,
    ref_f: u64,
    last_accepted: Option<Point>,
    consec_rejects: u32,
    rejected: u64,
    restarts: u64,
    // Cached fit.
    xm: f64,
    ym: f64,
    slope: Option<f64>,
    span_s: f64,
}

impl LinearClockFit {
    pub(crate) fn new(
        window_s: f64,
        max_points: usize,
        min_interval_ms: u32,
        outlier_us: f64,
        nominal_rate_hz: u32,
    ) -> Self {
        let window_ns = if window_s.is_finite() && window_s > 0.0 {
            (window_s * 1e9) as i128
        } else {
            0
        };
        Self {
            window_ns,
            max_points: max_points.max(2),
            min_interval_ns: i128::from(min_interval_ms) * 1_000_000,
            outlier_us: if outlier_us.is_finite() && outlier_us > 0.0 {
                outlier_us
            } else {
                f64::INFINITY
            },
            nominal: f64::from(nominal_rate_hz.max(1)),
            slope_min_span_s: DEFAULT_SLOPE_MIN_SPAN_S,
            points: VecDeque::with_capacity(max_points.max(2)),
            ref_ns: 0,
            ref_f: 0,
            last_accepted: None,
            consec_rejects: 0,
            rejected: 0,
            restarts: 0,
            xm: 0.0,
            ym: 0.0,
            slope: None,
            span_s: 0.0,
        }
    }

    /// Until the points span this, outlier residuals are measured against an intercept-only fit
    /// with the nominal slope (§8.7 `min_span_s`).
    pub(crate) fn set_slope_min_span_s(&mut self, s: f64) {
        if s.is_finite() && s > 0.0 {
            self.slope_min_span_s = s;
        }
    }

    fn rel_s(&self, t_ns: i64) -> f64 {
        (i128::from(t_ns) - i128::from(self.ref_ns)) as f64 * 1e-9
    }

    /// Slope used for outlier residuals: LS once the span reaches the minimum, else nominal.
    fn residual_slope(&self) -> f64 {
        match self.slope {
            Some(b) if self.span_s >= self.slope_min_span_s => b,
            _ => self.nominal,
        }
    }

    /// Fitted frame position at `t_ns` using slope `b` through the centroid. `None` without
    /// points.
    pub(crate) fn eval_with_slope(&self, t_ns: i64, b: f64) -> Option<f64> {
        self.eval_rel_with_slope(self.rel_s(t_ns), b)
    }

    /// As [`Self::eval_with_slope`], for a time given relative to [`Self::rel_time_s`]'s origin.
    pub(crate) fn eval_rel_with_slope(&self, x_s: f64, b: f64) -> Option<f64> {
        if self.points.is_empty() {
            return None;
        }
        Some(self.ref_f as f64 + self.ym + b * (x_s - self.xm))
    }

    /// Seconds from the fit's internal time origin to `t_ns`.
    pub(crate) fn rel_time_s(&self, t_ns: i64) -> f64 {
        self.rel_s(t_ns)
    }

    /// `Ok(true)`: accepted. `Ok(false)`: skipped (minimum interval) or rejected (outlier).
    /// `Err(InvalidArg)`: either value went backwards vs the last accepted point; state unchanged.
    pub(crate) fn observe(&mut self, frame_pos: u64, mono_ns: i64) -> Result<bool> {
        if let Some(l) = self.last_accepted {
            if frame_pos < l.f || mono_ns < l.t_ns {
                return Err(Error::InvalidArg("capture timestamp went backwards"));
            }
            if i128::from(mono_ns) - i128::from(l.t_ns) < self.min_interval_ns {
                return Ok(false);
            }
        }
        if self.points.is_empty() {
            self.ref_ns = mono_ns;
            self.ref_f = frame_pos;
        } else {
            let b = self.residual_slope();
            let fx = self.eval_with_slope(mono_ns, b).unwrap_or(frame_pos as f64);
            let resid_us = (frame_pos as f64 - fx) / b * 1e6;
            if !resid_us.is_finite() || resid_us.abs() > self.outlier_us {
                self.rejected = self.rejected.saturating_add(1);
                self.consec_rejects = self.consec_rejects.saturating_add(1);
                if self.consec_rejects < REFIT_AFTER_REJECTS {
                    return Ok(false);
                }
                // Rule 2 restart: the 5th rejected point becomes the first point.
                self.points.clear();
                self.restarts = self.restarts.saturating_add(1);
            }
        }
        self.consec_rejects = 0;
        let pt = Point {
            t_ns: mono_ns,
            f: frame_pos,
        };
        self.points.push_back(pt);
        self.last_accepted = Some(pt);
        while let Some(front) = self.points.front() {
            let old = i128::from(mono_ns) - i128::from(front.t_ns) > self.window_ns;
            if old || self.points.len() > self.max_points {
                self.points.pop_front();
            } else {
                break;
            }
        }
        self.refit();
        Ok(true)
    }

    fn refit(&mut self) {
        let n = self.points.len();
        self.slope = None;
        self.span_s = 0.0;
        if n == 0 {
            return;
        }
        let xs: Vec<f64> = self.points.iter().map(|p| self.rel_s(p.t_ns)).collect();
        let ys: Vec<f64> = self
            .points
            .iter()
            .map(|p| p.f.saturating_sub(self.ref_f) as f64)
            .collect();
        let nf = n as f64;
        self.xm = xs.iter().sum::<f64>() / nf;
        self.ym = ys.iter().sum::<f64>() / nf;
        self.span_s = xs.last().copied().unwrap_or(0.0) - xs.first().copied().unwrap_or(0.0);
        if n >= 2 {
            let (mut sxx, mut sxy) = (0.0, 0.0);
            for (x, y) in xs.iter().zip(&ys) {
                sxx += (x - self.xm) * (x - self.xm);
                sxy += (x - self.xm) * (y - self.ym);
            }
            let b = sxy / sxx;
            if sxx > 0.0 && b.is_finite() && b > 0.0 {
                self.slope = Some(b);
            }
        }
    }

    /// LS slope in frames/s; `None` with fewer than 2 points.
    pub(crate) fn rate_hz(&self) -> Option<f64> {
        self.slope
    }

    pub(crate) fn span_s(&self) -> f64 {
        self.span_s
    }

    pub(crate) fn len(&self) -> usize {
        self.points.len()
    }

    /// Outlier rejections so far.
    pub(crate) fn rejected(&self) -> u64 {
        self.rejected
    }

    /// Rule 2 (5-consecutive-outlier) restarts so far.
    pub(crate) fn restarts(&self) -> u64 {
        self.restarts
    }

    /// The last accepted point `(frame_pos, mono_ns)`.
    pub(crate) fn last_accepted(&self) -> Option<(u64, i64)> {
        self.last_accepted.map(|p| (p.f, p.t_ns))
    }

    /// Restarts the fit from `pts` (caller-validated, strictly increasing). Used by the
    /// capture-side rule 5 recovery; does not touch the rule 2 counters.
    pub(crate) fn restart_with(&mut self, pts: &[(u64, i64)]) {
        self.points.clear();
        self.consec_rejects = 0;
        self.last_accepted = None;
        for (i, &(f, t)) in pts.iter().enumerate() {
            if i == 0 {
                self.ref_ns = t;
                self.ref_f = f;
            }
            let pt = Point { t_ns: t, f };
            self.points.push_back(pt);
            self.last_accepted = Some(pt);
        }
        while self.points.len() > self.max_points {
            self.points.pop_front();
        }
        self.refit();
    }

    /// Forget every point (counters are kept). Used by the PLL seeding (§11.2.1).
    pub(crate) fn clear(&mut self) {
        self.points.clear();
        self.last_accepted = None;
        self.consec_rejects = 0;
        self.refit();
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    #[test]
    fn slope_interval_window_and_backwards() {
        let mut f = LinearClockFit::new(10.0, 128, 50, 2_000.0, 48_000);
        assert_eq!(f.rate_hz(), None);
        // 48 048 frames/s (+1000 ppm), exact.
        for k in 0..400i64 {
            let t = 1_000_000_000 + k * 50_000_000;
            let fr = (48_048.0 * (k as f64 * 0.05)).round() as u64;
            assert!(f.observe(fr, t).unwrap());
        }
        assert!((f.rate_hz().unwrap() - 48_048.0).abs() < 0.01);
        assert!(f.len() <= 128);
        assert!(f.span_s() <= 10.0 + 1e-9);
        // Minimum interval: skipped, not an error.
        let last_t = 1_000_000_000 + 399 * 50_000_000;
        assert!(!f.observe(u64::MAX / 2, last_t + 1).unwrap());
        // Backwards → InvalidArg, state unchanged.
        let before = (f.len(), f.rate_hz(), f.span_s());
        assert!(f.observe(0, last_t + 100_000_000).is_err());
        assert!(f.observe(u64::MAX, last_t - 1).is_err());
        assert_eq!(before, (f.len(), f.rate_hz(), f.span_s()));
        // Outlier (5 ms) rejected and counted.
        let fr = (48_048.0_f64 * (400.0 * 0.05)).round() as u64;
        assert!(!f.observe(fr, last_t + 50_000_000 + 5_000_000).unwrap());
        assert_eq!(f.rejected(), 1);
        assert!(f.observe(fr, last_t + 50_000_000).unwrap());
        f.clear();
        assert_eq!((f.len(), f.rate_hz()), (0, None));
    }

    #[test]
    fn persistent_disagreement_restarts_the_fit() {
        let mut f = LinearClockFit::new(10.0, 128, 100, 2_000.0, 48_000);
        for k in 0..20u64 {
            f.observe(k * 4_800, (k * 100_000_000) as i64).unwrap();
        }
        // The clock jumps by 50 ms: 4 rejections, then the 5th restarts the fit.
        let mut accepted = Vec::new();
        for k in 20..25u64 {
            accepted.push(
                f.observe(k * 4_800, (k * 100_000_000 + 50_000_000) as i64)
                    .unwrap(),
            );
        }
        assert_eq!(accepted, vec![false, false, false, false, true]);
        assert_eq!(f.len(), 1);
    }
}
