//! Parity and end-to-end verification suite for `soundshare_core::dsp::binaural`.

use core::f64::consts::PI;

use soundshare_core::dsp::binaural::{
    Binaural71Engine, BinauralParams, HeSuViRightOrder, HrirChannelLayout, HrirPack,
    MovingObjectTestSource, ObjectTrajectory, PartitionedConvolver, SpatialMode, Speaker71,
    StereoUpmixer, Surround51Mapping, Synthetic71TestSource, TestSourcePattern, BLOCK_SIZE,
    DIRECTIONAL_COUNT, NUM_71_CHANNELS, SAMPLE_RATE_48K, map_51_to_71, parse_hrir_wav_bytes,
    prepare_hrir_pack, run_hrir_self_check,
};
use soundshare_core::dsp::dither::XorShift64Star;

const DTS_BYTES: &[u8] = include_bytes!("fixtures/hrir_dts_spacious_earbuds.wav");
const ATMOS_BYTES: &[u8] = include_bytes!("fixtures/hrir_atmos.wav");
const OAL_BYTES: &[u8] = include_bytes!("fixtures/hrir_oal_dflt.wav");

struct RenderedEars {
    left: Vec<f32>,
    right: Vec<f32>,
    left_rms: f64,
    right_rms: f64,
}

fn generate_pink_noise(len: usize, amplitude: f32) -> Vec<f32> {
    let mut rng = XorShift64Star::new(42);
    let mut out = Vec::with_capacity(len);
    let (mut b0, mut b1, mut b2, mut b3, mut b4, mut b5, mut b6) =
        (0.0_f64, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0);
    let (mut hp_x, mut hp_y) = (0.0_f64, 0.0_f64);
    let hp_alpha = 0.984_f64;

    for _ in 0..len {
        let white = rng.next_f64() * 2.0 - 1.0;
        b0 = 0.99886 * b0 + white * 0.0555179;
        b1 = 0.99332 * b1 + white * 0.0750759;
        b2 = 0.96900 * b2 + white * 0.1538520;
        b3 = 0.86650 * b3 + white * 0.3104856;
        b4 = 0.55000 * b4 + white * 0.5329522;
        b5 = -0.7616 * b5 - white * 0.0168980;
        let pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362) * 0.12;
        b6 = white * 0.115926;
        let hp = (pink - hp_x) + hp_alpha * hp_y;
        hp_x = pink;
        hp_y = hp;
        out.push((hp as f32).clamp(-1.0, 1.0) * amplitude);
    }
    out
}

fn generate_sine(len: usize, freq_hz: f64, amplitude: f32) -> Vec<f32> {
    (0..len)
        .map(|i| ((2.0 * PI * freq_hz * (i as f64) / f64::from(SAMPLE_RATE_48K)).sin() as f32) * amplitude)
        .collect()
}

fn rms(data: &[f32]) -> f64 {
    if data.is_empty() {
        return 0.0;
    }
    let sum_sq: f64 = data.iter().map(|&v| f64::from(v) * f64::from(v)).sum();
    (sum_sq / (data.len() as f64)).sqrt()
}

fn db_diff(a: f64, b: f64) -> f64 {
    20.0 * (a.max(1e-12) / b.max(1e-12)).log10()
}

fn normalized_diff(a: &[f32], b: &[f32]) -> f64 {
    let mut diff_sq = 0.0_f64;
    let mut norm_sq = 0.0_f64;
    for (&va, &vb) in a.iter().zip(b.iter()) {
        let d = f64::from(va) - f64::from(vb);
        diff_sq += d * d;
        norm_sq += f64::from(va) * f64::from(va) + f64::from(vb) * f64::from(vb);
    }
    (diff_sq / norm_sq.max(1e-12)).sqrt()
}

