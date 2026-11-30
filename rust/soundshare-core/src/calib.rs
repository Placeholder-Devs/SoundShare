//! Calibration pieces needed in Phase 1 (SPEC §13): the 2–16 kHz log-sweep chirp (TV9), the
//! capture/slot schedule arithmetic (TV11) and the host-side offset computation. The FFT
//! matched-filter analysis on the calibrator is Phase 3.

use crate::error::{Error, Result};
use crate::limits::{
    CAL_ARM_LEAD_US, CAL_MAX_SLOTS, CAL_OFFSET_MAX_US, CAL_REPORT_TIMEOUT_US, CAL_SILENCE_PRE_US,
    CAL_SLOT_US, CAL_WINDOW_POST_US, CAL_WINDOW_PRE_US,
};

/// Chirp length: T = 100 ms at 48 kHz.
pub const CHIRP_SAMPLES: usize = 4800;
/// Raised-cosine fade length (5 ms).
pub const CHIRP_FADE: usize = 240;
pub const CHIRP_F0: f64 = 2_000.0;
pub const CHIRP_F1: f64 = 16_000.0;
pub const CHIRP_AMP: f64 = 0.5;

fn chirp_window(n: usize) -> f64 {
    use core::f64::consts::PI;
    if n < CHIRP_FADE {
        0.5 * (1.0 - (PI * n as f64 / CHIRP_FADE as f64).cos())
    } else if n >= CHIRP_SAMPLES - CHIRP_FADE {
        0.5 * (1.0 - (PI * (CHIRP_SAMPLES - 1 - n) as f64 / CHIRP_FADE as f64).cos())
    } else {
        1.0
    }
}

/// `x(n) = 0.5·w(n)·sin(2π·f0·K·(e^{t/K} − 1))`, `t = n/48000`, `K = T/ln(f1/f0)`, with
/// 240-sample raised-cosine fade-in (`0.5(1 − cos(πn/240))`) and the mirrored fade-out.
pub fn chirp() -> Vec<f64> {
    let t_total = CHIRP_SAMPLES as f64 / 48_000.0;
    let k = t_total / (CHIRP_F1 / CHIRP_F0).ln();
    (0..CHIRP_SAMPLES)
        .map(|n| {
            let t = n as f64 / 48_000.0;
            let phase = 2.0 * core::f64::consts::PI * CHIRP_F0 * k * ((t / k).exp() - 1.0);
            CHIRP_AMP * chirp_window(n) * phase.sin()
        })
        .collect()
}

/// Integer chirp at the session depth (§13): `round_half_to_even(x(n)·(2^(bits−1) − 1))`,
/// clamped to the signed range (16-bit: ·32767; 24-bit: ·8388607). Other depths → empty.
pub fn chirp_int(bits: u32) -> Vec<i32> {
    if bits != 16 && bits != 24 {
        return Vec::new();
    }
    let (lo, hi) = crate::pcm::sample_range(bits);
    let scale = f64::from(hi);
    chirp()
        .iter()
        .map(|x| ((x * scale).round_ties_even() as i64).clamp(i64::from(lo), i64::from(hi)) as i32)
        .collect()
}

/// The 16-bit integer chirp in S16BE (TV9 hash input).
pub fn chirp_s16be() -> Vec<u8> {
    chirp_int(16)
        .iter()
        .flat_map(|&v| (v as i16).to_be_bytes())
        .collect()
}

/// Host calibration schedule for `N` slots.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CalSchedule {
    pub capture_start_pts_us: u64,
    /// `500 × (N + 1)`.
    pub capture_ms: u16,
    /// `capture_start + 500 000 × (i + 1)`.
    pub chirp_pts_us: Vec<u64>,
    /// `[capture_start − 200 ms, capture_start + capture_ms)`.
    pub silence_us: (u64, u64),
    /// Analysis windows `[chirp − 50 ms, chirp + 350 ms)`.
    pub windows_us: Vec<(u64, u64)>,
    /// No CAL_REPORT by this time → CAL_ABORT timeout.
    pub report_deadline_us: u64,
}

