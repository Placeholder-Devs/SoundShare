//! 140 Hz LR4 bass management (SPEC §12.3): with an LFE destination, mains are high-passed and
//! `LFE_out = sat(0.5 × LP(LFE_in + FL + FR + FC + SL + SR))` (fixed −6 dB, no +10 dB boost).
//! Without an LFE destination, bass management is forced off and `LFE_in × 0.70710678` is
//! added to FL and FR.

use super::biquad::Lr4;
use super::channels::Role;
use super::{Frame6, MINUS_3DB};
use crate::limits::{CROSSOVER_HZ, SAMPLE_RATE};

/// Bass management configuration.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BassConfig {
    /// SESSION_CONFIG `bass_mgmt`.
    pub bass_mgmt: bool,
    /// A peer holds role 3 (or the Linux host plays the LFE locally, §12.3 / O1).
    pub lfe_destination: bool,
}

/// Bass manager state (one LR4 high-pass per main channel, one low-pass for the LFE sum).
#[derive(Debug, Clone)]
pub struct BassManager {
    cfg: BassConfig,
    hp: [Lr4; 5],
    lp: Lr4,
    clips: u64,
}

const MAINS: [Role; 5] = [Role::FL, Role::FR, Role::FC, Role::SL, Role::SR];

impl BassManager {
    pub fn new(cfg: BassConfig) -> Self {
        let fc = f64::from(CROSSOVER_HZ);
        let fs = f64::from(SAMPLE_RATE);
        Self {
            cfg,
            hp: [Lr4::highpass(fc, fs); 5],
            lp: Lr4::lowpass(fc, fs),
            clips: 0,
        }
    }

    pub fn config(&self) -> BassConfig {
        self.cfg
    }

    /// Clips counted by `sat` on `LFE_out`.
    pub fn clips(&self) -> u64 {
        self.clips
    }

    /// Whether this config runs any DSP (i.e. the integer bit-exact path is not possible).
    pub fn is_active(&self) -> bool {
        // No LFE destination folds LFE into FL/FR, which is arithmetic too.
        self.cfg.bass_mgmt || !self.cfg.lfe_destination
    }

    fn sat(&mut self, x: f64) -> f64 {
        let hi = 1.0 - f64::EPSILON;
        if x >= 1.0 {
            self.clips += 1;
            hi
        } else if x < -1.0 {
            self.clips += 1;
            -1.0
        } else {
            x
        }
    }

    /// Processes one frame in wire order.
    pub fn process(&mut self, f: &Frame6) -> Frame6 {
        let mut out = *f;
        if !self.cfg.lfe_destination {
            let l = f[Role::LFE.index()] * MINUS_3DB;
            out[Role::FL.index()] += l;
            out[Role::FR.index()] += l;
            out[Role::LFE.index()] = 0.0;
            return out;
        }
        if !self.cfg.bass_mgmt {
            return out; // LFE_out = LFE_in
        }
        let mut sum = f[Role::LFE.index()];
        for (i, r) in MAINS.iter().enumerate() {
            let x = f[r.index()];
            sum += x;
            if let Some(h) = self.hp.get_mut(i) {
                out[r.index()] = h.process(x);
            }
        }
        let lfe = 0.5 * self.lp.process(sum);
        out[Role::LFE.index()] = self.sat(lfe);
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn modes() {
        let f = [0.1, 0.2, 0.3, 0.4, 0.5, 0.6];
        // No LFE destination: fold LFE into FL/FR.
        let mut b = BassManager::new(BassConfig {
            bass_mgmt: true,
            lfe_destination: false,
        });
        let o = b.process(&f);
        assert!((o[0] - (0.1 + 0.4 * MINUS_3DB)).abs() < 1e-15);
        assert!((o[1] - (0.2 + 0.4 * MINUS_3DB)).abs() < 1e-15);
        assert_eq!((o[2], o[4], o[5]), (0.3, 0.5, 0.6));
        // bass_mgmt = 0 with an LFE peer: pass-through.
        let mut b = BassManager::new(BassConfig {
            bass_mgmt: false,
            lfe_destination: true,
        });
        assert_eq!(b.process(&f), f);
        assert!(!b.is_active());
    }

    #[test]
    fn dc_goes_to_lfe_at_minus_6db() {
        let mut b = BassManager::new(BassConfig {
            bass_mgmt: true,
            lfe_destination: true,
        });
        let f = [0.1, 0.1, 0.0, 0.0, 0.0, 0.0];
        let mut o = [0.0; 6];
        for _ in 0..48_000 {
            o = b.process(&f);
        }
        // Steady DC: mains high-passed to ~0, LFE = 0.5 × (0.2).
        assert!(o[0].abs() < 1e-6 && o[1].abs() < 1e-6);
        assert!((o[3] - 0.1).abs() < 1e-6, "lfe {}", o[3]);
        // Saturation counts clips.
        let hot = [1.0, 1.0, 1.0, 1.0, 1.0, 1.0];
        for _ in 0..48_000 {
            o = b.process(&hot);
        }
        assert!(o[3] < 1.0);
        assert!(b.clips() > 0);
    }
}
