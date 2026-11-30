//! End-to-end run of the real `soundshare-linux` binary (SPEC §18) with `--source pipewire
//! --local-output` on the real ports 5010-5013, against a soundshare-core peer connecting over
//! the LAN IP (a §3 private source). A quiet 1 kHz tone is played into the
//! `soundshare_surround` sink with `pw-play`, so audio flows PipeWire capture → core capture
//! clock → host chain → packetizer → AEAD → UDP → peer decode. The binary is then stopped with
//! SIGTERM: it must exit 0, send BYE 1, release the ports and remove its PipeWire nodes, and the
//! user's default sink must be unchanged.
//!
//! Ignored by default (needs a PipeWire session and free ports 5010-5013); run with
//! `cargo test -p soundshare-linux --features pipewire --test e2e_binary -- --ignored`.
#![cfg(feature = "pipewire")]

mod common;

use std::io::{BufRead, BufReader, Write};
use std::process::{Command, Stdio};
use std::sync::mpsc::channel;
use std::time::{Duration, Instant};

use common::*;
use soundshare_core::audio::{AudioData, StreamContext, MSG_AUDIO_DATA};
use soundshare_core::control::ControlMsg;
use soundshare_linux::host::Ports;
use soundshare_linux::lan::detect_lan_ip;

fn sh(c: &str) -> String {
    let o = Command::new("sh").arg("-c").arg(c).output().expect("sh");
    String::from_utf8_lossy(&o.stdout).trim().to_string()
}

fn soundshare_nodes() -> usize {
    sh("pw-cli ls Node 2>/dev/null")
        .lines()
        .filter(|l| l.contains("node.name = \"soundshare_surround"))
        .count()
}

fn write_tone(path: &std::path::Path) {
    // 4 s, stereo, 48 kHz, 16-bit, 1 kHz at −30 dBFS (above the 140 Hz crossover, so the
    // local LFE output stays essentially silent).
    let frames = 48_000u32 * 4;
    let data_len = frames * 4;
    let mut f = std::io::BufWriter::new(std::fs::File::create(path).unwrap());
    f.write_all(b"RIFF").unwrap();
    f.write_all(&(36 + data_len).to_le_bytes()).unwrap();
    f.write_all(b"WAVEfmt ").unwrap();
    f.write_all(&16u32.to_le_bytes()).unwrap();
    for v in [1u16, 2] {
        f.write_all(&v.to_le_bytes()).unwrap();
    }
    for v in [48_000u32, 48_000 * 4] {
        f.write_all(&v.to_le_bytes()).unwrap();
    }
    for v in [4u16, 16] {
        f.write_all(&v.to_le_bytes()).unwrap();
    }
    f.write_all(b"data").unwrap();
    f.write_all(&data_len.to_le_bytes()).unwrap();
    for n in 0..frames {
        let s =
            ((2.0 * std::f64::consts::PI * 1000.0 * f64::from(n) / 48_000.0).sin() * 1036.0) as i16;
        f.write_all(&s.to_le_bytes()).unwrap();
        f.write_all(&s.to_le_bytes()).unwrap();
    }
}

