//! Peer discovery client (SPEC §4): 3 probe rounds 300 ms apart to the limited broadcast and
//! each private interface's directed broadcast, then listen until the timeout. Replies are
//! untrusted hints, parsed by core; the peer later connects to the reply's UDP source address.

use std::collections::HashSet;
use std::net::{Ipv4Addr, SocketAddr, SocketAddrV4, UdpSocket};
use std::os::unix::io::AsRawFd;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use std::time::{Duration, Instant};

use soundshare_core::discovery::{Reply, REQUEST_V1};
use soundshare_core::limits::{PORT_DISCOVERY, PROTO_VER, UDP_RECV_BUF};

use crate::events::{Event, EventSink, DISCOVERED_TOO_NEW, DISCOVERED_TOO_OLD};

const ROUNDS: u32 = 3;
const ROUND_GAP: Duration = Duration::from_millis(300);

/// Turns a parsed reply into the `onDiscovered` event (incompatible versions are flagged in the
/// name with a prefix that `filter_name` can never produce, SPEC §4 "MUST list as incompatible").
pub fn reply_event(src: Ipv4Addr, r: &Reply) -> Event {
    let (pairing, name) = match r.proto_ver.cmp(&PROTO_VER) {
        core::cmp::Ordering::Equal => (r.pairing, r.name.clone()),
        core::cmp::Ordering::Greater => (false, format!("{DISCOVERED_TOO_NEW}{}", r.name)),
        core::cmp::Ordering::Less => (false, format!("{DISCOVERED_TOO_OLD}{}", r.name)),
    };
    Event::Discovered {
        reply_ip: src.to_string(),
        advertised_ip: r.advertised_ip.to_string(),
        session_id: r.session_id as i32,
        pairing,
        name,
    }
}

/// Runs one scan; returns when `stop` is set or `timeout` elapsed. Socket errors end the scan.
pub fn run_scan(
    sink: Arc<dyn EventSink>,
    net_handle: u64,
    timeout: Duration,
    stop: Arc<AtomicBool>,
) -> std::io::Result<()> {
    run_scan_with(sink, net_handle, timeout, stop, &[], PORT_DISCOVERY)
}

/// [`run_scan`] plus optional unicast probe targets (§4 "optionally a unicast IP") and the
/// destination port (always 5013 in production; tests use an ephemeral host port).
pub fn run_scan_with(
    sink: Arc<dyn EventSink>,
    net_handle: u64,
    timeout: Duration,
    stop: Arc<AtomicBool>,
    unicast: &[Ipv4Addr],
    port: u16,
) -> std::io::Result<()> {
    let sock = UdpSocket::bind(SocketAddrV4::new(Ipv4Addr::UNSPECIFIED, 0))?;
    crate::sys::bind_fd_to_network(net_handle, sock.as_raw_fd())?;
    sock.set_broadcast(true)?;
    sock.set_read_timeout(Some(Duration::from_millis(50)))?;
    let mut targets = vec![Ipv4Addr::BROADCAST];
    for b in crate::sys::directed_broadcasts()
        .into_iter()
        .chain(unicast.iter().copied())
    {
        if !targets.contains(&b) {
            targets.push(b);
        }
    }
    let start = Instant::now();
    let mut rounds_sent = 0;
    let mut next_round = start;
    let mut seen: HashSet<(Ipv4Addr, u32, u8)> = HashSet::new();
    let mut buf = [0u8; UDP_RECV_BUF];
    while !stop.load(Ordering::Acquire) && start.elapsed() < timeout {
        if rounds_sent < ROUNDS && Instant::now() >= next_round {
            for t in &targets {
                let _ = sock.send_to(REQUEST_V1, SocketAddrV4::new(*t, port));
            }
            rounds_sent += 1;
            next_round += ROUND_GAP;
        }
        match sock.recv_from(&mut buf) {
            Ok((n, SocketAddr::V4(src))) => {
                let Some(data) = buf.get(..n) else { continue };
                if !soundshare_core::net::is_allowed_source(*src.ip()) {
                    continue;
                }
                if let Ok(r) = Reply::parse(data) {
                    if seen.insert((*src.ip(), r.session_id, r.proto_ver)) {
                        sink.emit(reply_event(*src.ip(), &r));
                    }
                }
            }
            Ok(_) => {}
            Err(e)
                if matches!(
                    e.kind(),
                    std::io::ErrorKind::WouldBlock
                        | std::io::ErrorKind::TimedOut
                        | std::io::ErrorKind::Interrupted
                ) => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn reply(v: u8) -> Reply {
        Reply {
            proto_ver: v,
            advertised_ip: Ipv4Addr::new(192, 168, 1, 20),
            session_id: 0x1a2b_3c4d,
            pairing: true,
            name: "Desk".into(),
        }
    }

    #[test]
    fn compatible_and_incompatible_replies() {
        let src = Ipv4Addr::new(192, 168, 1, 21);
        match reply_event(src, &reply(1)) {
            Event::Discovered {
                reply_ip,
                advertised_ip,
                session_id,
                pairing,
                name,
            } => {
                assert_eq!(reply_ip, "192.168.1.21");
                assert_eq!(advertised_ip, "192.168.1.20");
                assert_eq!(session_id, 0x1a2b_3c4d);
                assert!(pairing);
                assert_eq!(name, "Desk");
            }
            e => panic!("{e:?}"),
        }
        match reply_event(src, &reply(2)) {
            Event::Discovered { pairing, name, .. } => {
                assert!(!pairing);
                assert_eq!(name, "!new:Desk");
            }
            e => panic!("{e:?}"),
        }
    }
}
