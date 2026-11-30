//! Peer playout chain (SPEC §11): target presentation time, the hard-resync drop/insert stage
//! with a 2 ms raised-cosine crossfade, the drift resampler, and the output-frame →
//! `stream_pos` mapping the PLL needs. Device I/O stays in the JNI crate; `render` is
//! allocation-free.

use crate::conceal::FadeTable;
use crate::error::{Error, Result};
use crate::limits::{
    DEVICE_LATENCY_US_MAX, FADE_SAMPLES, NUDGE_US_MAX, POSITIVE_SHIFT_US_MAX, ROLE_OFFSET_US_MAX,
    ROLE_OFFSET_US_MIN,
};
use crate::pll::{DriftPll, PllParams, PllUpdate};
use crate::resampler::Resampler;
use crate::rx::AudioReceiver;

/// Peer scheduling parameters (SPEC §11.1).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Schedule {
    pub start_pts_us: u64,
    /// Host-authoritative, positive = later.
    pub role_offset_us: i32,
    /// Peer-local UI nudge, ±50 000, positive = later.
    pub nudge_us: i32,
    /// Peer-local acoustic lag after the AAudio timestamp, 0..200 000.
    pub device_latency_us: i32,
}

impl Schedule {
    pub fn new(start_pts_us: u64) -> Self {
        Self {
            start_pts_us,
            role_offset_us: 0,
            nudge_us: 0,
            device_latency_us: 0,
        }
    }

    /// The full offset rule for a final `(role_offset, nudge, device_latency)` triple: the
    /// per-field ranges (§11.1) plus D23 `role_offset_us + nudge_us ≤ 100 000 µs`.
    fn validate_offsets(role_offset_us: i32, nudge_us: i32, device_latency_us: i32) -> Result<()> {
        if !(ROLE_OFFSET_US_MIN..=ROLE_OFFSET_US_MAX).contains(&role_offset_us) {
            return Err(Error::InvalidArg("role offset out of range"));
        }
        // Range test, not `.abs()`: `i32::MIN.abs()` overflows (panics in debug, wraps and was
        // accepted in release).
        if !(-NUDGE_US_MAX..=NUDGE_US_MAX).contains(&nudge_us)
            || !(0..=DEVICE_LATENCY_US_MAX).contains(&device_latency_us)
        {
            return Err(Error::InvalidArg("nudge or device latency out of range"));
        }
        if i64::from(role_offset_us) + i64::from(nudge_us) > POSITIVE_SHIFT_US_MAX {
            return Err(Error::InvalidArg("role offset + nudge exceeds 100 000 µs"));
        }
        Ok(())
    }

    /// Range-checked setter for the peer-local offsets (`nativeSetOffsets`). D23: rejected
    /// (nothing changed) if `role_offset_us + nudge_us` would exceed 100 000 µs.
    pub fn set_local_offsets(&mut self, nudge_us: i32, device_latency_us: i32) -> Result<()> {
        Self::validate_offsets(self.role_offset_us, nudge_us, device_latency_us)?;
        self.nudge_us = nudge_us;
        self.device_latency_us = device_latency_us;
        Ok(())
    }

    /// Range-checked host role offset (ROLE_ASSIGN / CAL_RESULT). D23: rejected (nothing
    /// changed) if `role_offset_us + nudge_us` would exceed 100 000 µs.
    pub fn set_role_offset(&mut self, role_offset_us: i32) -> Result<()> {
        Self::validate_offsets(role_offset_us, self.nudge_us, self.device_latency_us)?;
        self.role_offset_us = role_offset_us;
        Ok(())
    }

    fn local_shift_us(&self) -> f64 {
        f64::from(self.role_offset_us) + f64::from(self.nudge_us)
            - f64::from(self.device_latency_us)
    }

    /// `target_dac_us(pos) = pts_us(pos) − θ + role_offset + nudge − device_latency`, in peer
    /// monotonic µs, for a fractional stream position.
    pub fn target_dac_us(&self, stream_pos: f64, theta_us: f64) -> f64 {
        self.start_pts_us as f64 + stream_pos * (1_000_000.0 / 48_000.0) - theta_us
            + self.local_shift_us()
    }

    /// Inverse of [`Self::target_dac_us`]: the stream position due at `peer_time_us`.
    pub fn stream_pos_due(&self, peer_time_us: f64, theta_us: f64) -> f64 {
        (peer_time_us + theta_us - self.local_shift_us() - self.start_pts_us as f64) * 0.048
    }
}

/// Anything that yields 48 kHz mono samples by stream position.
pub trait SampleSource {
    /// Reads the next `out.len()` samples.
    fn read(&mut self, out: &mut [f32]);
    /// Discards the next `n` samples.
    fn skip(&mut self, n: usize);
}

impl SampleSource for AudioReceiver {
    fn read(&mut self, out: &mut [f32]) {
        AudioReceiver::read(self, out);
    }
    fn skip(&mut self, n: usize) {
        AudioReceiver::skip(self, n);
    }
}

const BLOCK: usize = 64;

/// Drop/insert stage in front of the resampler.
struct Stage {
    buf: [f32; BLOCK],
    len: usize,
    idx: usize,
    /// Stream position of the next sample this stage takes from the source.
    pos: u64,
    queue: [f32; FADE_SAMPLES],
    qpos: [u64; FADE_SAMPLES],
    qlen: usize,
    qidx: usize,
    zeros: u64,
    fade_in: usize,
    pending: i64,
    fade: FadeTable,
    /// §11.2.5: offset-step silence not yet queued (chained onto the current silence run in
    /// chunks of at most `chunk_cap`, back to back).
    offset_zeros: u64,
    chunk_cap: u64,
    /// Stage actions (drops, inserts incl. chained chunks) and their sizes (diagnostics).
    drops: u32,
    dropped: u64,
    inserts: u32,
    inserted: u64,
}

impl Stage {
    fn new(pos: u64) -> Self {
        Self {
            buf: [0.0; BLOCK],
            len: 0,
            idx: 0,
            pos,
            queue: [0.0; FADE_SAMPLES],
            qpos: [0; FADE_SAMPLES],
            qlen: 0,
            qidx: 0,
            zeros: 0,
            fade_in: FADE_SAMPLES,
            pending: 0,
            fade: FadeTable::default(),
            offset_zeros: 0,
            chunk_cap: u64::MAX,
            drops: 0,
            dropped: 0,
            inserts: 0,
            inserted: 0,
        }
    }

