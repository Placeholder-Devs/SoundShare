//! Cross-implementation test: the real `soundshare-linux` binary as host (WAV source, every
//! mode) against this crate's `PeerEngine`. It checks sustained decode and playout through the
//! paced null sink: ≥ 90 % of the expected packets, no lost or late packets, PLL locked.
//!
//! The linux binary only binds the fixed ports 5010-5013 (it has no port option and its crate is
//! not edited here), so this test skips itself when those ports are busy, when the binary has
//! not been built (`cargo build -p soundshare-linux`; `cargo test --workspace` builds it), or
//! when the machine has no private IPv4 address. The host process is always terminated and
//! reaped, and the ports are checked free afterwards.

#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::io::{BufRead, BufReader};
use std::net::{Ipv4Addr, SocketAddrV4, TcpListener, UdpSocket};
use std::path::PathBuf;
use std::process::{Child, Command, Stdio};
use std::sync::mpsc::{channel, Receiver};
use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::error::code::*;
use soundshare_jni::events::{state, Event, RecordingSink};
use soundshare_jni::peer::PeerEngine;

const STREAM_SECS: u32 = 14;
const SETTLE_SECS: u64 = 2;
const MEASURE_SECS: u64 = 9;

fn binary() -> Option<PathBuf> {
    if let Some(p) = std::env::var_os("SS51_LINUX_BIN") {
        return Some(PathBuf::from(p)).filter(|p| p.is_file());
    }
    let target = std::env::var_os("CARGO_TARGET_DIR")
        .map(PathBuf::from)
        .unwrap_or_else(|| PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../target"));
    Some(target.join("debug/soundshare-linux")).filter(|p| p.is_file())
}

fn ports_free() -> bool {
    let any = Ipv4Addr::UNSPECIFIED;
    TcpListener::bind(SocketAddrV4::new(any, 5010)).is_ok()
        && (5011..=5013).all(|p| UdpSocket::bind(SocketAddrV4::new(any, p)).is_ok())
}

/// Terminates (SIGTERM, then SIGKILL) and reaps the host on every exit path.
struct HostProc(Child);

impl HostProc {
    fn stop(&mut self) -> Option<std::process::ExitStatus> {
        let _ = Command::new("kill")
            .arg("-TERM")
            .arg(self.0.id().to_string())
            .status();
        let t0 = Instant::now();
        while t0.elapsed() < Duration::from_secs(5) {
            if let Ok(Some(st)) = self.0.try_wait() {
                return Some(st);
            }
            std::thread::sleep(Duration::from_millis(50));
        }
        let _ = self.0.kill();
        self.0.wait().ok()
    }
}

impl Drop for HostProc {
    fn drop(&mut self) {
        if let Ok(None) = self.0.try_wait() {
            self.stop();
        }
    }
}

fn wav(path: &std::path::Path, secs: u32) {
    let frames = 48_000 * secs;
    let data_len = frames * 4;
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
    for n in 0..frames {
        let s =
            ((2.0 * std::f64::consts::PI * 997.0 * f64::from(n) / 48_000.0).sin() * 8000.0) as i16;
        w.extend_from_slice(&s.to_le_bytes());
        w.extend_from_slice(&s.to_le_bytes());
    }
    std::fs::write(path, w).unwrap();
}

fn wait_for(sink: &RecordingSink, secs: u64, f: impl Fn(&Event) -> bool) -> bool {
    let t0 = Instant::now();
    while t0.elapsed() < Duration::from_secs(secs) {
        if sink.snapshot().iter().any(&f) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(20));
    }
    false
}

/// Pairing code from the host's TUI line "  Pairing code: 123456  (accepting peers)".
fn read_code(lines: &Receiver<String>) -> Option<String> {
    let deadline = Instant::now() + Duration::from_secs(10);
    while Instant::now() < deadline {
        let Ok(l) = lines.recv_timeout(Duration::from_millis(200)) else {
            continue;
        };
        if let Some(rest) = l.trim().strip_prefix("Pairing code:") {
            let c: String = rest.trim().chars().take(6).collect();
            if c.len() == 6 && c.bytes().all(|b| b.is_ascii_digit()) {
                return Some(c);
            }
        }
    }
    None
}

