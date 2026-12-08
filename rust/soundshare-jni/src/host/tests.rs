//! Host core tests, including JCF1-JCF3 (SPEC §16.8): a recording callback sink, mock peer
//! transports holding the peer side of each `SecureChannel`, simulated time, and PCM fed through
//! `HostCore::submit_pcm` (the function `nativeHostSubmitPcm` calls).

#![allow(
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic,
    clippy::indexing_slicing
)]

use super::*;
use crate::clock::SimClock;
use crate::events::RecordingSink;
use soundshare_core::audio::{AudioSubscribe, MSG_AUDIO_DATA, MSG_AUDIO_PARITY};
use soundshare_core::handshake::{DeviceKind, TrafficKeys};
use std::sync::atomic::{AtomicBool, Ordering};

#[derive(Debug, Clone)]
enum Rec {
    Ctrl(Vec<u8>),
    Udp(StreamId, Vec<u8>),
}

#[derive(Default)]
struct MockLink {
    log: Mutex<Vec<Rec>>,
    closed: AtomicBool,
}

impl PeerLink for MockLink {
    fn send_ctrl(&self, frame: &[u8]) -> bool {
        lock(&self.log).push(Rec::Ctrl(frame.to_vec()));
        !self.closed.load(Ordering::Acquire)
    }
    fn send_udp(&self, stream: StreamId, _to: SocketAddrV4, d: &[u8]) -> bool {
        lock(&self.log).push(Rec::Udp(stream, d.to_vec()));
        true
    }
    fn close(&self) {
        self.closed.store(true, Ordering::Release);
    }
}

#[derive(Debug, Clone, PartialEq)]
enum Seen {
    Ctrl(ControlMsg),
    Audio { msg_type: u8, epoch: u32 },
    Clock,
}

struct MockPeer {
    id: u8,
    ip: Ipv4Addr,
    link: Arc<MockLink>,
    chan: SecureChannel,
    seen: Vec<Seen>,
    consumed: usize,
}

impl MockPeer {
    fn send(&mut self, core: &HostCore, m: &ControlMsg) -> bool {
        let f = self
            .chan
            .seal_ctrl_frame(m.msg_type(), &m.encode().unwrap())
            .unwrap();
        core.on_ctrl_frame(self.id, &f[2..])
    }

    fn heartbeat(&mut self, core: &HostCore, now: u64) {
        let sub = AudioSubscribe {
            stream_epoch: 0,
            recv_buffer_ms: 250,
        };
        let d = self
            .chan
            .seal(StreamId::Audio, MSG_AUDIO_SUBSCRIBE, &sub.encode())
            .unwrap();
        core.on_audio_datagram(SocketAddrV4::new(self.ip, 40_000 + u16::from(self.id)), &d);
        assert!(self.send(core, &ControlMsg::Keepalive { mono_us: now }));
    }

    /// Decrypts everything received since the last call, in order.
    fn drain(&mut self) {
        let recs: Vec<Rec> = lock(&self.link.log).clone();
        for r in recs.iter().skip(self.consumed) {
            match r {
                Rec::Ctrl(f) => {
                    let o = self.chan.open(StreamId::Ctrl, &f[2..]).unwrap();
                    let m = ControlMsg::parse(Direction::HostToPeer, o.msg_type, &o.plaintext)
                        .unwrap()
                        .unwrap();
                    self.seen.push(Seen::Ctrl(m));
                }
                Rec::Udp(StreamId::Audio, d) => {
                    let o = self.chan.open(StreamId::Audio, d).unwrap();
                    let epoch = u32::from_be_bytes(o.plaintext[..4].try_into().unwrap());
                    self.seen.push(Seen::Audio {
                        msg_type: o.msg_type,
                        epoch,
                    });
                }
                Rec::Udp(_, _) => self.seen.push(Seen::Clock),
            }
        }
        self.consumed = recs.len();
    }
}

const T0_US: u64 = 1_000_000_000;

fn setup(n: u8, clock: Arc<SimClock>) -> (HostCore, Arc<RecordingSink>, Vec<MockPeer>) {
    let caps = vec![0x3fu16; usize::from(n)];
    setup_caps(&caps, clock)
}

/// Peers `i = 0..caps.len()` with CLIENT_HELLO caps `caps[i]`, each holding role `i`.
fn setup_caps(caps: &[u16], clock: Arc<SimClock>) -> (HostCore, Arc<RecordingSink>, Vec<MockPeer>) {
    let n = caps.len() as u8;
    let sink = Arc::new(RecordingSink::default());
    let core = HostCore::new(
        HostConfig {
            name: "Test Host".into(),
            mode: Mode::Pcm16,
            bass_mgmt: false,
            upmix: false,
        },
        sink.clone(),
        clock,
    )
    .unwrap();
    assert_eq!(core.begin_hosting(), OK);
    let sid = core.session_id().unwrap();
    let mut peers = Vec::new();
    for i in 0..n {
        let ip = Ipv4Addr::new(192, 168, 1, 30 + i);
        assert!(core.admit(ip));
        let id = core.reserve_peer_id().unwrap();
        let keys = TrafficKeys {
            k_h2p: [i + 1; 32],
            k_p2h: [i + 101; 32],
        };
        let est = Established {
            session_id: sid,
            peer_id: id,
            keys: keys.clone(),
            remote_caps: caps[usize::from(i)],
            remote_name: format!("Peer{i}"),
            peer_device_kind: Some(DeviceKind::Android),
        };
        let link = Arc::new(MockLink::default());
        assert_eq!(core.attach_peer(&est, ip, link.clone()), Ok(id));
        core.handshake_ended(ip);
        let chan = SecureChannel::new(Side::Peer, sid, id, &keys).unwrap();
        let mut p = MockPeer {
            id,
            ip,
            link,
            chan,
            seen: Vec::new(),
            consumed: 0,
        };
        assert!(p.send(&core, &ControlMsg::RoleRequest { role: i }));
        p.heartbeat(&core, T0_US);
        peers.push(p);
    }
    (core, sink, peers)
}

