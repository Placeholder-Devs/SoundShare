//! Peer receive pipeline for one epoch: packet validation, continuity, 4:1 FEC recovery,
//! PCM/FLAC decode, bounded jitter buffer indexed by `stream_pos`, deadline finalization and
//! 2 ms raised-cosine concealment (SPEC §8, §9.1, §11.3, §11.4, §14).
//!
//! Samples are kept as normalized `f32` (exact for ≤ 24-bit integers), so the transport stays
//! bit-exact up to the concealment stage.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::collections::BTreeMap;

use crate::audio::{AudioData, AudioParity, Codec, StreamContext};
use crate::conceal::FadeTable;
use crate::error::{Error, Result};
use crate::fec::FecDecoder;
use crate::flac::FlacDecoder;
use crate::limits::{
    jitter_capacity_samples, DECODE_MARGIN_SAMPLES, FADE_SAMPLES, FEC_GROUP, FLAC_BLOCK,
    PLAYOUT_DELAY_MS_MAX, PLAYOUT_DELAY_MS_MIN,
};

/// Receiver counters (TELEMETRY / §16.5).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct RxStats {
    pub pkts_received: u32,
    pub fec_recovered: u32,
    /// Lost packets (estimated from concealed gap length in nominal packets).
    pub lost: u32,
    pub late: u32,
    pub invalid: u32,
    pub overflow: u32,
    pub duplicate: u32,
    /// Concealed samples.
    pub concealed_samples: u64,
}

/// Outcome of handing one packet to the receiver.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RxEvent {
    Accepted,
    /// Accepted, and it allowed recovering another packet of its group.
    AcceptedAndRecovered,
    /// Stored for FEC only (parity).
    Stored,
    /// A parity completed a recovery.
    Recovered,
    Late,
    Duplicate,
    Overflow,
    Invalid(Error),
}

/// Jitter buffer + decoder for one epoch of one role.
pub struct AudioReceiver {
    ctx: StreamContext,
    scale: f32,
    cap: usize,
    ring: Vec<f32>,
    present: Vec<bool>,
    read_pos: u64,
    final_pos: u64,
    highest_end: u64,
    in_gap: bool,
    gap_len: u64,
    fade_in_n: usize,
    seen_present: bool,
    fec: FecDecoder,
    flac: Option<FlacDecoder>,
    slots: BTreeMap<u64, (u64, u16)>,
    fade: FadeTable,
    scratch: Vec<i32>,
    stats: RxStats,
    /// Samples finalized through the per-sample path (bounded-work checks in tests).
    work: u64,
}

impl AudioReceiver {
    /// Continuity entries retained.
    const MAX_SLOTS: usize = 512;

    /// `start_pos` is the stream position the playback starts at (0 for a fresh epoch).
    pub fn new(ctx: StreamContext, playout_delay_ms: u16, start_pos: u64) -> Result<Self> {
        if !(PLAYOUT_DELAY_MS_MIN..=PLAYOUT_DELAY_MS_MAX).contains(&playout_delay_ms) {
            return Err(Error::InvalidArg("playout_delay_ms must be 60..500"));
        }
        let cap = jitter_capacity_samples(playout_delay_ms);
        let flac = if ctx.mode.is_flac() {
            Some(FlacDecoder::new(ctx.mode.bits())?)
        } else {
            None
        };
        Ok(Self {
            ctx,
            scale: 1.0 / (1u32 << (ctx.mode.bits() - 1)) as f32,
            cap,
            ring: vec![0.0; cap],
            present: vec![false; cap],
            read_pos: start_pos,
            final_pos: start_pos,
            highest_end: start_pos,
            in_gap: false,
            gap_len: 0,
            fade_in_n: FADE_SAMPLES,
            seen_present: false,
            fec: FecDecoder::new(ctx.epoch),
            flac,
            slots: BTreeMap::new(),
            fade: FadeTable::default(),
            scratch: Vec::with_capacity(FLAC_BLOCK),
            stats: RxStats::default(),
            work: 0,
        })
    }

