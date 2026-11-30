//! Host-side packetizer for one peer stream (one mono role channel): PCM16/PCM24/FLAC framing
//! with the FLAC > 1400 B → PCM fallback rule (SPEC §8.2, §8.4), PTS stamping (§8.1) and the
//! 4:1 parity cadence (§9.1). Output plaintexts are sealed per peer by `SecureChannel`.

use crate::audio::{
    flags, pts_for, AudioData, AudioParity, Codec, Mode, MSG_AUDIO_DATA, MSG_AUDIO_PARITY,
};
use crate::error::{Error, Result};
use crate::fec::FecEncoder;
use crate::flac::FlacEncoder;
use crate::limits::{FLAC_BLOCK, FLAC_FRAME_MAX};

/// One plaintext ready to be sealed on stream 0x02.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OutPacket {
    pub msg_type: u8,
    pub plaintext: Vec<u8>,
}

/// Packetizer statistics.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct TxStats {
    pub data_packets: u64,
    pub parity_packets: u64,
    pub flac_frames: u64,
    pub fallback_blocks: u64,
}

/// Packetizes one role's samples (integers at the session depth) for one epoch.
pub struct Packetizer {
    mode: Mode,
    epoch: u32,
    start_pts_us: u64,
    stream_pos: u64,
    fec: FecEncoder,
    flac: Option<FlacEncoder>,
    pending: Vec<i32>,
    cal_signal: bool,
    stats: TxStats,
    finished: bool,
}

impl Packetizer {
    pub fn new(mode: Mode, epoch: u32, start_pts_us: u64) -> Result<Self> {
        if epoch == 0 {
            return Err(Error::InvalidArg("stream_epoch must be ≥ 1"));
        }
        let flac = if mode.is_flac() {
            Some(FlacEncoder::new(mode.bits())?)
        } else {
            None
        };
        Ok(Self {
            mode,
            epoch,
            start_pts_us,
            stream_pos: 0,
            fec: FecEncoder::new(epoch),
            flac,
            pending: Vec::with_capacity(FLAC_BLOCK),
            cal_signal: false,
            stats: TxStats::default(),
            finished: false,
        })
    }

    pub fn mode(&self) -> Mode {
        self.mode
    }
    pub fn stats(&self) -> TxStats {
        self.stats
    }
    /// Stream position of the next sample to be packetized (excluding pending samples).
    pub fn stream_pos(&self) -> u64 {
        self.stream_pos
    }
    /// Sets the CAL_SIGNAL flag on packets emitted from now on (Phase 3 silence window/chirp).
    pub fn set_cal_signal(&mut self, on: bool) {
        self.cal_signal = on;
    }

    /// Adds samples; emits every complete packet (and parity) into `out`.
    pub fn push(&mut self, samples: &[i32], out: &mut Vec<OutPacket>) -> Result<()> {
        if self.finished {
            return Err(Error::InvalidState("packetizer finished"));
        }
        let (lo, hi) = crate::pcm::sample_range(self.mode.bits());
        if samples.iter().any(|&s| s < lo || s > hi) {
            return Err(Error::InvalidArg("sample out of range for session depth"));
        }
        let block = self.mode.packet_samples();
        for &s in samples {
            self.pending.push(s);
            if self.pending.len() == block {
                let blk = core::mem::take(&mut self.pending);
                self.emit_block(&blk, out)?;
                self.pending = blk;
                self.pending.clear();
            }
        }
        Ok(())
    }

    /// Ends the epoch: pads a partial block with digital silence, emits it, then the final
    /// (possibly partial) parity group. Call before STREAM_STOP.
    pub fn finish(&mut self, out: &mut Vec<OutPacket>) -> Result<()> {
        if self.finished {
            return Ok(());
        }
        if !self.pending.is_empty() {
            let mut blk = core::mem::take(&mut self.pending);
            blk.resize(self.mode.packet_samples(), 0);
            self.emit_block(&blk, out)?;
        }
        if let Some(p) = self.fec.flush() {
            self.push_parity(&p, out)?;
        }
        self.finished = true;
        Ok(())
    }

