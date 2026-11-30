//! TCP 5010: accept loop (SPEC §14: polled, never a blocking `accept()` forever), the SPAKE2
//! handshake driven by core's `HostHandshake` under core's `PairingPolicy` (§5), then the
//! encrypted control session (§7) with 2 s KEEPALIVE and a 10 s read timeout (§5.5).

use std::io::{ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, Shutdown, TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use rand_core::OsRng;
use soundshare_core::clock::ClockResponder;
use soundshare_core::control::{ControlMsg, BYE_PROTOCOL_ERROR, MSG_CAL_REQUEST};
use soundshare_core::envelope::{Direction, SecureChannel, Side, StreamId};
use soundshare_core::error::AuthFailReason;
use soundshare_core::handshake::{auth_fail_frame, Established, FrameDecoder, HostHandshake};
use soundshare_core::limits::{
    HANDSHAKE_TIMEOUT_US, KEEPALIVE_INTERVAL_US, POST_AUTH_READ_TIMEOUT_US, ROLE_NONE,
};
use soundshare_core::net::UdpDestination;
use soundshare_core::pairing::AcceptDecision;
use soundshare_core::wire::display_safe_name;

use super::{lock, role_name, Peer, PeerUdp, Shared};
use crate::sys::{mono_us, set_keepalive};

pub(super) fn accept_loop(sh: &Arc<Shared>, listener: &TcpListener) {
    let mut last_tick = 0u64;
    while sh.running() {
        // §13 report deadline, checked every 50 ms.
        let now = mono_us();
        if now.saturating_sub(last_tick) >= 50_000 {
            last_tick = now;
            sh.state().cal_tick(now);
        }
        match listener.accept() {
            Ok((stream, addr)) => {
                let accept_us = mono_us();
                let IpAddr::V4(ip) = addr.ip() else {
                    continue; // IPv4 only (§3); dropping closes it.
                };
                if !sh.source_allowed(ip) {
                    continue; // §3: non-private source → close immediately.
                }
                let pip = sh.policy_ip(ip);
                let decision = sh.state().policy.on_accept(pip, accept_us);
                if decision == AcceptDecision::Close {
                    // Banned IP or handshake cap (§5.5): accept and immediately close.
                    let _ = stream.shutdown(Shutdown::Both);
                    continue;
                }
                let s = sh.clone();
                let spawned = std::thread::Builder::new()
                    .name("ss51-peer".into())
                    .spawn(move || connection(&s, stream, ip, pip, accept_us));
                if spawned.is_err() {
                    sh.state().policy.handshake_ended(pip);
                }
            }
            Err(e) if e.kind() == ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(5));
            }
            Err(e) if e.kind() == ErrorKind::Interrupted => {}
            Err(e) => {
                log::warn!("accept failed: {e}");
                std::thread::sleep(Duration::from_millis(100));
            }
        }
    }
}

/// Handshake read slice (see `read_frame`).
const HANDSHAKE_POLL_US: u64 = 50_000;

enum ReadErr {
    Timeout,
    Closed,
    Protocol,
}

/// Reads one frame body before `deadline_us`.
fn read_frame(
    stream: &mut TcpStream,
    dec: &mut FrameDecoder,
    deadline_us: u64,
) -> Result<Vec<u8>, ReadErr> {
    let mut buf = [0u8; 4096];
    loop {
        match dec.next_frame() {
            Ok(Some(f)) => return Ok(f),
            Ok(None) => {}
            Err(_) => return Err(ReadErr::Protocol),
        }
        let now = mono_us();
        if now >= deadline_us {
            return Err(ReadErr::Timeout);
        }
        // Wait in slices of at most 50 ms and re-check the deadline. A single 5 s
        // SO_RCVTIMEO sleeps on the kernel timer wheel, whose granularity at that range is
        // ~512 ms (up to ~12.5 % late): the 5 s handshake timeout then fired 0.2-0.5 s late.
        let left = Duration::from_micros((deadline_us - now).clamp(1_000, HANDSHAKE_POLL_US));
        let _ = stream.set_read_timeout(Some(left));
        match stream.read(&mut buf) {
            Ok(0) => return Err(ReadErr::Closed),
            Ok(n) => {
                if dec.push(&buf[..n]).is_err() {
                    return Err(ReadErr::Protocol);
                }
            }
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
            Err(e) if e.kind() == ErrorKind::Interrupted => {}
            Err(_) => return Err(ReadErr::Closed),
        }
    }
}

