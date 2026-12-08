//! Zero-allocation real-time 8-channel RMS metering, 2D spatial centroid tracking,
//! and 5-band acoustic object estimation.

use super::convolver::BAND_COUNT;
use super::layout71::{
    AcousticObjectEstimate, DIRECTIONAL_COUNT, NUM_71_CHANNELS, SpatialPoint, Speaker71,
};

const MIN_DB: f32 = -96.0;
const CENTROID_TAU_SEC: f32 = 0.020;
const OBJECT_TAU_SEC: f32 = 0.045;
const TRANSIENT_DECAY_TAU_SEC: f32 = 0.025;
const FLUX_BASELINE_TAU_SEC: f32 = 0.030;
const FLUX_EMA_MARGIN: f32 = 1.15;
const SURROUND_FOCUS_FRONT_WEIGHT: f32 = 0.25;
const ACTIVE_DB_THRESHOLD: f32 = -55.0;
const TOTAL_BANDS: usize = 5;
const TRANSIENT_INDEX: usize = 4;

fn dir_unit_xy(speaker: Speaker71) -> (f32, f32) {
    let rad = f64::from(speaker.azimuth_deg()).to_radians();
    (rad.sin() as f32, rad.cos() as f32)
}

#[inline]
fn smoothing_alpha(frame_count: usize, sample_rate: u32, tau_sec: f32) -> f32 {
    if frame_count == 0 || sample_rate == 0 || tau_sec <= 0.0 {
        return 1.0;
    }
    let dt = (frame_count as f64) / f64::from(sample_rate);
    (1.0 - (-dt / f64::from(tau_sec)).exp()).clamp(0.0, 1.0) as f32
}

#[inline]
fn decay_factor(frame_count: usize, sample_rate: u32, tau_sec: f32) -> f32 {
    if frame_count == 0 || sample_rate == 0 || tau_sec <= 0.0 {
        return 0.0;
    }
    let dt = (frame_count as f64) / f64::from(sample_rate);
    (-dt / f64::from(tau_sec)).exp().clamp(0.0, 1.0) as f32
}

/// Real-time 8-channel post-mixer RMS meter and 2D energy-vector centroid tracker.
#[derive(Debug, Clone)]
pub struct SpatialCentroidTracker {
    sample_rate: u32,
    channel_rms_db: [f32; NUM_71_CHANNELS],
    channel_mean_sq: [f64; NUM_71_CHANNELS],
    current_point: SpatialPoint,
    smoothed_x: f32,
    smoothed_y: f32,
    has_active_history: bool,
    min_mean_sq: f64,
    active_rms_threshold: f32,
}

impl SpatialCentroidTracker {
    pub fn new(sample_rate: u32) -> Self {
        Self {
            sample_rate: sample_rate.max(1),
            channel_rms_db: [MIN_DB; NUM_71_CHANNELS],
            channel_mean_sq: [0.0; NUM_71_CHANNELS],
            current_point: SpatialPoint::default(),
            smoothed_x: 0.0,
            smoothed_y: 0.0,
            has_active_history: false,
            min_mean_sq: 10.0_f64.powf(f64::from(MIN_DB) / 10.0),
            active_rms_threshold: 10.0_f32.powf(-55.0 / 20.0),
        }
    }

    #[inline]
    pub fn channel_rms_db(&self) -> &[f32; NUM_71_CHANNELS] {
        &self.channel_rms_db
    }

    #[inline]
    pub fn current_point(&self) -> SpatialPoint {
        self.current_point
    }

