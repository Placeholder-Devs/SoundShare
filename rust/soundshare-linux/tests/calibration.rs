//! Phase 3 calibration, host side (SPEC §7, §13, §18), end to end over loopback against
//! soundshare-core peers. The engine runs on the production `run_engine` loop (CLOCK_MONOTONIC
//! pacing), so the chirps and the silence window reach the peers exactly as in a live session.

mod common;

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::channel;
use std::sync::Arc;
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use common::*;
use soundshare_core::audio::{flags, AudioData, Mode, StreamContext, MSG_AUDIO_DATA};
use soundshare_core::cal_analysis::{cal_report, CalAnalyzer, CalStatus};
use soundshare_core::calib::chirp_int;
use soundshare_core::control::{CalReportEntry, ControlMsg, SessionConfig};
use soundshare_core::handshake::caps;
use soundshare_core::source::SourceBlock;
use soundshare_core::Result;
use soundshare_linux::engine::{
    pos_at_or_after, run_engine, wire_pts, Engine, EngineConfig, EngineInput, SourceKind,
};
use soundshare_linux::host::{Host, HostHandle};
use soundshare_linux::source::{FrameSource, SourceRead};
use soundshare_linux::sys::mono_us;

const T: Duration = Duration::from_secs(5);
const MIC_CAPS: u16 = PEER_CAPS | caps::MIC_CALIBRATOR;

/// Program audio: low-level deterministic noise on every role but LFE.
#[derive(Clone)]
struct Gen {
    bits: u32,
    n: u64,
}

impl Gen {
    fn sample(bits: u32, n: u64, c: usize) -> i32 {
        if c == 3 {
            return 0;
        }
        let mut x = n.wrapping_mul(0x9E37_79B9_7F4A_7C15)
            ^ (c as u64 + 1).wrapping_mul(0xD1B5_4A32_D192_ED03);
        x ^= x >> 31;
        x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
        x ^= x >> 29;
        let span = 1i64 << (bits - 4); // −24 dBFS
        ((x % (2 * span as u64)) as i64 - span) as i32
    }
}

impl FrameSource for Gen {
    fn read(&mut self, max: usize) -> Result<SourceRead> {
        let frames = (0..max as u64)
            .map(|i| core::array::from_fn(|c| Gen::sample(self.bits, self.n + i, c)))
            .collect();
        self.n += max as u64;
        Ok(SourceRead::Block(SourceBlock::Int {
            bits: self.bits,
            frames,
        }))
    }
    fn is_stereo(&self) -> bool {
        false
    }
    fn describe(&self) -> String {
        "gen".into()
    }
}

/// The production engine thread on a paced generator source.
struct EngineThread {
    running: Arc<AtomicBool>,
    th: Option<JoinHandle<()>>,
}

impl EngineThread {
    fn start(h: &HostHandle, session: SessionConfig) -> Self {
        let engine = Engine::new(
            EngineConfig {
                session_id: h.session_id(),
                session,
                local_output: false,
            },
            h.clone(),
            SourceKind::Paced { stereo: false },
            None,
        );
        let (tx, rx) = channel();
        let running = Arc::new(AtomicBool::new(true));
        let r = running.clone();
        let src = Gen {
            bits: session.mode.bits(),
            n: 0,
        };
        let th = std::thread::spawn(move || {
            let _keep = tx;
            run_engine(
                engine,
                EngineInput::Paced {
                    src: Box::new(src),
                    reopen: None,
                },
                rx,
                r,
                mono_us,
            )
        });
        Self {
            running,
            th: Some(th),
        }
    }
}

impl Drop for EngineThread {
    fn drop(&mut self) {
        self.running.store(false, Ordering::SeqCst);
        if let Some(t) = self.th.take() {
            let _ = t.join();
        }
    }
}

fn session(mode: Mode) -> SessionConfig {
    SessionConfig::new(mode, 150, false, false)
}

/// Peers holding roles `0..n` (peer `mic_role` announces MIC_CALIBRATOR), subscribed.
fn speakers(host: &Host, n: usize, mic_role: Option<usize>) -> Vec<TestPeer> {
    let h = host.handle();
    let ports = h.ports();
    let peers: Vec<TestPeer> = (0..n)
        .map(|r| {
            let caps = if Some(r) == mic_role {
                MIC_CAPS
            } else {
                PEER_CAPS
            };
            let p = TestPeer::connect_caps(ports, &format!("Spk{r}"), caps);
            assert!(h.assign_role(p.peer_id, r as u8));
            p.expect(
                |m| matches!(m, ControlMsg::RoleAssign { role, .. } if usize::from(*role) == r),
                T,
            )
            .expect("role");
            p.start_subscribe();
            p
        })
        .collect();
    assert!(wait_until(T, || h
        .snapshot()
        .peers
        .iter()
        .all(|p| p.subscribed)));
    peers
}

