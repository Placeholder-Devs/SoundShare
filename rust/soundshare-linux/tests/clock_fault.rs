//! W-2 sustained capture-clock fault (SPEC §8.7, §18 LCF1 and LCF4, D18), end to end: the
//! engine's capture path (core `CaptureDriftCorrector` driven by the §8.7 CT harness in
//! simulated time) fanned out by the real network host to loopback core peers.
//! LCF2 (d = +200, 120 s) and LCF3 (scripted status) are unit tests in `capture.rs`,
//! `fault.rs` and `engine.rs`.

mod common;

use std::io::Write;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use common::*;
use soundshare_core::audio::{Mode, MSG_AUDIO_DATA, MSG_AUDIO_PARITY};
use soundshare_core::control::{ControlMsg, SessionConfig};
use soundshare_core::limits::{KEEPALIVE_INTERVAL_US, POST_AUTH_READ_TIMEOUT_US};
use soundshare_core::tx::OutPacket;
use soundshare_linux::engine::{CaptureSamples, Engine, EngineConfig, Fanout, SourceKind};
use soundshare_linux::fault::clock_fault_message;
use soundshare_linux::host::StreamInfo;
use soundshare_linux::source::WavSource;

/// The §8.7 CT harness clock (true rate `48000·(1 + d·1e-6)`, `observe` every 480 frames with
/// uniform ±300 µs jitter from xorshift64* seeded `0x5353_3531`, 1 kHz sine at −1 dBFS).
struct CtClock {
    d_ppm: f64,
    t0_ns: i64,
    frames: u64,
    rng: u64,
}