impl CalSchedule {
    /// Schedule from an explicit capture start.
    pub fn from_start(capture_start_pts_us: u64, slot_count: usize) -> Result<Self> {
        if !(1..=CAL_MAX_SLOTS).contains(&slot_count) {
            return Err(Error::InvalidArg("slot_count must be 1..6"));
        }
        let capture_us = CAL_SLOT_US * (slot_count as u64 + 1);
        let s = capture_start_pts_us;
        // `capture_start_pts_us` may come off the wire (CAL_ARM). The report deadline is the
        // largest value computed below, so one checked sum bounds every other one.
        let report_deadline_us = s
            .checked_add(capture_us + CAL_REPORT_TIMEOUT_US)
            .ok_or(Error::InvalidArg("capture_start_pts_us out of range"))?;
        let chirp_pts_us: Vec<u64> = (0..slot_count as u64)
            .map(|i| s + CAL_SLOT_US * (i + 1))
            .collect();
        let windows_us = chirp_pts_us
            .iter()
            .map(|&c| (c.saturating_sub(CAL_WINDOW_PRE_US), c + CAL_WINDOW_POST_US))
            .collect();
        Ok(Self {
            capture_start_pts_us: s,
            capture_ms: u16::try_from(capture_us / 1000)
                .map_err(|_| Error::Internal("capture_ms"))?,
            chirp_pts_us,
            silence_us: (s.saturating_sub(CAL_SILENCE_PRE_US), s + capture_us),
            windows_us,
            report_deadline_us,
        })
    }

    /// Schedule starting `1.5 s` after `host_now_us`.
    pub fn new(host_now_us: u64, slot_count: usize) -> Result<Self> {
        let start = host_now_us
            .checked_add(CAL_ARM_LEAD_US)
            .ok_or(Error::InvalidArg("host_now_us out of range"))?;
        Self::from_start(start, slot_count)
    }

    /// Is `pts` inside the forced-silence window?
    pub fn in_silence(&self, pts_us: u64) -> bool {
        (self.silence_us.0..self.silence_us.1).contains(&pts_us)
    }
}

/// One slot's input to [`compute_offsets`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SlotInput {
    pub chirp_pts_us: u64,
    /// `Some(arrival_host_us)` for status ok, `None` for failed slots.
    pub arrival_host_us: Option<u64>,
    pub old_offset_us: i32,
}

/// One slot's result: the new total offset and CAL_RESULT status (0 applied, 1 unchanged).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SlotResult {
    pub role_offset_us: i32,
    pub status: u8,
}

/// Per-slot timing error `e_i = arrival_i − chirp_pts_i`, or `None` when the slot failed, the
/// arrival is unrepresentable, or it lies outside the slot's §13 analysis window
/// `[chirp − 50 ms, chirp + 350 ms)`. Computed in i128: `arrival_host_us` comes off the wire.
fn slot_error_us(s: &SlotInput) -> Option<i64> {
    let a = i128::from(s.arrival_host_us?);
    let e = a - i128::from(s.chirp_pts_us);
    let lo = -i128::from(CAL_WINDOW_PRE_US);
    let hi = i128::from(CAL_WINDOW_POST_US);
    if e < lo || e >= hi {
        return None;
    }
    i64::try_from(e).ok()
}

/// §13 host result: `e_i = arrival_i − chirp_pts_i`; over ok slots `delta_i = max_j(e_j) − e_i`,
/// `new_i = old_i + delta_i`, then `new_i −= min_k(new_k)` and clamp to [0, 100 000]. A
/// constant mic latency adds equally to every `e_i` and cancels in `delta_i`.
///
/// Slots whose arrival is missing, unrepresentable or outside their analysis window get
/// status 1 and keep their old offset. All intermediate values are bounded: `e_i` lies in
/// [−50 000, 350 000) µs and `old_i` is an `i32`, so the i64 arithmetic cannot overflow.
pub fn compute_offsets(slots: &[SlotInput]) -> Vec<SlotResult> {
    let e: Vec<Option<i64>> = slots.iter().map(slot_error_us).collect();
    let Some(max_e) = e.iter().flatten().copied().max() else {
        return slots
            .iter()
            .map(|s| SlotResult {
                role_offset_us: s.old_offset_us,
                status: 1,
            })
            .collect();
    };
    let new: Vec<Option<i64>> = slots
        .iter()
        .zip(&e)
        .map(|(s, e)| e.map(|e| i64::from(s.old_offset_us).saturating_add(max_e.saturating_sub(e))))
        .collect();
    let min_new = new.iter().flatten().copied().min().unwrap_or(0);
    slots
        .iter()
        .zip(&new)
        .map(|(s, n)| match n {
            Some(v) => {
                let clamped = v.saturating_sub(min_new).clamp(0, CAL_OFFSET_MAX_US);
                SlotResult {
                    role_offset_us: i32::try_from(clamped).unwrap_or(0),
                    status: 0,
                }
            }
            None => SlotResult {
                role_offset_us: s.old_offset_us,
                status: 1,
            },
        })
        .collect()
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::excessive_precision
)]
mod tests {
    use super::*;
    use sha2::{Digest, Sha256};

