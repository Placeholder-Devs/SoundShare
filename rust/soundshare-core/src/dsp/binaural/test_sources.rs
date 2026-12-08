//! Deterministic, real-time-safe synthetic 7.1 and moving-object test sources.
//! Zero heap allocations occur inside `next_block`.

use core::f64::consts::PI;

use crate::dsp::dither::XorShift64Star;

use super::layout71::{
    DIRECTIONAL_COUNT, NUM_71_CHANNELS, ObjectTrajectory, SpatialPoint, Speaker71,
    TestSourcePattern,
};

const LFE_PING_FREQ_HZ: f64 = 55.0;
const ORBIT_PERIOD_SEC: f64 = 6.0;
const MIN_SPEED: f32 = 0.25;
const MAX_SPEED: f32 = 2.0;
const INTERIOR_RADIUS: f32 = 0.45;
const INTERIOR_UNIFORM_GAIN: f32 = 0.377_964_47; // 1 / sqrt(7)
const LFE_CENTER_WARMTH_GAIN: f32 = 0.14;
const GAIN_EPSILON: f32 = 1e-4;
const MANUAL_SMOOTH_SAMPLES: usize = 128;

const HORIZONTAL_ANGLES_DEG: [f32; 8] = [0.0, 30.0, 90.0, 135.0, 225.0, 270.0, 330.0, 360.0];
const WALK_ORDER: [Speaker71; 8] = [
    Speaker71::Fl,
    Speaker71::Fc,
    Speaker71::Fr,
    Speaker71::Sr,
    Speaker71::Br,
    Speaker71::Bl,
    Speaker71::Sl,
    Speaker71::Lfe,
];
const MELODY_FREQS: [f64; 4] = [329.63, 392.00, 493.88, 587.33];

#[derive(Debug, Clone)]
pub(crate) struct PinkNoiseGenerator {
    seed: u64,
    rng: XorShift64Star,
    b0: f32,
    b1: f32,
    b2: f32,
    b3: f32,
    b4: f32,
    b5: f32,
    b6: f32,
}

impl PinkNoiseGenerator {
    pub fn new(seed: u64) -> Self {
        Self {
            seed,
            rng: XorShift64Star::new(seed),
            b0: 0.0,
            b1: 0.0,
            b2: 0.0,
            b3: 0.0,
            b4: 0.0,
            b5: 0.0,
            b6: 0.0,
        }
    }

    #[inline]
    pub fn next_sample(&mut self) -> f32 {
        let white = (self.rng.next_f64() * 2.0 - 1.0) as f32;
        self.b0 = 0.998_86 * self.b0 + white * 0.055_517_9;
        self.b1 = 0.993_32 * self.b1 + white * 0.075_075_9;
        self.b2 = 0.969_00 * self.b2 + white * 0.153_852;
        self.b3 = 0.866_50 * self.b3 + white * 0.310_485_6;
        self.b4 = 0.550_00 * self.b4 + white * 0.532_952_2;
        self.b5 = -0.761_6 * self.b5 - white * 0.016_898_0;
        let pink = (self.b0 + self.b1 + self.b2 + self.b3 + self.b4 + self.b5 + self.b6 + white * 0.536_2)
            * 0.11;
        self.b6 = white * 0.115_926;
        sanitize(pink).clamp(-0.95, 0.95)
    }

    pub fn reset(&mut self) {
        self.rng = XorShift64Star::new(self.seed);
        self.b0 = 0.0;
        self.b1 = 0.0;
        self.b2 = 0.0;
        self.b3 = 0.0;
        self.b4 = 0.0;
        self.b5 = 0.0;
        self.b6 = 0.0;
    }
}

/// Deterministic 600 ms speaker ping burst generator (pink noise or 55 Hz LFE sine).
#[derive(Debug, Clone)]
pub(crate) struct SpeakerPingOverlay {
    sample_rate: u32,
    duration_samples: usize,
    fade_samples: usize,
    pink: PinkNoiseGenerator,
    active_speaker: Option<Speaker71>,
    sample_pos: usize,
}

