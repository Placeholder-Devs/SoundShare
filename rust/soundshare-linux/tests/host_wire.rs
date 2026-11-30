//! Wire-parity integration tests (SPEC §18 Phase 2 DoD): the Linux host against a
//! soundshare-core PEER over loopback sockets. Covers the full SPAKE2 handshake, the §7
//! post-auth sequence, role assignment, authenticated audio decoded bit-exactly (PCM16, PCM24,
//! FLAC16, FLAC24 incl. the PCM fallback) with 4:1 FEC recovery, CLOCK_REQ/RESP, discovery,
//! wrong-code / reflected-msg_b / BUSY rejections, and replay/forgery drops. The 5 s idle
//! handshake timeout is in `handshake_timeout.rs` (own binary, so CPU-heavy tests cannot skew
//! its timing).

mod common;

use std::net::{SocketAddrV4, UdpSocket};
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};

use common::*;
use soundshare_core::audio::{
    flags, AudioData, AudioParity, Codec, Mode, StreamContext, MSG_AUDIO_DATA, MSG_AUDIO_PARITY,
};
use soundshare_core::clock::{
    ClockClient, ClockReq, ClockResp, KalmanParams, MSG_CLOCK_REQ, MSG_CLOCK_RESP,
};
use soundshare_core::control::{ControlMsg, SessionConfig};
use soundshare_core::discovery::Reply;
use soundshare_core::envelope::StreamId;
use soundshare_core::error::AuthFailReason;
use soundshare_core::fec::FecDecoder;
use soundshare_core::flac::FlacDecoder;
use soundshare_core::limits::ROLE_NONE;
use soundshare_core::source::SourceBlock;
use soundshare_core::Result;
use soundshare_linux::engine::{Engine, EngineConfig, SourceKind};
use soundshare_linux::source::{FrameSource, SourceRead};

const T: Duration = Duration::from_secs(3);

/// Deterministic integer 6-channel source at the session depth; LFE (index 3) is silent so
/// the core chain takes its bit-exact integer path (bass_mgmt off, no upmix, gain 1).
struct Gen {
    bits: u32,
    noise: bool,
    n: u64,
}

/// Frames the tests pump (1 s). Anything after it is the silence padding of the last block
/// that `Packetizer::finish` emits on STREAM_STOP (§9.1; FLAC blocks are 512, 48 000 is not a
/// multiple).
const PUMPED: u64 = 48_000;

impl Gen {
    fn sample(&self, n: u64, c: usize) -> i32 {
        if c == 3 || n >= PUMPED {
            return 0;
        }
        let full = 1i64 << (self.bits - 1);
        if self.noise {
            let mut x = n.wrapping_mul(0x9E37_79B9_7F4A_7C15)
                ^ (c as u64).wrapping_mul(0xD1B5_4A32_D192_ED03);
            x ^= x >> 29;
            x = x.wrapping_mul(0xBF58_476D_1CE4_E5B9);
            x ^= x >> 32;
            ((x % (2 * full as u64)) as i64 - full) as i32
        } else {
            let ph = 2.0 * std::f64::consts::PI * (220.0 + 110.0 * c as f64) * n as f64 / 48_000.0;
            (ph.sin() * 0.4 * full as f64).round() as i32
        }
    }
}

impl FrameSource for Gen {
    fn read(&mut self, max: usize) -> Result<SourceRead> {
        let frames = (0..max as u64)
            .map(|i| core::array::from_fn(|c| self.sample(self.n + i, c)))
            .collect();
        self.n += max as u64;
        Ok(SourceRead::Block(SourceBlock::Int {
            bits: self.bits,
            frames,
        }))
    }
    fn is_stereo(&self) -> bool {
        false
    }
    fn describe(&self) -> String {
        "gen".into()
    }
}

fn session(mode: Mode) -> SessionConfig {
    SessionConfig::new(mode, 150, false, false)
}

