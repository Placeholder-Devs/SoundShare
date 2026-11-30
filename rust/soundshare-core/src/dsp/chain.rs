//! Host per-role chain (SPEC §12.2): 6-channel frames in, one integer stream per role out.
//!
//! Bit-exact integer path when the source is 48 kHz integer PCM/FLAC with a gain-1 channel map,
//! `upmix` off (or not applicable), `bass_mgmt` off, an LFE destination present (or no LFE
//! content), and session depth ≥ source depth: samples are shifted, never converted to float.
//! Otherwise: f64 processing and TPDF dither at the session depth.

use super::bass::{BassConfig, BassManager};
use super::dither::TpdfDither;
use super::upmix::Upmixer;
use super::Frame6;
use crate::error::{Error, Result};
use crate::limits::NUM_ROLES;

/// Chain configuration.
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct HostChainConfig {
    pub session_id: u32,
    /// Session depth (16 or 24).
    pub bits: u32,
    pub bass_mgmt: bool,
    /// SESSION_CONFIG `upmix`; only effective for stereo sources.
    pub upmix: bool,
    /// A peer holds the LFE role (or the Linux host plays it locally).
    pub lfe_destination: bool,
    /// True for a 2-channel FL/FR source.
    pub stereo_source: bool,
    /// Linear gain (1.0 for the bit-exact path).
    pub gain: f64,
}

/// Per-role outputs.
pub type RoleOutputs = [Vec<i32>; NUM_ROLES];

/// The host chain.
pub struct HostChain {
    cfg: HostChainConfig,
    bass: BassManager,
    upmix: Option<Upmixer>,
    dither: [TpdfDither; NUM_ROLES],
}

impl HostChain {
    pub fn new(cfg: HostChainConfig) -> Result<Self> {
        if cfg.bits != 16 && cfg.bits != 24 {
            return Err(Error::Unsupported("session depth"));
        }
        let eff_upmix = cfg.upmix && cfg.stereo_source;
        Ok(Self {
            cfg,
            bass: BassManager::new(BassConfig {
                bass_mgmt: cfg.bass_mgmt && cfg.lfe_destination,
                lfe_destination: cfg.lfe_destination,
            }),
            upmix: eff_upmix.then(|| Upmixer::new(cfg.bass_mgmt && cfg.lfe_destination)),
            dither: core::array::from_fn(|r| TpdfDither::new(cfg.session_id, r as u8)),
        })
    }

    pub fn config(&self) -> &HostChainConfig {
        &self.cfg
    }

    /// Whether any arithmetic DSP runs (so integer inputs cannot pass bit-exactly).
    pub fn dsp_active(&self, source_has_lfe: bool) -> bool {
        self.upmix.is_some()
            || (self.cfg.bass_mgmt && self.cfg.lfe_destination)
            || (!self.cfg.lfe_destination && source_has_lfe)
            || self.cfg.gain != 1.0
    }

    /// True iff integer frames of `src_bits` go through bit-exactly.
    pub fn is_bit_exact(&self, src_bits: u32, source_has_lfe: bool) -> bool {
        !self.dsp_active(source_has_lfe) && src_bits <= self.cfg.bits
    }

    /// Clip counters (LFE `sat` + quantizer clamps).
    pub fn clips(&self) -> u64 {
        self.bass.clips() + self.dither.iter().map(TpdfDither::clips).sum::<u64>()
    }

    /// Integer source frames at `src_bits` (already channel-mapped to wire order).
    pub fn process_int(
        &mut self,
        frames: &[[i32; 6]],
        src_bits: u32,
        out: &mut RoleOutputs,
    ) -> Result<()> {
        if !(8..=32).contains(&src_bits) {
            return Err(Error::Unsupported("source depth"));
        }
        let has_lfe = frames.iter().any(|f| f[3] != 0);
        if self.is_bit_exact(src_bits, has_lfe) {
            let shift = self.cfg.bits - src_bits;
            for f in frames {
                for (o, &s) in out.iter_mut().zip(f) {
                    o.push(s << shift);
                }
            }
            return Ok(());
        }
        let scale = 1.0 / f64::from(1u32 << (src_bits - 1));
        let conv: Vec<Frame6> = frames
            .iter()
            .map(|f| f.map(|s| f64::from(s) * scale))
            .collect();
        self.process_f64(&conv, false, out);
        Ok(())
    }

