//! Fast offline diagnostic verification for any [`HrirPack`] (bundled or user-imported).

use crate::dsp::dither::XorShift64Star;

use super::convolver::prepare_hrir_pack;
use super::engine::Binaural71Engine;
use super::hrir::HrirPack;
use super::layout71::{BLOCK_SIZE, BinauralParams, NUM_71_CHANNELS, SAMPLE_RATE_48K, SpatialMode, Speaker71};

const BURST_BLOCKS: usize = 4;
const MIN_LATERAL_ILD_DB: f32 = 0.5;
const MAX_CENTER_DIFF_DB: f32 = 2.5;
const FRONT_REAR_DELTA_THRESHOLD: f32 = 0.05;

/// Diagnostic verification report returned by [`run_hrir_self_check`].
#[derive(Debug, Clone, Default)]
pub struct HrirSelfCheckReport {
    pub passed: bool,
    pub fl_left_right_db: f32,
    pub fr_right_left_db: f32,
    pub fl_right_crossfeed_rms: f32,
    pub front_rear_difference_db: f32,
    pub fc_center_balance_db: f32,
    pub message: String,
}

/// Runs deterministic broadband pink noise bursts through a temporary [`Binaural71Engine`]
/// on `FL`, `FR`, `FC`, and `BL` to verify hemisphere ILD, crossfeed, front/rear distinction,
/// and center balance.
pub fn run_hrir_self_check(pack: &HrirPack) -> HrirSelfCheckReport {
    let sample_rate = if pack.sample_rate > 0 {
        pack.sample_rate
    } else {
        SAMPLE_RATE_48K
    };
    let mut engine = Binaural71Engine::new(sample_rate, BLOCK_SIZE);
    let prepared = prepare_hrir_pack(pack, BLOCK_SIZE);
    engine.load_prepared_pack(prepared);
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        headroom_db: 0.0,
        lfe_gain_db: -6.0,
        // Measures the HRIR pack itself, so the room geometry must not colour the result.
        room_distance_model: false,
        ..BinauralParams::default()
    });

    let tail_blocks = pack.impulse_length.div_ceil(BLOCK_SIZE).clamp(1, 8);
    let total_blocks = BURST_BLOCKS + tail_blocks;
    let burst = generate_broadband_burst(BURST_BLOCKS * BLOCK_SIZE);

    let (fl_l, fl_r) = render_speaker(&mut engine, Speaker71::Fl, &burst, total_blocks);
    let (fr_l, fr_r) = render_speaker(&mut engine, Speaker71::Fr, &burst, total_blocks);
    let (fc_l, fc_r) = render_speaker(&mut engine, Speaker71::Fc, &burst, total_blocks);
    let (bl_l, bl_r) = render_speaker(&mut engine, Speaker71::Bl, &burst, total_blocks);

    let fl_left_rms = rms(&fl_l);
    let fl_right_rms = rms(&fl_r);
    let fl_left_right_db = linear_to_db(fl_left_rms) - linear_to_db(fl_right_rms);

    let fr_left_rms = rms(&fr_l);
    let fr_right_rms = rms(&fr_r);
    let fr_right_left_db = linear_to_db(fr_right_rms) - linear_to_db(fr_left_rms);

    let fc_left_rms = rms(&fc_l);
    let fc_right_rms = rms(&fc_r);
    let fc_center_balance_db = (linear_to_db(fc_left_rms) - linear_to_db(fc_right_rms)).abs();

    let fl_right_crossfeed_rms = fl_right_rms;
    let delta = compute_normalized_delta(&fl_l, &fl_r, &bl_l, &bl_r);
    let front_rear_difference_db = 20.0 * f64::from(delta.max(1e-7)).log10() as f32;

    let fl_ok = fl_left_right_db > MIN_LATERAL_ILD_DB;
    let fr_ok = fr_right_left_db > MIN_LATERAL_ILD_DB;
    let crossfeed_ok = fl_right_crossfeed_rms > 1e-5;
    let front_rear_ok = delta > FRONT_REAR_DELTA_THRESHOLD;
    let center_ok = fc_center_balance_db <= MAX_CENTER_DIFF_DB;
    let passed = fl_ok && fr_ok && crossfeed_ok && front_rear_ok && center_ok;

    let tick = |ok: bool| if ok { "OK" } else { "FAIL" };
    let message = format!(
        "FL->L {} | FR->R {} | Crossfeed {} | Front!=Rear {} | Center {}",
        tick(fl_ok),
        tick(fr_ok),
        tick(crossfeed_ok),
        tick(front_rear_ok),
        tick(center_ok)
    );

    HrirSelfCheckReport {
        passed,
        fl_left_right_db,
        fr_right_left_db,
        fl_right_crossfeed_rms,
        front_rear_difference_db,
        fc_center_balance_db,
        message,
    }
}

