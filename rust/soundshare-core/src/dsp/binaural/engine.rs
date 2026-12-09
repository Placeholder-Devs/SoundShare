//! Real-time 7.1-to-binaural DSP engine (`Binaural71Engine`) with zero heap allocations
//! inside `process_block` and `load_prepared_pack`.

use core::f64::consts::PI;

use crate::dsp::MINUS_3DB;
use crate::dsp::biquad::Lr4;

use super::convolver::{PartitionedConvolver, PreparedHrir};
use super::layout71::{
    BinauralParams, BinauralTelemetry, BLOCK_SIZE, DIRECTIONAL_COUNT, NUM_71_CHANNELS,
    SpatialMode, Speaker71,
};
use super::bass::BassBoost;
use super::limiter::SoftLimiter;
use super::room::RoomDistanceModel;
use super::test_sources::SpeakerPingOverlay;
use super::tracker::{MultiBandObjectTracker, SpatialCentroidTracker};
use super::upmix71::StereoUpmixer;

const LFE_CUTOFF_HZ: f64 = 140.0;
const INV_SQRT2: f32 = MINUS_3DB as f32;
const UNITY_7: [f32; DIRECTIONAL_COUNT] = [1.0; DIRECTIONAL_COUNT];
const MIN_CHANNEL_GAIN_DB: f32 = -24.0;
const MAX_CHANNEL_GAIN_DB: f32 = 12.0;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ConvolverSlot {
    A,
    B,
}

impl ConvolverSlot {
    #[inline]
    fn other(self) -> Self {
        match self {
            Self::A => Self::B,
            Self::B => Self::A,
        }
    }
}

/// Real-time 7.1-to-binaural DSP processor.
pub struct Binaural71Engine {
    sample_rate: u32,
    block_size: usize,

    convolver_a: PartitionedConvolver,
    convolver_b: PartitionedConvolver,
    active_slot: ConvolverSlot,
    prev_slot: ConvolverSlot,
    has_pack: bool,

    lfe_filter: Lr4,
    stereo_upmixer: StereoUpmixer,
    soft_limiter: SoftLimiter,
    bass_boost: BassBoost,
    /// 10 m x 10 m room model for the direct 7.1 feed (`Native71`).
    room_direct: RoomDistanceModel,
    /// Separate state for the upmixed feed, which runs concurrently during mode crossfades.
    room_upmix: RoomDistanceModel,
    centroid_tracker: SpatialCentroidTracker,
    multi_band_tracker: MultiBandObjectTracker,
    ping_overlay: SpeakerPingOverlay,

    params: BinauralParams,
    current_mode: SpatialMode,
    prev_mode: SpatialMode,

    crossfade_total_samples: usize,
    crossfade_samples_remaining: usize,

    headroom_linear: f32,
    lfe_linear: f32,
    gain_ramp_samples: usize,
    current_linear_gains: [f32; NUM_71_CHANNELS],
    target_linear_gains: [f32; NUM_71_CHANNELS],
    ramp_step_per_sample: [f32; NUM_71_CHANNELS],
    ramp_samples_remaining: [usize; NUM_71_CHANNELS],

    bed_mute_current: f32,
    bed_mute_target: f32,
    bed_mute_step: f32,
    bed_mute_remaining: usize,

    has_processed_block: bool,
    unmuted_mask: u8,

    last_out_left: f32,
    last_out_right: f32,
    swap_fade_hold_left: f32,
    swap_fade_hold_right: f32,
    swap_fade_total: usize,
    swap_fade_remaining: usize,

    // Pre-allocated scratch buffers (never allocated in process_block or load_prepared_pack)
    gain_curve: [Vec<f32>; NUM_71_CHANNELS],
    bed_mute_curve: Vec<f32>,
    working_inputs: [Vec<f32>; NUM_71_CHANNELS],
    smoothed_inputs: [Vec<f32>; NUM_71_CHANNELS],
    /// `smoothed_inputs` after the room distance model; feeds `Native71` only.
    room_inputs: [Vec<f32>; NUM_71_CHANNELS],
    upmix_buffers: [Vec<f32>; NUM_71_CHANNELS],
    upmix_smoothed: [Vec<f32>; NUM_71_CHANNELS],
    lfe_scratch: Vec<f32>,
    downmix_left: Vec<f32>,
    downmix_right: Vec<f32>,
    silent_block: Vec<f32>,
    fade_old_left: Vec<f32>,
    fade_old_right: Vec<f32>,

    telemetry: BinauralTelemetry,
}

