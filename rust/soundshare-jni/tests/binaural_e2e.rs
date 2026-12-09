//! End-to-end integration tests for the `binaural` runtime in `soundshare-jni`.
//!
//! Verifies:
//! 1. Real Atmos `openjoc-joc.ec3` decodes to 8-channel 48 kHz PCM + OAMD `ObjectAnchor::Dynamic`
//!    coordinates, and `mute_bed` isolates dynamic objects cleanly from the static bed.
//! 2. `BinauralRuntime` (`hrir_atmos.wav` + `openjoc-joc.ec3` + `NullSink` `PlaybackTap`)
//!    produces distinct, finite, non-silent stereo audio for `mute_bed = false` vs `mute_bed = true`,
//!    and emits binary OAMD telemetry (`recordType = 1`).
//! 3. Full lifecycle `create -> load_hrir -> open_media -> play -> seek -> pause -> resume -> destroy`
//!    completes cleanly within < 2s without leaking threads or panicking.
//! 4. 5.1 / stereo Symphonia WAV + synthetic/moving-object test sources + speaker pings work cleanly.

#![allow(clippy::unwrap_used, clippy::indexing_slicing, clippy::panic)]

use std::fs::File;
use std::io::Write;
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use soundshare_core::error::code::{ERR_INVALID_ARG, OK};
use soundshare_core::error::Error;
use soundshare_jni::audio_out::PlaybackTap;
use soundshare_jni::binaural::{
    select_dolby_with_preference, select_dolby_with_tiers,
    test_dual_bridge_bed_vs_dynamic_isolation, AtmosDecoderPreference, BinauralEvent,
    BinauralMediaDecoder, BinauralRuntime, BinauralSink, DolbyDecodeStatusCode, DolbyDecodeTier,
    OamdTap, Tier1ProbeInfo, BINAURAL_ABI_VERSION, EV_PACK_LOADED, EV_SELF_CHECK, EV_STATE,
    EV_TRACK_INFO, TELEMETRY_SCALAR_COUNT,
};

const JOC_PATH: &str = concat!(
    env!("CARGO_MANIFEST_DIR"),
    "/tests/fixtures/openjoc-joc.ec3"
);
const HRIR_ATMOS_BYTES: &[u8] =
    include_bytes!("../../soundshare-core/tests/fixtures/hrir_atmos.wav");

#[derive(Default)]
struct RecordingSink {
    events: Mutex<Vec<BinauralEvent>>,
}

impl BinauralSink for RecordingSink {
    fn emit_event(&self, event: BinauralEvent) {
        self.events.lock().unwrap().push(event);
    }

    fn emit_telemetry(&self, _scalars: [f32; TELEMETRY_SCALAR_COUNT], _packed_objects: Vec<u8>) {}
}

impl RecordingSink {
    fn events(&self) -> Vec<BinauralEvent> {
        self.events.lock().unwrap().clone()
    }
}

fn make_51_wav_file(tag: &str, frames: usize) -> PathBuf {
    let mut data = Vec::with_capacity(frames * 6 * 2);
    for i in 0..frames {
        let t = i as f64 / 48_000.0;
        let fl = ((2.0 * std::f64::consts::PI * 440.0 * t).sin() * 8_000.0) as i16;
        let fr = ((2.0 * std::f64::consts::PI * 554.37 * t).sin() * 8_000.0) as i16;
        let fc = 0i16;
        let lfe = ((2.0 * std::f64::consts::PI * 60.0 * t).sin() * 6_000.0) as i16;
        let ls = ((2.0 * std::f64::consts::PI * 330.0 * t).sin() * 7_000.0) as i16;
        let rs = ((2.0 * std::f64::consts::PI * 660.0 * t).sin() * 7_000.0) as i16;
        for s in [fl, fr, fc, lfe, ls, rs] {
            data.extend_from_slice(&s.to_le_bytes());
        }
    }
    let block_align: u16 = 6 * 2;
    let mut v = Vec::new();
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((36 + data.len()) as u32).to_le_bytes());
    v.extend_from_slice(b"WAVEfmt ");
    v.extend_from_slice(&16u32.to_le_bytes());
    v.extend_from_slice(&1u16.to_le_bytes());
    v.extend_from_slice(&6u16.to_le_bytes());
    v.extend_from_slice(&48_000u32.to_le_bytes());
    v.extend_from_slice(&(48_000u32 * u32::from(block_align)).to_le_bytes());
    v.extend_from_slice(&block_align.to_le_bytes());
    v.extend_from_slice(&16u16.to_le_bytes());
    v.extend_from_slice(b"data");
    v.extend_from_slice(&(data.len() as u32).to_le_bytes());
    v.extend_from_slice(&data);

    let p = std::env::temp_dir().join(format!("binaural-e2e-{tag}-{}.wav", std::process::id()));
    let mut f = File::create(&p).unwrap();
    f.write_all(&v).unwrap();
    p
}

