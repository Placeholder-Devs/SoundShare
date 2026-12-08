//! SoundShare 5.1 Surround JNI bridge (SPEC `docs/SURROUND_SPEC.md` v1.1, §15.3, §16).
//!
//! `libsoundshare_jni.so` for `com.example.soundshare.surround.NativeSurroundEngine`. Every wire
//! codec, the crypto, FEC, clock sync, PLL, DSP and pairing policy come from `soundshare-core`;
//! this crate only adds sockets, threads, AAudio output (`ndk::audio`, Android only) and the JNI
//! boundary. On non-Android hosts the AAudio sink is a null sink, so `cargo test` runs on Linux.

#![cfg_attr(
    not(test),
    deny(clippy::unwrap_used, clippy::expect_used, clippy::panic)
)]

pub mod audio_out;
pub mod binaural;
pub mod cal_inject;
pub mod clock;
pub mod conn;
pub mod discovery;
pub mod events;
pub mod fault;
pub mod fileshare;
pub mod host;
pub mod host_io;
pub mod jni_api;
pub mod media_ndk;
pub mod openjoc_dec;
pub mod peer;
pub mod peer_audio;
pub mod peer_cal;
pub mod registry;
pub mod ring;
pub mod sys;
pub mod ts;

pub use ts::aaudio_ts_plausible;

/// Surround port set. Production (every JNI path) always uses [`Ports::SPEC`], the fixed ports
/// of SPEC §1.2. Tests may bind [`Ports::EPHEMERAL`] (0 = let the kernel choose) so they never
/// collide with a running host or with other tests.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Ports {
    pub ctrl: u16,
    pub audio: u16,
    pub clock: u16,
    pub discovery: u16,
}

impl Ports {
    /// TCP 5010, UDP 5011, UDP 5012, UDP 5013 (SPEC §1.2, §3).
    pub const SPEC: Ports = Ports {
        ctrl: soundshare_core::limits::PORT_CTRL,
        audio: soundshare_core::limits::PORT_AUDIO,
        clock: soundshare_core::limits::PORT_CLOCK,
        discovery: soundshare_core::limits::PORT_DISCOVERY,
    };
    /// Kernel-chosen ports (tests only; read the bound ports back from `start_with_ports`).
    pub const EPHEMERAL: Ports = Ports {
        ctrl: 0,
        audio: 0,
        clock: 0,
        discovery: 0,
    };
}