fn fail(stream: &mut TcpStream, reason: AuthFailReason) {
    let _ = stream.write_all(&auth_fail_frame(reason));
    let _ = stream.shutdown(Shutdown::Both);
}

fn read_err_reason(e: ReadErr) -> Option<AuthFailReason> {
    match e {
        ReadErr::Timeout => Some(AuthFailReason::Timeout),
        ReadErr::Protocol => Some(AuthFailReason::Malformed),
        ReadErr::Closed => None,
    }
}

/// §5.3 handshake (host = SPAKE2 side B). Returns the session and the frame decoder (which may
/// already hold post-auth bytes).
fn handshake(
    sh: &Shared,
    stream: &mut TcpStream,
    ip: Ipv4Addr,
    pip: Ipv4Addr,
    accept_us: u64,
) -> Option<(Established, FrameDecoder)> {
    let deadline = accept_us.saturating_add(HANDSHAKE_TIMEOUT_US);
    let mut hs = {
        let st = sh.state();
        HostHandshake::new(
            st.policy.session_id(),
            sh.cfg.host_caps,
            &sh.cfg.name,
            st.policy.code(),
        )
        .ok()?
    };
    let mut dec = FrameDecoder::new();
    let abort = |stream: &mut TcpStream, e: ReadErr| match read_err_reason(e) {
        Some(r) => fail(stream, r),
        None => {
            let _ = stream.shutdown(Shutdown::Both);
        }
    };

    let ch = match read_frame(stream, &mut dec, deadline) {
        Ok(b) => b,
        Err(e) => {
            abort(stream, e);
            return None;
        }
    };
    if let Err(r) = hs.on_client_hello(&ch) {
        fail(stream, r);
        return None;
    }
    // BUSY (6 peers) or NOT_PAIRING, only once a CLIENT_HELLO has been parsed (§5.5).
    let peer_id = match sh.state().policy.reserve_peer_id() {
        Ok(id) => id,
        Err(r) => {
            fail(stream, r);
            return None;
        }
    };
    let release = |sh: &Shared| sh.state().policy.release_peer_id(peer_id);
    let sh_frame = match hs.server_hello_frame(peer_id, &mut OsRng) {
        Ok(f) => f,
        Err(r) => {
            release(sh);
            fail(stream, r);
            return None;
        }
    };
    if stream.write_all(&sh_frame).is_err() {
        release(sh);
        return None;
    }
    let ca = match read_frame(stream, &mut dec, deadline) {
        Ok(b) => b,
        Err(e) => {
            release(sh);
            abort(stream, e);
            return None;
        }
    };
    match hs.on_client_auth(&ca) {
        Ok((sa_frame, est)) => {
            if mono_us() > deadline {
                release(sh);
                fail(stream, AuthFailReason::Timeout);
                return None;
            }
            if stream.write_all(&sa_frame).is_err() {
                release(sh);
                return None;
            }
            if !sh.state().policy.mark_authenticated(peer_id) {
                release(sh);
                let _ = stream.shutdown(Shutdown::Both);
                return None;
            }
            Some((est, dec))
        }
        Err(r) => {
            let mut st = sh.state();
            if r == AuthFailReason::BadMac {
                // One failed online guess (§5.1): counts for the code and for the IP.
                let out = st.policy.on_confirm_failure(pip, mono_us(), &mut OsRng);
                st.auth_failures += 1;
                st.event(format!("pairing failed from {ip} (wrong code)"));
                if out.rotated {
                    st.code_rotations += 1;
                    st.event("pairing code rotated after 5 failed attempts".into());
                }
                if out.banned {
                    st.event(format!("{ip} banned for 60 s after 3 failed attempts"));
                }
            }
            st.policy.release_peer_id(peer_id);
            drop(st);
            fail(stream, r);
            None
        }
    }
}

