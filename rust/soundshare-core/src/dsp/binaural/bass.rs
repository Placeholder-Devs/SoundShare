//! Stereo low-shelf bass boost for the binaural output bus.

use core::f64::consts::PI;

/// Shelf corner frequency.
pub const BASS_SHELF_HZ: f64 = 100.0;
pub const MAX_BASS_BOOST_DB: f32 = 12.0;
/// Largest gain change applied per processed block, so slider moves ramp without zipper noise
/// (1 dB per 256-sample block = 0 -> 12 dB in ~64 ms at 48 kHz).
const MAX_STEP_DB_PER_BLOCK: f32 = 1.0;

/// RBJ low-shelf (shelf slope `S = 1`) applied to both ears, transposed direct form II.
pub struct BassBoost {
    sample_rate: f64,
    target_db: f32,
    current_db: f32,
    b: [f64; 3],
    a: [f64; 2],
    z: [[f64; 2]; 2],
}

impl BassBoost {
    pub fn new(sample_rate: u32) -> Self {
        let mut s = Self {
            sample_rate: f64::from(sample_rate.max(1)),
            target_db: 0.0,
            current_db: 0.0,
            b: [1.0, 0.0, 0.0],
            a: [0.0, 0.0],
            z: [[0.0; 2]; 2],
        };
        s.update_coefficients();
        s
    }

    /// Sets the boost target in dB, clamped to `0..=MAX_BASS_BOOST_DB`.
    pub fn set_gain_db(&mut self, db: f32) {
        self.target_db = if db.is_finite() {
            db.clamp(0.0, MAX_BASS_BOOST_DB)
        } else {
            0.0
        };
    }

    /// Jumps straight to the target (no ramp), e.g. before the first processed block.
    pub fn snap(&mut self) {
        self.current_db = self.target_db;
        self.update_coefficients();
    }

    pub fn reset(&mut self) {
        self.z = [[0.0; 2]; 2];
    }

    #[must_use]
    pub fn current_db(&self) -> f32 {
        self.current_db
    }

    fn update_coefficients(&mut self) {
        let a_lin = 10f64.powf(f64::from(self.current_db) / 40.0);
        let w0 = 2.0 * PI * BASS_SHELF_HZ / self.sample_rate;
        let (sin_w0, cos_w0) = w0.sin_cos();
        let alpha = sin_w0 / 2.0 * 2f64.sqrt();
        let two_sqrt_a_alpha = 2.0 * a_lin.sqrt() * alpha;
        let b0 = a_lin * ((a_lin + 1.0) - (a_lin - 1.0) * cos_w0 + two_sqrt_a_alpha);
        let b1 = 2.0 * a_lin * ((a_lin - 1.0) - (a_lin + 1.0) * cos_w0);
        let b2 = a_lin * ((a_lin + 1.0) - (a_lin - 1.0) * cos_w0 - two_sqrt_a_alpha);
        let a0 = (a_lin + 1.0) + (a_lin - 1.0) * cos_w0 + two_sqrt_a_alpha;
        let a1 = -2.0 * ((a_lin - 1.0) + (a_lin + 1.0) * cos_w0);
        let a2 = (a_lin + 1.0) + (a_lin - 1.0) * cos_w0 - two_sqrt_a_alpha;
        self.b = [b0 / a0, b1 / a0, b2 / a0];
        self.a = [a1 / a0, a2 / a0];
    }

    /// Filters both ears in place. A no-op (bit-exact passthrough) while the boost is 0 dB.
    pub fn process_block(&mut self, left: &mut [f32], right: &mut [f32]) {
        if (self.target_db - self.current_db).abs() > 1e-4 {
            let step = (self.target_db - self.current_db)
                .clamp(-MAX_STEP_DB_PER_BLOCK, MAX_STEP_DB_PER_BLOCK);
            self.current_db += step;
            self.update_coefficients();
        }
        if self.current_db <= 1e-4 && self.target_db <= 1e-4 {
            self.z = [[0.0; 2]; 2];
            return;
        }
        let [b0, b1, b2] = self.b;
        let [a1, a2] = self.a;
        for (ear, buf) in [left, right].into_iter().enumerate() {
            let z = &mut self.z[ear];
            for s in buf.iter_mut() {
                let x = f64::from(*s);
                let y = b0 * x + z[0];
                z[0] = b1 * x - a1 * y + z[1];
                z[1] = b2 * x - a2 * y;
                *s = y as f32;
            }
        }
    }
}

#[cfg(test)]
mod tests {
    #![allow(clippy::unwrap_used, clippy::indexing_slicing)]
    use super::*;

    fn steady_gain_db(boost: &mut BassBoost, freq: f64) -> f64 {
        let n = 48_000;
        let mut l: Vec<f32> = (0..n)
            .map(|i| (2.0 * PI * freq * i as f64 / 48_000.0).sin() as f32 * 0.1)
            .collect();
        let mut r = l.clone();
        for (cl, cr) in l.chunks_mut(256).zip(r.chunks_mut(256)) {
            boost.process_block(cl, cr);
        }
        let tail = &l[n / 2..];
        let rms =
            (tail.iter().map(|&v| f64::from(v).powi(2)).sum::<f64>() / tail.len() as f64).sqrt();
        20.0 * (rms / (0.1 / 2f64.sqrt())).log10()
    }

    #[test]
    fn zero_boost_is_bit_exact_passthrough() {
        let mut b = BassBoost::new(48_000);
        let src: Vec<f32> = (0..256).map(|i| (i as f32 * 0.01).sin()).collect();
        let (mut l, mut r) = (src.clone(), src.clone());
        b.process_block(&mut l, &mut r);
        assert_eq!(l, src);
        assert_eq!(r, src);
    }

    #[test]
    fn boosts_lows_and_leaves_highs() {
        let mut b = BassBoost::new(48_000);
        b.set_gain_db(12.0);
        b.snap();
        let low = steady_gain_db(&mut b, 30.0);
        let mut b2 = BassBoost::new(48_000);
        b2.set_gain_db(12.0);
        b2.snap();
        let high = steady_gain_db(&mut b2, 4_000.0);
        assert!((low - 12.0).abs() < 1.0, "30 Hz gain {low:.2} dB");
        assert!(high.abs() < 0.5, "4 kHz gain {high:.2} dB");
    }

    #[test]
    fn gain_changes_ramp_one_db_per_block() {
        let mut b = BassBoost::new(48_000);
        b.set_gain_db(6.0);
        let (mut l, mut r) = (vec![0.0f32; 256], vec![0.0f32; 256]);
        b.process_block(&mut l, &mut r);
        assert!((b.current_db() - 1.0).abs() < 1e-6);
        for _ in 0..10 {
            b.process_block(&mut l, &mut r);
        }
        assert!((b.current_db() - 6.0).abs() < 1e-6);
    }
}
