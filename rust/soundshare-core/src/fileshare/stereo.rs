//! Stereo playout for File Share (FILESHARE_SYNC_SPEC §2.3, FT-G2).
//!
//! Two mono [`Playout`]s run in lockstep: they get identical timestamps, offset steps and
//! seeding calls, and every decision they take (PLL ratio, §11.2.4 drop/insert, §11.2.5 offset
//! steps, the frame → position map) depends only on positions and timestamps, never on sample
//! values. So both channels take the same source positions at the same output frames: they stay
//! sample-aligned, and the mono D15 playout is reused unchanged.
//!
//! The left playout pulls frames from the [`FrameSource`]; the right channel of every frame it
//! reads is stashed and replayed, in the same order, to the right playout. A `skip` drops frames
//! in the source before either channel sees them, so the right playout skips nothing itself.

use std::collections::VecDeque;

use crate::error::Result;
use crate::playout::{OffsetStep, Playout, SampleSource, Schedule};
use crate::pll::{DriftPll, PllParams, PllUpdate};

/// Anything that yields 48 kHz stereo frames by stream position.
pub trait FrameSource {
    /// Reads the next `left.len()` frames (`left.len() == right.len()`).
    fn read(&mut self, left: &mut [f32], right: &mut [f32]);
    /// Discards the next `n` frames (bounded work for any `n`).
    fn skip(&mut self, n: usize);
}

/// Output routing per device (D-FS7, the legacy "stereo mode": mute the other output).
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum ChannelMode {
    #[default]
    Stereo = 0,
    LeftOnly = 1,
    RightOnly = 2,
}

impl ChannelMode {
    pub fn from_i32(v: i32) -> Option<Self> {
        match v {
            0 => Some(Self::Stereo),
            1 => Some(Self::LeftOnly),
            2 => Some(Self::RightOnly),
            _ => None,
        }
    }

    /// Interleaves `l`/`r` into `out` (`out.len() == 2·l.len()`), applying the mode.
    pub fn interleave(self, l: &[f32], r: &[f32], out: &mut [f32]) {
        let (gl, gr) = match self {
            Self::Stereo => (1.0, 1.0),
            Self::LeftOnly => (1.0, 0.0),
            Self::RightOnly => (0.0, 1.0),
        };
        for ((o, &a), &b) in out.chunks_exact_mut(2).zip(l).zip(r) {
            if let [x, y] = o {
                *x = a * gl;
                *y = b * gr;
            }
        }
    }
}

const READ_CHUNK: usize = 64;
/// Right samples read by the left playout but not yet taken by the right one: at most one
/// render call's worth plus the stage block and fade (preallocated, so render never allocates
/// for blocks up to this size).
const STASH_CAP: usize = 8192;

struct LeftTap<'a, S: FrameSource> {
    src: &'a mut S,
    stash: &'a mut VecDeque<f32>,
}

impl<S: FrameSource> SampleSource for LeftTap<'_, S> {
    fn read(&mut self, out: &mut [f32]) {
        let mut r = [0f32; READ_CHUNK];
        for chunk in out.chunks_mut(READ_CHUNK) {
            let n = chunk.len();
            let rr = r.get_mut(..n).unwrap_or(&mut []);
            self.src.read(chunk, rr);
            self.stash.extend(rr.iter().copied());
        }
    }
    fn skip(&mut self, n: usize) {
        self.src.skip(n);
    }
}

struct RightTap<'a> {
    stash: &'a mut VecDeque<f32>,
}

impl SampleSource for RightTap<'_> {
    fn read(&mut self, out: &mut [f32]) {
        for o in out.iter_mut() {
            *o = self.stash.pop_front().unwrap_or(0.0);
        }
    }
    fn skip(&mut self, _n: usize) {
        // Already dropped in the source by the left playout's identical skip.
    }
}

/// Two lockstep playouts sharing every timing decision.
pub struct StereoPlayout {
    l: Playout,
    r: Playout,
    stash: VecDeque<f32>,
}

