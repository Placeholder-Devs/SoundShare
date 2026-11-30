//! Peer (calibrator) side of SPEC §13: the armed capture window, and the checks a
//! `nativeSubmitCalibrationCapture` must pass before core's analyser runs. Pure logic.

use soundshare_core::cal_analysis::host_us_to_local_ns;
use soundshare_core::error::code::*;
use soundshare_core::limits::CAL_MAX_SAMPLES;

/// CAL_ABORT reason 3 (mic error, §7).
pub const ABORT_MIC_ERROR: u8 = 3;

/// One received CAL_ARM, converted to the local clock.
#[derive(Debug, Clone, PartialEq)]
pub struct ArmInfo {
    pub cal_id: u32,
    /// CAL_ARM `(role, chirp_pts_us)` (host time).
    pub slots: Vec<(u8, u64)>,
    /// Local CLOCK_MONOTONIC ns of `capture_start_pts` and of `capture_start + capture_ms`.
    pub start_local_ns: i64,
    pub end_local_ns: i64,
    /// A capture was accepted (or rejected) for this arm: one submission per arm.
    pub consumed: bool,
}

impl ArmInfo {
    /// `None` if θ is unknown/non-finite or the times are not representable.
    pub fn new(
        cal_id: u32,
        capture_start_pts_us: u64,
        capture_ms: u16,
        slots: Vec<(u8, u64)>,
        theta_us: Option<f64>,
    ) -> Option<Self> {
        let theta = theta_us.filter(|t| t.is_finite())?;
        let end_host = capture_start_pts_us.checked_add(u64::from(capture_ms) * 1000)?;
        Some(Self {
            cal_id,
            slots,
            start_local_ns: host_us_to_local_ns(capture_start_pts_us, theta)?,
            end_local_ns: host_us_to_local_ns(end_host, theta)?,
            consumed: false,
        })
    }
}

/// Why a submission was refused: the error code, and whether the armed calibration must be
/// aborted (`CAL_ABORT mic error`) because its single capture is unusable.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Reject {
    pub code: i32,
    pub abort: bool,
}