    pub fn context(&self) -> &StreamContext {
        &self.ctx
    }
    pub fn stats(&self) -> RxStats {
        self.stats
    }
    /// Next stream position to be read.
    pub fn read_pos(&self) -> u64 {
        self.read_pos
    }
    /// Capacity in samples (`(playout_delay_ms + 100 ms) × 48`).
    pub fn capacity(&self) -> usize {
        self.cap
    }
    /// Buffered audio ahead of the read cursor, ms (TELEMETRY `buffer_ms`).
    pub fn buffer_ms(&self) -> u16 {
        u16::try_from(self.highest_end.saturating_sub(self.read_pos) / 48).unwrap_or(u16::MAX)
    }

    /// Handles a decrypted AUDIO_DATA plaintext.
    pub fn on_data_plaintext(&mut self, pt: &[u8]) -> RxEvent {
        match AudioData::parse(pt) {
            Ok(p) => self.on_data(p),
            Err(e) => {
                self.stats.invalid = self.stats.invalid.saturating_add(1);
                RxEvent::Invalid(e)
            }
        }
    }

    /// Handles a decrypted AUDIO_PARITY plaintext.
    pub fn on_parity_plaintext(&mut self, pt: &[u8]) -> RxEvent {
        match AudioParity::parse(pt) {
            Ok(p) => self.on_parity(&p),
            Err(e) => {
                self.stats.invalid = self.stats.invalid.saturating_add(1);
                RxEvent::Invalid(e)
            }
        }
    }

    fn check_continuity(&self, pkt: &AudioData) -> Result<()> {
        let k = pkt.k();
        if let Some(prev) = k.checked_sub(1).and_then(|p| self.slots.get(&p)) {
            if prev.0 + u64::from(prev.1) != pkt.stream_pos {
                return Err(Error::BadField("stream_pos continuity"));
            }
        }
        if let Some(next) = self.slots.get(&(k + 1)) {
            if pkt.stream_pos + u64::from(pkt.sample_count) != next.0 {
                return Err(Error::BadField("stream_pos continuity"));
            }
        }
        if let Some(same) = self.slots.get(&k) {
            if *same != (pkt.stream_pos, pkt.sample_count) {
                return Err(Error::BadField("conflicting duplicate"));
            }
        }
        Ok(())
    }

    fn admit(&mut self, pkt: &AudioData) -> Result<()> {
        pkt.validate(&self.ctx)?;
        self.check_continuity(pkt)?;
        self.slots
            .insert(pkt.k(), (pkt.stream_pos, pkt.sample_count));
        while self.slots.len() > Self::MAX_SLOTS {
            if self.slots.pop_first().is_none() {
                break;
            }
        }
        Ok(())
    }

    /// True if the packet ends beyond the jitter-buffer capacity (SPEC §14): it is dropped
    /// before it can touch FEC or continuity state.
    fn beyond_capacity(&self, pkt: &AudioData) -> bool {
        pkt.stream_pos.saturating_add(u64::from(pkt.sample_count))
            > self.read_pos.saturating_add(self.cap as u64)
    }

    /// Smallest number of samples one FEC slot can carry in this mode.
    fn min_slot_samples(&self) -> u64 {
        match self.ctx.mode.fallback_samples() {
            Some(n) => n.min(FLAC_BLOCK) as u64,
            None => self.ctx.mode.packet_samples() as u64,
        }
    }