fn fault_callbacks(sink: &RecordingSink) -> usize {
    sink.snapshot()
        .iter()
        .filter(|e| {
            **e == Event::StateChanged {
                state: state::HOST_LISTENING,
                error: ERR_AUDIO_DEVICE,
            }
        })
        .count()
}

fn stream_stops(p: &MockPeer) -> Vec<(u32, u8)> {
    p.seen
        .iter()
        .filter_map(|s| match s {
            Seen::Ctrl(ControlMsg::StreamStop {
                stream_epoch,
                reason,
            }) => Some((*stream_epoch, *reason)),
            _ => None,
        })
        .collect()
}

/// Stereo capture at a true rate of 48 kHz·(1 + d·1e-6). Buffers of `frames` frames; host time
/// is the capture time of each buffer's end. Returns `Some(stop time)` if the fault fired.
struct CaptureSim {
    d_ppm: f64,
    frames: usize,
    next_frame: u64,
    last_beat: u64,
}

impl CaptureSim {
    fn new(d_ppm: f64, frames: usize) -> Self {
        Self {
            d_ppm,
            frames,
            next_frame: 0,
            last_beat: 0,
        }
    }

    fn rate(&self) -> f64 {
        48_000.0 * (1.0 + self.d_ppm * 1e-6)
    }

    fn time_of_frame_us(&self, f: u64) -> f64 {
        T0_US as f64 + f as f64 / self.rate() * 1e6
    }

    /// Submits one buffer; returns the submit result.
    fn step(&mut self, core: &HostCore, clock: &SimClock, peers: &mut [MockPeer]) -> i32 {
        let f0 = self.next_frame;
        let end_us = self.time_of_frame_us(f0 + self.frames as u64);
        clock.set_us(end_us.round() as u64);
        let now = clock.now_us();
        if now.saturating_sub(self.last_beat) >= 1_000_000 {
            self.last_beat = now;
            for p in peers.iter_mut() {
                p.heartbeat(core, now);
            }
        }
        core.tick();
        let mut pcm = Vec::with_capacity(self.frames * 2);
        for i in 0..self.frames as u64 {
            let ph = 2.0 * std::f64::consts::PI * 1000.0 * (f0 + i) as f64 / 48_000.0;
            let s = (ph.sin() * 0.5 * 32767.0) as i16;
            pcm.push(s);
            pcm.push(s);
        }
        let mono_ns = (self.time_of_frame_us(f0) * 1000.0).round() as i64;
        let r = core.submit_pcm(&pcm, self.frames, 2, mono_ns);
        self.next_frame += self.frames as u64;
        r
    }
}

/// Index (1-based count of blocks) at which a run of 100 consecutive `true` first completes.
fn first_run_of_100(log: &[bool]) -> Option<usize> {
    let mut run = 0;
    for (i, &f) in log.iter().enumerate() {
        run = if f { run + 1 } else { 0 };
        if run == 100 {
            return Some(i + 1);
        }
    }
    None
}

#[test]
fn jcf1_sustained_fault_stops_once_and_keeps_session() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    let mut sim = CaptureSim::new(1500.0, 4800);
    let mut stop_at: Option<(u64, usize, u32)> = None;
    while sim.next_frame < 30 * 48_000 {
        let epoch = core.current_epoch();
        let r = sim.step(&core, &clock, &mut peers);
        if stop_at.is_none() {
            assert_eq!(r, OK);
            if fault_callbacks(&sink) == 1 {
                stop_at = Some((clock.now_us(), core.fault_log().len(), epoch.unwrap()));
            }
        } else {
            // Every later submit returns ERR_INVALID_STATE until a new stream is started.
            assert_eq!(r, ERR_INVALID_STATE);
        }
    }
    let (stop_us, blocks_at_stop, epoch) = stop_at.expect("clock-fault stop never fired");
    assert_eq!(fault_callbacks(&sink), 1);
    let log = core.fault_log();
    assert_eq!(
        log.len(),
        blocks_at_stop,
        "no blocks checked after the stop"
    );
    assert_eq!(
        first_run_of_100(&log),
        Some(blocks_at_stop),
        "stop at the first completed run"
    );
    // Peers stay authenticated: keepalives keep flowing ≥ 5 s later.
    let end = stop_us + 6_000_000;
    let mut last_beat = 0;
    while clock.now_us() < end {
        clock.advance_us(100_000);
        let now = clock.now_us();
        if now - last_beat >= 1_000_000 {
            last_beat = now;
            for p in peers.iter_mut() {
                p.heartbeat(&core, now);
            }
        }
        core.tick();
    }
    for p in peers.iter_mut() {
        p.drain();
        assert!(core.has_peer(p.id));
        assert_eq!(
            stream_stops(p),
            vec![(epoch, stop_reason::ERROR)],
            "peer {}",
            p.id
        );
        let stop_idx = p
            .seen
            .iter()
            .position(|s| matches!(s, Seen::Ctrl(ControlMsg::StreamStop { .. })))
            .unwrap();
        let before = p.seen[..stop_idx]
            .iter()
            .filter(|s| {
                matches!(
                    s,
                    Seen::Audio {
                        msg_type: MSG_AUDIO_DATA,
                        ..
                    }
                )
            })
            .count();
        assert!(before > 100, "audio flowed before the stop ({before})");
        assert!(!p.seen[stop_idx..].iter().any(|s| matches!(
            s,
            Seen::Audio { msg_type: MSG_AUDIO_DATA | MSG_AUDIO_PARITY, epoch: e } if *e == epoch
        )));
        assert!(p.seen[stop_idx..].iter().any(|s| matches!(
            s,
            Seen::Ctrl(ControlMsg::Keepalive { mono_us }) if *mono_us >= stop_us + 5_000_000
        )));
    }
    // A new stream (re-arm via nativeHostStart) accepts capture again with a new epoch.
    assert_eq!(core.begin_hosting(), OK);
    assert_eq!(sim.step(&core, &clock, &mut peers), OK);
    assert_eq!(core.current_epoch(), Some(epoch + 1));
}