fn run_mode(bin: &PathBuf, ip: Ipv4Addr, mode: &str, samples_per_packet: f64) {
    let path = std::env::temp_dir().join(format!("ss51_xtest_{}_{mode}.wav", std::process::id()));
    wav(&path, STREAM_SECS);
    let child = Command::new(bin)
        .args(["host", "--mode", mode, "--name", "XTest"])
        .arg("--source")
        .arg(format!("wav:{}", path.display()))
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::null())
        .spawn()
        .expect("spawn soundshare-linux");
    let mut host = HostProc(child);
    let stdout = host.0.stdout.take().unwrap();
    let (tx, lines) = channel();
    std::thread::spawn(move || {
        for l in BufReader::new(stdout).lines().map_while(Result::ok) {
            if tx.send(l).is_err() {
                break;
            }
        }
    });
    let code = read_code(&lines).expect("pairing code on the host's stdout");

    let psink = Arc::new(RecordingSink::default());
    let peer = PeerEngine::new("XPeer", 0x3f, psink.clone()).unwrap();
    assert_eq!(peer.connect(&ip.to_string(), &code, 0), OK);
    assert!(
        wait_for(&psink, 8, |e| *e
            == Event::StateChanged {
                state: state::CONNECTED,
                error: OK
            }),
        "{mode}: connect"
    );
    assert_eq!(peer.request_role(0), OK);
    assert!(
        wait_for(&psink, 5, |e| matches!(
            e,
            Event::RoleChanged { role: 0, .. }
        )),
        "{mode}: role"
    );
    assert!(
        wait_for(&psink, 8, |e| *e
            == Event::StateChanged {
                state: state::STREAMING,
                error: OK
            }),
        "{mode}: streaming"
    );
    std::thread::sleep(Duration::from_secs(SETTLE_SECS));
    let mut tel = [0i64; 16];
    peer.telemetry(&mut tel);
    let pkts_a = tel[7];
    let window = Instant::now();
    while window.elapsed() < Duration::from_secs(MEASURE_SECS) {
        std::thread::sleep(Duration::from_millis(500));
        if std::env::var_os("SS51_XTEST_TRACE").is_some() {
            peer.telemetry(&mut tel);
            eprintln!(
                "  {mode} t={:.1} pkts {} buf {} ms θ {} µs ppm {:+.1} epoch {:?} rx {:?}",
                window.elapsed().as_secs_f64(),
                tel[7],
                tel[6],
                tel[3],
                tel[5] as f64 / 100.0,
                peer.epoch_debug(),
                peer.rx_stats()
                    .map(|r| (r.overflow, r.late, r.concealed_samples))
            );
        }
    }
    peer.telemetry(&mut tel);
    let secs = window.elapsed().as_secs_f64();
    let got = tel[7] - pkts_a;
    let expected = secs * 48_000.0 / samples_per_packet;
    eprintln!(
        "xtest {mode}: {got} packets in {secs:.2} s (expected {expected:.0}, {:.1}%), lost {} \
         late {} fec {} auth_fail {} buffer {} ms pll {:+.2} ppm locked {} clock {}; pll {:?}",
        100.0 * got as f64 / expected,
        tel[9],
        tel[10],
        tel[8],
        tel[11],
        tel[6],
        tel[5] as f64 / 100.0,
        tel[13],
        tel[12],
        peer.pll_status()
    );
    eprintln!("xtest {mode}: rx {:?}", peer.rx_stats());
    peer.disconnect();
    peer.shutdown();
    let status = host.stop();
    let _ = std::fs::remove_file(&path);
    assert_eq!(tel[0], i64::from(state::STREAMING), "{mode}: state");
    assert!(
        got as f64 >= 0.9 * expected,
        "{mode}: {got} < 90% of {expected:.0}"
    );
    assert_eq!(tel[9], 0, "{mode}: lost");
    assert_eq!(tel[10], 0, "{mode}: late");
    assert_eq!(tel[11], 0, "{mode}: auth_fail");
    assert_eq!(tel[13], 1, "{mode}: pll_locked");
    assert!(
        status.is_some_and(|s| s.success()),
        "{mode}: host exit {status:?}"
    );
    // Ports are released once the host has exited.
    let t0 = Instant::now();
    while !ports_free() && t0.elapsed() < Duration::from_secs(3) {
        std::thread::sleep(Duration::from_millis(100));
    }
    assert!(ports_free(), "{mode}: ports 5010-5013 still bound");
}

#[test]
fn linux_binary_host_to_jni_peer_all_modes() {
    let Some(bin) = binary() else {
        eprintln!("SKIP: soundshare-linux binary not built");
        return;
    };
    let Some(ip) = soundshare_jni::sys::local_private_ipv4s()
        .into_iter()
        .next()
    else {
        eprintln!("SKIP: no private IPv4 interface");
        return;
    };
    if !ports_free() {
        eprintln!("SKIP: ports 5010-5013 in use");
        return;
    }
    // A DAC running slow, so PLL seeding has a drift to cancel (u* = 0 − (−200) = +200 ppm).
    soundshare_jni::audio_out::set_null_sink_dac_drift_ppm(-200.0);
    for (mode, spp) in [
        ("pcm16", 480.0),
        ("pcm24", 240.0),
        ("flac16", 512.0),
        ("flac24", 512.0),
    ] {
        // SS51_XTEST_MODES=pcm24,flac16 narrows the run (diagnostics).
        if let Ok(only) = std::env::var("SS51_XTEST_MODES") {
            if !only.split(',').any(|m| m == mode) {
                continue;
            }
        }
        run_mode(&bin, ip, mode, spp);
    }
}
