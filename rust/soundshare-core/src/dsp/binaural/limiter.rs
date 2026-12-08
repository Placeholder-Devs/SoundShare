//! Stereo-linked zero-latency soft-knee ceiling limiter targeting `-1.0 dBFS`
//! with a smooth soft-knee ceiling strictly below `-0.9 dBFS`.

/// Stereo-linked ceiling limiter matching `SoftLimiter.kt`.
#[derive(Debug, Clone)]
pub struct SoftLimiter {
    threshold_linear: f32,
    ceiling_linear: f32,
    release_alpha: f32,
    env_gain: f32,
    limiter_active: bool,
}

impl SoftLimiter {
    pub fn new(sample_rate: u32, release_ms: f32) -> Self {
        let sr = f64::from(sample_rate.max(1));
        let rel_sec = f64::from(release_ms.max(0.1)) / 1000.0;
        let release_alpha = (1.0 - (-1.0 / (rel_sec * sr)).exp()) as f32;
        Self {
            threshold_linear: 10.0_f32.powf(-1.0 / 20.0),
            ceiling_linear: 10.0_f32.powf(-0.92 / 20.0),
            release_alpha,
            env_gain: 1.0,
            limiter_active: false,
        }
    }

    pub fn with_default_release(sample_rate: u32) -> Self {
        Self::new(sample_rate, 50.0)
    }

    #[inline]
    pub fn threshold_linear(&self) -> f32 {
        self.threshold_linear
    }

    #[inline]
    pub fn limiter_active(&self) -> bool {
        self.limiter_active
    }

    /// Limits `left` and `right` in place with zero heap allocations.
    pub fn process_block(&mut self, left: &mut [f32], right: &mut [f32]) {
        let len = left.len().min(right.len());
        let threshold = self.threshold_linear;
        let ceiling = self.ceiling_linear;
        let headroom = (ceiling - threshold).max(1e-6);
        let mut active = false;

        for (l_ref, r_ref) in left[..len].iter_mut().zip(right[..len].iter_mut()) {
            let l = if l_ref.is_finite() { *l_ref } else { 0.0 };
            let r = if r_ref.is_finite() { *r_ref } else { 0.0 };
            let peak = l.abs().max(r.abs());

            let target_gain = if peak > threshold {
                threshold / peak
            } else {
                1.0
            };

            if target_gain < self.env_gain {
                self.env_gain = target_gain;
            } else {
                self.env_gain += (target_gain - self.env_gain) * self.release_alpha;
            }

            if self.env_gain < 0.9999 {
                active = true;
            }

            let mut out_l = l * self.env_gain;
            let mut out_r = r * self.env_gain;

            if out_l.abs() > threshold {
                active = true;
                out_l = soft_clip_sample(out_l, threshold, headroom);
            }
            if out_r.abs() > threshold {
                active = true;
                out_r = soft_clip_sample(out_r, threshold, headroom);
            }

            *l_ref = out_l;
            *r_ref = out_r;
        }

        self.limiter_active = active;
    }

    pub fn reset(&mut self) {
        self.env_gain = 1.0;
        self.limiter_active = false;
    }
}

#[inline]
fn soft_clip_sample(x: f32, threshold: f32, headroom: f32) -> f32 {
    let sign = if x >= 0.0 { 1.0 } else { -1.0 };
    let excess = ((x.abs() - threshold) / headroom).max(0.0);
    sign * (threshold + headroom * f64::from(excess).tanh() as f32)
}
