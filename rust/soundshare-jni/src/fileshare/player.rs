//! One device's File Share player (FILESHARE_SYNC_SPEC §2.2-§2.3).
//!
//! The [`StereoPlayout`] renders one continuous *virtual* sample line whose position `v` is
//! due at host time `T0 + v/48 kHz` (`Schedule::start_pts_us = T0`). The drift PLL keeps the
//! DAC on that line for the whole session; timeline epochs never move it. Each Playing epoch
//! is a [`Segment`]: track position `p_start` plays at virtual position `v_start`, until `v_end`.
//! Pause, seek and track change cut the running segment at the new anchor (a 2 ms raised-cosine
//! fade that ends exactly there), and a gapless continuation starts at the exact virtual
//! position where the previous track reaches `cont_len`.
//!
//! Each segment has a decode thread that fills a bounded queue (≤ 2 s) ahead of time. The
//! render thread reads by position: data that arrives late is dropped, data not yet decoded
//! is silence, so the timeline stays position-exact whatever the decoder does.

use std::collections::VecDeque;
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::time::Duration;

use soundshare_core::fileshare::stereo::{ChannelMode, FrameSource, StereoPlayout};
use soundshare_core::fileshare::timeline::{PlayState, TrackId, TrackTimeline};
use soundshare_core::playout::Schedule;
use soundshare_core::pll::PllParams;

use super::decode::open_track;

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

/// Decoded frames kept ahead per segment (2 s).
const QUEUE_FRAMES: usize = 96_000;
/// A late segment (joined, file arrived, or a lead too short) starts this far after the render
/// cursor, so its decoder can seek and decode before the first frame is due (100 ms).
const LATE_MARGIN: u64 = 4_800;
const FADE: i64 = 96;
const OPEN: i64 = i64::MAX;
/// Track length not known yet.
pub const LEN_UNKNOWN: u64 = u64::MAX;

/// A local copy of a track the decoder can open (independent offsets: `pread`).
#[derive(Clone)]
pub struct TrackFile {
    pub file: Arc<std::fs::File>,
    pub ext: Option<String>,
    pub path: Option<PathBuf>,
}

struct QInner {
    buf: VecDeque<[f32; 2]>,
    /// Track position of `buf[0]`.
    head: u64,
    eof: bool,
    failed: bool,
}

/// The decode-ahead queue of one segment.
pub struct FrameQueue {
    inner: Mutex<QInner>,
    space: Condvar,
    stop: AtomicBool,
    /// Track length in 48 kHz samples ([`LEN_UNKNOWN`] until the decoder opened).
    len48: AtomicU64,
}

impl FrameQueue {
    fn new(start: u64) -> Self {
        Self {
            inner: Mutex::new(QInner {
                buf: VecDeque::with_capacity(QUEUE_FRAMES),
                head: start,
                eof: false,
                failed: false,
            }),
            space: Condvar::new(),
            stop: AtomicBool::new(false),
            len48: AtomicU64::new(LEN_UNKNOWN),
        }
    }

    fn shutdown(&self) {
        self.stop.store(true, Ordering::Release);
        self.space.notify_all();
    }

    pub fn len48(&self) -> Option<u64> {
        let v = self.len48.load(Ordering::Acquire);
        (v != LEN_UNKNOWN).then_some(v)
    }
}

fn decode_worker(file: TrackFile, start: u64, q: Arc<FrameQueue>) {
    let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut rd = match open_track(&file.file, file.ext.as_deref()) {
            Ok(r) => r,
            Err(e) => {
                log::warn!("File Share: cannot decode this track: {e}");
                return false;
            }
        };
        if let Some(l) = rd.len48() {
            q.len48.store(l, Ordering::Release);
        }
        if start > 0 {
            if let Err(e) = rd.seek(start) {
                log::warn!("File Share: seek failed: {e}");
                return false;
            }
        }
        lock(&q.inner).head = start;
        while !q.stop.load(Ordering::Acquire) {
            let block = match rd.next_block() {
                Ok(b) => b,
                Err(e) => {
                    log::warn!("File Share: decode error: {e}");
                    return false;
                }
            };
            if block.is_empty() {
                // End of track: the actual length if the container did not say.
                if q.len48().is_none() {
                    q.len48.store(rd.pos(), Ordering::Release);
                }
                lock(&q.inner).eof = true;
                return true;
            }
            let mut g = lock(&q.inner);
            while g.buf.len() + block.len() > QUEUE_FRAMES && !q.stop.load(Ordering::Acquire) {
                g = q
                    .space
                    .wait_timeout(g, Duration::from_millis(100))
                    .map(|(g, _)| g)
                    .unwrap_or_else(|p| p.into_inner().0);
            }
            g.buf.extend(block);
        }
        true
    }));
    if !matches!(r, Ok(true)) {
        let mut g = lock(&q.inner);
        g.failed = true;
        g.eof = true;
    }
}

