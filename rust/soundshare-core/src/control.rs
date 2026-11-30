//! Control messages (stream 0x01, TCP 5010, encrypted), SPEC §7. Plaintext sizes are exact;
//! types 0x80-0xFE are ignorable extensions; unknown types below 0x80 are a protocol error.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use crate::audio::Mode;
use crate::envelope::Direction;
use crate::error::{Error, Result};
use crate::handshake::valid_peer_id;
use crate::limits::{
    CAL_MAX_SLOTS, CROSSOVER_HZ, MAX_PEERS, NUM_ROLES, PLAYOUT_DELAY_MS_MAX, PLAYOUT_DELAY_MS_MIN,
    ROLE_NONE, ROLE_OFFSET_US_MAX, ROLE_OFFSET_US_MIN, SAMPLE_RATE,
};
use crate::wire::{Reader, Writer};

pub const MSG_SESSION_CONFIG: u8 = 0x10;
pub const MSG_ROLE_REQUEST: u8 = 0x11;
pub const MSG_ROLE_ASSIGN: u8 = 0x12;
pub const MSG_STREAM_START: u8 = 0x13;
pub const MSG_STREAM_STOP: u8 = 0x14;
pub const MSG_ROLE_DENIED: u8 = 0x15;
pub const MSG_ROSTER: u8 = 0x16;
pub const MSG_TELEMETRY: u8 = 0x20;
pub const MSG_CAL_ARM: u8 = 0x30;
pub const MSG_CAL_REPORT: u8 = 0x32;
pub const MSG_CAL_RESULT: u8 = 0x33;
pub const MSG_CAL_ABORT: u8 = 0x34;
pub const MSG_CAL_REQUEST: u8 = 0x35;
pub const MSG_KEEPALIVE: u8 = 0x40;
pub const MSG_BYE: u8 = 0x7E;

/// BYE reason 3: protocol error.
pub const BYE_PROTOCOL_ERROR: u8 = 3;

/// STREAM_START plausibility (SPEC §11.2.4, peer side, no wire change). Once the clock is
/// locked, `start_pts_us > peer_now_us + θ + playout_delay_ms·1000 + 50 000 + 2 000 000` (more
/// than 2 s beyond the §8.1 formula) is invalid: the peer sends `BYE` reason
/// [`BYE_PROTOCOL_ERROR`] and closes (`Error::InvalidState` → `ERR_INVALID_STATE`). Past values
/// are legitimate (late joiners receive an old epoch's `start_pts`), and nothing is checked
/// before the clock locks.
pub fn check_stream_start_plausible(
    start_pts_us: u64,
    peer_now_us: u64,
    theta_us: f64,
    playout_delay_ms: u16,
    clock_locked: bool,
) -> Result<()> {
    if !clock_locked {
        return Ok(());
    }
    if !theta_us.is_finite() {
        return Err(Error::InvalidState("clock offset not finite"));
    }
    let limit = i128::from(peer_now_us)
        .saturating_add(theta_us.round() as i128)
        .saturating_add(i128::from(playout_delay_ms) * 1000)
        .saturating_add(i128::from(crate::limits::STREAM_START_LEAD_US))
        .saturating_add(2_000_000);
    if i128::from(start_pts_us) > limit {
        return Err(Error::InvalidState(
            "STREAM_START more than 2 s in the future",
        ));
    }
    Ok(())
}

/// SESSION_CONFIG (h→p, 12 bytes).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SessionConfig {
    pub sample_rate: u32,
    pub mode: Mode,
    pub playout_delay_ms: u16,
    pub bass_mgmt: bool,
    pub crossover_hz: u16,
    pub upmix: bool,
}

impl SessionConfig {
    pub fn new(mode: Mode, playout_delay_ms: u16, bass_mgmt: bool, upmix: bool) -> Self {
        Self {
            sample_rate: SAMPLE_RATE,
            mode,
            playout_delay_ms,
            bass_mgmt,
            crossover_hz: CROSSOVER_HZ,
            upmix,
        }
    }
}