    /// Analyzes `frame_count` samples across 8 planar channels (`Speaker71` order).
    /// Zero heap allocations.
    pub fn analyze(&mut self, channels: &[Vec<f32>; NUM_71_CHANNELS], frame_count: usize) -> SpatialPoint {
        for (ch, buf) in channels.iter().enumerate() {
            let n = frame_count.min(buf.len());
            if n > 0 {
                let mut sum_sq = 0.0_f64;
                for &s in &buf[..n] {
                    let d = f64::from(s);
                    sum_sq += d * d;
                }
                let mean_sq = sum_sq / (n as f64);
                self.channel_mean_sq[ch] = mean_sq;
                self.channel_rms_db[ch] = if mean_sq <= self.min_mean_sq {
                    MIN_DB
                } else {
                    (10.0 * mean_sq.log10() as f32).max(MIN_DB)
                };
            } else {
                self.channel_mean_sq[ch] = 0.0;
                self.channel_rms_db[ch] = MIN_DB;
            }
        }

        let mut total_energy = 0.0_f64;
        let mut weighted_x = 0.0_f64;
        let mut weighted_y = 0.0_f64;
        for speaker in Speaker71::DIRECTIONAL {
            let energy = self.channel_mean_sq[speaker.index()];
            let (dx, dy) = dir_unit_xy(speaker);
            total_energy += energy;
            weighted_x += energy * f64::from(dx);
            weighted_y += energy * f64::from(dy);
        }

        let total_rms = total_energy.sqrt() as f32;
        let alpha = smoothing_alpha(frame_count, self.sample_rate, CENTROID_TAU_SEC);
        if total_rms >= self.active_rms_threshold && total_energy > 0.0 {
            let raw_x = (weighted_x / total_energy).clamp(-1.0, 1.0) as f32;
            let raw_y = (weighted_y / total_energy).clamp(-1.0, 1.0) as f32;
            if !self.has_active_history {
                self.smoothed_x = raw_x;
                self.smoothed_y = raw_y;
                self.has_active_history = true;
            } else {
                self.smoothed_x += alpha * (raw_x - self.smoothed_x);
                self.smoothed_y += alpha * (raw_y - self.smoothed_y);
            }
            self.current_point = SpatialPoint {
                x: self.smoothed_x,
                y: self.smoothed_y,
                active: true,
            };
        } else {
            let decay = 1.0 - alpha;
            self.smoothed_x *= decay;
            self.smoothed_y *= decay;
            self.has_active_history = false;
            self.current_point = SpatialPoint {
                x: self.smoothed_x,
                y: self.smoothed_y,
                active: false,
            };
        }

        self.current_point
    }

    pub fn reset(&mut self) {
        self.channel_rms_db.fill(MIN_DB);
        self.channel_mean_sq.fill(0.0);
        self.smoothed_x = 0.0;
        self.smoothed_y = 0.0;
        self.has_active_history = false;
        self.current_point = SpatialPoint::default();
    }
}

/// Real-time 5-band acoustic object tracker consuming [`super::convolver::PartitionedConvolver`]'s
/// 7×4 speaker-band energy matrix without performing extra FFTs.
#[derive(Debug, Clone)]
pub struct MultiBandObjectTracker {
    sample_rate: u32,
    band_energy: [f32; TOTAL_BANDS],
    band_energy_db: [f32; TOTAL_BANDS],
    band_confidence: [f32; TOTAL_BANDS],
    smoothed_x: [f32; TOTAL_BANDS],
    smoothed_y: [f32; TOTAL_BANDS],
    band_active: [bool; TOTAL_BANDS],
    has_active_history: [bool; TOTAL_BANDS],

    prev_speaker_wide: [f32; DIRECTIONAL_COUNT],
    speaker_wide_ema: [f32; DIRECTIONAL_COUNT],
    held_transient_flux: [f32; DIRECTIONAL_COUNT],
    scratch_energies: [f32; DIRECTIONAL_COUNT],

    last_lfe_rms_db: f32,
    min_energy: f32,
    active_energy_threshold: f32,
}

impl MultiBandObjectTracker {
    pub fn new(sample_rate: u32) -> Self {
        Self {
            sample_rate: sample_rate.max(1),
            band_energy: [0.0; TOTAL_BANDS],
            band_energy_db: [MIN_DB; TOTAL_BANDS],
            band_confidence: [0.0; TOTAL_BANDS],
            smoothed_x: [0.0; TOTAL_BANDS],
            smoothed_y: [0.0; TOTAL_BANDS],
            band_active: [false; TOTAL_BANDS],
            has_active_history: [false; TOTAL_BANDS],
            prev_speaker_wide: [0.0; DIRECTIONAL_COUNT],
            speaker_wide_ema: [0.0; DIRECTIONAL_COUNT],
            held_transient_flux: [0.0; DIRECTIONAL_COUNT],
            scratch_energies: [0.0; DIRECTIONAL_COUNT],
            last_lfe_rms_db: MIN_DB,
            min_energy: 10.0_f64.powf(f64::from(MIN_DB) / 10.0) as f32,
            active_energy_threshold: 10.0_f64.powf(f64::from(ACTIVE_DB_THRESHOLD) / 10.0) as f32,
        }
    }