    /// No drop/insert queued or in progress (including the fade back in).
    fn idle(&self) -> bool {
        self.pending == 0
            && self.zeros == 0
            && self.offset_zeros == 0
            && self.qidx >= self.qlen
            && self.fade_in >= FADE_SAMPLES
    }

    fn take<S: SampleSource>(&mut self, src: &mut S) -> (f32, u64) {
        if self.idx >= self.len {
            src.read(&mut self.buf);
            self.len = BLOCK;
            self.idx = 0;
        }
        let s = self.buf.get(self.idx).copied().unwrap_or(0.0);
        self.idx += 1;
        let p = self.pos;
        self.pos = self.pos.saturating_add(1);
        (s, p)
    }

    fn skip<S: SampleSource>(&mut self, src: &mut S, n: u64) {
        let local = ((self.len - self.idx) as u64).min(n);
        self.idx += local as usize;
        self.pos = self.pos.saturating_add(local);
        let rest = n - local;
        if rest > 0 {
            // Bounded work in the source whatever `rest` is (AudioReceiver::skip is O(capacity)).
            src.skip(usize::try_from(rest).unwrap_or(usize::MAX));
            self.pos = self.pos.saturating_add(rest);
        }
    }

    fn start_shift<S: SampleSource>(&mut self, src: &mut S, n: i64) {
        let mut old = [0f32; FADE_SAMPLES];
        for o in old.iter_mut() {
            *o = self.take(src).0;
        }
        if n > 0 {
            // Drop n: crossfade old[pos..pos+96] into new[pos+n..pos+n+96].
            let n = n as u64;
            self.drops = self.drops.saturating_add(1);
            self.dropped = self.dropped.saturating_add(n);
            let mut new = [0f32; FADE_SAMPLES];
            let mut newpos = [0u64; FADE_SAMPLES];
            if n >= FADE_SAMPLES as u64 {
                self.skip(src, n - FADE_SAMPLES as u64);
                for (v, p) in new.iter_mut().zip(newpos.iter_mut()) {
                    (*v, *p) = self.take(src);
                }
            } else {
                // Overlap: new starts inside old.
                let k = n as usize;
                let mut extra = [0f32; FADE_SAMPLES];
                for e in extra.iter_mut().take(k) {
                    *e = self.take(src).0;
                }
                let base = self.pos.saturating_sub(FADE_SAMPLES as u64);
                for i in 0..FADE_SAMPLES {
                    let j = i + k;
                    let v = if j < FADE_SAMPLES {
                        old.get(j).copied().unwrap_or(0.0)
                    } else {
                        extra.get(j - FADE_SAMPLES).copied().unwrap_or(0.0)
                    };
                    if let (Some(nv), Some(np)) = (new.get_mut(i), newpos.get_mut(i)) {
                        *nv = v;
                        *np = base.saturating_add(i as u64);
                    }
                }
            }
            for i in 0..FADE_SAMPLES {
                let w = self.fade.out(i);
                let mixed = old.get(i).copied().unwrap_or(0.0) * w
                    + new.get(i).copied().unwrap_or(0.0) * (1.0 - w);
                if let (Some(q), Some(qp)) = (self.queue.get_mut(i), self.qpos.get_mut(i)) {
                    *q = mixed;
                    *qp = newpos.get(i).copied().unwrap_or(0);
                }
            }
        } else {
            // Insert |n|: fade out old, |n| zeros, then fade the stream back in.
            let p0 = self.pos.saturating_sub(FADE_SAMPLES as u64);
            for (i, o) in old.iter().enumerate() {
                if let (Some(q), Some(qp)) = (self.queue.get_mut(i), self.qpos.get_mut(i)) {
                    *q = o * self.fade.out(i);
                    *qp = p0.saturating_add(i as u64);
                }
            }
            self.zeros = n.unsigned_abs();
            self.fade_in = 0;
            self.inserts = self.inserts.saturating_add(1);
            self.inserted = self.inserted.saturating_add(self.zeros);
        }
        self.qlen = FADE_SAMPLES;
        self.qidx = 0;
    }

    fn next<S: SampleSource>(&mut self, src: &mut S) -> (f32, u64) {
        if self.qidx < self.qlen {
            let i = self.qidx;
            self.qidx += 1;
            return (
                self.queue.get(i).copied().unwrap_or(0.0),
                self.qpos.get(i).copied().unwrap_or(0),
            );
        }
        if self.zeros > 0 {
            self.zeros -= 1;
            if self.zeros == 0 && self.offset_zeros > 0 {
                // §11.2.5: the next offset chunk follows back to back (no fade in between).
                let c = self.offset_zeros.min(self.chunk_cap.max(1));
                self.offset_zeros -= c;
                self.zeros = c;
                self.inserts = self.inserts.saturating_add(1);
                self.inserted = self.inserted.saturating_add(c);
            }
            return (0.0, self.pos);
        }
        if self.pending != 0 {
            let n = core::mem::take(&mut self.pending);
            self.start_shift(src, n);
            return self.next(src);
        }
        let (mut s, p) = self.take(src);
        if self.fade_in < FADE_SAMPLES {
            s *= self.fade.fade_in(self.fade_in);
            self.fade_in += 1;
        }
        (s, p)
    }
}

#[derive(Debug, Clone, Copy, Default)]
struct Checkpoint {
    frame: u64,
    pos: f64,
    ratio: f64,
}

/// Jitter buffer → drop/insert stage → drift resampler → device frames.
pub struct Playout {
    resampler: Resampler,
    pll: DriftPll,
    stage: Stage,
    posring: Vec<u64>,
    posw: usize,
    ratio: f64,
    out_frames: u64,
    cps: [Checkpoint; 64],
    cpw: usize,
    cpn: usize,
    last_ts_ns: Option<i64>,
    /// §11.2.5: an offset step is queued or still being rendered.
    offset_active: bool,
    /// Stage output samples delivered since the stage became idle (completion detection).
    idle_samples: u64,
    /// No poll for timestamps with `framePosition` below this frame (§11.2.5).
    offset_done_frame: u64,
}

/// One §11.2.5 offset step (D22).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct OffsetStep {
    /// `S_new − S_old`, µs (positive = play later).
    pub delta_us: i64,
    /// `−round_half_even(delta_us·0.048)`; stage convention (positive = drop, negative = insert).
    pub samples: i64,
    /// Stage actions: 1 for a drop or an insert ≤ C_samples, otherwise
    /// `ceil(|samples| / C_samples)`; 0 if `samples == 0`.
    pub chunks: u32,
}

