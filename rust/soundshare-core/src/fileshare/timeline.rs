//! Host-authoritative track timeline (FILESHARE_SYNC_SPEC §2.2).
//!
//! The shared player is one record: `epoch, track, state, anchor_host_us, anchor_pos`.
//! Positions are 48 kHz track samples; times are host CLOCK_MONOTONIC µs. While Playing,
//! `pos(t) = anchor_pos + floor((t − anchor_host_us) · 0.048)` for `t ≥ anchor_host_us`.
//! Every change (play, pause, seek, track change, auto-advance) is a new epoch.

use crate::error::{Error, Result};

/// Track identifier: 16 random bytes, shown as 32 hex digits in Java.
pub type TrackId = [u8; 16];

/// No track.
pub const NO_TRACK: TrackId = [0; 16];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum PlayState {
    Stopped = 0,
    Playing = 1,
    Paused = 2,
}

impl PlayState {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            0 => Some(Self::Stopped),
            1 => Some(Self::Playing),
            2 => Some(Self::Paused),
            _ => None,
        }
    }
}

/// One timeline epoch.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TrackTimeline {
    pub epoch: u32,
    /// [`NO_TRACK`] while Stopped with an empty selection.
    pub track: TrackId,
    pub state: PlayState,
    pub anchor_host_us: u64,
    pub anchor_pos: u64,
    /// Gapless continuation: when non-zero, this epoch (`anchor_pos = 0`) starts exactly where
    /// the previous epoch's track reached position `cont_len`. Devices place it sample-exactly
    /// from that, not from `anchor_host_us` (which is the same instant rounded up to 1 µs).
    pub cont_len: u64,
}

impl Default for TrackTimeline {
    fn default() -> Self {
        Self {
            epoch: 0,
            track: NO_TRACK,
            state: PlayState::Stopped,
            anchor_host_us: 0,
            anchor_pos: 0,
            cont_len: 0,
        }
    }
}

/// Samples elapsed in `us` microseconds at 48 kHz: `floor(us · 48 / 1000)`.
pub fn us_to_samples_floor(us: u64) -> u64 {
    let v = u128::from(us) * 48 / 1000;
    u64::try_from(v).unwrap_or(u64::MAX)
}

/// Microseconds spanned by `n` samples at 48 kHz, rounded up: `ceil(n · 1000 / 48)`.
pub fn samples_to_us_ceil(n: u64) -> u64 {
    let v = (u128::from(n) * 1000).div_ceil(48);
    u64::try_from(v).unwrap_or(u64::MAX)
}

impl TrackTimeline {
    pub fn has_track(&self) -> bool {
        self.track != NO_TRACK
    }

    /// Track position at host time `host_us` (saturating).
    pub fn pos_at(&self, host_us: u64) -> u64 {
        match self.state {
            PlayState::Playing if host_us > self.anchor_host_us => self
                .anchor_pos
                .saturating_add(us_to_samples_floor(host_us - self.anchor_host_us)),
            _ => self.anchor_pos,
        }
    }

    /// Host time at which track position `len` (the end) is reached; Playing only.
    pub fn end_host_us(&self, len: u64) -> Option<u64> {
        (self.state == PlayState::Playing).then(|| {
            self.anchor_host_us
                .saturating_add(samples_to_us_ceil(len.saturating_sub(self.anchor_pos)))
        })
    }
}

/// Lead times (FILESHARE_SYNC_SPEC §2.2, D-FS11).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct TimelineParams {
    pub l_play_us: u64,
    pub l_pause_us: u64,
    pub l_track_us: u64,
}

impl Default for TimelineParams {
    fn default() -> Self {
        Self {
            l_play_us: 250_000,
            l_pause_us: 60_000,
            l_track_us: 500_000,
        }
    }
}

/// "Previous" restarts the current track when more than this far in (legacy T13: 3 s).
pub const PREV_RESTART_SAMPLES: u64 = 3 * 48_000;

/// The host's scheduler: owns the current timeline and the epoch counter.
#[derive(Debug, Clone)]
pub struct FsScheduler {
    p: TimelineParams,
    cur: TrackTimeline,
}

impl FsScheduler {
    pub fn new(p: TimelineParams) -> Self {
        Self {
            p,
            cur: TrackTimeline::default(),
        }
    }

    pub fn params(&self) -> TimelineParams {
        self.p
    }

    pub fn current(&self) -> &TrackTimeline {
        &self.cur
    }

    fn next(&mut self, mut t: TrackTimeline) -> TrackTimeline {
        t.epoch = self.cur.epoch.wrapping_add(1).max(1);
        self.cur = t;
        t
    }