/// One ROSTER entry.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RosterEntry {
    pub peer_id: u8,
    pub role: u8,
    /// 0 standby, 1 playing, 2 calibrating.
    pub state: u8,
    pub name: String,
}

/// TELEMETRY (p→h, 1 Hz, 42 bytes).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Telemetry {
    pub rtt_us: u32,
    pub offset_us: i64,
    pub offset_sigma_us: u32,
    pub pll_ppm_x100: i32,
    pub buffer_ms: u16,
    pub pkts_received: u32,
    pub fec_recovered: u32,
    pub lost: u32,
    pub late: u32,
    pub auth_fail: u32,
}

/// CAL_REPORT entry.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CalReportEntry {
    pub role: u8,
    pub arrival_host_us: u64,
    pub snr_db_x10: u16,
    /// 0 ok, 1 not found, 2 ambiguous.
    pub status: u8,
}

/// Every v1 control message.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ControlMsg {
    SessionConfig(SessionConfig),
    RoleRequest {
        role: u8,
    },
    RoleAssign {
        role: u8,
        role_offset_us: i32,
    },
    StreamStart {
        stream_epoch: u32,
        start_pts_us: u64,
        mode: Mode,
    },
    StreamStop {
        stream_epoch: u32,
        reason: u8,
    },
    RoleDenied {
        role: u8,
        reason: u8,
    },
    Roster(Vec<RosterEntry>),
    Telemetry(Telemetry),
    CalArm {
        cal_id: u32,
        capture_start_pts_us: u64,
        capture_ms: u16,
        slots: Vec<(u8, u64)>,
    },
    CalReport {
        cal_id: u32,
        entries: Vec<CalReportEntry>,
    },
    CalResult {
        cal_id: u32,
        role_offset_us: i32,
        status: u8,
    },
    CalAbort {
        cal_id: u32,
        reason: u8,
    },
    CalRequest,
    Keepalive {
        mono_us: u64,
    },
    Bye {
        reason: u8,
    },
}

fn role_ok(r: u8) -> bool {
    usize::from(r) < NUM_ROLES
}
fn role_or_none_ok(r: u8) -> bool {
    role_ok(r) || r == ROLE_NONE
}
fn offset_ok(v: i32) -> bool {
    (ROLE_OFFSET_US_MIN..=ROLE_OFFSET_US_MAX).contains(&v)
}
fn check(cond: bool, what: &'static str) -> Result<()> {
    if cond {
        Ok(())
    } else {
        Err(Error::BadField(what))
    }
}
fn flag(v: u8, what: &'static str) -> Result<bool> {
    match v {
        0 => Ok(false),
        1 => Ok(true),
        _ => Err(Error::BadField(what)),
    }
}

impl ControlMsg {
    /// The secure-header `msg_type`.
    pub fn msg_type(&self) -> u8 {
        match self {
            Self::SessionConfig(_) => MSG_SESSION_CONFIG,
            Self::RoleRequest { .. } => MSG_ROLE_REQUEST,
            Self::RoleAssign { .. } => MSG_ROLE_ASSIGN,
            Self::StreamStart { .. } => MSG_STREAM_START,
            Self::StreamStop { .. } => MSG_STREAM_STOP,
            Self::RoleDenied { .. } => MSG_ROLE_DENIED,
            Self::Roster(_) => MSG_ROSTER,
            Self::Telemetry(_) => MSG_TELEMETRY,
            Self::CalArm { .. } => MSG_CAL_ARM,
            Self::CalReport { .. } => MSG_CAL_REPORT,
            Self::CalResult { .. } => MSG_CAL_RESULT,
            Self::CalAbort { .. } => MSG_CAL_ABORT,
            Self::CalRequest => MSG_CAL_REQUEST,
            Self::Keepalive { .. } => MSG_KEEPALIVE,
            Self::Bye { .. } => MSG_BYE,
        }
    }