/// `round_half_even(delta_us · 0.048)` exactly: `0.048 = 6/125`, and with an odd denominator a
/// tie can never occur, so this is round-to-nearest in integer arithmetic.
fn us_to_samples_rounded(delta_us: i64) -> i64 {
    let num = i128::from(delta_us) * 6;
    let q = num.div_euclid(125);
    let r = num.rem_euclid(125);
    let v = if 2 * r > 125 { q + 1 } else { q };
    i64::try_from(v).unwrap_or(if v < 0 { i64::MIN } else { i64::MAX })
}

impl Playout {
    /// `start_pos` = stream position of the first sample taken from the source.
    pub fn new(start_pos: u64, pll: PllParams) -> Self {
        let resampler = Resampler::default_pll();
        let taps = resampler.taps();
        Self {
            resampler,
            pll: DriftPll::new(pll),
            stage: Stage::new(start_pos),
            posring: vec![start_pos; taps],
            posw: 0,
            ratio: 1.0,
            out_frames: 0,
            cps: [Checkpoint::default(); 64],
            cpw: 0,
            cpn: 0,
            last_ts_ns: None,
            offset_active: false,
            idle_samples: 0,
            offset_done_frame: 0,
        }
    }

    /// D22 (§11.2.5): applies a change of `S = role_offset + nudge − device_latency` as one
    /// immediate crossfaded timeline step. Range-checks exactly like
    /// [`Schedule::set_role_offset`] / [`Schedule::set_local_offsets`] (`Err(InvalidArg)` with
    /// nothing changed). Updates `sched`, queues the stage action for the next render,
    /// suppresses polls until it completes, and discards any pending §11.2.4 candidate without
    /// counting it. Returns `Ok(None)` if `S` is unchanged. Allocation-free; call it from the
    /// render thread (not the device callback).
    pub fn apply_offset_change(
        &mut self,
        sched: &mut Schedule,
        role_offset_us: i32,
        nudge_us: i32,
        device_latency_us: i32,
    ) -> Result<Option<OffsetStep>> {
        // Validate the final triple at once (D23 applies to the new pair, not field by field).
        Schedule::validate_offsets(role_offset_us, nudge_us, device_latency_us)?;
        let next = Schedule {
            role_offset_us,
            nudge_us,
            device_latency_us,
            ..*sched
        };
        let s_old = i64::from(sched.role_offset_us) + i64::from(sched.nudge_us)
            - i64::from(sched.device_latency_us);
        let s_new = i64::from(next.role_offset_us) + i64::from(next.nudge_us)
            - i64::from(next.device_latency_us);
        *sched = next;
        let delta_us = s_new - s_old;
        if delta_us == 0 {
            return Ok(None);
        }
        let samples = us_to_samples_rounded(delta_us).saturating_neg();
        if samples == 0 {
            return Ok(Some(OffsetStep {
                delta_us,
                samples,
                chunks: 0,
            }));
        }
        let cap = u64::try_from(self.pll.capacity_samples())
            .unwrap_or(0)
            .max(1);
        let chunks = if samples > 0 {
            1
        } else {
            u32::try_from(samples.unsigned_abs().div_ceil(cap)).unwrap_or(u32::MAX)
        };
        self.queue_offset_samples(samples, cap);
        self.pll.discard_candidate();
        self.offset_active = true;
        self.idle_samples = 0;
        Ok(Some(OffsetStep {
            delta_us,
            samples,
            chunks,
        }))
    }

    /// True while an offset step is queued or not yet fully rendered.
    pub fn offset_step_pending(&self) -> bool {
        self.offset_active
    }

    /// Queues `n` stage samples (positive = drop, negative = insert). Inserts beyond the
    /// current chunk are chained onto the silence run (≤ `cap` each, back to back).
    fn queue_offset_samples(&mut self, n: i64, cap: u64) {
        let st = &mut self.stage;
        st.chunk_cap = cap;
        if n > 0 {
            // A drop first cancels offset silence not yet queued, then the rest is a drop.
            let mut d = n.unsigned_abs();
            let cancel = d.min(st.offset_zeros);
            st.offset_zeros -= cancel;
            d -= cancel;
            if d > 0 {
                st.pending = st
                    .pending
                    .saturating_add(i64::try_from(d).unwrap_or(i64::MAX));
            }
            return;
        }
        let mut ins = n.unsigned_abs();
        if st.pending > 0 {
            // Net against a queued drop.
            let m = st.pending.unsigned_abs().min(ins);
            st.pending -= i64::try_from(m).unwrap_or(0);
            ins -= m;
        }
        if ins > 0 && st.pending == 0 && st.zeros == 0 {
            let first = ins.min(cap);
            st.pending = -i64::try_from(first).unwrap_or(i64::MAX);
            ins -= first;
        }
        // Anything left follows the current silence run back to back.
        st.offset_zeros = st.offset_zeros.saturating_add(ins);
    }

    pub fn ratio(&self) -> f64 {
        self.ratio
    }
    pub fn pll(&self) -> &DriftPll {
        &self.pll
    }
    /// Output frames rendered so far (the device `framePosition` of the next frame, when the
    /// device started at 0 with this playout).
    pub fn frames_rendered(&self) -> u64 {
        self.out_frames
    }

    /// Stream position currently at the resampler's interpolation point.
    fn center_pos(&self) -> f64 {
        let t = self.posring.len();
        // posring holds the last `t` pushed positions; oldest at `posw`.
        let lag = self.resampler.center_lag();
        let base_back = lag.ceil() as usize; // samples back from newest
        let frac = base_back as f64 - lag;
        let idx_newest = (self.posw + t - 1) % t;
        let idx = (idx_newest + t - base_back.min(t - 1)) % t;
        self.posring.get(idx).copied().unwrap_or(0) as f64 + frac
    }