impl StereoPlayout {
    /// `start_pos` = stream position of the first frame taken from the source.
    pub fn new(start_pos: u64, pll: PllParams) -> Self {
        Self {
            l: Playout::new(start_pos, pll),
            r: Playout::new(start_pos, pll),
            stash: VecDeque::with_capacity(STASH_CAP),
        }
    }

    /// Renders `out_l.len()` frames into each channel (`out_l.len() == out_r.len()`).
    pub fn render<S: FrameSource>(&mut self, out_l: &mut [f32], out_r: &mut [f32], src: &mut S) {
        self.l.render(
            out_l,
            &mut LeftTap {
                src,
                stash: &mut self.stash,
            },
        );
        self.r.render(
            out_r,
            &mut RightTap {
                stash: &mut self.stash,
            },
        );
    }

    /// Feeds one AAudio timestamp to both playouts; returns the (shared) PLL update.
    pub fn on_timestamp(
        &mut self,
        frame_position: u64,
        time_ns: i64,
        theta_us: f64,
        skew_ppm: Option<f64>,
        sched: &Schedule,
    ) -> Option<PllUpdate> {
        let u = self
            .l
            .on_timestamp(frame_position, time_ns, theta_us, skew_ppm, sched);
        let _ = self
            .r
            .on_timestamp(frame_position, time_ns, theta_us, skew_ppm, sched);
        u
    }

    /// D22 offset step on both channels (see [`Playout::apply_offset_change`]).
    pub fn apply_offset_change(
        &mut self,
        sched: &mut Schedule,
        role_offset_us: i32,
        nudge_us: i32,
        device_latency_us: i32,
    ) -> Result<Option<OffsetStep>> {
        let mut s_r = *sched;
        let step =
            self.l
                .apply_offset_change(sched, role_offset_us, nudge_us, device_latency_us)?;
        let _ = self
            .r
            .apply_offset_change(&mut s_r, role_offset_us, nudge_us, device_latency_us);
        Ok(step)
    }

    pub fn start_seeding(&mut self) {
        self.l.start_seeding();
        self.r.start_seeding();
    }

    pub fn frames_rendered(&self) -> u64 {
        self.l.frames_rendered()
    }

    pub fn stream_pos_at_frame(&self, frame: u64) -> Option<f64> {
        self.l.stream_pos_at_frame(frame)
    }

    pub fn ratio(&self) -> f64 {
        self.l.ratio()
    }

    pub fn pll(&self) -> &DriftPll {
        self.l.pll()
    }

    pub fn offset_step_pending(&self) -> bool {
        self.l.offset_step_pending()
    }