fn render_speaker(
    engine: &mut Binaural71Engine,
    speaker: Speaker71,
    burst: &[f32],
    total_blocks: usize,
) -> (Vec<f32>, Vec<f32>) {
    engine.reset_state();
    let total_samples = total_blocks * BLOCK_SIZE;
    let mut out_left = vec![0.0_f32; total_samples];
    let mut out_right = vec![0.0_f32; total_samples];
    let mut speaker_buf = [0.0_f32; BLOCK_SIZE];
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut block_l = [0.0_f32; BLOCK_SIZE];
    let mut block_r = [0.0_f32; BLOCK_SIZE];

    for b in 0..total_blocks {
        let offset = b * BLOCK_SIZE;
        speaker_buf.fill(0.0);
        if offset < burst.len() {
            let copy_len = BLOCK_SIZE.min(burst.len() - offset);
            speaker_buf[..copy_len].copy_from_slice(&burst[offset..offset + copy_len]);
        }

        let ch_idx = speaker.index();
        let inputs: [&[f32]; NUM_71_CHANNELS] = core::array::from_fn(|i| {
            if i == ch_idx {
                &speaker_buf[..]
            } else {
                &silent[..]
            }
        });

        engine.process_block(inputs, None, &mut block_l, &mut block_r);
        out_left[offset..offset + BLOCK_SIZE].copy_from_slice(&block_l);
        out_right[offset..offset + BLOCK_SIZE].copy_from_slice(&block_r);
    }

    (out_left, out_right)
}

fn generate_broadband_burst(length: usize) -> Vec<f32> {
    let mut rng = XorShift64Star::new(42);
    let mut b0 = 0.0_f32;
    let mut b1 = 0.0_f32;
    let mut b2 = 0.0_f32;
    let mut hp_prev_x = 0.0_f32;
    let mut hp_prev_y = 0.0_f32;
    let hp_alpha = 0.984_f32;
    let mut out = Vec::with_capacity(length);

    for _ in 0..length {
        let white = (rng.next_f64() * 2.0 - 1.0) as f32;
        b0 = 0.997 * b0 + white * 0.099;
        b1 = 0.985 * b1 + white * 0.20;
        b2 = 0.950 * b2 + white * 0.30;
        let pink = (b0 + b1 + b2 + white * 0.45) * 0.12;
        let hp = (pink - hp_prev_x) + hp_alpha * hp_prev_y;
        hp_prev_x = pink;
        hp_prev_y = hp;
        out.push(hp);
    }
    out
}

fn compute_normalized_delta(al: &[f32], ar: &[f32], bl: &[f32], br: &[f32]) -> f32 {
    let n = al.len().min(ar.len()).min(bl.len()).min(br.len()).max(1);
    let rms_a = (0.5 * (mean_sq(&al[..n]) + mean_sq(&ar[..n]))).sqrt().max(1e-9);
    let rms_b = (0.5 * (mean_sq(&bl[..n]) + mean_sq(&br[..n]))).sqrt().max(1e-9);
    let inv_a = 1.0 / rms_a;
    let inv_b = 1.0 / rms_b;

    let mut diff_sq = 0.0_f64;
    for i in 0..n {
        let dl = f64::from(al[i]) * inv_a - f64::from(bl[i]) * inv_b;
        let dr = f64::from(ar[i]) * inv_a - f64::from(br[i]) * inv_b;
        diff_sq += dl * dl + dr * dr;
    }
    (diff_sq / (2.0 * (n as f64))).sqrt() as f32
}

fn mean_sq(data: &[f32]) -> f64 {
    if data.is_empty() {
        return 0.0;
    }
    let sum: f64 = data.iter().map(|&v| f64::from(v) * f64::from(v)).sum();
    sum / (data.len() as f64)
}

fn rms(data: &[f32]) -> f32 {
    mean_sq(data).sqrt() as f32
}

fn linear_to_db(value: f32) -> f32 {
    if value <= 1e-7 {
        -140.0
    } else {
        20.0 * f64::from(value).log10() as f32
    }
}