    /// Handles a parsed AUDIO_DATA packet.
    pub fn on_data(&mut self, pkt: AudioData) -> RxEvent {
        if let Err(e) = pkt.validate(&self.ctx) {
            self.stats.invalid = self.stats.invalid.saturating_add(1);
            return RxEvent::Invalid(e);
        }
        if self.beyond_capacity(&pkt) {
            self.stats.overflow = self.stats.overflow.saturating_add(1);
            return RxEvent::Overflow;
        }
        if let Err(e) = self.admit(&pkt) {
            self.stats.invalid = self.stats.invalid.saturating_add(1);
            return RxEvent::Invalid(e);
        }
        self.stats.pkts_received = self.stats.pkts_received.wrapping_add(1);
        let recovered = self.fec.on_data(&pkt);
        let ev = self.place(&pkt, false);
        let rec_ok = recovered.is_some_and(|r| self.on_recovered(r));
        match ev {
            RxEvent::Accepted if rec_ok => RxEvent::AcceptedAndRecovered,
            other => other,
        }
    }

    /// Handles a parsed AUDIO_PARITY packet.
    pub fn on_parity(&mut self, par: &AudioParity) -> RxEvent {
        if par.epoch != self.ctx.epoch {
            self.stats.invalid = self.stats.invalid.saturating_add(1);
            return RxEvent::Invalid(Error::BadField("stream_epoch"));
        }
        // The group's first sample is at least group × 4 × (smallest slot); beyond capacity → drop.
        let min_pos = u64::from(par.fec_group) * FEC_GROUP as u64 * self.min_slot_samples();
        if min_pos >= self.read_pos.saturating_add(self.cap as u64) {
            self.stats.overflow = self.stats.overflow.saturating_add(1);
            return RxEvent::Overflow;
        }
        match self.fec.on_parity(par) {
            Some(r) => {
                if self.on_recovered(r) {
                    RxEvent::Recovered
                } else {
                    RxEvent::Stored
                }
            }
            None => RxEvent::Stored,
        }
    }

    fn on_recovered(&mut self, pkt: AudioData) -> bool {
        // Validate exactly like a received packet (SPEC §9.1).
        if self.admit(&pkt).is_err() {
            self.stats.invalid = self.stats.invalid.saturating_add(1);
            return false;
        }
        if self.place(&pkt, true) == RxEvent::Accepted {
            self.stats.fec_recovered = self.stats.fec_recovered.wrapping_add(1);
            true
        } else {
            false
        }
    }

    fn decode_into_scratch(&mut self, pkt: &AudioData) -> Result<()> {
        self.scratch.clear();
        match pkt.codec {
            Codec::PcmS16Be => crate::pcm::unpack_s16be(&pkt.payload, &mut self.scratch),
            Codec::PcmS24Be => crate::pcm::unpack_s24be(&pkt.payload, &mut self.scratch),
            Codec::Flac => {
                let dec = self
                    .flac
                    .as_mut()
                    .ok_or(Error::Decode("flac in a PCM session"))?;
                dec.decode(
                    &pkt.payload,
                    pkt.stream_pos / FLAC_BLOCK as u64,
                    &mut self.scratch,
                )
            }
        }?;
        if self.scratch.len() != usize::from(pkt.sample_count) {
            return Err(Error::Decode("sample count"));
        }
        Ok(())
    }

    fn place(&mut self, pkt: &AudioData, recovered: bool) -> RxEvent {
        let start = pkt.stream_pos;
        let end = start + u64::from(pkt.sample_count);
        if start < self.final_pos {
            if !recovered {
                self.stats.late = self.stats.late.saturating_add(1);
            }
            return RxEvent::Late;
        }
        if end > self.read_pos.saturating_add(self.cap as u64) {
            self.stats.overflow = self.stats.overflow.saturating_add(1);
            return RxEvent::Overflow;
        }
        let cap = self.cap as u64;
        let idx0 = (start % cap) as usize;
        if self.present.get(idx0).copied().unwrap_or(false) {
            if !recovered {
                self.stats.duplicate = self.stats.duplicate.saturating_add(1);
            }
            return RxEvent::Duplicate;
        }
        if let Err(e) = self.decode_into_scratch(pkt) {
            self.stats.invalid = self.stats.invalid.saturating_add(1);
            return RxEvent::Invalid(e);
        }
        for (i, &s) in self.scratch.iter().enumerate() {
            let idx = ((start + i as u64) % cap) as usize;
            if let (Some(r), Some(p)) = (self.ring.get_mut(idx), self.present.get_mut(idx)) {
                *r = s as f32 * self.scale;
                *p = true;
            }
        }
        self.highest_end = self.highest_end.max(end);
        RxEvent::Accepted
    }