    /// True when both channels took identical decisions so far (diagnostics and tests).
    pub fn in_lockstep(&self) -> bool {
        self.l.frames_rendered() == self.r.frames_rendered()
            && self.l.ratio().to_bits() == self.r.ratio().to_bits()
            && self.stash.is_empty()
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    /// Left = position-coded ramp, right = a 440 Hz sine (different signals).
    struct Two {
        pos: u64,
    }
    fn left_at(p: u64) -> f32 {
        (p % 997) as f32 / 997.0 - 0.5
    }
    fn right_at(p: u64) -> f32 {
        ((2.0 * core::f64::consts::PI * 440.0 * p as f64 / 48_000.0).sin() * 0.5) as f32
    }
    impl FrameSource for Two {
        fn read(&mut self, l: &mut [f32], r: &mut [f32]) {
            for (a, b) in l.iter_mut().zip(r.iter_mut()) {
                *a = left_at(self.pos);
                *b = right_at(self.pos);
                self.pos += 1;
            }
        }
        fn skip(&mut self, n: usize) {
            self.pos = self.pos.saturating_add(n as u64);
        }
    }

    /// Mono reference with the same signal as one channel.
    struct Mono {
        pos: u64,
        f: fn(u64) -> f32,
    }
    impl SampleSource for Mono {
        fn read(&mut self, out: &mut [f32]) {
            for o in out.iter_mut() {
                *o = (self.f)(self.pos);
                self.pos += 1;
            }
        }
        fn skip(&mut self, n: usize) {
            self.pos = self.pos.saturating_add(n as u64);
        }
    }

    /// Simulated device: DAC at 48 kHz · (1 + ppm) with output latency; timestamps every 100 ms,
    /// plus one wild jump (a §11.2.4 step) and an offset change.
    #[test]
    fn channels_match_mono_playouts_exactly_through_drift_steps_and_offsets() {
        let pll = PllParams::default();
        let mut st = StereoPlayout::new(0, pll);
        let mut ml = Playout::new(0, pll);
        let mut mr = Playout::new(0, pll);
        let mut src = Two { pos: 0 };
        let mut sl = Mono { pos: 0, f: left_at };
        let mut sr = Mono {
            pos: 0,
            f: right_at,
        };
        let mut sched = Schedule::new(1_000_000);
        let mut sched_l = sched;
        let mut sched_r = sched;
        let ppm = 80.0;
        let block = 96usize;
        let (mut l, mut r) = (vec![0f32; block], vec![0f32; block]);
        let (mut rl, mut rr) = (vec![0f32; block], vec![0f32; block]);
        let mut theta = 0.0;
        for i in 0..(48_000 * 20 / block) {
            st.render(&mut l, &mut r, &mut src);
            ml.render(&mut rl, &mut sl);
            mr.render(&mut rr, &mut sr);
            assert_eq!(l, rl, "left block {i}");
            assert_eq!(r, rr, "right block {i}");
            let frames = st.frames_rendered();
            if frames % 4800 < block as u64 {
                if i == 48_000 * 8 / block {
                    theta = 30_000.0; // a 30 ms clock jump: Step / Reanchor path
                }
                if i == 48_000 * 12 / block {
                    st.apply_offset_change(&mut sched, 0, 2_000, 5_000).unwrap();
                    ml.apply_offset_change(&mut sched_l, 0, 2_000, 5_000)
                        .unwrap();
                    mr.apply_offset_change(&mut sched_r, 0, 2_000, 5_000)
                        .unwrap();
                }
                let fp = frames.saturating_sub(480);
                let t_ns =
                    (1_000_000.0 + fp as f64 / 0.048 / (1.0 + ppm * 1e-6)) * 1000.0 + 10_000_000.0;
                let t_ns = t_ns as i64;
                let a = st.on_timestamp(fp, t_ns, theta, None, &sched);
                let b = ml.on_timestamp(fp, t_ns, theta, None, &sched_l);
                let _ = mr.on_timestamp(fp, t_ns, theta, None, &sched_r);
                assert_eq!(a, b);
            }
            assert!(st.in_lockstep(), "block {i}");
        }
        assert!(st.pll().ppm().is_finite());
    }

    #[test]
    fn identical_channels_render_identically_and_modes_route() {
        struct Same(u64);
        impl FrameSource for Same {
            fn read(&mut self, l: &mut [f32], r: &mut [f32]) {
                for (a, b) in l.iter_mut().zip(r.iter_mut()) {
                    *a = left_at(self.0);
                    *b = *a;
                    self.0 += 1;
                }
            }
            fn skip(&mut self, n: usize) {
                self.0 += n as u64;
            }
        }
        let mut st = StereoPlayout::new(0, PllParams::default());
        let mut src = Same(0);
        let (mut l, mut r) = ([0f32; 333], [0f32; 333]);
        for _ in 0..50 {
            st.render(&mut l, &mut r, &mut src);
            assert_eq!(l, r);
        }
        let mut out = [9f32; 8];
        ChannelMode::LeftOnly.interleave(&[1.0; 4], &[2.0; 4], &mut out);
        assert_eq!(out, [1.0, 0.0, 1.0, 0.0, 1.0, 0.0, 1.0, 0.0]);
        ChannelMode::RightOnly.interleave(&[1.0; 4], &[2.0; 4], &mut out);
        assert_eq!(out, [0.0, 2.0, 0.0, 2.0, 0.0, 2.0, 0.0, 2.0]);
        ChannelMode::Stereo.interleave(&[1.0; 4], &[2.0; 4], &mut out);
        assert_eq!(out, [1.0, 2.0, 1.0, 2.0, 1.0, 2.0, 1.0, 2.0]);
        assert_eq!(ChannelMode::from_i32(3), None);
    }
}