fn connection(sh: &Arc<Shared>, mut stream: TcpStream, ip: Ipv4Addr, pip: Ipv4Addr, t0: u64) {
    let _ = stream.set_nonblocking(false);
    let _ = stream.set_nodelay(true);
    set_keepalive(&stream);
    let _ = stream.set_write_timeout(Some(Duration::from_secs(2)));
    let res = handshake(sh, &mut stream, ip, pip, t0);
    // Exactly once for every `Proceed` (core contract).
    sh.state().policy.handshake_ended(pip);
    let Some((est, dec)) = res else { return };
    if let Err(e) = session(sh, stream, ip, est, dec) {
        log::debug!("session ended: {e}");
    }
}

fn session(
    sh: &Arc<Shared>,
    stream: TcpStream,
    ip: Ipv4Addr,
    est: Established,
    mut dec: FrameDecoder,
) -> std::io::Result<()> {
    let chan = SecureChannel::from_established(Side::Host, &est)
        .map_err(|e| std::io::Error::other(e.to_string()))?;
    let id = est.peer_id;
    let name = display_safe_name(&est.remote_name);
    let mut reader = stream.try_clone()?;
    let peer = Arc::new(Peer {
        id,
        ip,
        name: name.clone(),
        caps: est.remote_caps,
        kind: est.peer_device_kind,
        chan: Mutex::new(chan),
        writer: Mutex::new(stream),
        udp: Mutex::new(PeerUdp {
            dest: UdpDestination::new(ip),
            clock: ClockResponder::default(),
        }),
        telemetry: Mutex::new(None),
        closing: AtomicBool::new(false),
        audio_sent: AtomicU64::new(0),
        role_offset_us: AtomicI32::new(0),
    });

    // Registration and the §7 post-auth sequence happen under the state lock, so no stream
    // start/stop or roster change can interleave: SESSION_CONFIG, ROLE_ASSIGN, ROSTER, then
    // STREAM_START if streaming.
    {
        let mut st = sh.state();
        st.peers.insert(id, peer.clone());
        st.roles.add_peer(id, &name);
        let mut role = ROLE_NONE;
        if let Some(&r) = st.remembered.get(&name) {
            if r != ROLE_NONE && st.roles.holder(r).is_none() && st.roles.request(id, r).is_ok() {
                role = r;
            }
        }
        peer.send(&ControlMsg::SessionConfig(st.session));
        peer.send(&ControlMsg::RoleAssign {
            role,
            role_offset_us: 0,
        });
        st.event(format!(
            "peer {id} ({name}) joined from {ip} as {}",
            role_name(role)
        ));
        st.broadcast_roster();
        if let Some(s) = st.stream {
            peer.send(&ControlMsg::StreamStart {
                stream_epoch: s.epoch,
                start_pts_us: s.start_pts_us,
                mode: s.mode,
            });
        }
    }

    let _ = reader.set_read_timeout(Some(Duration::from_millis(200)));
    let mut last_rx = mono_us();
    let mut last_ka = 0u64;
    let mut buf = [0u8; 4096];
    let why = 'outer: loop {
        loop {
            match dec.next_frame() {
                Ok(Some(body)) => {
                    last_rx = mono_us();
                    if let Err(why) = handle_frame(sh, &peer, &body) {
                        break 'outer why;
                    }
                }
                Ok(None) => break,
                Err(_) => {
                    // §5.2: a frame outside 1..4096 is a protocol error.
                    peer.send(&ControlMsg::Bye {
                        reason: BYE_PROTOCOL_ERROR,
                    });
                    break 'outer "bad frame";
                }
            }
        }
        if !sh.running() {
            break "host shutdown";
        }
        if peer.closing.load(Ordering::SeqCst) {
            break "closed";
        }
        let now = mono_us();
        if now.saturating_sub(last_ka) >= KEEPALIVE_INTERVAL_US {
            last_ka = now;
            if !peer.send(&ControlMsg::Keepalive { mono_us: now }) {
                break "write failed";
            }
        }
        if now.saturating_sub(last_rx) > POST_AUTH_READ_TIMEOUT_US {
            break "timeout (no data for 10 s)";
        }
        match reader.read(&mut buf) {
            Ok(0) => break "connection closed",
            Ok(n) => {
                if dec.push(&buf[..n]).is_err() {
                    break "bad frame";
                }
            }
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
            Err(e) if e.kind() == ErrorKind::Interrupted => {}
            Err(_) => break "read error",
        }
    };
    peer.close();
    sh.remove_peer(id, why);
    Ok(())
}

