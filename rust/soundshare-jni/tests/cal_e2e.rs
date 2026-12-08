//! End-to-end Phase 3 calibration (SPEC §13) over real sockets on ephemeral ports: a jni host
//! (file source) and three jni peers (FL, FR, FC). Peer FL is the calibrator: it sends
//! CAL_REQUEST, receives CAL_ARM, and submits one "microphone" capture through
//! `PeerEngine::submit_calibration`, the same Rust path `nativeSubmitCalibrationCapture` uses.
//!
//! The capture is synthesized from what each peer actually played (its null-sink playback tap,
//! with the exact presentation timeline): `Σ_i gain_i · played_i(t − d_i − L_mic) + noise`,
//! with known fractional per-role delays `d_i` and a constant mic latency `L_mic`. The ground
//! truth comes independently from locating each chirp in the playback taps; the host's
//! CAL_RESULT offsets must match it within ±21 µs (one sample), for two different `L_mic`
//! (the second run also starts from non-zero offsets). Skipped without a private IPv4 address.

#![allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic,
    clippy::indexing_slicing
)]

use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::audio::Mode;
use soundshare_core::calib::chirp;
use soundshare_core::error::code::*;
use soundshare_jni::audio_out::{PlaybackTap, TapData};
use soundshare_jni::events::{state, Event, RecordingSink};
use soundshare_jni::host::HostConfig;
use soundshare_jni::host_io::HostEngine;
use soundshare_jni::peer::PeerEngine;
use soundshare_jni::Ports;