fn render_single_speaker(
    engine: &mut Binaural71Engine,
    speaker: Speaker71,
    signal: &[f32],
) -> RenderedEars {
    engine.reset_state();
    let tail_samples = BLOCK_SIZE * 8;
    let total = (signal.len() + tail_samples).div_ceil(BLOCK_SIZE) * BLOCK_SIZE;
    let mut out_l = vec![0.0_f32; total];
    let mut out_r = vec![0.0_f32; total];
    let mut ch_buf = [0.0_f32; BLOCK_SIZE];
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut block_l = [0.0_f32; BLOCK_SIZE];
    let mut block_r = [0.0_f32; BLOCK_SIZE];

    let mut off = 0;
    while off < total {
        ch_buf.fill(0.0);
        if off < signal.len() {
            let n = BLOCK_SIZE.min(signal.len() - off);
            ch_buf[..n].copy_from_slice(&signal[off..off + n]);
        }
        let target_idx = speaker.index();
        let inputs: [&[f32]; NUM_71_CHANNELS] = core::array::from_fn(|i| {
            if i == target_idx { &ch_buf[..] } else { &silent[..] }
        });
        engine.process_block(inputs, None, &mut block_l, &mut block_r);
        out_l[off..off + BLOCK_SIZE].copy_from_slice(&block_l);
        out_r[off..off + BLOCK_SIZE].copy_from_slice(&block_r);
        off += BLOCK_SIZE;
    }
    let left_rms = rms(&out_l);
    let right_rms = rms(&out_r);
    RenderedEars {
        left: out_l,
        right: out_r,
        left_rms,
        right_rms,
    }
}

fn render_all_directional_hot(engine: &mut Binaural71Engine, signal: &[f32]) -> RenderedEars {
    engine.reset_state();
    let total = signal.len().div_ceil(BLOCK_SIZE) * BLOCK_SIZE;
    let mut out_l = vec![0.0_f32; total];
    let mut out_r = vec![0.0_f32; total];
    let mut ch_buf = [0.0_f32; BLOCK_SIZE];
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut block_l = [0.0_f32; BLOCK_SIZE];
    let mut block_r = [0.0_f32; BLOCK_SIZE];

    let mut off = 0;
    while off < total {
        ch_buf.fill(0.0);
        if off < signal.len() {
            let n = BLOCK_SIZE.min(signal.len() - off);
            ch_buf[..n].copy_from_slice(&signal[off..off + n]);
        }
        let inputs: [&[f32]; NUM_71_CHANNELS] = core::array::from_fn(|i| {
            if i == Speaker71::Lfe.index() { &silent[..] } else { &ch_buf[..] }
        });
        engine.process_block(inputs, None, &mut block_l, &mut block_r);
        out_l[off..off + BLOCK_SIZE].copy_from_slice(&block_l);
        out_r[off..off + BLOCK_SIZE].copy_from_slice(&block_r);
        off += BLOCK_SIZE;
    }
    let left_rms = rms(&out_l);
    let right_rms = rms(&out_r);
    RenderedEars {
        left: out_l,
        right: out_r,
        left_rms,
        right_rms,
    }
}