struct Segment {
    epoch: u32,
    track: TrackId,
    v_start: i64,
    p_start: u64,
    v_end: i64,
    fade_in: bool,
    fade_out: bool,
    q: Arc<FrameQueue>,
}

impl Segment {
    fn track_pos(&self, v: i64) -> u64 {
        self.p_start
            .saturating_add(u64::try_from(v.saturating_sub(self.v_start)).unwrap_or(0))
    }
}

fn rc_gain(k: i64) -> f32 {
    // Raised cosine rising from ~0 to ~1 over FADE samples.
    let x = (k as f64 + 0.5) / FADE as f64;
    (0.5 - 0.5 * (std::f64::consts::PI * x).cos()) as f32
}

/// The render-side state of one device.
pub struct Player {
    pub playout: StereoPlayout,
    pub sched: Schedule,
    cursor: u64,
    segs: Vec<Segment>,
    pub mode: ChannelMode,
    /// `playout frame = ring frame + frame_off`, valid for output stream `bound_out`.
    pub frame_off: i64,
    pub bound_out: u64,
    pub underrun_frames: u64,
}

/// What the device is playing, for the engine and the UI.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SegInfo {
    pub epoch: u32,
    pub track: TrackId,
    pub len48: Option<u64>,
    /// The decoder reached the end and every decoded frame was played.
    pub finished: bool,
    pub failed: bool,
}

impl Player {
    /// `t0_host_us`: host time at which virtual position 0 is due.
    pub fn new(t0_host_us: u64) -> Self {
        Self {
            playout: StereoPlayout::new(0, PllParams::default()),
            sched: Schedule::new(t0_host_us),
            cursor: 0,
            segs: Vec::new(),
            mode: ChannelMode::Stereo,
            frame_off: 0,
            bound_out: 0,
            underrun_frames: 0,
        }
    }

    /// Virtual position due at host time `host_us` (rounded to the nearest sample).
    pub fn v_of_host(&self, host_us: u64) -> i64 {
        let d = i128::from(host_us) - i128::from(self.sched.start_pts_us);
        let v = (d * 48 + 500).div_euclid(1000);
        i64::try_from(v).unwrap_or(if v < 0 { i64::MIN } else { i64::MAX })
    }

    /// Next virtual position the source will yield.
    pub fn cursor(&self) -> u64 {
        self.cursor
    }

    pub fn has_epoch(&self, epoch: u32) -> bool {
        self.segs.iter().any(|s| s.epoch == epoch)
    }

    /// Applies one timeline epoch. `file` is the local copy of `tl.track`, if complete.
    /// Idempotent per epoch: an epoch whose segment exists is ignored, and an epoch that was
    /// applied without a file is applied again when the file arrives.
    pub fn apply(&mut self, tl: &TrackTimeline, file: Option<TrackFile>) {
        if self.has_epoch(tl.epoch) {
            return;
        }
        let mut cont_prev = None;
        let v_a = if tl.cont_len > 0 {
            match self
                .segs
                .iter()
                .enumerate()
                .filter(|(_, s)| s.v_end == OPEN)
                .max_by_key(|(_, s)| s.v_start)
            {
                Some((i, s)) => {
                    cont_prev = Some(i);
                    s.v_start.saturating_add(
                        i64::try_from(tl.cont_len.saturating_sub(s.p_start)).unwrap_or(0),
                    )
                }
                None => self.v_of_host(tl.anchor_host_us),
            }
        } else {
            self.v_of_host(tl.anchor_host_us)
        };
        // Cut everything at the new anchor.
        let mut i = 0;
        while i < self.segs.len() {
            if self.segs.get(i).is_some_and(|s| s.v_start >= v_a) {
                let s = self.segs.remove(i);
                s.q.shutdown();
                if let Some(c) = cont_prev.as_mut() {
                    if *c > i {
                        *c -= 1;
                    }
                }
                continue;
            }
            if let Some(s) = self.segs.get_mut(i) {
                if s.v_end > v_a {
                    s.v_end = v_a;
                    s.fade_out = cont_prev != Some(i);
                }
            }
            i += 1;
        }
        if tl.state != PlayState::Playing {
            return;
        }
        let Some(file) = file else { return };
        let cur = i64::try_from(self.cursor).unwrap_or(i64::MAX);
        let late = cur.saturating_add(LATE_MARGIN as i64) - v_a;
        let (seg_v, seg_p, fade_in) = if late > 0 {
            // Started already (late join, file arrived late): join the running timeline.
            let v = v_a + late;
            (v, tl.anchor_pos.saturating_add(late as u64), true)
        } else {
            (v_a, tl.anchor_pos, tl.anchor_pos > 0 && tl.cont_len == 0)
        };
        let q = Arc::new(FrameQueue::new(seg_p));
        let qq = q.clone();
        let spawned = std::thread::Builder::new()
            .name("fs-decode".into())
            .spawn(move || decode_worker(file, seg_p, qq));
        if spawned.is_err() {
            log::warn!("File Share: decode thread spawn failed");
            return;
        }
        self.segs.push(Segment {
            epoch: tl.epoch,
            track: tl.track,
            v_start: seg_v,
            p_start: seg_p,
            v_end: OPEN,
            fade_in,
            fade_out: false,
            q,
        });
    }

