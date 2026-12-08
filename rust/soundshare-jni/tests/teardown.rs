//! Stop/teardown regression tests (the "Stop doesn't stop" report): host and peer stop must end
//! the session, threads and sockets within ~2 s, release the ports, and be idempotent, also
//! while connecting, discovering or streaming. Real sockets on ephemeral ports; skipped without a
//! private IPv4 address.

#![allow(clippy::unwrap_used, clippy::expect_used, clippy::panic)]

use std::net::{Ipv4Addr, SocketAddrV4, TcpListener, UdpSocket};
use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::audio::Mode;
use soundshare_core::error::code::*;
use soundshare_jni::events::{peer_event, state, Event, RecordingSink};
use soundshare_jni::host::HostConfig;
use soundshare_jni::host_io::HostEngine;
use soundshare_jni::peer::PeerEngine;
use soundshare_jni::Ports;

const STOP_BUDGET: Duration = Duration::from_millis(2_000);

fn wait_for(sink: &RecordingSink, skip: usize, secs: u64, f: impl Fn(&Event) -> bool) -> bool {
    let t0 = Instant::now();
    while t0.elapsed() < Duration::from_secs(secs) {
        if sink.snapshot().iter().skip(skip).any(&f) {
            return true;
        }
        std::thread::sleep(Duration::from_millis(10));
    }
    false
}

fn wav(path: &std::path::Path, secs: u32) {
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
    for i in 0..48_000 * secs {
        let v = ((f64::from(i) * 0.05).sin() * 6000.0) as i16;
        w.extend_from_slice(&v.to_le_bytes());
        w.extend_from_slice(&v.to_le_bytes());
    }
    std::fs::write(path, w).unwrap();
}

fn host() -> (HostEngine, Arc<RecordingSink>) {
    let sink = Arc::new(RecordingSink::default());
    let h = HostEngine::new(
        HostConfig {
            name: "Stop Host".into(),
            mode: Mode::Pcm16,
            bass_mgmt: false,
            upmix: false,
        },
        sink.clone(),
    )
    .unwrap();
    (h, sink)
}

fn code(sink: &RecordingSink) -> String {
    sink.snapshot()
        .iter()
        .rev()
        .find_map(|e| match e {
            Event::PairingCode(c) => Some(c.clone()),
            _ => None,
        })
        .unwrap()
}

fn ports_rebindable(p: Ports) -> bool {
    let any = Ipv4Addr::UNSPECIFIED;
    TcpListener::bind(SocketAddrV4::new(any, p.ctrl)).is_ok()
        && [p.audio, p.clock, p.discovery]
            .iter()
            .all(|&port| UdpSocket::bind(SocketAddrV4::new(any, port)).is_ok())
}

/// A streaming host with one connected FL speaker.
fn streaming_pair(
    ip: Ipv4Addr,
) -> (
    HostEngine,
    Arc<RecordingSink>,
    Ports,
    PeerEngine,
    Arc<RecordingSink>,
) {
    let (h, hs) = host();
    let ports = h.start_with_ports(0, Ports::EPHEMERAL).unwrap();
    let ps = Arc::new(RecordingSink::default());
    let p = PeerEngine::new("Stop Peer", 0x3f, ps.clone()).unwrap();
    assert_eq!(
        p.connect_with_ports(&ip.to_string(), &code(&hs), 0, ports),
        OK
    );
    assert!(wait_for(&ps, 0, 8, |e| *e
        == Event::StateChanged {
            state: state::CONNECTED,
            error: OK
        }));
    assert_eq!(p.request_role(0), OK);
    assert!(wait_for(&ps, 0, 3, |e| matches!(
        e,
        Event::RoleChanged { role: 0, .. }
    )));
    let path = std::env::temp_dir().join(format!(
        "ss51_stop_{}_{}.wav",
        std::process::id(),
        ports.ctrl
    ));
    wav(&path, 20);
    assert_eq!(
        h.core()
            .set_source_file(std::fs::File::open(&path).unwrap(), false),
        OK
    );
    let _ = std::fs::remove_file(&path);
    assert!(wait_for(&ps, 0, 5, |e| *e
        == Event::StateChanged {
            state: state::STREAMING,
            error: OK
        }));
    std::thread::sleep(Duration::from_millis(800));
    let mut tel = [0i64; 16];
    p.telemetry(&mut tel);
    assert!(tel[7] > 0, "audio flowing before the stop");
    (h, hs, ports, p, ps)
}