    pub fn analyze_block(
        &mut self,
        band_energy_matrix: &[f32; DIRECTIONAL_COUNT * BAND_COUNT],
        lfe_rms_db: f32,
        surround_focus: bool,
        frame_count: usize,
        fft_size: usize,
    ) {
        self.last_lfe_rms_db = lfe_rms_db.max(MIN_DB);
        let norm = if fft_size > 0 && frame_count > 0 {
            2.0 / ((fft_size as f32) * (frame_count as f32))
        } else {
            0.0
        };

        // 1. Update the 4 spectral bands directly from the 7x4 forward-FFT matrix.
        for b in 0..BAND_COUNT {
            let mut raw_total = 0.0_f32;
            for s in 0..DIRECTIONAL_COUNT {
                let e = band_energy_matrix[s * BAND_COUNT + b] * norm;
                self.scratch_energies[s] = e;
                raw_total += e;
            }
            self.update_band(b, raw_total, surround_focus, frame_count, false);
        }

        // 2. Update TRANSIENT band via half-wave rectified spectral flux across bands 1..=3.
        let flux_decay = decay_factor(frame_count, self.sample_rate, TRANSIENT_DECAY_TAU_SEC);
        let ema_alpha = smoothing_alpha(frame_count, self.sample_rate, FLUX_BASELINE_TAU_SEC);
        let mut raw_flux_total = 0.0_f32;
        let mut prev_held_total = 0.0_f32;
        let mut held_total = 0.0_f32;

        for s in 0..DIRECTIONAL_COUNT {
            let base = s * BAND_COUNT;
            let curr_wide = (band_energy_matrix[base + 1]
                + band_energy_matrix[base + 2]
                + band_energy_matrix[base + 3])
                * norm;

            let baseline = self.prev_speaker_wide[s].max(self.speaker_wide_ema[s] * FLUX_EMA_MARGIN);
            let raw_flux = (curr_wide - baseline).max(0.0);

            self.prev_speaker_wide[s] = curr_wide;
            self.speaker_wide_ema[s] += ema_alpha * (curr_wide - self.speaker_wide_ema[s]);

            let prev_held = self.held_transient_flux[s];
            prev_held_total += prev_held;
            let held = raw_flux.max(prev_held * flux_decay);
            self.held_transient_flux[s] = held;
            self.scratch_energies[s] = held;
            held_total += held;
            raw_flux_total += raw_flux;
        }

        let force_snap =
            raw_flux_total > self.active_energy_threshold && raw_flux_total > prev_held_total * 0.5;
        self.update_band(
            TRANSIENT_INDEX,
            held_total,
            surround_focus,
            frame_count,
            force_snap,
        );
    }

    pub fn analyze_silence(&mut self, lfe_rms_db: f32, frame_count: usize) {
        self.last_lfe_rms_db = lfe_rms_db.max(MIN_DB);
        let decay = 1.0 - smoothing_alpha(frame_count, self.sample_rate, OBJECT_TAU_SEC);
        let flux_decay = decay_factor(frame_count, self.sample_rate, TRANSIENT_DECAY_TAU_SEC);

        for s in 0..DIRECTIONAL_COUNT {
            self.prev_speaker_wide[s] = 0.0;
            self.speaker_wide_ema[s] *= flux_decay;
            self.held_transient_flux[s] *= flux_decay;
        }
        for b in 0..TOTAL_BANDS {
            self.band_energy[b] = 0.0;
            self.band_energy_db[b] = MIN_DB;
            self.band_confidence[b] = 0.0;
            self.smoothed_x[b] *= decay;
            self.smoothed_y[b] *= decay;
            self.band_active[b] = false;
            self.has_active_history[b] = false;
        }
    }