    /// Stops every decoder (session end).
    pub fn clear(&mut self) {
        for s in self.segs.drain(..) {
            s.q.shutdown();
        }
    }

    /// The segment playing (or about to play) at the cursor.
    pub fn current(&self) -> Option<SegInfo> {
        let cur = i64::try_from(self.cursor).unwrap_or(i64::MAX);
        let s = self
            .segs
            .iter()
            .filter(|s| s.v_end > cur)
            .min_by_key(|s| s.v_start)?;
        let g = lock(&s.q.inner);
        let pos = s.track_pos(cur);
        let finished = g.eof && g.buf.is_empty() && pos >= g.head;
        Some(SegInfo {
            epoch: s.epoch,
            track: s.track,
            len48: s.q.len48(),
            finished,
            failed: g.failed,
        })
    }

    /// Length of the track of `epoch`, once its decoder knows it.
    pub fn len48_of(&self, epoch: u32) -> Option<u64> {
        self.segs
            .iter()
            .find(|s| s.epoch == epoch)
            .and_then(|s| s.q.len48())
    }

    fn prune(&mut self) {
        let cur = i64::try_from(self.cursor).unwrap_or(i64::MAX);
        self.segs.retain(|s| {
            let keep = s.v_end > cur;
            if !keep {
                s.q.shutdown();
            }
            keep
        });
    }

    /// Renders `l.len()` frames into each channel.
    pub fn render(&mut self, l: &mut [f32], r: &mut [f32]) {
        self.prune();
        let Self {
            playout,
            cursor,
            segs,
            underrun_frames,
            ..
        } = self;
        let mut src = Source {
            cursor,
            segs,
            underrun: underrun_frames,
        };
        playout.render(l, r, &mut src);
    }
}

struct Source<'a> {
    cursor: &'a mut u64,
    segs: &'a [Segment],
    underrun: &'a mut u64,
}

impl FrameSource for Source<'_> {
    fn read(&mut self, l: &mut [f32], r: &mut [f32]) {
        let n = l.len().min(r.len());
        let mut i = 0usize;
        while i < n {
            let v = i64::try_from(*self.cursor).unwrap_or(i64::MAX);
            let rest = (n - i) as i64;
            let active = self
                .segs
                .iter()
                .filter(|s| s.v_start <= v && v < s.v_end)
                .max_by_key(|s| s.v_start);
            let run = match active {
                None => {
                    let next = self
                        .segs
                        .iter()
                        .filter(|s| s.v_start > v)
                        .map(|s| s.v_start)
                        .min()
                        .unwrap_or(OPEN);
                    let run = rest.min(next.saturating_sub(v)).max(1) as usize;
                    fill_zero(l, r, i, run);
                    run
                }
                Some(s) => {
                    let run = rest.min(s.v_end.saturating_sub(v)).max(1) as usize;
                    fill_from(s, v, l, r, i, run, self.underrun);
                    run
                }
            };
            i += run;
            *self.cursor = self.cursor.saturating_add(run as u64);
        }
    }

    fn skip(&mut self, n: usize) {
        // Positions are absolute: the next read drops whatever the skip passed over.
        *self.cursor = self.cursor.saturating_add(n as u64);
    }
}

fn fill_zero(l: &mut [f32], r: &mut [f32], at: usize, n: usize) {
    for x in l.iter_mut().skip(at).take(n) {
        *x = 0.0;
    }
    for x in r.iter_mut().skip(at).take(n) {
        *x = 0.0;
    }
}