impl Binaural71Engine {
    pub fn new(sample_rate: u32, block_size: usize) -> Self {
        let sr = sample_rate.max(1);
        let blk = block_size.max(1);
        let params = BinauralParams::default();
        let crossfade_total = ((usize::try_from(sr).unwrap_or(48_000) * 30) / 1000).max(1);
        let gain_ramp_samples = ((usize::try_from(sr).unwrap_or(48_000) * 15) / 1000).max(1);

        let mut engine = Self {
            sample_rate: sr,
            block_size: blk,
            convolver_a: PartitionedConvolver::new(blk, 64),
            convolver_b: PartitionedConvolver::new(blk, 64),
            active_slot: ConvolverSlot::A,
            prev_slot: ConvolverSlot::A,
            has_pack: false,
            lfe_filter: Lr4::lowpass(LFE_CUTOFF_HZ, f64::from(sr)),
            stereo_upmixer: StereoUpmixer::new(sr),
            soft_limiter: SoftLimiter::with_default_release(sr),
            bass_boost: BassBoost::new(sr),
            room_direct: RoomDistanceModel::new(sr, blk),
            room_upmix: RoomDistanceModel::new(sr, blk),
            centroid_tracker: SpatialCentroidTracker::new(sr),
            multi_band_tracker: MultiBandObjectTracker::new(sr),
            ping_overlay: SpeakerPingOverlay::new(sr, 0x5049_4E47),
            headroom_linear: db_to_linear(params.headroom_db),
            lfe_linear: db_to_linear(params.lfe_gain_db),
            current_mode: if params.bypass {
                SpatialMode::Bypass
            } else {
                params.mode
            },
            prev_mode: if params.bypass {
                SpatialMode::Bypass
            } else {
                params.mode
            },
            params,
            crossfade_total_samples: crossfade_total,
            crossfade_samples_remaining: 0,
            gain_ramp_samples,
            current_linear_gains: [1.0; NUM_71_CHANNELS],
            target_linear_gains: [1.0; NUM_71_CHANNELS],
            ramp_step_per_sample: [0.0; NUM_71_CHANNELS],
            ramp_samples_remaining: [0; NUM_71_CHANNELS],
            bed_mute_current: 0.0,
            bed_mute_target: 0.0,
            bed_mute_step: 0.0,
            bed_mute_remaining: 0,
            has_processed_block: false,
            unmuted_mask: 0xFF,
            last_out_left: 0.0,
            last_out_right: 0.0,
            swap_fade_hold_left: 0.0,
            swap_fade_hold_right: 0.0,
            swap_fade_total: gain_ramp_samples,
            swap_fade_remaining: 0,
            gain_curve: core::array::from_fn(|_| vec![1.0; blk]),
            bed_mute_curve: vec![0.0; blk],
            working_inputs: core::array::from_fn(|_| vec![0.0; blk]),
            smoothed_inputs: core::array::from_fn(|_| vec![0.0; blk]),
            room_inputs: core::array::from_fn(|_| vec![0.0; blk]),
            upmix_buffers: core::array::from_fn(|_| vec![0.0; blk]),
            upmix_smoothed: core::array::from_fn(|_| vec![0.0; blk]),
            lfe_scratch: vec![0.0; blk],
            downmix_left: vec![0.0; blk],
            downmix_right: vec![0.0; blk],
            silent_block: vec![0.0; blk],
            fade_old_left: vec![0.0; blk],
            fade_old_right: vec![0.0; blk],
            telemetry: BinauralTelemetry::default(),
        };
        engine.refresh_speaker_gains(true);
        engine.bass_boost.set_gain_db(engine.params.bass_boost_db);
        engine.bass_boost.snap();
        engine
    }

    pub fn with_default_block_size(sample_rate: u32) -> Self {
        Self::new(sample_rate, BLOCK_SIZE)
    }