impl SpeakerPingOverlay {
    pub fn new(sample_rate: u32, seed: u64) -> Self {
        let sr = sample_rate.max(1) as usize;
        let duration_samples = ((sr * 600) / 1000).max(1);
        let fade_samples = ((sr * 5) / 1000).max(1);
        Self {
            sample_rate: sample_rate.max(1),
            duration_samples,
            fade_samples,
            pink: PinkNoiseGenerator::new(seed),
            active_speaker: None,
            sample_pos: 0,
        }
    }

    pub fn trigger(&mut self, speaker: Speaker71) {
        self.active_speaker = Some(speaker);
        self.sample_pos = 0;
    }

    #[inline]
    pub fn is_active(&self) -> bool {
        self.active_speaker.is_some()
    }

    #[inline]
    pub fn next_sample(&mut self) -> Option<(Speaker71, f32)> {
        let speaker = self.active_speaker?;
        if self.sample_pos >= self.duration_samples {
            self.active_speaker = None;
            return None;
        }
        let env = raised_cosine_envelope(self.sample_pos, self.duration_samples, self.fade_samples);
        let raw = if speaker == Speaker71::Lfe {
            0.35 * (2.0 * PI * LFE_PING_FREQ_HZ * (self.sample_pos as f64)
                / f64::from(self.sample_rate))
                .sin() as f32
        } else {
            self.pink.next_sample()
        };
        self.sample_pos += 1;
        if self.sample_pos >= self.duration_samples {
            self.active_speaker = None;
        }
        Some((speaker, sanitize(raw * env)))
    }

    pub fn reset(&mut self) {
        self.active_speaker = None;
        self.sample_pos = 0;
        self.pink.reset();
    }
}

#[inline]
fn raised_cosine_envelope(pos: usize, total_len: usize, fade_samples: usize) -> f32 {
    if pos >= total_len {
        return 0.0;
    }
    let ramp = fade_samples.min(total_len / 2);
    if ramp == 0 {
        return 1.0;
    }
    if pos < ramp {
        0.5 * (1.0 - (PI * (pos as f64) / (ramp as f64)).cos() as f32)
    } else if pos >= total_len - ramp {
        let rem = total_len - 1 - pos;
        0.5 * (1.0 - (PI * (rem as f64) / (ramp as f64)).cos() as f32)
    } else {
        1.0
    }
}

#[inline]
fn sanitize(v: f32) -> f32 {
    if v.is_finite() { v } else { 0.0 }
}

/// Constant-power pairwise VBAP gains around the 7 horizontal speakers.
pub(crate) fn compute_vbap_gains(angle_deg: f32, gains_out: &mut [f32; NUM_71_CHANNELS]) {
    gains_out.fill(0.0);
    let mut wrapped = angle_deg % 360.0;
    if wrapped < 0.0 {
        wrapped += 360.0;
    }

    let mut seg_idx = 0usize;
    while seg_idx < DIRECTIONAL_COUNT - 1 && wrapped >= HORIZONTAL_ANGLES_DEG[seg_idx + 1] {
        seg_idx += 1;
    }
    let start_angle = HORIZONTAL_ANGLES_DEG[seg_idx];
    let end_angle = HORIZONTAL_ANGLES_DEG[seg_idx + 1];
    let span = (end_angle - start_angle).max(1e-4);
    let t = ((wrapped - start_angle) / span).clamp(0.0, 1.0);
    let theta = f64::from(t) * (PI * 0.5);

    let sp_a = Speaker71::HORIZONTAL_CLOCKWISE[seg_idx];
    let sp_b = Speaker71::HORIZONTAL_CLOCKWISE[(seg_idx + 1) % DIRECTIONAL_COUNT];
    gains_out[sp_a.index()] = theta.cos() as f32;
    gains_out[sp_b.index()] = theta.sin() as f32;
}

/// Deterministic synthetic 7.1 & stereo calibration/demo test source.
#[derive(Debug, Clone)]
pub struct Synthetic71TestSource {
    sample_rate: u32,
    pattern: TestSourcePattern,
    ping_overlay: SpeakerPingOverlay,
    pink: PinkNoiseGenerator,
    active_speaker_mask: u8,
    walk_sample_pos: u64,
    orbit_sample_pos: u64,
    chord_sample_pos: u64,
    hp_prev_x: f32,
    hp_prev_y: f32,
    hp_alpha: f32,
    fade_samples: usize,
    orbit_period_samples: u64,
    walk_burst_samples: u64,
    walk_step_samples: u64,
    full_walk_samples: u64,
    vbap_gains: [f32; NUM_71_CHANNELS],
}