impl CtClock {
    fn uniform(&mut self) -> f64 {
        let mut x = self.rng;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.rng = x;
        (x.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
    }
    fn time_of(&self, f: u64) -> f64 {
        self.t0_ns as f64 + f as f64 / (48_000.0 * (1.0 + self.d_ppm * 1e-6)) * 1e9
    }
    fn next(&mut self, ch: usize) -> (u64, i64, Vec<f64>) {
        let fp = self.frames;
        let j = (self.uniform() * 2.0 - 1.0) * 300_000.0;
        let ts = (self.time_of(fp) + j).round() as i64;
        let amp = 10f64.powf(-1.0 / 20.0);
        let mut v = Vec::with_capacity(480 * ch);
        for i in 0..480u64 {
            let t = (self.time_of(fp + i) - self.t0_ns as f64) * 1e-9;
            let s = amp * (2.0 * std::f64::consts::PI * 1000.0 * t).sin();
            v.extend(std::iter::repeat(s).take(ch));
        }
        self.frames += 480;
        (fp, ts, v)
    }
}

#[test]
fn lcf1_d_plus_1500_stops_once_keeps_session() {
    let cfg = SessionConfig::new(Mode::Pcm16, 150, true, false);
    let host = start_host(cfg);
    let h = host.handle();
    let ports = h.ports();
    let a = TestPeer::connect(ports, "Left");
    let b = TestPeer::connect(ports, "Right");
    a.send(&ControlMsg::RoleRequest { role: 0 });
    b.send(&ControlMsg::RoleRequest { role: 1 });
    a.expect(
        |m| matches!(m, ControlMsg::RoleAssign { role: 0, .. }),
        Duration::from_secs(3),
    )
    .unwrap();
    b.expect(
        |m| matches!(m, ControlMsg::RoleAssign { role: 1, .. }),
        Duration::from_secs(3),
    )
    .unwrap();
    a.start_subscribe();
    b.start_subscribe();
    assert!(wait_until(Duration::from_secs(3), || h
        .snapshot()
        .peers
        .iter()
        .all(|p| p.subscribed)));

    let mut engine = Engine::new(
        EngineConfig {
            session_id: h.session_id(),
            session: cfg,
            local_output: false,
        },
        h.clone(),
        SourceKind::Capture { channels: 6 },
        None,
    );
    // Simulated host time: the epoch anchor and every capture timestamp come from the CT clock.
    let t0_ns: i64 = 1_000_000_000_000;
    assert!(engine.start((t0_ns / 1000) as u64));
    let mut clk = CtClock {
        d_ppm: 1500.0,
        t0_ns,
        frames: 0,
        rng: 0x5353_3531,
    };
    let mut fired_at_buffer = None;
    let mut stop_seen_at = None;
    for i in 0..(30 * 100) {
        let (fp, ts, v) = clk.next(6);
        engine
            .push_capture(CaptureSamples::F64(&v), fp, ts)
            .unwrap();
        if fired_at_buffer.is_none() && !engine.is_streaming() {
            fired_at_buffer = Some(i);
            // Let in-flight datagrams land, then forget everything received so far.
            stop_seen_at = Some(Instant::now());
            std::thread::sleep(Duration::from_millis(400));
            a.audio_in.lock().unwrap().clear();
            b.audio_in.lock().unwrap().clear();
        }
        if i % 50 == 0 {
            std::thread::sleep(Duration::from_millis(1)); // let the loopback peers drain
        }
    }
    let fired = fired_at_buffer.expect("the W-2 stop must fire");
    // The fit spans 1 s after ~1 s of capture; 100 faulted blocks later (10 s) the stop fires.
    assert!(
        (1050..=1250).contains(&fired),
        "fired at buffer {fired} (= {} s)",
        fired as f64 / 100.0
    );
    assert_eq!(engine.stats().clock_faults, 1, "exactly once");

    // TUI status equals the exact §18 string, with the fitted ppm ≥ +1000.
    let status = h.status().expect("status line");
    let ppm: f64 = status
        .strip_prefix("Capture clock fault: measured ")
        .and_then(|r| r.split(' ').next())
        .and_then(|p| p.parse().ok())
        .expect("ppm in status");
    assert!(ppm >= 1000.0, "ppm {ppm}");
    assert_eq!(status, clock_fault_message(ppm));

    // Each peer: exactly one STREAM_STOP {epoch 1, reason 2}; no audio afterwards; the session
    // stays up: a host KEEPALIVE is seen ≥ 5 s after the stop (§18 LCF1). The host sends one
    // every KEEPALIVE_INTERVAL (2 s, §5.5), so instead of sampling a fixed wall-clock window
    // (which could fall between two keepalives) the test waits for it with a deadline of
    // 5 s + one interval + 3 s scheduling margin.
    let t_stop = stop_seen_at.unwrap();
    let ka_interval = Duration::from_micros(KEEPALIVE_INTERVAL_US);
    let ka_deadline = t_stop + Duration::from_secs(5) + ka_interval + Duration::from_secs(3);
    let is_late_ka = |(t, m): &(Instant, ControlMsg)| {
        matches!(m, ControlMsg::Keepalive { .. })
            && t.duration_since(t_stop) >= Duration::from_secs(5)
    };
    for p in [&a, &b] {
        let mut msgs = Vec::new();
        while !msgs.iter().any(is_late_ka) {
            assert!(
                Instant::now() < ka_deadline,
                "KEEPALIVE seen ≥ 5 s after the stop (waited 5 s + {ka_interval:?} + 3 s)"
            );
            msgs.extend(p.drain(Duration::from_millis(100)));
        }
        // The keepalive timer is not starved by the stop: consecutive host keepalives after
        // the stop are never further apart than the §5.5 10 s read timeout.
        let ka_times: Vec<Instant> = msgs
            .iter()
            .filter(|(t, m)| matches!(m, ControlMsg::Keepalive { .. }) && *t >= t_stop)
            .map(|(t, _)| *t)
            .collect();
        let max_gap = ka_times
            .windows(2)
            .map(|w| w[1].duration_since(w[0]))
            .max()
            .unwrap_or_default();
        assert!(
            ka_times.len() >= 2,
            "keepalives after the stop: {}",
            ka_times.len()
        );
        assert!(
            max_gap < Duration::from_micros(POST_AUTH_READ_TIMEOUT_US),
            "keepalive gap {max_gap:?}"
        );
        let stops: Vec<_> = msgs
            .iter()
            .filter(|(_, m)| matches!(m, ControlMsg::StreamStop { .. }))
            .collect();
        assert_eq!(stops.len(), 1, "exactly one STREAM_STOP");
        assert_eq!(
            stops[0].1,
            ControlMsg::StreamStop {
                stream_epoch: 1,
                reason: 2
            }
        );
        let starts: Vec<u32> = msgs
            .iter()
            .filter_map(|(_, m)| match m {
                ControlMsg::StreamStart { stream_epoch, .. } => Some(*stream_epoch),
                _ => None,
            })
            .collect();
        assert_eq!(
            starts,
            vec![1],
            "epoch 1 only: no automatic restart after the stop"
        );
        let stop_idx = msgs
            .iter()
            .position(|(_, m)| matches!(m, ControlMsg::StreamStop { .. }));
        let start_idx = msgs
            .iter()
            .position(|(_, m)| matches!(m, ControlMsg::StreamStart { .. }));
        assert!(start_idx < stop_idx);
        let audio_after = p
            .audio_in
            .lock()
            .unwrap()
            .iter()
            .filter(|(_, o)| o.msg_type == MSG_AUDIO_DATA || o.msg_type == MSG_AUDIO_PARITY)
            .count();
        assert_eq!(audio_after, 0, "no AUDIO_DATA/AUDIO_PARITY after the stop");
        assert!(
            !p.closed.load(std::sync::atomic::Ordering::SeqCst),
            "still authenticated"
        );
    }
    assert_eq!(h.peer_count(), 2);
    assert!(h.snapshot().stream.is_none());

    // `s` starts a new epoch (and is a no-op while streaming).
    assert!(engine.start((clk.time_of(clk.frames) / 1000.0) as u64));
    assert!(!engine.start(0));
    let (fp, ts, v) = clk.next(6);
    engine
        .push_capture(CaptureSamples::F64(&v), fp, ts)
        .unwrap();
    a.expect(
        |m| {
            matches!(
                m,
                ControlMsg::StreamStart {
                    stream_epoch: 2,
                    ..
                }
            )
        },
        Duration::from_secs(3),
    )
    .expect("epoch 2 after s");
    assert!(h.status().is_none(), "status cleared by the new epoch");
}

#[derive(Default, Clone)]
struct Count(Arc<Mutex<(u64, Vec<String>)>>);

impl Fanout for Count {
    fn held_roles(&self) -> u8 {
        0x3F
    }
    fn send_audio(&self, _role: u8, pkts: &[OutPacket]) {
        self.0.lock().unwrap().0 += pkts.len() as u64;
    }
    fn stream_started(&self, info: StreamInfo) {
        self.0
            .lock()
            .unwrap()
            .1
            .push(format!("start {}", info.epoch));
    }
    fn stream_stopped(&self, epoch: u32, reason: u8) {
        self.0
            .lock()
            .unwrap()
            .1
            .push(format!("stop {epoch} {reason}"));
    }
    fn session_config_changed(&self, _cfg: SessionConfig) {}
    fn set_status(&self, line: Option<String>) {
        if let Some(l) = line {
            self.0.lock().unwrap().1.push(l);
        }
    }
}

fn write_wav(path: &std::path::Path, seconds: u32) {
    let rate = 48_000u32;
    let frames = rate * seconds;
    let ch = 2u16;
    let data_len = frames * u32::from(ch) * 2;
    let mut f = std::io::BufWriter::new(std::fs::File::create(path).unwrap());
    f.write_all(b"RIFF").unwrap();
    f.write_all(&(36 + data_len).to_le_bytes()).unwrap();
    f.write_all(b"WAVEfmt ").unwrap();
    f.write_all(&16u32.to_le_bytes()).unwrap();
    f.write_all(&1u16.to_le_bytes()).unwrap();
    f.write_all(&ch.to_le_bytes()).unwrap();
    f.write_all(&rate.to_le_bytes()).unwrap();
    f.write_all(&(rate * u32::from(ch) * 2).to_le_bytes())
        .unwrap();
    f.write_all(&(ch * 2).to_le_bytes()).unwrap();
    f.write_all(&16u16.to_le_bytes()).unwrap();
    f.write_all(b"data").unwrap();
    f.write_all(&data_len.to_le_bytes()).unwrap();
    for n in 0..frames {
        let s =
            ((2.0 * std::f64::consts::PI * 440.0 * f64::from(n) / 48_000.0).sin() * 8000.0) as i16;
        f.write_all(&s.to_le_bytes()).unwrap();
        f.write_all(&(-s).to_le_bytes()).unwrap();
    }
}

#[test]
fn lcf4_wav_source_60s_never_fires() {
    let dir = std::env::temp_dir().join(format!("ss51-lcf4-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let path = dir.join("sixty.wav");
    write_wav(&path, 60);
    let mut src = WavSource::open(&path).unwrap();
    let fan = Count::default();
    let cfg = SessionConfig::new(Mode::Pcm16, 150, false, false);
    let mut e = Engine::new(
        EngineConfig {
            session_id: 7,
            session: cfg,
            local_output: false,
        },
        fan.clone(),
        SourceKind::Paced { stereo: true },
        None,
    );
    let t0 = 5_000_000u64;
    assert!(e.start(t0));
    let mut t = t0;
    let mut more = true;
    while more && t < t0 + 61_000_000 {
        t += 100_000;
        more = e.pump_paced(t, &mut src).unwrap();
        assert!(e.capture().is_none(), "paced sources have no corrector");
    }
    let (sent, ev) = fan.0.lock().unwrap().clone();
    assert_eq!(e.stats().clock_faults, 0, "never fires");
    assert_eq!(
        ev,
        vec!["start 1".to_string(), "stop 1 1".to_string()],
        "ends only by source end"
    );
    assert!(sent > 6 * 6000, "60 s of audio for 6 roles");
    assert!(e.stats().frames >= 60 * 48_000);
    let _ = std::fs::remove_dir_all(&dir);
}
