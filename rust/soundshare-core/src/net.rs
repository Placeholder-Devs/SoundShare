//! Network policy helpers (pure logic, no sockets): source-address filtering (SPEC §3) and
//! the rate limits of §4, §6.2, §8.5, §10 and §14. Time is injected as monotonic µs.

use std::collections::HashMap;
use std::hash::Hash;
use std::net::{Ipv4Addr, SocketAddrV4};

use crate::limits::{
    DISCOVERY_REPLIES_PER_S_PER_IP, DISCOVERY_REPLIES_PER_S_TOTAL, RATE_WINDOW_US,
    SUBSCRIBE_EXPIRY_US, SUBSCRIBE_PER_S_PER_PEER, TAG_FAIL_IGNORE_US, TAG_FAIL_PER_S_THRESHOLD,
};

/// RFC 1918 (10/8, 172.16/12, 192.168/16), 100.64/10 or 169.254/16 (SPEC §3).
pub fn is_allowed_source(ip: Ipv4Addr) -> bool {
    let o = ip.octets();
    match o {
        [10, ..] => true,
        [172, b, ..] => (16..=31).contains(&b),
        [192, 168, ..] => true,
        [100, b, ..] => (64..=127).contains(&b),
        [169, 254, ..] => true,
        _ => false,
    }
}

/// Fixed-window counter: at most `limit` events per `window_us`.
#[derive(Debug, Clone)]
pub struct WindowLimiter {
    limit: u32,
    window_us: u64,
    start: u64,
    count: u32,
}

impl WindowLimiter {
    pub fn new(limit: u32, window_us: u64) -> Self {
        Self {
            limit,
            window_us: window_us.max(1),
            start: 0,
            count: 0,
        }
    }

    /// Per-second limiter.
    pub fn per_second(limit: u32) -> Self {
        Self::new(limit, RATE_WINDOW_US)
    }

    /// Records an event at `now_us`; `true` if it is within the limit.
    pub fn allow(&mut self, now_us: u64) -> bool {
        if now_us.saturating_sub(self.start) >= self.window_us || now_us < self.start {
            self.start = now_us;
            self.count = 0;
        }
        if self.count < self.limit {
            self.count += 1;
            true
        } else {
            false
        }
    }

    fn idle_since(&self, now_us: u64) -> bool {
        now_us.saturating_sub(self.start) >= self.window_us
    }
}

/// Per-key limiter with a bounded key table (stale keys are evicted first).
#[derive(Debug, Clone)]
pub struct KeyedLimiter<K: Hash + Eq + Clone> {
    limit: u32,
    map: HashMap<K, WindowLimiter>,
    max_keys: usize,
}

impl<K: Hash + Eq + Clone> KeyedLimiter<K> {
    pub fn per_second(limit: u32, max_keys: usize) -> Self {
        Self {
            limit,
            map: HashMap::new(),
            max_keys: max_keys.max(1),
        }
    }

    pub fn allow(&mut self, key: &K, now_us: u64) -> bool {
        if !self.map.contains_key(key) && self.map.len() >= self.max_keys {
            self.map.retain(|_, l| !l.idle_since(now_us));
            if self.map.len() >= self.max_keys {
                return false; // table full of active keys: fail closed
            }
        }
        self.map
            .entry(key.clone())
            .or_insert_with(|| WindowLimiter::per_second(self.limit))
            .allow(now_us)
    }

    pub fn len(&self) -> usize {
        self.map.len()
    }
    pub fn is_empty(&self) -> bool {
        self.map.is_empty()
    }
}

/// Discovery responder limits: 20 replies/s total and 2/s per source IP; private sources only.
#[derive(Debug, Clone)]
pub struct DiscoveryLimiter {
    total: WindowLimiter,
    per_ip: KeyedLimiter<Ipv4Addr>,
}

impl Default for DiscoveryLimiter {
    fn default() -> Self {
        Self {
            total: WindowLimiter::per_second(DISCOVERY_REPLIES_PER_S_TOTAL),
            per_ip: KeyedLimiter::per_second(DISCOVERY_REPLIES_PER_S_PER_IP, 1024),
        }
    }
}

impl DiscoveryLimiter {
    /// `true` if a reply may be sent to `ip` now.
    pub fn allow(&mut self, ip: Ipv4Addr, now_us: u64) -> bool {
        is_allowed_source(ip) && self.per_ip.allow(&ip, now_us) && self.total.allow(now_us)
    }
}

/// Host-side UDP destination of one peer (SPEC §3, §8.5): audio goes to the source `ip:port`
/// of the latest authenticated AUDIO_SUBSCRIBE, whose IP must equal the peer's TCP 5010
/// remote IP; subscribes are capped at 5/s; sending stops 5 s after the last subscribe.
#[derive(Debug, Clone)]
pub struct UdpDestination {
    tcp_ip: Ipv4Addr,
    addr: Option<SocketAddrV4>,
    last_us: u64,
    limiter: WindowLimiter,
}

impl UdpDestination {
    pub fn new(tcp_ip: Ipv4Addr) -> Self {
        Self {
            tcp_ip,
            addr: None,
            last_us: 0,
            limiter: WindowLimiter::per_second(SUBSCRIBE_PER_S_PER_PEER),
        }
    }

    /// Records an authenticated AUDIO_SUBSCRIBE from `src`. `false` = ignored (IP mismatch or
    /// rate limited).
    pub fn on_subscribe(&mut self, src: SocketAddrV4, now_us: u64) -> bool {
        if *src.ip() != self.tcp_ip || !self.limiter.allow(now_us) {
            return false;
        }
        self.addr = Some(src);
        self.last_us = now_us;
        true
    }