fn post_auth_sequence(p: &TestPeer, cfg: SessionConfig) {
    let m = p.expect(|_| true, T).expect("SESSION_CONFIG");
    assert_eq!(
        m,
        ControlMsg::SessionConfig(cfg),
        "first message is SESSION_CONFIG"
    );
    let m = p.expect(|_| true, T).expect("ROLE_ASSIGN");
    assert_eq!(
        m,
        ControlMsg::RoleAssign {
            role: ROLE_NONE,
            role_offset_us: 0
        }
    );
    let m = p.expect(|_| true, T).expect("ROSTER");
    assert!(matches!(m, ControlMsg::Roster(_)));
}

fn decode(mode: Mode, pkt: &AudioData, flac: &mut FlacDecoder) -> Vec<i32> {
    let mut out = Vec::new();
    match pkt.codec {
        Codec::Flac => flac
            .decode(&pkt.payload, pkt.stream_pos / 512, &mut out)
            .expect("flac"),
        _ => soundshare_core::pcm::unpack(mode.bits(), &pkt.payload, &mut out).expect("pcm"),
    }
    out
}

struct Verified {
    data: usize,
    parity: usize,
    samples: u64,
    fec_recovered: usize,
    flac_frames: usize,
    fallback: usize,
}

/// Verifies every authenticated datagram a peer received for one role: core parse, core
/// validation against the STREAM_START context, decode, and bit-exact comparison with the
/// source; then drops data index 2 of every complete group and rebuilds it from parity.
fn verify_role(p: &TestPeer, ctx: StreamContext, role: usize, gen: &Gen) -> Verified {
    let got = p.audio_in.lock().unwrap().clone();
    let mut flac = FlacDecoder::new(ctx.mode.bits()).unwrap();
    let mut v = Verified {
        data: 0,
        parity: 0,
        samples: 0,
        fec_recovered: 0,
        flac_frames: 0,
        fallback: 0,
    };
    let mut datas = Vec::new();
    let mut parities = Vec::new();
    let mut next_pos = 0u64;
    for (_, o) in &got {
        match o.msg_type {
            MSG_AUDIO_DATA => {
                let pkt = AudioData::parse(&o.plaintext).expect("parse");
                pkt.validate(&ctx)
                    .expect("validate (pts formula, combination)");
                assert_eq!(pkt.stream_pos, next_pos, "continuity");
                assert_eq!(pkt.flags & flags::EPOCH_START != 0, pkt.k() == 0);
                let s = decode(ctx.mode, &pkt, &mut flac);
                assert_eq!(s.len(), usize::from(pkt.sample_count));
                for (i, &x) in s.iter().enumerate() {
                    assert_eq!(
                        x,
                        gen.sample(pkt.stream_pos + i as u64, role),
                        "bit-exact at {}",
                        pkt.stream_pos + i as u64
                    );
                }
                next_pos += u64::from(pkt.sample_count);
                v.samples += s.len() as u64;
                v.data += 1;
                if pkt.codec == Codec::Flac {
                    v.flac_frames += 1;
                }
                if pkt.flags & flags::FALLBACK_SPLIT != 0 {
                    v.fallback += 1;
                }
                datas.push(pkt);
            }
            MSG_AUDIO_PARITY => {
                parities.push(AudioParity::parse(&o.plaintext).expect("parity"));
                v.parity += 1;
            }
            t => panic!("unexpected audio msg_type {t}"),
        }
    }
    // FEC: drop index 2 of each group and recover it bit-for-bit from the parity (§9.1).
    let mut fec = FecDecoder::new(ctx.epoch);
    for par in &parities {
        let group: Vec<&AudioData> = datas
            .iter()
            .filter(|d| d.fec_group == par.fec_group)
            .collect();
        if par.group_size != 4 || group.len() != 4 {
            continue;
        }
        let mut rec = None;
        for d in group.iter().filter(|d| d.fec_index != 2) {
            assert!(fec.on_data(d).is_none());
        }
        if let Some(r) = fec.on_parity(par) {
            rec = Some(r);
        }
        let r = rec.expect("single loss recovered");
        let orig = group.iter().find(|d| d.fec_index == 2).unwrap();
        assert_eq!(&r, *orig, "FEC-recovered packet is bit-identical");
        r.validate(&ctx).unwrap();
        v.fec_recovered += 1;
    }
    v
}