impl Synthetic71TestSource {
    pub fn new(sample_rate: u32) -> Self {
        let sr = sample_rate.max(1);
        let sr_u64 = u64::from(sr);
        let walk_burst_samples = (sr_u64 * 9) / 10;
        let walk_gap_samples = (sr_u64 * 25) / 100;
        let walk_step_samples = walk_burst_samples + walk_gap_samples;
        let fade_samples = ((sr as usize * 5) / 1000).max(1);
        let hp_alpha = (-2.0 * PI * 80.0 / f64::from(sr)).exp() as f32;
        Self {
            sample_rate: sr,
            pattern: TestSourcePattern::Walk71,
            ping_overlay: SpeakerPingOverlay::new(sr, 0x5049_4E4B_1357_2468),
            pink: PinkNoiseGenerator::new(0x5049_4E4B),
            active_speaker_mask: 0,
            walk_sample_pos: 0,
            orbit_sample_pos: 0,
            chord_sample_pos: 0,
            hp_prev_x: 0.0,
            hp_prev_y: 0.0,
            hp_alpha,
            fade_samples,
            orbit_period_samples: ((f64::from(sr) * ORBIT_PERIOD_SEC) as u64).max(1),
            walk_burst_samples,
            walk_step_samples,
            full_walk_samples: walk_step_samples * 8,
            vbap_gains: [0.0; NUM_71_CHANNELS],
        }
    }

    pub fn set_pattern(&mut self, pattern: TestSourcePattern) {
        if self.pattern != pattern {
            self.pattern = pattern;
            self.walk_sample_pos = 0;
            self.orbit_sample_pos = 0;
            self.chord_sample_pos = 0;
            self.hp_prev_x = 0.0;
            self.hp_prev_y = 0.0;
        }
    }

    pub fn trigger_ping(&mut self, speaker: Speaker71) {
        self.ping_overlay.trigger(speaker);
    }

    #[inline]
    pub fn active_speaker_mask(&self) -> u8 {
        self.active_speaker_mask
    }

    pub fn reset(&mut self) {
        self.walk_sample_pos = 0;
        self.orbit_sample_pos = 0;
        self.chord_sample_pos = 0;
        self.hp_prev_x = 0.0;
        self.hp_prev_y = 0.0;
        self.pink.reset();
        self.ping_overlay.reset();
        self.active_speaker_mask = 0;
    }

    /// Generates `len` samples into `out_8ch` (`Speaker71` order). Zero heap allocations.
    #[allow(clippy::needless_range_loop)]
    pub fn next_block(&mut self, out_8ch: [&mut [f32]; 8], len: usize) {
        let mut out_8ch = out_8ch;
        let frame_count = out_8ch.iter().map(|s| s.len()).min().unwrap_or(0).min(len);
        if frame_count == 0 {
            return;
        }
        for ch in &mut out_8ch {
            ch[..frame_count].fill(0.0);
        }

        if self.ping_overlay.is_active() {
            let mut mask = 0u8;
            for i in 0..frame_count {
                let Some((speaker, sample)) = self.ping_overlay.next_sample() else {
                    break;
                };
                if let Some(slot) = out_8ch[speaker.index()].get_mut(i) {
                    *slot = sample;
                }
                mask |= speaker.mask_bit();
            }
            self.active_speaker_mask = mask;
            return;
        }

        let mask = match self.pattern {
            TestSourcePattern::Walk71 => self.render_walk(&mut out_8ch, frame_count),
            TestSourcePattern::Orbit360 | TestSourcePattern::MovingObject => {
                self.render_orbit(&mut out_8ch, frame_count)
            }
            TestSourcePattern::StereoChord => self.render_stereo_chord(&mut out_8ch, frame_count),
            TestSourcePattern::PingOnly => 0,
        };
        self.active_speaker_mask = mask;
    }