fn verify_pack(
    bytes: &[u8],
    id: &str,
    name: &str,
    expected_layout: HrirChannelLayout,
) -> HrirPack {
    let pack = parse_hrir_wav_bytes(bytes, id, name, HeSuViRightOrder::Auto)
        .expect("bundled HRIR WAV must parse cleanly");

    assert_eq!(pack.layout, expected_layout, "{name} layout mismatch");
    assert_eq!(pack.sample_rate, SAMPLE_RATE_48K);
    assert!((64..=8192).contains(&pack.impulse_length));

    for d in 0..DIRECTIONAL_COUNT {
        assert_eq!(pack.left_filters[d].len(), pack.impulse_length);
        assert_eq!(pack.right_filters[d].len(), pack.impulse_length);
        assert!(pack.left_filters[d].iter().all(|v| v.is_finite()));
        assert!(pack.right_filters[d].iter().all(|v| v.is_finite()));
        assert!(rms(&pack.left_filters[d]) > 1e-4);
        assert!(rms(&pack.right_filters[d]) > 1e-4);
    }

    let self_check = run_hrir_self_check(&pack);
    assert!(
        self_check.passed,
        "{name} self-check failed: {} (fl={:.2}, fr={:.2}, fc={:.2})",
        self_check.message,
        self_check.fl_left_right_db,
        self_check.fr_right_left_db,
        self_check.fc_center_balance_db
    );

    let mut engine = Binaural71Engine::new(SAMPLE_RATE_48K, BLOCK_SIZE);
    engine.load_prepared_pack(prepare_hrir_pack(&pack, BLOCK_SIZE));
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        headroom_db: 0.0,
        lfe_gain_db: 0.0,
        // Parity measures the HRIR pack itself, not the 10 m room geometry.
        room_distance_model: false,
        ..BinauralParams::default()
    });

    let pink = generate_pink_noise(24_000, 0.25);
    let fl = render_single_speaker(&mut engine, Speaker71::Fl, &pink);
    let sl = render_single_speaker(&mut engine, Speaker71::Sl, &pink);
    let bl = render_single_speaker(&mut engine, Speaker71::Bl, &pink);
    let fr = render_single_speaker(&mut engine, Speaker71::Fr, &pink);
    let sr = render_single_speaker(&mut engine, Speaker71::Sr, &pink);
    let br = render_single_speaker(&mut engine, Speaker71::Br, &pink);
    let fc = render_single_speaker(&mut engine, Speaker71::Fc, &pink);

    let fl_ild = db_diff(fl.left_rms, fl.right_rms);
    let sl_ild = db_diff(sl.left_rms, sl.right_rms);
    let bl_ild = db_diff(bl.left_rms, bl.right_rms);
    let fr_ild = db_diff(fr.right_rms, fr.left_rms);
    let sr_ild = db_diff(sr.right_rms, sr.left_rms);
    let br_ild = db_diff(br.right_rms, br.left_rms);
    let fc_balance = db_diff(fc.left_rms, fc.right_rms).abs();

    assert!(fl_ild > 1.0, "{name} FL ILD={fl_ild:.2}");
    assert!(sl_ild > 1.0, "{name} SL ILD={sl_ild:.2}");
    assert!(bl_ild > 1.0, "{name} BL ILD={bl_ild:.2}");
    assert!(fr_ild > 1.0, "{name} FR ILD={fr_ild:.2}");
    assert!(sr_ild > 1.0, "{name} SR ILD={sr_ild:.2}");
    assert!(br_ild > 1.0, "{name} BR ILD={br_ild:.2}");
    assert!(fc_balance <= 2.5, "{name} FC balance={fc_balance:.2}");

    // Crossfeed > 0
    assert!(fl.right_rms > 1e-3, "{name} FL->R crossfeed={}", fl.right_rms);

    // Front != Rear (FL != BL)
    let fl_vs_bl = normalized_diff(&fl.left, &bl.left) + normalized_diff(&fl.right, &bl.right);
    assert!(fl_vs_bl > 0.2, "{name} FL vs BL diff={fl_vs_bl:.3}");

    // LFE 2 kHz attenuation > 20 dB via Lr4
    let lfe60 = render_single_speaker(&mut engine, Speaker71::Lfe, &generate_sine(24_000, 60.0, 0.25));
    let lfe2k = render_single_speaker(&mut engine, Speaker71::Lfe, &generate_sine(24_000, 2000.0, 0.25));
    for (&l, &r) in lfe60.left.iter().zip(lfe60.right.iter()) {
        assert!((l - r).abs() < 1e-5, "{name} LFE 60 Hz L != R");
    }
    let lfe60_steady = rms(&lfe60.left[4096..]);
    let lfe2k_steady = rms(&lfe2k.left[4096..]);
    let lfe_atten_db = db_diff(lfe60_steady, lfe2k_steady);
    assert!(lfe60_steady > 0.1, "{name} LFE 60 Hz too quiet: {lfe60_steady}");
    assert!(lfe_atten_db > 20.0, "{name} LFE 2 kHz atten={lfe_atten_db:.2} dB");

    // Hot multi-speaker burst peak <= -0.9 dBFS
    let hot = generate_pink_noise(8_192, 1.0);
    let hot_out = render_all_directional_hot(&mut engine, &hot);
    let max_peak = hot_out
        .left
        .iter()
        .chain(hot_out.right.iter())
        .fold(0.0_f32, |acc, &v| acc.max(v.abs()));
    let peak_dbfs = 20.0 * f64::from(max_peak.max(1e-9)).log10();
    assert!(peak_dbfs <= -0.9, "{name} peak {peak_dbfs:.2} dBFS > -0.9");

    // Verify reset_state() clears convolver tail cleanly
    let mut imp = vec![0.0_f32; BLOCK_SIZE];
    imp[0] = 0.5;
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut bl_buf = [0.0_f32; BLOCK_SIZE];
    let mut br_buf = [0.0_f32; BLOCK_SIZE];
    engine.reset_state();
    engine.process_block(
        [&imp, &silent, &silent, &silent, &silent, &silent, &silent, &silent],
        None,
        &mut bl_buf,
        &mut br_buf,
    );
    assert!(rms(&bl_buf) > 1e-4);
    engine.reset_state();
    engine.process_block(
        [&silent; NUM_71_CHANNELS],
        None,
        &mut bl_buf,
        &mut br_buf,
    );
    let tail_max = bl_buf
        .iter()
        .chain(br_buf.iter())
        .fold(0.0_f32, |a, &v| a.max(v.abs()));
    assert!(tail_max < 1e-7, "{name} reset_state left non-zero tail {tail_max}");

    println!(
        "RUST_HRIR_BENCH | Name={name} | Layout={:?} | Taps={} | FL(L-R)=+{fl_ild:.2} dB | FR(R-L)=+{fr_ild:.2} dB | SL(L-R)=+{sl_ild:.2} dB | SR(R-L)=+{sr_ild:.2} dB | BL(L-R)=+{bl_ild:.2} dB | BR(R-L)=+{br_ild:.2} dB | FC|L-R|={fc_balance:.2} dB | Crossfeed={:.5} | FL!=BL={fl_vs_bl:.3} | LFE_2k={lfe_atten_db:.2} dB | HotPeak={peak_dbfs:.2} dBFS",
        pack.layout,
        pack.impulse_length,
        fl.right_rms
    );

    pack
}

