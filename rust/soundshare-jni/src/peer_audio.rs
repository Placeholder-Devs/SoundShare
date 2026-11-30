//! Peer playout state (SPEC §11): one core `Playout` (drift PLL + resampler + drop/insert stage)
//! per authenticated session and AAudio stream, fed across epochs by [`EpochSource`].
//!
//! `Playout` positions form one continuous *virtual* timeline. Each epoch maps onto it with an
//! integer offset `base_v` (a multiple of 48 samples, so the shifted `start_pts_us` stays an exact
//! integer): `virtual = local + base_v`. This lets a new `STREAM_START` epoch reuse the same
//! `Playout` and call `on_new_epoch()`, which keeps the seeded integrator (§11.2.1), instead of
//! rebuilding the PLL.

use soundshare_core::audio::{AudioData, StreamContext};
use soundshare_core::error::{Error, Result};
use soundshare_core::limits::{jitter_capacity_samples, JITTER_EXTRA_MS};
use soundshare_core::playout::{OffsetStep, Playout, SampleSource, Schedule};
use soundshare_core::pll::{PllParams, PllUpdate};
use soundshare_core::rx::{AudioReceiver, RxStats};

/// Jitter buffer of the current epoch, addressed in virtual positions.
#[derive(Default)]
pub struct EpochSource {
    rx: Option<AudioReceiver>,
    base_v: i64,
    cur_v: u64,
    done: RxStats,
}

fn add_stats(a: RxStats, b: RxStats) -> RxStats {
    RxStats {
        pkts_received: a.pkts_received.wrapping_add(b.pkts_received),
        fec_recovered: a.fec_recovered.saturating_add(b.fec_recovered),
        lost: a.lost.saturating_add(b.lost),
        late: a.late.saturating_add(b.late),
        invalid: a.invalid.saturating_add(b.invalid),
        overflow: a.overflow.saturating_add(b.overflow),
        duplicate: a.duplicate.saturating_add(b.duplicate),
        concealed_samples: a.concealed_samples.saturating_add(b.concealed_samples),
    }
}

impl EpochSource {
    /// Next virtual position this source will yield.
    pub fn cur_v(&self) -> u64 {
        self.cur_v
    }

    pub fn rx(&self) -> Option<&AudioReceiver> {
        self.rx.as_ref()
    }
    pub fn rx_mut(&mut self) -> Option<&mut AudioReceiver> {
        self.rx.as_mut()
    }

    /// Receiver statistics summed over every epoch of this session.
    pub fn stats(&self) -> RxStats {
        match &self.rx {
            Some(rx) => add_stats(self.done, rx.stats()),
            None => self.done,
        }
    }

    /// Starts a new epoch mapping; its receiver is installed later by [`Self::install`].
    fn set_base(&mut self, base_v: i64) {
        self.clear();
        self.base_v = base_v;
    }

    fn install(&mut self, rx: AudioReceiver) {
        self.rx = Some(rx);
    }

    /// Ends the current epoch (silence until the next one).
    pub fn clear(&mut self) {
        if let Some(rx) = self.rx.take() {
            self.done = add_stats(self.done, rx.stats());
        }
    }

    /// Local (epoch) position of the playout cursor.
    pub fn local_cursor(&self) -> i64 {
        self.local(self.cur_v)
    }

    fn local(&self, v: u64) -> i64 {
        i64::try_from(v)
            .unwrap_or(i64::MAX)
            .saturating_sub(self.base_v)
    }
}

