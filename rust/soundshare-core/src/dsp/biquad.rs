//! RBJ Butterworth biquads (Q = 1/√2), Direct Form I with f64 state, and the 4th-order
//! Linkwitz-Riley crossover = two identical cascaded biquads (SPEC §12.3, TV8).

/// Normalized biquad coefficients: `y = b0x + b1x1 + b2x2 − a1y1 − a2y2`.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct BiquadCoeffs {
    pub b0: f64,
    pub b1: f64,
    pub b2: f64,
    pub a1: f64,
    pub a2: f64,
}

impl BiquadCoeffs {
    fn rbj(fc: f64, fs: f64) -> (f64, f64, f64) {
        let w0 = 2.0 * core::f64::consts::PI * fc / fs;
        let q = core::f64::consts::FRAC_1_SQRT_2;
        let alpha = w0.sin() / (2.0 * q);
        (w0.cos(), alpha, 1.0 + alpha)
    }

    /// RBJ low-pass, Q = 1/√2.
    pub fn lowpass(fc: f64, fs: f64) -> Self {
        let (c, alpha, a0) = Self::rbj(fc, fs);
        Self {
            b0: (1.0 - c) / 2.0 / a0,
            b1: (1.0 - c) / a0,
            b2: (1.0 - c) / 2.0 / a0,
            a1: -2.0 * c / a0,
            a2: (1.0 - alpha) / a0,
        }
    }

    /// RBJ high-pass, Q = 1/√2.
    pub fn highpass(fc: f64, fs: f64) -> Self {
        let (c, alpha, a0) = Self::rbj(fc, fs);
        Self {
            b0: (1.0 + c) / 2.0 / a0,
            b1: -(1.0 + c) / a0,
            b2: (1.0 + c) / 2.0 / a0,
            a1: -2.0 * c / a0,
            a2: (1.0 - alpha) / a0,
        }
    }
}

/// Direct Form I biquad.
#[derive(Debug, Clone, Copy)]
pub struct Biquad {
    c: BiquadCoeffs,
    x1: f64,
    x2: f64,
    y1: f64,
    y2: f64,
}

impl Biquad {
    pub fn new(c: BiquadCoeffs) -> Self {
        Self {
            c,
            x1: 0.0,
            x2: 0.0,
            y1: 0.0,
            y2: 0.0,
        }
    }

    #[inline]
    pub fn process(&mut self, x: f64) -> f64 {
        let c = &self.c;
        let y = c.b0 * x + c.b1 * self.x1 + c.b2 * self.x2 - c.a1 * self.y1 - c.a2 * self.y2;
        self.x2 = self.x1;
        self.x1 = x;
        self.y2 = self.y1;
        self.y1 = y;
        y
    }

    pub fn reset(&mut self) {
        self.x1 = 0.0;
        self.x2 = 0.0;
        self.y1 = 0.0;
        self.y2 = 0.0;
    }
}

/// LR4 = two identical cascaded Butterworth biquads.
#[derive(Debug, Clone, Copy)]
pub struct Lr4 {
    s1: Biquad,
    s2: Biquad,
}

impl Lr4 {
    pub fn lowpass(fc: f64, fs: f64) -> Self {
        let c = BiquadCoeffs::lowpass(fc, fs);
        Self {
            s1: Biquad::new(c),
            s2: Biquad::new(c),
        }
    }
    pub fn highpass(fc: f64, fs: f64) -> Self {
        let c = BiquadCoeffs::highpass(fc, fs);
        Self {
            s1: Biquad::new(c),
            s2: Biquad::new(c),
        }
    }
    #[inline]
    pub fn process(&mut self, x: f64) -> f64 {
        self.s2.process(self.s1.process(x))
    }
    pub fn reset(&mut self) {
        self.s1.reset();
        self.s2.reset();
    }
}

#[cfg(test)]
#[allow(clippy::excessive_precision)]
mod tests {
    use super::*;

    fn rel(a: f64, b: f64) -> f64 {
        ((a - b) / b).abs()
    }

    /// TV8: LR4 140 Hz @ 48 kHz coefficients and impulse responses (1e-12 relative).
    #[test]
    fn tv8_lr4_coefficients_and_impulses() {
        let lp = BiquadCoeffs::lowpass(140.0, 48_000.0);
        let hp = BiquadCoeffs::highpass(140.0, 48_000.0);
        let tol = 1e-12;
        assert!(rel(lp.b0, 8.2883843987261276e-05) < tol);
        assert!(rel(lp.b1, 0.00016576768797452255) < tol);
        assert!(rel(lp.b2, 8.2883843987261276e-05) < tol);
        assert!(rel(hp.b0, 0.98712518667153004) < tol);
        assert!(rel(hp.b1, -1.9742503733430601) < tol);
        assert!(rel(hp.b2, 0.98712518667153004) < tol);
        for c in [lp, hp] {
            assert!(rel(c.a1, -1.9740846056550854) < tol);
            assert!(rel(c.a2, 0.97441614103103436) < tol);
        }
        let want_lp = [
            6.8697315941046673e-09,
            5.4601789146227457e-08,
            2.1663612472693274e-07,
            5.9003051003387951e-07,
        ];
        let want_hp = [
            0.97441613416130302,
            -0.050504756745674895,
            -0.049187587553377599,
            -0.047888024783938637,
        ];
        let mut f = Lr4::lowpass(140.0, 48_000.0);
        let mut g = Lr4::highpass(140.0, 48_000.0);
        for n in 0..4 {
            let x = if n == 0 { 1.0 } else { 0.0 };
            let (y, z) = (f.process(x), g.process(x));
            assert!(rel(y, want_lp[n]) < tol, "LP y[{n}] = {y:e}");
            assert!(rel(z, want_hp[n]) < tol, "HP y[{n}] = {z:e}");
        }
    }

    #[test]
    fn lr4_sums_to_allpass_magnitude() {
        // LP + HP of an LR4 pair is all-pass: a 140 Hz sine keeps its amplitude.
        let mut lp = Lr4::lowpass(140.0, 48_000.0);
        let mut hp = Lr4::highpass(140.0, 48_000.0);
        let w = 2.0 * core::f64::consts::PI * 140.0 / 48_000.0;
        let mut peak: f64 = 0.0;
        for n in 0..96_000 {
            let x = (w * n as f64).sin();
            let y = lp.process(x) + hp.process(x);
            if n > 48_000 {
                peak = peak.max(y.abs());
            }
        }
        assert!((peak - 1.0).abs() < 1e-3, "peak {peak}");
    }
}
