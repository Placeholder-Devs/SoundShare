//! File Share (FS2) end to end on loopback (FILESHARE_SYNC_SPEC §7 FT-S1/FT-T1 in miniature):
//! (on this machine's private LAN address) a host and two peers pair with the code, exchange files (SHA-256 verified), and play one
//! shared timeline. Every device's null sink records what it plays; a position-coded ramp
//! track lets the test read back which track position each device presented at a given
//! CLOCK_MONOTONIC instant, so the inter-device offset is measured directly.

use std::io::Write;
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::fileshare::msg::{action, QueueItem};
use soundshare_core::fileshare::timeline::PlayState;
use soundshare_jni::audio_out::{PlaybackTap, TapData};
use soundshare_jni::fileshare::engine::{ev, FsEngine, FsPorts, RecordingFsSink};

const PERIOD: usize = 30_000;

/// 16-bit stereo WAV: left = (i mod 30 000) + 1, right = −left (a position-coded ramp).
fn ramp_wav(frames: usize) -> Vec<u8> {
    let mut data = Vec::with_capacity(frames * 4);
    for i in 0..frames {
        let v = (i % PERIOD) as i16 + 1;
        data.extend_from_slice(&v.to_le_bytes());
        data.extend_from_slice(&(-v).to_le_bytes());
    }
    let mut v = Vec::new();
    v.extend_from_slice(b"RIFF");
    v.extend_from_slice(&((36 + data.len()) as u32).to_le_bytes());
    v.extend_from_slice(b"WAVEfmt ");
    v.extend_from_slice(&16u32.to_le_bytes());
    v.extend_from_slice(&1u16.to_le_bytes());
    v.extend_from_slice(&2u16.to_le_bytes());
    v.extend_from_slice(&48_000u32.to_le_bytes());
    v.extend_from_slice(&(48_000u32 * 4).to_le_bytes());
    v.extend_from_slice(&4u16.to_le_bytes());
    v.extend_from_slice(&16u16.to_le_bytes());
    v.extend_from_slice(b"data");
    v.extend_from_slice(&(data.len() as u32).to_le_bytes());
    v.extend_from_slice(&data);
    v
}