#[test]
fn all_three_bundled_hrir_packs_pass_full_71_parity() {
    verify_pack(
        DTS_BYTES,
        "bundled:hrir_dts_spacious_earbuds",
        "DTS Sound Unbound — Spacious Earbuds",
        HrirChannelLayout::HeSuVi14,
    );
    verify_pack(
        ATMOS_BYTES,
        "bundled:hrir_atmos",
        "Dolby Atmos (14-ch)",
        HrirChannelLayout::HeSuVi14,
    );
    verify_pack(
        OAL_BYTES,
        "bundled:hrir_oal_dflt",
        "OpenAL Soft Default (7-ch Symmetric)",
        HrirChannelLayout::HeSuVi7Symmetric,
    );
}

#[test]
fn partitioned_convolver_matches_direct_time_domain_fir_within_1e4() {
    let pack = parse_hrir_wav_bytes(
        ATMOS_BYTES,
        "test:atmos",
        "Atmos",
        HeSuViRightOrder::Auto,
    )
    .expect("atmos wav");

    let prepared = prepare_hrir_pack(&pack, BLOCK_SIZE);
    let mut convolver = PartitionedConvolver::with_default_capacity();
    convolver.install_prepared(prepared);

    let num_blocks = 12usize;
    let total_samples = num_blocks * BLOCK_SIZE;
    let mut inputs: [Vec<f32>; NUM_71_CHANNELS] =
        core::array::from_fn(|_| vec![0.0_f32; total_samples]);
    let mut rng = XorShift64Star::new(0x1234_5678);
    for ch_buf in &mut inputs {
        for s in ch_buf.iter_mut().take(total_samples - BLOCK_SIZE * 2) {
            *s = (rng.next_f64() * 0.4 - 0.2) as f32;
        }
    }
    // Zero LFE so only the 7 directional channels participate in FIR convolution.
    inputs[Speaker71::Lfe.index()].fill(0.0);

    let gains = [1.0_f32; DIRECTIONAL_COUNT];
    let mut conv_l = vec![0.0_f32; total_samples];
    let mut conv_r = vec![0.0_f32; total_samples];

    for b in 0..num_blocks {
        let start = b * BLOCK_SIZE;
        let end = start + BLOCK_SIZE;
        let in_refs: [&[f32]; NUM_71_CHANNELS] = core::array::from_fn(|ch| &inputs[ch][start..end]);
        convolver.process_block(
            in_refs,
            &gains,
            &mut conv_l[start..end],
            &mut conv_r[start..end],
        );
    }

    // Direct time-domain FIR convolution reference in f64
    let mut ref_l = vec![0.0_f64; total_samples];
    let mut ref_r = vec![0.0_f64; total_samples];
    for (d, speaker) in Speaker71::DIRECTIONAL.iter().enumerate() {
        let x = &inputs[speaker.index()];
        let hl = &pack.left_filters[d];
        let hr = &pack.right_filters[d];
        for n in 0..total_samples {
            let max_k = hl.len().min(n + 1);
            let mut acc_l = 0.0_f64;
            let mut acc_r = 0.0_f64;
            for k in 0..max_k {
                let xv = f64::from(x[n - k]);
                acc_l += xv * f64::from(hl[k]);
                acc_r += xv * f64::from(hr[k]);
            }
            ref_l[n] += acc_l;
            ref_r[n] += acc_r;
        }
    }

    let mut max_err = 0.0_f64;
    for n in 0..total_samples {
        max_err = max_err
            .max((f64::from(conv_l[n]) - ref_l[n]).abs())
            .max((f64::from(conv_r[n]) - ref_r[n]).abs());
    }
    assert!(
        max_err < 1e-4,
        "PartitionedConvolver max error {max_err} exceeded 1e-4"
    );
}