#[test]
fn jcf2_in_range_drift_never_stops() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    let mut sim = CaptureSim::new(200.0, 4800);
    while sim.next_frame < 120 * 48_000 {
        assert_eq!(sim.step(&core, &clock, &mut peers), OK);
    }
    assert_eq!(fault_callbacks(&sink), 0);
    assert!(core.fault_log().iter().all(|f| !f));
    assert!(core.fault_log().len() >= 1190);
    for p in peers.iter_mut() {
        p.drain();
        assert!(stream_stops(p).is_empty());
        assert!(p.seen.iter().any(|s| matches!(s, Seen::Audio { .. })));
    }
}

#[test]
fn jcf3_scripted_fault_sequence() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(1, clock.clone());
    let mut script = VecDeque::new();
    for _ in 0..20 {
        script.extend(std::iter::repeat(true).take(99));
        script.push_back(false);
    }
    script.extend(std::iter::repeat(true).take(100));
    core.set_fault_script(script);
    let mut sim = CaptureSim::new(0.0, 4800);
    let mut fired_at = None;
    while sim.next_frame < 215 * 48_000 {
        let r = sim.step(&core, &clock, &mut peers);
        if fired_at.is_none() {
            assert_eq!(r, OK);
            if fault_callbacks(&sink) == 1 {
                fired_at = Some(core.fault_log().len());
            }
        } else {
            assert_eq!(r, ERR_INVALID_STATE);
        }
    }
    assert_eq!(fired_at, Some(2100), "exactly at the end of the final 100");
    assert_eq!(fault_callbacks(&sink), 1);
    peers[0].drain();
    assert_eq!(stream_stops(&peers[0]).len(), 1);
}

#[test]
fn join_sequence_and_roles() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    peers[0].drain();
    let s = &peers[0].seen;
    assert!(matches!(s[0], Seen::Ctrl(ControlMsg::SessionConfig(_))));
    assert!(matches!(
        s[1],
        Seen::Ctrl(ControlMsg::RoleAssign {
            role: ROLE_NONE,
            ..
        })
    ));
    assert!(matches!(s[2], Seen::Ctrl(ControlMsg::Roster(_))));
    assert!(s
        .iter()
        .any(|x| matches!(x, Seen::Ctrl(ControlMsg::RoleAssign { role: 0, .. }))));
    // Peer 2 asking for FL (taken by peer 1) is denied.
    assert!(peers[1].send(&core, &ControlMsg::RoleRequest { role: 0 }));
    peers[1].drain();
    assert!(peers[1]
        .seen
        .iter()
        .any(|x| matches!(x, Seen::Ctrl(ControlMsg::RoleDenied { role: 0, reason: 1 }))));
    assert!(sink
        .snapshot()
        .iter()
        .any(|e| matches!(e, Event::PairingCode(c) if c.len() == 6)));
    // Kick → BYE 2, roster update, peer gone.
    assert_eq!(core.kick(peers[1].id), OK);
    assert!(!core.has_peer(peers[1].id));
    peers[1].drain();
    assert!(peers[1]
        .seen
        .iter()
        .any(|x| matches!(x, Seen::Ctrl(ControlMsg::Bye { reason: 2 }))));
}

#[test]
fn clock_responder_and_discovery() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, _sink, mut peers) = setup(1, clock.clone());
    let p = &mut peers[0];
    let req = soundshare_core::clock::ClockReq { t1_us: 42 };
    let d = p
        .chan
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    core.on_clock_datagram(SocketAddrV4::new(p.ip, 50_000), &d, T0_US + 5);
    let recs = lock(&p.link.log).clone();
    let Some(Rec::Udp(StreamId::Clock, resp)) = recs.last().cloned() else {
        panic!("no clock response");
    };
    let o = p.chan.open(StreamId::Clock, &resp).unwrap();
    let r = soundshare_core::clock::ClockResp::parse(&o.plaintext).unwrap();
    assert_eq!((r.t1_us, r.t2_us), (42, T0_US + 5));
    // A datagram from a different IP than the peer's TCP connection is dropped.
    let d2 = p
        .chan
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    let n = lock(&p.link.log).len();
    core.on_clock_datagram(
        SocketAddrV4::new(Ipv4Addr::new(192, 168, 1, 99), 50_000),
        &d2,
        T0_US,
    );
    assert_eq!(lock(&p.link.log).len(), n);
    // Discovery: TV10 request shapes.
    let local = Ipv4Addr::new(192, 168, 1, 20);
    let src = Ipv4Addr::new(192, 168, 1, 77);
    let reply = core
        .discovery_reply(src, b"SS_SURROUND_DISCOVER:1", local)
        .unwrap();
    assert!(reply.starts_with("SS_SURROUND_HOST:1:192.168.1.20:"));
    assert!(reply.ends_with(":1:Test Host"));
    assert!(core
        .discovery_reply(src, b"SS_SURROUND_DISCOVER:0", local)
        .is_none());
    assert!(core
        .discovery_reply(Ipv4Addr::new(8, 8, 8, 8), b"SS_SURROUND_DISCOVER", local)
        .is_none());
}

#[test]
fn submit_pcm_argument_checks() {
    let clock = Arc::new(SimClock::new(T0_US));
    let sink = Arc::new(RecordingSink::default());
    let core = HostCore::new(
        HostConfig {
            name: "H".into(),
            mode: Mode::Pcm24,
            bass_mgmt: true,
            upmix: false,
        },
        sink,
        clock,
    )
    .unwrap();
    let pcm = vec![0i16; 4801 * 6];
    assert_eq!(
        core.submit_pcm(&pcm, 480, 2, 0),
        ERR_INVALID_STATE,
        "not hosting"
    );
    assert_eq!(core.begin_hosting(), OK);
    assert_eq!(core.submit_pcm(&pcm, 4801, 2, 0), ERR_INVALID_ARG);
    assert_eq!(core.submit_pcm(&pcm, 0, 2, 0), ERR_INVALID_ARG);
    assert_eq!(core.submit_pcm(&pcm, 480, 3, 0), ERR_INVALID_ARG);
    assert_eq!(core.submit_pcm(&pcm[..10], 480, 2, 0), ERR_INVALID_ARG);
    assert_eq!(core.submit_pcm(&pcm, 480, 6, 0), OK);
    assert_eq!(
        core.submit_pcm(&pcm, 480, 2, 0),
        ERR_INVALID_ARG,
        "channel change"
    );
}

