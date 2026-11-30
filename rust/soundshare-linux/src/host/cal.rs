//! Phase 3 calibration coordinator, host side (SPEC §7 CAL_*, §13, §18). One calibration at a
//! time. The schedule is core's `CalSchedule`, the result core's `offsets_from_report` (→
//! `compute_offsets`); the analysis runs on the calibrator peer (core `cal_analysis`, D20).
//! The engine reads the active [`CalPlan`] and injects silence and chirps (`engine.rs`).
//!
//! Lifecycle: `start` (CAL_REQUEST or the TUI `c` command) → CAL_ARM to the calibrator →
//! CAL_REPORT → CAL_RESULT to every slot peer. Every other ending sends CAL_ABORT to the
//! calibrator if it is still connected: report deadline passed (2 timeout), a slot peer left
//! or roles changed, or the stream stopped before the capture ended (4), operator abort (4).

use std::sync::atomic::Ordering;
use std::sync::Arc;

use soundshare_core::cal_analysis::offsets_from_report;
use soundshare_core::calib::CalSchedule;
use soundshare_core::control::{CalReportEntry, ControlMsg};
use soundshare_core::handshake::caps;

use super::{role_name, HostState};

/// CAL_ABORT reasons (§7).
pub mod abort_reason {
    pub const BUSY: u8 = 1;
    pub const TIMEOUT: u8 = 2;
    pub const MIC_ERROR: u8 = 3;
    pub const USER: u8 = 4;
}

/// What the engine needs to inject the calibration signal (all times host pts, µs).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CalPlan {
    pub cal_id: u32,
    /// The stream epoch the plan was scheduled against.
    pub epoch: u32,
    /// Half-open silence window `[capture_start − 200 ms, capture_start + capture_ms)`.
    pub silence_us: (u64, u64),
    /// `(role, chirp_pts_us)` in slot (role-index) order.
    pub chirps: Vec<(u8, u64)>,
}

/// The active calibration.
#[derive(Debug, Clone)]
pub(crate) struct Calibration {
    pub plan: Arc<CalPlan>,
    pub sched: CalSchedule,
    pub calibrator: u8,
    /// `(role, peer_id)` of every slot, as armed.
    pub slot_peers: Vec<(u8, u8)>,
}

/// TUI view of the active calibration.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CalView {
    pub cal_id: u32,
    pub calibrator: u8,
    pub roles: Vec<u8>,
    pub capture_start_us: u64,
    pub capture_end_us: u64,
    pub deadline_us: u64,
}

impl Calibration {
    pub fn view(&self) -> CalView {
        CalView {
            cal_id: self.plan.cal_id,
            calibrator: self.calibrator,
            roles: self.slot_peers.iter().map(|s| s.0).collect(),
            capture_start_us: self.sched.capture_start_pts_us,
            capture_end_us: self.sched.silence_us.1,
            deadline_us: self.sched.report_deadline_us,
        }
    }
}

/// `capture_start = host_now + 1.5 s` (§13), rounded up by < 125 µs onto the epoch's sample
/// grid: `capture_start − start_pts` becomes a multiple of 125 µs (6 samples), so every
/// `chirp_pts_i` (500 ms apart) falls exactly on a sample and the injected chirp starts exactly
/// at its pts (no sub-sample quantization error in the measured offsets).
pub fn aligned_capture_start(host_now_us: u64, start_pts_us: u64) -> u64 {
    let cs = host_now_us.saturating_add(soundshare_core::limits::CAL_ARM_LEAD_US);
    if cs <= start_pts_us {
        return start_pts_us;
    }
    let rem = (cs - start_pts_us) % 125;
    if rem == 0 {
        cs
    } else {
        cs + (125 - rem)
    }
}

