//! Host-side calibration signal placement (SPEC §13 "Signal", "Silence window"): which stream
//! positions of an epoch carry the chirp of each slot role and which carry forced digital
//! silence, and which packets get the `CAL_SIGNAL` flag. Pure and exact (integer arithmetic).
//!
//! Positions follow §8.1: `pts(p) = start_pts + floor(p·10⁶ / 48 000)`. A sample belongs to a
//! pts interval `[a, b)` iff `a ≤ pts(p) < b`, i.e. `p ∈ [pos_at(a), pos_at(b))`, where
//! `pos_at(t)` is the first position whose pts is ≥ `t`. Each chirp starts at
//! `pos_at(chirp_pts_i)`; chirps are 500 ms = 24 000 samples apart, so the sub-sample rounding
//! is identical for every slot and cancels in the offsets.

use soundshare_core::calib::{chirp_int, CalSchedule, CHIRP_SAMPLES};
use soundshare_core::dsp::chain::RoleOutputs;

/// First stream position whose pts (§8.1) is ≥ `pts_us` (0 if `pts_us ≤ start_pts_us`).
pub fn pos_at(start_pts_us: u64, pts_us: u64) -> u64 {
    let d = u128::from(pts_us.saturating_sub(start_pts_us));
    u64::try_from((d * 48).div_ceil(1000)).unwrap_or(u64::MAX)
}

/// The calibration overlay for one epoch.
#[derive(Debug, Clone)]
pub struct CalInjection {
    /// Forced-silence positions `[p0, p1)` of the §13 silence window.
    pub silence: (u64, u64),
    /// `(role, first chirp position)` per slot, in CAL_ARM order.
    pub chirps: Vec<(u8, u64)>,
    chirp: Vec<i32>,
    /// Packets overlapping `[flag_from, flag_to)` carry `CAL_SIGNAL` (whole packets).
    pub flag_from: u64,
    pub flag_to: u64,
}

impl CalInjection {
    /// `bits` = session depth (16/24); `packet_samples` = the mode's packet boundary (480,
    /// 240 or 512; FLAC fallback packets subdivide 512-sample blocks, so 512 stays a boundary).
    pub fn new(
        start_pts_us: u64,
        sched: &CalSchedule,
        roles: &[u8],
        bits: u32,
        packet_samples: usize,
    ) -> Self {
        let p0 = pos_at(start_pts_us, sched.silence_us.0);
        let p1 = pos_at(start_pts_us, sched.silence_us.1);
        let ps = packet_samples.max(1) as u64;
        Self {
            silence: (p0, p1),
            chirps: roles
                .iter()
                .zip(&sched.chirp_pts_us)
                .map(|(&r, &c)| (r, pos_at(start_pts_us, c)))
                .collect(),
            chirp: chirp_int(bits),
            flag_from: p0 / ps * ps,
            flag_to: p1.div_ceil(ps).saturating_mul(ps),
        }
    }

    /// Overwrites the samples of positions `[base, base + len)` inside the silence window:
    /// exact zero, except each slot role's own chirp (after bass management, no dither).
    pub fn apply(&self, base: u64, outs: &mut RoleOutputs) {
        for (role, samples) in outs.iter_mut().enumerate() {
            let len = samples.len() as u64;
            let lo = base.max(self.silence.0);
            let hi = base.saturating_add(len).min(self.silence.1);
            if lo >= hi {
                continue;
            }
            let chirp_at = self
                .chirps
                .iter()
                .find(|(r, _)| usize::from(*r) == role)
                .map(|c| c.1);
            for p in lo..hi {
                let v = match chirp_at {
                    Some(c) if p >= c && p - c < CHIRP_SAMPLES as u64 => {
                        self.chirp.get((p - c) as usize).copied().unwrap_or(0)
                    }
                    _ => 0,
                };
                if let Some(s) = samples.get_mut((p - base) as usize) {
                    *s = v;
                }
            }
        }
    }

    /// True once every flagged packet has been produced.
    pub fn done(&self, produced: u64) -> bool {
        produced >= self.flag_to
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use soundshare_core::audio::pts_for;

    #[test]
    fn pos_at_is_first_position_with_pts_at_or_after() {
        let start = 9_000_150_000u64;
        for d in [0u64, 1, 20, 21, 22, 500_000, 1_234_567, 3_000_000] {
            let p = pos_at(start, start + d);
            assert!(pts_for(start, p).unwrap() >= start + d, "d={d}");
            if p > 0 {
                assert!(pts_for(start, p - 1).unwrap() < start + d, "d={d}");
            }
        }
        assert_eq!(pos_at(start, start - 5), 0);
    }

    #[test]
    fn overlay_places_chirps_and_silence_exactly() {
        let start = 1_000_000_000u64;
        let sched = CalSchedule::from_start(start + 2_000_000, 3).unwrap();
        let inj = CalInjection::new(start, &sched, &[0, 2, 5], 16, 480);
        let chirp = chirp_int(16);
        let total = pos_at(start, sched.silence_us.1) + 2000;
        let mut outs: RoleOutputs = std::array::from_fn(|_| vec![7i32; total as usize]);
        // Apply in uneven blocks, as the packetizer path does.
        let mut done = 0u64;
        let mut blocks: RoleOutputs = Default::default();
        while done < total {
            let n = 997.min(total - done) as usize;
            let mut blk: RoleOutputs =
                std::array::from_fn(|r| outs[r][done as usize..done as usize + n].to_vec());
            inj.apply(done, &mut blk);
            for (b, o) in blocks.iter_mut().zip(blk) {
                b.extend(o);
            }
            done += n as u64;
        }
        outs = blocks;
        let (p0, p1) = inj.silence;
        for (role, s) in outs.iter().enumerate() {
            for p in 0..total {
                let pts = pts_for(start, p).unwrap();
                let in_window = (sched.silence_us.0..sched.silence_us.1).contains(&pts);
                assert_eq!(in_window, (p0..p1).contains(&p));
                let expect = if !in_window {
                    7
                } else {
                    match inj.chirps.iter().find(|c| usize::from(c.0) == role) {
                        Some(&(_, c)) if p >= c && p - c < 4800 => chirp[(p - c) as usize],
                        _ => 0,
                    }
                };
                assert_eq!(s[p as usize], expect, "role {role} pos {p}");
            }
        }
        // Each chirp starts at the first sample whose pts is ≥ chirp_pts, 24 000 apart.
        for (i, &(_, c)) in inj.chirps.iter().enumerate() {
            assert!(pts_for(start, c).unwrap() >= sched.chirp_pts_us[i]);
            assert!(pts_for(start, c - 1).unwrap() < sched.chirp_pts_us[i]);
        }
        assert_eq!(inj.chirps[1].1 - inj.chirps[0].1, 24_000);
        assert_eq!(inj.flag_from % 480, 0);
        assert_eq!(inj.flag_to % 480, 0);
        assert!(inj.flag_from <= p0 && inj.flag_to >= p1);
        assert!(!inj.done(p1 - 1) && inj.done(inj.flag_to));
    }
}