/// A 2-second 48 kHz stereo 16-bit WAV played as a file source: paced by the clock, ends with
/// STREAM_STOP reason 1.
#[test]
fn file_source_paced_and_ends() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    let path = std::env::temp_dir().join(format!("ss51_jni_test_{}.wav", std::process::id()));
    {
        let frames = 96_000u32;
        let mut w = Vec::new();
        let data_len = frames * 4;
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
            let s = ((i as f64 * 0.05).sin() * 8000.0) as i16;
            w.extend_from_slice(&s.to_le_bytes());
            w.extend_from_slice(&s.to_le_bytes());
        }
        std::fs::write(&path, w).unwrap();
    }
    let f = std::fs::File::open(&path).unwrap();
    assert_eq!(core.set_source_file(f, false), OK);
    let _ = std::fs::remove_file(&path);
    let epoch = core.current_epoch().unwrap();
    // 1 s of host time: about 1 s + lead of audio has been packetized, not the whole file.
    for _ in 0..100 {
        clock.advance_us(10_000);
        core.tick();
    }
    peers[0].drain();
    let data = peers[0]
        .seen
        .iter()
        .filter(|s| {
            matches!(
                s,
                Seen::Audio {
                    msg_type: MSG_AUDIO_DATA,
                    ..
                }
            )
        })
        .count();
    // 48 000 · (1 s + 10 ms) / 480 ≈ 101 packets (+ the initial lead).
    assert!((95..=110).contains(&data), "{data}");
    for k in 0..400u64 {
        clock.advance_us(10_000);
        if k % 100 == 0 {
            let now = clock.now_us();
            for p in peers.iter_mut() {
                p.heartbeat(&core, now);
            }
        }
        core.tick();
    }
    for p in peers.iter_mut() {
        p.drain();
        assert_eq!(stream_stops(p), vec![(epoch, stop_reason::SOURCE_ENDED)]);
    }
    assert!(sink.snapshot().contains(&Event::StateChanged {
        state: state::HOST_LISTENING,
        error: OK
    }));
}

/// Pause holds the file position on digital silence (same epoch, no STREAM_STOP), resume
/// continues it, and the WAV's declared length is reported.
#[test]
fn file_source_pause_resume_and_position() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, _sink, mut peers) = setup(1, clock.clone());
    assert_eq!(core.set_paused(true), ERR_INVALID_STATE, "no file yet");
    assert_eq!(core.playback(), None);
    let path = std::env::temp_dir().join(format!("ss51_pause_test_{}.wav", std::process::id()));
    {
        let frames = 48_000u32 * 3; // 3 s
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
        w.resize(w.len() + data_len as usize, 0x11);
        std::fs::write(&path, w).unwrap();
    }
    assert_eq!(
        core.set_source_file(std::fs::File::open(&path).unwrap(), false),
        OK
    );
    let _ = std::fs::remove_file(&path);
    let epoch = core.current_epoch().unwrap();
    let tick = |n: u64| {
        for _ in 0..n {
            clock.advance_us(10_000);
            core.tick();
        }
    };
    tick(50); // 0.5 s
    let (paused, pos1, dur) = core.playback().unwrap();
    assert!(!paused);
    assert_eq!(dur, 3_000, "declared length");
    assert!((400..=900).contains(&pos1), "{pos1}");

    assert_eq!(core.set_paused(true), OK);
    tick(100); // 1 s paused
    let (paused, pos2, _) = core.playback().unwrap();
    assert!(paused);
    assert_eq!(pos2, pos1, "position holds while paused");
    assert_eq!(core.current_epoch(), Some(epoch), "same epoch while paused");

    assert_eq!(core.set_paused(false), OK);
    tick(50);
    let (paused, pos3, _) = core.playback().unwrap();
    assert!(!paused);
    assert!(pos3 >= pos2 + 400, "resumed: {pos2} -> {pos3}");
    peers[0].drain();
    assert!(stream_stops(&peers[0]).is_empty(), "pausing never stops the stream");
}

// ------------------------------------------------------------------ Phase 3 calibration (§13, §16.9)

use soundshare_core::audio::{flags, pts_for, AudioData};
use soundshare_core::calib::chirp_int;
use soundshare_core::control::CalReportEntry;

/// Advances simulated time in 10 ms ticks with heartbeats, for `secs` seconds.
fn run_for(core: &HostCore, clock: &SimClock, peers: &mut [MockPeer], secs: f64) {
    let steps = (secs * 100.0).round() as u64;
    for k in 0..steps {
        clock.advance_us(10_000);
        if k % 100 == 0 {
            let now = clock.now_us();
            for p in peers.iter_mut() {
                p.heartbeat(core, now);
            }
        }
        core.tick();
    }
}

/// Starts a silent 48 kHz stereo 16-bit file of `secs` seconds (the calibration carrier).
fn play_silence(core: &HostCore, secs: u32) {
    let path = std::env::temp_dir().join(format!(
        "ss51_cal_unit_{}_{}.wav",
        std::process::id(),
        core as *const HostCore as usize
    ));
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
    w.resize(44 + data_len as usize, 0);
    std::fs::write(&path, w).unwrap();
    assert_eq!(
        core.set_source_file(std::fs::File::open(&path).unwrap(), false),
        OK
    );
    let _ = std::fs::remove_file(&path);
}

/// `(cal_id, capture_start_pts_us, capture_ms, slots)` of a CAL_ARM.
type ArmSeen = (u32, u64, u16, Vec<(u8, u64)>);

fn cal_arm(p: &MockPeer) -> Option<ArmSeen> {
    p.seen.iter().find_map(|s| match s {
        Seen::Ctrl(ControlMsg::CalArm {
            cal_id,
            capture_start_pts_us,
            capture_ms,
            slots,
        }) => Some((*cal_id, *capture_start_pts_us, *capture_ms, slots.clone())),
        _ => None,
    })
}

