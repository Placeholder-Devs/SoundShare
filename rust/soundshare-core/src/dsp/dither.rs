//! TPDF dither (±1 LSB, SPEC §12.2) from xorshift64* seeded with `session_id ^ (role << 32)`.

/// xorshift64* PRNG (Vigna). The state is never 0.
#[derive(Debug, Clone)]
pub struct XorShift64Star {
    s: u64,
}

impl XorShift64Star {
    pub fn new(seed: u64) -> Self {
        Self {
            s: if seed == 0 {
                0x9E37_79B9_7F4A_7C15
            } else {
                seed
            },
        }
    }

    #[inline]
    pub fn next_u64(&mut self) -> u64 {
        let mut x = self.s;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.s = x;
        x.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }

    /// Uniform in [0, 1).
    #[inline]
    pub fn next_f64(&mut self) -> f64 {
        (self.next_u64() >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
    }
}

/// TPDF quantizer to a session depth.
#[derive(Debug, Clone)]
pub struct TpdfDither {
    rng: XorShift64Star,
    clips: u64,
}

impl TpdfDither {
    /// Seed = `session_id ^ (role << 32)`.
    pub fn new(session_id: u32, role: u8) -> Self {
        Self {
            rng: XorShift64Star::new(u64::from(session_id) ^ (u64::from(role) << 32)),
            clips: 0,
        }
    }

    /// Samples clamped during quantization.
    pub fn clips(&self) -> u64 {
        self.clips
    }

    /// Triangular noise in (−1, 1) LSB.
    #[inline]
    pub fn tpdf(&mut self) -> f64 {
        self.rng.next_f64() - self.rng.next_f64()
    }

    /// Quantizes `x` (full scale ±1.0) to `bits` with TPDF dither, clamped to the integer range.
    pub fn quantize(&mut self, x: f64, bits: u32) -> i32 {
        let scale = f64::from(1u32 << (bits - 1));
        let max = scale - 1.0;
        let v = (x * scale + self.tpdf()).round();
        if v > max {
            self.clips += 1;
            max as i32
        } else if v < -scale {
            self.clips += 1;
            -scale as i32
        } else if v.is_nan() {
            0
        } else {
            v as i32
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn xorshift_known_sequence_and_seeding() {
        let mut r = XorShift64Star::new(1);
        // First outputs of xorshift64* (12, 25, 27; M = 0x2545F4914F6CDD1D) from state 1.
        let x1 = {
            let mut x: u64 = 1;
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            x
        };
        assert_eq!(r.next_u64(), x1.wrapping_mul(0x2545_F491_4F6C_DD1D));
        let a = TpdfDither::new(0x1a2b3c4d, 0).rng.s;
        let b = TpdfDither::new(0x1a2b3c4d, 5).rng.s;
        assert_eq!(a, 0x1a2b3c4d);
        assert_eq!(b, 0x1a2b3c4d ^ (5u64 << 32));
        assert_ne!(XorShift64Star::new(0).s, 0);
    }

    #[test]
    fn tpdf_is_triangular_within_one_lsb() {
        let mut d = TpdfDither::new(7, 1);
        let n = 200_000;
        let mut sum = 0.0;
        let mut sum2 = 0.0;
        for _ in 0..n {
            let v = d.tpdf();
            assert!(v > -1.0 && v < 1.0);
            sum += v;
            sum2 += v * v;
        }
        let mean = sum / n as f64;
        let var = sum2 / n as f64 - mean * mean;
        assert!(mean.abs() < 0.01);
        assert!(
            (var - 1.0 / 6.0).abs() < 0.005,
            "TPDF variance is 1/6 LSB²: {var}"
        );
    }

    #[test]
    fn quantize_bounds() {
        let mut d = TpdfDither::new(7, 1);
        for _ in 0..1000 {
            let q = d.quantize(0.25, 16);
            assert!((8191..=8193).contains(&q));
            let q = d.quantize(2.0, 24);
            assert_eq!(q, 8_388_607);
            let q = d.quantize(-2.0, 16);
            assert_eq!(q, -32768);
        }
        assert!(d.clips() >= 2000);
        assert_eq!(d.quantize(f64::NAN, 16), 0);
    }
}
