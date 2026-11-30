//! Polyphase windowed-sinc fractional resampler (SPEC §11.2): ≥ 32 taps, ≥ 256 phases with
//! linear interpolation between phases (cubic/Hermite are not acceptable). Used for the peer
//! drift PLL (`r ∈ [0.999, 1.001]`) and, with a scaled cutoff, for host source SRC to 48 kHz.
//! Allocation-free per sample once constructed.

use std::sync::Arc;

/// Default tap count (per phase).
pub const DEFAULT_TAPS: usize = 64;
/// Default phase count.
pub const DEFAULT_PHASES: usize = 512;
/// Default cutoff as a fraction of the input sample rate.
pub const DEFAULT_CUTOFF: f64 = 0.45;
/// Default Kaiser β (≈ 100 dB stop-band).
pub const DEFAULT_BETA: f64 = 10.0;

fn bessel_i0(x: f64) -> f64 {
    let mut sum = 1.0;
    let mut term = 1.0;
    let q = x * x / 4.0;
    for k in 1..200 {
        term *= q / (k as f64 * k as f64);
        sum += term;
        if term < sum * 1e-17 {
            break;
        }
    }
    sum
}

/// Precomputed `(phases + 1) × taps` kernel table, rows normalized to unity DC gain.
#[derive(Debug, Clone)]
pub struct SincTable {
    taps: usize,
    phases: usize,
    coeffs: Vec<f64>,
}

impl SincTable {
    /// `cutoff` is a fraction of the input rate (0 < cutoff ≤ 0.5).
    pub fn new(taps: usize, phases: usize, cutoff: f64, beta: f64) -> Self {
        let taps = taps.max(4) & !1;
        let phases = phases.max(1);
        let half = taps as f64 / 2.0;
        let i0b = bessel_i0(beta);
        let mut coeffs = vec![0.0; (phases + 1) * taps];
        for p in 0..=phases {
            let frac = p as f64 / phases as f64;
            let row = &mut coeffs[p * taps..(p + 1) * taps];
            for (j, c) in row.iter_mut().enumerate() {
                // Distance of input sample j from the interpolation point.
                let d = j as f64 + 1.0 - half - frac;
                let x = 2.0 * cutoff * d;
                let sinc = if x.abs() < 1e-12 {
                    1.0
                } else {
                    (core::f64::consts::PI * x).sin() / (core::f64::consts::PI * x)
                };
                let r = d / half;
                let w = if r.abs() >= 1.0 {
                    0.0
                } else {
                    bessel_i0(beta * (1.0 - r * r).sqrt()) / i0b
                };
                *c = 2.0 * cutoff * sinc * w;
            }
            let sum: f64 = row.iter().sum();
            if sum.abs() > 1e-12 {
                for c in row.iter_mut() {
                    *c /= sum;
                }
            }
        }
        Self {
            taps,
            phases,
            coeffs,
        }
    }

    /// The default PLL kernel (64 taps, 512 phases, 0.45·fs cutoff, Kaiser β = 10).
    pub fn default_pll() -> Self {
        Self::new(DEFAULT_TAPS, DEFAULT_PHASES, DEFAULT_CUTOFF, DEFAULT_BETA)
    }

    /// Kernel for a nominal input/output ratio `r` (> 1 means downsampling): cutoff and length
    /// scale by `max(1, r)` so the anti-alias band stays below the output Nyquist.
    pub fn for_ratio(r: f64) -> Self {
        let s = r.max(1.0);
        let taps = (DEFAULT_TAPS as f64 * s).ceil() as usize;
        Self::new(taps, DEFAULT_PHASES, DEFAULT_CUTOFF / s, DEFAULT_BETA)
    }

    pub fn taps(&self) -> usize {
        self.taps
    }
    pub fn phases(&self) -> usize {
        self.phases
    }
}

/// Streaming single-channel resampler. `ratio` = input samples consumed per output sample.
#[derive(Debug, Clone)]
pub struct Resampler {
    table: Arc<SincTable>,
    hist: Vec<f64>,
    w: usize,
    frac: f64,
}

impl Resampler {
    pub fn new(table: Arc<SincTable>) -> Self {
        let t = table.taps;
        Self {
            table,
            hist: vec![0.0; 2 * t],
            w: 0,
            frac: 0.0,
        }
    }

    /// Default PLL resampler.
    pub fn default_pll() -> Self {
        Self::new(Arc::new(SincTable::default_pll()))
    }

    pub fn taps(&self) -> usize {
        self.table.taps
    }

    /// Current fractional position in [0, 1).
    pub fn frac(&self) -> f64 {
        self.frac
    }

    /// Sets the fractional position (clamped to [0, 1)). Lets several channel resamplers share
    /// one externally tracked phase (`capture_clock`, SPEC §8.7).
    pub fn set_frac(&mut self, frac: f64) {
        self.frac = if frac.is_finite() {
            frac.clamp(0.0, 1.0 - f64::EPSILON)
        } else {
            0.0
        };
    }

    /// The shared kernel table.
    pub fn table(&self) -> &Arc<SincTable> {
        &self.table
    }

    /// The interpolation point of [`Self::current`] lies this many input samples before the
    /// newest pushed sample (`taps/2 − frac`).
    pub fn center_lag(&self) -> f64 {
        self.table.taps as f64 / 2.0 - self.frac
    }

