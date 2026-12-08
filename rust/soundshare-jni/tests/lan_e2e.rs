//! End-to-end over real sockets: `HostEngine` and `PeerEngine` on this machine's private LAN
//! address (core rejects loopback sources, SPEC §3). Covers discovery, the SPAKE2 handshake
//! (right and wrong code), roles, clock sync, the file source and UDP audio reception.
//!
//! The host binds kernel-chosen ports (`Ports::EPHEMERAL`), never the fixed 5010-5013, so this
//! test cannot collide with a running host or other tests. Production code always uses
//! `Ports::SPEC`. Skipped only when the machine has no private IPv4 address.

#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::audio::Mode;
use soundshare_core::error::code::*;
use soundshare_core::pll::{PllState, SeedQuality};
use soundshare_jni::events::{peer_event, state, Event, RecordingSink};
use soundshare_jni::host::HostConfig;
use soundshare_jni::host_io::HostEngine;
use soundshare_jni::peer::PeerEngine;
use soundshare_jni::Ports;

const STREAM_SECS: u32 = 15;
const MEASURE_SECS: u64 = 11;

fn wait_for(sink: &RecordingSink, secs: u64, f: impl Fn(&Event) -> bool) -> bool {
    wait_after(sink, 0, secs, f)
}

fn wait_after(sink: &RecordingSink, skip: usize, secs: u64, f: impl Fn(&Event) -> bool) -> bool {
    let t0 = Instant::now();
    while t0.elapsed() < Duration::from_secs(secs) {
        if sink.snapshot().iter().skip(skip).any(&f) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    false
}

fn wav(path: &std::path::Path, secs: u32) {
    let frames = 48_000 * secs;
    let data_len = frames * 4;
    let mut w = Vec::new();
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
    for i in 0..frames {
        let s = ((f64::from(i) * 0.06).sin() * 9000.0) as i16;
        w.extend_from_slice(&s.to_le_bytes());
        w.extend_from_slice(&s.to_le_bytes());
    }
    std::fs::write(path, w).unwrap();
}

#[test]
fn lan_pairing_roles_clock_and_audio() {
    let Some(ip) = soundshare_jni::sys::local_private_ipv4s()
        .into_iter()
        .next()
    else {
        eprintln!("SKIP: no private IPv4 interface");
        return;
    };
    soundshare_jni::audio_out::set_null_sink_dac_drift_ppm(300.0);
    let hsink = Arc::new(RecordingSink::default());
    let host = HostEngine::new(
        HostConfig {
            name: "E2E Host".into(),
            mode: Mode::Flac16,
            bass_mgmt: false,
            upmix: true,
        },
        hsink.clone(),
    )
    .unwrap();
    let ports = host.start_with_ports(0, Ports::EPHEMERAL).unwrap();
    assert!(ports.ctrl != 0 && ports.audio != 0 && ports.clock != 0 && ports.discovery != 0);
    assert_ne!(ports, Ports::SPEC);
    let code = hsink
        .snapshot()
        .iter()
        .find_map(|e| match e {
            Event::PairingCode(c) => Some(c.clone()),
            _ => None,
        })
        .unwrap();

    // Discovery finds the host (the reply's source is one of our addresses).
    // Broadcast probes plus a unicast probe to our own address (some hosts firewall local
    // broadcast delivery), sent to the host's ephemeral discovery port.
    let psink = Arc::new(RecordingSink::default());
    let peer = PeerEngine::new("E2E Peer", 0x3f, psink.clone()).unwrap();
    let stop = Arc::new(std::sync::atomic::AtomicBool::new(false));
    soundshare_jni::discovery::run_scan_with(
        psink.clone(),
        0,
        Duration::from_millis(1200),
        stop,
        &[ip],
        ports.discovery,
    )
    .unwrap();
    let sid = host.core().session_id().unwrap() as i32;
    assert!(wait_for(&psink, 3, |e| matches!(e,
        Event::Discovered { session_id, pairing: true, name, .. } if *session_id == sid && name == "E2E Host")));

    // Wrong code: one failed guess, no automatic retry (§5.1).
    let wrong = if code == "000000" { "000001" } else { "000000" };
    let bad = PeerEngine::new("Bad", 0x3f, psink.clone()).unwrap();
    assert_eq!(bad.connect_with_ports(&ip.to_string(), wrong, 0, ports), OK);
    assert!(wait_for(&psink, 8, |e| *e
        == Event::StateChanged {
            state: state::DISCONNECTED,
            error: ERR_AUTH_FAILED
        }));
    assert!(wait_for(&hsink, 3, |e| matches!(e,
        Event::PeerEvent { event, .. } if *event == peer_event::AUTH_FAILED)));
    bad.shutdown();

    // Right code.
    assert_eq!(
        peer.connect_with_ports(&ip.to_string(), &code, 0, ports),
        OK
    );
    assert!(wait_for(&psink, 8, |e| *e
        == Event::StateChanged {
            state: state::CONNECTED,
            error: OK
        }));
    assert!(wait_for(&hsink, 3, |e| matches!(e,
        Event::PeerEvent { event, name, .. } if *event == peer_event::JOINED && name == "E2E Peer")));
    assert_eq!(peer.request_role(0), OK);
    assert!(wait_for(&psink, 3, |e| matches!(
        e,
        Event::RoleChanged { role: 0, .. }
    )));
    assert!(wait_for(
        &psink,
        3,
        |e| matches!(e, Event::Roster { roles, .. } if roles == &vec![0])
    ));

    // Clock sync locks within a few seconds (20 Hz phase).
    let t0 = Instant::now();
    let mut tel = [0i64; 16];
    while t0.elapsed() < Duration::from_secs(5) {
        peer.telemetry(&mut tel);
        if tel[12] == 1 {
            break;
        }
        std::thread::sleep(Duration::from_millis(50));
    }
    assert_eq!(tel[12], 1, "clock_locked");
    assert!(tel[3].abs() < 5_000, "same machine: θ ≈ 0 (got {})", tel[3]);

    // File source → STREAM_START → sustained authenticated UDP audio, decoded and played out
    // through the paced null sink (48 kHz of CLOCK_MONOTONIC, +300 ppm DAC drift), with the RA6
    // gate, PLL seeding and tracking running exactly as on a device.
    let path = std::env::temp_dir().join(format!("ss51_e2e_{}.wav", std::process::id()));
    wav(&path, STREAM_SECS);
    assert_eq!(
        host.core()
            .set_source_file(std::fs::File::open(&path).unwrap(), false),
        OK
    );
    let _ = std::fs::remove_file(&path);
    assert!(wait_for(&psink, 3, |e| *e
        == Event::StateChanged {
            state: state::STREAMING,
            error: OK
        }));
    let mark = psink.snapshot().len();
    let started = Instant::now();
    std::thread::sleep(Duration::from_secs(2));
    peer.telemetry(&mut tel);
    let pkts_a = tel[7];
    let window = Instant::now();
    std::thread::sleep(Duration::from_secs(MEASURE_SECS));
    peer.telemetry(&mut tel);
    let secs = window.elapsed().as_secs_f64();
    let got = tel[7] - pkts_a;
    let expected = secs * 48_000.0 / 512.0; // FLAC16: one 512-sample frame per packet
    eprintln!(
        "lan_e2e: {got} packets in {secs:.2} s (expected {expected:.0}), lost {} late {} \
         fec {} buffer {} ms pll {:+.2} ppm locked {} after {:.1} s; pll {:?}",
        tel[9],
        tel[10],
        tel[8],
        tel[6],
        tel[5] as f64 / 100.0,
        tel[13],
        started.elapsed().as_secs_f64(),
        peer.pll_status()
    );
    assert_eq!(tel[0], i64::from(state::STREAMING));
    assert_eq!(tel[1], 0, "role FL");
    assert!(
        got as f64 >= 0.9 * expected,
        "pkts_received {got} < 90% of {expected:.0}"
    );
    assert_eq!(tel[9], 0, "lost");
    assert_eq!(tel[10], 0, "late");
    assert_eq!(tel[11], 0, "auth_fail");
    assert!(tel[15] >= 1, "epoch");
    assert_eq!(tel[13], 1, "pll_locked");
    let (pll_state, quality, seed, _) = peer.pll_status().unwrap();
    assert_eq!(pll_state, PllState::Tracking);
    assert!(matches!(
        quality,
        Some(SeedQuality::Full | SeedQuality::DacOnly)
    ));
    // u* = skew − dac ≈ 0 − 300 ppm (same machine: host and peer share CLOCK_MONOTONIC).
    let seed = seed.unwrap();
    assert!((seed + 300.0).abs() < 30.0, "seed ppm {seed}");
    let mut ht = [0i64; 16];
    host.core().telemetry(&mut ht);
    assert_eq!(ht[0], i64::from(state::HOST_STREAMING));
    assert_eq!(ht[14], 1, "peer_count");

    // The source ends: STREAM_STOP → the peer returns to CONNECTED; then a clean BYE.
    assert!(wait_after(&psink, mark, 5, |e| *e
        == Event::StateChanged {
            state: state::CONNECTED,
            error: OK
        }));
    assert!(started.elapsed() < Duration::from_secs(u64::from(STREAM_SECS) + 5));
    assert_eq!(peer.disconnect(), OK);
    assert!(wait_for(&hsink, 3, |e| matches!(e,
        Event::PeerEvent { event, .. } if *event == peer_event::LEFT)));
    peer.shutdown();
    assert_eq!(host.stop(), OK);
}