#[test]
fn atmos_decoder_yields_71_oamd_and_distinct_mute_bed_buffer() {
    assert_eq!(BINAURAL_ABI_VERSION, 1);
    let file = File::open(JOC_PATH).unwrap();
    let mut dec = BinauralMediaDecoder::open_file(file, Some("ec3"), -1).unwrap();
    let info = dec.info().clone();
    assert!(info.is_atmos_joc, "expected Atmos JOC");
    assert!(info.can_mute_bed, "expected dynamic objects for mute_bed");
    assert_eq!(info.effective_channels, 8);
    assert_eq!(info.native_sample_rate, 48_000);
    assert_eq!(info.dolby_status, DolbyDecodeStatusCode::DolbyOpenJoc71);

    let mut total_frames = 0usize;
    let mut total_oamd = 0usize;
    let mut active_oamd = 0usize;
    let mut full_peak = 0.0f32;
    let mut dyn_peak = 0.0f32;
    let mut diff_energy = 0.0f64;

    while let Some(blk) = dec.next_block().unwrap() {
        assert!(!blk.frames_full.is_empty());
        let dyn_frames = blk
            .frames_dyn_only
            .as_ref()
            .expect("mute_bed dyn_only frames");
        assert_eq!(blk.frames_full.len(), dyn_frames.len());
        total_frames += blk.frames_full.len();

        for (f, d) in blk.frames_full.iter().zip(dyn_frames.iter()) {
            assert!(f.iter().all(|s| s.is_finite()));
            assert!(d.iter().all(|s| s.is_finite()));
            // Dynamic-only mode must mute static LFE (channel 3).
            assert_eq!(d[3], 0.0, "LFE must be zeroed in dynamic-only output");
            for ch in 0..8 {
                full_peak = full_peak.max(f[ch].abs());
                dyn_peak = dyn_peak.max(d[ch].abs());
                let diff = f64::from(f[ch] - d[ch]);
                diff_energy += diff * diff;
            }
        }

        for o in &blk.oamd_updates {
            assert!(!o.is_bed());
            assert!(o.x.is_finite() && (0.0..=1.0).contains(&o.x));
            assert!(o.y.is_finite() && (0.0..=1.0).contains(&o.y));
            assert!(o.z.is_finite() && (-1.0..=1.0).contains(&o.z));
            total_oamd += 1;
            if o.active {
                active_oamd += 1;
            }
        }
    }

    assert!(total_frames >= 1536, "decoded {total_frames} frames");
    assert!(total_oamd > 0, "expected OAMD dynamic object updates");
    assert!(full_peak > 1e-4, "full 7.1 peak too quiet: {full_peak}");
    if active_oamd > 0 {
        assert!(dyn_peak > 1e-5, "active dynamic objects must not be silent");
    } else {
        // Fixture has an inactive dynamic object slot (gain=-96 dB), so muting the static bed
        // must produce exact silence with zero bed bleed.
        assert_eq!(dyn_peak, 0.0, "bed audio leaked into dynamic-only buffer");
    }
    assert!(
        diff_energy > 1e-4,
        "mute_bed dynamic-only should differ from full bed+objects (diff_energy={diff_energy})"
    );

    // Verify seeking mid-stream works cleanly.
    let landed = dec.seek_ms(16).unwrap();
    assert!(landed <= 48_000);
    let after_seek = dec.next_block().unwrap();
    assert!(after_seek.is_some());
}