    /// Pushes one input sample into the history.
    pub fn push(&mut self, x: f64) {
        let t = self.table.taps;
        if let Some(s) = self.hist.get_mut(self.w) {
            *s = x;
        }
        if let Some(s) = self.hist.get_mut(self.w + t) {
            *s = x;
        }
        self.w = (self.w + 1) % t;
    }

    /// Interpolated output at the current fractional position (no advance).
    pub fn current(&self) -> f64 {
        let t = self.table.taps;
        let ph = self.table.phases;
        let pf = self.frac * ph as f64;
        let p = (pf.floor() as usize).min(ph - 1);
        let a = pf - p as f64;
        let row0 = self.table.coeffs.get(p * t..(p + 1) * t).unwrap_or(&[]);
        let row1 = self
            .table
            .coeffs
            .get((p + 1) * t..(p + 2) * t)
            .unwrap_or(&[]);
        let window = self.hist.get(self.w..self.w + t).unwrap_or(&[]);
        let mut acc0 = 0.0;
        let mut acc1 = 0.0;
        for ((x, c0), c1) in window.iter().zip(row0).zip(row1) {
            acc0 += x * c0;
            acc1 += x * c1;
        }
        acc0 + a * (acc1 - acc0)
    }

    /// Produces one output sample, then advances by `ratio`, pulling input as needed.
    pub fn next_sample(&mut self, ratio: f64, pull: &mut impl FnMut() -> f64) -> f64 {
        let y = self.current();
        self.frac += ratio;
        while self.frac >= 1.0 {
            self.frac -= 1.0;
            let x = pull();
            self.push(x);
        }
        y
    }

    /// Fills `out`, pulling input samples through `pull`.
    pub fn process(&mut self, ratio: f64, out: &mut [f32], mut pull: impl FnMut() -> f64) {
        for o in out.iter_mut() {
            *o = self.next_sample(ratio, &mut pull) as f32;
        }
    }
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::needless_range_loop
)]
mod tests {
    use super::*;

    /// Least-squares fit of `a·sin + b·cos + c` at a known frequency; returns residual RMS.
    fn residual_rms(y: &[f64], w: f64) -> (f64, f64) {
        // Normal equations for 3 unknowns.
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
        // Solve with Gaussian elimination.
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
        (
            (e2 / y.len() as f64).sqrt(),
            (v[0] * v[0] + v[1] * v[1]).sqrt(),
        )
    }

    fn thd_n_dbfs(ratio: f64) -> (f64, f64) {
        let amp = 10f64.powf(-1.0 / 20.0); // −1 dBFS
        let f = 1000.0;
        let mut r = Resampler::default_pll();
        let mut n_in = 0u64;
        let mut pull = || {
            let x = amp * (2.0 * core::f64::consts::PI * f * n_in as f64 / 48_000.0).sin();
            n_in += 1;
            x
        };
        // Warm up past the kernel, then measure 0.5 s.
        for _ in 0..200 {
            r.next_sample(ratio, &mut pull);
        }
        let y: Vec<f64> = (0..24_000)
            .map(|_| r.next_sample(ratio, &mut pull))
            .collect();
        let w = 2.0 * core::f64::consts::PI * f * ratio / 48_000.0;
        let (rms, a) = residual_rms(&y, w);
        (20.0 * (rms / core::f64::consts::FRAC_1_SQRT_2).log10(), a)
    }

    /// SPEC §11.2: THD+N ≤ −100 dBFS for a 1 kHz −1 dBFS sine at r = 1.0005.
    #[test]
    fn thd_n_meets_spec_at_1_0005() {
        let (db, a) = thd_n_dbfs(1.0005);
        eprintln!("THD+N at r = 1.0005: {db:.1} dBFS");
        assert!(db <= -100.0, "THD+N {db:.1} dBFS");
        assert!((a - 10f64.powf(-1.0 / 20.0)).abs() < 1e-3, "amplitude {a}");
        for r in [0.999, 1.0, 1.001] {
            let (db, _) = thd_n_dbfs(r);
            assert!(db <= -100.0, "r {r}: THD+N {db:.1} dBFS");
        }
    }

    #[test]
    fn table_meets_minimums_and_unity_ratio_is_a_delay() {
        let t = SincTable::default_pll();
        assert!(t.taps() >= 32 && t.phases() >= 256);
        let mut r = Resampler::new(Arc::new(t));
        let w = 2.0 * core::f64::consts::PI * 1000.0 / 48_000.0;
        let mut k = 0i64;
        let mut pull = || {
            let x = (w * k as f64).sin();
            k += 1;
            x
        };
        // Output n is computed after n pushes (newest = x[n − 1]); with frac = 0 the
        // interpolation point is x[n − 1 − 32].
        let ys: Vec<f64> = (0..400).map(|_| r.next_sample(1.0, &mut pull)).collect();
        assert_eq!(r.center_lag(), 32.0);
        for (n, y) in ys.iter().enumerate().skip(100) {
            let expect = (w * (n as f64 - 33.0)).sin();
            assert!((y - expect).abs() < 1e-4, "n {n}: {y} vs {expect}");
        }
    }

    #[test]
    fn downsampling_table_scales() {
        let t = SincTable::for_ratio(2.0);
        assert_eq!(t.taps(), 128);
        let t = SincTable::for_ratio(0.91875);
        assert_eq!(t.taps(), 64);
    }
}