    /// Finalizes every sample below `upto`: missing samples become exact zeros, the 96 samples
    /// before a gap fade out with `w(n)` and the 96 after it fade in with `1 − w(n)`.
    fn finalize(&mut self, upto: u64) {
        let cap = self.cap as u64;
        let upto = upto.min(self.read_pos.saturating_add(cap));
        let nominal = self.ctx.mode.packet_samples() as u64;
        while self.final_pos < upto {
            let pos = self.final_pos;
            let idx = (pos % cap) as usize;
            let here = self.present.get(idx).copied().unwrap_or(false);
            if here {
                if self.in_gap {
                    let gap_pkts =
                        u32::try_from(self.gap_len.div_ceil(nominal)).unwrap_or(u32::MAX);
                    self.stats.lost = self.stats.lost.saturating_add(gap_pkts);
                    self.in_gap = false;
                    self.gap_len = 0;
                    self.fade_in_n = if self.seen_present { 0 } else { FADE_SAMPLES };
                }
                if self.fade_in_n < FADE_SAMPLES {
                    let g = self.fade.fade_in(self.fade_in_n);
                    if let Some(r) = self.ring.get_mut(idx) {
                        *r *= g;
                    }
                    self.fade_in_n += 1;
                }
                self.seen_present = true;
            } else {
                if !self.in_gap {
                    self.in_gap = true;
                    if self.seen_present {
                        // Fade out the last 96 (unemitted) samples before the gap.
                        let from = pos.saturating_sub(FADE_SAMPLES as u64).max(self.read_pos);
                        for p in from..pos {
                            let n = (FADE_SAMPLES as u64 - (pos - p)) as usize;
                            if let Some(r) = self.ring.get_mut((p % cap) as usize) {
                                *r *= self.fade.out(n);
                            }
                        }
                    }
                }
                self.gap_len += 1;
                self.stats.concealed_samples = self.stats.concealed_samples.saturating_add(1);
                if let Some(r) = self.ring.get_mut(idx) {
                    *r = 0.0;
                }
            }
            self.final_pos += 1;
            self.work = self.work.saturating_add(1);
        }
        // Drop FEC state whose deadline has passed.
        let group_samples = 4 * nominal;
        if let Ok(g) = u32::try_from(self.final_pos / group_samples.max(1)) {
            self.fec.forget_before(g.saturating_sub(2));
        }
    }

    /// Reads `out.len()` samples from the cursor. Every sample within `out.len() + 5 ms` of the
    /// cursor is finalized first (packets for it are now late, SPEC §11.3).
    pub fn read(&mut self, out: &mut [f32]) {
        let n = out.len() as u64;
        self.finalize(
            self.read_pos
                .saturating_add(n)
                .saturating_add(DECODE_MARGIN_SAMPLES as u64),
        );
        let cap = self.cap as u64;
        for o in out.iter_mut() {
            let idx = (self.read_pos % cap) as usize;
            *o = self.ring.get(idx).copied().unwrap_or(0.0);
            if let (Some(r), Some(p)) = (self.ring.get_mut(idx), self.present.get_mut(idx)) {
                *r = 0.0;
                *p = false;
            }
            self.read_pos = self.read_pos.saturating_add(1);
        }
        self.highest_end = self.highest_end.max(self.read_pos);
    }