#[test]
fn runtime_atmos_lifecycle_mute_bed_and_telemetry() {
    let sink = Arc::new(RecordingSink::default());
    let tap = Arc::new(PlaybackTap::default());
    let mut rt = BinauralRuntime::new_with_tap(sink.clone(), Some(tap.clone())).unwrap();
    let shared_tel = rt.shared_telemetry();

    assert_eq!(
        rt.load_hrir_pack("atmos", "Dolby Atmos", HRIR_ATMOS_BYTES, 0),
        OK
    );
    assert_eq!(
        rt.set_params(3, 0, false, false, -3.0, 0.0, [0.0; 8], 0, -1, 0.0),
        OK
    );

    let file = File::open(JOC_PATH).unwrap();
    assert_eq!(
        rt.open_media_file(file, Some("openjoc-joc.ec3"), Some("ec3"), -1),
        OK
    );
    assert_eq!(rt.set_looping(true), OK);
    assert_eq!(rt.play(), OK);

    // Wait up to 400 ms for audio + telemetry with mute_bed = false.
    let t0 = Instant::now();
    while t0.elapsed() < Duration::from_millis(450) {
        if tap.snapshot().samples.len() >= 4800 {
            break;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    let full_snap = tap.snapshot();
    assert!(
        full_snap.samples.len() >= 2048,
        "expected stereo samples with mute_bed=false, got {}",
        full_snap.samples.len()
    );
    assert!(full_snap.samples.iter().all(|s| s.is_finite()));
    let full_rms = rms(&full_snap.samples);
    assert!(full_rms > 1e-4, "full stereo output silent: {full_rms}");

    // Check telemetry shows REAL_ATMOS_OAMD (0.0) and packed recordType == 1.
    {
        let tel = shared_tel.latest.lock().unwrap().clone();
        assert_eq!(tel.scalars[31], 0.0, "expected REAL_ATMOS_OAMD tracking");
        assert_eq!(tel.scalars[30], 0.0, "expected muteBedActive == 0");
        assert_eq!(tel.packed_objects.first().copied(), Some(1));
        assert!(tel.packed_objects.get(1).copied().unwrap_or(0) > 0);
    }

    // Toggle mute_bed = true and verify audio + telemetry reflect isolation.
    assert_eq!(rt.set_mute_bed(true), OK);
    // Allow 15 ms linear ramp + ring buffer drain (~50 ms) to settle.
    std::thread::sleep(Duration::from_millis(70));
    let settled_start = tap.snapshot().samples.len();
    std::thread::sleep(Duration::from_millis(120));
    let after_snap = tap.snapshot();
    assert!(after_snap.samples.len() > settled_start + 1024);
    let settled_tail = &after_snap.samples[settled_start..];
    assert!(settled_tail.iter().all(|s| s.is_finite()));
    let settled_rms = rms(settled_tail);
    assert!(
        settled_rms < full_rms * 0.25,
        "mute_bed=true should silence static bed in openjoc-joc.ec3 (full_rms={full_rms}, settled_rms={settled_rms})"
    );

    {
        let tel = shared_tel.latest.lock().unwrap().clone();
        assert_eq!(tel.scalars[30], 1.0, "expected muteBedActive == 1");
    }

    // Verify smooth mute_bed toggle back off (no NaN/Inf or step click exceeding baseline waveform slope).
    assert_eq!(rt.set_mute_bed(false), OK);
    std::thread::sleep(Duration::from_millis(60));
    let pre_seek_snap = tap.snapshot();
    let base_max_diff = max_interleaved_step(&full_snap.samples);
    let mute_window = &pre_seek_snap.samples[settled_start.min(pre_seek_snap.samples.len())..];
    assert!(mute_window.iter().all(|s| s.is_finite()));
    let mute_max_diff = max_interleaved_step(mute_window);
    assert!(
        mute_max_diff <= base_max_diff + 0.05,
        "unexpected click across mute_bed ramp: mute_max_diff={mute_max_diff}, base_max_diff={base_max_diff}"
    );

    assert_eq!(rt.seek_ms(16), OK);
    std::thread::sleep(Duration::from_millis(40));
    assert_eq!(rt.pause(), OK);
    std::thread::sleep(Duration::from_millis(20));
    assert_eq!(rt.resume(), OK);
    std::thread::sleep(Duration::from_millis(40));
    assert_eq!(rt.stop(), OK);

    let full_after_snap = tap.snapshot();
    assert!(full_after_snap.samples.iter().all(|s| s.is_finite()));

    let t_destroy = Instant::now();
    rt.shutdown();
    assert!(
        t_destroy.elapsed() < Duration::from_secs(2),
        "shutdown took {:?}",
        t_destroy.elapsed()
    );

    let events = sink.events();
    assert!(events.iter().any(|e| e.kind == EV_PACK_LOADED));
    assert!(events.iter().any(|e| e.kind == EV_SELF_CHECK && e.a == 1));
    assert!(events.iter().any(|e| e.kind == EV_TRACK_INFO));
    assert!(events.iter().any(|e| e.kind == EV_STATE));
}

#[test]
fn runtime_51_wav_and_test_sources_work_cleanly() {
    let wav_path = make_51_wav_file("51", 24_000);
    let sink = Arc::new(RecordingSink::default());
    let tap = Arc::new(PlaybackTap::default());
    let mut rt = BinauralRuntime::new_with_tap(sink.clone(), Some(tap.clone())).unwrap();

    assert_eq!(
        rt.load_hrir_pack("atmos", "Dolby Atmos", HRIR_ATMOS_BYTES, 0),
        OK
    );

    let file = File::open(&wav_path).unwrap();
    assert_eq!(
        rt.open_media_file(file, Some("test_51.wav"), Some("wav"), -1),
        OK
    );
    assert_eq!(rt.play(), OK);
    std::thread::sleep(Duration::from_millis(120));

    // Switch 5.1 mapping live (DualSpread -> SideOnly -> BackOnly).
    assert_eq!(
        rt.set_params(3, 1, false, false, -3.0, 0.0, [0.0; 8], 0, -1, 0.0),
        OK
    );
    std::thread::sleep(Duration::from_millis(40));
    assert_eq!(
        rt.set_params(3, 2, false, false, -3.0, 0.0, [0.0; 8], 0, -1, 0.0),
        OK
    );
    std::thread::sleep(Duration::from_millis(40));

    // Switch to moving object test source + trigger ping.
    assert_eq!(rt.set_test_source(4, 1, 1.0, 0, 0.0, 1.0), OK);
    assert_eq!(rt.trigger_ping(0), OK);
    std::thread::sleep(Duration::from_millis(100));

    let snap = tap.snapshot();
    assert!(snap.samples.len() >= 2048);
    assert!(snap.samples.iter().all(|s| s.is_finite()));
    assert!(rms(&snap.samples) > 1e-4);

    rt.shutdown();
    let _ = std::fs::remove_file(&wav_path);

    let track_ev = sink
        .events()
        .into_iter()
        .find(|e| e.kind == EV_TRACK_INFO)
        .expect("EV_TRACK_INFO for 5.1 WAV");
    let ch = (track_ev.b >> 8) & 0xFF;
    assert_eq!(ch, 6);
}

#[test]
fn dolby_three_tier_fallback_selector_enforces_exact_priority() {
    // 1. Tier 1 OEM succeeds with 8 ch -> uses Tier 1, never invokes Tier 2 or Tier 3.
    let mut t2_called = false;
    let mut t3_called = false;
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3-joc",
        false,
        false,
        || {
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || {
            t2_called = true;
            Ok("OpenJOC 7.1 (Atmos)")
        },
        || {
            t3_called = true;
            Ok("Dolby 5.1 Fallback")
        },
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier1OemDolby);
    assert_eq!(name, "Dolby OEM 7.1");
    assert!(!t2_called && !t3_called);

    // 2. Tier 1 OEM succeeds with 6 ch (5.1) -> uses Tier 1.
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3",
        false,
        false,
        || {
            Ok((
                Tier1ProbeInfo {
                    out_channels: 6,
                    is_joc_stream: false,
                },
                "Dolby OEM 5.1",
            ))
        },
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier1OemDolby);
    assert_eq!(name, "Dolby OEM 5.1");

    // 3. Tier 1 OEM fails -> falls back to Tier 2 OpenJOC 7.1.
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3-joc",
        false,
        false,
        || Err(Error::Unsupported("no OEM JOC")),
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC 7.1 (Atmos)");

    // 4. Tier 1 OEM silently downmixes Atmos JOC to 2 ch -> falls back to Tier 2 OpenJOC 7.1.
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3-joc",
        false,
        false,
        || {
            Ok((
                Tier1ProbeInfo {
                    out_channels: 2,
                    is_joc_stream: true,
                },
                "Dolby OEM 2.0",
            ))
        },
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC 7.1 (Atmos)");

    // 5. mute_bed == true on Atmos JOC -> skips Tier 1 and selects Tier 2 directly.
    let mut t1_called = false;
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3-joc",
        true,
        false,
        || {
            t1_called = true;
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || Ok("OpenJOC Objects-Only"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC Objects-Only");
    assert!(!t1_called);

    // 6. force_openjoc == true -> skips Tier 1 and selects Tier 2.
    let mut t1_forced_skip = true;
    let (tier, _) = select_dolby_with_tiers(
        "audio/eac3-joc",
        false,
        true,
        || {
            t1_forced_skip = false;
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert!(t1_forced_skip);

    // 7. Tier 1 & Tier 2 fail -> falls back to Tier 3 (5.1 Core Fallback).
    let (tier, name) = select_dolby_with_tiers(
        "audio/eac3-joc",
        false,
        false,
        || Err(Error::Unsupported("no OEM")),
        || Err(Error::Decode("corrupt JOC")),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier3Core51Fallback);
    assert_eq!(name, "Dolby 5.1 Fallback");

    // 8. Non-JOC Dolby (AC-4 / AC-3) when Tier 1 fails -> skips Tier 2, falls back to Tier 3.
    let mut t2_called_for_ac4 = false;
    let (tier, name) = select_dolby_with_tiers(
        "audio/ac4",
        false,
        false,
        || Err(Error::Unsupported("no OEM AC-4 8ch")),
        || {
            t2_called_for_ac4 = true;
            Ok("OpenJOC 7.1 (Atmos)")
        },
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier3Core51Fallback);
    assert_eq!(name, "Dolby 5.1 Fallback");
    assert!(!t2_called_for_ac4);
}

#[test]
fn parallel_oamd_tap_extracts_atmos_objects_without_pcm_synthesis() {
    let raw = std::fs::read(JOC_PATH).unwrap();
    let mut tap = OamdTap::new();
    // Feed in arbitrary 512-byte chunks simulating raw stream packets.
    for (idx, chunk) in raw.chunks(512).enumerate() {
        let pts_us = (idx as i64) * 5_000;
        tap.push_packet(chunk, Some(pts_us));
    }
    tap.flush_eos();

    assert!(tap.is_joc, "OamdTap must detect E-AC-3 JOC metadata");
    assert!(
        tap.has_dynamic_objects,
        "OamdTap must detect ObjectAnchor::Dynamic"
    );
    assert!(tap.total_object_count > 0);
    let updates = tap.take_updates_until(u64::MAX);
    assert!(
        !updates.is_empty(),
        "expected OAMD dynamic updates from tap"
    );
    for u in &updates {
        assert!(!u.is_bed());
        assert!(u.x.is_finite() && (0.0..=1.0).contains(&u.x));
        assert!(u.y.is_finite() && (0.0..=1.0).contains(&u.y));
        assert!(u.z.is_finite() && (-1.0..=1.0).contains(&u.z));
    }
    tap.seek_to_sample(96_000);
    assert!(tap.take_updates_until(u64::MAX).is_empty());
}

#[test]
fn mute_bed_isolates_active_dynamic_objects_and_mutes_bed_and_lfe_pre_mix() {
    // Open fixture directly with mute_bed=true option and confirm decoder_name reporting.
    let file = File::open(JOC_PATH).unwrap();
    let dec = BinauralMediaDecoder::open_file_with_options(file, Some("ec3"), -1, true).unwrap();
    assert_eq!(dec.info().decoder_name, "OpenJOC Objects-Only");

    // Verify pre-mix isolation with active ObjectAnchor::Dynamic at Right-Rear (x=1.0, y=0.75, z=0.5)
    // alongside a loud 5.1 ObjectAnchor::Speaker bed + LFE.
    let blk = test_dual_bridge_bed_vs_dynamic_isolation(1.0, 0.75, 0.5).unwrap();
    let dyn_frames = blk
        .frames_dyn_only
        .as_ref()
        .expect("frames_dyn_only present");
    assert_eq!(blk.frames_full.len(), dyn_frames.len());
    assert!(!blk.oamd_updates.is_empty());
    let oamd = blk.oamd_updates[0];
    assert!(!oamd.is_bed());
    assert!(oamd.active);
    assert!((oamd.x - 1.0).abs() < 0.05);
    assert!((oamd.y - 0.75).abs() < 0.05);
    assert!((oamd.z - 0.5).abs() < 0.1);

    let mut full_lfe_sq = 0.0f64;
    let mut dyn_lfe_sq = 0.0f64;
    let mut full_fl_sq = 0.0f64;
    let mut dyn_fl_sq = 0.0f64;
    let mut dyn_right_surround_sq = 0.0f64;
    for (f, d) in blk.frames_full.iter().zip(dyn_frames.iter()) {
        assert!(f.iter().all(|s| s.is_finite()));
        assert!(d.iter().all(|s| s.is_finite()));
        assert_eq!(d[3], 0.0, "LFE bed MUST be strictly zero in dyn_only");
        full_lfe_sq += f64::from(f[3]) * f64::from(f[3]);
        dyn_lfe_sq += f64::from(d[3]) * f64::from(d[3]);
        full_fl_sq += f64::from(f[0]) * f64::from(f[0]);
        dyn_fl_sq += f64::from(d[0]) * f64::from(d[0]);
        // Dynamic object is panned to Right-Rear (BR=5, SR=7).
        dyn_right_surround_sq +=
            f64::from(d[5]) * f64::from(d[5]) + f64::from(d[7]) * f64::from(d[7]);
    }
    assert!(full_lfe_sq > 10.0, "expected loud LFE bed in full mix");
    assert_eq!(dyn_lfe_sq, 0.0, "expected zero LFE in mute_bed output");
    assert!(
        dyn_fl_sq < full_fl_sq * 0.01,
        "FL bed should be muted in dyn_only (full_fl_sq={full_fl_sq}, dyn_fl_sq={dyn_fl_sq})"
    );
    assert!(
        dyn_right_surround_sq > 1.0,
        "expected strong spatialized 7.1 audio from active ObjectAnchor::Dynamic on SR/BR (energy={dyn_right_surround_sq})"
    );
}

#[test]
fn atmos_decoder_preference_controls_tier_selection_and_fallback() {
    assert_eq!(
        AtmosDecoderPreference::default(),
        AtmosDecoderPreference::PhoneDolby
    );
    assert_eq!(
        AtmosDecoderPreference::from_i32(0),
        Some(AtmosDecoderPreference::PhoneDolby)
    );
    assert_eq!(
        AtmosDecoderPreference::from_i32(1),
        Some(AtmosDecoderPreference::OpenJoc)
    );
    assert_eq!(AtmosDecoderPreference::from_i32(2), None);
    assert_eq!(AtmosDecoderPreference::from_i32(-1), None);

    // 1. PhoneDolby selects Tier 1 when available.
    let mut t2_called = false;
    let (tier, name) = select_dolby_with_preference(
        "audio/eac3-joc",
        false,
        AtmosDecoderPreference::PhoneDolby,
        false,
        || {
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || {
            t2_called = true;
            Ok("OpenJOC 7.1 (Atmos)")
        },
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier1OemDolby);
    assert_eq!(name, "Dolby OEM 7.1");
    assert!(!t2_called);

    // 2. PhoneDolby falls back cleanly to Tier 2 -> Tier 3 when Tier 1 is unavailable.
    let (tier, name) = select_dolby_with_preference(
        "audio/eac3-joc",
        false,
        AtmosDecoderPreference::PhoneDolby,
        false,
        || Err(Error::Unsupported("OEM Dolby unavailable")),
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC 7.1 (Atmos)");

    // 3. OpenJoc bypasses Tier 1 completely even when Tier 1 is available.
    let mut t1_called = false;
    let (tier, name) = select_dolby_with_preference(
        "audio/eac3-joc",
        false,
        AtmosDecoderPreference::OpenJoc,
        false,
        || {
            t1_called = true;
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || Ok("OpenJOC 7.1 (Atmos)"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC 7.1 (Atmos)");
    assert!(!t1_called, "OpenJoc preference must skip Tier 1");

    // 4. OpenJoc falls back to Tier 3 only when OpenJOC fails.
    let (tier, name) = select_dolby_with_preference(
        "audio/eac3-joc",
        false,
        AtmosDecoderPreference::OpenJoc,
        false,
        || {
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || Err(Error::Decode("openjoc error")),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier3Core51Fallback);
    assert_eq!(name, "Dolby 5.1 Fallback");

    // 5. mute_bed == true always forces Tier 2 OpenJOC even when pref == PhoneDolby.
    let mut t1_muted = false;
    let (tier, name) = select_dolby_with_preference(
        "audio/eac3-joc",
        true,
        AtmosDecoderPreference::PhoneDolby,
        false,
        || {
            t1_muted = true;
            Ok((
                Tier1ProbeInfo {
                    out_channels: 8,
                    is_joc_stream: true,
                },
                "Dolby OEM 7.1",
            ))
        },
        || Ok("OpenJOC Objects-Only"),
        || Ok("Dolby 5.1 Fallback"),
    )
    .unwrap();
    assert_eq!(tier, DolbyDecodeTier::Tier2OpenJoc71);
    assert_eq!(name, "OpenJOC Objects-Only");
    assert!(!t1_muted);
}

#[test]
fn runtime_atmos_decoder_hot_switch_preserves_playback_and_rejects_invalid_codes() {
    let sink = Arc::new(RecordingSink::default());
    let tap = Arc::new(PlaybackTap::default());
    let mut rt = BinauralRuntime::new_with_tap(sink.clone(), Some(tap.clone())).unwrap();

    // Unknown preference codes must return ERR_INVALID_ARG.
    assert_eq!(rt.set_atmos_decoder_preference(-1), ERR_INVALID_ARG);
    assert_eq!(rt.set_atmos_decoder_preference(2), ERR_INVALID_ARG);
    assert_eq!(rt.set_atmos_decoder_preference(99), ERR_INVALID_ARG);

    assert_eq!(
        rt.load_hrir_pack("atmos", "Dolby Atmos", HRIR_ATMOS_BYTES, 0),
        OK
    );
    assert_eq!(rt.set_atmos_decoder_preference(0), OK);
    let file = File::open(JOC_PATH).unwrap();
    assert_eq!(
        rt.open_media_file(file, Some("openjoc-joc.ec3"), Some("ec3"), -1),
        OK
    );
    assert_eq!(rt.set_looping(true), OK);
    assert_eq!(rt.play(), OK);

    // Let playback establish baseline audio.
    std::thread::sleep(Duration::from_millis(120));
    let before_count = tap.snapshot().samples.len();
    assert!(before_count >= 1024, "expected initial stereo samples");

    // Hot-switch PhoneDolby (0) -> OpenJoc (1) mid-playback.
    assert_eq!(rt.set_atmos_decoder_preference(1), OK);
    std::thread::sleep(Duration::from_millis(100));
    let mid_snap = tap.snapshot();
    assert!(
        mid_snap.samples.len() > before_count + 512,
        "playback stalled after switching to OpenJoc"
    );
    assert!(mid_snap.samples.iter().all(|s| s.is_finite()));

    // Hot-switch OpenJoc (1) -> PhoneDolby (0) mid-playback.
    assert_eq!(rt.set_atmos_decoder_preference(0), OK);
    std::thread::sleep(Duration::from_millis(100));
    let after_snap = tap.snapshot();
    assert!(
        after_snap.samples.len() > mid_snap.samples.len() + 512,
        "playback stalled after switching back to PhoneDolby"
    );
    assert!(after_snap.samples.iter().all(|s| s.is_finite()));
    assert!(rms(&after_snap.samples[mid_snap.samples.len()..]) > 1e-4);

    // Toggle mute_bed ON then OFF while PhoneDolby is preferred (restores cleanly without panic/NaN).
    assert_eq!(rt.set_mute_bed(true), OK);
    std::thread::sleep(Duration::from_millis(60));
    assert_eq!(rt.set_mute_bed(false), OK);
    std::thread::sleep(Duration::from_millis(60));

    // Also verify switching while paused preserves paused state and resumes cleanly.
    assert_eq!(rt.pause(), OK);
    std::thread::sleep(Duration::from_millis(30));
    assert_eq!(rt.set_atmos_decoder_preference(1), OK);
    std::thread::sleep(Duration::from_millis(40));
    let paused_count = tap.snapshot().samples.len();
    std::thread::sleep(Duration::from_millis(40));
    assert_eq!(
        tap.snapshot().samples.len(),
        paused_count,
        "paused playback must stay paused across decoder preference switch"
    );
    assert_eq!(rt.resume(), OK);
    std::thread::sleep(Duration::from_millis(80));
    let resumed_snap = tap.snapshot();
    // PlaybackTap restarts on AudioOut reopen after pause, so verify fresh non-silent stereo output.
    assert!(resumed_snap.samples.len() > 1024);
    assert!(resumed_snap.samples.iter().all(|s| s.is_finite()));
    assert!(rms(&resumed_snap.samples) > 1e-4);

    // Verify EV_TRACK_INFO was emitted during live switches.
    let track_events = sink
        .events()
        .into_iter()
        .filter(|e| e.kind == EV_TRACK_INFO)
        .count();
    assert!(
        track_events >= 2,
        "expected EV_TRACK_INFO emissions across live decoder switches, got {track_events}"
    );

    // Non-Dolby WAV ignores preference cleanly without errors.
    let wav_path = make_51_wav_file("pref_wav", 12_000);
    let wav_file = File::open(&wav_path).unwrap();
    assert_eq!(
        rt.open_media_file(wav_file, Some("test_51.wav"), Some("wav"), -1),
        OK
    );
    assert_eq!(rt.set_atmos_decoder_preference(0), OK);
    std::thread::sleep(Duration::from_millis(60));
    assert_eq!(rt.set_atmos_decoder_preference(1), OK);
    std::thread::sleep(Duration::from_millis(60));

    let wav_snap = tap.snapshot();
    assert!(wav_snap.samples.iter().all(|s| s.is_finite()));

    rt.shutdown();
    let _ = std::fs::remove_file(&wav_path);
}

fn max_interleaved_step(samples: &[f32]) -> f32 {
    let mut max_step = 0.0f32;
    let mut prev: Option<[f32; 2]> = None;
    for pair in samples.chunks_exact(2) {
        if let Some([pl, pr]) = prev {
            max_step = max_step.max((pair[0] - pl).abs()).max((pair[1] - pr).abs());
        }
        prev = Some([pair[0], pair[1]]);
    }
    max_step
}

fn rms(samples: &[f32]) -> f32 {
    if samples.is_empty() {
        return 0.0;
    }
    let sum: f64 = samples.iter().map(|&s| f64::from(s) * f64::from(s)).sum();
    (sum / samples.len() as f64).sqrt() as f32
}