fn fill_from(
    s: &Segment,
    v0: i64,
    l: &mut [f32],
    r: &mut [f32],
    at: usize,
    n: usize,
    underrun: &mut u64,
) {
    let p0 = s.track_pos(v0);
    let len = s.q.len48();
    let mut g = lock(&s.q.inner);
    // Drop decoded frames the timeline already passed.
    if g.head < p0 {
        let k = usize::try_from(p0 - g.head)
            .unwrap_or(usize::MAX)
            .min(g.buf.len());
        g.buf.drain(..k);
        g.head += k as u64;
    }
    for k in 0..n {
        let p = p0 + k as u64;
        let v = v0 + k as i64;
        let frame = if p < g.head {
            [0.0, 0.0] // the decoder starts later than this position (late join)
        } else if p == g.head {
            match g.buf.pop_front() {
                Some(f) => {
                    g.head += 1;
                    f
                }
                None => {
                    if !g.eof && len.map_or(true, |len| p < len) {
                        *underrun = underrun.saturating_add(1);
                    }
                    [0.0, 0.0]
                }
            }
        } else {
            // A gap the decoder has not filled yet.
            [0.0, 0.0]
        };
        let mut gain = 1.0f32;
        if s.fade_in && v - s.v_start < FADE {
            gain *= rc_gain(v - s.v_start);
        }
        if s.fade_out && s.v_end != OPEN && s.v_end - v <= FADE {
            gain *= rc_gain(s.v_end - v - 1);
        }
        if let (Some(a), Some(b)) = (l.get_mut(at + k), r.get_mut(at + k)) {
            *a = frame[0] * gain;
            *b = frame[1] * gain;
        }
    }
    drop(g);
    s.q.space.notify_all();
}

#[cfg(test)]
#[allow(
    clippy::unwrap_used,
    clippy::indexing_slicing,
    clippy::needless_range_loop
)]
mod tests {
    use super::*;
    use crate::fileshare::decode::tests::wav;
    use std::io::Write;

    /// A WAV whose left sample encodes the track position (mod 30 000), right = −left.
    fn track_file(dir: &std::path::Path, name: &str, frames: usize) -> TrackFile {
        let bytes = wav(48_000, 2, frames, |i, c| {
            let v = (i % 30_000) as i16 + 1;
            if c == 0 {
                v
            } else {
                -v
            }
        });
        let p = dir.join(name);
        let mut f = std::fs::File::create(&p).unwrap();
        f.write_all(&bytes).unwrap();
        drop(f);
        TrackFile {
            file: Arc::new(std::fs::File::open(&p).unwrap()),
            ext: Some("wav".into()),
            path: Some(p),
        }
    }

    fn pos_of(sample: f32) -> i64 {
        (sample * 32768.0).round() as i64 - 1
    }