    /// Returns all 5 tracked bands (`LowMid, VocalMid, Presence, AirFx, Transient`).
    pub fn band_estimates(&self) -> [AcousticObjectEstimate; TOTAL_BANDS] {
        core::array::from_fn(|b| AcousticObjectEstimate {
            band: b as u8,
            x: self.smoothed_x[b],
            y: self.smoothed_y[b],
            energy_db: self.band_energy_db[b],
            confidence: self.band_confidence[b],
            active: self.band_active[b],
        })
    }

    /// Returns the 4-slot telemetry objects, active band count, and normalized LFE pulse level.
    pub fn telemetry_snapshot(&self) -> ([AcousticObjectEstimate; 4], u8, f32) {
        let all = self.band_estimates();
        let mut out = [all[0], all[1], all[2], all[3]];
        if all[TRANSIENT_INDEX].active {
            if let Some(slot) = out.iter_mut().find(|o| !o.active) {
                *slot = all[TRANSIENT_INDEX];
            }
        }
        let active_count = all.iter().filter(|o| o.active).count() as u8;
        let lfe_pulse = if self.last_lfe_rms_db > -60.0 {
            ((self.last_lfe_rms_db + 60.0) / 54.0).clamp(0.0, 1.0)
        } else {
            0.0
        };
        (out, active_count, lfe_pulse)
    }

    pub fn reset(&mut self) {
        self.band_energy.fill(0.0);
        self.band_energy_db.fill(MIN_DB);
        self.band_confidence.fill(0.0);
        self.smoothed_x.fill(0.0);
        self.smoothed_y.fill(0.0);
        self.band_active.fill(false);
        self.has_active_history.fill(false);
        self.prev_speaker_wide.fill(0.0);
        self.speaker_wide_ema.fill(0.0);
        self.held_transient_flux.fill(0.0);
        self.scratch_energies.fill(0.0);
        self.last_lfe_rms_db = MIN_DB;
    }

    fn update_band(
        &mut self,
        band_idx: usize,
        raw_total: f32,
        surround_focus: bool,
        frame_count: usize,
        force_snap: bool,
    ) {
        self.band_energy[band_idx] = raw_total;
        let db = if raw_total <= self.min_energy {
            MIN_DB
        } else {
            (10.0 * f64::from(raw_total).log10() as f32).max(MIN_DB)
        };
        self.band_energy_db[band_idx] = db;

        let mut weighted_total = 0.0_f32;
        let mut vx = 0.0_f32;
        let mut vy = 0.0_f32;
        for (s, &speaker) in Speaker71::DIRECTIONAL.iter().enumerate() {
            let is_front = matches!(speaker, Speaker71::Fl | Speaker71::Fr | Speaker71::Fc);
            let w = if surround_focus && is_front {
                SURROUND_FOCUS_FRONT_WEIGHT
            } else {
                1.0
            };
            let e = self.scratch_energies[s] * w;
            let (dx, dy) = dir_unit_xy(speaker);
            weighted_total += e;
            vx += e * dx;
            vy += e * dy;
        }

        let alpha = smoothing_alpha(frame_count, self.sample_rate, OBJECT_TAU_SEC);
        if db > ACTIVE_DB_THRESHOLD && weighted_total > 0.0 {
            let raw_x = (vx / weighted_total).clamp(-1.0, 1.0);
            let raw_y = (vy / weighted_total).clamp(-1.0, 1.0);
            let r = raw_x.hypot(raw_y).clamp(0.0, 1.0);
            self.band_confidence[band_idx] = r;
            self.band_active[band_idx] = true;

            if !self.has_active_history[band_idx] || force_snap {
                self.smoothed_x[band_idx] = raw_x;
                self.smoothed_y[band_idx] = raw_y;
                self.has_active_history[band_idx] = true;
            } else {
                self.smoothed_x[band_idx] += alpha * (raw_x - self.smoothed_x[band_idx]);
                self.smoothed_y[band_idx] += alpha * (raw_y - self.smoothed_y[band_idx]);
            }
        } else {
            let decay = 1.0 - alpha;
            self.smoothed_x[band_idx] *= decay;
            self.smoothed_y[band_idx] *= decay;
            self.band_confidence[band_idx] = 0.0;
            self.band_active[band_idx] = false;
            self.has_active_history[band_idx] = false;
        }
    }
}