    #[allow(clippy::needless_range_loop)]
    fn render_walk(&mut self, out_8ch: &mut [&mut [f32]; 8], frame_count: usize) -> u8 {
        let mut mask = 0u8;
        for i in 0..frame_count {
            let cycle_pos = self.walk_sample_pos % self.full_walk_samples;
            let speaker_idx = (cycle_pos / self.walk_step_samples) as usize;
            let step_pos = cycle_pos % self.walk_step_samples;

            if step_pos < self.walk_burst_samples {
                let speaker = WALK_ORDER[speaker_idx % WALK_ORDER.len()];
                let env = raised_cosine_envelope(
                    step_pos as usize,
                    self.walk_burst_samples as usize,
                    self.fade_samples,
                );
                let sample = if speaker == Speaker71::Lfe {
                    0.35 * (2.0 * PI * LFE_PING_FREQ_HZ * (step_pos as f64)
                        / f64::from(self.sample_rate))
                        .sin() as f32
                        * env
                } else {
                    self.filtered_pink_sample() * env
                };
                if let Some(slot) = out_8ch[speaker.index()].get_mut(i) {
                    *slot = sanitize(sample);
                }
                mask |= speaker.mask_bit();
            }
            self.walk_sample_pos += 1;
        }
        mask
    }

    #[allow(clippy::needless_range_loop)]
    fn render_orbit(&mut self, out_8ch: &mut [&mut [f32]; 8], frame_count: usize) -> u8 {
        let mut mask = 0u8;
        for i in 0..frame_count {
            let angle_deg = ((self.orbit_sample_pos % self.orbit_period_samples) as f64
                / (self.orbit_period_samples as f64)
                * 360.0) as f32;
            compute_vbap_gains(angle_deg, &mut self.vbap_gains);

            let fade_in = if (self.orbit_sample_pos as usize) < self.fade_samples {
                0.5 * (1.0 - (PI * (self.orbit_sample_pos as f64) / (self.fade_samples as f64)).cos() as f32)
            } else {
                1.0
            };
            let source = self.pink.next_sample() * fade_in;

            for speaker in Speaker71::HORIZONTAL_CLOCKWISE {
                let g = self.vbap_gains[speaker.index()];
                if g > 1e-4 {
                    out_8ch[speaker.index()][i] = sanitize(source * g);
                    mask |= speaker.mask_bit();
                }
            }
            self.orbit_sample_pos += 1;
        }
        mask
    }

    #[allow(clippy::needless_range_loop)]
    fn render_stereo_chord(&mut self, out_8ch: &mut [&mut [f32]; 8], frame_count: usize) -> u8 {
        let sr_f = f64::from(self.sample_rate);
        let step_samples = (self.sample_rate as u64 / 2).max(1);
        for i in 0..frame_count {
            let t = (self.chord_sample_pos as f64) / sr_f;
            let fade_in = if (self.chord_sample_pos as usize) < self.fade_samples {
                0.5 * (1.0 - (PI * (self.chord_sample_pos as f64) / (self.fade_samples as f64)).cos())
            } else {
                1.0
            };

            let lfo = 0.85 + 0.15 * (2.0 * PI * 0.25 * t).sin();
            let pad_l = (0.35 * (2.0 * PI * 130.81 * t).sin()
                + 0.28 * (2.0 * PI * 196.00 * t).sin()
                + 0.22 * (2.0 * PI * 329.63 * t).sin()
                + 0.15 * (2.0 * PI * 587.33 * t).sin())
                * lfo;
            let pad_r = (0.35 * (2.0 * PI * 130.81 * t).sin()
                + 0.28 * (2.0 * PI * 246.94 * t).sin()
                + 0.22 * (2.0 * PI * 392.00 * t).sin()
                + 0.15 * (2.0 * PI * 659.25 * t).sin())
                * lfo;

            let step_index = (self.chord_sample_pos / step_samples) as usize;
            let step_pos = (self.chord_sample_pos % step_samples) as usize;
            let note_time = (step_pos as f64) / sr_f;
            let attack = if step_pos < self.fade_samples {
                0.5 * (1.0 - (PI * (step_pos as f64) / (self.fade_samples as f64)).cos())
            } else {
                1.0
            };
            let pluck_env = attack * (-note_time * 7.5).exp();
            let freq = MELODY_FREQS[step_index % MELODY_FREQS.len()];
            let pluck = ((2.0 * PI * freq * t).sin() + 0.35 * (4.0 * PI * freq * t).sin())
                * pluck_env
                * 0.35;
            let left_tr = if step_index % 2 == 0 {
                pluck * 0.85
            } else {
                pluck * 0.35
            };
            let right_tr = if step_index % 2 == 1 {
                pluck * 0.85
            } else {
                pluck * 0.35
            };

            out_8ch[Speaker71::Fl.index()][i] = sanitize(((pad_l * 0.24 + left_tr) * fade_in) as f32);
            out_8ch[Speaker71::Fr.index()][i] = sanitize(((pad_r * 0.24 + right_tr) * fade_in) as f32);
            self.chord_sample_pos += 1;
        }
        Speaker71::Fl.mask_bit() | Speaker71::Fr.mask_bit()
    }

