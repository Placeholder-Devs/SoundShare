//! Hostile-input sweep (SPEC §14 "Parsers"): random, truncated, oversized, zero-length,
//! bad-version, bad-tag and replayed inputs against every public decoder. The assertion is
//! that nothing panics and nothing invalid is accepted.

use soundshare_core::audio::{AudioData, AudioParity, AudioSubscribe, Mode, StreamContext};
use soundshare_core::clock::{ClockReq, ClockResp};
use soundshare_core::control::ControlMsg;
use soundshare_core::discovery::{parse_request, Reply};
use soundshare_core::envelope::{
    peek_datagram, Direction, SecureChannel, SecureHeader, Side, StreamId,
};
use soundshare_core::handshake::{
    parse_auth_fail, ClientAuth, ClientHello, FrameDecoder, HostHandshake, PairingCode, ServerAuth,
    ServerHello, TrafficKeys,
};
use soundshare_core::rx::{AudioReceiver, RxEvent};
use soundshare_core::tx::Packetizer;

struct Rng(u64);
impl Rng {
    fn next(&mut self) -> u64 {
        self.0 ^= self.0 << 13;
        self.0 ^= self.0 >> 7;
        self.0 ^= self.0 << 17;
        self.0
    }
    fn bytes(&mut self, n: usize) -> Vec<u8> {
        (0..n).map(|_| self.next() as u8).collect()
    }
}

fn keys() -> TrafficKeys {
    TrafficKeys {
        k_h2p: [0x11; 32],
        k_p2h: [0x22; 32],
    }
}

#[test]
fn random_bytes_into_every_parser() {
    let mut rng = Rng(0x5EED_1234_ABCD_0001);
    let mut peer = SecureChannel::new(Side::Peer, 0x1a2b3c4d, 3, &keys()).unwrap();
    let mut host = SecureChannel::new(Side::Host, 0x1a2b3c4d, 3, &keys()).unwrap();
    let ctx = StreamContext {
        mode: Mode::Flac24,
        epoch: 1,
        start_pts_us: 0,
    };
    let mut rx = AudioReceiver::new(ctx, 150, 0).unwrap();
    for round in 0..3000 {
        let len = match round % 6 {
            0 => 0,
            1 => (rng.next() % 40) as usize,
            2 => 1472,
            3 => 1473 + (rng.next() % 100) as usize,
            _ => (rng.next() % 1600) as usize,
        };
        let mut b = rng.bytes(len);
        // Half of the time make the header plausible so deeper paths run.
        if round % 2 == 0 && b.len() >= 20 {
            b[..4].copy_from_slice(b"SS51");
            b[4] = 1;
            b[5] = 1 + (rng.next() % 3) as u8;
            b[7] = 3;
            b[8..12].copy_from_slice(&0x1a2b3c4du32.to_be_bytes());
        }
        let _ = SecureHeader::parse(&b);
        for st in [StreamId::Ctrl, StreamId::Audio, StreamId::Clock] {
            let _ = peek_datagram(Side::Peer, st, &b);
            let _ = peek_datagram(Side::Host, st, &b);
            assert!(peer.open(st, &b).is_err());
            assert!(host.open(st, &b).is_err());
        }
        let _ = AudioData::parse(&b);
        let _ = AudioParity::parse(&b);
        let _ = AudioSubscribe::parse(&b);
        let _ = ClockReq::parse(&b);
        let _ = ClockResp::parse(&b);
        for t in 0..=255u8 {
            if round % 64 == 0 || t < 0x80 && round % 8 == 0 {
                let _ = ControlMsg::parse(Direction::HostToPeer, t, &b);
                let _ = ControlMsg::parse(Direction::PeerToHost, t, &b);
            }
        }
        let _ = ClientHello::parse(&b);
        let _ = ServerHello::parse(&b);
        let _ = ClientAuth::parse(&b);
        let _ = ServerAuth::parse(&b);
        let _ = parse_auth_fail(&b);
        let _ = parse_request(&b);
        let _ = Reply::parse(&b);
        match rx.on_data_plaintext(&b) {
            RxEvent::Invalid(_) => {}
            other => panic!("random bytes accepted as audio: {other:?}"),
        }
        let _ = rx.on_parity_plaintext(&b);
        let mut fd = FrameDecoder::new();
        if fd.push(&b).is_ok() {
            while let Ok(Some(_)) = fd.next_frame() {}
        }
        let mut hh = HostHandshake::new(
            0x1a2b3c4d,
            0x1f,
            "Desk",
            &PairingCode::parse("123456").unwrap(),
        )
        .unwrap();
        let _ = hh.on_client_hello(&b);
    }
    let mut out = vec![0f32; 4800];
    rx.read(&mut out);
    assert!(out.iter().all(|s| *s == 0.0));
    assert_eq!(peer.stats().replay, 0);
}

