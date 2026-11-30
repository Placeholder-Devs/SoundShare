//! Chooses the LAN IPv4 shown in the TUI and advertised (informationally) in discovery replies
//! (SPEC §4: peers connect to the reply's source address, so this is display only).

use std::net::{IpAddr, Ipv4Addr, UdpSocket};

use soundshare_core::net::is_allowed_source;

/// Source address the kernel would use towards `target` (no packet is sent: UDP `connect` only
/// selects a route).
fn route_source(target: &str) -> Option<Ipv4Addr> {
    let s = UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect(target).ok()?;
    match s.local_addr().ok()?.ip() {
        IpAddr::V4(ip) if !ip.is_unspecified() => Some(ip),
        _ => None,
    }
}

/// The first private (§3 range) source address towards common LAN/default routes, falling back
/// to any non-loopback one, else `0.0.0.0`.
pub fn detect_lan_ip() -> Ipv4Addr {
    let targets = ["192.168.0.1:9", "10.0.0.1:9", "172.16.0.1:9", "8.8.8.8:53"];
    let found: Vec<Ipv4Addr> = targets.iter().filter_map(|t| route_source(t)).collect();
    found
        .iter()
        .copied()
        .find(|ip| is_allowed_source(*ip))
        .or_else(|| found.iter().copied().find(|ip| !ip.is_loopback()))
        .unwrap_or(Ipv4Addr::UNSPECIFIED)
}

#[cfg(test)]
mod tests {
    #[test]
    fn detect_does_not_panic() {
        let _ = super::detect_lan_ip();
    }
}