impl HostState {
    /// Starts a calibration with `calibrator`'s mic (CAL_REQUEST or the TUI). `Err(reason)`
    /// is the CAL_ABORT reason to answer with.
    pub(crate) fn cal_start(&mut self, calibrator: u8, now_us: u64) -> Result<u32, u8> {
        if self.calibration.is_some() {
            return Err(abort_reason::BUSY);
        }
        let Some(peer) = self.peers.get(&calibrator).cloned() else {
            return Err(abort_reason::MIC_ERROR);
        };
        if peer.caps & caps::MIC_CALIBRATOR == 0 {
            return Err(abort_reason::MIC_ERROR);
        }
        // Chirps ride on the running stream; without one there is nothing to inject into.
        let Some(stream) = self.stream else {
            return Err(abort_reason::BUSY);
        };
        // N = number of assigned roles; slots in role-index order (§13).
        let slot_peers: Vec<(u8, u8)> = self.roles.assigned_roles();
        if slot_peers.is_empty() {
            return Err(abort_reason::BUSY);
        }
        let start = aligned_capture_start(now_us, stream.start_pts_us);
        let Ok(sched) = CalSchedule::from_start(start, slot_peers.len()) else {
            return Err(abort_reason::BUSY);
        };
        let cal_id = self.next_cal_id;
        self.next_cal_id = self.next_cal_id.wrapping_add(1).max(1);
        let chirps: Vec<(u8, u64)> = slot_peers
            .iter()
            .zip(&sched.chirp_pts_us)
            .map(|(&(role, _), &c)| (role, c))
            .collect();
        let arm = ControlMsg::CalArm {
            cal_id,
            capture_start_pts_us: sched.capture_start_pts_us,
            capture_ms: sched.capture_ms,
            slots: chirps.clone(),
        };
        self.calibration = Some(Calibration {
            plan: Arc::new(CalPlan {
                cal_id,
                epoch: stream.epoch,
                silence_us: sched.silence_us,
                chirps,
            }),
            sched,
            calibrator,
            slot_peers: slot_peers.clone(),
        });
        if !peer.send(&arm) {
            self.calibration = None;
            return Err(abort_reason::MIC_ERROR);
        }
        let roles: Vec<&str> = slot_peers.iter().map(|s| role_name(s.0)).collect();
        self.event(format!(
            "calibration #{cal_id} armed: mic = peer {calibrator} ({}), slots {}",
            peer.name,
            roles.join(" ")
        ));
        self.cal_last = None;
        self.broadcast_roster();
        Ok(cal_id)
    }

    /// Ends the active calibration with CAL_ABORT to the calibrator (if still connected).
    pub(crate) fn cal_abort(&mut self, reason: u8, why: &str) {
        let Some(c) = self.calibration.take() else {
            return;
        };
        if let Some(p) = self.peers.get(&c.calibrator).cloned() {
            p.send(&ControlMsg::CalAbort {
                cal_id: c.plan.cal_id,
                reason,
            });
        }
        let line = format!("calibration #{} aborted: {why}", c.plan.cal_id);
        self.event(line.clone());
        self.cal_last = Some(line);
        self.broadcast_roster();
    }

    /// CAL_REPORT from `from`: core computes the new offsets; CAL_RESULT goes to each slot peer.
    pub(crate) fn cal_report(&mut self, from: u8, cal_id: u32, entries: &[CalReportEntry]) {
        let matches = self
            .calibration
            .as_ref()
            .is_some_and(|c| c.calibrator == from && c.plan.cal_id == cal_id);
        if !matches {
            return; // stale, foreign or unsolicited report: ignored
        }
        let Some(c) = self.calibration.take() else {
            return;
        };
        let old: Vec<(u8, i32)> = c
            .slot_peers
            .iter()
            .map(|&(role, pid)| {
                let off = self
                    .peers
                    .get(&pid)
                    .map_or(0, |p| p.role_offset_us.load(Ordering::Relaxed));
                (role, off)
            })
            .collect();
        let results = offsets_from_report(&c.plan.chirps, entries, &old);
        let mut parts = Vec::new();
        for (role, res) in &results {
            let Some(&(_, pid)) = c.slot_peers.iter().find(|s| s.0 == *role) else {
                continue;
            };
            if let Some(p) = self.peers.get(&pid).cloned() {
                if res.status == 0 {
                    p.role_offset_us
                        .store(res.role_offset_us, Ordering::Relaxed);
                }
                p.send(&ControlMsg::CalResult {
                    cal_id,
                    role_offset_us: res.role_offset_us,
                    status: res.status,
                });
            }
            parts.push(if res.status == 0 {
                format!("{} {:+} µs", role_name(*role), res.role_offset_us)
            } else {
                format!(
                    "{} unchanged ({:+} µs, slot failed)",
                    role_name(*role),
                    res.role_offset_us
                )
            });
        }
        self.cal_results = results;
        let line = format!("calibration #{cal_id} done: {}", parts.join(", "));
        self.event(line.clone());
        self.cal_last = Some(line);
        self.broadcast_roster();
    }