fn run_stream(mode: Mode, bits: u32, noise: bool) -> (Verified, Verified) {
    let cfg = session(mode);
    let host = start_host(cfg);
    let ports = host.handle().ports();
    let a = TestPeer::connect(ports, "Pixel A");
    post_auth_sequence(&a, cfg);
    let b = TestPeer::connect(ports, "Pixel B");
    post_auth_sequence(&b, cfg);
    assert_eq!((a.peer_id, b.peer_id), (1, 2));
    assert_eq!(a.session_id, 0x1a2b_3c4d);

    // Roles: unique and host-authoritative (§7).
    a.send(&ControlMsg::RoleRequest { role: 0 });
    a.expect(|m| matches!(m, ControlMsg::RoleAssign { role: 0, .. }), T)
        .expect("FL assigned");
    b.send(&ControlMsg::RoleRequest { role: 0 });
    b.expect(|m| *m == ControlMsg::RoleDenied { role: 0, reason: 1 }, T)
        .expect("FL taken");
    b.send(&ControlMsg::RoleRequest { role: ROLE_NONE });
    b.expect(|m| matches!(m, ControlMsg::RoleAssign { role: 1, .. }), T)
        .expect("any free → FR");

    a.start_subscribe();
    b.start_subscribe();
    let h = host.handle();
    assert!(wait_until(T, || h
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
        SourceKind::Paced { stereo: false },
        None,
    );
    let t0 = now_us();
    assert!(engine.start(t0));
    let ss = a
        .expect(|m| matches!(m, ControlMsg::StreamStart { .. }), T)
        .expect("STREAM_START");
    let ControlMsg::StreamStart {
        stream_epoch,
        start_pts_us,
        mode: m,
    } = ss
    else {
        unreachable!()
    };
    assert_eq!((stream_epoch, m), (1, mode));
    assert_eq!(start_pts_us, t0 + 150_000 + 50_000, "§8.1 start_pts");
    b.expect(|m| matches!(m, ControlMsg::StreamStart { .. }), T)
        .expect("STREAM_START b");

    let mut gen = Gen { bits, noise, n: 0 };
    for step in 1..=100u64 {
        engine.pump_paced(t0 + step * 10_000, &mut gen).unwrap();
        std::thread::sleep(Duration::from_millis(2));
    }
    assert_eq!(engine.stream_pos(), Some(PUMPED));
    engine.stop(0);
    a.expect(
        |m| {
            *m == ControlMsg::StreamStop {
                stream_epoch: 1,
                reason: 0,
            }
        },
        T,
    )
    .expect("STREAM_STOP");
    std::thread::sleep(Duration::from_millis(300));
    let ctx = StreamContext {
        mode,
        epoch: 1,
        start_pts_us,
    };
    let gen = Gen { bits, noise, n: 0 };
    let va = verify_role(&a, ctx, 0, &gen);
    let vb = verify_role(&b, ctx, 1, &gen);
    for v in [&va, &vb] {
        assert!(
            v.samples >= 48_000,
            "1 s of audio received, got {}",
            v.samples
        );
        assert!(v.parity >= v.data / 4, "parity cadence");
        assert!(v.fec_recovered > 0);
    }
    (va, vb)
}

#[test]
fn pcm24_session_bit_exact_with_fec() {
    let (a, _) = run_stream(Mode::Pcm24, 24, true);
    assert_eq!(a.flac_frames, 0);
}

#[test]
fn pcm16_session_bit_exact_with_fec() {
    run_stream(Mode::Pcm16, 16, true);
}

#[test]
fn flac16_session_bit_exact_with_fec() {
    let (a, _) = run_stream(Mode::Flac16, 16, true);
    assert!(a.flac_frames > 0 && a.fallback == 0);
}

#[test]
fn flac24_session_flac_frames_bit_exact() {
    let (a, _) = run_stream(Mode::Flac24, 24, false);
    assert!(a.flac_frames > 0);
}

#[test]
fn flac24_noise_uses_pcm_fallback_bit_exact() {
    // 24-bit white noise cannot fit 1400 B: §8.4 PCM fallback, 2 × 256 samples, FALLBACK_SPLIT.
    let (a, _) = run_stream(Mode::Flac24, 24, true);
    assert!(a.fallback > 0);
}

#[test]
fn bad_pin_rejected_with_bad_mac_and_ip_banned_after_3() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    for i in 1..=3 {
        let r = handshake(ports.ctrl, "123457", "Guess");
        assert_eq!(
            r.err(),
            Some(HsFail::AuthFail(AuthFailReason::BadMac)),
            "attempt {i}"
        );
        assert_eq!(host.handle().snapshot().auth_failures, i);
    }
    // §5.1: 3 failures from one IP → 60 s ban; even the right code is closed on accept.
    let r = handshake(ports.ctrl, CODE, "Legit");
    assert_eq!(r.err(), Some(HsFail::Closed));
    assert_eq!(host.handle().peer_count(), 0);
}

