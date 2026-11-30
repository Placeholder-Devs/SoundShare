//! PipeWire smoke test (SPEC §18, D19 "Build gates": runs with `--features pipewire`). Needs a
//! running PipeWire session. Creates the `soundshare_surround` 6-channel virtual sink and the
//! `--local-output` LFE stream, checks them in the graph, checks that capture buffers arrive
//! with CLOCK_MONOTONIC `pw_time.now` at ≈ 48 kHz, that the LFE playback callback consumes the
//! scheduled samples (silence only, nothing audible), then tears down and checks that no
//! soundshare node remains and that the user's default sink never changed.
#![cfg(feature = "pipewire")]

use std::process::Command;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use soundshare_linux::lfe_out::{sample_time_us, LfeScheduler};
use soundshare_linux::pw::{self, PwOptions, LFE_NODE_NAME, SINK_NODE_NAME};
use soundshare_linux::sys::{mono_ns, mono_us};

fn sh(c: &str) -> String {
    let o = Command::new("sh").arg("-c").arg(c).output().expect("sh");
    String::from_utf8_lossy(&o.stdout).trim().to_string()
}

fn node_count(name: &str) -> usize {
    sh("pw-cli ls Node 2>/dev/null")
        .lines()
        .filter(|l| l.contains(&format!("node.name = \"{name}\"")))
        .count()
}

#[test]
fn sink_and_local_lfe_lifecycle() {
    let default_before = sh("pactl get-default-sink 2>/dev/null");
    assert_eq!(
        node_count(SINK_NODE_NAME),
        0,
        "no leftover sink before the test"
    );

    let lfe = Arc::new(Mutex::new(LfeScheduler::new()));
    let (tx, rx) = std::sync::mpsc::sync_channel(1024);
    let mut h = pw::start(
        PwOptions {
            sink: true,
            local_lfe: Some(lfe.clone()),
        },
        tx,
    )
    .expect("PipeWire available");

    // LFE: 1 s of silence scheduled 300 ms from now; the playback callback must consume it.
    let t0 = mono_us() + 300_000;
    lfe.lock()
        .unwrap()
        .push(sample_time_us(t0, 0), &vec![0.0f32; 48_000]);

    let start = Instant::now();
    let mut chunks = 0u64;
    let mut first: Option<(u64, i64)> = None;
    let mut last = (0u64, 0i64);
    let mut frames = 0u64;
    while start.elapsed() < Duration::from_millis(2500) {
        if let Ok((fp, ns, v)) = rx.recv_timeout(Duration::from_millis(50)) {
            assert_eq!(v.len() % 6, 0, "whole 6-channel frames");
            assert_eq!(
                fp, frames,
                "frames_received_before_this_buffer is contiguous"
            );
            frames += (v.len() / 6) as u64;
            chunks += 1;
            first.get_or_insert((fp, ns));
            last = (fp, ns);
        }
    }

    let sinks = node_count(SINK_NODE_NAME);
    let lfes = node_count(LFE_NODE_NAME);
    let ports = sh("pw-link -i 2>/dev/null");
    let default_during = sh("pactl get-default-sink 2>/dev/null");
    let lfe_left = lfe.lock().unwrap().buffered();
    h.stop();
    std::thread::sleep(Duration::from_millis(500));
    let sinks_after = node_count(SINK_NODE_NAME);
    let lfes_after = node_count(LFE_NODE_NAME);
    let default_after = sh("pactl get-default-sink 2>/dev/null");

    assert_eq!(sinks, 1, "the virtual sink exists while running");
    assert_eq!(lfes, 1, "the local LFE stream exists while running");
    for ch in ["FL", "FR", "FC", "LFE", "RL", "RR"] {
        assert!(
            ports.contains(&format!("{SINK_NODE_NAME}:playback_{ch}")),
            "port playback_{ch}"
        );
    }
    assert_eq!(
        ports
            .lines()
            .filter(|l| l.starts_with(&format!("{SINK_NODE_NAME}:")))
            .count(),
        6,
        "exactly 6 input ports"
    );
    assert!(
        chunks >= 20,
        "capture buffers arrive (always-process): {chunks}"
    );
    let (f0, t0n) = first.unwrap();
    let (f1, t1n) = last;
    let rate = (f1 - f0) as f64 / ((t1n - t0n) as f64 * 1e-9);
    eprintln!("sink: {chunks} buffers, {frames} frames, measured {rate:.1} Hz");
    assert!((40_000.0..56_000.0).contains(&rate), "rate {rate}");
    let now = mono_ns();
    assert!(
        t1n <= now && now - t1n < 2_000_000_000,
        "pw_time.now is CLOCK_MONOTONIC"
    );
    assert!(
        lfe_left < 48_000,
        "LFE playback consumed samples ({lfe_left} left)"
    );
    assert_eq!(sinks_after, 0, "sink removed on teardown");
    assert_eq!(lfes_after, 0, "LFE stream removed on teardown");
    assert_eq!(default_before, default_during, "default sink unchanged");
    assert_eq!(default_before, default_after, "default sink unchanged");
}