    #[inline]
    fn filtered_pink_sample(&mut self) -> f32 {
        let x = self.pink.next_sample();
        let y = self.hp_alpha * (self.hp_prev_y + x - self.hp_prev_x);
        self.hp_prev_x = x;
        self.hp_prev_y = y;
        sanitize(y).clamp(-0.95, 0.95)
    }
}

/// Real-time 8-channel moving-object spatialization test source.
#[derive(Debug, Clone)]
pub struct MovingObjectTestSource {
    sample_rate: u32,
    trajectory: ObjectTrajectory,
    tone: u8,
    speed: f32,
    manual_target: SpatialPoint,
    ping_overlay: SpeakerPingOverlay,
    pink: PinkNoiseGenerator,
    active_speaker_mask: u8,
    current_point: SpatialPoint,
    trajectory_phase: f64,
    tone_sample_pos: u64,
    current_x: f32,
    current_y: f32,
    last_azimuth_deg: f32,
    manual_initialized: bool,
    hp_prev_x: f32,
    hp_prev_y: f32,
    hp_alpha: f32,
    lfe_lp_state: f32,
    lfe_lp_alpha: f32,
    fade_samples: usize,
    click_period_samples: u64,
    click_burst_samples: usize,
    click_fade_samples: usize,
    gains_scratch: [f32; NUM_71_CHANNELS],
    ring_gains_scratch: [f32; NUM_71_CHANNELS],
}

impl MovingObjectTestSource {
    pub fn new(sample_rate: u32) -> Self {
        let sr = sample_rate.max(1);
        let initial_pt = evaluate_trajectory_point(
            ObjectTrajectory::Orbit360,
            0.0,
            SpatialPoint {
                x: 0.0,
                y: 1.0,
                active: true,
            },
        );
        Self {
            sample_rate: sr,
            trajectory: ObjectTrajectory::Orbit360,
            tone: 0,
            speed: 1.0,
            manual_target: SpatialPoint {
                x: 0.0,
                y: 1.0,
                active: true,
            },
            ping_overlay: SpeakerPingOverlay::new(sr, 0x4D4F_5645 ^ 0x2468_1357),
            pink: PinkNoiseGenerator::new(0x4D4F_5645),
            active_speaker_mask: 0,
            current_point: initial_pt,
            trajectory_phase: 0.0,
            tone_sample_pos: 0,
            current_x: initial_pt.x,
            current_y: initial_pt.y,
            last_azimuth_deg: 0.0,
            manual_initialized: false,
            hp_prev_x: 0.0,
            hp_prev_y: 0.0,
            hp_alpha: (-2.0 * PI * 80.0 / f64::from(sr)).exp() as f32,
            lfe_lp_state: 0.0,
            lfe_lp_alpha: (1.0 - (-2.0 * PI * 115.0 / f64::from(sr)).exp()) as f32,
            fade_samples: ((sr as usize * 5) / 1000).max(1),
            click_period_samples: (u64::from(sr) / 4).max(1),
            click_burst_samples: ((sr as usize * 3) / 1000).max(1),
            click_fade_samples: ((sr as usize) / 2000).max(1),
            gains_scratch: [0.0; NUM_71_CHANNELS],
            ring_gains_scratch: [0.0; NUM_71_CHANNELS],
        }
    }

    pub fn set_trajectory(&mut self, trajectory: ObjectTrajectory) {
        if self.trajectory != trajectory {
            self.trajectory = trajectory;
            self.trajectory_phase = 0.0;
            self.manual_initialized = false;
            if trajectory == ObjectTrajectory::ManualDrag {
                self.current_point = SpatialPoint {
                    x: self.manual_target.x,
                    y: self.manual_target.y,
                    active: true,
                };
            }
        }
    }