#[test]
fn reflected_msg_b_rejected_malformed() {
    let host = start_host(session(Mode::Pcm24));
    let r = reflected_msg_b(host.handle().ports().ctrl);
    assert_eq!(r, Some(AuthFailReason::Malformed));
    // It is not a failed confirmation, so it does not count as a guess.
    assert_eq!(host.handle().snapshot().auth_failures, 0);
}

#[test]
fn seventh_peer_gets_busy() {
    let host = start_host(session(Mode::Pcm16));
    let ports = host.handle().ports();
    let peers: Vec<TestPeer> = (1..=6)
        .map(|i| TestPeer::connect(ports, &format!("Spk{i}")))
        .collect();
    let ids: Vec<u8> = peers.iter().map(|p| p.peer_id).collect();
    assert_eq!(ids, vec![1, 2, 3, 4, 5, 6]);
    assert!(wait_until(T, || host.handle().peer_count() == 6));
    let r = handshake(ports.ctrl, CODE, "Seventh");
    assert_eq!(r.err(), Some(HsFail::AuthFail(AuthFailReason::Busy)));
    // Discovery now advertises pairing = 0.
    let s = UdpSocket::bind("127.0.0.1:0").unwrap();
    s.set_read_timeout(Some(T)).unwrap();
    s.send_to(
        b"SS_SURROUND_DISCOVER:1",
        SocketAddrV4::new(LOCALHOST, ports.discovery),
    )
    .unwrap();
    let mut buf = [0u8; 1500];
    let (n, _) = s.recv_from(&mut buf).unwrap();
    assert!(!Reply::parse(&buf[..n]).unwrap().pairing);
    // A slot frees when a peer leaves; a new peer then gets that ID.
    drop(peers);
    assert!(wait_until(Duration::from_secs(5), || host
        .handle()
        .peer_count()
        == 0));
    let p = TestPeer::connect(ports, "Later");
    assert_eq!(p.peer_id, 1);
}

/// Receives with a generous timeout (positive expectations under load), then restores the
/// short timeout used by the absence checks.
fn recv_ok(s: &UdpSocket, buf: &mut [u8]) -> bool {
    s.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    let ok = s.recv_from(buf).is_ok();
    s.set_read_timeout(Some(Duration::from_millis(500)))
        .unwrap();
    ok
}

