//! Host DSP (SPEC §12; all filters in f64): wire channel order, LR4 140 Hz bass management,
//! Virtual 5.1 upmix, TPDF dither and the per-role host chain with the bit-exact fast path.

pub mod bass;
pub mod binaural;
pub mod biquad;
pub mod chain;
pub mod channels;
pub mod dither;
pub mod upmix;

pub use bass::{BassConfig, BassManager};
pub use biquad::{Biquad, BiquadCoeffs, Lr4};
pub use chain::{HostChain, HostChainConfig};
pub use channels::Role;
pub use dither::{TpdfDither, XorShift64Star};
pub use upmix::Upmixer;

/// One 6-channel frame in wire order `FL FR FC LFE SL SR`.
pub type Frame6 = [f64; 6];

/// −3 dB gain used throughout §12, written exactly as the spec's literal `0.70710678`
/// (not `FRAC_1_SQRT_2`; the two differ by 1.2e-9 relative).
#[allow(clippy::approx_constant)]
pub const MINUS_3DB: f64 = 0.707_106_78;