#[test]
fn stereo_upmixer_preserves_unity_directional_energy() {
    let mut upmixer = StereoUpmixer::new(SAMPLE_RATE_48K);
    let total = 48_000usize;
    let mut in_l = vec![0.0_f32; total];
    let mut in_r = vec![0.0_f32; total];
    for i in 0..total {
        let t = (i as f64) / f64::from(SAMPLE_RATE_48K);
        in_l[i] = 0.35 * (2.0 * PI * 440.0 * t).sin() as f32
            + 0.15 * (2.0 * PI * 1700.0 * t).sin() as f32;
        in_r[i] = 0.25 * (2.0 * PI * 660.0 * t).sin() as f32
            - 0.15 * (2.0 * PI * 1700.0 * t).sin() as f32;
    }

    let mut out_8ch: [Vec<f32>; NUM_71_CHANNELS] = core::array::from_fn(|_| vec![0.0_f32; total]);
    upmixer.process_block(&in_l, &in_r, &mut out_8ch, total);

    // Measure steady-state directional energy (past 14 ms Haas delay)
    let start = 4096usize;
    let in_energy: f64 = in_l[start..]
        .iter()
        .zip(&in_r[start..])
        .map(|(&l, &r)| f64::from(l) * f64::from(l) + f64::from(r) * f64::from(r))
        .sum();

    let mut dir_energy = 0.0_f64;
    for sp in Speaker71::DIRECTIONAL {
        dir_energy += out_8ch[sp.index()][start..]
            .iter()
            .map(|&v| f64::from(v) * f64::from(v))
            .sum::<f64>();
    }

    let ratio_db = 10.0 * (dir_energy / in_energy).log10();
    assert!(
        ratio_db.abs() < 0.1,
        "StereoUpmixer directional energy delta={ratio_db:.4} dB"
    );
}