fn clock_socket() -> UdpSocket {
    let s = UdpSocket::bind("127.0.0.1:0").unwrap();
    s.set_read_timeout(Some(Duration::from_millis(500)))
        .unwrap();
    s
}

#[test]
fn clock_req_resp_round_trip_against_core() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    let p = TestPeer::connect(ports, "Clock");
    let s = clock_socket();
    let dst = SocketAddrV4::new(LOCALHOST, ports.clock);
    let mut client = ClockClient::new(KalmanParams::default(), now_us());
    let mut accepted = 0;
    let mut buf = [0u8; 1500];
    let end = Instant::now() + Duration::from_secs(5);
    while accepted < 12 && Instant::now() < end {
        let Some(req) = client.poll(now_us()) else {
            std::thread::sleep(Duration::from_millis(5));
            continue;
        };
        let d = p
            .chan
            .lock()
            .unwrap()
            .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
            .unwrap();
        assert_eq!(d.len(), 44, "CLOCK_REQ datagram is 44 B");
        s.send_to(&d, dst).unwrap();
        let Ok((n, _)) = s.recv_from(&mut buf) else {
            continue;
        };
        let t4 = now_us();
        assert_eq!(n, 60, "CLOCK_RESP datagram is 60 B");
        let o = p
            .chan
            .lock()
            .unwrap()
            .open(StreamId::Clock, &buf[..n])
            .expect("authentic");
        assert_eq!(o.msg_type, MSG_CLOCK_RESP);
        let resp = ClockResp::parse(&o.plaintext).unwrap();
        assert_eq!(resp.t1_us, req.t1_us, "t1 echoed");
        assert!(req.t1_us <= resp.t2_us && resp.t2_us <= resp.t3_us && resp.t3_us <= t4);
        let (sample, _) = client.on_response(&resp, t4).expect("sample accepted");
        // Same CLOCK_MONOTONIC on both ends: θ ≈ 0, δ small.
        assert!(sample.theta_us.abs() < 2_000, "θ = {}", sample.theta_us);
        assert!(
            (0..20_000).contains(&sample.rtt_us),
            "δ = {}",
            sample.rtt_us
        );
        accepted += 1;
    }
    assert!(accepted >= 12);
    assert!(
        client.filter().locked(),
        "Kalman locks on the host's replies"
    );
    assert!(client.filter().offset_us().unwrap().abs() < 1_000.0);
}

#[test]
fn replayed_and_forged_datagrams_are_dropped() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    let p = TestPeer::connect(ports, "Victim");
    let other = TestPeer::connect(ports, "Other");
    let s = clock_socket();
    let dst = SocketAddrV4::new(LOCALHOST, ports.clock);
    let mut buf = [0u8; 1500];
    let req = ClockReq { t1_us: now_us() };
    let d = p
        .chan
        .lock()
        .unwrap()
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    s.send_to(&d, dst).unwrap();
    assert!(recv_ok(&s, &mut buf), "original answered");
    // Replay of the captured datagram: dropped by the host's W = 256 window (§6.3).
    s.send_to(&d, dst).unwrap();
    assert!(
        s.recv_from(&mut buf).is_err(),
        "replay must not be answered"
    );
    // Forgery: one flipped tag bit → tag failure, no answer.
    let mut f = p
        .chan
        .lock()
        .unwrap()
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    let last = f.len() - 1;
    f[last] ^= 1;
    s.send_to(&f, dst).unwrap();
    assert!(
        s.recv_from(&mut buf).is_err(),
        "forged tag must not be answered"
    );
    // Header forgery: re-labelled as the other peer's ID (AAD mismatch under the wrong key).
    let mut g = p
        .chan
        .lock()
        .unwrap()
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    g[7] = other.peer_id;
    s.send_to(&g, dst).unwrap();
    assert!(
        s.recv_from(&mut buf).is_err(),
        "cross-peer forgery must not be answered"
    );
    // Oversized datagram (> 1472) is dropped before any parsing.
    s.send_to(&[0u8; 1480], dst).unwrap();
    assert!(s.recv_from(&mut buf).is_err());
    // The session still works afterwards.
    let ok = p
        .chan
        .lock()
        .unwrap()
        .seal(StreamId::Clock, MSG_CLOCK_REQ, &req.encode())
        .unwrap();
    s.send_to(&ok, dst).unwrap();
    assert!(recv_ok(&s, &mut buf));

    // TCP: re-sending a captured control frame (same seq) breaks the exact-next rule and
    // closes the connection (§6.3).
    let ka = ControlMsg::Keepalive { mono_us: 1 };
    let frame = {
        let mut ch = p.chan.lock().unwrap();
        ch.seal_ctrl_frame(ka.msg_type(), &ka.encode().unwrap())
            .unwrap()
    };
    // Write the same frame twice on the victim's real connection.
    p.send_raw(&frame);
    p.send_raw(&frame);
    assert!(
        wait_until(T, || p.closed.load(Ordering::SeqCst)),
        "replayed ctrl frame closes the session"
    );
    assert!(wait_until(T, || host.handle().peer_count() == 1));
}