    /// Discards `n` samples (PLL drop) with bounded work, whatever `n` is (it derives from
    /// jni timestamps and wire PTS).
    ///
    /// Up to `2 × capacity` samples go through the normal finalization of [`Self::read`].
    /// Beyond that, one capacity's worth is finalized normally and the remainder (always more
    /// than the capacity, so it lies past every buffered or finalized sample) is skipped in
    /// O(1): the ring is cleared, the cursors advance with saturating adds, the skipped
    /// samples count as concealed/lost, and FEC state before the new position is dropped.
    pub fn skip(&mut self, n: usize) {
        let n = n as u64;
        let cap = self.cap as u64;
        let (normal, rest) = if n <= cap.saturating_mul(2) {
            (n, 0)
        } else {
            (cap, n - cap)
        };
        let mut buf = [0f32; 256];
        let mut left = normal;
        while left > 0 {
            let k = left.min(buf.len() as u64) as usize;
            if let Some(b) = buf.get_mut(..k) {
                self.read(b);
            }
            left -= k as u64;
        }
        if rest == 0 {
            return;
        }
        let new_pos = self.read_pos.saturating_add(rest);
        let skipped = new_pos - self.read_pos;
        self.ring.fill(0.0);
        self.present.fill(false);
        let nominal = self.ctx.mode.packet_samples() as u64;
        let lost = u32::try_from(skipped.div_ceil(nominal.max(1))).unwrap_or(u32::MAX);
        self.stats.lost = self.stats.lost.saturating_add(lost);
        self.stats.concealed_samples = self.stats.concealed_samples.saturating_add(skipped);
        self.read_pos = new_pos;
        self.final_pos = self.final_pos.max(new_pos);
        self.highest_end = self.highest_end.max(new_pos);
        // Whatever follows starts after a gap: fade it in, without a second lost count.
        self.in_gap = true;
        self.gap_len = 0;
        let group_samples = (4 * nominal).max(1);
        let g = u32::try_from(new_pos / group_samples).unwrap_or(u32::MAX);
        self.fec.forget_before(g.saturating_sub(2));
    }

    /// Samples finalized through the per-sample path so far.
    #[cfg(test)]
    pub(crate) fn work(&self) -> u64 {
        self.work
    }

    /// Raw decoded sample at `pos` before finalization, as an integer at the session depth
    /// (bit-exactness checks and diagnostics). `None` if absent or outside the buffer.
    pub fn sample_at(&self, pos: u64) -> Option<i32> {
        if pos < self.read_pos || pos >= self.read_pos.saturating_add(self.cap as u64) {
            return None;
        }
        let idx = (pos % self.cap as u64) as usize;
        if !self.present.get(idx).copied().unwrap_or(false) {
            return None;
        }
        let v = self.ring.get(idx).copied()? / self.scale;
        Some(v as i32)
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing, clippy::panic)]
mod tests {
    use super::*;
    use crate::audio::{Mode, MSG_AUDIO_DATA};
    use crate::tx::{OutPacket, Packetizer};

    fn source(n: usize, bits: u32) -> Vec<i32> {
        let amp = f64::from((1u32 << (bits - 1)) - 1);
        (0..n)
            .map(|i| {
                (amp * 0.6 * (i as f64 * 0.031).sin() + amp * 0.2 * (i as f64 * 0.47).cos()) as i32
            })
            .collect()
    }

    fn packets(mode: Mode, samples: &[i32]) -> Vec<OutPacket> {
        let mut p = Packetizer::new(mode, 1, 5_000_000).unwrap();
        let mut out = Vec::new();
        p.push(samples, &mut out).unwrap();
        out
    }

    fn ctx(mode: Mode) -> StreamContext {
        StreamContext {
            mode,
            epoch: 1,
            start_pts_us: 5_000_000,
        }
    }