    /// Allowed direction(s): `None` = either.
    pub fn direction(msg_type: u8) -> Option<Option<Direction>> {
        use Direction::{HostToPeer as H, PeerToHost as P};
        Some(match msg_type {
            MSG_SESSION_CONFIG | MSG_ROLE_ASSIGN | MSG_STREAM_START | MSG_STREAM_STOP
            | MSG_ROLE_DENIED | MSG_ROSTER | MSG_CAL_ARM | MSG_CAL_RESULT => Some(H),
            MSG_ROLE_REQUEST | MSG_TELEMETRY | MSG_CAL_REPORT | MSG_CAL_REQUEST => Some(P),
            MSG_CAL_ABORT | MSG_KEEPALIVE | MSG_BYE => None,
            _ => return None,
        })
    }

    /// Encodes the plaintext (payload only; the type goes in the secure header). Values are
    /// validated with the same rules as [`ControlMsg::parse`].
    pub fn encode(&self) -> Result<Vec<u8>> {
        let mut w = Writer::new();
        match self {
            Self::SessionConfig(c) => {
                w.u32(c.sample_rate)
                    .u8(c.mode as u8)
                    .u16(c.playout_delay_ms)
                    .u8(u8::from(c.bass_mgmt))
                    .u16(c.crossover_hz)
                    .u8(u8::from(c.upmix))
                    .u8(0);
            }
            Self::RoleRequest { role } => {
                w.u8(*role);
            }
            Self::RoleAssign {
                role,
                role_offset_us,
            } => {
                w.u8(*role).i32(*role_offset_us);
            }
            Self::StreamStart {
                stream_epoch,
                start_pts_us,
                mode,
            } => {
                w.u32(*stream_epoch).u64(*start_pts_us).u8(*mode as u8);
            }
            Self::StreamStop {
                stream_epoch,
                reason,
            } => {
                w.u32(*stream_epoch).u8(*reason);
            }
            Self::RoleDenied { role, reason } => {
                w.u8(*role).u8(*reason);
            }
            Self::Roster(entries) => {
                w.u8(u8::try_from(entries.len()).map_err(|_| Error::BadField("roster count"))?);
                for e in entries {
                    w.u8(e.peer_id).u8(e.role).u8(e.state);
                    w.name(&e.name)?;
                }
            }
            Self::Telemetry(t) => {
                w.u32(t.rtt_us)
                    .i64(t.offset_us)
                    .u32(t.offset_sigma_us)
                    .i32(t.pll_ppm_x100)
                    .u16(t.buffer_ms)
                    .u32(t.pkts_received)
                    .u32(t.fec_recovered)
                    .u32(t.lost)
                    .u32(t.late)
                    .u32(t.auth_fail);
            }
            Self::CalArm {
                cal_id,
                capture_start_pts_us,
                capture_ms,
                slots,
            } => {
                w.u32(*cal_id)
                    .u64(*capture_start_pts_us)
                    .u16(*capture_ms)
                    .u8(u8::try_from(slots.len()).map_err(|_| Error::BadField("slot_count"))?);
                for (role, pts) in slots {
                    w.u8(*role).u64(*pts);
                }
            }
            Self::CalReport { cal_id, entries } => {
                w.u32(*cal_id)
                    .u8(u8::try_from(entries.len()).map_err(|_| Error::BadField("slot_count"))?);
                for e in entries {
                    w.u8(e.role)
                        .u64(e.arrival_host_us)
                        .u16(e.snr_db_x10)
                        .u8(e.status);
                }
            }
            Self::CalResult {
                cal_id,
                role_offset_us,
                status,
            } => {
                w.u32(*cal_id).i32(*role_offset_us).u8(*status);
            }
            Self::CalAbort { cal_id, reason } => {
                w.u32(*cal_id).u8(*reason);
            }
            Self::CalRequest => {
                w.u32(0);
            }
            Self::Keepalive { mono_us } => {
                w.u64(*mono_us);
            }
            Self::Bye { reason } => {
                w.u8(*reason);
            }
        }
        let v = w.into_vec();
        // Self-check: never emit something our own parser would reject.
        Self::parse_any(self.msg_type(), &v)?;
        Ok(v)
    }