    pub fn set_speed(&mut self, speed: f32) {
        self.speed = if speed.is_finite() {
            speed.clamp(MIN_SPEED, MAX_SPEED)
        } else {
            1.0
        };
    }

    pub fn set_tone(&mut self, tone: u8) {
        self.tone = tone.min(2);
    }

    pub fn set_manual_position(&mut self, x: f32, y: f32) {
        let clamped = clamp_to_unit_disk(x, y);
        self.manual_target = clamped;
        if self.trajectory == ObjectTrajectory::ManualDrag && !self.manual_initialized {
            self.current_point = clamped;
        }
    }

    #[inline]
    pub fn current_point(&self) -> SpatialPoint {
        self.current_point
    }

    #[inline]
    pub fn active_speaker_mask(&self) -> u8 {
        self.active_speaker_mask
    }

    pub fn trigger_ping(&mut self, speaker: Speaker71) {
        self.ping_overlay.trigger(speaker);
    }

    pub fn reset(&mut self) {
        self.trajectory_phase = 0.0;
        self.tone_sample_pos = 0;
        self.hp_prev_x = 0.0;
        self.hp_prev_y = 0.0;
        self.lfe_lp_state = 0.0;
        self.last_azimuth_deg = 0.0;
        self.manual_initialized = false;
        self.pink.reset();
        self.ping_overlay.reset();
        let initial_pt = evaluate_trajectory_point(self.trajectory, 0.0, self.manual_target);
        self.current_x = initial_pt.x;
        self.current_y = initial_pt.y;
        self.current_point = initial_pt;
        self.active_speaker_mask = 0;
    }

    /// Generates `len` samples into `out_8ch` (`Speaker71` order). Zero heap allocations.
    #[allow(clippy::needless_range_loop)]
    pub fn next_block(&mut self, out_8ch: [&mut [f32]; 8], len: usize) {
        let mut out_8ch = out_8ch;
        let frame_count = out_8ch.iter().map(|s| s.len()).min().unwrap_or(0).min(len);
        if frame_count == 0 {
            return;
        }
        for ch in &mut out_8ch {
            ch[..frame_count].fill(0.0);
        }

        if self.ping_overlay.is_active() {
            let mut ping_mask = 0u8;
            for i in 0..frame_count {
                let Some((speaker, sample)) = self.ping_overlay.next_sample() else {
                    break;
                };
                out_8ch[speaker.index()][i] = sample;
                ping_mask |= speaker.mask_bit();
            }
            self.active_speaker_mask = ping_mask;
            return;
        }

        let phase_step = f64::from(self.speed) / (ORBIT_PERIOD_SEC * f64::from(self.sample_rate));
        let manual_goal = self.manual_target;
        let snap_manual =
            self.trajectory == ObjectTrajectory::ManualDrag && !self.manual_initialized;
        if snap_manual {
            self.current_x = manual_goal.x;
            self.current_y = manual_goal.y;
            self.manual_initialized = true;
        }
        let manual_start_x = self.current_x;
        let manual_start_y = self.current_y;
        let ramp_samples = frame_count.clamp(1, MANUAL_SMOOTH_SAMPLES);

        let mut mask = 0u8;
        for i in 0..frame_count {
            let (px, py) = if self.trajectory == ObjectTrajectory::ManualDrag {
                let (nx, ny) =
                    if snap_manual || (manual_start_x == manual_goal.x && manual_start_y == manual_goal.y) {
                        (manual_goal.x, manual_goal.y)
                    } else {
                        let alpha = if i + 1 >= ramp_samples {
                            1.0
                        } else {
                            ((i + 1) as f32) / (ramp_samples as f32)
                        };
                        (
                            manual_start_x + (manual_goal.x - manual_start_x) * alpha,
                            manual_start_y + (manual_goal.y - manual_start_y) * alpha,
                        )
                    };
                self.current_x = nx;
                self.current_y = ny;
                (nx, ny)
            } else {
                let pt = evaluate_trajectory_point(self.trajectory, self.trajectory_phase, manual_goal);
                self.current_x = pt.x;
                self.current_y = pt.y;
                self.trajectory_phase += phase_step;
                if self.trajectory_phase >= 1.0 {
                    self.trajectory_phase -= 1.0;
                }
                (pt.x, pt.y)
            };

            self.last_azimuth_deg = compute_spatial_gains(
                px,
                py,
                self.last_azimuth_deg,
                &mut self.ring_gains_scratch,
                &mut self.gains_scratch,
            );

            let fade_in = if (self.tone_sample_pos as usize) < self.fade_samples {
                0.5 * (1.0 - (PI * (self.tone_sample_pos as f64) / (self.fade_samples as f64)).cos() as f32)
            } else {
                1.0
            };
            let mono = self.next_tone_sample() * fade_in;

            for speaker in Speaker71::DIRECTIONAL {
                let g = self.gains_scratch[speaker.index()];
                if g > GAIN_EPSILON {
                    out_8ch[speaker.index()][i] = sanitize(mono * g);
                    mask |= speaker.mask_bit();
                }
            }

            let lfe_gain = self.gains_scratch[Speaker71::Lfe.index()];
            self.lfe_lp_state += self.lfe_lp_alpha * (mono - self.lfe_lp_state);
            if lfe_gain > GAIN_EPSILON {
                out_8ch[Speaker71::Lfe.index()][i] = sanitize(self.lfe_lp_state * lfe_gain);
                mask |= Speaker71::Lfe.mask_bit();
            }

            self.tone_sample_pos += 1;
        }

        self.current_point = SpatialPoint {
            x: self.current_x,
            y: self.current_y,
            active: mask != 0,
        };
        self.active_speaker_mask = mask;
    }

