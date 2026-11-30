//! Host role table (SPEC §7): unique roles, host-authoritative assignment, ROLE_DENIED
//! reasons and ROSTER construction.

use std::collections::BTreeMap;

use crate::control::RosterEntry;
use crate::handshake::valid_peer_id;
use crate::limits::{NUM_ROLES, ROLE_NONE};
use crate::wire::truncate_name;

/// ROLE_DENIED reasons.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[repr(u8)]
pub enum DenyReason {
    Taken = 1,
    Invalid = 2,
}

/// Peer states in ROSTER.
pub mod state {
    pub const STANDBY: u8 = 0;
    pub const PLAYING: u8 = 1;
    pub const CALIBRATING: u8 = 2;
}

#[derive(Debug, Clone)]
struct Member {
    role: u8,
    state: u8,
    name: String,
}

/// Peers and their (unique) roles.
#[derive(Debug, Clone, Default)]
pub struct RoleTable {
    members: BTreeMap<u8, Member>,
}

impl RoleTable {
    pub fn new() -> Self {
        Self::default()
    }

    /// Adds an authenticated peer in standby.
    pub fn add_peer(&mut self, peer_id: u8, name: &str) -> bool {
        if !valid_peer_id(peer_id) {
            return false;
        }
        self.members.insert(
            peer_id,
            Member {
                role: ROLE_NONE,
                state: state::STANDBY,
                name: truncate_name(name),
            },
        );
        true
    }

    /// Removes a peer and frees its role.
    pub fn remove_peer(&mut self, peer_id: u8) {
        self.members.remove(&peer_id);
    }

    /// Holder of `role`, if any.
    pub fn holder(&self, role: u8) -> Option<u8> {
        self.members
            .iter()
            .find(|(_, m)| m.role == role)
            .map(|(id, _)| *id)
    }

    /// Role of a peer (`0xFF` = standby).
    pub fn role_of(&self, peer_id: u8) -> Option<u8> {
        self.members.get(&peer_id).map(|m| m.role)
    }

    /// Handles ROLE_REQUEST: `0xFF` = any free (lowest index). Returns the assigned role.
    pub fn request(&mut self, peer_id: u8, role: u8) -> Result<u8, DenyReason> {
        if !self.members.contains_key(&peer_id) {
            return Err(DenyReason::Invalid);
        }
        let want = if role == ROLE_NONE {
            (0..NUM_ROLES as u8)
                .find(|r| self.holder(*r).map_or(true, |h| h == peer_id))
                .ok_or(DenyReason::Taken)?
        } else if usize::from(role) < NUM_ROLES {
            if self.holder(role).is_some_and(|h| h != peer_id) {
                return Err(DenyReason::Taken);
            }
            role
        } else {
            return Err(DenyReason::Invalid);
        };
        if let Some(m) = self.members.get_mut(&peer_id) {
            m.role = want;
        }
        Ok(want)
    }

    /// Host-side assignment to standby.
    pub fn set_standby(&mut self, peer_id: u8) {
        if let Some(m) = self.members.get_mut(&peer_id) {
            m.role = ROLE_NONE;
            m.state = state::STANDBY;
        }
    }

    pub fn set_state(&mut self, peer_id: u8, st: u8) {
        if let Some(m) = self.members.get_mut(&peer_id) {
            m.state = st.min(state::CALIBRATING);
        }
    }

    /// A peer holds role 3 (LFE).
    pub fn lfe_present(&self) -> bool {
        self.holder(3).is_some()
    }

    /// Assigned roles in role-index order (calibration slot order, §13).
    pub fn assigned_roles(&self) -> Vec<(u8, u8)> {
        (0..NUM_ROLES as u8)
            .filter_map(|r| self.holder(r).map(|p| (r, p)))
            .collect()
    }

    /// ROSTER entries.
    pub fn roster(&self) -> Vec<RosterEntry> {
        self.members
            .iter()
            .map(|(id, m)| RosterEntry {
                peer_id: *id,
                role: m.role,
                state: m.state,
                name: m.name.clone(),
            })
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn unique_roles() {
        let mut t = RoleTable::new();
        assert!(t.add_peer(1, "a"));
        assert!(t.add_peer(2, "b"));
        assert!(!t.add_peer(7, "x"));
        assert_eq!(t.request(1, 3), Ok(3));
        assert_eq!(t.request(2, 3), Err(DenyReason::Taken));
        assert_eq!(t.request(2, 9), Err(DenyReason::Invalid));
        assert_eq!(t.request(2, ROLE_NONE), Ok(0));
        assert_eq!(t.request(1, 3), Ok(3), "re-request own role");
        assert!(t.lfe_present());
        assert_eq!(t.assigned_roles(), vec![(0, 2), (3, 1)]);
        t.remove_peer(1);
        assert!(!t.lfe_present());
        assert_eq!(t.request(9, 0), Err(DenyReason::Invalid));
        let r = t.roster();
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].role, 0);
        t.set_standby(2);
        assert_eq!(t.role_of(2), Some(ROLE_NONE));
        for id in 1..=6 {
            t.add_peer(id, "p");
            t.request(id, ROLE_NONE).ok();
        }
        assert_eq!(t.assigned_roles().len(), 6);
        assert!(t.add_peer(6, &"n".repeat(40)));
        assert_eq!(
            t.roster()
                .iter()
                .find(|e| e.peer_id == 6)
                .map(|e| e.name.len()),
            Some(32)
        );
    }
}