#[test]
fn host_to_peer_audio_replay_is_rejected_by_core_peer() {
    let cfg = session(Mode::Pcm16);
    let host = start_host(cfg);
    let ports = host.handle().ports();
    let p = TestPeer::connect(ports, "Spk");
    p.send(&ControlMsg::RoleRequest { role: 2 });
    p.expect(|m| matches!(m, ControlMsg::RoleAssign { role: 2, .. }), T)
        .unwrap();
    p.start_subscribe();
    let h = host.handle();
    assert!(wait_until(T, || h
        .snapshot()
        .peers
        .iter()
        .all(|x| x.subscribed)));
    let mut e = Engine::new(
        EngineConfig {
            session_id: h.session_id(),
            session: cfg,
            local_output: false,
        },
        h.clone(),
        SourceKind::Paced { stereo: false },
        None,
    );
    let t0 = now_us();
    e.start(t0);
    let mut g = Gen {
        bits: 16,
        noise: true,
        n: 0,
    };
    e.pump_paced(t0 + 100_000, &mut g).unwrap();
    assert!(wait_until(T, || p.audio_in.lock().unwrap().len() >= 10));
    let first = p.audio_raw.lock().unwrap()[0].clone();
    assert!(matches!(
        p.chan.lock().unwrap().open(StreamId::Audio, &first),
        Err(soundshare_core::Error::Replay)
    ));
    let mut flipped = first.clone();
    flipped[30] ^= 0x80;
    assert!(matches!(
        p.chan.lock().unwrap().open(StreamId::Audio, &flipped),
        Err(soundshare_core::Error::BadTag)
    ));
    // Every datagram is ≤ 1472 B and PCM16 data is exactly 1028 B (§8.6).
    for d in p.audio_raw.lock().unwrap().iter() {
        assert!(d.len() <= 1472);
        assert!(d.len() == 1028 || d.len() == 20 + 12 + 23 + 960 + 16);
    }
}