/// Checks one submission against the current arm. On `Ok` the caller analyses with
/// `(arm.slots, theta)`; θ is guaranteed finite, so no NaN can reach core.
///
/// - no arm, a different `cal_id`, or an arm already consumed → `ERR_INVALID_STATE`, no abort
///   (a stray or repeated call never disturbs the running calibration);
/// - `first_sample_mono_ns ≤ 0` (the Java "capture failed" convention), an empty or oversize
///   buffer (> 240 000 samples), or a capture that does not cover
///   `[capture_start, capture_start + capture_ms)` on the local clock → `ERR_INVALID_ARG` and abort;
/// - θ unknown or non-finite → `ERR_INVALID_STATE` and abort.
pub fn check_submit(
    arm: Option<&ArmInfo>,
    cal_id: i32,
    pcm_len: usize,
    first_sample_mono_ns: i64,
    theta_us: Option<f64>,
) -> Result<f64, Reject> {
    let reject = |code, abort| Err(Reject { code, abort });
    let Some(arm) = arm else {
        return reject(ERR_INVALID_STATE, false);
    };
    if u32::try_from(cal_id).ok() != Some(arm.cal_id) || arm.consumed {
        return reject(ERR_INVALID_STATE, false);
    }
    if first_sample_mono_ns <= 0 || pcm_len == 0 || pcm_len > CAL_MAX_SAMPLES {
        return reject(ERR_INVALID_ARG, true);
    }
    let end_ns = i128::from(first_sample_mono_ns) + (pcm_len as i128) * 1_000_000_000 / 48_000;
    if i128::from(first_sample_mono_ns) > i128::from(arm.start_local_ns)
        || end_ns < i128::from(arm.end_local_ns)
    {
        return reject(ERR_INVALID_ARG, true);
    }
    match theta_us.filter(|t| t.is_finite()) {
        Some(t) => Ok(t),
        None => reject(ERR_INVALID_STATE, true),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn arm() -> ArmInfo {
        // Host capture start 100 s, 2000 ms; θ = +3 s (host ahead of peer).
        ArmInfo::new(
            7,
            100_000_000,
            2000,
            vec![(0, 100_500_000), (1, 101_000_000), (2, 101_500_000)],
            Some(3_000_000.0),
        )
        .unwrap()
    }

    #[test]
    fn arm_converts_to_local_clock() {
        let a = arm();
        assert_eq!(a.start_local_ns, 97_000_000_000);
        assert_eq!(a.end_local_ns, 99_000_000_000);
        assert!(ArmInfo::new(1, 1, 1000, vec![], None).is_none());
        assert!(ArmInfo::new(1, 1, 1000, vec![], Some(f64::NAN)).is_none());
        assert!(ArmInfo::new(1, u64::MAX, 1000, vec![], Some(0.0)).is_none());
    }

    #[test]
    fn valid_capture_is_accepted() {
        let a = arm();
        // 500 ms pre-roll + 2000 ms + 100 ms tail = 2.6 s = 124 800 samples.
        let first = a.start_local_ns - 500_000_000;
        assert_eq!(
            check_submit(Some(&a), 7, 124_800, first, Some(3_000_000.0)),
            Ok(3_000_000.0)
        );
        // Exactly covering the window is enough.
        assert!(check_submit(Some(&a), 7, 96_000, a.start_local_ns, Some(1.0)).is_ok());
    }

    #[test]
    fn hostile_submissions_are_rejected() {
        let a = arm();
        let first = a.start_local_ns - 500_000_000;
        let st = |abort| {
            Err(Reject {
                code: ERR_INVALID_STATE,
                abort,
            })
        };
        let arg = Err(Reject {
            code: ERR_INVALID_ARG,
            abort: true,
        });
        assert_eq!(check_submit(None, 7, 1000, first, Some(0.0)), st(false));
        assert_eq!(
            check_submit(Some(&a), 8, 124_800, first, Some(0.0)),
            st(false)
        );
        assert_eq!(
            check_submit(Some(&a), -1, 124_800, first, Some(0.0)),
            st(false)
        );
        let mut used = a.clone();
        used.consumed = true;
        assert_eq!(
            check_submit(Some(&used), 7, 124_800, first, Some(0.0)),
            st(false)
        );
        assert_eq!(check_submit(Some(&a), 7, 0, first, Some(0.0)), arg);
        assert_eq!(check_submit(Some(&a), 7, 240_001, first, Some(0.0)), arg);
        assert_eq!(check_submit(Some(&a), 7, 124_800, 0, Some(0.0)), arg);
        assert_eq!(check_submit(Some(&a), 7, 124_800, -5, Some(0.0)), arg);
        // Starts after capture_start, or ends before the capture end.
        assert_eq!(
            check_submit(Some(&a), 7, 240_000, a.start_local_ns + 1, Some(0.0)),
            arg
        );
        assert_eq!(
            check_submit(Some(&a), 7, 95_999, a.start_local_ns, Some(0.0)),
            arg
        );
        // A capture start that does not match at all (an hour off).
        assert_eq!(
            check_submit(Some(&a), 7, 124_800, first - 3_600_000_000_000, Some(0.0)),
            arg
        );
        assert_eq!(check_submit(Some(&a), 7, 124_800, i64::MAX, Some(0.0)), arg);
        // NaN / infinite θ never reaches core.
        assert_eq!(
            check_submit(Some(&a), 7, 124_800, first, Some(f64::NAN)),
            st(true)
        );
        assert_eq!(
            check_submit(Some(&a), 7, 124_800, first, Some(f64::INFINITY)),
            st(true)
        );
        assert_eq!(check_submit(Some(&a), 7, 124_800, first, None), st(true));
    }
}
