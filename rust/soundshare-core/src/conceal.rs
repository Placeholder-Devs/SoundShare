//! 2 ms raised-cosine concealment windows (SPEC §11.4) shared with the PLL hard-resync
//! crossfade (§11.2).

use crate::limits::FADE_SAMPLES;

/// `w(n) = 0.5·(1 + cos(π·n/96))`, n = 0..95: the fade-out gain of the n-th of the last 96
/// samples before a gap. The fade-in gain after a gap is `1 − w(n)`.
pub fn fade_out_gain(n: usize) -> f64 {
    0.5 * (1.0 + (core::f64::consts::PI * n as f64 / FADE_SAMPLES as f64).cos())
}

/// Precomputed `w(n)` table (no trig in the audio path).
#[derive(Debug, Clone)]
pub struct FadeTable {
    w: [f32; FADE_SAMPLES],
}

impl Default for FadeTable {
    fn default() -> Self {
        let mut w = [0f32; FADE_SAMPLES];
        for (n, v) in w.iter_mut().enumerate() {
            *v = fade_out_gain(n) as f32;
        }
        Self { w }
    }
}

impl FadeTable {
    /// Fade-out gain `w(n)`; 0 for n ≥ 96.
    pub fn out(&self, n: usize) -> f32 {
        self.w.get(n).copied().unwrap_or(0.0)
    }
    /// Fade-in gain `1 − w(n)`; 1 for n ≥ 96.
    pub fn fade_in(&self, n: usize) -> f32 {
        1.0 - self.w.get(n).copied().unwrap_or(0.0)
    }
    /// Applies the fade-out to the last `FADE_SAMPLES` samples of `buf` (fewer if shorter: the
    /// window is aligned so that its end touches the gap).
    pub fn apply_fade_out(&self, buf: &mut [f32]) {
        let n = buf.len().min(FADE_SAMPLES);
        let start = buf.len() - n;
        for (i, s) in buf.iter_mut().skip(start).enumerate() {
            *s *= self.out(FADE_SAMPLES - n + i);
        }
    }
    /// Applies the fade-in to the first `FADE_SAMPLES` samples of `buf`.
    pub fn apply_fade_in(&self, buf: &mut [f32]) {
        for (i, s) in buf.iter_mut().take(FADE_SAMPLES).enumerate() {
            *s *= self.fade_in(i);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn window_shape() {
        assert_eq!(fade_out_gain(0), 1.0);
        assert!((fade_out_gain(48) - 0.5).abs() < 1e-15);
        assert!(fade_out_gain(95) > 0.0 && fade_out_gain(95) < 0.0011);
        let t = FadeTable::default();
        for n in 0..96 {
            assert!((t.out(n) + t.fade_in(n) - 1.0).abs() < 1e-7);
        }
        let mut b = vec![1.0f32; 200];
        t.apply_fade_out(&mut b);
        assert_eq!(b[103], 1.0);
        assert_eq!(b[104], 1.0); // w(0) = 1
        assert!(b[199] < 0.0011);
        let mut b = vec![1.0f32; 200];
        t.apply_fade_in(&mut b);
        assert_eq!(b[0], 0.0);
        assert_eq!(b[96], 1.0);
    }
}