    fn emit_block(&mut self, blk: &[i32], out: &mut Vec<OutPacket>) -> Result<()> {
        let bits = self.mode.bits();
        match self.flac.as_mut() {
            None => {
                let mut payload = Vec::with_capacity(blk.len() * 3);
                crate::pcm::pack(bits, blk, &mut payload)?;
                self.emit_data(self.mode.pcm_codec(), blk.len(), payload, 0, out)
            }
            Some(enc) => {
                let fnum = u32::try_from(self.stream_pos / FLAC_BLOCK as u64)
                    .map_err(|_| Error::InvalidState("flac frame number overflow"))?;
                let frame = enc.encode_frame(blk, fnum)?;
                if frame.len() <= FLAC_FRAME_MAX {
                    self.stats.flac_frames += 1;
                    self.emit_data(Codec::Flac, FLAC_BLOCK, frame, 0, out)
                } else {
                    // §8.4: send the 512 samples as PCM fallback packets, one FEC slot each.
                    self.stats.fallback_blocks += 1;
                    let n = self
                        .mode
                        .fallback_samples()
                        .ok_or(Error::Internal("fallback size"))?;
                    for chunk in blk.chunks(n) {
                        let mut payload = Vec::with_capacity(chunk.len() * 3);
                        crate::pcm::pack(bits, chunk, &mut payload)?;
                        self.emit_data(
                            self.mode.pcm_codec(),
                            chunk.len(),
                            payload,
                            flags::FALLBACK_SPLIT,
                            out,
                        )?;
                    }
                    Ok(())
                }
            }
        }
    }

    fn emit_data(
        &mut self,
        codec: Codec,
        n: usize,
        payload: Vec<u8>,
        extra: u8,
        out: &mut Vec<OutPacket>,
    ) -> Result<()> {
        let (fec_group, fec_index) = self.fec.next_slot()?;
        let k = self.fec.next_k();
        let mut fl = extra;
        if k == 0 {
            fl |= flags::EPOCH_START;
        }
        if self.cal_signal {
            fl |= flags::CAL_SIGNAL;
        }
        let pkt = AudioData {
            epoch: self.epoch,
            fec_group,
            fec_index,
            codec,
            flags: fl,
            reserved: 0,
            sample_count: u16::try_from(n).map_err(|_| Error::Internal("sample count"))?,
            stream_pos: self.stream_pos,
            pts_us: pts_for(self.start_pts_us, self.stream_pos)
                .ok_or(Error::InvalidState("pts overflow"))?,
            payload,
        };
        out.push(OutPacket {
            msg_type: MSG_AUDIO_DATA,
            plaintext: pkt.encode()?,
        });
        self.stats.data_packets += 1;
        self.stream_pos += n as u64;
        if let Some(par) = self.fec.on_data(&pkt)? {
            self.push_parity(&par, out)?;
        }
        Ok(())
    }