#[test]
fn discovery_answers_and_ignores() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    let s = UdpSocket::bind("127.0.0.1:0").unwrap();
    s.set_read_timeout(Some(Duration::from_millis(400)))
        .unwrap();
    let dst = SocketAddrV4::new(LOCALHOST, ports.discovery);
    let mut buf = [0u8; 1500];
    for bad in [
        &b"SS_SURROUND_DISCOVER:0"[..],
        b"SS_SURROUND_DISCOVER:12",
        b"SS_DISCOVER_STREAM",
        b"SS_SURROUND_DISCOVER;1",
    ] {
        s.send_to(bad, dst).unwrap();
        assert!(
            s.recv_from(&mut buf).is_err(),
            "ignored: {:?}",
            String::from_utf8_lossy(bad)
        );
    }
    // Positive answers get a generous timeout (load); absence checks keep the short one.
    s.set_read_timeout(Some(Duration::from_secs(3))).unwrap();
    let t_first = Instant::now();
    s.send_to(b"SS_SURROUND_DISCOVER:9", dst).unwrap();
    let (n, _) = s.recv_from(&mut buf).unwrap();
    let r = Reply::parse(&buf[..n]).unwrap();
    assert_eq!(
        std::str::from_utf8(&buf[..n]).unwrap(),
        "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk"
    );
    assert_eq!(
        (r.proto_ver, r.session_id, r.pairing),
        (1, 0x1a2b_3c4d, true)
    );
    s.send_to(b"SS_SURROUND_DISCOVER", dst).unwrap();
    assert!(s.recv_from(&mut buf).is_ok(), "bare 20-byte form");
    // Third reply within 1 s from one IP is rate limited (2/s per IP, §4). The limiter window
    // is 1 s of host time, so the check is only meaningful while we are still inside it.
    s.set_read_timeout(Some(Duration::from_millis(400)))
        .unwrap();
    s.send_to(b"SS_SURROUND_DISCOVER:1", dst).unwrap();
    let third = s.recv_from(&mut buf);
    if t_first.elapsed() < Duration::from_millis(900) {
        assert!(third.is_err(), "third reply within 1 s must be dropped");
    } else {
        eprintln!("rate-limit check skipped: the 1 s window elapsed under load");
    }
}

#[test]
fn kick_sends_bye_2_and_frees_the_slot() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    let p = TestPeer::connect(ports, "Unknown");
    assert!(wait_until(T, || host.handle().peer_count() == 1));
    assert!(host.handle().kick(p.peer_id));
    p.expect(|m| *m == ControlMsg::Bye { reason: 2 }, T)
        .expect("BYE 2");
    assert!(wait_until(T, || host.handle().peer_count() == 0));
}

#[test]
fn host_assigns_roles_and_keepalive_flows() {
    let host = start_host(session(Mode::Pcm24));
    let ports = host.handle().ports();
    let a = TestPeer::connect(ports, "A");
    let b = TestPeer::connect(ports, "B");
    let h = host.handle();
    assert!(h.assign_role(a.peer_id, 3));
    a.expect(|m| matches!(m, ControlMsg::RoleAssign { role: 3, .. }), T)
        .unwrap();
    // Moving LFE to b puts a in standby (roles stay unique).
    assert!(h.assign_role(b.peer_id, 3));
    a.expect(
        |m| {
            matches!(
                m,
                ControlMsg::RoleAssign {
                    role: ROLE_NONE,
                    ..
                }
            )
        },
        T,
    )
    .unwrap();
    b.expect(|m| matches!(m, ControlMsg::RoleAssign { role: 3, .. }), T)
        .unwrap();
    let roster = b
        .expect(|m| matches!(m, ControlMsg::Roster(r) if r.iter().any(|e| e.role == 3 && e.name == "B")), T)
        .unwrap();
    assert!(matches!(roster, ControlMsg::Roster(_)));
    // Host KEEPALIVE every 2 s (§5.5): wait for two of them with a deadline of two intervals
    // plus a 3 s scheduling margin, rather than sampling a fixed window.
    let interval = Duration::from_micros(soundshare_core::limits::KEEPALIVE_INTERVAL_US);
    let deadline = Instant::now() + 2 * interval + Duration::from_secs(3);
    let since = Instant::now();
    let mut n = 0;
    while n < 2 {
        assert!(Instant::now() < deadline, "keepalives seen: {n}");
        // Only keepalives received while waiting count (the backlog holds older ones).
        n += a
            .drain(Duration::from_millis(100))
            .iter()
            .filter(|(t, m)| matches!(m, ControlMsg::Keepalive { .. }) && *t >= since)
            .count();
    }
}