    fn next_tone_sample(&mut self) -> f32 {
        let sr_f = f64::from(self.sample_rate);
        match self.tone {
            0 => {
                let raw = self.pink.next_sample();
                let hp = self.hp_alpha * (self.hp_prev_y + raw - self.hp_prev_x);
                self.hp_prev_x = raw;
                self.hp_prev_y = hp;
                let t = (self.tone_sample_pos as f64) / sr_f;
                let pulse_env = 0.35 + 0.65 * (0.5 * (1.0 - (2.0 * PI * 2.0 * t).cos() as f32));
                sanitize(hp * pulse_env).clamp(-0.95, 0.95)
            }
            1 => {
                let pos_in_beat = (self.tone_sample_pos % self.click_period_samples) as usize;
                if pos_in_beat < self.click_burst_samples {
                    let env = raised_cosine_envelope(
                        pos_in_beat,
                        self.click_burst_samples,
                        self.click_fade_samples,
                    );
                    let t = (pos_in_beat as f64) / sr_f;
                    let impulse = (0.50 * (2.0 * PI * 1100.0 * t).sin()
                        + 0.30 * (2.0 * PI * 2650.0 * t).sin()
                        + 0.20 * f64::from(self.pink.next_sample())) as f32
                        * env
                        * 0.85;
                    sanitize(impulse)
                } else {
                    sanitize(self.pink.next_sample() * 0.02)
                }
            }
            _ => {
                let t = (self.tone_sample_pos as f64) / sr_f;
                let vibrato = 1.0 + 0.004 * (2.0 * PI * 4.5 * t).sin();
                let breath = 0.82 + 0.18 * (2.0 * PI * 0.35 * t).sin();
                let synth = (0.42 * (2.0 * PI * 146.83 * vibrato * t).sin()
                    + 0.28 * (2.0 * PI * 220.00 * vibrato * t).sin()
                    + 0.18 * (2.0 * PI * 293.66 * vibrato * t).sin()
                    + 0.12 * (2.0 * PI * 440.00 * vibrato * t).sin())
                    * breath
                    * 0.36;
                sanitize(synth as f32)
            }
        }
    }
}

fn clamp_to_unit_disk(x: f32, y: f32) -> SpatialPoint {
    let sx = sanitize(x);
    let sy = sanitize(y);
    let r = sx.hypot(sy);
    if r > 1.0 {
        SpatialPoint {
            x: sx / r,
            y: sy / r,
            active: true,
        }
    } else {
        SpatialPoint {
            x: sx,
            y: sy,
            active: true,
        }
    }
}

