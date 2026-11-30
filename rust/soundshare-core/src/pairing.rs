//! Host pairing policy (SPEC §5.1, §5.5, §14): pairing code lifecycle and rotation, online
//! guess limits (5 failures per code → rotate, 3 per IP → 60 s ban), the 2-total / 1-per-IP
//! handshake caps and the 6 peer slots. Time is injected as monotonic µs.

use std::collections::HashMap;
use std::net::Ipv4Addr;

use rand_core::{CryptoRng, RngCore};

use crate::error::AuthFailReason;
use crate::handshake::PairingCode;
use crate::limits::{
    CODE_ROTATE_AFTER_FAILS, IP_BAN_AFTER_FAILS, IP_BAN_US, MAX_HANDSHAKES_PER_IP,
    MAX_HANDSHAKES_TOTAL, MAX_PEERS,
};

/// Draws a non-zero session ID from a CSPRNG.
pub fn new_session_id<R: RngCore + CryptoRng>(rng: &mut R) -> u32 {
    loop {
        let v = rng.next_u32();
        if v != 0 {
            return v;
        }
    }
}

/// What to do with a freshly accepted connection.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum AcceptDecision {
    /// Run the handshake. Call [`PairingPolicy::handshake_ended`] when it ends.
    Proceed,
    /// Close immediately (banned IP or handshake cap reached).
    Close,
}

/// Effect of one failed key confirmation.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct FailureOutcome {
    /// The code rotated (UI must show the new one via `onPairingCode`).
    pub rotated: bool,
    /// The source IP is now banned for 60 s.
    pub banned: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Slot {
    Free,
    Reserved,
    Authenticated,
}

#[derive(Debug, Clone, Copy, Default)]
struct IpState {
    fails: u32,
    banned_until: u64,
}

/// Host-side pairing state for one session.
pub struct PairingPolicy {
    session_id: u32,
    code: PairingCode,
    fails_on_code: u32,
    ips: HashMap<Ipv4Addr, IpState>,
    handshakes: HashMap<Ipv4Addr, usize>,
    slots: [Slot; MAX_PEERS],
    pairing_open: bool,
}

impl PairingPolicy {
    const MAX_IP_ENTRIES: usize = 4096;

    pub fn new<R: RngCore + CryptoRng>(rng: &mut R) -> Self {
        Self::with_code(new_session_id(rng), PairingCode::generate(rng))
    }

    pub fn with_code(session_id: u32, code: PairingCode) -> Self {
        Self {
            session_id: session_id.max(1),
            code,
            fails_on_code: 0,
            ips: HashMap::new(),
            handshakes: HashMap::new(),
            slots: [Slot::Free; MAX_PEERS],
            pairing_open: true,
        }
    }

    pub fn session_id(&self) -> u32 {
        self.session_id
    }
    /// Current code (UI only; never log).
    pub fn code(&self) -> &PairingCode {
        &self.code
    }

    /// New code, same session (on 5 failures or on user request).
    pub fn rotate_code<R: RngCore + CryptoRng>(&mut self, rng: &mut R) -> &PairingCode {
        self.code = PairingCode::generate(rng);
        self.fails_on_code = 0;
        &self.code
    }

    /// Open/close pairing of new peers (closed → AUTH_FAIL NOT_PAIRING).
    pub fn set_pairing_open(&mut self, open: bool) {
        self.pairing_open = open;
    }

    /// Discovery `pairing` flag: open and fewer than 6 authenticated.
    pub fn accepting_new_peers(&self) -> bool {
        self.pairing_open && self.authenticated_count() < MAX_PEERS
    }

    pub fn authenticated_count(&self) -> usize {
        self.slots
            .iter()
            .filter(|s| **s == Slot::Authenticated)
            .count()
    }

    pub fn handshakes_in_progress(&self) -> usize {
        self.handshakes.values().sum()
    }

    /// Is `ip` banned at `now_us`?
    pub fn is_banned(&self, ip: Ipv4Addr, now_us: u64) -> bool {
        self.ips.get(&ip).is_some_and(|s| now_us < s.banned_until)
    }

    /// Admission control on `accept()`.
    pub fn on_accept(&mut self, ip: Ipv4Addr, now_us: u64) -> AcceptDecision {
        if !crate::net::is_allowed_source(ip) || self.is_banned(ip, now_us) {
            return AcceptDecision::Close;
        }
        let per_ip = self.handshakes.get(&ip).copied().unwrap_or(0);
        if self.handshakes_in_progress() >= MAX_HANDSHAKES_TOTAL || per_ip >= MAX_HANDSHAKES_PER_IP
        {
            return AcceptDecision::Close;
        }
        *self.handshakes.entry(ip).or_insert(0) += 1;
        AcceptDecision::Proceed
    }

    /// Must be called exactly once for every `Proceed`, whatever the outcome.
    pub fn handshake_ended(&mut self, ip: Ipv4Addr) {
        if let Some(n) = self.handshakes.get_mut(&ip) {
            *n = n.saturating_sub(1);
            if *n == 0 {
                self.handshakes.remove(&ip);
            }
        }
    }