fn tmp(tag: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("fs-e2e-{tag}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn wait_for(limit: Duration, mut f: impl FnMut() -> bool) -> bool {
    let t0 = Instant::now();
    while t0.elapsed() < limit {
        if f() {
            return true;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    false
}

fn item(name: &str) -> QueueItem {
    QueueItem {
        name: name.into(),
        artist: "Test".into(),
        album: "Ramp".into(),
        mime: "audio/wav".into(),
        duration_ms: 20_000,
        format_desc: "WAV 16-bit".into(),
        ..Default::default()
    }
}

/// Track position (mod PERIOD, fractional) presented at local monotonic time `t_ns`.
fn presented(tap: &TapData, t_ns: i64) -> Option<f64> {
    let f = (t_ns - tap.start_ns - tap.latency_ns) as f64 * tap.rate_hz / 1e9;
    if f < 1.0 {
        return None;
    }
    let i = f.floor() as usize;
    let a = *tap.samples.get(2 * i)?;
    let b = *tap.samples.get(2 * (i + 1))?;
    if a == 0.0 || b == 0.0 {
        return None;
    }
    let v = a as f64 + (b as f64 - a as f64) * (f - i as f64);
    Some(v * 32768.0 - 1.0)
}

fn circ_diff(a: f64, b: f64) -> f64 {
    let p = PERIOD as f64;
    let mut d = (a - b) % p;
    if d > p / 2.0 {
        d -= p;
    }
    if d < -p / 2.0 {
        d += p;
    }
    d
}

#[test]
fn host_and_two_peers_share_files_and_play_in_sample_sync() {
    // Core refuses loopback sources (SPEC §3): use this machine's private LAN address.
    let Some(ip) = soundshare_jni::sys::local_private_ipv4s()
        .into_iter()
        .next()
    else {
        eprintln!("SKIP: no private IPv4 interface");
        return;
    };
    let (dh, da, db) = (tmp("host"), tmp("a"), tmp("b"));
    let sink_h = Arc::new(RecordingFsSink::default());
    let host = FsEngine::new(true, "Host", dh.join("cache"), sink_h.clone());
    let tap_h: Arc<PlaybackTap> = host.enable_playback_tap();
    let ports = host.start_host(0, FsPorts::EPHEMERAL).unwrap();
    let code = sink_h
        .0
        .lock()
        .unwrap()
        .iter()
        .find(|e| e.kind == ev::CODE)
        .map(|e| e.s.clone())
        .unwrap();

    // A wrong code never gets in. (All test devices share 127.0.0.1, and the host allows one
    // handshake per IP at a time, so the joins below run one after another.)
    let bad_sink = Arc::new(RecordingFsSink::default());
    let bad = FsEngine::new(false, "Intruder", tmp("bad").join("c"), bad_sink.clone());
    let wrong = if code == "000000" { "111111" } else { "000000" };
    assert_eq!(bad.connect(ip, wrong, 0, ports), 0);
    assert!(wait_for(Duration::from_secs(8), || {
        bad_sink
            .0
            .lock()
            .unwrap()
            .iter()
            .any(|e| e.kind == ev::STATE && e.a == 5 && e.b != 0)
    }));
    assert_eq!(host.connections(), 0, "wrong code rejected");
    bad.stop();

    let mk = |name: &str, dir: &PathBuf| {
        let sink = Arc::new(RecordingFsSink::default());
        let e = FsEngine::new(false, name, dir.join("cache"), sink.clone());
        let tap = e.enable_playback_tap();
        (e, sink, tap)
    };
    let (pa, _sa, tap_a) = mk("Peer A", &da);
    let (pb, _sb, tap_b) = mk("Peer B", &db);
    assert_eq!(pa.connect(ip, &code, 0, ports), 0);
    assert!(
        wait_for(Duration::from_secs(10), || host.connections() == 1),
        "peer A joins"
    );
    assert_eq!(pb.connect(ip, &code, 0, ports), 0);
    assert!(
        wait_for(Duration::from_secs(10), || host.connections() == 2),
        "peer B joins"
    );

    // The host adds a 20 s track, peer A a 3 s one; both reach every device, verified.
    let p1 = dh.join("song1.wav");
    std::fs::File::create(&p1)
        .unwrap()
        .write_all(&ramp_wav(48_000 * 20))
        .unwrap();
    let p2 = da.join("song2.wav");
    std::fs::File::create(&p2)
        .unwrap()
        .write_all(&ramp_wav(48_000 * 3))
        .unwrap();
    let t1 = host
        .add_local_track(std::fs::File::open(&p1).unwrap(), item("song1.wav"))
        .unwrap();
    let t2 = pa
        .add_local_track(std::fs::File::open(&p2).unwrap(), item("song2.wav"))
        .unwrap();
    let all_have = |e: &FsEngine| {
        let c = e.complete_tracks();
        c.contains(&t1) && c.contains(&t2)
    };
    assert!(
        wait_for(Duration::from_secs(20), || all_have(&host)
            && all_have(&pa)
            && all_have(&pb)),
        "files distributed: host {:?} a {:?} b {:?}",
        host.complete_tracks().len(),
        pa.complete_tracks().len(),
        pb.complete_tracks().len()
    );

    // A peer asks; the host schedules; every device gets the same timeline.
    assert_eq!(pb.request(action::TRACK, t1, 0), 0);
    assert!(wait_for(Duration::from_secs(5), || {
        let t = host.timeline();
        t.state == PlayState::Playing && t.track == t1 && pa.timeline() == t && pb.timeline() == t
    }));
    let start = Instant::now();

    // Let the clocks lock and the PLLs seed, then measure alignment over 2 s.
    std::thread::sleep(Duration::from_secs(12));
    let (h, a, b) = (tap_h.snapshot(), tap_a.snapshot(), tap_b.snapshot());
    let now = soundshare_jni::sys::mono_ns() - 300_000_000;
    let mut errs = Vec::new();
    for k in 0..200 {
        let t = now - 2_000_000_000 + k * 10_000_000;
        let (Some(x), Some(y), Some(z)) = (presented(&h, t), presented(&a, t), presented(&b, t))
        else {
            continue;
        };
        // Skip instants near the ramp's wrap (interpolation across it is meaningless).
        if !(500.0..(PERIOD as f64 - 500.0)).contains(&x.rem_euclid(PERIOD as f64)) {
            continue;
        }
        errs.push(circ_diff(y, x).abs() / 0.048);
        errs.push(circ_diff(z, x).abs() / 0.048);
        if k % 20 == 0 {
            eprintln!(
                "t-{:.2}s  a-h {:+.1} µs  b-h {:+.1} µs",
                (now - t) as f64 / 1e9,
                circ_diff(y, x) / 0.048,
                circ_diff(z, x) / 0.048
            );
        }
    }
    eprintln!(
        "players: host {:?} a {:?} b {:?}",
        host.debug_player(),
        pa.debug_player(),
        pb.debug_player()
    );
    assert!(errs.len() > 100, "enough measurements: {}", errs.len());
    errs.sort_by(|p, q| p.partial_cmp(q).unwrap());
    let p95 = errs[errs.len() * 95 / 100];
    let max = errs[errs.len() - 1];
    eprintln!(
        "inter-device offset: p95 {p95:.1} µs, max {max:.1} µs ({} samples)",
        errs.len()
    );
    assert!(p95 <= 250.0, "p95 {p95} µs");
    assert!(max <= 500.0, "max {max} µs");
    // The audible position the UI shows advances with the timeline on every device.
    let ph = host.position_ms();
    assert!(
        (10_000..14_000).contains(&ph),
        "host position {ph} ms after {:?}",
        start.elapsed()
    );
    assert!((pa.position_ms() - ph).abs() < 50);

    // Pause from a peer: every device goes silent at the same sample.
    assert_eq!(pa.request(action::PAUSE, [0; 16], 0), 0);
    assert!(wait_for(Duration::from_secs(3), || {
        pb.timeline().state == PlayState::Paused && host.timeline().state == PlayState::Paused
    }));
    std::thread::sleep(Duration::from_millis(600));
    let (h, a) = (tap_h.snapshot(), tap_a.snapshot());
    let last_sound = |d: &TapData| {
        let i = d.samples.iter().rposition(|&s| s != 0.0).unwrap() / 2;
        d.start_ns + d.latency_ns + (i as f64 * 1e9 / d.rate_hz) as i64
    };
    let gap_us = (last_sound(&h) - last_sound(&a)).abs() as f64 / 1000.0;
    assert!(gap_us < 500.0, "pause instants differ by {gap_us} µs");

    // The host ends the party: peers stop at once (no reconnect attempts).
    let t_stop = Instant::now();
    host.stop();
    let ended = |s: &RecordingFsSink| {
        s.0.lock()
            .unwrap()
            .iter()
            .any(|e| e.kind == ev::STATE && e.a == 5)
    };
    assert!(
        wait_for(Duration::from_secs(3), || ended(&_sa) && ended(&_sb)),
        "peers see the host leave"
    );
    assert!(t_stop.elapsed() < Duration::from_secs(5));
    for e in [&pa, &pb] {
        e.stop();
    }
    for d in [dh, da, db] {
        let _ = std::fs::remove_dir_all(d);
    }
}