    /// Play or resume the current track. `None` if already playing or no track is selected.
    pub fn play(&mut self, now_us: u64) -> Option<TrackTimeline> {
        if !self.cur.has_track() || self.cur.state == PlayState::Playing {
            return None;
        }
        let pos = self.cur.pos_at(now_us);
        Some(self.next(TrackTimeline {
            state: PlayState::Playing,
            anchor_host_us: now_us.saturating_add(self.p.l_play_us),
            anchor_pos: pos,
            cont_len: 0,
            ..self.cur
        }))
    }

    /// Pause at `now + L_pause`, at the position reached then. `None` unless playing.
    pub fn pause(&mut self, now_us: u64) -> Option<TrackTimeline> {
        if self.cur.state != PlayState::Playing {
            return None;
        }
        let at = now_us
            .saturating_add(self.p.l_pause_us)
            .max(self.cur.anchor_host_us);
        let pos = self.cur.pos_at(at);
        Some(self.next(TrackTimeline {
            state: PlayState::Paused,
            anchor_host_us: at,
            anchor_pos: pos,
            cont_len: 0,
            ..self.cur
        }))
    }

    /// Seek the current track to `pos`; keeps the play state.
    pub fn seek(&mut self, now_us: u64, pos: u64) -> Option<TrackTimeline> {
        if !self.cur.has_track() {
            return None;
        }
        let (state, anchor) = match self.cur.state {
            PlayState::Playing => (PlayState::Playing, now_us.saturating_add(self.p.l_play_us)),
            _ => (PlayState::Paused, now_us),
        };
        Some(self.next(TrackTimeline {
            state,
            anchor_host_us: anchor,
            anchor_pos: pos,
            cont_len: 0,
            ..self.cur
        }))
    }

    /// Switch to `track` and play it from the start.
    pub fn change_track(&mut self, now_us: u64, track: TrackId) -> Option<TrackTimeline> {
        if track == NO_TRACK {
            return None;
        }
        Some(self.next(TrackTimeline {
            epoch: 0,
            track,
            state: PlayState::Playing,
            anchor_host_us: now_us.saturating_add(self.p.l_track_us),
            anchor_pos: 0,
            cont_len: 0,
        }))
    }

    /// Selects `track` paused at 0 (nothing plays).
    pub fn select_paused(&mut self, now_us: u64, track: TrackId) -> Option<TrackTimeline> {
        if track == NO_TRACK {
            return None;
        }
        Some(self.next(TrackTimeline {
            epoch: 0,
            track,
            state: PlayState::Paused,
            anchor_host_us: now_us,
            anchor_pos: 0,
            cont_len: 0,
        }))
    }

    /// Gapless auto-advance (D-FS9): `next` starts exactly at the end (`cur_len` samples) of
    /// the current track. `None` unless playing.
    pub fn auto_advance(&mut self, next: TrackId, cur_len: u64) -> Option<TrackTimeline> {
        if next == NO_TRACK || cur_len == 0 {
            return None;
        }
        let end = self.cur.end_host_us(cur_len)?;
        Some(self.next(TrackTimeline {
            epoch: 0,
            track: next,
            state: PlayState::Playing,
            anchor_host_us: end,
            anchor_pos: 0,
            cont_len: cur_len,
        }))
    }

    /// Stop playback; `None` if already stopped with no track.
    pub fn stop(&mut self, now_us: u64) -> Option<TrackTimeline> {
        if self.cur.state == PlayState::Stopped && !self.cur.has_track() {
            return None;
        }
        Some(self.next(TrackTimeline {
            epoch: 0,
            track: NO_TRACK,
            state: PlayState::Stopped,
            anchor_host_us: now_us,
            anchor_pos: 0,
            cont_len: 0,
        }))
    }
}

/// Validates a received timeline (peer side): known state, a track unless Stopped, and a
/// continuation only from position 0.
pub fn validate(t: &TrackTimeline) -> Result<()> {
    if t.state != PlayState::Stopped && !t.has_track() {
        return Err(Error::BadField("timeline track"));
    }
    if t.cont_len != 0 && (t.anchor_pos != 0 || t.state != PlayState::Playing) {
        return Err(Error::BadField("timeline continuation"));
    }
    Ok(())
}

#[cfg(test)]
#[allow(clippy::unwrap_used)]
mod tests {
    use super::*;

    const A: TrackId = [1; 16];
    const B: TrackId = [2; 16];