#[test]
fn mute_bed_crossfades_cleanly_over_15ms_without_clicks_or_nan() {
    let pack = parse_hrir_wav_bytes(ATMOS_BYTES, "test:atmos", "Atmos", HeSuViRightOrder::Auto)
        .expect("atmos wav");
    let mut engine = Binaural71Engine::new(SAMPLE_RATE_48K, BLOCK_SIZE);
    engine.load_prepared_pack(prepare_hrir_pack(&pack, BLOCK_SIZE));
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        mute_bed: false,
        headroom_db: 0.0,
        lfe_gain_db: 0.0,
        ..BinauralParams::default()
    });

    // Full 7.1 bed = 500 Hz on FL, Dynamic object = 2500 Hz on SR
    let blocks = 10usize;
    let total = blocks * BLOCK_SIZE;
    let full_fl = generate_sine(total, 500.0, 0.2);
    let dyn_sr = generate_sine(total, 2500.0, 0.2);
    let silent = vec![0.0_f32; BLOCK_SIZE];

    let mut rendered_l = Vec::with_capacity(total);
    let mut rendered_r = Vec::with_capacity(total);
    let mut blk_l = [0.0_f32; BLOCK_SIZE];
    let mut blk_r = [0.0_f32; BLOCK_SIZE];

    // 4 blocks unmuted, then toggle mute_bed=true, then 6 blocks muted
    for b in 0..blocks {
        if b == 4 {
            engine.set_params(BinauralParams {
                mode: SpatialMode::Native71,
                mute_bed: true,
                headroom_db: 0.0,
                lfe_gain_db: 0.0,
                ..BinauralParams::default()
            });
        }
        let s = b * BLOCK_SIZE;
        let e = s + BLOCK_SIZE;
        let full_8ch: [&[f32]; NUM_71_CHANNELS] = [
            &full_fl[s..e],
            &silent,
            &silent,
            &silent,
            &silent,
            &silent,
            &silent,
            &dyn_sr[s..e],
        ];
        let dyn_only_8ch: [&[f32]; NUM_71_CHANNELS] = [
            &silent,
            &silent,
            &silent,
            &silent,
            &silent,
            &silent,
            &silent,
            &dyn_sr[s..e],
        ];
        engine.process_block(full_8ch, Some(dyn_only_8ch), &mut blk_l, &mut blk_r);
        assert!(blk_l.iter().all(|v| v.is_finite()));
        assert!(blk_r.iter().all(|v| v.is_finite()));
        rendered_l.extend_from_slice(&blk_l);
        rendered_r.extend_from_slice(&blk_r);
    }

    assert!(engine.telemetry().mute_bed_active);
    assert_ne!(engine.telemetry().moving_object_mask & Speaker71::Sr.mask_bit(), 0);

    // Check smooth sample-to-sample transition around toggle boundary (block 4)
    let toggle_idx = 4 * BLOCK_SIZE;
    let max_step = rendered_l[toggle_idx - 16..toggle_idx + 16]
        .windows(2)
        .map(|w| (w[1] - w[0]).abs())
        .fold(0.0_f32, f32::max);
    assert!(max_step < 0.2, "Click detected on mute_bed toggle: step={max_step}");

    // Steady-state after 15 ms ramp: right ear (SR) should strongly dominate left ear
    let steady_start = toggle_idx + 1024;
    let rms_l = rms(&rendered_l[steady_start..]);
    let rms_r = rms(&rendered_r[steady_start..]);
    assert!(
        db_diff(rms_r, rms_l) > 2.0,
        "Expected SR dynamic object to dominate R ear after mute_bed: L={rms_l}, R={rms_r}"
    );

    // Non-Atmos fallback (bed_muted_override_8ch = None) also ramps smoothly to silence
    engine.reset_state();
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        mute_bed: true,
        ..BinauralParams::default()
    });
    engine.process_block(
        [&full_fl[..BLOCK_SIZE], &silent, &silent, &silent, &silent, &silent, &silent, &silent],
        None,
        &mut blk_l,
        &mut blk_r,
    );
    assert!(blk_l.iter().all(|v| v.is_finite()));
    assert!(blk_r.iter().all(|v| v.is_finite()));
}

