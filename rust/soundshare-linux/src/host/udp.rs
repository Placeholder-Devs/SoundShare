//! UDP 5011 (peer → host `AUDIO_SUBSCRIBE`), 5012 (clock responder) and 5013 (discovery).
//! Every datagram goes through core: `peek_datagram` (size and header rules, §3/§6.4) →
//! known peer + source-IP match (§3) → `SecureChannel::open` (AEAD + replay window, §6.2/§6.3)
//! → core codec. Tag failures feed core's `TagFailGuard` (§6.2), and the per-peer limits are
//! core's `UdpDestination` (subscribe, §8.5) and `ClockResponder` (clock, §10).

use std::net::{SocketAddr, SocketAddrV4, UdpSocket};
use std::sync::atomic::Ordering;
use std::sync::Arc;

use soundshare_core::audio::{AudioSubscribe, MSG_AUDIO_SUBSCRIBE};
use soundshare_core::clock::{ClockReq, ClockResponder, MSG_CLOCK_REQ, MSG_CLOCK_RESP};
use soundshare_core::discovery::{parse_request, Reply};
use soundshare_core::envelope::{peek_datagram, Opened, Side, StreamId};
use soundshare_core::limits::{PROTO_VER, UDP_MAX_DATAGRAM, UDP_RECV_BUF};
use soundshare_core::Error;

use super::{lock, Peer, Shared};
use crate::sys::mono_us;

/// Receives one datagram into the fixed 1500-byte buffer (§3). `None` on timeout/oversize/IPv6.
fn recv(sock: &UdpSocket, buf: &mut [u8; UDP_RECV_BUF]) -> Option<(usize, SocketAddrV4)> {
    match sock.recv_from(buf) {
        Ok((n, SocketAddr::V4(src))) if n <= UDP_MAX_DATAGRAM => Some((n, src)),
        _ => None,
    }
}

/// The authenticated path shared by 5011 and 5012.
fn open_from_peer(
    sh: &Shared,
    stream: StreamId,
    dgram: &[u8],
    src: SocketAddrV4,
    now: u64,
) -> Option<(Arc<Peer>, Opened)> {
    let ip = *src.ip();
    if !sh.source_allowed(ip) {
        return None;
    }
    let peer = {
        let st = sh.state();
        if st.tag_guard.is_ignored(ip, now) {
            return None;
        }
        let hdr = peek_datagram(Side::Host, stream, dgram).ok()?;
        st.peers.get(&hdr.peer_id).cloned()?
    };
    // §3: datagrams from any IP other than the peer's TCP 5010 remote IP are dropped.
    if !lock(&peer.udp).dest.source_ok(ip) || peer.closing.load(Ordering::Relaxed) {
        return None;
    }
    let res = lock(&peer.chan).open(stream, dgram);
    match res {
        Ok(o) => Some((peer, o)),
        Err(Error::BadTag) => {
            sh.state().tag_guard.record_failure(ip, now);
            None
        }
        Err(_) => None, // replay, wrong session/peer, bad type: dropped
    }
}

pub(super) fn audio_loop(sh: &Arc<Shared>, sock: &UdpSocket) {
    let mut buf = [0u8; UDP_RECV_BUF];
    while sh.running() {
        let Some((n, src)) = recv(sock, &mut buf) else {
            continue;
        };
        let now = mono_us();
        let Some((peer, o)) = open_from_peer(sh, StreamId::Audio, &buf[..n], src, now) else {
            continue;
        };
        if o.msg_type == MSG_AUDIO_SUBSCRIBE && AudioSubscribe::parse(&o.plaintext).is_ok() {
            // Latest valid source ip:port, capped at 5/s (core `UdpDestination`).
            lock(&peer.udp).dest.on_subscribe(src, now);
        }
    }
}

pub(super) fn clock_loop(sh: &Arc<Shared>, sock: &UdpSocket) {
    let mut buf = [0u8; UDP_RECV_BUF];
    while sh.running() {
        let Some((n, src)) = recv(sock, &mut buf) else {
            continue;
        };
        // §10: t2 = host receive time, taken at socket read before decryption.
        let t2 = mono_us();
        let Some((peer, o)) = open_from_peer(sh, StreamId::Clock, &buf[..n], src, t2) else {
            continue;
        };
        if o.msg_type != MSG_CLOCK_REQ {
            continue;
        }
        let Ok(req) = ClockReq::parse(&o.plaintext) else {
            continue;
        };
        let Some((t1, t2)) = lock(&peer.udp).clock.accept(&req, t2) else {
            continue; // > 50/s from this peer
        };
        let env = {
            let mut ch = lock(&peer.chan);
            // §10: t3 = host send time, taken immediately before encryption.
            let t3 = mono_us();
            ch.seal(
                StreamId::Clock,
                MSG_CLOCK_RESP,
                &ClockResponder::respond(t1, t2, t3).encode(),
            )
        };
        if let Ok(env) = env {
            let _ = sock.send_to(&env, src);
        }
    }
}

pub(super) fn discovery_loop(sh: &Arc<Shared>, sock: &UdpSocket) {
    let mut buf = [0u8; UDP_RECV_BUF];
    while sh.running() {
        let Some((n, src)) = recv(sock, &mut buf) else {
            continue;
        };
        let ip = *src.ip();
        if !sh.source_allowed(ip) || parse_request(&buf[..n]).is_none() {
            continue; // §4: everything else is ignored silently
        }
        let now = mono_us();
        let reply = {
            let mut st = sh.state();
            let pip = sh.policy_ip(ip);
            if !st.discovery.allow(pip, now) {
                continue; // 20/s total, 2/s per IP
            }
            Reply {
                proto_ver: PROTO_VER, // always the host's own version (D14)
                advertised_ip: sh.cfg.advertised_ip,
                session_id: st.policy.session_id(),
                pairing: st.policy.accepting_new_peers(),
                name: sh.cfg.name.clone(),
            }
            .encode()
        };
        let _ = sock.send_to(reply.as_bytes(), src);
    }
}