    #[test]
    fn position_math() {
        let t = TrackTimeline {
            epoch: 1,
            track: A,
            state: PlayState::Playing,
            anchor_host_us: 1_000_000,
            anchor_pos: 480,
            cont_len: 0,
        };
        assert_eq!(t.pos_at(0), 480);
        assert_eq!(t.pos_at(1_000_000), 480);
        assert_eq!(t.pos_at(2_000_000), 48_480);
        assert_eq!(t.pos_at(1_000_020), 480); // 0.96 samples → floor
        assert_eq!(t.pos_at(1_000_021), 481);
        assert_eq!(
            t.pos_at(u64::MAX),
            480 + us_to_samples_floor(u64::MAX - 1_000_000)
        );
        // End of a 1 s track (48 000 samples) from 480: 47 520 samples = 990 000 µs.
        assert_eq!(t.end_host_us(48_000), Some(1_990_000));
        // Non-integer µs rounds up.
        assert_eq!(samples_to_us_ceil(1), 21);
        assert_eq!(us_to_samples_floor(21), 1);
        let p = TrackTimeline {
            state: PlayState::Paused,
            ..t
        };
        assert_eq!(p.pos_at(9_000_000), 480);
        assert_eq!(p.end_host_us(48_000), None);
    }

    #[test]
    fn scheduler_transitions() {
        let mut s = FsScheduler::new(TimelineParams::default());
        assert!(s.play(0).is_none(), "nothing selected");
        let t1 = s.change_track(1_000_000, A).unwrap();
        assert_eq!(
            (t1.epoch, t1.state, t1.anchor_host_us, t1.anchor_pos),
            (1, PlayState::Playing, 1_500_000, 0)
        );
        assert!(s.play(2_000_000).is_none(), "already playing");
        // Pause at 3.5 s + 60 ms → 2.06 s of audio played.
        let t2 = s.pause(3_500_000).unwrap();
        assert_eq!(t2.state, PlayState::Paused);
        assert_eq!(t2.anchor_host_us, 3_560_000);
        assert_eq!(t2.anchor_pos, 98_880);
        assert!(s.pause(4_000_000).is_none());
        // Resume continues from the paused position.
        let t3 = s.play(10_000_000).unwrap();
        assert_eq!(
            (t3.anchor_host_us, t3.anchor_pos, t3.epoch),
            (10_250_000, 98_880, 3)
        );
        // Seek while playing keeps Playing; seek while paused stays paused, immediate.
        let t4 = s.seek(11_000_000, 480_000).unwrap();
        assert_eq!(
            (t4.state, t4.anchor_host_us),
            (PlayState::Playing, 11_250_000)
        );
        s.pause(12_000_000).unwrap();
        let t6 = s.seek(13_000_000, 0).unwrap();
        assert_eq!(
            (t6.state, t6.anchor_host_us, t6.anchor_pos),
            (PlayState::Paused, 13_000_000, 0)
        );
        // Pause during the lead of a play waits for the anchor.
        let t7 = s.play(14_000_000).unwrap();
        let t8 = s.pause(14_000_000).unwrap();
        assert_eq!(t8.anchor_host_us, t7.anchor_host_us);
        assert_eq!(t8.anchor_pos, 0);
        let st = s.stop(15_000_000).unwrap();
        assert_eq!((st.state, st.track), (PlayState::Stopped, NO_TRACK));
        assert!(s.stop(16_000_000).is_none());
    }

    #[test]
    fn gapless_auto_advance_continues_at_the_exact_end() {
        let mut s = FsScheduler::new(TimelineParams::default());
        let t1 = s.change_track(0, A).unwrap();
        let len = 48_000 * 200 + 7; // 200 s + 7 samples
        let t2 = s.auto_advance(B, len).unwrap();
        assert_eq!(t2.track, B);
        assert_eq!(t2.cont_len, len);
        assert_eq!(t2.anchor_pos, 0);
        assert_eq!(
            t2.anchor_host_us,
            t1.anchor_host_us + samples_to_us_ceil(len)
        );
        assert!(validate(&t2).is_ok());
        // Not playing → no auto-advance.
        s.pause(t2.anchor_host_us + 1_000).unwrap();
        assert!(s.auto_advance(A, len).is_none());
    }

    #[test]
    fn validation() {
        let mut t = TrackTimeline::default();
        assert!(validate(&t).is_ok());
        t.state = PlayState::Playing;
        assert!(validate(&t).is_err());
        t.track = A;
        assert!(validate(&t).is_ok());
        t.cont_len = 10;
        t.anchor_pos = 5;
        assert!(validate(&t).is_err());
    }
}