    #[inline]
    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }

    #[inline]
    pub fn block_size(&self) -> usize {
        self.block_size
    }

    /// Installs a pre-transformed [`PreparedHrir`] into the inactive convolver and starts a
    /// 30 ms equal-power crossfade. Performs zero heap allocations when partition count <= 64.
    pub fn load_prepared_pack(&mut self, prepared: PreparedHrir) {
        if !self.has_pack {
            self.convolver_a.install_prepared(prepared);
            self.active_slot = ConvolverSlot::A;
            self.prev_slot = ConvolverSlot::A;
            self.crossfade_samples_remaining = 0;
            self.has_pack = true;
            return;
        }

        // Snap any in-progress fade so the standby slot is guaranteed idle.
        self.crossfade_samples_remaining = 0;
        let standby = self.active_slot.other();
        match standby {
            ConvolverSlot::A => self.convolver_a.install_prepared(prepared),
            ConvolverSlot::B => self.convolver_b.install_prepared(prepared),
        }
        self.prev_slot = self.active_slot;
        self.active_slot = standby;
        self.prev_mode = self.current_mode;
        self.crossfade_samples_remaining = self.crossfade_total_samples;
    }

    pub fn set_params(&mut self, params: BinauralParams) {
        let next_mode = if params.bypass {
            SpatialMode::Bypass
        } else {
            params.mode
        };
        let mode_changed = next_mode != self.current_mode;
        let old_mode = self.current_mode;

        self.headroom_linear = db_to_linear(params.headroom_db);
        self.lfe_linear = db_to_linear(params.lfe_gain_db);
        self.bass_boost.set_gain_db(params.bass_boost_db);
        if !self.has_processed_block {
            self.bass_boost.snap();
        }
        self.params = params;
        self.refresh_speaker_gains(!self.has_processed_block);
        self.refresh_bed_mute_ramp(!self.has_processed_block);

        if mode_changed {
            let old_uses_convolver = old_mode != SpatialMode::Bypass;
            let new_uses_convolver = next_mode != SpatialMode::Bypass;

            if old_uses_convolver && new_uses_convolver && self.has_pack {
                self.swap_to_standby_convolver();
            } else {
                if !old_uses_convolver && new_uses_convolver {
                    match self.active_slot {
                        ConvolverSlot::A => self.convolver_a.reset_state(),
                        ConvolverSlot::B => self.convolver_b.reset_state(),
                    }
                }
                self.prev_slot = self.active_slot;
            }

            if next_mode == SpatialMode::Upmix71 && old_mode != SpatialMode::Upmix71 {
                self.stereo_upmixer.reset();
            }

            self.prev_mode = old_mode;
            self.current_mode = next_mode;
            self.crossfade_samples_remaining = self.crossfade_total_samples;
        }
    }

    fn swap_to_standby_convolver(&mut self) {
        let standby = self.active_slot.other();
        let active_prepared = match self.active_slot {
            ConvolverSlot::A => self.convolver_a.prepared().cloned(),
            ConvolverSlot::B => self.convolver_b.prepared().cloned(),
        };
        if let Some(prep) = active_prepared {
            match standby {
                ConvolverSlot::A => self.convolver_a.install_prepared(prep),
                ConvolverSlot::B => self.convolver_b.install_prepared(prep),
            }
        }
        self.prev_slot = self.active_slot;
        self.active_slot = standby;
    }

    /// Captures the last rendered stereo samples and initiates a 15 ms raised-cosine blend
    /// into the newly rendered output so mid-song decoder switching is click-free in any mode.
    pub fn trigger_crossfade(&mut self) {
        self.swap_fade_hold_left = sanitize(self.last_out_left);
        self.swap_fade_hold_right = sanitize(self.last_out_right);
        self.swap_fade_total = self.gain_ramp_samples.max(1);
        self.swap_fade_remaining = self.swap_fade_total;
        if self.has_pack && self.current_mode != SpatialMode::Bypass {
            self.swap_to_standby_convolver();
        }
    }

    pub fn trigger_ping(&mut self, speaker: Speaker71) {
        self.ping_overlay.trigger(speaker);
    }

    pub fn reset_state(&mut self) {
        self.convolver_a.reset_state();
        self.convolver_b.reset_state();
        self.lfe_filter.reset();
        self.stereo_upmixer.reset();
        self.soft_limiter.reset();
        self.bass_boost.reset();
        self.bass_boost.snap();
        self.room_direct.reset();
        self.room_upmix.reset();
        self.centroid_tracker.reset();
        self.multi_band_tracker.reset();
        self.ping_overlay.reset();

        self.has_processed_block = false;
        self.crossfade_samples_remaining = 0;
        self.prev_mode = self.current_mode;
        self.prev_slot = self.active_slot;
        self.last_out_left = 0.0;
        self.last_out_right = 0.0;
        self.swap_fade_hold_left = 0.0;
        self.swap_fade_hold_right = 0.0;
        self.swap_fade_remaining = 0;

        self.lfe_scratch.fill(0.0);
        self.downmix_left.fill(0.0);
        self.downmix_right.fill(0.0);
        self.fade_old_left.fill(0.0);
        self.fade_old_right.fill(0.0);

        for ch in 0..NUM_71_CHANNELS {
            self.current_linear_gains[ch] = self.target_linear_gains[ch];
            self.ramp_step_per_sample[ch] = 0.0;
            self.ramp_samples_remaining[ch] = 0;
            self.gain_curve[ch].fill(self.target_linear_gains[ch]);
            self.working_inputs[ch].fill(0.0);
            self.smoothed_inputs[ch].fill(0.0);
            self.room_inputs[ch].fill(0.0);
            self.upmix_buffers[ch].fill(0.0);
            self.upmix_smoothed[ch].fill(0.0);
        }

        self.bed_mute_current = self.bed_mute_target;
        self.bed_mute_step = 0.0;
        self.bed_mute_remaining = 0;
        self.bed_mute_curve.fill(self.bed_mute_target);

        self.telemetry = BinauralTelemetry::default();
        self.telemetry.channel_gains_linear = self.current_linear_gains;
        self.telemetry.mute_bed_active = self.params.mute_bed;
    }

    /// Processes one block of up to `block_size` samples with zero heap allocations.
    ///
    /// When `bed_muted_override_8ch` is `Some`, `Binaural71Engine` smoothly crossfades (15 ms linear
    /// ramp) between full 7.1 `inputs_8ch` and dynamic-objects-only `bed_muted_override_8ch` on
    /// `params.mute_bed` toggles. When `None` and `params.mute_bed` is `true`, static bed channels
    /// fade smoothly to silence.
    pub fn process_block(
        &mut self,
        inputs_8ch: [&[f32]; NUM_71_CHANNELS],
        bed_muted_override_8ch: Option<[&[f32]; NUM_71_CHANNELS]>,
        out_left: &mut [f32],
        out_right: &mut [f32],
    ) {
        let frame_len = out_left
            .len()
            .min(out_right.len())
            .min(self.block_size);
        if frame_len == 0 {
            return;
        }

        self.advance_gain_curves(frame_len);
        self.advance_bed_mute_curve(frame_len);
        let moving_object_mask = self.prepare_working_inputs(
            inputs_8ch,
            bed_muted_override_8ch,
            frame_len,
        );

        let mut pinged_speaker: Option<u8> = None;
        if self.ping_overlay.is_active() {
            for i in 0..frame_len {
                let Some((speaker, sample)) = self.ping_overlay.next_sample() else {
                    break;
                };
                pinged_speaker = Some(speaker as u8);
                let dst = &mut self.working_inputs[speaker.index()][i];
                *dst = (*dst + sample).clamp(-1.0, 1.0);
            }
        }

        let need_upmix = self.current_mode == SpatialMode::Upmix71
            || (self.crossfade_samples_remaining > 0 && self.prev_mode == SpatialMode::Upmix71);
        let need_direct = self.current_mode != SpatialMode::Upmix71
            || (self.crossfade_samples_remaining > 0 && self.prev_mode != SpatialMode::Upmix71);

        if need_direct {
            for ch in 0..NUM_71_CHANNELS {
                let src = &self.working_inputs[ch][..frame_len];
                let curve = &self.gain_curve[ch][..frame_len];
                let dst = &mut self.smoothed_inputs[ch][..frame_len];
                for ((&s, &g), d) in src.iter().zip(curve.iter()).zip(dst.iter_mut()) {
                    *d = s * g;
                }
            }
            let lfe_in = &self.smoothed_inputs[Speaker71::Lfe.index()][..frame_len];
            for (&s, d) in lfe_in.iter().zip(self.lfe_scratch[..frame_len].iter_mut()) {
                *d = self.lfe_filter.process(f64::from(s)) as f32;
            }
            for (dst, src) in self.room_inputs.iter_mut().zip(&self.smoothed_inputs) {
                dst[..frame_len].copy_from_slice(&src[..frame_len]);
            }
            if self.params.room_distance_model {
                self.room_direct.process(&mut self.room_inputs, frame_len);
            }
        } else {
            self.lfe_scratch[..frame_len].fill(0.0);
        }

        if need_upmix {
            downmix_to_stereo_slices(
                &self.working_inputs,
                frame_len,
                &mut self.downmix_left,
                &mut self.downmix_right,
            );
            self.stereo_upmixer.process_block(
                &self.downmix_left[..frame_len],
                &self.downmix_right[..frame_len],
                &mut self.upmix_buffers,
                frame_len,
            );
            for ch in 0..NUM_71_CHANNELS {
                let src = &self.upmix_buffers[ch][..frame_len];
                let curve = &self.gain_curve[ch][..frame_len];
                let dst = &mut self.upmix_smoothed[ch][..frame_len];
                for ((&s, &g), d) in src.iter().zip(curve.iter()).zip(dst.iter_mut()) {
                    *d = s * g;
                }
            }
            if self.params.room_distance_model {
                self.room_upmix.process(&mut self.upmix_smoothed, frame_len);
            }
        }

        if self.crossfade_samples_remaining > 0 {
            self.render_mode_for_slot(
                self.prev_mode,
                self.prev_slot,
                frame_len,
                true,
                out_left,
                out_right,
            );
            self.render_mode_for_slot(
                self.current_mode,
                self.active_slot,
                frame_len,
                false,
                out_left,
                out_right,
            );

            let total = self.crossfade_total_samples as f64;
            let mut rem = self.crossfade_samples_remaining;
            let half_pi = PI * 0.5;
            for i in 0..frame_len {
                if rem > 0 {
                    let t = (self.crossfade_total_samples - rem) as f64 / total;
                    let angle = t * half_pi;
                    let g_old = angle.cos() as f32;
                    let g_new = angle.sin() as f32;
                    out_left[i] = self.fade_old_left[i] * g_old + out_left[i] * g_new;
                    out_right[i] = self.fade_old_right[i] * g_old + out_right[i] * g_new;
                    rem -= 1;
                }
            }
            self.crossfade_samples_remaining = rem;
        } else {
            self.render_mode_for_slot(
                self.current_mode,
                self.active_slot,
                frame_len,
                false,
                out_left,
                out_right,
            );
        }

        let headroom = self.headroom_linear;
        if (headroom - 1.0).abs() > 1e-7 {
            for s in &mut out_left[..frame_len] {
                *s *= headroom;
            }
            for s in &mut out_right[..frame_len] {
                *s *= headroom;
            }
        }

        self.bass_boost
            .process_block(&mut out_left[..frame_len], &mut out_right[..frame_len]);
        self.soft_limiter
            .process_block(&mut out_left[..frame_len], &mut out_right[..frame_len]);

        if self.swap_fade_remaining > 0 {
            let total = self.swap_fade_total.max(1) as f64;
            let mut rem = self.swap_fade_remaining;
            let hold_l = self.swap_fade_hold_left;
            let hold_r = self.swap_fade_hold_right;
            for i in 0..frame_len {
                if rem > 0 {
                    let t = (self.swap_fade_total - rem) as f64 / total;
                    let w_new = (0.5 * (1.0 - (PI * t).cos())) as f32;
                    let w_old = 1.0 - w_new;
                    out_left[i] = hold_l * w_old + sanitize(out_left[i]) * w_new;
                    out_right[i] = hold_r * w_old + sanitize(out_right[i]) * w_new;
                    rem -= 1;
                }
            }
            self.swap_fade_remaining = rem;
        }

        self.last_out_left = sanitize(out_left[frame_len - 1]);
        self.last_out_right = sanitize(out_right[frame_len - 1]);

        self.finalize_telemetry_with_outputs(
            out_left,
            out_right,
            frame_len,
            moving_object_mask,
            pinged_speaker,
        );
        self.has_processed_block = true;
    }

    #[inline]
    pub fn telemetry(&self) -> &BinauralTelemetry {
        &self.telemetry
    }

    fn render_mode_for_slot(
        &mut self,
        mode: SpatialMode,
        slot: ConvolverSlot,
        frame_len: usize,
        write_to_fade_old: bool,
        out_left: &mut [f32],
        out_right: &mut [f32],
    ) {
        let (dst_l, dst_r) = if write_to_fade_old {
            (
                &mut self.fade_old_left[..frame_len],
                &mut self.fade_old_right[..frame_len],
            )
        } else {
            (&mut out_left[..frame_len], &mut out_right[..frame_len])
        };

        let convolver = match slot {
            ConvolverSlot::A => &mut self.convolver_a,
            ConvolverSlot::B => &mut self.convolver_b,
        };

        match mode {
            SpatialMode::Bypass => {
                render_bypass(
                    &self.smoothed_inputs,
                    &self.lfe_scratch,
                    self.lfe_linear,
                    frame_len,
                    dst_l,
                    dst_r,
                );
            }
            SpatialMode::VirtualStereo => {
                downmix_to_stereo_slices(
                    &self.smoothed_inputs,
                    frame_len,
                    &mut self.downmix_left,
                    &mut self.downmix_right,
                );
                let virtual_refs: [&[f32]; NUM_71_CHANNELS] = [
                    &self.downmix_left[..frame_len],
                    &self.downmix_right[..frame_len],
                    &self.silent_block[..frame_len],
                    &self.silent_block[..frame_len],
                    &self.silent_block[..frame_len],
                    &self.silent_block[..frame_len],
                    &self.silent_block[..frame_len],
                    &self.silent_block[..frame_len],
                ];
                convolver.process_block(virtual_refs, &UNITY_7, dst_l, dst_r);
                add_lfe_equal(&self.lfe_scratch, self.lfe_linear, frame_len, dst_l, dst_r);
            }
            SpatialMode::Upmix71 => {
                let upmix_refs: [&[f32]; NUM_71_CHANNELS] = [
                    &self.upmix_smoothed[0][..frame_len],
                    &self.upmix_smoothed[1][..frame_len],
                    &self.upmix_smoothed[2][..frame_len],
                    &self.upmix_smoothed[3][..frame_len],
                    &self.upmix_smoothed[4][..frame_len],
                    &self.upmix_smoothed[5][..frame_len],
                    &self.upmix_smoothed[6][..frame_len],
                    &self.upmix_smoothed[7][..frame_len],
                ];
                convolver.process_block(upmix_refs, &UNITY_7, dst_l, dst_r);
                add_lfe_equal(
                    &self.upmix_smoothed[Speaker71::Lfe.index()],
                    self.lfe_linear,
                    frame_len,
                    dst_l,
                    dst_r,
                );
            }
            SpatialMode::Native71 => {
                let smooth_refs: [&[f32]; NUM_71_CHANNELS] = [
                    &self.room_inputs[0][..frame_len],
                    &self.room_inputs[1][..frame_len],
                    &self.room_inputs[2][..frame_len],
                    &self.room_inputs[3][..frame_len],
                    &self.room_inputs[4][..frame_len],
                    &self.room_inputs[5][..frame_len],
                    &self.room_inputs[6][..frame_len],
                    &self.room_inputs[7][..frame_len],
                ];
                convolver.process_block(smooth_refs, &UNITY_7, dst_l, dst_r);
                add_lfe_equal(&self.lfe_scratch, self.lfe_linear, frame_len, dst_l, dst_r);
            }
        }
    }

    fn prepare_working_inputs(
        &mut self,
        inputs_8ch: [&[f32]; NUM_71_CHANNELS],
        bed_muted_override_8ch: Option<[&[f32]; NUM_71_CHANNELS]>,
        frame_len: usize,
    ) -> u8 {
        let mut moving_mask = 0u8;
        for ch in 0..NUM_71_CHANNELS {
            let full = inputs_8ch[ch];
            let full_lim = frame_len.min(full.len());
            let dst = &mut self.working_inputs[ch][..frame_len];
            match bed_muted_override_8ch {
                Some(dyn_8ch) => {
                    let dyn_buf = dyn_8ch[ch];
                    let dyn_lim = frame_len.min(dyn_buf.len());
                    let mut dyn_active = false;
                    for (i, d) in dst.iter_mut().enumerate() {
                        let f_s = if i < full_lim { sanitize(full[i]) } else { 0.0 };
                        let d_s = if i < dyn_lim { sanitize(dyn_buf[i]) } else { 0.0 };
                        if d_s.abs() > 1e-6 {
                            dyn_active = true;
                        }
                        let t = self.bed_mute_curve[i];
                        *d = f_s * (1.0 - t) + d_s * t;
                    }
                    if dyn_active {
                        moving_mask |= 1u8 << ch;
                    }
                }
                None => {
                    for (i, d) in dst.iter_mut().enumerate() {
                        let f_s = if i < full_lim { sanitize(full[i]) } else { 0.0 };
                        let t = self.bed_mute_curve[i];
                        *d = f_s * (1.0 - t);
                    }
                }
            }
        }
        moving_mask
    }

    fn advance_gain_curves(&mut self, frame_len: usize) {
        for ch in 0..NUM_71_CHANNELS {
            let curve = &mut self.gain_curve[ch][..frame_len];
            let mut rem = self.ramp_samples_remaining[ch];
            if rem == 0 {
                curve.fill(self.current_linear_gains[ch]);
            } else {
                let mut g = self.current_linear_gains[ch];
                let step = self.ramp_step_per_sample[ch];
                let target = self.target_linear_gains[ch];
                for slot in curve.iter_mut() {
                    if rem > 0 {
                        rem -= 1;
                        g = if rem == 0 { target } else { g + step };
                    }
                    *slot = g;
                }
                self.current_linear_gains[ch] = g;
                self.ramp_samples_remaining[ch] = rem;
                if rem == 0 {
                    self.ramp_step_per_sample[ch] = 0.0;
                }
            }
        }
    }

    fn advance_bed_mute_curve(&mut self, frame_len: usize) {
        let curve = &mut self.bed_mute_curve[..frame_len];
        let mut rem = self.bed_mute_remaining;
        if rem == 0 {
            curve.fill(self.bed_mute_current);
        } else {
            let mut v = self.bed_mute_current;
            let step = self.bed_mute_step;
            let target = self.bed_mute_target;
            for slot in curve.iter_mut() {
                if rem > 0 {
                    rem -= 1;
                    v = if rem == 0 { target } else { v + step };
                }
                *slot = v;
            }
            self.bed_mute_current = v;
            self.bed_mute_remaining = rem;
            if rem == 0 {
                self.bed_mute_step = 0.0;
            }
        }
    }

    fn refresh_speaker_gains(&mut self, snap: bool) {
        let mut mask = 0u8;
        let solo = self.params.solo_channel.filter(|&s| s < NUM_71_CHANNELS as u8);
        for speaker in Speaker71::ALL {
            let ch = speaker.index();
            let active = match solo {
                Some(solo_idx) => ch == usize::from(solo_idx),
                None => (self.params.mute_mask & speaker.mask_bit()) == 0,
            };
            let target = if active {
                let db = self.params.channel_gains_db[ch]
                    .clamp(MIN_CHANNEL_GAIN_DB, MAX_CHANNEL_GAIN_DB);
                db_to_linear(db)
            } else {
                0.0
            };
            if active {
                mask |= speaker.mask_bit();
            }

            if snap {
                self.target_linear_gains[ch] = target;
                self.current_linear_gains[ch] = target;
                self.ramp_step_per_sample[ch] = 0.0;
                self.ramp_samples_remaining[ch] = 0;
            } else if (target - self.target_linear_gains[ch]).abs() > 1e-7 {
                self.target_linear_gains[ch] = target;
                self.ramp_step_per_sample[ch] =
                    (target - self.current_linear_gains[ch]) / (self.gain_ramp_samples as f32);
                self.ramp_samples_remaining[ch] = self.gain_ramp_samples;
            }
        }
        self.unmuted_mask = mask;
    }

    fn refresh_bed_mute_ramp(&mut self, snap: bool) {
        let target = if self.params.mute_bed { 1.0 } else { 0.0 };
        if snap {
            self.bed_mute_target = target;
            self.bed_mute_current = target;
            self.bed_mute_step = 0.0;
            self.bed_mute_remaining = 0;
        } else if (target - self.bed_mute_target).abs() > 1e-7 {
            self.bed_mute_target = target;
            self.bed_mute_step = (target - self.bed_mute_current) / (self.gain_ramp_samples as f32);
            self.bed_mute_remaining = self.gain_ramp_samples;
        }
    }
}