impl SampleSource for EpochSource {
    fn read(&mut self, out: &mut [f32]) {
        let mut i = 0;
        while i < out.len() {
            let local = self.local(self.cur_v);
            let rest = out.len() - i;
            let Some(rx) = self.rx.as_mut() else {
                out.iter_mut().skip(i).for_each(|s| *s = 0.0);
                self.cur_v = self.cur_v.saturating_add(rest as u64);
                return;
            };
            if local < 0 {
                // Before the epoch's first sample: digital silence.
                let n = (local.unsigned_abs() as usize).min(rest);
                out.iter_mut().skip(i).take(n).for_each(|s| *s = 0.0);
                i += n;
                self.cur_v = self.cur_v.saturating_add(n as u64);
                continue;
            }
            let local = local as u64;
            let rp = rx.read_pos();
            if rp < local {
                rx.skip(usize::try_from(local - rp).unwrap_or(usize::MAX));
            } else if rp > local {
                // The receiver starts at its first received packet (late join): silence until
                // then.
                let n = usize::try_from(rp - local).unwrap_or(usize::MAX).min(rest);
                out.iter_mut().skip(i).take(n).for_each(|s| *s = 0.0);
                i += n;
                self.cur_v = self.cur_v.saturating_add(n as u64);
                continue;
            }
            if let Some(dst) = out.get_mut(i..) {
                rx.read(dst);
            }
            self.cur_v = self.cur_v.saturating_add(rest as u64);
            return;
        }
    }

    fn skip(&mut self, n: usize) {
        let new_v = self.cur_v.saturating_add(n as u64);
        let local_new = self.local(new_v);
        if let Some(rx) = self.rx.as_mut() {
            if local_new > 0 {
                let target = local_new as u64;
                let rp = rx.read_pos();
                if target > rp {
                    rx.skip(usize::try_from(target - rp).unwrap_or(usize::MAX));
                }
            }
        }
        self.cur_v = new_v;
    }
}

/// Peer-local offsets (§11.1).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct LocalOffsets {
    pub role_offset_us: i32,
    pub nudge_us: i32,
    pub device_latency_us: i32,
}

/// D23 host-driven reduction (§11.1, §16.10): the nudge that keeps
/// `role_offset + nudge ≤ 100 000 µs`, i.e. `min(nudge, 100 000 − role_offset)`.
pub fn reduce_nudge(nudge_us: i32, role_offset_us: i32) -> i32 {
    let cap = soundshare_core::limits::POSITIVE_SHIFT_US_MAX - i64::from(role_offset_us);
    i64::from(nudge_us)
        .min(cap)
        .clamp(i64::from(i32::MIN), i64::from(i32::MAX)) as i32
}

/// The full §11.1 rule (ranges + D23) for a final offset triple, as core applies it.
///
/// Overflow-safe for every `i32` (§11.1, §16.2 rev 13a): the ranges are checked first in
/// `i64` arithmetic (no `abs()`, no `i32` subtraction), so out-of-range values such as
/// `i32::MIN` never reach core's checks.
pub fn offsets_valid(o: LocalOffsets) -> bool {
    use soundshare_core::limits::{
        DEVICE_LATENCY_US_MAX, NUDGE_US_MAX, POSITIVE_SHIFT_US_MAX, ROLE_OFFSET_US_MAX,
        ROLE_OFFSET_US_MIN,
    };
    let (r, n, d) = (
        i64::from(o.role_offset_us),
        i64::from(o.nudge_us),
        i64::from(o.device_latency_us),
    );
    let in_range = (i64::from(ROLE_OFFSET_US_MIN)..=i64::from(ROLE_OFFSET_US_MAX)).contains(&r)
        && (-i64::from(NUDGE_US_MAX)..=i64::from(NUDGE_US_MAX)).contains(&n)
        && (0..=i64::from(DEVICE_LATENCY_US_MAX)).contains(&d)
        && r + n <= POSITIVE_SHIFT_US_MAX;
    if !in_range {
        return false;
    }
    let mut probe = Schedule::new(0);
    probe.set_role_offset(o.role_offset_us).is_ok()
        && probe
            .set_local_offsets(o.nudge_us, o.device_latency_us)
            .is_ok()
}

