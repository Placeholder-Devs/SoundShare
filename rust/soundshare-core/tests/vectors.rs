//! SPEC §20 normative envelope / FEC vectors (TV3-TV6) and the §20.1 items 4-5 assertions,
//! exercised through the public API only. Keys are TV2's k_h2p / k_p2h used as direct inputs.

use sha2::{Digest, Sha256};
use soundshare_core::audio::{flags, pts_for, AudioData, AudioParity, Codec, Mode, StreamContext};
use soundshare_core::clock::{ClockReq, ClockResp, ClockSample, MSG_CLOCK_REQ, MSG_CLOCK_RESP};
use soundshare_core::control::{ControlMsg, SessionConfig, MSG_SESSION_CONFIG};
use soundshare_core::envelope::{
    nonce, open, seal, Direction, ReplayWindow, SecureChannel, SecureHeader, Side, StreamId,
};
use soundshare_core::fec::{recover_packet, FecEncoder};
use soundshare_core::handshake::{encode_frame, TrafficKeys};

const SID: u32 = 0x1a2b3c4d;
const PEER: u8 = 3;

fn key(h: &str) -> [u8; 32] {
    let mut k = [0u8; 32];
    k.copy_from_slice(&hex::decode(h).unwrap());
    k
}
fn k_h2p() -> [u8; 32] {
    key("af3217cd5cc9cf6fc32bcdd325667921884fca48cce31f5ca1a6bdbecc5b4e9b")
}
fn k_p2h() -> [u8; 32] {
    key("281288affbd065cf5caee3fec9519e385defd55a630c392bae7b617b9aa55b5c")
}
fn hdr(stream: StreamId, msg_type: u8, seq: u64) -> SecureHeader {
    SecureHeader {
        stream,
        msg_type,
        peer_id: PEER,
        session_id: SID,
        seq,
    }
}

/// Every single-bit flip of header, ciphertext or tag must fail to open (exhaustive, §20.1(4)).
fn assert_bit_flips_fail(k: &[u8; 32], dir: Direction, env: &[u8]) {
    let mut m = env.to_vec();
    for byte in 0..env.len() {
        for bit in 0..8 {
            m[byte] ^= 1 << bit;
            assert!(open(k, dir, &m).is_err(), "flip at {byte}:{bit} opened");
            m[byte] ^= 1 << bit;
        }
    }
    assert_eq!(m, env, "buffer restored");
}

fn tv5_packet(k: u64) -> AudioData {
    let mut payload = Vec::with_capacity(960);
    for i in 0..480u64 {
        let v = (((480 * k + i) * 37) % 65536) as i64 - 32768;
        payload.extend_from_slice(&(v as i16).to_be_bytes());
    }
    AudioData {
        epoch: 1,
        fec_group: (k / 4) as u32,
        fec_index: (k % 4) as u8,
        codec: Codec::PcmS16Be,
        flags: if k == 0 { flags::EPOCH_START } else { 0 },
        reserved: 0,
        sample_count: 480,
        stream_pos: 480 * k,
        pts_us: pts_for(9_000_150_000, 480 * k).unwrap(),
        payload,
    }
}

#[test]
fn tv3_session_config_envelope() {
    let pt = ControlMsg::SessionConfig(SessionConfig::new(Mode::Pcm16, 150, true, false))
        .encode()
        .unwrap();
    assert_eq!(hex::encode(&pt), "0000bb8001009601008c0000");
    assert_eq!(
        hex::encode(nonce(StreamId::Ctrl, Direction::HostToPeer, PEER, 0)),
        "010003000000000000000000"
    );
    let env = seal(
        &k_h2p(),
        Direction::HostToPeer,
        &hdr(StreamId::Ctrl, MSG_SESSION_CONFIG, 0),
        &pt,
    )
    .unwrap();
    let frame = encode_frame(&env).unwrap();
    assert_eq!(
        hex::encode(&frame),
        "003053533531010110031a2b3c4d00000000000000001ee2b162226fbffb779428f1e9a23e2d8f0adcde847290fe12dad720"
    );
    let (h, back) = open(&k_h2p(), Direction::HostToPeer, &env).unwrap();
    assert_eq!(back, pt);
    assert_eq!(h.msg_type, MSG_SESSION_CONFIG);
    assert_bit_flips_fail(&k_h2p(), Direction::HostToPeer, &env);
    // Wrong key / direction never opens.
    assert!(open(&k_p2h(), Direction::HostToPeer, &env).is_err());
    assert!(open(&k_h2p(), Direction::PeerToHost, &env).is_err());

    // The same frame through a peer-side SecureChannel (first CTRL seq is 0).
    let keys = TrafficKeys {
        k_h2p: k_h2p(),
        k_p2h: k_p2h(),
    };
    let mut host = SecureChannel::new(Side::Host, SID, PEER, &keys).unwrap();
    assert_eq!(
        host.seal_ctrl_frame(MSG_SESSION_CONFIG, &pt).unwrap(),
        frame
    );
    let mut peer = SecureChannel::new(Side::Peer, SID, PEER, &keys).unwrap();
    let opened = peer.open(StreamId::Ctrl, &frame[2..]).unwrap();
    let msg = ControlMsg::parse(Direction::HostToPeer, opened.msg_type, &opened.plaintext)
        .unwrap()
        .unwrap();
    assert_eq!(
        msg,
        ControlMsg::SessionConfig(SessionConfig::new(Mode::Pcm16, 150, true, false))
    );
}