#[test]
fn multiband_and_centroid_trackers_separate_vocals_and_moving_fx() {
    let pack = parse_hrir_wav_bytes(ATMOS_BYTES, "test:atmos", "Atmos", HeSuViRightOrder::Auto)
        .expect("atmos wav");
    let mut engine = Binaural71Engine::new(SAMPLE_RATE_48K, BLOCK_SIZE);
    engine.load_prepared_pack(prepare_hrir_pack(&pack, BLOCK_SIZE));
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        headroom_db: -3.0,
        lfe_gain_db: -6.0,
        ..BinauralParams::default()
    });

    let mut fc_buf = [0.0_f32; BLOCK_SIZE];
    let mut bl_buf = [0.0_f32; BLOCK_SIZE];
    let mut br_buf = [0.0_f32; BLOCK_SIZE];
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut out_l = [0.0_f32; BLOCK_SIZE];
    let mut out_r = [0.0_f32; BLOCK_SIZE];

    let mut cursor = 0usize;
    let phase_blocks = 24usize;

    // Phase 1: 1 kHz vocal at FC + 8 kHz FX at BL
    for _ in 0..phase_blocks {
        for i in 0..BLOCK_SIZE {
            let t = ((cursor + i) as f64) / f64::from(SAMPLE_RATE_48K);
            fc_buf[i] = (0.25 * (2.0 * PI * 1000.0 * t).sin()) as f32;
            bl_buf[i] = (0.25 * (2.0 * PI * 8000.0 * t).sin()) as f32;
        }
        cursor += BLOCK_SIZE;
        engine.process_block(
            [&silent, &silent, &fc_buf, &silent, &bl_buf, &silent, &silent, &silent],
            None,
            &mut out_l,
            &mut out_r,
        );
    }

    let tel1 = engine.telemetry();
    assert!(tel1.tracked_object.active);
    assert!(tel1.active_band_count >= 2);
    let vocal1 = tel1.objects[1];
    let fx1 = tel1.objects[3];
    assert!(vocal1.active, "VocalMid must be active");
    assert!(fx1.active, "AirFx must be active");
    assert!(vocal1.x.abs() < 0.25 && vocal1.y > 0.7, "VocalMid must stay front-center: {vocal1:?}");
    assert!(fx1.x < -0.4 && fx1.y < -0.4, "AirFx must localize BL: {fx1:?}");

    // Phase 2: move 8 kHz FX to BR while FC vocals stay centered
    for _ in 0..phase_blocks {
        for i in 0..BLOCK_SIZE {
            let t = ((cursor + i) as f64) / f64::from(SAMPLE_RATE_48K);
            fc_buf[i] = (0.25 * (2.0 * PI * 1000.0 * t).sin()) as f32;
            br_buf[i] = (0.25 * (2.0 * PI * 8000.0 * t).sin()) as f32;
        }
        cursor += BLOCK_SIZE;
        engine.process_block(
            [&silent, &silent, &fc_buf, &silent, &silent, &br_buf, &silent, &silent],
            None,
            &mut out_l,
            &mut out_r,
        );
    }

    let tel2 = engine.telemetry();
    let vocal2 = tel2.objects[1];
    let fx2 = tel2.objects[3];
    assert!(vocal2.x.abs() < 0.25 && vocal2.y > 0.7, "VocalMid must stay FC: {vocal2:?}");
    assert!(fx2.x > 0.4 && fx2.y < -0.4, "AirFx must move to BR: {fx2:?}");
}