    fn push_parity(&mut self, par: &AudioParity, out: &mut Vec<OutPacket>) -> Result<()> {
        out.push(OutPacket {
            msg_type: MSG_AUDIO_PARITY,
            plaintext: par.encode()?,
        });
        self.stats.parity_packets += 1;
        Ok(())
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;
    use crate::audio::StreamContext;

    fn ramp(n: usize, bits: u32) -> Vec<i32> {
        let (lo, hi) = crate::pcm::sample_range(bits);
        (0..n as i64)
            .map(|i| ((i * 977) % (i64::from(hi) - i64::from(lo)) + i64::from(lo)) as i32)
            .collect()
    }

    #[test]
    fn pcm16_cadence_and_validity() {
        let mut p = Packetizer::new(Mode::Pcm16, 1, 1_000_000).unwrap();
        let mut out = Vec::new();
        p.push(&ramp(480 * 8 + 100, 16), &mut out).unwrap();
        // 8 data + 2 parity, parity right after every 4th data packet.
        let types: Vec<u8> = out.iter().map(|o| o.msg_type).collect();
        assert_eq!(types, vec![1, 1, 1, 1, 2, 1, 1, 1, 1, 2]);
        let ctx = StreamContext {
            mode: Mode::Pcm16,
            epoch: 1,
            start_pts_us: 1_000_000,
        };
        for o in out.iter().filter(|o| o.msg_type == 1) {
            let d = AudioData::parse(&o.plaintext).unwrap();
            d.validate(&ctx).unwrap();
            assert_eq!(o.plaintext.len(), 32 + 960);
        }
        out.clear();
        p.finish(&mut out).unwrap();
        // Padded 9th packet + partial parity (group_size 1).
        assert_eq!(out.len(), 2);
        let par = AudioParity::parse(&out[1].plaintext).unwrap();
        assert_eq!(par.group_size, 1);
        assert!(p.push(&[0], &mut out).is_err());
    }

    #[test]
    fn flac24_noise_uses_fallback_split_twice() {
        let mut p = Packetizer::new(Mode::Flac24, 3, 0).unwrap();
        let mut x = 0x1234_5678_9abc_def0u64;
        let noise: Vec<i32> = (0..512)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                ((x >> 40) as i32) - (1 << 23)
            })
            .collect();
        let mut out = Vec::new();
        p.push(&noise, &mut out).unwrap();
        let ctx = StreamContext {
            mode: Mode::Flac24,
            epoch: 3,
            start_pts_us: 0,
        };
        let data: Vec<AudioData> = out
            .iter()
            .map(|o| AudioData::parse(&o.plaintext).unwrap())
            .collect();
        assert_eq!(data.len(), 2);
        assert_eq!(p.stats().fallback_blocks, 1);
        for (i, d) in data.iter().enumerate() {
            d.validate(&ctx).unwrap();
            assert_eq!(d.codec, Codec::PcmS24Be);
            assert_eq!(d.sample_count, 256);
            assert_eq!(d.stream_pos, 256 * i as u64);
            assert!(d.flags & flags::FALLBACK_SPLIT != 0);
            assert_eq!(d.fec_index, i as u8);
        }
        // A quiet block afterwards is FLAC at stream_pos 512, fec slot 2.
        out.clear();
        p.push(&vec![5; 512], &mut out).unwrap();
        let d = AudioData::parse(&out[0].plaintext).unwrap();
        d.validate(&ctx).unwrap();
        assert_eq!((d.codec, d.stream_pos, d.fec_index), (Codec::Flac, 512, 2));
    }

    /// B2 end to end: the pathological 24-bit block (loud noise into digital silence, as at a
    /// STREAM_STOP padding boundary) goes out as FALLBACK_SPLIT PCM and is received bit-exactly.
    #[test]
    fn b2_flac24_noise_into_silence_falls_back_bit_exact() {
        use crate::rx::AudioReceiver;
        let mut x = 0x1234_5678_9abc_def1u64;
        let mut blk: Vec<i32> = (0..384)
            .map(|_| {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                ((x >> 40) as i32) - (1 << 23)
            })
            .collect();
        blk.extend(std::iter::repeat(0).take(128));
        let mut p = Packetizer::new(Mode::Flac24, 1, 0).unwrap();
        let mut out = Vec::new();
        let t = std::time::Instant::now();
        p.push(&blk, &mut out).unwrap();
        p.push(&blk[..300], &mut out).unwrap();
        p.finish(&mut out).unwrap(); // silence padding of the partial block
        assert!(t.elapsed().as_millis() < 2_000, "{:?}", t.elapsed());
        assert!(p.stats().fallback_blocks >= 1);
        let ctx = StreamContext {
            mode: Mode::Flac24,
            epoch: 1,
            start_pts_us: 0,
        };
        let mut rx = AudioReceiver::new(ctx, 150, 0).unwrap();
        for o in &out {
            if o.msg_type == crate::audio::MSG_AUDIO_DATA {
                rx.on_data_plaintext(&o.plaintext);
            } else {
                rx.on_parity_plaintext(&o.plaintext);
            }
        }
        for (i, &s) in blk.iter().enumerate() {
            assert_eq!(rx.sample_at(i as u64), Some(s), "sample {i}");
        }
    }

    #[test]
    fn rejects_out_of_range_and_epoch_zero() {
        assert!(Packetizer::new(Mode::Pcm16, 0, 0).is_err());
        let mut p = Packetizer::new(Mode::Pcm16, 1, 0).unwrap();
        assert!(p.push(&[40_000], &mut Vec::new()).is_err());
    }
}