#[test]
fn tv4_clock_envelopes() {
    let req = ClockReq {
        t1_us: 5_000_000_123,
    };
    assert_eq!(
        hex::encode(nonce(StreamId::Clock, Direction::PeerToHost, PEER, 7)),
        "030103000000000000000007"
    );
    let d = seal(
        &k_p2h(),
        Direction::PeerToHost,
        &hdr(StreamId::Clock, MSG_CLOCK_REQ, 7),
        &req.encode(),
    )
    .unwrap();
    assert_eq!(d.len(), 44);
    assert_eq!(
        hex::encode(&d),
        "53533531010301031a2b3c4d0000000000000007be763269c5013dc81318db894f11f41483c31b1fe48f2c46"
    );
    let resp = ClockResp {
        t1_us: 5_000_000_123,
        t2_us: 9_000_004_500,
        t3_us: 9_000_004_620,
    };
    let r = seal(
        &k_h2p(),
        Direction::HostToPeer,
        &hdr(StreamId::Clock, MSG_CLOCK_RESP, 7),
        &resp.encode(),
    )
    .unwrap();
    assert_eq!(r.len(), 60);
    assert_eq!(
        hex::encode(&r),
        "53533531010302031a2b3c4d0000000000000007ed91c8d887a7f7b00d34acca6a130e0abc4fd58207c4a39ebb2ea399d4582bdea2dc5d46fec478fd"
    );
    let (_, pt) = open(&k_p2h(), Direction::PeerToHost, &d).unwrap();
    assert_eq!(ClockReq::parse(&pt).unwrap(), req);
    let (_, pt) = open(&k_h2p(), Direction::HostToPeer, &r).unwrap();
    let back = ClockResp::parse(&pt).unwrap();
    assert_eq!(back, resp);
    let s = ClockSample::compute(back.t1_us, back.t2_us, back.t3_us, 5_000_003_000).unwrap();
    assert_eq!((s.theta_us, s.rtt_us), (4_000_002_998, 2757));
    assert_bit_flips_fail(&k_p2h(), Direction::PeerToHost, &d);
    assert_bit_flips_fail(&k_h2p(), Direction::HostToPeer, &r);
}

#[test]
fn tv5_audio_data_envelope() {
    let p = tv5_packet(0);
    let pt = p.encode().unwrap();
    assert_eq!(
        hex::encode(&pt[..32]),
        "00000001000000000001010001e003c0000000000000000000000002187363f0"
    );
    assert_eq!(hex::encode(&pt[32..48]), "80008025804a806f809480b980de8103");
    assert_eq!(
        hex::encode(Sha256::digest(&pt[32..])),
        "ba9907f6a730ba7a8c0d70f6d91a2eb3276c6d0b6e163afc1d7a7a6fa9eb3b8b"
    );
    let h = hdr(StreamId::Audio, 0x01, 42);
    assert_eq!(
        hex::encode(h.encode()),
        "53533531010201031a2b3c4d000000000000002a"
    );
    assert_eq!(
        hex::encode(nonce(StreamId::Audio, Direction::HostToPeer, PEER, 42)),
        "02000300000000000000002a"
    );
    let d = seal(&k_h2p(), Direction::HostToPeer, &h, &pt).unwrap();
    assert_eq!(d.len(), 1028);
    assert_eq!(hex::encode(&d[20..36]), "4b7ec211320f303e77498ab853c22673");
    assert_eq!(hex::encode(&d[1012..]), "410cce66450e751c5af434ca790995e3");
    assert_eq!(
        hex::encode(Sha256::digest(&d)),
        "b0619cadd62b5d31f18212b55f0c5ece1b15e712afdb01af37ac079633fc2b5a"
    );
    let (_, back) = open(&k_h2p(), Direction::HostToPeer, &d).unwrap();
    assert_eq!(back, pt);
    let parsed = AudioData::parse(&back).unwrap();
    parsed
        .validate(&StreamContext {
            mode: Mode::Pcm16,
            epoch: 1,
            start_pts_us: 9_000_150_000,
        })
        .unwrap();
    assert_bit_flips_fail(&k_h2p(), Direction::HostToPeer, &d);
}