    /// CAL_ABORT from the calibrator (mic error, user).
    pub(crate) fn cal_peer_abort(&mut self, from: u8, cal_id: u32, reason: u8) {
        let matches = self
            .calibration
            .as_ref()
            .is_some_and(|c| c.calibrator == from && c.plan.cal_id == cal_id);
        if matches {
            let c = self.calibration.take();
            let id = c.map_or(cal_id, |c| c.plan.cal_id);
            let line = format!("calibration #{id} aborted by the calibrator (reason {reason})");
            self.event(line.clone());
            self.cal_last = Some(line);
            self.broadcast_roster();
        }
    }

    /// Report deadline (§13 Timeout: capture end + 5 s).
    pub(crate) fn cal_tick(&mut self, now_us: u64) {
        let due = self
            .calibration
            .as_ref()
            .is_some_and(|c| now_us >= c.sched.report_deadline_us);
        if due {
            self.cal_abort(abort_reason::TIMEOUT, "no CAL_REPORT by the deadline");
        }
    }

    /// A peer left: the calibrator leaving cancels (nobody left to tell); a slot peer leaving
    /// aborts with reason 4.
    pub(crate) fn cal_peer_left(&mut self, id: u8) {
        let Some(c) = self.calibration.as_ref() else {
            return;
        };
        if c.calibrator == id {
            let c = self.calibration.take();
            let line = format!(
                "calibration #{} cancelled: the calibrator disconnected",
                c.map_or(0, |c| c.plan.cal_id)
            );
            self.event(line.clone());
            self.cal_last = Some(line);
        } else if c.slot_peers.iter().any(|s| s.1 == id) {
            self.cal_abort(abort_reason::USER, "a speaker disconnected");
        }
    }

    /// Roles changed while armed: the slot list is no longer valid.
    pub(crate) fn cal_roles_changed(&mut self) {
        if self.calibration.is_some() {
            self.cal_abort(abort_reason::USER, "speaker roles changed");
        }
    }

    /// The stream stopped or restarted: abort unless the capture already ended.
    pub(crate) fn cal_stream_changed(&mut self, now_us: u64) {
        let before_end = self
            .calibration
            .as_ref()
            .is_some_and(|c| now_us < c.sched.silence_us.1);
        if before_end {
            self.cal_abort(abort_reason::USER, "the stream stopped");
        }
    }

    /// Is `peer` part of the active calibration (ROSTER state 2)?
    pub(crate) fn cal_involves(&self, peer: u8) -> bool {
        self.calibration
            .as_ref()
            .is_some_and(|c| c.calibrator == peer || c.slot_peers.iter().any(|s| s.1 == peer))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn capture_start_is_on_the_sample_grid() {
        let start_pts = 1_000_000_007;
        for now in [
            5_000_000_000u64,
            5_000_000_001,
            5_000_000_124,
            5_000_000_125,
        ] {
            let cs = aligned_capture_start(now, start_pts);
            assert!(cs >= now + 1_500_000 && cs < now + 1_500_000 + 125);
            assert_eq!((cs - start_pts) % 125, 0);
            // 125 µs = 6 samples: every chirp lands exactly on a sample whose pts is exact.
            let p = (cs - start_pts) * 48_000 / 1_000_000;
            assert_eq!(soundshare_core::audio::pts_for(start_pts, p), Some(cs));
        }
    }
}