fn stream_start(p: &TestPeer) -> (u32, u64, Mode) {
    match p.expect(|m| matches!(m, ControlMsg::StreamStart { .. }), T) {
        Some(ControlMsg::StreamStart {
            stream_epoch,
            start_pts_us,
            mode,
        }) => (stream_epoch, start_pts_us, mode),
        _ => panic!("STREAM_START"),
    }
}

struct Arm {
    cal_id: u32,
    capture_start: u64,
    capture_ms: u16,
    slots: Vec<(u8, u64)>,
}

fn expect_arm(p: &TestPeer) -> Arm {
    match p.expect(|m| matches!(m, ControlMsg::CalArm { .. }), T) {
        Some(ControlMsg::CalArm {
            cal_id,
            capture_start_pts_us,
            capture_ms,
            slots,
        }) => Arm {
            cal_id,
            capture_start: capture_start_pts_us,
            capture_ms,
            slots,
        },
        other => panic!("CAL_ARM expected, got {other:?}"),
    }
}

/// Every authenticated AUDIO_DATA a peer received: stream_pos → (flags, samples).
fn received(p: &TestPeer, ctx: &StreamContext) -> BTreeMap<u64, (u8, Vec<i32>)> {
    let mut m = BTreeMap::new();
    for (_, o) in p.audio_in.lock().unwrap().iter() {
        if o.msg_type != MSG_AUDIO_DATA {
            continue;
        }
        let pkt = AudioData::parse(&o.plaintext).unwrap();
        pkt.validate(ctx).expect("valid packet");
        let mut s = Vec::new();
        soundshare_core::pcm::unpack(ctx.mode.bits(), &pkt.payload, &mut s).unwrap();
        m.insert(pkt.stream_pos, (pkt.flags, s));
    }
    m
}

fn sample_at(m: &BTreeMap<u64, (u8, Vec<i32>)>, pos: u64) -> Option<i32> {
    let (start, (_, s)) = m.range(..=pos).next_back()?;
    s.get((pos - start) as usize).copied()
}

fn wait_until_host_time(t_us: u64) {
    while mono_us() < t_us {
        std::thread::sleep(Duration::from_millis(20));
    }
}

/// Windowed-sinc fractional-delay kernel (Blackman, ±32 taps).
fn kernel(x: f64) -> f64 {
    if x.abs() >= 32.0 {
        return 0.0;
    }
    let sinc = if x.abs() < 1e-12 {
        1.0
    } else {
        (std::f64::consts::PI * x).sin() / (std::f64::consts::PI * x)
    };
    let w = 0.42
        + 0.5 * (std::f64::consts::PI * x / 32.0).cos()
        + 0.08 * (2.0 * std::f64::consts::PI * x / 32.0).cos();
    sinc * w
}

struct MicModel {
    delay_us: [f64; 6],
    gain: [f64; 6],
}