    /// TV9 (tolerance 1e-9 on samples, exact hash).
    #[test]
    fn tv9_chirp() {
        let x = chirp();
        let want = [
            5.5445872239427682e-06,
            4.2851210770756798e-05,
            0.00013635799569419591,
            0.0002968698295164268,
        ];
        for (i, w) in want.iter().enumerate() {
            assert!((x[i + 1] - w).abs() < 1e-9, "x[{}] = {:e}", i + 1, x[i + 1]);
        }
        assert!((x[2400] - -0.39018305349088783).abs() < 1e-9);
        let c24 = chirp_int(24);
        assert_eq!(c24.len(), 4800);
        assert_eq!(c24[2400], (x[2400] * 8_388_607.0).round_ties_even() as i32);
        assert!(c24.iter().all(|v| v.abs() <= 8_388_607 / 2 + 1));
        assert!(chirp_int(20).is_empty());
        assert_eq!(x[0], 0.0);
        assert_eq!(
            hex::encode(Sha256::digest(chirp_s16be())),
            "004df05259f9a405a7f4965952f1fce4f2cbf9813bc4386f2f49a56f0ac6753b"
        );
    }

    /// TV11: schedule arithmetic for N = 6.
    #[test]
    fn tv11_schedule() {
        let s = CalSchedule::from_start(10_000_000_000, 6).unwrap();
        assert_eq!(s.capture_ms, 3500);
        assert_eq!(
            s.chirp_pts_us,
            vec![
                10_000_500_000,
                10_001_000_000,
                10_001_500_000,
                10_002_000_000,
                10_002_500_000,
                10_003_000_000
            ]
        );
        assert_eq!(s.silence_us, (9_999_800_000, 10_003_500_000));
        assert_eq!(
            s.windows_us,
            vec![
                (10_000_450_000, 10_000_850_000),
                (10_000_950_000, 10_001_350_000),
                (10_001_450_000, 10_001_850_000),
                (10_001_950_000, 10_002_350_000),
                (10_002_450_000, 10_002_850_000),
                (10_002_950_000, 10_003_350_000),
            ]
        );
        assert_eq!(s.report_deadline_us, 10_008_500_000);
        assert!(s.in_silence(9_999_800_000));
        assert!(!s.in_silence(10_003_500_000));
        // Windows never overlap.
        for w in s.windows_us.windows(2) {
            assert!(w[0].1 <= w[1].0);
        }
        assert_eq!(CalSchedule::new(9_998_500_000, 6).unwrap(), s);
        assert!(CalSchedule::from_start(0, 0).is_err());
        assert!(CalSchedule::from_start(0, 7).is_err());
        assert_eq!(CalSchedule::from_start(0, 1).unwrap().capture_ms, 1000);
        assert!(CalSchedule::from_start(u64::MAX - 1_000, 6).is_err());
        assert!(CalSchedule::new(u64::MAX, 1).is_err());
    }

    #[test]
    fn offsets_cancel_constant_mic_latency() {
        // Speakers with different playback + acoustic lags; any constant L_mic cancels.
        let lags = [12_000i64, 3_000, 7_500, 0, 25_000, 9_999];
        let mut reference = None;
        for l_mic in [0i64, 1_234, 87_000, 250_000] {
            let sched = CalSchedule::from_start(10_000_000_000, 6).unwrap();
            let slots: Vec<SlotInput> = sched
                .chirp_pts_us
                .iter()
                .zip(lags)
                .map(|(&c, lag)| SlotInput {
                    chirp_pts_us: c,
                    arrival_host_us: Some((c as i64 + lag + l_mic) as u64),
                    old_offset_us: 0,
                })
                .collect();
            let r = compute_offsets(&slots);
            // The slowest speaker (lag 25 000) gets 0; others are delayed to match it.
            for (res, lag) in r.iter().zip(lags) {
                assert_eq!(res.status, 0);
                assert_eq!(i64::from(res.role_offset_us), 25_000 - lag);
            }
            match &reference {
                None => reference = Some(r),
                Some(prev) => assert_eq!(prev, &r),
            }
        }
    }