#[test]
#[ignore = "needs a PipeWire session and free ports 5010-5013; run explicitly"]
fn real_binary_pipewire_source_end_to_end() {
    let lan = detect_lan_ip();
    assert!(
        soundshare_core::net::is_allowed_source(lan),
        "need a private LAN IP, got {lan}"
    );
    assert_eq!(
        soundshare_nodes(),
        0,
        "no leftover soundshare node before the run"
    );
    let default_before = sh("pactl get-default-sink 2>/dev/null");
    let dir = std::env::temp_dir().join(format!("ss51-e2e-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    let tone = dir.join("tone.wav");
    write_tone(&tone);

    let mut child = Command::new(env!("CARGO_BIN_EXE_soundshare-linux"))
        .args([
            "host",
            "--source",
            "pipewire",
            "--local-output",
            "--mode",
            "pcm16",
            "--name",
            "E2E",
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .expect("spawn binary");
    let pid = child.id();
    let (tx, rx) = channel::<String>();
    let out = child.stdout.take().unwrap();
    std::thread::spawn(move || {
        for l in BufReader::new(out).lines().map_while(Result::ok) {
            if tx.send(l).is_err() {
                break;
            }
        }
    });
    let mut screen = Vec::new();
    let mut code = None;
    let end = Instant::now() + Duration::from_secs(10);
    while code.is_none() && Instant::now() < end {
        if let Ok(l) = rx.recv_timeout(Duration::from_millis(200)) {
            if let Some(c) = l.trim().strip_prefix("Pairing code: ") {
                code = Some(c[..6].to_string());
            }
            screen.push(l);
        }
    }
    let code = code.expect("TUI shows the pairing code");

    let result = std::panic::catch_unwind(|| {
        let peer = TestPeer::connect_at(lan, Ports::SPEC, &code, "E2E peer");
        peer.expect(
            |m| matches!(m, ControlMsg::SessionConfig(_)),
            Duration::from_secs(3),
        )
        .expect("SESSION_CONFIG");
        peer.send(&ControlMsg::RoleRequest { role: 0 });
        peer.expect(
            |m| matches!(m, ControlMsg::RoleAssign { role: 0, .. }),
            Duration::from_secs(3),
        )
        .expect("FL");
        let ss = peer
            .expect(
                |m| matches!(m, ControlMsg::StreamStart { .. }),
                Duration::from_secs(5),
            )
            .expect("STREAM_START (capture running, first observe done)");
        let ControlMsg::StreamStart {
            stream_epoch,
            start_pts_us,
            mode,
        } = ss
        else {
            unreachable!()
        };
        peer.start_subscribe();
        let mut play = Command::new("pw-play")
            .args(["--target", "soundshare_surround"])
            .arg(&tone)
            .stdout(Stdio::null())
            .stderr(Stdio::null())
            .spawn()
            .expect("pw-play");
        std::thread::sleep(Duration::from_millis(3000));
        let _ = play.kill();
        let _ = play.wait();
        let ctx = StreamContext {
            mode,
            epoch: stream_epoch,
            start_pts_us,
        };
        let got = peer.audio_in.lock().unwrap().clone();
        let mut data = 0;
        let mut peak = 0i32;
        for (_, o) in &got {
            if o.msg_type == MSG_AUDIO_DATA {
                let p = AudioData::parse(&o.plaintext).unwrap();
                p.validate(&ctx).expect("valid packet");
                let mut s = Vec::new();
                soundshare_core::pcm::unpack(16, &p.payload, &mut s).unwrap();
                peak = peak.max(s.iter().map(|v| v.abs()).max().unwrap_or(0));
                data += 1;
            }
        }
        (data, peak, peer)
    });

    // Always stop the binary, whatever happened above.
    let _ = Command::new("kill")
        .args(["-TERM", &pid.to_string()])
        .status();
    let t = Instant::now();
    let status = loop {
        if let Some(s) = child.try_wait().unwrap() {
            break Some(s);
        }
        if t.elapsed() > Duration::from_secs(10) {
            let _ = child.kill();
            break child.wait().ok();
        }
        std::thread::sleep(Duration::from_millis(50));
    };
    std::thread::sleep(Duration::from_millis(500));
    let nodes_after = soundshare_nodes();
    let ports_after = sh("ss -lntu | grep -cE ':501[0-3] '");
    let default_after = sh("pactl get-default-sink 2>/dev/null");
    let _ = std::fs::remove_dir_all(&dir);
    let mut stderr = String::new();
    if let Some(mut e) = child.stderr.take() {
        let _ = std::io::Read::read_to_string(&mut e, &mut stderr);
    }

    let (data, peak, peer) = match result {
        Ok(v) => v,
        Err(p) => std::panic::resume_unwind(p),
    };
    eprintln!("E2E: {data} AUDIO_DATA packets for FL, peak |sample| {peak}");
    let bye = peer.drain(Duration::from_millis(300));
    assert!(data >= 100, "audio flowed: {data} packets");
    assert!(
        peak > 200,
        "the pw-play tone reached the peer (peak {peak})"
    );
    assert!(
        bye.iter().any(|(_, m)| *m == ControlMsg::Bye { reason: 1 }),
        "BYE 1 on shutdown"
    );
    assert_eq!(
        status.and_then(|s| s.code()),
        Some(0),
        "exit 0 after SIGTERM; stderr: {stderr}"
    );
    assert_eq!(nodes_after, 0, "no soundshare PipeWire node remains");
    assert_eq!(ports_after, "0", "ports 5010-5013 released");
    assert_eq!(default_before, default_after, "default sink unchanged");
    screen.extend(rx.try_iter());
    assert!(
        screen.iter().any(|l| l.contains("soundshare_surround")),
        "TUI shows the source"
    );
}