    /// Where to send right now, if the subscription is live.
    pub fn target(&self, now_us: u64) -> Option<SocketAddrV4> {
        self.addr
            .filter(|_| now_us.saturating_sub(self.last_us) < SUBSCRIBE_EXPIRY_US)
    }

    /// Datagrams from any other IP than the peer's TCP IP are dropped (SPEC §3).
    pub fn source_ok(&self, ip: Ipv4Addr) -> bool {
        ip == self.tcp_ip
    }
}

#[derive(Debug, Clone)]
struct FailState {
    window: WindowLimiter,
    ignore_until: u64,
}

/// More than 100 tag failures in 1 s from one IP → ignore that IP for 30 s (SPEC §6.2).
#[derive(Debug, Clone, Default)]
pub struct TagFailGuard {
    map: HashMap<Ipv4Addr, FailState>,
}

impl TagFailGuard {
    const MAX_KEYS: usize = 1024;

    /// Should datagrams from `ip` be ignored right now?
    pub fn is_ignored(&self, ip: Ipv4Addr, now_us: u64) -> bool {
        self.map.get(&ip).is_some_and(|s| now_us < s.ignore_until)
    }

    /// Records one tag failure.
    pub fn record_failure(&mut self, ip: Ipv4Addr, now_us: u64) {
        if !self.map.contains_key(&ip) && self.map.len() >= Self::MAX_KEYS {
            self.map
                .retain(|_, s| now_us < s.ignore_until || !s.window.idle_since(now_us));
            if self.map.len() >= Self::MAX_KEYS {
                return;
            }
        }
        let s = self.map.entry(ip).or_insert_with(|| FailState {
            window: WindowLimiter::per_second(TAG_FAIL_PER_S_THRESHOLD),
            ignore_until: 0,
        });
        if !s.window.allow(now_us) {
            s.ignore_until = now_us.saturating_add(TAG_FAIL_IGNORE_US);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn private_ranges() {
        for ok in [
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.255",
            "192.168.1.20",
            "100.64.0.1",
            "100.127.1.1",
            "169.254.3.4",
        ] {
            assert!(
                is_allowed_source(ok.parse().unwrap_or(Ipv4Addr::UNSPECIFIED)),
                "{ok}"
            );
        }
        for bad in [
            "8.8.8.8",
            "172.15.0.1",
            "172.32.0.1",
            "100.63.0.1",
            "100.128.0.1",
            "127.0.0.1",
            "0.0.0.0",
            "255.255.255.255",
            "224.0.0.1",
            "192.169.0.1",
        ] {
            assert!(
                !is_allowed_source(bad.parse().unwrap_or(Ipv4Addr::UNSPECIFIED)),
                "{bad}"
            );
        }
    }

    #[test]
    fn window_and_keyed_limits() {
        let mut w = WindowLimiter::per_second(50);
        let allowed = (0..100).filter(|i| w.allow(1_000 + i * 1_000)).count();
        assert_eq!(allowed, 50);
        assert!(w.allow(1_001_000));
        let mut k = KeyedLimiter::per_second(5, 2);
        assert_eq!((0..10).filter(|_| k.allow(&1u8, 0)).count(), 5);
        assert!(k.allow(&2u8, 0));
        assert!(!k.allow(&3u8, 10), "full table of active keys fails closed");
        assert!(k.allow(&3u8, 2_000_000), "stale keys are evicted");
    }

    #[test]
    fn discovery_limits() {
        let mut d = DiscoveryLimiter::default();
        let a: Ipv4Addr = Ipv4Addr::new(192, 168, 1, 2);
        assert!(d.allow(a, 0));
        assert!(d.allow(a, 1));
        assert!(!d.allow(a, 2), "2/s per IP");
        assert!(!d.allow(Ipv4Addr::new(8, 8, 8, 8), 3));
        let mut total = 2;
        for i in 3..40u8 {
            if d.allow(Ipv4Addr::new(10, 0, 0, i), 4) {
                total += 1;
            }
        }
        assert_eq!(total, 20, "20/s total");
    }

    #[test]
    fn udp_destination_rules() {
        let tcp = Ipv4Addr::new(192, 168, 1, 7);
        let mut d = UdpDestination::new(tcp);
        assert_eq!(d.target(0), None);
        assert!(!d.on_subscribe(SocketAddrV4::new(Ipv4Addr::new(192, 168, 1, 8), 4000), 0));
        assert!(d.on_subscribe(SocketAddrV4::new(tcp, 4000), 10));
        assert_eq!(d.target(10 + 4_999_999), Some(SocketAddrV4::new(tcp, 4000)));
        assert_eq!(
            d.target(10 + 5_000_000),
            None,
            "stops 5 s after the last subscribe"
        );
        for i in 0..4 {
            assert!(d.on_subscribe(SocketAddrV4::new(tcp, 4001 + i), 20 + u64::from(i)));
        }
        assert!(!d.on_subscribe(SocketAddrV4::new(tcp, 5000), 30), "5/s cap");
        assert_eq!(d.target(31), Some(SocketAddrV4::new(tcp, 4004)));
        assert!(d.source_ok(tcp) && !d.source_ok(Ipv4Addr::new(10, 0, 0, 1)));
    }

    #[test]
    fn tag_fail_guard() {
        let mut g = TagFailGuard::default();
        let ip = Ipv4Addr::new(10, 1, 1, 1);
        for i in 0..100 {
            g.record_failure(ip, i);
        }
        assert!(!g.is_ignored(ip, 200));
        g.record_failure(ip, 300);
        assert!(g.is_ignored(ip, 301));
        assert!(g.is_ignored(ip, 300 + 29_999_999));
        assert!(!g.is_ignored(ip, 300 + 30_000_000));
    }
}