fn stream_start(p: &MockPeer) -> (u32, u64) {
    p.seen
        .iter()
        .rev()
        .find_map(|s| match s {
            Seen::Ctrl(ControlMsg::StreamStart {
                stream_epoch,
                start_pts_us,
                ..
            }) => Some((*stream_epoch, *start_pts_us)),
            _ => None,
        })
        .unwrap()
}

/// `(epoch, stream_pos, flags, samples)` of one AUDIO_DATA packet.
type Pkt = (u32, u64, u8, Vec<i32>);

fn audio_packets(p: &MockPeer) -> Vec<Pkt> {
    let recs: Vec<Rec> = lock(&p.link.log).clone();
    let mut chan = SecureChannel::new(
        Side::Peer,
        p.chan.session_id(),
        p.id,
        &TrafficKeys {
            k_h2p: [p.id; 32],
            k_p2h: [p.id + 100; 32],
        },
    )
    .unwrap();
    let mut out = Vec::new();
    for r in recs {
        if let Rec::Udp(StreamId::Audio, d) = r {
            let o = chan.open(StreamId::Audio, &d).unwrap();
            if o.msg_type == MSG_AUDIO_DATA {
                let a = AudioData::parse(&o.plaintext).unwrap();
                let mut v = Vec::new();
                soundshare_core::pcm::unpack_s16be(&a.payload, &mut v).unwrap();
                out.push((a.epoch, a.stream_pos, a.flags, v));
            }
        }
    }
    out
}

fn aborts(p: &mut MockPeer) -> Vec<(u32, u8)> {
    p.drain();
    p.seen
        .iter()
        .filter_map(|s| match s {
            Seen::Ctrl(ControlMsg::CalAbort { cal_id, reason }) => Some((*cal_id, *reason)),
            _ => None,
        })
        .collect()
}

fn results(p: &mut MockPeer) -> Vec<(u32, i32, u8)> {
    p.drain();
    p.seen
        .iter()
        .filter_map(|s| match s {
            Seen::Ctrl(ControlMsg::CalResult {
                cal_id,
                role_offset_us,
                status,
            }) => Some((*cal_id, *role_offset_us, *status)),
            _ => None,
        })
        .collect()
}

fn host_abort_status(sink: &RecordingSink) -> Vec<i32> {
    sink.snapshot()
        .iter()
        .filter_map(|e| match e {
            Event::CalibrationResult { status, .. } if *status >= CAL_STATUS_ABORT_BASE => {
                Some(*status)
            }
            _ => None,
        })
        .collect()
}

fn ok_entry(role: u8, arrival: u64) -> CalReportEntry {
    CalReportEntry {
        role,
        arrival_host_us: arrival,
        snr_db_x10: 300,
        status: 0,
    }
}

#[test]
fn h1_capture_start_rounding() {
    // capture_start = now + 1.5 s rounded up to start_pts + k·125 µs.
    for (now, start) in [
        (1_000_000u64, 900_000u64),
        (1_000_037, 900_000),
        (5_000_124, 1_000_001),
    ] {
        let s = aligned_schedule(now, start, 3).unwrap();
        let base = now + 1_500_000;
        assert!(s.capture_start_pts_us >= base && s.capture_start_pts_us < base + 125);
        assert_eq!((s.capture_start_pts_us - start) % 125, 0);
        for c in &s.chirp_pts_us {
            assert_eq!((c - start) % 125, 0);
        }
    }
    // Already aligned: unchanged.
    assert_eq!(
        aligned_schedule(1_000_000, 1_000, 1)
            .unwrap()
            .capture_start_pts_us,
        2_500_000
    );
}

#[test]
fn h1_chirp_and_silence_bit_exact_on_exact_samples() {
    let clock = Arc::new(SimClock::new(T0_US + 37)); // deliberately off the 125 µs grid
    let (core, sink, mut peers) = setup(2, clock.clone());
    play_silence(&core, 20);
    run_for(&core, &clock, &mut peers, 0.33);
    assert_eq!(core.start_calibration(peers[0].id), OK);
    assert!(core.calibration_active());
    run_for(&core, &clock, &mut peers, 4.5);
    peers[0].drain();
    peers[1].drain();
    let (cal_id, start, capture_ms, slots) = cal_arm(&peers[0]).expect("CAL_ARM to the calibrator");
    assert!(cal_arm(&peers[1]).is_none(), "only the calibrator is armed");
    assert_eq!(capture_ms, 1500);
    assert_eq!(slots.iter().map(|s| s.0).collect::<Vec<_>>(), vec![0, 1]);
    let (epoch, start_pts) = stream_start(&peers[0]);
    assert_eq!((start - start_pts) % 125, 0, "H1");
    let chirp = chirp_int(16);
    let (win_lo, win_hi) = (start - 200_000, start + u64::from(capture_ms) * 1000);
    for (i, p) in peers.iter().enumerate() {
        let chirp_pts = slots[i].1;
        assert_eq!(chirp_pts, start + 500_000 * (i as u64 + 1));
        // The chirp's first sample has exactly pts = chirp_pts (on an exact sample).
        let c0 = (chirp_pts - start_pts) * 48 / 1000;
        assert_eq!(pts_for(start_pts, c0).unwrap(), chirp_pts);
        assert_eq!((chirp_pts - start_pts) * 48 % 1000, 0);
        let (mut checked, mut flagged) = (0u64, 0);
        for (ep, pos, fl, samples) in audio_packets(p) {
            assert_eq!(ep, epoch);
            let n = samples.len() as u64;
            let first_pts = pts_for(start_pts, pos).unwrap();
            let last_pts = pts_for(start_pts, pos + n - 1).unwrap();
            let overlaps = last_pts >= win_lo && first_pts < win_hi;
            assert_eq!(fl & flags::CAL_SIGNAL != 0, overlaps, "role {i} pos {pos}");
            flagged += usize::from(overlaps);
            for (j, &v) in samples.iter().enumerate() {
                let q = pos + j as u64;
                let pts = pts_for(start_pts, q).unwrap();
                if (win_lo..win_hi).contains(&pts) {
                    let expect = if q >= c0 && q - c0 < 4800 {
                        chirp[(q - c0) as usize]
                    } else {
                        0
                    };
                    assert_eq!(v, expect, "role {i} pos {q}");
                    checked += 1;
                } else {
                    assert_eq!(v, 0, "silent program outside the window");
                }
            }
        }
        assert_eq!(checked, 1_700_000 * 48 / 1000, "role {i}: the whole window");
        assert!(flagged >= 170);
    }
    assert!(sink.snapshot().iter().any(|e| matches!(e,
        Event::CalibrationArm { cal_id: c, capture_start_mono_ns, .. }
            if *c == cal_id as i32 && *capture_start_mono_ns == start as i64 * 1000)));
}