    /// Renders `out.len()` frames (allocation-free).
    pub fn render<S: SampleSource>(&mut self, out: &mut [f32], src: &mut S) {
        // §11.2.5 completion: once the stage has been idle for a full resampler window, the
        // checkpoint recorded now maps frames to post-step positions only.
        if self.offset_active && self.stage.idle() && self.idle_samples >= self.posring.len() as u64
        {
            self.offset_active = false;
            self.offset_done_frame = self.out_frames;
        }
        let cp = Checkpoint {
            frame: self.out_frames,
            pos: self.center_pos(),
            ratio: self.ratio,
        };
        if let Some(slot) = self.cps.get_mut(self.cpw) {
            *slot = cp;
        }
        self.cpw = (self.cpw + 1) % self.cps.len();
        self.cpn = (self.cpn + 1).min(self.cps.len());
        let Self {
            resampler,
            stage,
            posring,
            posw,
            ratio,
            idle_samples,
            ..
        } = self;
        let t = posring.len();
        let mut pull = || {
            let (s, p) = stage.next(src);
            *idle_samples = if stage.idle() {
                idle_samples.saturating_add(1)
            } else {
                0
            };
            if let Some(slot) = posring.get_mut(*posw) {
                *slot = p;
            }
            *posw = (*posw + 1) % t;
            f64::from(s)
        };
        for o in out.iter_mut() {
            *o = resampler.next_sample(*ratio, &mut pull) as f32;
        }
        self.out_frames += out.len() as u64;
    }

    /// Stream position written at device output frame `frame` (SPEC §11.2 mapping).
    pub fn stream_pos_at_frame(&self, frame: u64) -> Option<f64> {
        let mut best: Option<Checkpoint> = None;
        for cp in self.cps.iter().take(self.cpn) {
            if cp.frame <= frame && best.map_or(true, |b| cp.frame > b.frame) {
                best = Some(*cp);
            }
        }
        let cp = best?;
        Some(cp.pos + (frame - cp.frame) as f64 * cp.ratio)
    }

    /// Restart PLL seeding (AAudio stream open/re-open, new authenticated session; §11.2.1).
    pub fn start_seeding(&mut self) {
        self.pll.start_seeding();
        self.last_ts_ns = None;
    }

    /// New STREAM_START epoch on the same session and AAudio stream (§11.2.1).
    pub fn on_new_epoch(&mut self) {
        self.pll.on_new_epoch();
    }

    /// Inserted silence still pending in the stage (scheduled or being played), samples.
    pub fn pending_insert_samples(&self) -> u64 {
        let scheduled = if self.stage.pending < 0 {
            self.stage.pending.unsigned_abs()
        } else {
            0
        };
        scheduled.saturating_add(self.stage.zeros)
    }