    /// §20.1 / DoD: bit-exact single-packet loss recovery via 4:1 XOR FEC for PCM and FLAC.
    #[test]
    fn single_loss_per_group_is_bit_exact_for_every_mode() {
        for mode in [Mode::Pcm16, Mode::Pcm24, Mode::Flac16, Mode::Flac24] {
            let n = mode.packet_samples() * 16;
            let src = source(n, mode.bits());
            let pkts = packets(mode, &src);
            for drop_idx in 0..4u8 {
                let mut rx = AudioReceiver::new(ctx(mode), 500, 0).unwrap();
                for o in &pkts {
                    if o.msg_type == MSG_AUDIO_DATA {
                        let d = AudioData::parse(&o.plaintext).unwrap();
                        if d.fec_index == drop_idx {
                            continue;
                        }
                        rx.on_data(d);
                    } else {
                        rx.on_parity_plaintext(&o.plaintext);
                    }
                }
                assert_eq!(rx.stats().fec_recovered, 4, "{mode:?} drop {drop_idx}");
                for (i, &s) in src.iter().enumerate() {
                    assert_eq!(
                        rx.sample_at(i as u64),
                        Some(s),
                        "{mode:?} drop {drop_idx} sample {i}"
                    );
                }
                // Stop short of the end of the test stream: the last 5 ms + 2 ms are within the
                // finalization horizon of a gap (the stream simply ends) and would be faded.
                let mut out = vec![0f32; n - DECODE_MARGIN_SAMPLES - FADE_SAMPLES];
                rx.read(&mut out);
                let scale = (1u32 << (mode.bits() - 1)) as f32;
                for (i, (&o, &s)) in out.iter().zip(&src).enumerate() {
                    assert_eq!((o * scale) as i32, s, "{mode:?} out {i}");
                }
                assert_eq!(rx.stats().lost, 0);
                assert_eq!(rx.stats().concealed_samples, 0);
            }
        }
    }

    #[test]
    fn double_loss_is_concealed_with_raised_cosine() {
        let mode = Mode::Pcm16;
        let src = vec![16384i32; 480 * 8];
        let pkts = packets(mode, &src);
        let mut rx = AudioReceiver::new(ctx(mode), 150, 0).unwrap();
        for o in &pkts {
            if o.msg_type == MSG_AUDIO_DATA {
                let d = AudioData::parse(&o.plaintext).unwrap();
                if d.k() == 5 || d.k() == 6 {
                    continue; // two losses in group 1
                }
                rx.on_data(d);
            } else {
                rx.on_parity_plaintext(&o.plaintext);
            }
        }
        let mut out = vec![0f32; 480 * 8];
        rx.read(&mut out);
        let gap = 480 * 5..480 * 7;
        for i in gap.clone() {
            assert_eq!(out[i], 0.0, "gap sample {i} must be exact zero");
        }
        let t = FadeTable::default();
        for n in 0..96 {
            let before = gap.start - 96 + n;
            assert!((out[before] - 0.5 * t.out(n)).abs() < 1e-7, "fade-out {n}");
            let after = gap.end + n;
            assert!(
                (out[after] - 0.5 * t.fade_in(n)).abs() < 1e-7,
                "fade-in {n}"
            );
        }
        assert_eq!(out[gap.start - 97], 0.5);
        assert_eq!(out[gap.end + 96], 0.5);
        assert_eq!(rx.stats().lost, 2);
        assert_eq!(rx.stats().fec_recovered, 0);
    }