#[test]
fn h2_each_refusal_reason() {
    let clock = Arc::new(SimClock::new(T0_US));
    // Peer 3 lacks MIC_CALIBRATOR.
    let (core, _sink, mut peers) = setup_caps(&[0x3f, 0x3f, 0x2f], clock.clone());
    // 1: no stream running.
    assert_eq!(core.start_calibration(peers[0].id), ERR_INVALID_STATE);
    assert!(peers[0].send(&core, &ControlMsg::CalRequest));
    assert_eq!(aborts(&mut peers[0]), vec![(0, abort_reason::BUSY)]);
    play_silence(&core, 30);
    // 3: the requesting / target peer lacks MIC_CALIBRATOR.
    assert!(peers[2].send(&core, &ControlMsg::CalRequest));
    assert_eq!(aborts(&mut peers[2]), vec![(0, abort_reason::MIC_ERROR)]);
    assert_eq!(core.start_calibration(peers[2].id), ERR_UNSUPPORTED);
    assert_eq!(core.start_calibration(99), ERR_INVALID_ARG);
    // 1: busy.
    assert_eq!(core.start_calibration(peers[0].id), OK);
    assert_eq!(core.start_calibration(peers[1].id), ERR_INVALID_STATE);
    assert!(peers[1].send(&core, &ControlMsg::CalRequest));
    assert_eq!(aborts(&mut peers[1]), vec![(0, abort_reason::BUSY)]);
    // 1: no assigned roles (a host whose only peer stays in standby).
    let core2 = HostCore::new(
        HostConfig {
            name: "H".into(),
            mode: Mode::Pcm16,
            bass_mgmt: false,
            upmix: false,
        },
        Arc::new(RecordingSink::default()),
        clock.clone(),
    )
    .unwrap();
    assert_eq!(core2.begin_hosting(), OK);
    let ip = Ipv4Addr::new(192, 168, 1, 77);
    assert!(core2.admit(ip));
    let id = core2.reserve_peer_id().unwrap();
    let keys = TrafficKeys {
        k_h2p: [9; 32],
        k_p2h: [10; 32],
    };
    let est = Established {
        session_id: core2.session_id().unwrap(),
        peer_id: id,
        keys: keys.clone(),
        remote_caps: 0x3f,
        remote_name: "Standby".into(),
        peer_device_kind: Some(DeviceKind::Android),
    };
    let link = Arc::new(MockLink::default());
    assert_eq!(core2.attach_peer(&est, ip, link.clone()), Ok(id));
    play_silence(&core2, 5);
    let mut sp = MockPeer {
        id,
        ip,
        link,
        chan: SecureChannel::new(Side::Peer, core2.session_id().unwrap(), id, &keys).unwrap(),
        seen: Vec::new(),
        consumed: 0,
    };
    assert!(sp.send(&core2, &ControlMsg::CalRequest));
    assert_eq!(aborts(&mut sp), vec![(0, abort_reason::BUSY)]);
    assert_eq!(core2.start_calibration(id), ERR_INVALID_STATE);
}

#[test]
fn h2_mid_calibration_aborts_reason_4_and_2() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(3, clock.clone());
    play_silence(&core, 40);
    // A slot peer leaves → 4 to the calibrator.
    assert_eq!(core.start_calibration(peers[0].id), OK);
    run_for(&core, &clock, &mut peers, 0.2);
    let cal1 = {
        peers[0].drain();
        cal_arm(&peers[0]).unwrap().0
    };
    core.peer_disconnected(peers[2].id);
    assert_eq!(aborts(&mut peers[0]), vec![(cal1, abort_reason::USER)]);
    // Roles change → 4.
    assert_eq!(core.start_calibration(peers[0].id), OK);
    let cal2 = cal1 + 1;
    assert!(peers[1].send(&core, &ControlMsg::RoleRequest { role: 4 }));
    assert_eq!(
        aborts(&mut peers[0]).last(),
        Some(&(cal2, abort_reason::USER))
    );
    // The report deadline passes → 2.
    assert_eq!(core.start_calibration(peers[0].id), OK);
    let cal3 = cal2 + 1;
    run_for(&core, &clock, &mut peers[..2], 7.9);
    assert!(core.calibration_active());
    run_for(&core, &clock, &mut peers[..2], 0.2);
    assert!(!core.calibration_active());
    assert_eq!(
        aborts(&mut peers[0]).last(),
        Some(&(cal3, abort_reason::TIMEOUT))
    );
    // The stream stops before the capture ended → 4.
    assert_eq!(core.start_calibration(peers[0].id), OK);
    let cal4 = cal3 + 1;
    assert_eq!(core.stop_stream(), OK);
    assert_eq!(
        aborts(&mut peers[0]).last(),
        Some(&(cal4, abort_reason::USER))
    );
    assert_eq!(
        host_abort_status(&sink),
        vec![20, 20, 18, 20].into_iter().collect::<Vec<i32>>()
    );
    // No offsets changed by any abort.
    assert!(core.role_offsets().iter().all(|o| o.2 == 0));
}