    #[test]
    fn failed_slots_keep_offsets_and_clamp() {
        let slots = [
            SlotInput {
                chirp_pts_us: 1_000_000,
                arrival_host_us: Some(1_000_000),
                old_offset_us: 0,
            },
            SlotInput {
                chirp_pts_us: 1_500_000,
                arrival_host_us: None,
                old_offset_us: 4_000,
            },
            SlotInput {
                chirp_pts_us: 2_000_000,
                arrival_host_us: Some(2_300_000),
                old_offset_us: 0,
            },
        ];
        let r = compute_offsets(&slots);
        assert_eq!(
            r[1],
            SlotResult {
                role_offset_us: 4_000,
                status: 1
            }
        );
        assert_eq!(r[0].role_offset_us, 100_000); // 300 ms clamped to 100 ms
        assert_eq!(r[2].role_offset_us, 0);
        let none = compute_offsets(&[slots[1]]);
        assert_eq!(none[0].status, 1);
    }

    /// Hostile CAL_REPORT arrivals (any u64 is accepted on the wire) never panic or wrap:
    /// unrepresentable or out-of-window slots fail with status 1 and keep their offset.
    #[test]
    fn hostile_arrivals_fail_without_panic() {
        let chirp = 10_000_500_000u64;
        let good = SlotInput {
            chirp_pts_us: 10_001_000_000,
            arrival_host_us: Some(10_001_000_000 + 2_000),
            old_offset_us: 100_000,
        };
        for a in [1u64 << 63, (1u64 << 63) + 12_345, u64::MAX, 0] {
            let bad = SlotInput {
                chirp_pts_us: chirp,
                arrival_host_us: Some(a),
                old_offset_us: -7,
            };
            let r = std::panic::catch_unwind(|| compute_offsets(&[bad, good]));
            let r = r.unwrap_or_else(|_| panic!("panicked for arrival {a:#x}"));
            assert_eq!(
                r[0],
                SlotResult {
                    role_offset_us: -7,
                    status: 1
                },
                "arrival {a:#x}"
            );
            assert_eq!(
                r[1],
                SlotResult {
                    role_offset_us: 0,
                    status: 0
                }
            );
            // Alone, it is the only slot and still fails.
            assert_eq!(compute_offsets(&[bad])[0].status, 1);
        }
        // Window edges: [chirp − 50 ms, chirp + 350 ms).
        let at = |a: u64| SlotInput {
            chirp_pts_us: chirp,
            arrival_host_us: Some(a),
            old_offset_us: 0,
        };
        assert_eq!(compute_offsets(&[at(chirp - 50_000)])[0].status, 0);
        assert_eq!(compute_offsets(&[at(chirp - 50_001)])[0].status, 1);
        assert_eq!(compute_offsets(&[at(chirp + 349_999)])[0].status, 0);
        assert_eq!(compute_offsets(&[at(chirp + 350_000)])[0].status, 1);
        // Extreme chirp times do not overflow either.
        let x = SlotInput {
            chirp_pts_us: u64::MAX,
            arrival_host_us: Some(0),
            old_offset_us: i32::MAX,
        };
        assert_eq!(
            compute_offsets(&[x])[0],
            SlotResult {
                role_offset_us: i32::MAX,
                status: 1
            }
        );
        // Extreme old offsets saturate and clamp.
        let lo = SlotInput {
            chirp_pts_us: chirp,
            arrival_host_us: Some(chirp),
            old_offset_us: i32::MIN,
        };
        let hi = SlotInput {
            chirp_pts_us: chirp,
            arrival_host_us: Some(chirp),
            old_offset_us: i32::MAX,
        };
        let r = compute_offsets(&[lo, hi]);
        assert_eq!(r[0].role_offset_us, 0);
        assert_eq!(r[1].role_offset_us, 100_000);
    }
}
