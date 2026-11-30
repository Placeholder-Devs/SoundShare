//! SPEC §5.5 / §18: a handshake that stays idle is closed 5 s ± 0.5 s after accept, with
//! `AUTH_FAIL 0x06 TIMEOUT`. Its own test binary, so the timing is not skewed by the CPU-heavy
//! streaming tests.

mod common;

use std::io::Read;
use std::net::{SocketAddrV4, TcpStream};
use std::time::{Duration, Instant};

use common::*;
use soundshare_core::audio::Mode;
use soundshare_core::control::SessionConfig;
use soundshare_core::error::AuthFailReason;
use soundshare_core::handshake::{parse_auth_fail, FrameDecoder, MSG_AUTH_FAIL};

fn session(mode: Mode) -> SessionConfig {
    SessionConfig::new(mode, 150, false, false)
}

#[test]
fn idle_handshake_closed_at_5s() {
    let host = start_host(session(Mode::Pcm24));
    let mut s =
        TcpStream::connect(SocketAddrV4::new(LOCALHOST, host.handle().ports().ctrl)).unwrap();
    let t = Instant::now();
    s.set_read_timeout(Some(Duration::from_secs(10))).unwrap();
    let mut got = Vec::new();
    let mut buf = [0u8; 64];
    loop {
        match s.read(&mut buf) {
            Ok(0) | Err(_) => break,
            Ok(n) => got.extend_from_slice(&buf[..n]),
        }
    }
    let el = t.elapsed().as_secs_f64();
    eprintln!("idle handshake closed after {el:.3} s");
    // Lower bound, strict: the client starts timing at connect(), which completes before the
    // host's accept(), and the host never closes before accept + 5 s. A close measured earlier
    // than 5 s (minus clock granularity) would be a real security bug: fail hard.
    assert!(el >= 4.99, "closed too early: {el:.3} s");
    // Upper bound: 5 s + the 5 ms accept poll + a 1.5 s scheduling margin for loaded CI hosts
    // (the spec's ±0.5 s is about the host's own timer, which starts at accept()).
    assert!(el <= 6.5, "closed too late: {el:.3} s");
    let mut dec = FrameDecoder::new();
    dec.push(&got).unwrap();
    let body = dec.next_frame().unwrap().expect("AUTH_FAIL frame");
    assert_eq!(body[0], MSG_AUTH_FAIL);
    assert_eq!(parse_auth_fail(&body).unwrap(), AuthFailReason::Timeout);
}