// Re-implement process_block telemetry update cleanly using out_left/out_right slices.
impl Binaural71Engine {
    /// Internal helper called right after limiter in `process_block`.
    fn finalize_telemetry_with_outputs(
        &mut self,
        out_left: &[f32],
        out_right: &[f32],
        frame_len: usize,
        moving_object_mask: u8,
        pinged_speaker: Option<u8>,
    ) {
        let mut peak_l = 0.0_f32;
        let mut peak_r = 0.0_f32;
        let mut sum_sq_l = 0.0_f64;
        let mut sum_sq_r = 0.0_f64;
        for (&l, &r) in out_left[..frame_len].iter().zip(&out_right[..frame_len]) {
            peak_l = peak_l.max(l.abs());
            peak_r = peak_r.max(r.abs());
            sum_sq_l += f64::from(l) * f64::from(l);
            sum_sq_r += f64::from(r) * f64::from(r);
        }

        let inv_n = 1.0 / (frame_len as f64);
        let rms_l = (sum_sq_l * inv_n).sqrt() as f32;
        let rms_r = (sum_sq_r * inv_n).sqrt() as f32;
        let left_rms_db = linear_to_dbfs(rms_l);
        let right_rms_db = linear_to_dbfs(rms_r);
        let left_peak_db = linear_to_dbfs(peak_l);
        let right_peak_db = linear_to_dbfs(peak_r);

        let analysis_channels = match self.current_mode {
            SpatialMode::Upmix71 => &self.upmix_smoothed,
            SpatialMode::Bypass | SpatialMode::VirtualStereo | SpatialMode::Native71 => {
                &self.smoothed_inputs
            }
        };

        let tracked_point = self.centroid_tracker.analyze(analysis_channels, frame_len);
        let channel_rms_db = *self.centroid_tracker.channel_rms_db();
        let lfe_rms_db = channel_rms_db[Speaker71::Lfe.index()];

        if self.current_mode == SpatialMode::Bypass {
            self.multi_band_tracker.analyze_silence(lfe_rms_db, frame_len);
        } else {
            let (band_matrix, fft_size) = match self.active_slot {
                ConvolverSlot::A => (
                    *self.convolver_a.band_energy_matrix(),
                    self.convolver_a.fft_size(),
                ),
                ConvolverSlot::B => (
                    *self.convolver_b.band_energy_matrix(),
                    self.convolver_b.fft_size(),
                ),
            };
            self.multi_band_tracker
                .analyze_block(&band_matrix, lfe_rms_db, false, frame_len, fft_size);
        }

        let (objects, active_band_count, lfe_pulse_level) =
            self.multi_band_tracker.telemetry_snapshot();

        let mut active_mask = 0u8;
        for (ch, ch_buf) in analysis_channels.iter().enumerate() {
            let bit = 1u8 << ch;
            if (self.unmuted_mask & bit) != 0
                && ch_buf[..frame_len].iter().any(|&s| s.abs() > 1e-6)
            {
                active_mask |= bit;
            }
        }

        self.telemetry = BinauralTelemetry {
            left_rms_db,
            right_rms_db,
            left_peak_db,
            right_peak_db,
            ild_db: left_rms_db - right_rms_db,
            channel_rms_db,
            channel_gains_linear: self.current_linear_gains,
            tracked_object: tracked_point,
            lfe_pulse_level,
            objects,
            active_band_count,
            active_speaker_mask: active_mask,
            moving_object_mask,
            pinged_speaker,
            mute_bed_active: self.params.mute_bed,
        };
    }
}