#[test]
fn h3_calibrator_disconnect_sends_nothing() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    play_silence(&core, 20);
    assert_eq!(core.start_calibration(peers[0].id), OK);
    run_for(&core, &clock, &mut peers, 0.2);
    peers[0].drain();
    let before = lock(&peers[0].link.log).len();
    core.peer_disconnected(peers[0].id);
    assert!(!core.calibration_active());
    let after: Vec<Rec> = lock(&peers[0].link.log)[before..].to_vec();
    assert!(
        after.iter().all(|r| !matches!(r, Rec::Ctrl(_))),
        "nothing sent to the calibrator"
    );
    assert!(aborts(&mut peers[1]).is_empty() && results(&mut peers[1]).is_empty());
    assert_eq!(host_abort_status(&sink), vec![CAL_STATUS_ABORT_BASE + 4]);
    // A CAL_ABORT from a calibrator ends it with no reply (only the ROSTER state update).
    assert_eq!(core.start_calibration(peers[1].id), OK);
    peers[1].drain();
    let id = cal_arm(&peers[1]).unwrap().0;
    let seen_before = peers[1].seen.len();
    assert!(peers[1].send(
        &core,
        &ControlMsg::CalAbort {
            cal_id: id,
            reason: 3
        }
    ));
    assert!(!core.calibration_active());
    peers[1].drain();
    assert!(!peers[1].seen[seen_before..].iter().any(|s| matches!(
        s,
        Seen::Ctrl(
            ControlMsg::CalAbort { .. } | ControlMsg::CalResult { .. } | ControlMsg::CalArm { .. }
        )
    )));
    assert!(
        core.role_offsets().iter().all(|o| o.2 == 0),
        "no offsets changed"
    );
}

#[test]
fn h3_stream_stop_after_capture_end_does_not_abort_and_h5_early_report() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(3, clock.clone());
    play_silence(&core, 30);
    run_for(&core, &clock, &mut peers, 0.25);
    assert!(peers[1].send(&core, &ControlMsg::CalRequest));
    run_for(&core, &clock, &mut peers, 0.1);
    peers[1].drain();
    let (cal_id, start, capture_ms, slots) = cal_arm(&peers[1]).expect("CAL_ARM to the requester");
    // Past the capture end, the stream stops: the calibration survives (H3).
    let end = start + u64::from(capture_ms) * 1000;
    while clock.now_us() < end {
        run_for(&core, &clock, &mut peers, 0.1);
    }
    assert_eq!(core.stop_stream(), OK);
    assert!(core.calibration_active());
    assert!(aborts(&mut peers[1]).is_empty());
    // H5: a report from another peer, or with another cal_id, is ignored (no reply).
    let report = |id| ControlMsg::CalReport {
        cal_id: id,
        entries: vec![
            ok_entry(0, slots[0].1 + 1000),
            ok_entry(1, slots[1].1 + 3000),
            CalReportEntry {
                role: 2,
                arrival_host_us: 0,
                snr_db_x10: 90,
                status: 1,
            },
        ],
    };
    assert!(peers[0].send(&core, &report(cal_id)));
    assert!(peers[1].send(&core, &report(cal_id + 7)));
    assert!(core.calibration_active());
    assert!(results(&mut peers[0]).is_empty());
    // The calibrator's report is accepted (well before the deadline).
    assert!(peers[1].send(&core, &report(cal_id)));
    assert!(!core.calibration_active());
    let got: Vec<Vec<(u32, i32, u8)>> = peers.iter_mut().map(results).collect();
    assert_eq!(
        got,
        vec![
            vec![(cal_id, 2000, 0)],
            vec![(cal_id, 0, 0)],
            vec![(cal_id, 0, 1)]
        ]
    );
    // H4: stored per peer and carried by later ROLE_ASSIGNs, even after a role change.
    assert!(core.role_offsets().contains(&(peers[0].id, 0, 2000)));
    assert!(peers[0].send(&core, &ControlMsg::RoleRequest { role: 5 }));
    peers[0].drain();
    assert!(matches!(
        peers[0].seen.last(),
        Some(Seen::Ctrl(ControlMsg::Roster(_)))
    ));
    assert!(peers[0].seen.iter().any(|s| matches!(
        s,
        Seen::Ctrl(ControlMsg::RoleAssign {
            role: 5,
            role_offset_us: 2000
        })
    )));
    let ev: Vec<(i32, i32)> = sink
        .snapshot()
        .iter()
        .filter_map(|e| match e {
            Event::CalibrationResult {
                cal_id: c,
                role_offset_us,
                status,
            } if *c == cal_id as i32 => Some((*role_offset_us, *status)),
            _ => None,
        })
        .collect();
    assert_eq!(
        ev,
        vec![(2000, 0), (0, 0), (0, 1)],
        "host UI: one result per slot in order"
    );
}

#[test]
fn file_ending_mid_calibration_keeps_the_epoch_until_done() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, _sink, mut peers) = setup(1, clock.clone());
    play_silence(&core, 1);
    run_for(&core, &clock, &mut peers, 0.2);
    assert_eq!(core.start_calibration(peers[0].id), OK);
    let epoch = core.current_epoch();
    run_for(&core, &clock, &mut peers, 3.0);
    // The 1 s file ended, but the calibration epoch continues (silence).
    assert_eq!(core.current_epoch(), epoch);
    assert!(core.calibration_active());
    peers[0].drain();
    let (cal_id, _, _, slots) = cal_arm(&peers[0]).unwrap();
    assert!(peers[0].send(
        &core,
        &ControlMsg::CalReport {
            cal_id,
            entries: vec![ok_entry(0, slots[0].1 + 500)]
        }
    ));
    run_for(&core, &clock, &mut peers, 0.1);
    assert_eq!(core.current_epoch(), None, "then the epoch ends");
}

// ------------------------------------------------------------------ file source errors / stop (bug reports)

fn temp_file(tag: &str, bytes: &[u8]) -> std::fs::File {
    let path = std::env::temp_dir().join(format!("ss51_src_{}_{tag}", std::process::id()));
    std::fs::write(&path, bytes).unwrap();
    let f = std::fs::File::open(&path).unwrap();
    let _ = std::fs::remove_file(&path);
    f
}