/// Everything the render thread and the network threads share for one session.
pub struct PeerAudio {
    pub playout: Playout,
    pub src: EpochSource,
    /// Schedule in virtual positions.
    pub sched: Schedule,
    pub offsets: LocalOffsets,
    pub playout_delay_ms: u16,
    pub epoch: Option<u32>,
    /// `playout frame = ring index + frame_off`, valid for the output stream `bound_out`.
    pub frame_off: i64,
    /// Generation of the output stream `frame_off` refers to (0 = not bound yet). The render
    /// thread binds it right before the first render into a stream's ring, so ring samples
    /// written before this playout existed (pre-roll silence) never skew the frame map.
    pub bound_out: u64,
    pub last_update: Option<PllUpdate>,
    /// Epoch announced but no data packet received yet (the receiver is created lazily).
    pending: Option<StreamContext>,
}

/// `C = (playout_delay_ms + 100)·1000` µs from SESSION_CONFIG (§11.2.4).
pub fn pll_params_for(playout_delay_ms: u16) -> PllParams {
    PllParams {
        capacity_us: (f64::from(playout_delay_ms) + f64::from(JITTER_EXTRA_MS)) * 1000.0,
        ..PllParams::default()
    }
}

impl PeerAudio {
    pub fn new(playout_delay_ms: u16, offsets: LocalOffsets) -> Self {
        let mut sched = Schedule::new(0);
        apply_offsets(&mut sched, offsets);
        Self {
            playout: Playout::new(0, pll_params_for(playout_delay_ms)),
            src: EpochSource::default(),
            sched,
            offsets,
            playout_delay_ms,
            epoch: None,
            frame_off: 0,
            bound_out: 0,
            last_update: None,
            pending: None,
        }
    }

    /// Sets the offsets on the schedule only (no playback has been rendered yet, §11.2.5).
    pub fn set_offsets(&mut self, o: LocalOffsets) {
        self.offsets = o;
        apply_offsets(&mut self.sched, o);
    }

    /// D22 (§11.2.5, §16.10): a change of `S = role_offset + nudge − device_latency` as one
    /// immediate crossfaded timeline step, via core's `Playout::apply_offset_change`. Called
    /// only by the render thread, before it renders its next block. `Err` changes nothing.
    pub fn apply_offset_step(&mut self, o: LocalOffsets) -> Result<Option<OffsetStep>> {
        let step = self.playout.apply_offset_change(
            &mut self.sched,
            o.role_offset_us,
            o.nudge_us,
            o.device_latency_us,
        )?;
        self.offsets = o;
        Ok(step)
    }

    /// Starts epoch `ctx`. `dac_us_next` is the estimated presentation time (peer µs) of the next
    /// sample the playout will take; `theta_us` the host − peer offset. The playout timeline is
    /// aligned to the position due now (an epoch starting in the future starts with silence).
    ///
    /// The jitter buffer itself is created at the first authenticated data packet
    /// ([`Self::rx_for_data`]), starting at that packet: core's receiver books a leading gap as
    /// `lost`, and a late joiner never receives the packets the host sent before it held a role.
    pub fn begin_epoch(
        &mut self,
        ctx: StreamContext,
        dac_us_next: f64,
        theta_us: f64,
    ) -> Result<()> {
        let mut local_sched = Schedule::new(ctx.start_pts_us);
        apply_offsets(&mut local_sched, self.offsets);
        let due = local_sched.stream_pos_due(dac_us_next, theta_us);
        if !due.is_finite() {
            return Err(Error::InvalidArg("non-finite stream position"));
        }
        let due_i = due.round().clamp(-1e15, 1e15) as i64;
        let cur = i64::try_from(self.src.cur_v()).map_err(|_| Error::Internal("virtual pos"))?;
        let base = cur.saturating_sub(due_i).div_euclid(48).saturating_mul(48);
        let shift_us = i128::from(base / 48) * 1000;
        let start_v = i128::from(ctx.start_pts_us) - shift_us;
        let start_v = u64::try_from(start_v).map_err(|_| Error::InvalidState("virtual pts"))?;
        // Validates mode and playout delay now, so a bad epoch fails here, not on first data.
        AudioReceiver::new(ctx, self.playout_delay_ms, 0)?;
        self.src.set_base(base);
        self.pending = Some(ctx);
        self.sched.start_pts_us = start_v;
        self.epoch = Some(ctx.epoch);
        self.playout.on_new_epoch();
        Ok(())
    }

