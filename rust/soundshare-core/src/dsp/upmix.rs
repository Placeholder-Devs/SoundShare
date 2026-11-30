//! Virtual 5.1 upmix for 2-channel sources (SPEC §12.4):
//! `M = 0.5(L+R)`, `S = 0.5(L−R)`, `FL = L`, `FR = R`, `FC = 0.70710678·M`,
//! `LFE_in = bass_mgmt ? 0 : LP_LR4(M)`, `SL = 0.70710678·delay_480(LP1_7000(S))`, `SR = −SL`.

use super::biquad::Lr4;
use super::{Frame6, MINUS_3DB};
use crate::limits::{CROSSOVER_HZ, SAMPLE_RATE};

/// 10 ms ambience delay at 48 kHz.
pub const AMBIENCE_DELAY: usize = 480;

/// Stereo → 6-channel upmixer.
#[derive(Debug, Clone)]
pub struct Upmixer {
    bass_mgmt: bool,
    lfe_lp: Lr4,
    a: f64,
    lp1: f64,
    delay: Vec<f64>,
    di: usize,
}

impl Upmixer {
    pub fn new(bass_mgmt: bool) -> Self {
        Self {
            bass_mgmt,
            lfe_lp: Lr4::lowpass(f64::from(CROSSOVER_HZ), f64::from(SAMPLE_RATE)),
            a: 1.0 - (-2.0 * core::f64::consts::PI * 7000.0 / f64::from(SAMPLE_RATE)).exp(),
            lp1: 0.0,
            delay: vec![0.0; AMBIENCE_DELAY],
            di: 0,
        }
    }

    /// One-pole coefficient `a = 1 − exp(−2π·7000/48000)`.
    pub fn lp1_coeff(&self) -> f64 {
        self.a
    }

    pub fn process(&mut self, l: f64, r: f64) -> Frame6 {
        let m = 0.5 * (l + r);
        let s = 0.5 * (l - r);
        let lfe = if self.bass_mgmt {
            0.0
        } else {
            self.lfe_lp.process(m)
        };
        self.lp1 += self.a * (s - self.lp1);
        let delayed = self.delay.get(self.di).copied().unwrap_or(0.0);
        if let Some(slot) = self.delay.get_mut(self.di) {
            *slot = self.lp1;
        }
        self.di = (self.di + 1) % AMBIENCE_DELAY;
        let sl = MINUS_3DB * delayed;
        [l, r, MINUS_3DB * m, lfe, sl, -sl]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn upmix_equations() {
        let mut u = Upmixer::new(true);
        assert!(
            (u.lp1_coeff() - (1.0 - (-2.0 * std::f64::consts::PI * 7000.0 / 48_000.0).exp())).abs()
                < 1e-15
        );
        // Impulse on L only: S path arrives exactly 480 samples later, SR = −SL.
        let mut frames = Vec::new();
        for n in 0..600 {
            let l = if n == 0 { 1.0 } else { 0.0 };
            frames.push(u.process(l, 0.0));
        }
        assert_eq!(frames[0][0], 1.0);
        assert_eq!(frames[0][1], 0.0);
        assert!((frames[0][2] - MINUS_3DB * 0.5).abs() < 1e-15);
        assert_eq!(frames[0][3], 0.0); // bass_mgmt → LFE_in = 0
        for f in &frames[..480] {
            assert_eq!(f[4], 0.0);
        }
        let a = u.lp1_coeff();
        assert!((frames[480][4] - MINUS_3DB * a * 0.5).abs() < 1e-15);
        for f in &frames {
            assert_eq!(f[5], -f[4]);
        }
        // Mono-compatible input (L = R) has no ambience.
        let mut u = Upmixer::new(false);
        for _ in 0..2000 {
            let f = u.process(0.3, 0.3);
            assert_eq!(f[4], 0.0);
        }
        let f = u.process(0.3, 0.3);
        assert!((f[3] - 0.3).abs() < 1e-3, "LFE_in = LP(M) settles to DC");
    }
}