/// The simulated room: ONE mic capture made by summing the per-role audio the peers actually
/// received, each played at its pts + role_offset, delayed by its acoustic path and the mic's
/// constant latency `l_mic_us`, plus noise. The mic's clock is the host clock − θ.
#[allow(clippy::too_many_arguments)]
fn synthesize(
    peers: &[TestPeer],
    ctx: &StreamContext,
    arm: &Arm,
    offsets: &[i32],
    model: &MicModel,
    l_mic_us: f64,
    theta_us: f64,
) -> (Vec<i16>, i64) {
    let first_host = arm.capture_start - 300_000;
    let len = ((u64::from(arm.capture_ms) * 1000 + 400_000) * 48 / 1000) as usize;
    let mut cap = vec![0.0f64; len];
    let scale = 1.0 / f64::from(1u32 << (ctx.mode.bits() - 1));
    for (r, p) in peers.iter().enumerate() {
        let m = received(p, ctx);
        // Capture index (fractional) at which stream sample `pos` arrives.
        let shift =
            (ctx.start_pts_us as f64 + f64::from(offsets[r]) + model.delay_us[r] + l_mic_us
                - first_host as f64)
                * 0.048;
        let lo = (-shift - 40.0).floor().max(0.0) as u64;
        let hi = (len as f64 - shift + 40.0).ceil().max(0.0) as u64;
        let (s0, s1) = (
            pos_at_or_after(ctx.start_pts_us, arm.capture_start - 200_000),
            pos_at_or_after(
                ctx.start_pts_us,
                arm.capture_start + u64::from(arm.capture_ms) * 1000,
            ),
        );
        for pos in lo..hi {
            let Some(v) = sample_at(&m, pos) else {
                assert!(
                    !(s0..s1).contains(&pos),
                    "role {r}: sample {pos} in the window was lost"
                );
                continue;
            };
            if v == 0 {
                continue;
            }
            let x = f64::from(v) * scale * model.gain[r];
            let c = pos as f64 + shift;
            let n0 = (c - 32.0).ceil().max(0.0) as usize;
            let n1 = ((c + 32.0).floor() as usize).min(len - 1);
            for (n, slot) in cap.iter_mut().enumerate().take(n1 + 1).skip(n0) {
                *slot += x * kernel(n as f64 - c);
            }
        }
    }
    let mut rng = 0x5353_3531_4341_4C31u64;
    let pcm = cap
        .iter()
        .map(|&v| {
            let mut g = -6.0;
            for _ in 0..12 {
                rng ^= rng >> 12;
                rng ^= rng << 25;
                rng ^= rng >> 27;
                g += (rng.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 11) as f64 / (1u64 << 53) as f64;
            }
            let y = v + 0.001 * g;
            (y * 32768.0).round_ties_even().clamp(-32768.0, 32767.0) as i16
        })
        .collect();
    // Mic-local CLOCK_MONOTONIC of pcm[0]: host − θ.
    let first_ns = (first_host as f64 * 1000.0 - theta_us * 1000.0).round() as i64;
    (pcm, first_ns)
}

/// One calibration round with the simulated mic; returns the CAL_RESULT offsets per role.
#[allow(clippy::too_many_arguments)]
fn mic_round(
    peers: &[TestPeer],
    mic: usize,
    ctx: &StreamContext,
    offsets: &[i32],
    model: &MicModel,
    l_mic_us: f64,
    theta_us: f64,
) -> Vec<i32> {
    peers[mic].send(&ControlMsg::CalRequest);
    let arm = expect_arm(&peers[mic]);
    assert_eq!(arm.slots.len(), peers.len());
    assert_eq!(u64::from(arm.capture_ms), 500 * (peers.len() as u64 + 1));
    for (i, &(role, pts)) in arm.slots.iter().enumerate() {
        assert_eq!(usize::from(role), i, "slots in role-index order");
        assert_eq!(pts, arm.capture_start + 500_000 * (i as u64 + 1));
    }
    // The capture ends at capture_start + capture_ms (+ 100 ms read-out); all audio is in.
    wait_until_host_time(arm.capture_start + u64::from(arm.capture_ms) * 1000 + 400_000);
    let (pcm, first_ns) = synthesize(peers, ctx, &arm, offsets, model, l_mic_us, theta_us);
    let analyses = CalAnalyzer::new()
        .analyze(&pcm, first_ns, theta_us, &arm.slots)
        .unwrap();
    for a in &analyses {
        assert_eq!(
            a.status,
            CalStatus::Ok,
            "slot {} status (snr {:.1} dB)",
            a.role,
            a.snr_db
        );
    }
    peers[mic].send(&cal_report(arm.cal_id, &analyses).unwrap());
    peers
        .iter()
        .map(
            |p| match p.expect(|m| matches!(m, ControlMsg::CalResult { .. }), T) {
                Some(ControlMsg::CalResult {
                    cal_id,
                    role_offset_us,
                    status,
                }) => {
                    assert_eq!((cal_id, status), (arm.cal_id, 0));
                    role_offset_us
                }
                other => panic!("CAL_RESULT expected, got {other:?}"),
            },
        )
        .collect()
}