    pub fn end_epoch(&mut self) {
        self.src.clear();
        self.pending = None;
        self.epoch = None;
    }

    /// The receiver for an AUDIO_DATA plaintext, created on the first packet of the epoch at
    /// `max(packet stream_pos, local cursor)`. Packets of another epoch, or more than one
    /// jitter-buffer capacity ahead of the cursor, do not create it.
    pub fn rx_for_data(&mut self, pt: &[u8]) -> Option<&mut AudioReceiver> {
        if self.src.rx.is_none() {
            let ctx = self.pending?;
            let pkt = AudioData::parse(pt).ok()?;
            if pkt.epoch != ctx.epoch {
                return None;
            }
            let local = self.src.local(self.src.cur_v()).max(0) as u64;
            let cap = jitter_capacity_samples(self.playout_delay_ms) as u64;
            if pkt.stream_pos > local.saturating_add(cap) {
                return None;
            }
            let rx =
                AudioReceiver::new(ctx, self.playout_delay_ms, pkt.stream_pos.max(local)).ok()?;
            self.src.install(rx);
            self.pending = None;
        }
        self.src.rx_mut()
    }

    /// Renders device frames (allocation-free).
    pub fn render(&mut self, out: &mut [f32]) {
        let Self { playout, src, .. } = self;
        playout.render(out, src);
    }
}

fn apply_offsets(s: &mut Schedule, o: LocalOffsets) {
    s.role_offset_us = o.role_offset_us;
    s.nudge_us = o.nudge_us;
    s.device_latency_us = o.device_latency_us;
}

#[cfg(test)]
mod tests {
    use super::*;
    use soundshare_core::audio::Mode;

    fn ctx(epoch: u32, start: u64) -> StreamContext {
        StreamContext {
            mode: Mode::Pcm16,
            epoch,
            start_pts_us: start,
        }
    }