fn wait_for(sink: &RecordingSink, skip: usize, secs: u64, f: impl Fn(&Event) -> bool) -> bool {
    let t0 = Instant::now();
    while t0.elapsed() < Duration::from_secs(secs) {
        if sink.snapshot().iter().skip(skip).any(&f) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    false
}

/// A silent 48 kHz stereo 16-bit WAV (the calibration window replaces it anyway).
fn silent_wav(path: &std::path::Path, secs: u32) {
    let data_len = 48_000 * secs * 4;
    let mut w = Vec::with_capacity(44 + data_len as usize);
    w.extend_from_slice(b"RIFF");
    w.extend_from_slice(&(36 + data_len).to_le_bytes());
    w.extend_from_slice(b"WAVEfmt ");
    w.extend_from_slice(&16u32.to_le_bytes());
    w.extend_from_slice(&1u16.to_le_bytes());
    w.extend_from_slice(&2u16.to_le_bytes());
    w.extend_from_slice(&48_000u32.to_le_bytes());
    w.extend_from_slice(&(48_000u32 * 4).to_le_bytes());
    w.extend_from_slice(&4u16.to_le_bytes());
    w.extend_from_slice(&16u16.to_le_bytes());
    w.extend_from_slice(b"data");
    w.extend_from_slice(&data_len.to_le_bytes());
    w.resize(44 + data_len as usize, 0);
    std::fs::write(path, w).unwrap();
}

/// Blackman-windowed sinc interpolation of `x` at fractional index `u` (±16 taps).
fn interp(x: &[f32], u: f64) -> f64 {
    const H: i64 = 16;
    let i0 = u.floor() as i64;
    let mut acc = 0.0;
    for k in (i0 - H + 1)..=(i0 + H) {
        if k < 0 || k as usize >= x.len() {
            continue;
        }
        let t = u - k as f64;
        let sinc = if t.abs() < 1e-12 {
            1.0
        } else {
            (std::f64::consts::PI * t).sin() / (std::f64::consts::PI * t)
        };
        let z = (t / H as f64 + 1.0) * 0.5; // 0..1 across the window
        let w = 0.42 - 0.5 * (2.0 * std::f64::consts::PI * z).cos()
            + 0.08 * (4.0 * std::f64::consts::PI * z).cos();
        acc += f64::from(x[k as usize]) * sinc * w;
    }
    acc
}

/// Presentation time (local ns) of fractional tap sample `f`.
fn present_ns(t: &TapData, f: f64) -> f64 {
    t.start_ns as f64 + f * 1e9 / t.rate_hz + t.latency_ns as f64
}

/// Independent truth: the fractional tap index where this slot's chirp starts, by direct
/// time-domain correlation with the reference chirp around `expect` (±15 ms) and a parabolic
/// fit of the correlation peak.
fn chirp_onset(t: &TapData, expect: f64) -> f64 {
    let c = chirp();
    let lo = (expect - 720.0).max(0.0) as usize;
    let hi = ((expect + 720.0) as usize).min(t.samples.len().saturating_sub(c.len()));
    assert!(hi > lo, "tap too short");
    let corr = |k: usize| -> f64 {
        c.iter()
            .zip(&t.samples[k..k + c.len()])
            .map(|(a, b)| a * f64::from(*b))
            .sum()
    };
    let (mut best, mut bv) = (lo, f64::MIN);
    for k in lo..=hi {
        let v = corr(k);
        if v > bv {
            bv = v;
            best = k;
        }
    }
    let (a, b, cc) = (corr(best - 1), bv, corr(best + 1));
    let den = a - 2.0 * b + cc;
    let d = if den < 0.0 {
        (0.5 * (a - cc) / den).clamp(-0.5, 0.5)
    } else {
        0.0
    };
    best as f64 + d
}

struct Gauss(u64);
impl Gauss {
    fn uniform(&mut self) -> f64 {
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        (x.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
    }
    fn next(&mut self) -> f64 {
        let (u1, u2) = (self.uniform(), self.uniform());
        (-2.0 * (1.0 - u1).ln()).sqrt() * (2.0 * std::f64::consts::PI * u2).cos()
    }
}

struct Arm {
    cal_id: i32,
    start_ns: i64,
    duration_ms: i32,
    roles: Vec<i32>,
    chirp_ns: Vec<i64>,
}

fn find_arm(sink: &RecordingSink, skip: usize) -> Option<Arm> {
    sink.snapshot()
        .into_iter()
        .skip(skip)
        .find_map(|e| match e {
            Event::CalibrationArm {
                cal_id,
                capture_start_mono_ns,
                duration_ms,
                roles,
                chirp_mono_ns,
            } => Some(Arm {
                cal_id,
                start_ns: capture_start_mono_ns,
                duration_ms,
                roles,
                chirp_ns: chirp_mono_ns,
            }),
            _ => None,
        })
}

const DELAYS_NS: [f64; 3] = [600_000.0, 3_210_000.0, 7_925_000.0];
const GAINS: [f64; 3] = [0.8, 0.45, 0.3];

/// One calibration: returns (host offsets per slot, truth offsets per slot) in µs.
#[allow(clippy::too_many_arguments)]
fn calibrate_once(
    host: &HostEngine,
    hsink: &RecordingSink,
    cal_peer: &PeerEngine,
    psink: &RecordingSink,
    taps: &[Arc<PlaybackTap>],
    l_mic_ns: f64,
    old_offsets_us: &[f64],
    seed: u64,
) -> (Vec<f64>, Vec<f64>) {
    let pmark = psink.snapshot().len();
    let hmark = hsink.snapshot().len();
    assert_eq!(cal_peer.request_calibration(), OK);
    assert!(
        wait_for(psink, pmark, 5, |e| matches!(
            e,
            Event::CalibrationArm { .. }
        )),
        "CAL_ARM"
    );
    let arm = find_arm(psink, pmark).unwrap();
    assert_eq!(arm.roles, vec![0, 1, 2]);
    assert_eq!(arm.duration_ms, 2000);
    assert!(wait_for(psink, pmark, 3, |e| *e
        == Event::StateChanged {
            state: state::CALIBRATING,
            error: OK
        }));
    // Wait until the whole capture window has been played (+ the 100 ms tail and margin).
    let end_ns = arm.start_ns + i64::from(arm.duration_ms) * 1_000_000 + 400_000_000;
    while soundshare_jni::sys::mono_ns() < end_ns {
        std::thread::sleep(Duration::from_millis(20));
    }
    let taps: Vec<TapData> = taps.iter().map(|t| t.snapshot()).collect();
    // Ground truth per slot: when the chirp actually reached the "listening position".
    let mut e_true_ns = Vec::new();
    for (i, t) in taps.iter().enumerate() {
        let expect = (arm.chirp_ns[i] as f64 + old_offsets_us[i] * 1000.0
            - t.start_ns as f64
            - t.latency_ns as f64)
            * t.rate_hz
            / 1e9;
        let onset = chirp_onset(t, expect);
        // Same machine: host clock = local clock, so chirp_ns (local) is the host chirp_pts.
        e_true_ns.push(present_ns(t, onset) + DELAYS_NS[i] + l_mic_ns - arm.chirp_ns[i] as f64);
    }
    let max_e = e_true_ns.iter().cloned().fold(f64::MIN, f64::max);
    let mut truth: Vec<f64> = e_true_ns
        .iter()
        .zip(old_offsets_us)
        .map(|(e, o)| o + (max_e - e) / 1000.0)
        .collect();
    let min_t = truth.iter().cloned().fold(f64::MAX, f64::min);
    truth
        .iter_mut()
        .for_each(|v| *v = (*v - min_t).clamp(0.0, 100_000.0));

    // The microphone: one uninterrupted capture from 500 ms before capture_start to 100 ms
    // after its end (as SurroundMicCalibrator records), PCM16 at 48 kHz.
    let first_ns = arm.start_ns - 500_000_000;
    let len = (i64::from(arm.duration_ms) + 600) as usize * 48;
    let mut g = Gauss(seed);
    let pcm: Vec<i16> = (0..len)
        .map(|n| {
            let t_ns = first_ns as f64 + n as f64 * 1e9 / 48_000.0;
            let mut v = 0.0003 * g.next();
            for (i, t) in taps.iter().enumerate() {
                let tp = t_ns - DELAYS_NS[i] - l_mic_ns - t.start_ns as f64 - t.latency_ns as f64;
                v += GAINS[i] * interp(&t.samples, tp * t.rate_hz / 1e9);
            }
            (v * 32768.0).round_ties_even().clamp(-32768.0, 32767.0) as i16
        })
        .collect();
    assert_eq!(
        cal_peer.submit_calibration(arm.cal_id, pcm.clone(), first_ns),
        OK
    );
    // A second submission for the same arm is refused (one capture per CAL_ARM).
    assert_eq!(
        cal_peer.submit_calibration(arm.cal_id, pcm, first_ns),
        ERR_INVALID_STATE
    );
    let got = |s: &RecordingSink| -> Vec<(i32, i32)> {
        s.snapshot()
            .into_iter()
            .skip(hmark)
            .filter_map(|e| match e {
                Event::CalibrationResult {
                    cal_id,
                    role_offset_us,
                    status,
                } if cal_id == arm.cal_id => Some((role_offset_us, status)),
                _ => None,
            })
            .collect()
    };
    let t0 = Instant::now();
    while got(hsink).len() < 3 && t0.elapsed() < Duration::from_secs(10) {
        std::thread::sleep(Duration::from_millis(20));
    }
    let res = got(hsink);
    assert_eq!(res.len(), 3, "host results {res:?}");
    assert!(res.iter().all(|r| r.1 == 0), "all slots applied: {res:?}");
    // The calibrator also receives its own CAL_RESULT (it holds FL).
    assert!(wait_for(psink, pmark, 3, |e| matches!(e,
        Event::CalibrationResult { cal_id, status: 0, .. } if *cal_id == arm.cal_id)));
    let host_off: Vec<f64> = res.iter().map(|r| f64::from(r.0)).collect();
    let _ = host;
    (host_off, truth)
}

#[test]
fn calibration_end_to_end_matches_truth_within_one_sample() {
    let Some(ip) = soundshare_jni::sys::local_private_ipv4s()
        .into_iter()
        .next()
    else {
        eprintln!("SKIP: no private IPv4 interface");
        return;
    };
    let hsink = Arc::new(RecordingSink::default());
    let host = HostEngine::new(
        HostConfig {
            name: "Cal Host".into(),
            mode: Mode::Pcm24,
            bass_mgmt: true,
            upmix: false,
        },
        hsink.clone(),
    )
    .unwrap();
    let ports = host.start_with_ports(0, Ports::EPHEMERAL).unwrap();
    let code = hsink
        .snapshot()
        .iter()
        .find_map(|e| match e {
            Event::PairingCode(c) => Some(c.clone()),
            _ => None,
        })
        .unwrap();
    let mut peers = Vec::new();
    let mut taps = Vec::new();
    let mut sinks = Vec::new();
    for role in 0..3 {
        let s = Arc::new(RecordingSink::default());
        let p = PeerEngine::new(&format!("Spk{role}"), 0x3f, s.clone()).unwrap();
        taps.push(p.enable_playback_tap());
        assert_eq!(p.connect_with_ports(&ip.to_string(), &code, 0, ports), OK);
        assert!(wait_for(&s, 0, 8, |e| *e
            == Event::StateChanged {
                state: state::CONNECTED,
                error: OK
            }));
        assert_eq!(p.request_role(role), OK);
        assert!(wait_for(
            &s,
            0,
            3,
            |e| matches!(e, Event::RoleChanged { role: r, .. } if *r == role)
        ));
        peers.push(p);
        sinks.push(s);
    }
    let path = std::env::temp_dir().join(format!("ss51_cal_e2e_{}.wav", std::process::id()));
    silent_wav(&path, 40);
    assert_eq!(
        host.core()
            .set_source_file(std::fs::File::open(&path).unwrap(), false),
        OK
    );
    let _ = std::fs::remove_file(&path);
    for s in &sinks {
        assert!(wait_for(s, 0, 5, |e| *e
            == Event::StateChanged {
                state: state::STREAMING,
                error: OK
            }));
    }
    // Let clocks and PLLs settle (past SEEDING, so no phase-zeroing resync mid-chirp).
    std::thread::sleep(Duration::from_secs(4));

    let mut old = vec![0.0; 3];
    let mut old_truth = vec![0.0; 3];
    for (run, l_mic_ns) in [(0u64, 3_000_000.0), (1, 27_700_000.0)] {
        let (host_off, truth) = calibrate_once(
            &host,
            &hsink,
            &peers[0],
            &sinks[0],
            &taps,
            l_mic_ns,
            &old,
            0x5353_3531_4341_4C31 + run,
        );
        let applied: Vec<i32> = {
            let mut v = host.core().role_offsets();
            v.sort_by_key(|x| x.1);
            v.iter().map(|x| x.2).collect()
        };
        eprintln!(
            "cal_e2e run {run} (L_mic {:.1} ms): host {host_off:?} truth {:?} diff {:?} µs",
            l_mic_ns / 1e6,
            truth
                .iter()
                .map(|t| (t * 10.0).round() / 10.0)
                .collect::<Vec<_>>(),
            host_off
                .iter()
                .zip(&truth)
                .map(|(h, t)| ((h - t) * 10.0).round() / 10.0)
                .collect::<Vec<_>>()
        );
        for (i, (h, t)) in host_off.iter().zip(&truth).enumerate() {
            assert!(
                (h - t).abs() <= 21.0,
                "run {run} slot {i}: host {h} truth {t}"
            );
        }
        assert_eq!(
            applied,
            host_off.iter().map(|v| *v as i32).collect::<Vec<_>>()
        );
        // D22: every peer applies its CAL_RESULT as one immediate step. The next CAL_REQUEST
        // goes out as soon as no step is pending (JCE1).
        let t0 = Instant::now();
        while peers.iter().any(|p| p.offset_step_pending()) {
            assert!(
                t0.elapsed() < Duration::from_secs(2),
                "offset step not applied"
            );
            std::thread::sleep(Duration::from_millis(5));
        }
        for (i, p) in peers.iter().enumerate() {
            assert_eq!(
                f64::from(p.offsets().role_offset_us),
                host_off[i],
                "peer {i} offset"
            );
        }
        if run == 1 {
            // JCE1 (amended): the true offset can wander a few µs between the two calibrations
            // in this real-time loopback harness, so the second run's delta is checked against
            // the change of the independently measured truth (a), plus a gross no-doubling bound
            // (b). Every slot here has status 0 (asserted in calibrate_once).
            let deltas: Vec<f64> = host_off.iter().zip(&old).map(|(n, o)| n - o).collect();
            let truth_moves: Vec<f64> = truth
                .iter()
                .zip(&old_truth)
                .map(|(t2, t1)| t2 - t1)
                .collect();
            let a: Vec<f64> = deltas
                .iter()
                .zip(&truth_moves)
                .map(|(d, m)| d - m)
                .collect();
            eprintln!(
                "cal_e2e JCE1: deltas {deltas:?} µs, truth moves {truth_moves:?} µs, \
                 (a) delta − truth move {a:?} µs (first {old:?}, second {host_off:?})"
            );
            for (i, (d, ai)) in deltas.iter().zip(&a).enumerate() {
                assert!(
                    ai.abs() <= 21.0,
                    "JCE1 (a) slot {i}: delta {d} vs truth move {} µs",
                    truth_moves[i]
                );
                assert!(
                    d.abs() <= 250.0,
                    "JCE1 (b) slot {i}: delta {d} µs (doubling regression)"
                );
            }
        }
        old = host_off;
        old_truth = truth;
    }
    // The calibrated FL/FR/FC offsets reflect the delays: FC (farthest) plays earliest (0).
    assert!(old[2] < old[1] && old[1] < old[0]);
    for p in &peers {
        p.shutdown();
    }
    assert_eq!(host.stop(), OK);
}
