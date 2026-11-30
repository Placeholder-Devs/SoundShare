//! SoundShare 5.1 Surround core (SPEC `docs/SURROUND_SPEC.md` v1.1, wire `proto_ver = 1`).
//!
//! Pure logic: wire codecs, SPAKE2 pairing and key schedule, ChaCha20-Poly1305 envelopes,
//! 4:1 XOR FEC, lossless PCM/FLAC framing, clock sync (Min-RTT Kalman), drift PLL and
//! resampler, host DSP (LR4 bass management, Virtual 5.1 upmix, TPDF dither) and the
//! symphonia file source. This crate never opens audio devices (SPEC §15.3).
//!
//! Every decoder of untrusted bytes returns `Result` and never panics (SPEC §14 "Parsers").

#![forbid(unsafe_code)]
#![cfg_attr(
    not(test),
    deny(clippy::unwrap_used, clippy::expect_used, clippy::panic)
)]

pub mod audio;
pub mod cal_analysis;
pub mod calib;
pub mod capture_clock;
pub mod clock;
pub(crate) mod clock_fit;
pub mod conceal;
pub mod control;
pub mod discovery;
pub mod dsp;
pub mod envelope;
pub mod error;
pub mod fec;
pub mod fileshare;
pub mod flac;
pub mod handshake;
pub mod limits;
pub mod net;
pub mod pairing;
pub mod pcm;
pub mod playout;
pub mod pll;
pub mod resampler;
pub mod roles;
pub mod rx;
pub mod source;
pub mod tx;
pub mod wire;

pub use error::{Error, Result};

/// Crate version string, e.g. for `nativeGetBuildInfo` (SPEC §16.2).
pub const CRATE_VERSION: &str = env!("CARGO_PKG_VERSION");