    /// Feeds an AAudio timestamp `(frame_position, time_ns)` (CLOCK_MONOTONIC) to the PLL via
    /// [`DriftPll::poll`] (the timestamp also feeds the seeding DAC fit). `skew_ppm` is the
    /// Kalman skew, only while `clock_locked`. Updates the ratio and schedules a hard resync
    /// when needed. Returns `None` if the frame is unknown, or (§11.2.4) without polling while
    /// inserted silence is still pending.
    pub fn on_timestamp(
        &mut self,
        frame_position: u64,
        time_ns: i64,
        theta_us: f64,
        skew_ppm: Option<f64>,
        sched: &Schedule,
    ) -> Option<PllUpdate> {
        if self.pending_insert_samples() > 0 {
            return None;
        }
        // §11.2.5: no poll for timestamps earlier than an offset step's completion frame.
        if self.offset_active || frame_position < self.offset_done_frame {
            return None;
        }
        let pos = self.stream_pos_at_frame(frame_position)?;
        let e_us = time_ns as f64 / 1000.0 - sched.target_dac_us(pos, theta_us);
        let dt = match self.last_ts_ns {
            Some(prev) => time_ns.saturating_sub(prev) as f64 * 1e-9,
            None => 0.0,
        };
        self.last_ts_ns = Some(time_ns);
        let u = self
            .pll
            .poll(e_us, dt, Some((frame_position, time_ns)), skew_ppm);
        self.ratio = u.ratio;
        if let Some(n) = u.resync_samples {
            // §11.2.4 cap: the total inserted silence pending never exceeds C_samples.
            let cap = self.pll.capacity_samples();
            self.stage.pending = self.stage.pending.saturating_add(n).max(-cap);
        }
        Some(u)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;
    use crate::pll::ResyncKind;

    /// A source whose sample value encodes its stream position.
    struct Ramp {
        pos: u64,
    }
    impl SampleSource for Ramp {
        fn read(&mut self, out: &mut [f32]) {
            for o in out.iter_mut() {
                *o = (self.pos % 1000) as f32 / 1000.0;
                self.pos += 1;
            }
        }
        fn skip(&mut self, n: usize) {
            self.pos += n as u64;
        }
    }

    struct Sine {
        pos: u64,
    }
    impl SampleSource for Sine {
        fn read(&mut self, out: &mut [f32]) {
            for o in out.iter_mut() {
                *o = (2.0 * core::f64::consts::PI * 440.0 * self.pos as f64 / 48_000.0).sin()
                    as f32
                    * 0.5;
                self.pos += 1;
            }
        }
        fn skip(&mut self, n: usize) {
            self.pos += n as u64;
        }
    }

    /// Wraps a real `AudioReceiver`, counting samples requested through `read`/`skip` calls.
    struct CountingSource {
        rx: crate::rx::AudioReceiver,
        read_calls: u64,
        read_samples: u64,
        skipped: u64,
    }
    impl SampleSource for CountingSource {
        fn read(&mut self, out: &mut [f32]) {
            self.read_calls += 1;
            self.read_samples += out.len() as u64;
            self.rx.read(out);
        }
        fn skip(&mut self, n: usize) {
            self.skipped = self.skipped.saturating_add(n as u64);
            self.rx.skip(n);
        }
    }

    /// FAIL-1: a bogus timestamp (time_ns from jni) must not make the hard resync's work
    /// proportional to its size. Each case finishes within a bounded number of source reads
    /// and bounded receiver finalization work, with no panic.
    #[test]
    fn bogus_timestamps_resync_with_bounded_work() {
        use crate::audio::{Mode, StreamContext};
        for time_ns in [10_000_000_000_000i64, i64::MAX, 0] {
            let ctx = StreamContext {
                mode: Mode::Pcm16,
                epoch: 1,
                start_pts_us: 1_000_000,
            };
            let rx = crate::rx::AudioReceiver::new(ctx, 150, 0).unwrap();
            let cap = rx.capacity() as u64;
            let mut src = CountingSource {
                rx,
                read_calls: 0,
                read_samples: 0,
                skipped: 0,
            };
            let mut p = Playout::new(0, PllParams::default());
            let sched = Schedule::new(1_000_000);
            let mut out = [0f32; 240];
            p.render(&mut out, &mut src);
            // §11.2.4: the first wild sample is held; the next poll confirms the step.
            let held = p.on_timestamp(0, time_ns, 0.0, None, &sched).unwrap();
            assert!(held.held && held.resync_samples.is_none());
            let u = p.on_timestamp(0, time_ns, 0.0, None, &sched).unwrap();
            let n = u.resync_samples.unwrap();
            let want = if time_ns == 0 {
                ResyncKind::CappedInsert
            } else {
                ResyncKind::Reanchor
            };
            assert_eq!(u.resync_kind, Some(want));
            if time_ns == 0 {
                assert_eq!(n, -12_000, "capped at C_samples");
                // No poll while the inserted silence is pending.
                assert!(p.pending_insert_samples() > 0);
                assert!(p.on_timestamp(0, time_ns, 0.0, None, &sched).is_none());
            }
            let work_before = src.rx.work();
            for _ in 0..20 {
                p.render(&mut out, &mut src);
                assert!(out.iter().all(|s| s.is_finite()));
            }
            let work = src.rx.work() - work_before;
            eprintln!(
                "time_ns={time_ns}: resync n={n}, read calls {}, samples read {}, skipped {}, finalize work {work}",
                src.read_calls, src.read_samples, src.skipped
            );
            // 20 renders of 240 frames read ~4 800 samples plus a 96-sample crossfade.
            assert!(src.read_calls <= 200, "read calls {}", src.read_calls);
            assert!(
                src.read_samples <= 10_000,
                "samples read {}",
                src.read_samples
            );
            // Finalization never exceeds two capacities plus the normal read horizon.
            assert!(work <= 2 * cap + 10_000, "finalize work {work}");
            if n > 0 {
                assert!(src.skipped > 0);
                assert!(src.rx.stats().concealed_samples > 0);
            }
        }
    }

    /// RA4: Stage drops of u64::MAX/2 (twice) and i64::MAX do not panic, positions saturate
    /// at u64::MAX, and each skip performs at most capacity/64 + 2 block reads.
    #[test]
    fn ra4_saturating_drops() {
        use crate::audio::{Mode, StreamContext};
        let ctx = StreamContext {
            mode: Mode::Pcm16,
            epoch: 1,
            start_pts_us: 1_000_000,
        };
        let rx = crate::rx::AudioReceiver::new(ctx, 150, 0).unwrap();
        let cap = rx.capacity() as u64;
        let mut src = CountingSource {
            rx,
            read_calls: 0,
            read_samples: 0,
            skipped: 0,
        };
        let mut p = Playout::new(0, PllParams::default());
        let mut out = [0f32; 240];
        p.render(&mut out, &mut src);
        for (i, n) in [(u64::MAX / 2) as i64, (u64::MAX / 2) as i64, i64::MAX]
            .into_iter()
            .enumerate()
        {
            p.stage.pending = n;
            let calls_before = src.read_calls;
            p.render(&mut out, &mut src); // performs the drop, then renders 240 frames
            let reads = src.read_calls - calls_before;
            eprintln!(
                "RA4 drop {i}: n = {n}, block reads {reads}, stage pos {}",
                p.stage.pos
            );
            assert!(reads <= cap / 64 + 2, "drop {i}: {reads} block reads");
            assert!(out.iter().all(|v| v.is_finite()));
        }
        assert_eq!(p.stage.pos, u64::MAX);
        assert_eq!(src.rx.read_pos(), u64::MAX);
        // Inserts never exceed C_samples pending.
        let mut p = Playout::new(0, PllParams::default());
        p.stage.pending = p
            .stage
            .pending
            .saturating_add(-1_000_000)
            .max(-p.pll.capacity_samples());
        assert_eq!(p.pending_insert_samples(), 12_000);
    }

    // ---------------------------------------------------------------- §11.2.5 (D22) OC tests

    /// Ideal device + ideal source + Playout in TRACKING (§11.2.5 harness).
    struct Oc {
        p: Playout,
        sched: Schedule,
        src: Sine,
        out: [f32; 480],
    }

    const T_DEV0_NS: i64 = 10_000_000_500;

    impl Oc {
        fn time_ns(frames: u64) -> i64 {
            T_DEV0_NS + (frames as f64 * 1e9 / 48_000.0).round() as i64 + 20_000_000
        }
        /// True presentation error at device frame `f`, µs.
        fn e_at(&self, f: u64) -> f64 {
            Self::time_ns(f) as f64 / 1000.0
                - self
                    .sched
                    .target_dac_us(self.p.stream_pos_at_frame(f).unwrap(), 0.0)
        }
        fn new(role: i32, nudge: i32, latency: i32) -> Self {
            // e = t_dev0 + 20 ms + 33 samples (resampler lag) − start − S = 0.
            let s = i64::from(role) + i64::from(nudge) - i64::from(latency);
            let start = T_DEV0_NS / 1000 + 20_000 + 687 - s;
            let mut sched = Schedule::new(start as u64);
            sched.set_local_offsets(nudge, latency).unwrap();
            sched.set_role_offset(role).unwrap();
            let mut oc = Self {
                p: Playout::new(0, PllParams::default()),
                sched,
                src: Sine { pos: 0 },
                out: [0.0; 480],
            };
            for _ in 0..130 {
                oc.step_100ms();
            }
            assert_eq!(oc.p.pll().state(), crate::pll::PllState::Tracking);
            let f = oc.p.frames_rendered();
            assert!(oc.e_at(f).abs() <= 1.0, "steady state e {}", oc.e_at(f));
            oc
        }
        /// 100 ms of rendering, then one AAudio timestamp; returns the PLL update, if polled.
        fn step_100ms(&mut self) -> Option<PllUpdate> {
            for _ in 0..10 {
                self.p.render(&mut self.out, &mut self.src);
                assert!(self.p.pending_insert_samples() <= 12_000);
            }
            let f = self.p.frames_rendered();
            self.p
                .on_timestamp(f, Self::time_ns(f), 0.0, None, &self.sched)
        }
        fn counters(&self) -> (u32, u64, u32, u64) {
            (
                self.p.stage.drops,
                self.p.stage.dropped,
                self.p.stage.inserts,
                self.p.stage.inserted,
            )
        }
    }

    /// Runs one OC case: applies the change, renders until the first poll afterwards, and
    /// checks §11.2.5. Returns (step, Δ counters, |e_after − e_before|, suppressed polls).
    fn oc_case(
        oc: &mut Oc,
        role: i32,
        nudge: i32,
        latency: i32,
    ) -> (OffsetStep, (u32, u64, u32, u64), f64, u32) {
        let f0 = oc.p.frames_rendered();
        let e_before = oc.e_at(f0);
        let integ = oc.p.pll().integ_for_tests();
        let (glitches, state) = (oc.p.pll().glitches(), oc.p.pll().state());
        let c0 = oc.counters();
        let step =
            oc.p.apply_offset_change(&mut oc.sched, role, nudge, latency)
                .unwrap()
                .unwrap();
        assert_eq!(
            (
                oc.sched.role_offset_us,
                oc.sched.nudge_us,
                oc.sched.device_latency_us
            ),
            (role, nudge, latency)
        );
        // The step happens at the next render; a timestamp before its completion frame is not
        // polled (returns None, PLL untouched).
        assert!(oc.p.offset_step_pending());
        oc.p.render(&mut oc.out, &mut oc.src);
        let fp = oc.p.frames_rendered();
        assert!(oc
            .p
            .on_timestamp(fp, Oc::time_ns(fp), 0.0, None, &oc.sched)
            .is_none());
        let mut suppressed = 1u32;
        let upd = loop {
            match oc.step_100ms() {
                Some(u) => break u,
                None => {
                    suppressed += 1;
                    assert!(suppressed < 50, "polls never resumed");
                    assert_eq!(oc.p.pll().integ_for_tests().to_bits(), integ.to_bits());
                }
            }
        };
        let f = oc.p.frames_rendered();
        assert!(f >= oc.p.offset_done_frame && !oc.p.offset_step_pending());
        assert!(oc.p.offset_done_frame > f0);
        // A late-arriving timestamp for a frame before the completion frame is still not polled.
        let early = oc.p.offset_done_frame - 1;
        assert!(oc
            .p
            .on_timestamp(early, Oc::time_ns(early), 0.0, None, &oc.sched)
            .is_none());
        // PLL untouched by the step; the first poll afterwards is an ordinary one.
        assert!(!upd.held && upd.resync_samples.is_none(), "{upd:?}");
        assert_eq!(oc.p.pll().glitches(), glitches);
        assert_eq!(oc.p.pll().state(), state);
        let e_after = oc.e_at(f);
        let c1 = oc.counters();
        (
            step,
            (c1.0 - c0.0, c1.1 - c0.1, c1.2 - c0.2, c1.3 - c0.3),
            (e_after - e_before).abs(),
            suppressed,
        )
    }

    /// OC1: +7 300 µs → one crossfaded insert of 350 samples; polls suppressed until done.
    #[test]
    fn oc1_calibration_offset_insert() {
        let mut oc = Oc::new(0, 0, 0);
        let (step, d, de, sup) = oc_case(&mut oc, 7_300, 0, 0);
        eprintln!("OC1: {step:?}, stage Δ (drops, dropped, inserts, inserted) = {d:?}, |e_after − e_before| = {de:.2} µs, suppressed polls {sup}");
        assert_eq!(
            step,
            OffsetStep {
                delta_us: 7_300,
                samples: -350,
                chunks: 1
            }
        );
        assert_eq!(d, (0, 0, 1, 350));
        assert!(de <= 1e6 / 48_000.0, "{de}");
    }

    /// OC2: −7 300 µs → one crossfaded drop of 350 samples.
    #[test]
    fn oc2_negative_offset_drop() {
        let mut oc = Oc::new(10_000, 0, 0);
        let (step, d, de, sup) = oc_case(&mut oc, 2_700, 0, 0);
        eprintln!("OC2: {step:?}, stage Δ = {d:?}, |e_after − e_before| = {de:.2} µs, suppressed polls {sup}");
        assert_eq!(
            step,
            OffsetStep {
                delta_us: -7_300,
                samples: 350,
                chunks: 1
            }
        );
        assert_eq!(d, (1, 350, 0, 0));
        assert!(de <= 1e6 / 48_000.0, "{de}");
    }

    /// OC3: +5 µs rounds to 0 samples: schedule updated, no stage action, no suppression.
    #[test]
    fn oc3_sub_sample_change() {
        let mut oc = Oc::new(0, 0, 0);
        let c0 = oc.counters();
        let step = oc.p.apply_offset_change(&mut oc.sched, 5, 0, 0).unwrap();
        assert_eq!(
            step,
            Some(OffsetStep {
                delta_us: 5,
                samples: 0,
                chunks: 0
            })
        );
        assert_eq!(oc.sched.role_offset_us, 5);
        assert!(!oc.p.offset_step_pending());
        assert!(oc.step_100ms().is_some(), "no suppression");
        assert_eq!(oc.counters(), c0);
        // S unchanged → Ok(None) (nudge and latency move together).
        let mut oc = Oc::new(0, 1_000, 1_000);
        assert_eq!(
            oc.p.apply_offset_change(&mut oc.sched, 0, 3_000, 3_000)
                .unwrap(),
            None
        );
        assert_eq!(
            (oc.sched.nudge_us, oc.sched.device_latency_us),
            (3_000, 3_000)
        );
    }

    /// OC4: +300 000 µs (above C) → −14 400 samples in 2 chunks (12 000 + 2 400) back to back;
    /// pending silence ≤ 12 000 (checked every render); polls suppressed until both complete.
    #[test]
    fn oc4_insert_above_capacity_is_chunked() {
        let mut oc = Oc::new(-100_000, -50_000, 150_000); // S = −300 000
        let (step, d, de, sup) = oc_case(&mut oc, 0, 0, 0); // S = 0
        eprintln!("OC4: {step:?}, stage Δ = {d:?}, |e_after − e_before| = {de:.2} µs, suppressed polls {sup}");
        assert_eq!(
            step,
            OffsetStep {
                delta_us: 300_000,
                samples: -14_400,
                chunks: 2
            }
        );
        assert_eq!(d, (0, 0, 2, 14_400));
        assert!(sup >= 3, "14 400 samples = 300 ms of suppression at least");
        assert!(de <= 1e6 / 48_000.0, "{de}");
    }

    /// OC5: out-of-range arguments (incl. D23) give Err(InvalidArg) with nothing changed; a
    /// pending §11.2.4 candidate is discarded without counting a glitch.
    #[test]
    fn oc5_invalid_changes_and_candidate_discard() {
        let mut oc = Oc::new(0, 0, 0);
        let (sched, c0) = (oc.sched, oc.counters());
        let integ = oc.p.pll().integ_for_tests();
        for (r, n, l) in [
            (100_001, 0, 0),
            (-100_001, 0, 0),
            (0, 50_001, 0),
            (0, -50_001, 0),
            (0, 0, -1),
            (0, 0, 200_001),
            (60_000, 40_001, 0),
            (100_000, 1, 0),
            // FAIL-1: i32 extremes for every argument (i32::MIN.abs() used to overflow).
            (i32::MIN, 0, 0),
            (i32::MAX, 0, 0),
            (0, i32::MIN, 0),
            (0, i32::MAX, 0),
            (0, 0, i32::MIN),
            (0, 0, i32::MAX),
            (i32::MAX, i32::MAX, i32::MIN),
            (i32::MIN, i32::MIN, i32::MAX),
        ] {
            assert!(
                matches!(
                    oc.p.apply_offset_change(&mut oc.sched, r, n, l),
                    Err(Error::InvalidArg(_))
                ),
                "{r} {n} {l}"
            );
            assert_eq!(oc.sched, sched);
            assert_eq!(oc.counters(), c0);
            assert!(!oc.p.offset_step_pending());
            assert_eq!(oc.p.pll().integ_for_tests().to_bits(), integ.to_bits());
        }
        // D23 boundary: exactly 100 000 is accepted.
        assert!(oc
            .p
            .apply_offset_change(&mut oc.sched, 60_000, 40_000, 0)
            .unwrap()
            .is_some());
        while oc.step_100ms().is_none() {}
        // Candidate pending at the change → discarded, no glitch.
        let mut oc = Oc::new(0, 0, 0);
        let f = oc.p.frames_rendered();
        let held =
            oc.p.on_timestamp(f, Oc::time_ns(f) + 5_000_000_000, 0.0, None, &oc.sched)
                .unwrap();
        assert!(held.held);
        let g = oc.p.pll().glitches();
        let (_, _, de, _) = oc_case(&mut oc, 7_300, 0, 0);
        assert_eq!(oc.p.pll().glitches(), g, "discarded without counting");
        assert!(de <= 1e6 / 48_000.0);
    }

    /// OC6 (D23, §11.1/§11.2.5): role_offset + nudge ≤ +100 000 µs (device latency is not
    /// part of the clamp). (80 000, 20 000) accepted; (80 000, 21 000) rejected by
    /// apply_offset_change and both Schedule setters with schedule, stage and PLL unchanged;
    /// (100 000, −50 000) and (−100 000, 50 000) accepted.
    #[test]
    fn oc6_positive_shift_clamp() {
        // apply_offset_change.
        let mut oc = Oc::new(0, 0, 0);
        assert!(oc
            .p
            .apply_offset_change(&mut oc.sched, 80_000, 20_000, 0)
            .unwrap()
            .is_some());
        while oc.step_100ms().is_none() {}
        let (sched, c0) = (oc.sched, oc.counters());
        let (integ, glitches, state) = (
            oc.p.pll().integ_for_tests(),
            oc.p.pll().glitches(),
            oc.p.pll().state(),
        );
        assert!(matches!(
            oc.p.apply_offset_change(&mut oc.sched, 80_000, 21_000, 0),
            Err(Error::InvalidArg(_))
        ));
        assert!(
            matches!(
                oc.p.apply_offset_change(&mut oc.sched, 80_000, 21_000, 200_000),
                Err(Error::InvalidArg(_))
            ),
            "latency does not relax the clamp"
        );
        assert_eq!(oc.sched, sched);
        assert_eq!(oc.counters(), c0);
        assert!(!oc.p.offset_step_pending());
        assert_eq!(oc.p.pll().integ_for_tests().to_bits(), integ.to_bits());
        assert_eq!(
            (oc.p.pll().glitches(), oc.p.pll().state()),
            (glitches, state)
        );
        for (r, n) in [(100_000, -50_000), (-100_000, 50_000)] {
            assert!(
                oc.p.apply_offset_change(&mut oc.sched, r, n, 0).is_ok(),
                "{r} {n}"
            );
            while oc.step_100ms().is_none() {}
        }
        // Schedule setters.
        let mut s = Schedule::new(0);
        s.set_role_offset(80_000).unwrap();
        s.set_local_offsets(20_000, 0).unwrap(); // sum exactly 100 000
        let before = s;
        assert!(matches!(
            s.set_local_offsets(21_000, 0),
            Err(Error::InvalidArg(_))
        ));
        assert_eq!(s, before);
        let mut s = Schedule::new(0);
        s.set_local_offsets(21_000, 0).unwrap();
        s.set_role_offset(79_000).unwrap();
        let before = s;
        assert!(matches!(
            s.set_role_offset(80_000),
            Err(Error::InvalidArg(_))
        ));
        assert_eq!(s, before);
        let mut s = Schedule::new(0);
        s.set_local_offsets(-50_000, 0).unwrap();
        s.set_role_offset(100_000).unwrap();
        let mut s = Schedule::new(0);
        s.set_role_offset(-100_000).unwrap();
        s.set_local_offsets(50_000, 0).unwrap();
        // FAIL-1: i32 extremes on both setters → Err(InvalidArg), nothing changed.
        let before = s;
        for v in [i32::MIN, i32::MAX] {
            assert!(
                matches!(s.set_role_offset(v), Err(Error::InvalidArg(_))),
                "role {v}"
            );
            assert!(
                matches!(s.set_local_offsets(v, 0), Err(Error::InvalidArg(_))),
                "nudge {v}"
            );
            assert!(
                matches!(s.set_local_offsets(0, v), Err(Error::InvalidArg(_))),
                "latency {v}"
            );
            assert!(
                matches!(s.set_local_offsets(v, v), Err(Error::InvalidArg(_))),
                "both {v}"
            );
            assert_eq!(s, before);
        }
        // … and through apply_offset_change on a live Playout.
        let mut oc = Oc::new(0, 0, 0);
        let (sched, c0) = (oc.sched, oc.counters());
        for (r, n, l) in [
            (i32::MIN, 0, 0),
            (0, i32::MIN, 0),
            (0, 0, i32::MIN),
            (i32::MAX, 0, 0),
            (0, i32::MAX, 0),
            (0, 0, i32::MAX),
        ] {
            assert!(matches!(
                oc.p.apply_offset_change(&mut oc.sched, r, n, l),
                Err(Error::InvalidArg(_))
            ));
            assert_eq!(
                (oc.sched, oc.counters(), oc.p.offset_step_pending()),
                (sched, c0, false)
            );
        }
    }

    #[test]
    fn schedule_formula_and_ranges() {
        let mut s = Schedule::new(9_000_150_000);
        s.set_role_offset(2_000).unwrap();
        s.set_local_offsets(-1_000, 30_000).unwrap();
        let t = s.target_dac_us(48_000.0, 4_000_002_998.0);
        assert_eq!(
            t,
            9_000_150_000.0 + 1_000_000.0 - 4_000_002_998.0 + 2_000.0 - 1_000.0 - 30_000.0
        );
        assert!((s.stream_pos_due(t, 4_000_002_998.0) - 48_000.0).abs() < 1e-6);
        assert!(s.set_local_offsets(50_001, 0).is_err());
        assert!(s.set_local_offsets(0, -1).is_err());
        assert!(s.set_local_offsets(0, 200_001).is_err());
        assert!(s.set_role_offset(100_001).is_err());
        assert!(s.set_role_offset(-100_000).is_ok());
    }

    #[test]
    fn mapping_tracks_stream_position() {
        let mut p = Playout::new(1000, PllParams::default());
        let mut src = Ramp { pos: 1000 };
        let mut out = [0f32; 480];
        for _ in 0..10 {
            p.render(&mut out, &mut src);
        }
        // At unity ratio the frame → position mapping is affine with the resampler lag.
        let f = 4321;
        let pos = p.stream_pos_at_frame(f).unwrap();
        assert!((pos - (1000.0 + f as f64 - 33.0)).abs() < 0.5, "pos {pos}");
        assert!(p.stream_pos_at_frame(u64::MAX).is_some());
    }

    #[test]
    fn late_timestamp_triggers_drop_and_early_triggers_insert() {
        let sched = Schedule::new(1_000_000);
        // Playing 30 ms late: drop ~1440 samples with a crossfade.
        let mut p = Playout::new(0, PllParams::default());
        let mut src = Sine { pos: 0 };
        let mut out = [0f32; 480];
        p.render(&mut out, &mut src);
        let frame = 100;
        let pos = p.stream_pos_at_frame(frame).unwrap();
        let t_ns = ((sched.target_dac_us(pos, 0.0) + 30_000.0) * 1000.0) as i64;
        // §11.2.4: held first, then confirmed as a crossfaded Step (|e| ≤ C).
        assert!(p.on_timestamp(frame, t_ns, 0.0, None, &sched).unwrap().held);
        let u = p.on_timestamp(frame, t_ns, 0.0, None, &sched).unwrap();
        assert_eq!(u.resync_samples, Some(1440));
        assert_eq!(u.resync_kind, Some(ResyncKind::Step));
        let before = src.pos;
        for _ in 0..4 {
            p.render(&mut out, &mut src);
            assert!(
                out.iter().all(|s| s.abs() <= 0.51),
                "crossfade stays bounded"
            );
        }
        assert!(src.pos >= before + 1440 + 4 * 480 - 100);
        // Playing 25 ms early: insert ~1200 samples (stream stalls).
        let mut p = Playout::new(0, PllParams::default());
        let mut src = Sine { pos: 0 };
        p.render(&mut out, &mut src);
        let pos = p.stream_pos_at_frame(frame).unwrap();
        let t_ns = ((sched.target_dac_us(pos, 0.0) - 25_000.0) * 1000.0) as i64;
        assert!(p.on_timestamp(frame, t_ns, 0.0, None, &sched).unwrap().held);
        let u = p.on_timestamp(frame, t_ns, 0.0, None, &sched).unwrap();
        assert_eq!(u.resync_samples, Some(-1200));
        assert_eq!(u.resync_kind, Some(ResyncKind::Step));
        // While the inserted silence is pending, on_timestamp does not poll.
        assert!(p.pending_insert_samples() > 0);
        assert!(p.on_timestamp(frame, t_ns, 0.0, None, &sched).is_none());
        let before = src.pos;
        for _ in 0..4 {
            p.render(&mut out, &mut src);
        }
        // 1920 output frames consumed only ~1920 − 1200 source samples.
        assert!(src.pos < before + 4 * 480 - 1100);
    }

    #[test]
    fn small_drop_overlap_path() {
        let mut p = Playout::new(0, PllParams::default());
        let mut src = Ramp { pos: 0 };
        let mut out = [0f32; 256];
        p.render(&mut out, &mut src);
        p.stage.pending = 10;
        p.render(&mut out, &mut src);
        p.stage.pending = -10;
        p.render(&mut out, &mut src);
        assert!(out.iter().all(|s| s.is_finite()));
    }

    #[test]
    fn closed_loop_tracks_fast_dac_with_real_resampler() {
        // DAC 50 ppm fast relative to the schedule. Starting 1 ms late, the PLL must pull the
        // error down and drive the ratio below 1 (slowing consumption).
        let sched = Schedule::new(0);
        let mut p = Playout::new(0, PllParams::default());
        let mut src = Sine { pos: 0 };
        let mut out = [0f32; 480];
        let dac_rate = 48_000.0 * (1.0 + 50e-6);
        let mut frames = 0u64;
        let mut last_e = 0.0;
        for step in 0..300 {
            // 100 ms of device frames per step.
            for _ in 0..10 {
                p.render(&mut out, &mut src);
                frames += 480;
            }
            // Device presents frame `frames − 1000` at this peer time; 1 ms initial lateness.
            let f = frames - 1000;
            let t_us = f as f64 / dac_rate * 1e6 + 1_000.0 - 33.0 / 0.048;
            let was_seeding = p.pll().state() == crate::pll::PllState::Seeding;
            let u = p
                .on_timestamp(f, (t_us * 1000.0) as i64, 0.0, None, &sched)
                .unwrap();
            // Only the SEEDING exit poll may carry a (phase-zeroing) resync (§11.2.1).
            let exit_poll = was_seeding && u.state != crate::pll::PllState::Seeding;
            assert!(u.resync_samples.is_none() || exit_poll, "step {step}");
            last_e = u.e_f_us;
        }
        assert!(last_e.abs() < 1_500.0, "e_f {last_e}");
        assert!(p.ratio() < 1.0, "ratio {}", p.ratio());
        // No skew supplied: DAC-only seed of −dac_ppm ≈ −50 ppm, then TRACKING.
        assert_eq!(
            p.pll().seed_quality(),
            Some(crate::pll::SeedQuality::DacOnly)
        );
        assert!(
            (p.pll().seed_ppm().unwrap() + 50.0).abs() < 2.0,
            "{:?}",
            p.pll().seed_ppm()
        );
        assert_eq!(p.pll().state(), crate::pll::PllState::Tracking);
    }
}