#[test]
fn map_51_to_71_and_test_sources_work_cleanly() {
    let in6 = [0.1, 0.2, 0.3, 0.4, 0.5, 0.6];
    let spread = map_51_to_71(&in6, Surround51Mapping::DualSpread);
    assert!((spread[4] - 0.5 * 0.707_106_77).abs() < 1e-6);
    assert!((spread[6] - 0.5 * 0.707_106_77).abs() < 1e-6);
    assert!((spread[5] - 0.6 * 0.707_106_77).abs() < 1e-6);
    assert!((spread[7] - 0.6 * 0.707_106_77).abs() < 1e-6);

    let side = map_51_to_71(&in6, Surround51Mapping::SideOnly);
    assert_eq!(side[4], 0.0);
    assert_eq!(side[6], 0.5);

    let back = map_51_to_71(&in6, Surround51Mapping::BackOnly);
    assert_eq!(back[4], 0.5);
    assert_eq!(back[6], 0.0);

    let mut synth = Synthetic71TestSource::new(SAMPLE_RATE_48K);
    synth.set_pattern(TestSourcePattern::Orbit360);
    let mut bufs: [Vec<f32>; NUM_71_CHANNELS] =
        core::array::from_fn(|_| vec![0.0_f32; BLOCK_SIZE]);
    {
        let [b0, b1, b2, b3, b4, b5, b6, b7] = &mut bufs;
        synth.next_block([b0, b1, b2, b3, b4, b5, b6, b7], BLOCK_SIZE);
    }
    assert_ne!(synth.active_speaker_mask(), 0);

    let mut mover = MovingObjectTestSource::new(SAMPLE_RATE_48K);
    mover.set_trajectory(ObjectTrajectory::ManualDrag);
    mover.set_speed(1.5);
    mover.set_tone(1);
    mover.set_manual_position(0.8, 0.2);
    {
        let [b0, b1, b2, b3, b4, b5, b6, b7] = &mut bufs;
        mover.next_block([b0, b1, b2, b3, b4, b5, b6, b7], BLOCK_SIZE);
    }
    let pt = mover.current_point();
    assert!(pt.active);
    assert!((pt.x - 0.8).abs() < 1e-4);
}

#[test]
fn room_model_delays_corner_speakers_and_reset_clears_delay_lines() {
    let pack = parse_hrir_wav_bytes(ATMOS_BYTES, "test:atmos", "Atmos", HeSuViRightOrder::Auto)
        .expect("atmos wav");
    let mut engine = Binaural71Engine::new(SAMPLE_RATE_48K, BLOCK_SIZE);
    engine.load_prepared_pack(prepare_hrir_pack(&pack, BLOCK_SIZE));
    engine.set_params(BinauralParams {
        mode: SpatialMode::Native71,
        headroom_db: 0.0,
        ..BinauralParams::default()
    });
    let silent = [0.0_f32; BLOCK_SIZE];
    let mut imp = [0.0_f32; BLOCK_SIZE];
    imp[0] = 0.5;
    let first_onset = |engine: &mut Binaural71Engine, ch: usize| -> Option<usize> {
        engine.reset_state();
        let mut out = Vec::new();
        for blk in 0..4 {
            let mut inputs = [&silent[..]; NUM_71_CHANNELS];
            if blk == 0 {
                inputs[ch] = &imp[..];
            }
            let (mut l, mut r) = ([0.0_f32; BLOCK_SIZE], [0.0_f32; BLOCK_SIZE]);
            engine.process_block(inputs, None, &mut l, &mut r);
            out.extend(l.iter().zip(&r).map(|(a, b)| a.abs().max(b.abs())));
        }
        out.iter().position(|&v| v > 1e-4)
    };
    let fc = first_onset(&mut engine, Speaker71::Fc.index()).expect("FC onset");
    let fl = first_onset(&mut engine, Speaker71::Fl.index()).expect("FL onset");
    // FL sits 7.07 m from the listener in the 10 m room, FC 5 m: ~290 samples later at 48 kHz.
    let lag = fl as i64 - fc as i64;
    assert!((270..=310).contains(&lag), "FL lag vs FC = {lag} samples");

    engine.reset_state();
    let (mut l, mut r) = ([0.0_f32; BLOCK_SIZE], [0.0_f32; BLOCK_SIZE]);
    for _ in 0..3 {
        engine.process_block([&silent; NUM_71_CHANNELS], None, &mut l, &mut r);
        assert!(l.iter().chain(r.iter()).all(|v| v.abs() < 1e-7));
    }
}