    /// Float frames (full scale ±1). `exact_source` = the input already holds exact integer
    /// values at the session depth with no DSP (PipeWire F32 mapping, `v = x·2^(N−1)`), in
    /// which case no dither is added.
    pub fn process_f64(&mut self, frames: &[Frame6], exact_source: bool, out: &mut RoleOutputs) {
        let has_lfe = frames.iter().any(|f| f[3] != 0.0);
        let no_dsp = !self.dsp_active(has_lfe);
        let scale = f64::from(1u32 << (self.cfg.bits - 1));
        for f in frames {
            let mut x = match self.upmix.as_mut() {
                Some(u) => u.process(f[0], f[1]),
                None => *f,
            };
            if self.cfg.gain != 1.0 {
                for v in x.iter_mut() {
                    *v *= self.cfg.gain;
                }
            }
            let y = self.bass.process(&x);
            for ((o, d), v) in out.iter_mut().zip(self.dither.iter_mut()).zip(y) {
                if no_dsp && exact_source {
                    o.push((v * scale).round().clamp(-scale, scale - 1.0) as i32);
                } else {
                    o.push(d.quantize(v, self.cfg.bits));
                }
            }
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    fn cfg() -> HostChainConfig {
        HostChainConfig {
            session_id: 0x1a2b3c4d,
            bits: 24,
            bass_mgmt: false,
            upmix: false,
            lfe_destination: true,
            stereo_source: false,
            gain: 1.0,
        }
    }

    #[test]
    fn integer_path_is_bit_exact() {
        let mut c = HostChain::new(cfg()).unwrap();
        let frames: Vec<[i32; 6]> = (0..1000)
            .map(|i| core::array::from_fn(|ch| (i * 7919 + ch as i32 * 13) % 32768 - 16384))
            .collect();
        let mut out: RoleOutputs = Default::default();
        assert!(c.is_bit_exact(16, true));
        c.process_int(&frames, 16, &mut out).unwrap();
        for (i, f) in frames.iter().enumerate() {
            for ch in 0..6 {
                assert_eq!(out[ch][i], f[ch] << 8);
            }
        }
        // 24-bit source into a 24-bit session: identity.
        let mut out: RoleOutputs = Default::default();
        let f24 = vec![[8_388_607, -8_388_608, 1, -1, 0, 12345]; 10];
        c.process_int(&f24, 24, &mut out).unwrap();
        assert_eq!(out[0][0], 8_388_607);
        assert_eq!(out[1][0], -8_388_608);
        // Depth reduction (24 → 16) is not bit-exact: dithered.
        let mut c16 = HostChain::new(HostChainConfig { bits: 16, ..cfg() }).unwrap();
        assert!(!c16.is_bit_exact(24, true));
        let mut out: RoleOutputs = Default::default();
        c16.process_int(&f24, 24, &mut out).unwrap();
        assert!(out[0][0] >= 32766);
    }

    #[test]
    fn dsp_paths_disable_bit_exactness() {
        assert!(!HostChain::new(HostChainConfig {
            bass_mgmt: true,
            ..cfg()
        })
        .unwrap()
        .is_bit_exact(16, false));
        assert!(!HostChain::new(HostChainConfig {
            upmix: true,
            stereo_source: true,
            ..cfg()
        })
        .unwrap()
        .is_bit_exact(16, false));
        // upmix with a 6-channel source passes through.
        assert!(HostChain::new(HostChainConfig {
            upmix: true,
            ..cfg()
        })
        .unwrap()
        .is_bit_exact(16, true));
        assert!(!HostChain::new(HostChainConfig { gain: 0.5, ..cfg() })
            .unwrap()
            .is_bit_exact(16, true));
        let no_lfe = HostChain::new(HostChainConfig {
            lfe_destination: false,
            ..cfg()
        })
        .unwrap();
        assert!(!no_lfe.is_bit_exact(16, true));
        assert!(no_lfe.is_bit_exact(16, false));
        assert!(HostChain::new(HostChainConfig { bits: 20, ..cfg() }).is_err());
    }

    #[test]
    fn exact_float_source_maps_without_dither() {
        let mut c = HostChain::new(cfg()).unwrap();
        let frames = vec![[0.5, -0.25, 1.0 / 8_388_608.0, 0.0, -1.0, 0.999_999_88]; 4];
        let mut out: RoleOutputs = Default::default();
        c.process_f64(&frames, true, &mut out);
        assert_eq!(out[0][0], 4_194_304);
        assert_eq!(out[1][0], -2_097_152);
        assert_eq!(out[2][0], 1);
        assert_eq!(out[4][0], -8_388_608);
        assert_eq!(out[5][0], 8_388_607);
    }

    #[test]
    fn upmix_and_bass_run_in_float() {
        let mut c = HostChain::new(HostChainConfig {
            bass_mgmt: true,
            upmix: true,
            stereo_source: true,
            bits: 16,
            ..cfg()
        })
        .unwrap();
        let frames: Vec<Frame6> = (0..4800)
            .map(|n| {
                let s = (n as f64 * 0.05).sin() * 0.5;
                [s, -s, 0.0, 0.0, 0.0, 0.0]
            })
            .collect();
        let mut out: RoleOutputs = Default::default();
        c.process_f64(&frames, false, &mut out);
        assert!(out.iter().all(|v| v.len() == 4800));
        // L = −R: no centre, strong ambience.
        assert!(out[2].iter().all(|&v| v.abs() <= 2));
        assert!(out[4].iter().skip(1000).any(|&v| v.abs() > 1000));
    }
}