fn render_bypass(
    smoothed: &[Vec<f32>; NUM_71_CHANNELS],
    lfe_scratch: &[f32],
    lfe_linear: f32,
    frame_len: usize,
    out_left: &mut [f32],
    out_right: &mut [f32],
) {
    let fl = &smoothed[Speaker71::Fl.index()][..frame_len];
    let fr = &smoothed[Speaker71::Fr.index()][..frame_len];
    let fc = &smoothed[Speaker71::Fc.index()][..frame_len];
    let bl = &smoothed[Speaker71::Bl.index()][..frame_len];
    let br = &smoothed[Speaker71::Br.index()][..frame_len];
    let sl = &smoothed[Speaker71::Sl.index()][..frame_len];
    let sr = &smoothed[Speaker71::Sr.index()][..frame_len];

    for i in 0..frame_len {
        let lfe = lfe_scratch[i] * lfe_linear;
        let center = fc[i] * INV_SQRT2;
        out_left[i] = fl[i] + center + (sl[i] + bl[i]) * INV_SQRT2 + lfe;
        out_right[i] = fr[i] + center + (sr[i] + br[i]) * INV_SQRT2 + lfe;
    }
}

fn downmix_to_stereo_slices(
    channels: &[Vec<f32>; NUM_71_CHANNELS],
    frame_len: usize,
    out_left: &mut [f32],
    out_right: &mut [f32],
) {
    let fl = &channels[Speaker71::Fl.index()][..frame_len];
    let fr = &channels[Speaker71::Fr.index()][..frame_len];
    let fc = &channels[Speaker71::Fc.index()][..frame_len];
    let bl = &channels[Speaker71::Bl.index()][..frame_len];
    let br = &channels[Speaker71::Br.index()][..frame_len];
    let sl = &channels[Speaker71::Sl.index()][..frame_len];
    let sr = &channels[Speaker71::Sr.index()][..frame_len];

    for i in 0..frame_len {
        let center = fc[i] * INV_SQRT2;
        out_left[i] = fl[i] + center + (sl[i] + bl[i]) * INV_SQRT2;
        out_right[i] = fr[i] + center + (sr[i] + br[i]) * INV_SQRT2;
    }
}

fn add_lfe_equal(
    lfe: &[f32],
    lfe_linear: f32,
    frame_len: usize,
    out_left: &mut [f32],
    out_right: &mut [f32],
) {
    if lfe_linear == 0.0 {
        return;
    }
    for i in 0..frame_len {
        let v = lfe[i] * lfe_linear;
        out_left[i] += v;
        out_right[i] += v;
    }
}

#[inline]
fn sanitize(v: f32) -> f32 {
    if v.is_finite() { v } else { 0.0 }
}

#[inline]
fn db_to_linear(db: f32) -> f32 {
    if db.is_finite() {
        10.0_f32.powf(db / 20.0)
    } else {
        1.0
    }
}

#[inline]
fn linear_to_dbfs(linear: f32) -> f32 {
    if !linear.is_finite() || linear <= 1e-6 {
        -96.0
    } else {
        (20.0 * f64::from(linear).log10() as f32).max(-96.0)
    }
}