    fn tmpdir(tag: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("fs-player-{tag}-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&d);
        d
    }

    /// Renders through the raw source (no PLL), waiting for the decoder like real time would.
    fn pull(p: &mut Player, frames: usize) -> Vec<[f32; 2]> {
        let mut out = Vec::with_capacity(frames);
        let (mut l, mut r) = (vec![0f32; 480], vec![0f32; 480]);
        while out.len() < frames {
            std::thread::sleep(Duration::from_millis(1));
            let Player {
                cursor,
                segs,
                underrun_frames,
                ..
            } = p;
            let mut src = Source {
                cursor,
                segs,
                underrun: underrun_frames,
            };
            src.read(&mut l, &mut r);
            out.extend(l.iter().zip(&r).map(|(&a, &b)| [a, b]));
        }
        out
    }

    fn tl(
        epoch: u32,
        state: PlayState,
        anchor: u64,
        pos: u64,
        cont: u64,
        track: u8,
    ) -> TrackTimeline {
        TrackTimeline {
            epoch,
            track: [track; 16],
            state,
            anchor_host_us: anchor,
            anchor_pos: pos,
            cont_len: cont,
        }
    }

    #[test]
    fn epochs_are_placed_and_cut_sample_exactly() {
        let dir = tmpdir("cut");
        let a = track_file(&dir, "a.wav", 48_000 * 3);
        let mut p = Player::new(1_000_000);
        // Play from 0.5 s track position, anchored at host 1.1 s → virtual 4 800.
        p.apply(
            &tl(1, PlayState::Playing, 1_100_000, 24_000, 0, 1),
            Some(a.clone()),
        );
        let out = pull(&mut p, 48_000);
        let first = out.iter().position(|f| f[0] != 0.0).unwrap();
        assert_eq!(first, 4_800, "starts exactly at the anchor");
        // Fade-in (seek start) then exact positions; right channel mirrors.
        for k in (4_800 + 96)..48_000 {
            assert_eq!(
                pos_of(out[k][0]),
                ((24_000 + k - 4_800) % 30_000) as i64,
                "frame {k}"
            );
            assert_eq!(out[k][1], -out[k][0]);
        }
        // Pause at host 2.0 s → virtual 48 000 + 0 = cursor now: anchor at v = 48 000 + 4 800.
        p.apply(&tl(2, PlayState::Paused, 2_100_000, 0, 0, 1), None);
        let out2 = pull(&mut p, 9_600);
        // v 48 000..52 800 still plays, with the fade ending exactly at 52 800.
        assert!(out2[4_799 - 96][0].abs() > 0.0);
        assert!(out2[4_799][0].abs() < out2[4_700][0].abs());
        assert!(out2[4_800..].iter().all(|f| f[0] == 0.0 && f[1] == 0.0));
        assert!(p.current().is_none());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn gapless_continuation_is_sample_exact_and_late_join_stays_on_time() {
        let dir = tmpdir("gap");
        let a = track_file(&dir, "a.wav", 10_000);
        let b = track_file(&dir, "b.wav", 48_000 * 3);
        let mut p = Player::new(0);
        p.apply(&tl(1, PlayState::Playing, 100_000, 0, 0, 1), Some(a));
        // The host's next epoch: same instant rounded up, continuation flag.
        let end = 100_000 + soundshare_core::fileshare::timeline::samples_to_us_ceil(10_000);
        p.apply(
            &tl(2, PlayState::Playing, end, 0, 10_000, 2),
            Some(b.clone()),
        );
        let out = pull(&mut p, 4_800 + 10_000 + 2_000);
        let a_last = 4_800 + 9_999;
        assert_eq!(pos_of(out[a_last][0]), 9_999);
        // Track B's sample 0 follows A's last sample with no gap and no overlap.
        assert_eq!(pos_of(out[a_last + 1][0]), 0);
        assert_eq!(pos_of(out[a_last + 2][0]), 1);
        // Late join: a device whose clock says the epoch began 2 s ago plays the due position.
        let mut q = Player::new(5_000_000);
        q.apply(&tl(7, PlayState::Playing, 3_000_000, 0, 0, 2), Some(b));
        let out = pull(&mut q, 9_600);
        let first = out.iter().position(|f| f[0] != 0.0).unwrap();
        assert!(first >= LATE_MARGIN as usize && first < LATE_MARGIN as usize + 96);
        // At virtual k the track position is 2 s (96 000 samples) + k, modulo the file length.
        let k = 6_000usize;
        assert_eq!(pos_of(out[k][0]), ((96_000 + k) % 30_000) as i64);
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn seek_supersedes_a_pending_epoch_and_files_arriving_late_join_in() {
        let dir = tmpdir("seek");
        let a = track_file(&dir, "a.wav", 48_000 * 2);
        let mut p = Player::new(0);
        p.apply(
            &tl(1, PlayState::Playing, 500_000, 0, 0, 1),
            Some(a.clone()),
        );
        // A seek during the lead: the first segment never plays.
        p.apply(
            &tl(2, PlayState::Playing, 300_000, 12_000, 0, 1),
            Some(a.clone()),
        );
        assert!(!p.has_epoch(1));
        let out = pull(&mut p, 24_000);
        let first = out.iter().position(|f| f[0] != 0.0).unwrap();
        assert_eq!(first, 14_400);
        assert_eq!(pos_of(out[14_400 + 200][0]), 12_200);
        // An epoch applied before its file existed is applied again when it does.
        let mut q = Player::new(0);
        let t = tl(3, PlayState::Playing, 100_000, 0, 0, 1);
        q.apply(&t, None);
        assert!(!q.has_epoch(3));
        let _ = pull(&mut q, 24_000);
        q.apply(&t, Some(a));
        assert!(q.has_epoch(3));
        let out = pull(&mut q, 24_000);
        let first = out.iter().position(|f| f[0] != 0.0).unwrap();
        // The cursor was at 24 000: joins LATE_MARGIN later at the due position.
        let v = 24_000 + first;
        assert_eq!(
            pos_of(out[first + 300][0]),
            ((v + 300 - 4_800) % 30_000) as i64
        );
        assert!(q
            .current()
            .is_some_and(|c| c.epoch == 3 && c.len48 == Some(96_000)));
        let _ = std::fs::remove_dir_all(dir);
    }
}