/// Handles one post-auth frame. `Err` closes the connection.
fn handle_frame(sh: &Shared, peer: &Arc<Peer>, body: &[u8]) -> Result<(), &'static str> {
    // §6.3: TCP seq must be exactly the next one; any error is fatal on TCP.
    let opened = lock(&peer.chan)
        .open(StreamId::Ctrl, body)
        .map_err(|_| "bad envelope")?;
    let msg = match ControlMsg::parse(Direction::PeerToHost, opened.msg_type, &opened.plaintext) {
        Ok(Some(m)) => m,
        Ok(None) => return Ok(()), // 0x80-0xFE extension: ignored (§7)
        Err(_) => {
            peer.send(&ControlMsg::Bye {
                reason: BYE_PROTOCOL_ERROR,
            });
            return Err("protocol error");
        }
    };
    match msg {
        ControlMsg::RoleRequest { role } => {
            let mut st = sh.state();
            let before = st.roles.role_of(peer.id);
            match st.roles.request(peer.id, role) {
                Ok(r) => {
                    if before != Some(r) {
                        st.cal_roles_changed();
                    }
                    st.remembered.insert(peer.name.clone(), r);
                    peer.send(&ControlMsg::RoleAssign {
                        role: r,
                        role_offset_us: peer.role_offset_us.load(Ordering::Relaxed),
                    });
                    st.event(format!("peer {} took {}", peer.id, role_name(r)));
                    st.broadcast_roster();
                }
                Err(d) => {
                    peer.send(&ControlMsg::RoleDenied {
                        role,
                        reason: d as u8,
                    });
                }
            }
        }
        ControlMsg::Telemetry(t) => *lock(&peer.telemetry) = Some(t),
        ControlMsg::Keepalive { .. } => {}
        ControlMsg::Bye { .. } => return Err("peer said BYE"),
        ControlMsg::CalRequest => {
            // §13: answer CAL_ARM (this peer holds the mic) or CAL_ABORT (busy, no mic, no
            // stream). A busy reply carries cal_id 0: the request has no cal_id of its own.
            debug_assert_eq!(opened.msg_type, MSG_CAL_REQUEST);
            let mut st = sh.state();
            if let Err(reason) = st.cal_start(peer.id, mono_us()) {
                peer.send(&ControlMsg::CalAbort { cal_id: 0, reason });
                st.event(format!(
                    "calibration request from peer {} refused (reason {reason})",
                    peer.id
                ));
            }
        }
        ControlMsg::CalReport { cal_id, entries } => {
            sh.state().cal_report(peer.id, cal_id, &entries);
        }
        ControlMsg::CalAbort { cal_id, reason } => {
            sh.state().cal_peer_abort(peer.id, cal_id, reason);
        }
        _ => {
            // Every other type is h→p only; ControlMsg::parse already rejected it.
        }
    }
    Ok(())
}