fn private_ip() -> Option<Ipv4Addr> {
    let ip = soundshare_jni::sys::local_private_ipv4s()
        .into_iter()
        .next();
    if ip.is_none() {
        eprintln!("SKIP: no private IPv4 interface");
    }
    ip
}

#[test]
fn host_stop_while_streaming_is_prompt_releases_ports_and_is_idempotent() {
    let Some(ip) = private_ip() else { return };
    let (h, hs, ports, p, ps) = streaming_pair(ip);
    let mark = ps.snapshot().len();
    let t0 = Instant::now();
    assert_eq!(h.stop(), OK);
    let took = t0.elapsed();
    eprintln!("host stop took {took:?}");
    assert!(took < STOP_BUDGET, "host stop took {took:?}");
    assert!(hs.snapshot().contains(&Event::StateChanged {
        state: state::IDLE,
        error: OK
    }));
    // The speaker hears BYE and returns to DISCONNECTED promptly.
    assert!(wait_for(&ps, mark, 2, |e| matches!(
        e,
        Event::StateChanged {
            state: state::DISCONNECTED,
            ..
        }
    )));
    // All four sockets are gone.
    assert!(ports_rebindable(ports), "ports still bound after stop");
    // Idempotent: a second stop is a fast no-op; hosting can start again afterwards.
    let t1 = Instant::now();
    assert_eq!(h.stop(), OK);
    assert!(t1.elapsed() < Duration::from_millis(200));
    let again = h.start_with_ports(0, Ports::EPHEMERAL).unwrap();
    assert_eq!(h.stop(), OK);
    assert!(ports_rebindable(again));
    p.shutdown();
}

#[test]
fn peer_stop_while_streaming_is_prompt_and_idempotent() {
    let Some(ip) = private_ip() else { return };
    let (h, hs, _ports, p, ps) = streaming_pair(ip);
    let hmark = hs.snapshot().len();
    let pmark = ps.snapshot().len();
    let t0 = Instant::now();
    p.shutdown();
    let took = t0.elapsed();
    eprintln!("peer stop took {took:?}");
    assert!(took < STOP_BUDGET, "peer stop took {took:?}");
    // The session ended cleanly (BYE): the host sees the speaker leave right away.
    assert!(wait_for(
        &hs,
        hmark,
        2,
        |e| matches!(e, Event::PeerEvent { event, .. } if *event == peer_event::LEFT)
    ));
    assert!(ps.snapshot()[pmark..].contains(&Event::StateChanged {
        state: state::DISCONNECTED,
        error: OK
    }));
    // No more audio is processed after the stop.
    let mut a = [0i64; 16];
    p.telemetry(&mut a);
    std::thread::sleep(Duration::from_millis(300));
    let mut b = [0i64; 16];
    p.telemetry(&mut b);
    assert_eq!(a[7], b[7]);
    // Idempotent.
    let t1 = Instant::now();
    p.shutdown();
    assert_eq!(p.disconnect(), OK);
    assert!(t1.elapsed() < Duration::from_millis(200));
    assert_eq!(h.stop(), OK);
}

#[test]
fn peer_stop_during_connect_and_discovery_is_prompt() {
    let Some(_ip) = private_ip() else { return };
    let ps = Arc::new(RecordingSink::default());
    let p = PeerEngine::new("Stop Peer", 0x3f, ps.clone()).unwrap();
    // A private address nobody answers: the TCP connect would hang for its 5 s timeout.
    let ports = Ports {
        ctrl: 5999,
        ..Ports::SPEC
    };
    assert_eq!(
        p.connect_with_ports("10.255.255.254", "123456", 0, ports),
        OK
    );
    std::thread::sleep(Duration::from_millis(200));
    let t0 = Instant::now();
    assert_eq!(p.disconnect(), OK);
    let took = t0.elapsed();
    eprintln!("stop during connect took {took:?}");
    assert!(
        took < Duration::from_millis(1_000),
        "stop during connect took {took:?}"
    );
    // The session thread itself ended (a clean user stop, not a later error).
    assert!(wait_for(&ps, 0, 1, |e| *e
        == Event::StateChanged {
            state: state::DISCONNECTED,
            error: OK
        }));
    // Discovery, then stop.
    assert_eq!(p.start_discovery(0, 10_000), OK);
    std::thread::sleep(Duration::from_millis(150));
    let t1 = Instant::now();
    p.shutdown();
    assert!(
        t1.elapsed() < Duration::from_millis(1_000),
        "stop during discovery"
    );
    // Connect works again after the stops (nothing left running).
    assert_eq!(
        p.connect_with_ports("10.255.255.254", "123456", 0, ports),
        OK
    );
    p.shutdown();
}
