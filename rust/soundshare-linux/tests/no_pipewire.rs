//! SPEC §15.3 / §18 "Build gates" (D19): a build without the `pipewire` feature exits with
//! status 2 and exactly `this build has no PipeWire support; rebuild with --features pipewire`
//! for `--source pipewire` or `--local-output`, before any socket is bound.
#![cfg(not(feature = "pipewire"))]

use std::process::Command;
use std::time::{Duration, Instant};

const MSG: &str = "this build has no PipeWire support; rebuild with --features pipewire";

fn run(args: &[&str]) -> (Option<i32>, String, String, Duration) {
    let t = Instant::now();
    let out = Command::new(env!("CARGO_BIN_EXE_soundshare-linux"))
        .args(args)
        .output()
        .expect("binary runs");
    (
        out.status.code(),
        String::from_utf8_lossy(&out.stdout).into_owned(),
        String::from_utf8_lossy(&out.stderr).into_owned(),
        t.elapsed(),
    )
}

fn assert_no_pipewire_exit(args: &[&str]) {
    let (code, stdout, stderr, el) = run(args);
    assert_eq!(code, Some(2), "exit status for {args:?}");
    assert_eq!(stderr, format!("{MSG}\n"), "exact message for {args:?}");
    // Nothing else happened: no TUI, no port binding (a bind failure would print "Port ...").
    assert!(stdout.is_empty(), "no TUI output: {stdout:?}");
    assert!(!stderr.contains("Port "));
    assert!(el < Duration::from_secs(5));
}

#[test]
fn source_pipewire_exits_2_with_exact_message() {
    assert_no_pipewire_exit(&["host"]); // --source defaults to pipewire
    assert_no_pipewire_exit(&["host", "--source", "pipewire"]);
}

#[test]
fn local_output_exits_2_with_exact_message() {
    assert_no_pipewire_exit(&["host", "--source", "stdin", "--local-output"]);
    assert_no_pipewire_exit(&["host", "--source", "wav:/nonexistent.wav", "--local-output"]);
}

#[test]
fn exits_before_any_socket_is_bound() {
    // Hold TCP 5010 ourselves when it is free: if the binary tried to bind, it would report
    // "Port 5010 is in use" (status 1) instead of the pre-flight status 2.
    let guard = std::net::TcpListener::bind("0.0.0.0:5010").ok();
    assert_no_pipewire_exit(&["host", "--source", "pipewire"]);
    drop(guard);
}