    /// After CLIENT_HELLO parsed: reserve the lowest free peer ID, or the AUTH_FAIL reason.
    pub fn reserve_peer_id(&mut self) -> Result<u8, AuthFailReason> {
        if !self.pairing_open {
            return Err(AuthFailReason::NotPairing);
        }
        let i = self
            .slots
            .iter()
            .position(|s| *s == Slot::Free)
            .ok_or(AuthFailReason::Busy)?;
        if let Some(s) = self.slots.get_mut(i) {
            *s = Slot::Reserved;
        }
        Ok(i as u8 + 1)
    }

    /// Handshake succeeded for a reserved ID.
    pub fn mark_authenticated(&mut self, peer_id: u8) -> bool {
        match self.slot_mut(peer_id) {
            Some(s) if *s == Slot::Reserved => {
                *s = Slot::Authenticated;
                true
            }
            _ => false,
        }
    }

    /// Frees a slot (handshake failed, TCP closed, or kicked).
    pub fn release_peer_id(&mut self, peer_id: u8) {
        if let Some(s) = self.slot_mut(peer_id) {
            *s = Slot::Free;
        }
    }

    fn slot_mut(&mut self, peer_id: u8) -> Option<&mut Slot> {
        usize::from(peer_id)
            .checked_sub(1)
            .and_then(|i| self.slots.get_mut(i))
    }

    /// Records one failed key confirmation (`AUTH_FAIL BAD_MAC`) from `ip`.
    pub fn on_confirm_failure<R: RngCore + CryptoRng>(
        &mut self,
        ip: Ipv4Addr,
        now_us: u64,
        rng: &mut R,
    ) -> FailureOutcome {
        let mut out = FailureOutcome::default();
        self.fails_on_code = self.fails_on_code.saturating_add(1);
        if self.fails_on_code >= CODE_ROTATE_AFTER_FAILS {
            self.rotate_code(rng);
            out.rotated = true;
        }
        if !self.ips.contains_key(&ip) && self.ips.len() >= Self::MAX_IP_ENTRIES {
            self.ips
                .retain(|_, s| now_us < s.banned_until || s.fails > 0);
        }
        let st = self.ips.entry(ip).or_default();
        if now_us >= st.banned_until && st.banned_until != 0 {
            // Ban expired: start counting afresh.
            *st = IpState::default();
        }
        st.fails = st.fails.saturating_add(1);
        if st.fails >= IP_BAN_AFTER_FAILS {
            st.banned_until = now_us.saturating_add(IP_BAN_US);
            st.fails = 0;
            out.banned = true;
        }
        out
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ip(n: u8) -> Ipv4Addr {
        Ipv4Addr::new(192, 168, 1, n)
    }

    #[test]
    fn handshake_caps() {
        let mut p = PairingPolicy::new(&mut rand_core::OsRng);
        assert_ne!(p.session_id(), 0);
        assert_eq!(p.on_accept(ip(1), 0), AcceptDecision::Proceed);
        assert_eq!(p.on_accept(ip(1), 0), AcceptDecision::Close, "1 per IP");
        assert_eq!(p.on_accept(ip(2), 0), AcceptDecision::Proceed);
        assert_eq!(p.on_accept(ip(3), 0), AcceptDecision::Close, "2 in total");
        p.handshake_ended(ip(1));
        assert_eq!(p.on_accept(ip(3), 0), AcceptDecision::Proceed);
        assert_eq!(p.handshakes_in_progress(), 2);
        assert_eq!(
            p.on_accept(Ipv4Addr::new(8, 8, 8, 8), 0),
            AcceptDecision::Close
        );
    }

    #[test]
    fn peer_slots_and_busy() {
        let mut p = PairingPolicy::with_code(
            7,
            PairingCode::parse("123456").unwrap_or_else(|_| unreachable!()),
        );
        for want in 1..=6u8 {
            let id = p.reserve_peer_id().unwrap_or(0);
            assert_eq!(id, want);
            assert!(p.mark_authenticated(id));
        }
        assert!(!p.accepting_new_peers());
        assert_eq!(
            p.reserve_peer_id(),
            Err(AuthFailReason::Busy),
            "7th peer gets BUSY"
        );
        p.release_peer_id(3);
        assert_eq!(p.reserve_peer_id(), Ok(3));
        assert!(!p.mark_authenticated(9));
        p.set_pairing_open(false);
        p.release_peer_id(3);
        assert_eq!(p.reserve_peer_id(), Err(AuthFailReason::NotPairing));
    }

    #[test]
    fn rotation_after_5_and_ban_after_3() {
        let mut rng = rand_core::OsRng;
        let mut p = PairingPolicy::new(&mut rng);
        let a = ip(10);
        let o1 = p.on_confirm_failure(a, 0, &mut rng);
        let o2 = p.on_confirm_failure(a, 1, &mut rng);
        assert_eq!((o1.banned, o2.banned), (false, false));
        let o3 = p.on_confirm_failure(a, 2, &mut rng);
        assert!(o3.banned && !o3.rotated);
        assert!(p.is_banned(a, 3));
        assert_eq!(p.on_accept(a, 3), AcceptDecision::Close);
        assert!(!p.is_banned(a, 2 + IP_BAN_US));
        let o4 = p.on_confirm_failure(ip(11), 10, &mut rng);
        assert!(!o4.rotated);
        let o5 = p.on_confirm_failure(ip(12), 11, &mut rng);
        assert!(o5.rotated, "5 failures in total rotate the code");
        // Counter restarted with the new code.
        let o6 = p.on_confirm_failure(ip(13), 12, &mut rng);
        assert!(!o6.rotated);
    }
}
