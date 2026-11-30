//! AAudio timestamp sanity (SPEC §11.2.4, RA6): a pure plausibility predicate plus the
//! consecutive-rejection counter that requests a stream reopen after 50 rejections (5 s).

/// Consecutive rejections after which the AAudio stream is closed and reopened.
pub const REOPEN_AFTER_REJECTS: u32 = 50;

const SECOND_NS: i64 = 1_000_000_000;
const RATE_MIN_DT_NS: i64 = 50_000_000;
const NOMINAL_HZ: f64 = 48_000.0;
const RATE_TOL: f64 = 0.01;

/// §11.2.4 checks 2-4 (check 1, `AAUDIO_OK`, is the caller's: a failed call has no `ts`).
///
/// - `ts = (framePosition, timeNanos)`; `now_ns` is CLOCK_MONOTONIC taken at the call;
/// - `frames_rendered`: frames handed to the device so far, in the same frame domain as
///   `framePosition`;
/// - `last`: the last *accepted* `(fp0, t0)`.
pub fn aaudio_ts_plausible(
    last: Option<(u64, i64)>,
    ts: (u64, i64),
    now_ns: i64,
    frames_rendered: u64,
) -> bool {
    let (fp, t) = ts;
    // 2. 0 < timeNanos and now − 1 s ≤ timeNanos ≤ now + 1 s.
    if t <= 0 || t < now_ns.saturating_sub(SECOND_NS) || t > now_ns.saturating_add(SECOND_NS) {
        return false;
    }
    // 3. framePosition ≤ frames rendered.
    if fp > frames_rendered {
        return false;
    }
    // 4. Monotonic against the last accepted point, plus the 1 % rate test.
    if let Some((fp0, t0)) = last {
        if fp < fp0 || t <= t0 {
            return false;
        }
        let dt = t - t0;
        let df = fp - fp0;
        if dt >= RATE_MIN_DT_NS && df > 0 {
            let rate = df as f64 / (dt as f64 * 1e-9 * NOMINAL_HZ);
            if !rate.is_finite() || (rate - 1.0).abs() > RATE_TOL {
                return false;
            }
        }
    }
    true
}

/// Outcome of one 100 ms timestamp poll.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TsVerdict {
    /// Pass this timestamp to `Playout::on_timestamp`.
    Accept((u64, i64)),
    /// Rejected: no PLL update this poll.
    Reject,
    /// 50th consecutive rejection: close and reopen the stream (which re-seeds the PLL).
    Reopen,
}

/// Stateful gate around [`aaudio_ts_plausible`].
#[derive(Debug, Default, Clone)]
pub struct TsGate {
    last: Option<(u64, i64)>,
    consecutive: u32,
    rejected_total: u64,
    reopens: u64,
}

impl TsGate {
    pub fn new() -> Self {
        Self::default()
    }

    /// `ts = None` means `AAudioStream_getTimestamp` did not return `AAUDIO_OK` (check 1).
    pub fn check(
        &mut self,
        ts: Option<(u64, i64)>,
        now_ns: i64,
        frames_rendered: u64,
    ) -> TsVerdict {
        let ok = ts.filter(|&t| aaudio_ts_plausible(self.last, t, now_ns, frames_rendered));
        match ok {
            Some(t) => {
                self.last = Some(t);
                self.consecutive = 0;
                TsVerdict::Accept(t)
            }
            None => {
                self.rejected_total = self.rejected_total.saturating_add(1);
                self.consecutive = self.consecutive.saturating_add(1);
                if self.consecutive >= REOPEN_AFTER_REJECTS {
                    self.reset();
                    self.reopens = self.reopens.saturating_add(1);
                    TsVerdict::Reopen
                } else {
                    TsVerdict::Reject
                }
            }
        }
    }

    /// Clears `(fp0, t0)` and the consecutive counter (stream reopened).
    pub fn reset(&mut self) {
        self.last = None;
        self.consecutive = 0;
    }

