//! SoundShare 5.1 Surround Linux host (SPEC `docs/SURROUND_SPEC.md` v1.1, §18).
//!
//! Every protocol, crypto, DSP, clock, FEC, pairing-policy and capture-drift decision is
//! `soundshare-core`'s. This crate owns sockets, threads, the PipeWire sink (feature
//! `pipewire`), the sources, the terminal UI and process lifecycle.
//!
//! Module map:
//! - [`host`]: TCP 5010 handshake/control, UDP 5011 subscribe + fan-out, 5012 clock, 5013
//!   discovery, peer table, role assignment.
//! - [`engine`]: epochs, host DSP chain, per-role packetizers, fan-out, local LFE, the W-2 hook.
//! - [`capture`]: core's `CaptureDriftCorrector` + per-block clock-fault accounting.
//! - [`fault`]: the W-2 sustained-clock-fault rule and its exact TUI message.
//! - [`source`]: WAV/FLAC (core `FileSource`) and raw stdin sources.
//! - [`lfe_out`]: D10 local LFE scheduling at pts on host time.
//! - [`ui`], [`cli`], [`lan`], [`logging`], [`sys`].
//! - `pw` (feature `pipewire`): the 6-channel virtual sink and the local LFE playback stream.

pub mod capture;
pub mod cli;
pub mod engine;
pub mod fault;
pub mod host;
pub mod lan;
pub mod lfe_out;
pub mod logging;
#[cfg(all(feature = "pipewire", target_os = "linux"))]
pub mod pw;
pub mod source;
pub mod sys;
pub mod ui;

use std::sync::{Arc, Mutex};

/// The engine's D10 local output backed by a shared [`lfe_out::LfeScheduler`] (read by the
/// PipeWire playback callback).
pub struct LfeSink(pub Arc<Mutex<lfe_out::LfeScheduler>>);

impl engine::LocalOut for LfeSink {
    fn push_lfe(&mut self, start_pts_us: u64, stream_pos: u64, samples: &[i32], bits: u32) {
        let scale = 1.0 / f64::from(1u32 << (bits.clamp(8, 24) - 1));
        let v: Vec<f32> = samples
            .iter()
            .map(|&s| (f64::from(s) * scale) as f32)
            .collect();
        let t = lfe_out::sample_time_us(start_pts_us, stream_pos);
        host::lock(&self.0).push(t, &v);
    }
}