fn evaluate_trajectory_point(
    trajectory: ObjectTrajectory,
    phase: f64,
    manual_point: SpatialPoint,
) -> SpatialPoint {
    if trajectory == ObjectTrajectory::ManualDrag {
        return manual_point;
    }
    let theta = 2.0 * PI * phase;
    let (x, y) = match trajectory {
        ObjectTrajectory::Orbit360 => ((0.95 * theta.sin()) as f32, (0.95 * theta.cos()) as f32),
        ObjectTrajectory::Figure8 => (
            (0.90 * (2.0 * theta).sin()) as f32,
            (0.90 * theta.cos()) as f32,
        ),
        ObjectTrajectory::FrontToBack => (0.0, theta.cos() as f32),
        ObjectTrajectory::DiagonalSweep => (evaluate_diagonal_x(phase), evaluate_diagonal_y(phase)),
        ObjectTrajectory::ManualDrag => (0.0, 1.0),
    };
    SpatialPoint { x, y, active: true }
}

fn smoothstep01(u: f64) -> f64 {
    let t = u.clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

fn evaluate_diagonal_x(phase: f64) -> f32 {
    if phase < 0.35 {
        let s = smoothstep01(phase / 0.35);
        (-0.65 + (0.71 - (-0.65)) * s) as f32
    } else if phase < 0.50 {
        let s = smoothstep01((phase - 0.35) / 0.15);
        (0.71 + (0.65 - 0.71) * s) as f32
    } else if phase < 0.85 {
        let s = smoothstep01((phase - 0.50) / 0.35);
        (0.65 + (-0.71 - 0.65) * s) as f32
    } else {
        let s = smoothstep01((phase - 0.85) / 0.15);
        (-0.71 + (-0.65 - (-0.71)) * s) as f32
    }
}

fn evaluate_diagonal_y(phase: f64) -> f32 {
    if phase < 0.35 {
        let s = smoothstep01(phase / 0.35);
        (0.76 + (-0.71 - 0.76) * s) as f32
    } else if phase < 0.50 {
        let s = smoothstep01((phase - 0.35) / 0.15);
        (-0.71 + (0.76 - (-0.71)) * s) as f32
    } else if phase < 0.85 {
        let s = smoothstep01((phase - 0.50) / 0.35);
        (0.76 + (-0.71 - 0.76) * s) as f32
    } else {
        let s = smoothstep01((phase - 0.85) / 0.15);
        (-0.71 + (0.76 - (-0.71)) * s) as f32
    }
}

fn compute_spatial_gains(
    x: f32,
    y: f32,
    last_azimuth_deg: f32,
    ring_gains: &mut [f32; NUM_71_CHANNELS],
    gains_out: &mut [f32; NUM_71_CHANNELS],
) -> f32 {
    gains_out.fill(0.0);
    let sx = sanitize(x);
    let sy = sanitize(y);
    let raw_r = sx.hypot(sy);
    let r = raw_r.clamp(0.0, 1.0);

    let azimuth_deg = if raw_r > 1e-4 {
        f64::from(sx).atan2(f64::from(sy)).to_degrees() as f32
    } else {
        last_azimuth_deg
    };

    compute_vbap_gains(azimuth_deg, ring_gains);

    if r >= INTERIOR_RADIUS {
        for speaker in Speaker71::DIRECTIONAL {
            gains_out[speaker.index()] = ring_gains[speaker.index()];
        }
        gains_out[Speaker71::Lfe.index()] = 0.0;
        return azimuth_deg;
    }

    let t = (r / INTERIOR_RADIUS).clamp(0.0, 1.0);
    let ring_blend = t * t * (3.0 - 2.0 * t);
    let mut energy_sum = 0.0_f32;
    for speaker in Speaker71::DIRECTIONAL {
        let idx = speaker.index();
        let blended = ring_blend * ring_gains[idx] + (1.0 - ring_blend) * INTERIOR_UNIFORM_GAIN;
        gains_out[idx] = blended;
        energy_sum += blended * blended;
    }
    let inv_norm = 1.0 / energy_sum.max(1e-12).sqrt();
    for speaker in Speaker71::DIRECTIONAL {
        gains_out[speaker.index()] *= inv_norm;
    }
    gains_out[Speaker71::Lfe.index()] = LFE_CENTER_WARMTH_GAIN * (1.0 - ring_blend);
    azimuth_deg
}