    pub fn rejected_total(&self) -> u64 {
        self.rejected_total
    }
    pub fn consecutive(&self) -> u32 {
        self.consecutive
    }
    pub fn reopens(&self) -> u64 {
        self.reopens
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const NOW: i64 = 1_000_000_000_000; // 1000 s of uptime

    /// xorshift64* (same generator as the spec harnesses) for ±20 µs jitter.
    struct Rng(u64);
    impl Rng {
        fn uniform(&mut self) -> f64 {
            let mut x = self.0;
            x ^= x >> 12;
            x ^= x << 25;
            x ^= x >> 27;
            self.0 = x;
            (x.wrapping_mul(0x2545_F491_4F6C_DD1D) >> 11) as f64 * (1.0 / (1u64 << 53) as f64)
        }
    }

    #[test]
    fn ra6_rejects_bad_time() {
        // timeNanos = 0.
        assert!(!aaudio_ts_plausible(None, (0, 0), NOW, 10));
        // now + 1.001 s and now − 1.001 s.
        assert!(!aaudio_ts_plausible(
            None,
            (0, NOW + 1_001_000_000),
            NOW,
            10
        ));
        assert!(!aaudio_ts_plausible(
            None,
            (0, NOW - 1_001_000_000),
            NOW,
            10
        ));
        // Edges are inclusive.
        assert!(aaudio_ts_plausible(None, (0, NOW + SECOND_NS), NOW, 10));
        assert!(aaudio_ts_plausible(None, (0, NOW - SECOND_NS), NOW, 10));
    }

    #[test]
    fn ra6_rejects_bad_frames() {
        let last = Some((48_000u64, NOW - 100_000_000));
        // Decreasing framePosition.
        assert!(!aaudio_ts_plausible(last, (47_999, NOW), NOW, 1_000_000));
        // Non-increasing timeNanos.
        assert!(!aaudio_ts_plausible(
            last,
            (52_800, NOW - 100_000_000),
            NOW,
            1_000_000
        ));
        assert!(!aaudio_ts_plausible(
            last,
            (52_800, NOW - 100_000_001),
            NOW,
            1_000_000
        ));
        // framePosition > frames_rendered.
        assert!(!aaudio_ts_plausible(None, (1001, NOW), NOW, 1000));
        assert!(aaudio_ts_plausible(None, (1000, NOW), NOW, 1000));
        // Implied rate +1.5 % over 100 ms.
        assert!(!aaudio_ts_plausible(
            last,
            (48_000 + 4872, NOW),
            NOW,
            1_000_000
        ));
        // +0.9 % is fine.
        assert!(aaudio_ts_plausible(
            last,
            (48_000 + 4843, NOW),
            NOW,
            1_000_000
        ));
    }

    #[test]
    fn ra6_accepts_jittered_48k_sequence_and_stall() {
        let mut g = TsGate::new();
        let mut rng = Rng(0x5353_3531);
        let t0 = NOW;
        for k in 0..600u64 {
            let fp = k * 4800;
            let jitter = ((rng.uniform() * 2.0 - 1.0) * 20_000.0) as i64;
            let t = t0 + (k as i64) * 100_000_000 + jitter;
            let v = g.check(Some((fp, t)), t + 5_000_000, fp + 960);
            assert_eq!(v, TsVerdict::Accept((fp, t)), "k={k}");
        }
        // Device stall: Δframe = 0 with time advancing is allowed.
        let (fp, t) = (599 * 4800, t0 + 599 * 100_000_000 + 100_000_000);
        assert_eq!(
            g.check(Some((fp, t)), t, fp + 960),
            TsVerdict::Accept((fp, t))
        );
        let t2 = t + 100_000_000;
        assert_eq!(
            g.check(Some((fp, t2)), t2, fp + 960),
            TsVerdict::Accept((fp, t2))
        );
        assert_eq!(g.rejected_total(), 0);
    }

    #[test]
    fn ra6_fifty_consecutive_rejections_request_one_reopen() {
        let mut g = TsGate::new();
        assert!(matches!(
            g.check(Some((0, NOW)), NOW, 0),
            TsVerdict::Accept(_)
        ));
        let mut reopens = 0;
        for i in 1..=49 {
            // timeNanos = 0: always rejected.
            assert_eq!(g.check(Some((0, 0)), NOW, 0), TsVerdict::Reject, "i={i}");
        }
        assert_eq!(g.consecutive(), 49);
        if g.check(None, NOW, 0) == TsVerdict::Reopen {
            reopens += 1;
        }
        assert_eq!(reopens, 1);
        assert_eq!(g.reopens(), 1);
        assert_eq!(g.consecutive(), 0);
        // (fp0, t0) was reset: an earlier-than-before timestamp is accepted again.
        assert!(matches!(
            g.check(Some((0, NOW - 10)), NOW, 0),
            TsVerdict::Accept(_)
        ));
        // An accepted timestamp in between restarts the count: 49 + accept + 49 → no reopen.
        let mut g = TsGate::new();
        for _ in 0..49 {
            assert_eq!(g.check(None, NOW, 0), TsVerdict::Reject);
        }
        assert!(matches!(
            g.check(Some((0, NOW)), NOW, 0),
            TsVerdict::Accept(_)
        ));
        for _ in 0..49 {
            assert_eq!(g.check(None, NOW, 0), TsVerdict::Reject);
        }
        assert_eq!(g.reopens(), 0);
    }
}