#[test]
fn lossy_or_unknown_files_are_refused_with_a_code_and_no_stream() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, _peers) = setup(1, clock);
    // An MP3 (ID3v2 header + MPEG frame sync), an AAC/M4A ("ftyp" box), an Ogg page, an empty
    // file and random bytes: none is a lossless container core accepts.
    let mut mp3 = b"ID3\x04\x00\x00\x00\x00\x00\x00".to_vec();
    mp3.extend(
        std::iter::repeat([0xFFu8, 0xFB, 0x90, 0x64])
            .take(500)
            .flatten(),
    );
    let mut m4a = vec![0, 0, 0, 0x20];
    m4a.extend_from_slice(b"ftypM4A \x00\x00\x00\x00M4A mp42isom");
    m4a.resize(4096, 0);
    let mut ogg = b"OggS\x00\x02".to_vec();
    ogg.resize(4096, 0);
    let noise: Vec<u8> = (0..4096u32)
        .map(|i| (i.wrapping_mul(2654435761) >> 13) as u8)
        .collect();
    for (tag, bytes) in [
        ("mp3", mp3),
        ("m4a", m4a),
        ("ogg", ogg),
        ("empty", Vec::new()),
        ("noise", noise),
    ] {
        let rc = core.set_source_file(temp_file(tag, &bytes), false);
        assert!(
            rc == ERR_UNSUPPORTED || rc == ERR_DECODE || rc == ERR_IO,
            "{tag}: {rc}"
        );
        assert_eq!(core.current_epoch(), None, "{tag}: no stream started");
    }
    assert!(!sink.snapshot().iter().any(|e| matches!(e,
        Event::StateChanged { state: s, .. } if *s == state::HOST_STREAMING)));
}

#[test]
fn a_file_streams_without_any_speaker() {
    let clock = Arc::new(SimClock::new(T0_US));
    let sink = Arc::new(RecordingSink::default());
    let core = HostCore::new(
        HostConfig {
            name: "H".into(),
            mode: Mode::Flac16,
            bass_mgmt: true,
            upmix: true,
        },
        sink.clone(),
        clock.clone(),
    )
    .unwrap();
    assert_eq!(core.begin_hosting(), OK);
    play_silence(&core, 2);
    assert!(core.current_epoch().is_some());
    assert!(sink.snapshot().contains(&Event::StateChanged {
        state: state::HOST_STREAMING,
        error: OK
    }));
    for _ in 0..300 {
        clock.advance_us(10_000);
        core.tick();
    }
    assert_eq!(core.current_epoch(), None, "the file ended");
    assert!(sink.snapshot().contains(&Event::StateChanged {
        state: state::HOST_LISTENING,
        error: OK
    }));
}

#[test]
fn stop_hosting_during_a_calibration_aborts_then_says_bye() {
    let clock = Arc::new(SimClock::new(T0_US));
    let (core, sink, mut peers) = setup(2, clock.clone());
    play_silence(&core, 20);
    assert_eq!(core.start_calibration(peers[0].id), OK);
    run_for(&core, &clock, &mut peers, 0.2);
    core.end_hosting();
    assert!(!core.calibration_active());
    assert!(!core.is_hosting());
    peers[0].drain();
    let tail: Vec<&Seen> = peers[0].seen.iter().rev().take(3).collect();
    assert!(tail
        .iter()
        .any(|s| matches!(s, Seen::Ctrl(ControlMsg::Bye { reason: 1 }))));
    assert!(peers[0].seen.iter().any(|s| matches!(s,
        Seen::Ctrl(ControlMsg::CalAbort { reason, .. }) if *reason == abort_reason::USER)));
    assert!(sink.snapshot().contains(&Event::StateChanged {
        state: state::IDLE,
        error: OK
    }));
    // Idempotent.
    core.end_hosting();
}

#[test]
fn standby_speaker_gets_no_audio_until_it_requests_a_role() {
    // The reported "speakers connect but never play": without a ROLE_REQUEST a peer stays in
    // standby (SPEC §8) and the host sends it nothing; a role request mid-stream starts delivery
    // at once, in the running epoch.
    let clock = Arc::new(SimClock::new(T0_US));
    let sink = Arc::new(RecordingSink::default());
    let core = HostCore::new(
        HostConfig {
            name: "H".into(),
            mode: Mode::Pcm16,
            bass_mgmt: false,
            upmix: false,
        },
        sink,
        clock.clone(),
    )
    .unwrap();
    assert_eq!(core.begin_hosting(), OK);
    let ip = Ipv4Addr::new(192, 168, 1, 40);
    assert!(core.admit(ip));
    let id = core.reserve_peer_id().unwrap();
    let keys = TrafficKeys {
        k_h2p: [id; 32],
        k_p2h: [id + 100; 32],
    };
    let est = Established {
        session_id: core.session_id().unwrap(),
        peer_id: id,
        keys: keys.clone(),
        remote_caps: 0x3f,
        remote_name: "Spk".into(),
        peer_device_kind: Some(DeviceKind::Android),
    };
    let link = Arc::new(MockLink::default());
    assert_eq!(core.attach_peer(&est, ip, link.clone()), Ok(id));
    core.handshake_ended(ip);
    let mut p = MockPeer {
        id,
        ip,
        link,
        chan: SecureChannel::new(Side::Peer, core.session_id().unwrap(), id, &keys).unwrap(),
        seen: Vec::new(),
        consumed: 0,
    };
    play_silence(&core, 20);
    run_for(&core, &clock, std::slice::from_mut(&mut p), 2.0);
    assert!(audio_packets(&p).is_empty(), "standby: nothing sent");
    assert!(p.send(&core, &ControlMsg::RoleRequest { role: 0xFF }));
    run_for(&core, &clock, std::slice::from_mut(&mut p), 1.0);
    let pk = audio_packets(&p);
    assert!(
        pk.len() >= 90,
        "{} packets after the role request",
        pk.len()
    );
    p.drain();
    assert!(p
        .seen
        .iter()
        .any(|s| matches!(s, Seen::Ctrl(ControlMsg::RoleAssign { role: 0, .. }))));
}