    #[test]
    fn virtual_schedule_matches_local_formula() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        let theta = 1_234_567.0;
        // Peer now = 10 s; host start 0.5 s before (host clock) → late joiner.
        let start = 10_000_000u64 + 1_234_567 - 500_000;
        assert!(a.begin_epoch(ctx(1, start), 10_000_000.0, theta).is_ok());
        let base = a.src.base_v;
        assert_eq!(base.rem_euclid(48), 0);
        let local_sched = Schedule::new(start);
        for v in [0u64, 48, 1000, 96_000] {
            let local = v as f64 - base as f64;
            let t_virtual = a.sched.target_dac_us(v as f64, theta);
            let t_local = local_sched.target_dac_us(local, theta);
            assert!((t_virtual - t_local).abs() < 1e-6, "{t_virtual} {t_local}");
        }
        // The timeline is aligned to (or just after) the due position; no receiver before data.
        let local = a.src.local(a.src.cur_v());
        assert!((24_000..24_048).contains(&local), "{local}");
        assert!(a.src.rx().is_none());
    }

    fn packets(start_pts: u64, frames: usize) -> Vec<soundshare_core::tx::OutPacket> {
        let mut pz = soundshare_core::tx::Packetizer::new(Mode::Pcm16, 1, start_pts).unwrap();
        let samples: Vec<i32> = (0..frames).map(|i| ((i % 200) as i32 - 100) * 50).collect();
        let mut out = Vec::new();
        pz.push(&samples, &mut out).unwrap();
        out
    }

    fn data_pos(p: &soundshare_core::tx::OutPacket) -> Option<u64> {
        (p.msg_type == soundshare_core::audio::MSG_AUDIO_DATA).then(|| {
            AudioData::parse(&p.plaintext)
                .map(|d| d.stream_pos)
                .unwrap()
        })
    }

    #[test]
    fn late_join_gap_before_first_packet_is_not_lost() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        // Epoch started 0.5 s ago (host clock = peer clock): due ≈ 24 000.
        let start = 10_000_000u64;
        assert!(a
            .begin_epoch(ctx(1, start - 500_000), start as f64, 0.0)
            .is_ok());
        // Only packets from 33 600 on reach this peer (sent after it got its role).
        let pk = packets(start - 500_000, 48_000);
        for p in &pk {
            if let Some(pos) = data_pos(p) {
                if pos >= 33_600 {
                    let rx = a.rx_for_data(&p.plaintext).unwrap();
                    rx.on_data_plaintext(&p.plaintext);
                }
            }
        }
        assert_eq!(a.src.rx().map(|r| r.read_pos()), Some(33_600));
        let mut out = vec![0f32; 48_000 - 24_048 - 400];
        let mut src = std::mem::take(&mut a.src);
        src.read(&mut out);
        let first_sound = out.iter().position(|&s| s != 0.0).unwrap();
        assert!(
            (33_600 - 24_048..33_600 - 24_000 + 1).contains(&first_sound),
            "{first_sound}"
        );
        let st = src.stats();
        assert_eq!(st.lost, 0, "leading gap is not loss");
        assert_eq!(st.late, 0);
        // All fed before reading: the 250 ms capacity admits 25 of the 30 packets.
        assert_eq!(st.pkts_received, 25);
    }

    #[test]
    fn first_packet_behind_cursor_starts_at_cursor_and_far_future_is_ignored() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        let start = 10_000_000u64;
        assert!(a
            .begin_epoch(ctx(1, start - 500_000), start as f64, 0.0)
            .is_ok());
        let pk = packets(start - 500_000, 96_000);
        let at = |pos: u64| pk.iter().find(|p| data_pos(p) == Some(pos)).unwrap();
        // 1 s ahead of the cursor (> capacity of 250 ms): ignored.
        assert!(a.rx_for_data(&at(72_000).plaintext).is_none());
        // Behind the cursor: the receiver starts at the cursor, the packet itself is late.
        let local = a.src.local(a.src.cur_v()) as u64;
        let rx = a.rx_for_data(&at(0).plaintext).unwrap();
        assert_eq!(rx.read_pos(), local);
        // Wrong epoch never creates a receiver.
        let mut b = PeerAudio::new(150, LocalOffsets::default());
        assert!(b
            .begin_epoch(ctx(2, start - 500_000), start as f64, 0.0)
            .is_ok());
        assert!(b.rx_for_data(&at(24_480).plaintext).is_none());
    }

    #[test]
    fn future_epoch_starts_with_silence_then_epoch_zero() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        // Starts 200 ms in the future.
        assert!(a.begin_epoch(ctx(1, 1_200_000), 1_000_000.0, 0.0).is_ok());
        assert!(a.src.rx().is_none());
        let mut out = vec![1.0f32; 9600];
        let mut src = std::mem::take(&mut a.src);
        src.read(&mut out);
        assert!(out.iter().all(|&s| s == 0.0));
        // 9600 virtual samples later, the local cursor reached 0 (± the 48-sample rounding).
        let local = src.local(src.cur_v());
        assert!((0..48).contains(&local), "{local}");
    }

    #[test]
    fn second_epoch_reuses_playout_and_keeps_virtual_continuity() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        assert!(a.begin_epoch(ctx(1, 1_000_000), 1_000_000.0, 0.0).is_ok());
        let mut out = vec![0f32; 4800];
        a.render(&mut out);
        let v_before = a.src.cur_v();
        a.end_epoch();
        assert!(a.begin_epoch(ctx(2, 5_000_000), 5_000_000.0, 0.0).is_ok());
        assert_eq!(a.epoch, Some(2));
        assert_eq!(a.src.cur_v(), v_before);
        a.render(&mut out);
        assert!(a.src.cur_v() > v_before);
        assert!(a.playout.frames_rendered() >= 9600);
    }

    #[test]
    fn d23_nudge_reduction() {
        assert_eq!(reduce_nudge(5_000, 97_000), 3_000);
        assert_eq!(reduce_nudge(5_000, 90_000), 5_000);
        assert_eq!(reduce_nudge(-20_000, 100_000), -20_000);
        assert_eq!(reduce_nudge(50_000, 100_000), 0);
        assert_eq!(reduce_nudge(50_000, -100_000), 50_000);
        let ok = |r, n, d| {
            offsets_valid(LocalOffsets {
                role_offset_us: r,
                nudge_us: n,
                device_latency_us: d,
            })
        };
        assert!(ok(95_000, 5_000, 0));
        assert!(!ok(95_000, 5_001, 0));
        assert!(!ok(0, 50_001, 0));
        assert!(!ok(0, 0, 200_001));
        assert!(ok(100_000, -50_000, 200_000));
        // Overflow-safe for every i32 (rev 13a): rejected, no panic.
        for v in [i32::MIN, i32::MIN + 1, i32::MAX, -50_001, 200_001] {
            assert!(!ok(0, v, 0) || v == 0);
            assert!(!ok(0, 0, v));
            assert!(!ok(v, 0, 0) || (-100_000..=100_000).contains(&v));
            assert!(!ok(v, v, v));
        }
        assert_eq!(reduce_nudge(i32::MIN, i32::MIN), i32::MIN);
        assert_eq!(reduce_nudge(i32::MAX, i32::MIN), i32::MAX);
        assert_eq!(reduce_nudge(i32::MAX, i32::MAX), 100_000 - i32::MAX);
        assert_eq!(reduce_nudge(5_000, i32::MAX), 100_000 - i32::MAX);
    }

    #[test]
    fn offset_step_is_immediate_and_validated() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        assert!(a.begin_epoch(ctx(1, 1_000_000), 1_000_000.0, 0.0).is_ok());
        let mut out = vec![0f32; 960];
        a.render(&mut out);
        let o = LocalOffsets {
            role_offset_us: 7_300,
            nudge_us: 0,
            device_latency_us: 0,
        };
        let step = a.apply_offset_step(o).unwrap().unwrap();
        assert_eq!((step.delta_us, step.samples, step.chunks), (7_300, -350, 1));
        assert_eq!(a.sched.role_offset_us, 7_300);
        assert_eq!(a.offsets, o);
        assert!(a.playout.offset_step_pending());
        // Rendering completes the insert.
        for _ in 0..10 {
            a.render(&mut out);
        }
        assert!(!a.playout.offset_step_pending());
        // Over the D23 limit: rejected, nothing changed.
        let bad = LocalOffsets {
            role_offset_us: 99_000,
            nudge_us: 2_000,
            device_latency_us: 0,
        };
        assert!(a.apply_offset_step(bad).is_err());
        assert_eq!(a.offsets, o);
        assert_eq!(a.sched.role_offset_us, 7_300);
    }

    #[test]
    fn skip_is_bounded_for_huge_n() {
        let mut a = PeerAudio::new(150, LocalOffsets::default());
        assert!(a.begin_epoch(ctx(1, 1_000_000), 1_000_000.0, 0.0).is_ok());
        let mut src = std::mem::take(&mut a.src);
        src.skip(usize::MAX / 2);
        src.skip(usize::MAX);
        assert_eq!(src.cur_v(), u64::MAX);
    }
}