#[test]
fn simulated_mic_offsets_match_ground_truth_independent_of_l_mic() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let peers = speakers(&host, 6, Some(2));
    let _engine = EngineThread::start(&host.handle(), cfg);
    let (epoch, start_pts_us, mode) = stream_start(&peers[0]);
    let ctx = StreamContext {
        mode,
        epoch,
        start_pts_us,
    };
    let model = MicModel {
        delay_us: [1830.0, 3412.7, 970.4, 5208.9, 7066.3, 2650.1],
        gain: [0.5, 0.4, 0.6, 0.3, 0.25, 0.35],
    };
    let max_d = model.delay_us.iter().cloned().fold(f64::MIN, f64::max);
    let truth: Vec<f64> = model.delay_us.iter().map(|d| max_d - d).collect();
    let theta = 7_777.25;

    // Round 1: offsets 0, no mic latency.
    let r1 = mic_round(&peers, 2, &ctx, &[0; 6], &model, 0.0, theta);
    // Round 2: the speakers now play with the round-1 offsets, and the mic has 41.7 ms of
    // constant latency. A correct closed loop reproduces the same alignment.
    let r2 = mic_round(&peers, 2, &ctx, &r1, &model, 41_700.0, theta);
    let h = host.handle();
    for (i, p) in peers.iter().enumerate() {
        assert_eq!(
            h.role_offset(p.peer_id),
            Some(r2[i]),
            "offset applied on the host"
        );
    }
    let err1: Vec<f64> = r1
        .iter()
        .zip(&truth)
        .map(|(m, t)| f64::from(*m) - t)
        .collect();
    let err2: Vec<f64> = r2
        .iter()
        .zip(&truth)
        .map(|(m, t)| f64::from(*m) - t)
        .collect();
    eprintln!("truth  µs: {truth:?}");
    eprintln!("round1 µs: {r1:?}  err {err1:.2?}");
    eprintln!("round2 µs: {r2:?}  err {err2:.2?}  (L_mic = 41.7 ms)");
    for e in err1.iter().chain(&err2) {
        assert!(e.abs() <= 21.0, "offset error {e:.2} µs exceeds ±21 µs");
    }
    for (a, b) in r1.iter().zip(&r2) {
        assert!((a - b).abs() <= 21, "L_mic changed the result: {a} vs {b}");
    }
}

#[test]
fn silence_window_cal_signal_and_chirps_are_bit_exact_at_pts() {
    let cfg = session(Mode::Pcm24);
    let host = start_host(cfg);
    let peers = speakers(&host, 2, Some(1));
    let h = host.handle();
    let _engine = EngineThread::start(&h, cfg);
    let (epoch, start_pts_us, mode) = stream_start(&peers[0]);
    let ctx = StreamContext {
        mode,
        epoch,
        start_pts_us,
    };
    let cal_id = h
        .start_calibration(Some(peers[1].peer_id))
        .expect("host-initiated (TUI c)");
    let arm = expect_arm(&peers[1]);
    assert_eq!(arm.cal_id, cal_id);
    let cap_end = arm.capture_start + u64::from(arm.capture_ms) * 1000;
    wait_until_host_time(cap_end + 500_000);
    let (sil0, sil1) = (arm.capture_start - 200_000, cap_end);
    let s0 = pos_at_or_after(start_pts_us, sil0);
    let s1 = pos_at_or_after(start_pts_us, sil1);
    assert!(wire_pts(start_pts_us, s0) >= sil0 && wire_pts(start_pts_us, s0 - 1) < sil0);
    assert!(wire_pts(start_pts_us, s1) >= sil1 && wire_pts(start_pts_us, s1 - 1) < sil1);
    let chirp = chirp_int(24);
    let mut chirp_samples = 0;
    for (r, p) in peers.iter().enumerate() {
        let m = received(p, &ctx);
        let (_, my_pts) = arm.slots[r];
        let pc = pos_at_or_after(start_pts_us, my_pts);
        assert_eq!(
            wire_pts(start_pts_us, pc),
            my_pts,
            "chirp starts exactly at chirp_pts"
        );
        let mut checked = 0u64;
        for (&pos, (fl, s)) in &m {
            let len = s.len() as u64;
            let flagged = fl & flags::CAL_SIGNAL != 0;
            assert_eq!(
                flagged,
                pos < s1 && pos + len > s0,
                "CAL_SIGNAL at packet {pos}"
            );
            for (i, &v) in s.iter().enumerate() {
                let q = pos + i as u64;
                let expect = if (pc..pc + 4800).contains(&q) {
                    chirp_samples += 1;
                    chirp[(q - pc) as usize]
                } else if (s0..s1).contains(&q) {
                    0
                } else {
                    Gen::sample(24, q, r)
                };
                assert_eq!(
                    v,
                    expect,
                    "role {r} sample {q} (pts {})",
                    wire_pts(start_pts_us, q)
                );
                checked += 1;
            }
        }
        assert!(
            m.range(..s0).next().is_some() && m.range(s1..).next().is_some(),
            "audio around the window"
        );
        assert!(checked > s1 - s0);
    }
    assert_eq!(
        chirp_samples,
        2 * 4800,
        "each slot role carries exactly its own chirp"
    );
}