    /// Parses a received control plaintext. `received_dir` is the direction it travelled.
    /// `Ok(None)` = ignorable extension (0x80-0xFE). Every error closes the connection.
    pub fn parse(received_dir: Direction, msg_type: u8, pt: &[u8]) -> Result<Option<Self>> {
        if (0x80..=0xFE).contains(&msg_type) {
            return Ok(None);
        }
        match Self::direction(msg_type) {
            None => return Err(Error::BadType(msg_type)),
            Some(Some(d)) if d != received_dir => return Err(Error::BadType(msg_type)),
            _ => {}
        }
        Self::parse_any(msg_type, pt).map(Some)
    }

    fn parse_any(msg_type: u8, pt: &[u8]) -> Result<Self> {
        let mut r = Reader::new(pt);
        let msg = match msg_type {
            MSG_SESSION_CONFIG => {
                let sample_rate = r.u32()?;
                check(sample_rate == SAMPLE_RATE, "sample_rate")?;
                let mode = Mode::from_u8(r.u8()?).ok_or(Error::BadField("mode"))?;
                let playout_delay_ms = r.u16()?;
                check(
                    (PLAYOUT_DELAY_MS_MIN..=PLAYOUT_DELAY_MS_MAX).contains(&playout_delay_ms),
                    "playout_delay_ms",
                )?;
                let bass_mgmt = flag(r.u8()?, "bass_mgmt")?;
                let crossover_hz = r.u16()?;
                check(crossover_hz == CROSSOVER_HZ, "crossover_hz")?;
                let upmix = flag(r.u8()?, "upmix")?;
                let _reserved = r.u8()?;
                Self::SessionConfig(SessionConfig {
                    sample_rate,
                    mode,
                    playout_delay_ms,
                    bass_mgmt,
                    crossover_hz,
                    upmix,
                })
            }
            MSG_ROLE_REQUEST => {
                let role = r.u8()?;
                check(role_or_none_ok(role), "role")?;
                Self::RoleRequest { role }
            }
            MSG_ROLE_ASSIGN => {
                let role = r.u8()?;
                check(role_or_none_ok(role), "role")?;
                let role_offset_us = r.i32()?;
                check(offset_ok(role_offset_us), "role_offset_us")?;
                Self::RoleAssign {
                    role,
                    role_offset_us,
                }
            }
            MSG_STREAM_START => {
                let stream_epoch = r.u32()?;
                check(stream_epoch >= 1, "stream_epoch")?;
                let start_pts_us = r.u64()?;
                let mode = Mode::from_u8(r.u8()?).ok_or(Error::BadField("mode"))?;
                Self::StreamStart {
                    stream_epoch,
                    start_pts_us,
                    mode,
                }
            }
            MSG_STREAM_STOP => {
                let stream_epoch = r.u32()?;
                let reason = r.u8()?;
                check(reason <= 3, "reason")?;
                Self::StreamStop {
                    stream_epoch,
                    reason,
                }
            }
            MSG_ROLE_DENIED => {
                let role = r.u8()?;
                check(role_or_none_ok(role), "role")?;
                let reason = r.u8()?;
                check((1..=2).contains(&reason), "reason")?;
                Self::RoleDenied { role, reason }
            }
            MSG_ROSTER => {
                let count = usize::from(r.u8()?);
                check(count <= MAX_PEERS, "count")?;
                let mut entries = Vec::with_capacity(count);
                for _ in 0..count {
                    let peer_id = r.u8()?;
                    check(valid_peer_id(peer_id), "peer_id")?;
                    let role = r.u8()?;
                    check(role_or_none_ok(role), "role")?;
                    let state = r.u8()?;
                    check(state <= 2, "state")?;
                    let name = r.name()?;
                    entries.push(RosterEntry {
                        peer_id,
                        role,
                        state,
                        name,
                    });
                }
                Self::Roster(entries)
            }
            MSG_TELEMETRY => Self::Telemetry(Telemetry {
                rtt_us: r.u32()?,
                offset_us: r.i64()?,
                offset_sigma_us: r.u32()?,
                pll_ppm_x100: r.i32()?,
                buffer_ms: r.u16()?,
                pkts_received: r.u32()?,
                fec_recovered: r.u32()?,
                lost: r.u32()?,
                late: r.u32()?,
                auth_fail: r.u32()?,
            }),
            MSG_CAL_ARM => {
                let cal_id = r.u32()?;
                let capture_start_pts_us = r.u64()?;
                let capture_ms = r.u16()?;
                let n = usize::from(r.u8()?);
                check((1..=CAL_MAX_SLOTS).contains(&n), "slot_count")?;
                check(usize::from(capture_ms) == 500 * (n + 1), "capture_ms")?;
                let mut slots = Vec::with_capacity(n);
                for _ in 0..n {
                    let role = r.u8()?;
                    check(role_ok(role), "role")?;
                    slots.push((role, r.u64()?));
                }
                Self::CalArm {
                    cal_id,
                    capture_start_pts_us,
                    capture_ms,
                    slots,
                }
            }
            MSG_CAL_REPORT => {
                let cal_id = r.u32()?;
                let n = usize::from(r.u8()?);
                check((1..=CAL_MAX_SLOTS).contains(&n), "slot_count")?;
                let mut entries = Vec::with_capacity(n);
                for _ in 0..n {
                    let role = r.u8()?;
                    check(role_ok(role), "role")?;
                    let arrival_host_us = r.u64()?;
                    let snr_db_x10 = r.u16()?;
                    let status = r.u8()?;
                    check(status <= 2, "status")?;
                    entries.push(CalReportEntry {
                        role,
                        arrival_host_us,
                        snr_db_x10,
                        status,
                    });
                }
                Self::CalReport { cal_id, entries }
            }
            MSG_CAL_RESULT => {
                let cal_id = r.u32()?;
                let role_offset_us = r.i32()?;
                check(offset_ok(role_offset_us), "role_offset_us")?;
                let status = r.u8()?;
                check(status <= 1, "status")?;
                Self::CalResult {
                    cal_id,
                    role_offset_us,
                    status,
                }
            }
            MSG_CAL_ABORT => {
                let cal_id = r.u32()?;
                let reason = r.u8()?;
                check((1..=4).contains(&reason), "reason")?;
                Self::CalAbort { cal_id, reason }
            }
            MSG_CAL_REQUEST => {
                let _reserved = r.u32()?;
                Self::CalRequest
            }
            MSG_KEEPALIVE => Self::Keepalive { mono_us: r.u64()? },
            MSG_BYE => {
                let reason = r.u8()?;
                check(reason <= 3, "reason")?;
                Self::Bye { reason }
            }
            other => return Err(Error::BadType(other)),
        };
        r.finish()?;
        Ok(msg)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;
    use Direction::{HostToPeer as H, PeerToHost as P};

    fn all_samples() -> Vec<(Direction, ControlMsg, usize)> {
        vec![
            (
                H,
                ControlMsg::SessionConfig(SessionConfig::new(Mode::Pcm16, 150, true, false)),
                12,
            ),
            (P, ControlMsg::RoleRequest { role: 0xFF }, 1),
            (
                H,
                ControlMsg::RoleAssign {
                    role: 3,
                    role_offset_us: -100_000,
                },
                5,
            ),
            (
                H,
                ControlMsg::StreamStart {
                    stream_epoch: 1,
                    start_pts_us: 9_000_150_000,
                    mode: Mode::Flac24,
                },
                13,
            ),
            (
                H,
                ControlMsg::StreamStop {
                    stream_epoch: 1,
                    reason: 3,
                },
                5,
            ),
            (H, ControlMsg::RoleDenied { role: 2, reason: 1 }, 2),
            (H, ControlMsg::Roster(vec![]), 1),
            (
                H,
                ControlMsg::Roster(
                    (1..=6)
                        .map(|i| RosterEntry {
                            peer_id: i,
                            role: i - 1,
                            state: 1,
                            name: "x".repeat(32),
                        })
                        .collect(),
                ),
                217,
            ),
            (P, ControlMsg::Telemetry(Telemetry::default()), 42),
            (
                H,
                ControlMsg::CalArm {
                    cal_id: 9,
                    capture_start_pts_us: 10_000_000_000,
                    capture_ms: 3500,
                    slots: (0..6)
                        .map(|r| (r, 10_000_500_000 + 500_000 * u64::from(r)))
                        .collect(),
                },
                15 + 54,
            ),
            (
                P,
                ControlMsg::CalReport {
                    cal_id: 9,
                    entries: vec![CalReportEntry {
                        role: 0,
                        arrival_host_us: 1,
                        snr_db_x10: 300,
                        status: 0,
                    }],
                },
                17,
            ),
            (
                H,
                ControlMsg::CalResult {
                    cal_id: 9,
                    role_offset_us: 4000,
                    status: 0,
                },
                9,
            ),
            (
                P,
                ControlMsg::CalAbort {
                    cal_id: 9,
                    reason: 4,
                },
                5,
            ),
            (P, ControlMsg::CalRequest, 4),
            (H, ControlMsg::Keepalive { mono_us: 77 }, 8),
            (P, ControlMsg::Bye { reason: 0 }, 1),
        ]
    }

    #[test]
    fn stream_start_plausibility() {
        let now = 5_000_000_000u64;
        let theta = 4_000_002_998.0;
        // §8.1 formula value: host_now + 150 ms + 50 ms.
        let formula = now + 4_000_002_998 + 150_000 + 50_000;
        assert!(check_stream_start_plausible(formula, now, theta, 150, true).is_ok());
        assert!(check_stream_start_plausible(formula + 2_000_000, now, theta, 150, true).is_ok());
        let e =
            check_stream_start_plausible(formula + 2_000_001, now, theta, 150, true).unwrap_err();
        assert_eq!(e.code(), crate::error::code::ERR_INVALID_STATE);
        // Past values are fine; nothing is checked before lock.
        assert!(check_stream_start_plausible(0, now, theta, 150, true).is_ok());
        assert!(check_stream_start_plausible(u64::MAX, now, theta, 150, false).is_ok());
        assert!(check_stream_start_plausible(u64::MAX, now, theta, 500, true).is_err());
        assert!(check_stream_start_plausible(formula, u64::MAX, f64::MAX, 500, true).is_ok());
        assert!(check_stream_start_plausible(formula, now, f64::NAN, 150, true).is_err());
        assert_eq!(BYE_PROTOCOL_ERROR, 3);
        assert!(ControlMsg::parse(Direction::PeerToHost, MSG_BYE, &[BYE_PROTOCOL_ERROR]).is_ok());
    }

    #[test]
    fn tv3_session_config_plaintext() {
        let m = ControlMsg::SessionConfig(SessionConfig::new(Mode::Pcm16, 150, true, false));
        assert_eq!(hex::encode(m.encode().unwrap()), "0000bb8001009601008c0000");
    }

    #[test]
    fn roundtrip_exact_sizes_and_truncation() {
        for (dir, msg, size) in all_samples() {
            let pt = msg.encode().unwrap();
            assert_eq!(pt.len(), size, "{msg:?}");
            assert_eq!(
                ControlMsg::parse(dir, msg.msg_type(), &pt)
                    .unwrap()
                    .unwrap(),
                msg
            );
            for n in 0..pt.len() {
                assert!(
                    ControlMsg::parse(dir, msg.msg_type(), &pt[..n]).is_err(),
                    "{msg:?} truncated {n}"
                );
            }
            let mut long = pt.clone();
            long.push(0);
            assert!(
                ControlMsg::parse(dir, msg.msg_type(), &long).is_err(),
                "{msg:?} oversized"
            );
        }
    }

    #[test]
    fn unknown_types_and_directions() {
        assert_eq!(ControlMsg::parse(H, 0x80, &[1, 2, 3]).unwrap(), None);
        assert_eq!(ControlMsg::parse(P, 0xFE, &[]).unwrap(), None);
        assert!(ControlMsg::parse(H, 0x7F, &[]).is_err());
        assert!(ControlMsg::parse(H, 0x00, &[]).is_err());
        assert!(ControlMsg::parse(H, 0xFF, &[]).is_err());
        assert!(ControlMsg::parse(H, 0x31, &[]).is_err());
        // Wrong direction is a protocol error.
        assert!(ControlMsg::parse(
            P,
            MSG_SESSION_CONFIG,
            &hex::decode("0000bb8001009601008c0000").unwrap()
        )
        .is_err());
        assert!(ControlMsg::parse(H, MSG_ROLE_REQUEST, &[0]).is_err());
        // Either direction.
        assert!(ControlMsg::parse(H, MSG_BYE, &[1]).is_ok());
        assert!(ControlMsg::parse(P, MSG_BYE, &[1]).is_ok());
    }

    #[test]
    fn field_ranges_rejected() {
        let good = hex::decode("0000bb8001009601008c0000").unwrap();
        for (off, val) in [
            (2usize, 0xacu8),
            (4, 0),
            (4, 5),
            (5, 0x02),
            (6, 0x3b),
            (7, 2),
            (9, 0x8d),
            (10, 2),
        ] {
            let mut m = good.clone();
            m[off] = val;
            assert!(
                ControlMsg::parse(H, MSG_SESSION_CONFIG, &m).is_err(),
                "off {off}"
            );
        }
        // playout 60 and 500 are fine; 59 and 501 are not.
        for (v, ok) in [
            (60u16, true),
            (500, true),
            (59, false),
            (501, false),
            (0, false),
        ] {
            let mut m = good.clone();
            m[5..7].copy_from_slice(&v.to_be_bytes());
            assert_eq!(
                ControlMsg::parse(H, MSG_SESSION_CONFIG, &m).is_ok(),
                ok,
                "{v}"
            );
        }
        assert!(ControlMsg::parse(P, MSG_ROLE_REQUEST, &[6]).is_err());
        assert!(ControlMsg::parse(H, MSG_ROLE_ASSIGN, &[0, 0, 1, 0x86, 0xa1]).is_err()); // 100001
        assert!(ControlMsg::parse(H, MSG_STREAM_START, &[0; 13]).is_err()); // epoch 0
        assert!(ControlMsg::parse(H, MSG_ROSTER, &[7]).is_err());
        assert!(ControlMsg::parse(H, MSG_ROSTER, &[1, 0, 0, 0, 0]).is_err()); // peer_id 0
        assert!(ControlMsg::parse(H, MSG_ROSTER, &[1, 1, 0, 3, 0]).is_err()); // state 3
        assert!(ControlMsg::parse(H, MSG_ROSTER, &[1, 1, 0, 0, 33]).is_err()); // name too long
        assert!(ControlMsg::parse(H, MSG_ROSTER, &[1, 1, 0, 0, 1, 0xff]).is_err()); // bad UTF-8
                                                                                    // CAL_ARM with capture_ms ≠ 500 × (n + 1).
        let mut arm = ControlMsg::CalArm {
            cal_id: 1,
            capture_start_pts_us: 0,
            capture_ms: 1000,
            slots: vec![(0, 0)],
        }
        .encode()
        .unwrap();
        arm[12..14].copy_from_slice(&1500u16.to_be_bytes());
        assert!(ControlMsg::parse(H, MSG_CAL_ARM, &arm).is_err());
        assert!(ControlMsg::CalArm {
            cal_id: 1,
            capture_start_pts_us: 0,
            capture_ms: 1000,
            slots: vec![],
        }
        .encode()
        .is_err());
    }
}