#[test]
fn mutated_valid_audio_never_panics_or_corrupts() {
    // Mutate every byte of real packets (each field gets hit) and feed the receiver.
    for mode in [Mode::Pcm16, Mode::Pcm24, Mode::Flac16, Mode::Flac24] {
        let mut p = Packetizer::new(mode, 1, 1_000_000).unwrap();
        let samples: Vec<i32> = (0..mode.packet_samples() * 8)
            .map(|i| ((i * 31) % 2000) as i32 - 1000)
            .collect();
        let mut out = Vec::new();
        p.push(&samples, &mut out).unwrap();
        let ctx = StreamContext {
            mode,
            epoch: 1,
            start_pts_us: 1_000_000,
        };
        let mut rng = Rng(77);
        for o in &out {
            let len = o.plaintext.len();
            for i in (0..len)
                .step_by(if len > 200 { 37 } else { 1 })
                .chain(0..40.min(len))
            {
                let mut m = o.plaintext.clone();
                m[i] ^= 1 << (rng.next() % 8);
                let mut rx = AudioReceiver::new(ctx, 150, 0).unwrap();
                if o.msg_type == 1 {
                    let _ = rx.on_data_plaintext(&m);
                } else {
                    let _ = rx.on_parity_plaintext(&m);
                }
                let mut buf = vec![0f32; 600];
                rx.read(&mut buf);
                assert!(buf.iter().all(|s| s.is_finite() && s.abs() <= 1.0));
            }
            // Truncations.
            for n in [0, 1, 8, 9, 31, 32, 33, len - 1] {
                if n < len {
                    let mut rx = AudioReceiver::new(ctx, 150, 0).unwrap();
                    let ev = if o.msg_type == 1 {
                        rx.on_data_plaintext(&o.plaintext[..n])
                    } else {
                        rx.on_parity_plaintext(&o.plaintext[..n])
                    };
                    assert!(
                        matches!(ev, RxEvent::Invalid(_)),
                        "{mode:?} truncated {n}: {ev:?}"
                    );
                }
            }
        }
    }
}

#[test]
fn replayed_and_bad_version_envelopes() {
    let mut host = SecureChannel::new(Side::Host, 9, 2, &keys()).unwrap();
    let mut peer = SecureChannel::new(Side::Peer, 9, 2, &keys()).unwrap();
    let mut env = Vec::new();
    for _ in 0..300 {
        env.push(host.seal(StreamId::Audio, 1, &[0u8; 40]).unwrap());
    }
    for e in env.iter().rev().take(256) {
        assert!(peer.open(StreamId::Audio, e).is_ok());
    }
    // Older than the window → dropped; duplicates → dropped.
    for e in env.iter().take(44) {
        assert!(peer.open(StreamId::Audio, e).is_err());
    }
    for e in env.iter().rev().take(10) {
        assert!(peer.open(StreamId::Audio, e).is_err());
    }
    let mut bad = env[299].clone();
    bad[4] = 2;
    assert!(peer.open(StreamId::Audio, &bad).is_err());
    assert_eq!(
        peer.stats().auth_fail,
        0,
        "header rejects happen before decryption"
    );
}