    #[test]
    fn late_overflow_duplicate_and_invalid() {
        let mode = Mode::Pcm24;
        let src = source(240 * 40, 24);
        let pkts = packets(mode, &src);
        let data: Vec<AudioData> = pkts
            .iter()
            .filter(|o| o.msg_type == MSG_AUDIO_DATA)
            .map(|o| AudioData::parse(&o.plaintext).unwrap())
            .collect();
        let mut rx = AudioReceiver::new(ctx(mode), 60, 0).unwrap(); // capacity 160 ms = 32 packets
        assert_eq!(rx.capacity(), 7680);
        assert_eq!(rx.on_data(data[0].clone()), RxEvent::Accepted);
        assert_eq!(rx.on_data(data[0].clone()), RxEvent::Duplicate);
        assert_eq!(rx.on_data(data[35].clone()), RxEvent::Overflow);
        let mut out = vec![0f32; 240];
        rx.read(&mut out);
        // Packet 1 starts at 240 < 240 + 240 (finalized horizon): late.
        assert_eq!(rx.on_data(data[1].clone()), RxEvent::Late);
        assert_eq!(rx.on_data(data[2].clone()), RxEvent::Accepted);
        // Tampered fields are invalid, not panics.
        let mut bad = data[3].clone();
        bad.pts_us += 5;
        assert!(matches!(rx.on_data(bad), RxEvent::Invalid(_)));
        let mut bad = data[3].clone();
        bad.epoch = 9;
        assert!(matches!(rx.on_data(bad), RxEvent::Invalid(_)));
        assert!(matches!(
            rx.on_data_plaintext(&[0u8; 10]),
            RxEvent::Invalid(_)
        ));
        assert!(matches!(
            rx.on_parity_plaintext(&[0u8; 3]),
            RxEvent::Invalid(_)
        ));
        // A parity for a group far beyond the buffer never reaches the FEC store.
        let far = AudioParity {
            epoch: 1,
            fec_group: 1_000,
            group_size: 4,
            parity: vec![0; 23 + 720],
        };
        assert_eq!(rx.on_parity(&far), RxEvent::Overflow);
        assert!(AudioReceiver::new(ctx(mode), 59, 0).is_err());
        assert!(AudioReceiver::new(ctx(mode), 501, 0).is_err());
        let s = rx.stats();
        assert_eq!((s.late, s.overflow, s.duplicate), (1, 2, 1));
        assert!(s.invalid >= 4);
    }

    /// FAIL-1: skip(n) is bounded whatever n is, and keeps cursors and stats consistent.
    #[test]
    fn skip_is_bounded_and_exact() {
        let mode = Mode::Pcm16;
        let src = source(480 * 12, 16);
        let pkts = packets(mode, &src);
        // Small skip: normal path, data after it is intact.
        let mut rx = AudioReceiver::new(ctx(mode), 150, 0).unwrap();
        for o in &pkts {
            if o.msg_type == MSG_AUDIO_DATA {
                rx.on_data_plaintext(&o.plaintext);
            }
        }
        rx.skip(480);
        let mut out = [0f32; 10];
        rx.read(&mut out);
        assert_eq!((out[0] * 32768.0) as i32, src[480]);
        // Huge skips: O(capacity) work, saturating cursors, counted as concealed.
        for n in [rx.capacity() * 2 + 1, 1usize << 40, usize::MAX] {
            let mut rx = AudioReceiver::new(ctx(mode), 150, 0).unwrap();
            for o in &pkts {
                if o.msg_type == MSG_AUDIO_DATA {
                    rx.on_data_plaintext(&o.plaintext);
                }
            }
            rx.skip(n);
            assert!(
                rx.work() <= 2 * rx.capacity() as u64 + 512,
                "work {}",
                rx.work()
            );
            assert_eq!(rx.read_pos(), n as u64);
            assert!(rx.stats().concealed_samples > 0);
            assert!(rx.stats().lost > 0);
            let mut out = [1f32; 480];
            rx.read(&mut out);
            assert!(
                out.iter().all(|s| *s == 0.0),
                "nothing buffered past the jump"
            );
            rx.skip(usize::MAX); // saturates at u64::MAX, no panic
            rx.read(&mut out);
        }
    }

    #[test]
    fn mid_epoch_start_position() {
        let mode = Mode::Pcm16;
        let src = source(480 * 12, 16);
        let pkts = packets(mode, &src);
        let mut rx = AudioReceiver::new(ctx(mode), 150, 480 * 8).unwrap();
        for o in &pkts {
            if o.msg_type == MSG_AUDIO_DATA {
                rx.on_data_plaintext(&o.plaintext);
            }
        }
        let mut out = vec![0f32; 480];
        rx.read(&mut out);
        assert_eq!((out[0] * 32768.0) as i32, src[480 * 8]);
        assert_eq!(rx.stats().late, 8);
    }
}