#[test]
fn tv6_parity_envelope_and_recovery() {
    let pkts: Vec<AudioData> = (0..4).map(tv5_packet).collect();
    let mut enc = FecEncoder::new(1);
    let mut parity = None;
    for p in &pkts {
        parity = enc.on_data(p).unwrap();
    }
    let parity = parity.unwrap();
    assert_eq!(parity.parity.len(), 983);
    assert_eq!(
        hex::encode(&parity.parity[..23]),
        "00010000000000000000000000078000000000000083c0"
    );
    assert_eq!(
        hex::encode(Sha256::digest(&parity.parity)),
        "35a0b5b75b1f091f203bc47cc2eaad2ddc03907093858b1a5eabb71b11986fce"
    );
    let pt = parity.encode().unwrap();
    let d = seal(
        &k_h2p(),
        Direction::HostToPeer,
        &hdr(StreamId::Audio, 0x02, 46),
        &pt,
    )
    .unwrap();
    assert_eq!(d.len(), 1031);
    assert_eq!(
        hex::encode(Sha256::digest(&d)),
        "2fc379227934d53154a3d528f8ca3f93230977dcf56b0cb89f5e7e29b3330b0c"
    );
    let (_, back) = open(&k_h2p(), Direction::HostToPeer, &d).unwrap();
    let par = AudioParity::parse(&back).unwrap();
    assert_eq!(par, parity);
    assert_bit_flips_fail(&k_h2p(), Direction::HostToPeer, &d);

    // §20.1 item 5: drop k = 2 and XOR-recover Region_2 bit for bit.
    let present = [&pkts[0], &pkts[1], &pkts[3]];
    let rec = recover_packet(&par, &present).unwrap();
    assert_eq!(rec.region(), pkts[2].region());
    assert_eq!(rec, pkts[2]);
    rec.validate(&StreamContext {
        mode: Mode::Pcm16,
        epoch: 1,
        start_pts_us: 9_000_150_000,
    })
    .unwrap();
}

#[test]
fn tv5_tv6_through_a_secure_channel_with_shared_audio_seq() {
    // Data and parity share the AUDIO h→p counter: 42..45 data, 46 parity.
    let keys = TrafficKeys {
        k_h2p: k_h2p(),
        k_p2h: k_p2h(),
    };
    let mut peer = SecureChannel::new(Side::Peer, SID, PEER, &keys).unwrap();
    let pkts: Vec<AudioData> = (0..4).map(tv5_packet).collect();
    let mut enc = FecEncoder::new(1);
    let mut datagrams = Vec::new();
    let mut seq = 42;
    for p in &pkts {
        datagrams.push(
            seal(
                &k_h2p(),
                Direction::HostToPeer,
                &hdr(StreamId::Audio, 1, seq),
                &p.encode().unwrap(),
            )
            .unwrap(),
        );
        seq += 1;
        if let Some(par) = enc.on_data(p).unwrap() {
            datagrams.push(
                seal(
                    &k_h2p(),
                    Direction::HostToPeer,
                    &hdr(StreamId::Audio, 2, seq),
                    &par.encode().unwrap(),
                )
                .unwrap(),
            );
            seq += 1;
        }
    }
    assert_eq!(
        hex::encode(Sha256::digest(&datagrams[0])),
        "b0619cadd62b5d31f18212b55f0c5ece1b15e712afdb01af37ac079633fc2b5a"
    );
    assert_eq!(
        hex::encode(Sha256::digest(&datagrams[4])),
        "2fc379227934d53154a3d528f8ca3f93230977dcf56b0cb89f5e7e29b3330b0c"
    );
    for d in &datagrams {
        assert!(peer.open(StreamId::Audio, d).is_ok());
    }
    // Replays are dropped and counted.
    for d in &datagrams {
        assert!(peer.open(StreamId::Audio, d).is_err());
    }
    assert_eq!(peer.stats().replay, 5);
}

#[test]
fn replay_window_sequence_from_spec() {
    let mut w = ReplayWindow::new();
    for s in 0..10 {
        assert!(w.accept(s));
    }
    assert!(!w.accept(5));
    assert!(w.accept(10));
    assert!(w.accept(300));
    assert!(!w.accept(44));
    assert!(w.accept(45));
}