#[test]
fn report_timeout_sends_cal_abort_2_at_the_deadline() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let peers = speakers(&host, 1, Some(0));
    let _engine = EngineThread::start(&host.handle(), cfg);
    stream_start(&peers[0]);
    peers[0].send(&ControlMsg::CalRequest);
    let arm = expect_arm(&peers[0]);
    let deadline = arm.capture_start + u64::from(arm.capture_ms) * 1000 + 5_000_000;
    let m = peers[0]
        .expect(
            |m| matches!(m, ControlMsg::CalAbort { .. }),
            Duration::from_secs(12),
        )
        .expect("CAL_ABORT");
    let at = mono_us();
    assert_eq!(
        m,
        ControlMsg::CalAbort {
            cal_id: arm.cal_id,
            reason: 2
        }
    );
    assert!(at >= deadline, "not before capture end + 5 s");
    assert!(at < deadline + 2_000_000, "promptly after the deadline");
    assert!(!host.handle().calibrating());
    // A late report is ignored, and a new calibration can start.
    peers[0].send(&ControlMsg::CalReport {
        cal_id: arm.cal_id,
        entries: vec![one_entry()],
    });
    peers[0].send(&ControlMsg::CalRequest);
    let arm2 = expect_arm(&peers[0]);
    assert_ne!(arm2.cal_id, arm.cal_id);
}

#[test]
fn disconnects_mid_calibration_abort() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let h = host.handle();
    let mut peers = speakers(&host, 2, Some(0));
    let _engine = EngineThread::start(&h, cfg);
    stream_start(&peers[0]);
    // A speaker (slot peer) leaves → CAL_ABORT reason 4 to the calibrator.
    let cal_id = h.start_calibration(Some(peers[0].peer_id)).unwrap();
    expect_arm(&peers[0]);
    drop(peers.pop());
    let m = peers[0]
        .expect(|m| matches!(m, ControlMsg::CalAbort { .. }), T)
        .expect("CAL_ABORT");
    assert_eq!(m, ControlMsg::CalAbort { cal_id, reason: 4 });
    assert!(!h.calibrating());
    // The calibrator itself leaves → the calibration is cancelled.
    h.start_calibration(Some(peers[0].peer_id)).unwrap();
    expect_arm(&peers[0]);
    assert!(h.calibrating());
    drop(peers.pop());
    assert!(wait_until(T, || !h.calibrating()));
    let last = h.snapshot().cal_last.unwrap_or_default();
    assert!(last.contains("calibrator disconnected"), "{last}");
}

#[test]
fn one_calibration_at_a_time_and_refusals() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let h = host.handle();
    let a = TestPeer::connect_caps(h.ports(), "MicA", MIC_CAPS);
    let b = TestPeer::connect_caps(h.ports(), "MicB", MIC_CAPS);
    let c = TestPeer::connect_caps(h.ports(), "NoMic", PEER_CAPS);
    h.assign_role(a.peer_id, 0);
    h.assign_role(b.peer_id, 1);
    // No stream yet → busy.
    a.send(&ControlMsg::CalRequest);
    assert_eq!(
        a.expect(|m| matches!(m, ControlMsg::CalAbort { .. }), T),
        Some(ControlMsg::CalAbort {
            cal_id: 0,
            reason: 1
        })
    );
    let _engine = EngineThread::start(&h, cfg);
    stream_start(&a);
    // A peer without MIC_CALIBRATOR → reason 3 (mic error).
    c.send(&ControlMsg::CalRequest);
    assert_eq!(
        c.expect(|m| matches!(m, ControlMsg::CalAbort { .. }), T),
        Some(ControlMsg::CalAbort {
            cal_id: 0,
            reason: 3
        })
    );
    a.send(&ControlMsg::CalRequest);
    let arm = expect_arm(&a);
    // A concurrent request (peer or TUI) → busy.
    b.send(&ControlMsg::CalRequest);
    assert_eq!(
        b.expect(|m| matches!(m, ControlMsg::CalAbort { .. }), T),
        Some(ControlMsg::CalAbort {
            cal_id: 0,
            reason: 1
        })
    );
    assert_eq!(h.start_calibration(None), Err(1));
    // ROSTER shows the calibrating peers (state 2).
    assert!(h
        .snapshot()
        .peers
        .iter()
        .any(|p| p.peer_id == a.peer_id && p.state == 2));
    // A report from the wrong peer or for the wrong cal_id is ignored.
    b.send(&ControlMsg::CalReport {
        cal_id: arm.cal_id,
        entries: vec![one_entry()],
    });
    a.send(&ControlMsg::CalReport {
        cal_id: arm.cal_id + 1,
        entries: vec![one_entry()],
    });
    std::thread::sleep(Duration::from_millis(300));
    assert!(h.calibrating());
    // Operator abort (TUI `c x`) → CAL_ABORT reason 4.
    h.abort_calibration();
    assert_eq!(
        a.expect(|m| matches!(m, ControlMsg::CalAbort { .. }), T),
        Some(ControlMsg::CalAbort {
            cal_id: arm.cal_id,
            reason: 4
        })
    );
    // Calibrator CAL_ABORT (mic error) ends it without a host CAL_ABORT.
    a.send(&ControlMsg::CalRequest);
    let arm2 = expect_arm(&a);
    a.send(&ControlMsg::CalAbort {
        cal_id: arm2.cal_id,
        reason: 3,
    });
    assert!(wait_until(T, || !h.calibrating()));
}

/// A syntactically valid CAL_REPORT entry (CAL_REPORT carries 1..6 entries).
fn one_entry() -> CalReportEntry {
    CalReportEntry {
        role: 0,
        arrival_host_us: 1,
        snr_db_x10: 0,
        status: 1,
    }
}

fn report(arm: &Arm, e_us: &[(i64, u8)]) -> ControlMsg {
    ControlMsg::CalReport {
        cal_id: arm.cal_id,
        entries: arm
            .slots
            .iter()
            .zip(e_us)
            .map(|(&(role, pts), &(e, status))| CalReportEntry {
                role,
                arrival_host_us: (pts as i64 + e) as u64,
                snr_db_x10: 300,
                status,
            })
            .collect(),
    }
}

fn results(peers: &[TestPeer], cal_id: u32) -> Vec<(i32, u8)> {
    peers
        .iter()
        .map(
            |p| match p.expect(|m| matches!(m, ControlMsg::CalResult { .. }), T) {
                Some(ControlMsg::CalResult {
                    cal_id: id,
                    role_offset_us,
                    status,
                }) => {
                    assert_eq!(id, cal_id);
                    (role_offset_us, status)
                }
                other => panic!("CAL_RESULT expected, got {other:?}"),
            },
        )
        .collect()
}

#[test]
fn failed_slots_keep_their_old_offset() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let h = host.handle();
    let peers = speakers(&host, 3, Some(2));
    let _engine = EngineThread::start(&h, cfg);
    stream_start(&peers[0]);
    // Round 1, all ok: e = 5000, 2000, 3000 µs → offsets 0, 3000, 2000.
    peers[2].send(&ControlMsg::CalRequest);
    let arm = expect_arm(&peers[2]);
    peers[2].send(&report(&arm, &[(5000, 0), (2000, 0), (3000, 0)]));
    assert_eq!(
        results(&peers, arm.cal_id),
        vec![(0, 0), (3000, 0), (2000, 0)]
    );
    // Round 2: FR ambiguous (2), FC not found (1): both keep their offsets, status 1.
    peers[2].send(&ControlMsg::CalRequest);
    let arm = expect_arm(&peers[2]);
    peers[2].send(&report(&arm, &[(1000, 0), (4000, 2), (4000, 1)]));
    assert_eq!(
        results(&peers, arm.cal_id),
        vec![(0, 0), (3000, 1), (2000, 1)]
    );
    let offs: Vec<Option<i32>> = peers.iter().map(|p| h.role_offset(p.peer_id)).collect();
    assert_eq!(offs, vec![Some(0), Some(3000), Some(2000)]);
    // The new offsets are what ROLE_ASSIGN carries from now on.
    assert!(h.assign_role(peers[1].peer_id, 4));
    assert_eq!(
        peers[1].expect(|m| matches!(m, ControlMsg::RoleAssign { role: 4, .. }), T),
        Some(ControlMsg::RoleAssign {
            role: 4,
            role_offset_us: 3000
        })
    );
    let _ = Instant::now();
}
