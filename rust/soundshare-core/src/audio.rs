//! Audio stream wire codecs (stream 0x02, UDP 5011): AUDIO_DATA (SPEC §8.3), AUDIO_PARITY
//! (§9.1), AUDIO_SUBSCRIBE (§8.5), the allowed `(mode, codec, sample_count, flags)`
//! combinations (§8.2) and the PTS formula (§8.1).

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use crate::error::{Error, Result};
use crate::limits::{
    AUDIO_HEADER_LEN, AUDIO_PAYLOAD_MAX, FEC_GROUP, FEC_REGION_HEADER, FEC_REGION_OFFSET,
    FEC_XOR_MAX, PARITY_HEADER_LEN, PTS_TOLERANCE_US, SAMPLE_RATE,
};
use crate::wire::{Reader, Writer};

pub const MSG_AUDIO_DATA: u8 = 0x01;
pub const MSG_AUDIO_PARITY: u8 = 0x02;
pub const MSG_AUDIO_SUBSCRIBE: u8 = 0x10;

/// AUDIO_DATA flag bits.
pub mod flags {
    pub const EPOCH_START: u8 = 1 << 0;
    pub const FALLBACK_SPLIT: u8 = 1 << 1;
    pub const CAL_SIGNAL: u8 = 1 << 2;
    /// Bits 3-7 MUST be 0.
    pub const DEFINED: u8 = 0x07;
}

/// Session audio mode (SESSION_CONFIG / STREAM_START `mode`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum Mode {
    Pcm16 = 1,
    Pcm24 = 2,
    Flac16 = 3,
    Flac24 = 4,
}

impl Mode {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            1 => Some(Self::Pcm16),
            2 => Some(Self::Pcm24),
            3 => Some(Self::Flac16),
            4 => Some(Self::Flac24),
            _ => None,
        }
    }
    /// Session bit depth.
    pub fn bits(self) -> u32 {
        match self {
            Self::Pcm16 | Self::Flac16 => 16,
            Self::Pcm24 | Self::Flac24 => 24,
        }
    }
    pub fn is_flac(self) -> bool {
        matches!(self, Self::Flac16 | Self::Flac24)
    }
    /// Samples per regular packet (480 / 240 / 512).
    pub fn packet_samples(self) -> usize {
        match self {
            Self::Pcm16 => 480,
            Self::Pcm24 => 240,
            Self::Flac16 | Self::Flac24 => 512,
        }
    }
    /// The PCM codec of this mode's depth.
    pub fn pcm_codec(self) -> Codec {
        if self.bits() == 16 {
            Codec::PcmS16Be
        } else {
            Codec::PcmS24Be
        }
    }
    /// Samples per PCM fallback packet in FLAC modes (512 for FLAC16, 256 for FLAC24).
    pub fn fallback_samples(self) -> Option<usize> {
        match self {
            Self::Flac16 => Some(512),
            Self::Flac24 => Some(256),
            _ => None,
        }
    }
}

/// Payload codec id (SPEC §8.2).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
#[repr(u8)]
pub enum Codec {
    PcmS16Be = 0x01,
    PcmS24Be = 0x02,
    Flac = 0x03,
}

impl Codec {
    pub fn from_u8(v: u8) -> Option<Self> {
        match v {
            1 => Some(Self::PcmS16Be),
            2 => Some(Self::PcmS24Be),
            3 => Some(Self::Flac),
            _ => None,
        }
    }
    /// Bytes per sample for PCM codecs.
    pub fn pcm_bytes(self) -> Option<usize> {
        match self {
            Self::PcmS16Be => Some(2),
            Self::PcmS24Be => Some(3),
            Self::Flac => None,
        }
    }
}

/// `pts_us(stream_pos) = start_pts_us + floor(stream_pos × 1 000 000 / 48 000)` (SPEC §8.1).
pub fn pts_for(start_pts_us: u64, stream_pos: u64) -> Option<u64> {
    let off = (u128::from(stream_pos) * 1_000_000) / u128::from(SAMPLE_RATE);
    start_pts_us.checked_add(u64::try_from(off).ok()?)
}

/// Per-epoch context a receiver validates packets against.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct StreamContext {
    pub mode: Mode,
    pub epoch: u32,
    pub start_pts_us: u64,
}

/// AUDIO_DATA (msg_type 0x01).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioData {
    pub epoch: u32,
    pub fec_group: u32,
    pub fec_index: u8,
    pub codec: Codec,
    pub flags: u8,
    /// Sent as 0, ignored on receipt, preserved bit-exactly through FEC.
    pub reserved: u8,
    pub sample_count: u16,
    pub stream_pos: u64,
    pub pts_us: u64,
    pub payload: Vec<u8>,
}

impl AudioData {
    /// Data packet index within the epoch (`k = fec_group × 4 + fec_index`).
    pub fn k(&self) -> u64 {
        u64::from(self.fec_group) * FEC_GROUP as u64 + u64::from(self.fec_index)
    }

    /// Plaintext (32-byte inner header + payload).
    pub fn encode(&self) -> Result<Vec<u8>> {
        if self.payload.len() > AUDIO_PAYLOAD_MAX {
            return Err(Error::Oversized);
        }
        if usize::from(self.fec_index) >= FEC_GROUP {
            return Err(Error::BadField("fec_index"));
        }
        let mut w = Writer::with_capacity(AUDIO_HEADER_LEN + self.payload.len());
        w.u32(self.epoch).u32(self.fec_group).u8(self.fec_index);
        self.write_region_header(&mut w);
        w.bytes(&self.payload);
        Ok(w.into_vec())
    }

    fn write_region_header(&self, w: &mut Writer) {
        w.u8(self.codec as u8)
            .u8(self.flags)
            .u8(self.reserved)
            .u16(self.sample_count)
            .u16(self.payload.len() as u16)
            .u64(self.stream_pos)
            .u64(self.pts_us);
    }

    /// FEC-protected region: plaintext bytes `[9, 32 + payload_len)`.
    pub fn region(&self) -> Vec<u8> {
        let mut w = Writer::with_capacity(FEC_REGION_HEADER + self.payload.len());
        self.write_region_header(&mut w);
        w.bytes(&self.payload);
        w.into_vec()
    }

    /// Parses an AUDIO_DATA plaintext (structure only; see [`AudioData::validate`]).
    pub fn parse(pt: &[u8]) -> Result<Self> {
        if pt.len() < AUDIO_HEADER_LEN {
            return Err(Error::Truncated);
        }
        if pt.len() > AUDIO_HEADER_LEN + AUDIO_PAYLOAD_MAX {
            return Err(Error::Oversized);
        }
        let mut r = Reader::new(pt);
        let epoch = r.u32()?;
        let fec_group = r.u32()?;
        let fec_index = r.u8()?;
        if usize::from(fec_index) >= FEC_GROUP {
            return Err(Error::BadField("fec_index"));
        }
        let rest = pt.get(FEC_REGION_OFFSET..).ok_or(Error::Truncated)?;
        let d = Self::from_region_exact(epoch, fec_group, fec_index, rest, true)?;
        Ok(d)
    }

    /// Rebuilds a packet from a (recovered) region (SPEC §9.1). The region may carry zero
    /// padding up to `xor_len`; anything non-zero past the payload is rejected.
    pub fn from_region(epoch: u32, fec_group: u32, fec_index: u8, region: &[u8]) -> Result<Self> {
        if usize::from(fec_index) >= FEC_GROUP {
            return Err(Error::BadField("fec_index"));
        }
        Self::from_region_exact(epoch, fec_group, fec_index, region, false)
    }

    fn from_region_exact(
        epoch: u32,
        fec_group: u32,
        fec_index: u8,
        region: &[u8],
        exact: bool,
    ) -> Result<Self> {
        let mut r = Reader::new(region);
        let codec = Codec::from_u8(r.u8()?).ok_or(Error::BadField("codec"))?;
        let flags = r.u8()?;
        if flags & !flags::DEFINED != 0 {
            return Err(Error::BadField("flags"));
        }
        let reserved = r.u8()?;
        let sample_count = r.u16()?;
        let payload_len = usize::from(r.u16()?);
        if payload_len > AUDIO_PAYLOAD_MAX {
            return Err(Error::BadField("payload_len"));
        }
        let stream_pos = r.u64()?;
        let pts_us = r.u64()?;
        let payload = r.bytes(payload_len)?.to_vec();
        let tail = r.bytes(r.remaining())?;
        if exact && !tail.is_empty() {
            return Err(Error::BadLength);
        }
        if tail.iter().any(|&b| b != 0) {
            return Err(Error::BadField("region padding"));
        }
        Ok(Self {
            epoch,
            fec_group,
            fec_index,
            codec,
            flags,
            reserved,
            sample_count,
            stream_pos,
            pts_us,
            payload,
        })
    }

    /// Validates the packet against the session (SPEC §8.1, §8.2, §8.3, §14 "Audio fields").
    pub fn validate(&self, ctx: &StreamContext) -> Result<()> {
        if self.epoch != ctx.epoch {
            return Err(Error::BadField("stream_epoch"));
        }
        let fallback = self.flags & flags::FALLBACK_SPLIT != 0;
        let n = usize::from(self.sample_count);
        let ok = matches!(
            (ctx.mode, self.codec, n, fallback),
            (Mode::Pcm16, Codec::PcmS16Be, 480, false)
                | (Mode::Pcm24, Codec::PcmS24Be, 240, false)
                | (Mode::Flac16, Codec::Flac, 512, false)
                | (Mode::Flac16, Codec::PcmS16Be, 512, true)
                | (Mode::Flac24, Codec::Flac, 512, false)
                | (Mode::Flac24, Codec::PcmS24Be, 256, true)
        );
        if !ok {
            return Err(Error::BadField("codec/sample_count/flags combination"));
        }
        match self.codec.pcm_bytes() {
            Some(b) if self.payload.len() != n * b => return Err(Error::BadField("payload_len")),
            None if self.payload.is_empty() => return Err(Error::BadField("payload_len")),
            _ => {}
        }
        // Alignment / continuity: PCM modes are strictly regular; FLAC modes are 512-aligned
        // with fallback halves at p and p + 256.
        let align: u64 = match (ctx.mode, n) {
            (Mode::Pcm16, _) => 480,
            (Mode::Pcm24, _) => 240,
            (_, 256) => 256,
            _ => 512,
        };
        if self.stream_pos % align != 0 {
            return Err(Error::BadField("stream_pos alignment"));
        }
        if !ctx.mode.is_flac() && self.stream_pos != self.k() * align {
            return Err(Error::BadField("stream_pos continuity"));
        }
        let k0 = self.k() == 0;
        if k0 != (self.flags & flags::EPOCH_START != 0) || (k0 && self.stream_pos != 0) {
            return Err(Error::BadField("EPOCH_START"));
        }
        if ctx.mode.is_flac()
            && (self.stream_pos > self.k().saturating_mul(512)
                || self.stream_pos < self.k().saturating_mul(256))
        {
            // Every FLAC-mode slot carries 256..=512 samples, so 256·k ≤ stream_pos ≤ 512·k.
            return Err(Error::BadField("stream_pos continuity"));
        }
        self.stream_pos
            .checked_add(u64::from(self.sample_count))
            .ok_or(Error::BadField("stream_pos"))?;
        let expect = pts_for(ctx.start_pts_us, self.stream_pos).ok_or(Error::BadField("pts_us"))?;
        if self.pts_us.abs_diff(expect) > PTS_TOLERANCE_US {
            return Err(Error::BadField("pts_us"));
        }
        Ok(())
    }
}

/// AUDIO_PARITY (msg_type 0x02).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct AudioParity {
    pub epoch: u32,
    pub fec_group: u32,
    /// 4, or 1..3 for the last group before STREAM_STOP.
    pub group_size: u8,
    /// XOR of the zero-padded regions; its length is `xor_len`.
    pub parity: Vec<u8>,
}

impl AudioParity {
    pub fn encode(&self) -> Result<Vec<u8>> {
        if !(FEC_REGION_HEADER..=FEC_XOR_MAX).contains(&self.parity.len()) {
            return Err(Error::BadField("xor_len"));
        }
        if !(1..=FEC_GROUP as u8).contains(&self.group_size) {
            return Err(Error::BadField("group_size"));
        }
        let mut w = Writer::with_capacity(PARITY_HEADER_LEN + self.parity.len());
        w.u32(self.epoch)
            .u32(self.fec_group)
            .u8(FEC_GROUP as u8)
            .u8(self.group_size)
            .u16(self.parity.len() as u16)
            .bytes(&self.parity);
        Ok(w.into_vec())
    }

    pub fn parse(pt: &[u8]) -> Result<Self> {
        let mut r = Reader::new(pt);
        let epoch = r.u32()?;
        let fec_group = r.u32()?;
        if usize::from(r.u8()?) != FEC_GROUP {
            return Err(Error::BadField("fec_index"));
        }
        let group_size = r.u8()?;
        if !(1..=FEC_GROUP as u8).contains(&group_size) {
            return Err(Error::BadField("group_size"));
        }
        let xor_len = usize::from(r.u16()?);
        if !(FEC_REGION_HEADER..=FEC_XOR_MAX).contains(&xor_len) {
            return Err(Error::BadField("xor_len"));
        }
        let parity = r.bytes(xor_len)?.to_vec();
        r.finish()?;
        Ok(Self {
            epoch,
            fec_group,
            group_size,
            parity,
        })
    }
}

/// AUDIO_SUBSCRIBE (msg_type 0x10, p→h), 8 bytes.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct AudioSubscribe {
    /// 0 = current.
    pub stream_epoch: u32,
    pub recv_buffer_ms: u16,
}

impl AudioSubscribe {
    pub const LEN: usize = 8;

    pub fn encode(&self) -> Vec<u8> {
        let mut w = Writer::with_capacity(Self::LEN);
        w.u32(self.stream_epoch).u16(self.recv_buffer_ms).u16(0);
        w.into_vec()
    }

    pub fn parse(pt: &[u8]) -> Result<Self> {
        let mut r = Reader::new(pt);
        let stream_epoch = r.u32()?;
        let recv_buffer_ms = r.u16()?;
        let _reserved = r.u16()?;
        r.finish()?;
        Ok(Self {
            stream_epoch,
            recv_buffer_ms,
        })
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    fn ctx(mode: Mode) -> StreamContext {
        StreamContext {
            mode,
            epoch: 1,
            start_pts_us: 9_000_150_000,
        }
    }

    pub(crate) fn pcm16_packet(k: u64) -> AudioData {
        let mut payload = Vec::new();
        for i in 0..480u64 {
            let v = (((480 * k + i) * 37) % 65536) as i64 - 32768;
            payload.extend_from_slice(&(v as i16).to_be_bytes());
        }
        AudioData {
            epoch: 1,
            fec_group: (k / 4) as u32,
            fec_index: (k % 4) as u8,
            codec: Codec::PcmS16Be,
            flags: if k == 0 { flags::EPOCH_START } else { 0 },
            reserved: 0,
            sample_count: 480,
            stream_pos: 480 * k,
            pts_us: pts_for(9_000_150_000, 480 * k).unwrap(),
            payload,
        }
    }

    #[test]
    fn tv5_inner_header() {
        let p = pcm16_packet(0);
        let pt = p.encode().unwrap();
        assert_eq!(
            hex::encode(&pt[..32]),
            "00000001000000000001010001e003c0000000000000000000000002187363f0"
        );
        assert_eq!(hex::encode(&pt[32..48]), "80008025804a806f809480b980de8103");
        assert_eq!(AudioData::parse(&pt).unwrap(), p);
        p.validate(&ctx(Mode::Pcm16)).unwrap();
        // Region round trip.
        let region = p.region();
        assert_eq!(region.len(), 23 + 960);
        assert_eq!(&pt[9..], &region[..]);
        assert_eq!(AudioData::from_region(1, 0, 0, &region).unwrap(), p);
    }

    #[test]
    fn pts_formula() {
        assert_eq!(pts_for(0, 48_000), Some(1_000_000));
        assert_eq!(pts_for(0, 1), Some(20)); // floor(20.83)
        assert_eq!(pts_for(10, 480), Some(10_010));
        assert_eq!(pts_for(u64::MAX, 48_000), None);
    }

    #[test]
    fn validation_rejects_disallowed_fields() {
        let c = ctx(Mode::Pcm16);
        let good = pcm16_packet(5);
        good.validate(&c).unwrap();
        let mut p = good.clone();
        p.epoch = 2;
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.pts_us += 2;
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.pts_us += 1; // within 1 µs
        p.validate(&c).unwrap();
        let mut p = good.clone();
        p.stream_pos += 480;
        p.pts_us = pts_for(c.start_pts_us, p.stream_pos).unwrap();
        assert!(p.validate(&c).is_err(), "continuity");
        let mut p = good.clone();
        p.flags |= flags::EPOCH_START;
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.flags |= flags::FALLBACK_SPLIT;
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.payload.pop();
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.sample_count = 240;
        assert!(p.validate(&c).is_err());
        let mut p = good.clone();
        p.codec = Codec::Flac;
        assert!(p.validate(&c).is_err());
        assert!(good.validate(&ctx(Mode::Pcm24)).is_err());
        let mut p0 = pcm16_packet(0);
        p0.flags = 0;
        assert!(p0.validate(&c).is_err(), "k = 0 needs EPOCH_START");
    }

    #[test]
    fn flac_mode_combinations() {
        let c = ctx(Mode::Flac24);
        let mk = |codec, n: u16, fl, pos: u64, k: u64, len: usize| AudioData {
            epoch: 1,
            fec_group: (k / 4) as u32,
            fec_index: (k % 4) as u8,
            codec,
            flags: fl | if k == 0 { flags::EPOCH_START } else { 0 },
            reserved: 0,
            sample_count: n,
            stream_pos: pos,
            pts_us: pts_for(c.start_pts_us, pos).unwrap(),
            payload: vec![0u8; len],
        };
        mk(Codec::Flac, 512, 0, 0, 0, 100).validate(&c).unwrap();
        mk(Codec::PcmS24Be, 256, flags::FALLBACK_SPLIT, 512, 1, 768)
            .validate(&c)
            .unwrap();
        mk(Codec::PcmS24Be, 256, flags::FALLBACK_SPLIT, 768, 2, 768)
            .validate(&c)
            .unwrap();
        assert!(mk(Codec::PcmS24Be, 256, 0, 512, 1, 768)
            .validate(&c)
            .is_err());
        assert!(mk(Codec::PcmS24Be, 240, flags::FALLBACK_SPLIT, 512, 1, 720)
            .validate(&c)
            .is_err());
        assert!(mk(Codec::Flac, 512, 0, 256, 1, 100).validate(&c).is_err());
        assert!(mk(Codec::Flac, 512, 0, 512, 1, 0).validate(&c).is_err());
        assert!(
            mk(Codec::Flac, 512, 0, 512 * 9, 3, 10)
                .validate(&c)
                .is_err(),
            "too far ahead of k"
        );
        let c16 = ctx(Mode::Flac16);
        mk(Codec::PcmS16Be, 512, flags::FALLBACK_SPLIT, 1024, 2, 1024)
            .validate(&c16)
            .unwrap();
        assert!(
            mk(Codec::PcmS16Be, 256, flags::FALLBACK_SPLIT, 1024, 2, 512)
                .validate(&c16)
                .is_err()
        );
    }

    #[test]
    fn hostile_audio_plaintexts_never_panic() {
        let pt = pcm16_packet(1).encode().unwrap();
        for n in 0..pt.len() {
            assert!(AudioData::parse(&pt[..n]).is_err(), "truncated {n}");
        }
        let mut long = pt.clone();
        long.push(0);
        assert!(AudioData::parse(&long).is_err());
        assert!(AudioData::parse(&vec![0u8; 32 + 1401]).is_err());
        // payload_len > 1400 in header.
        let mut m = pt.clone();
        m[14..16].copy_from_slice(&1401u16.to_be_bytes());
        assert!(AudioData::parse(&m).is_err());
        // Bad codec / fec_index / flags.
        for (off, v) in [
            (9usize, 0u8),
            (9, 4),
            (8, 4),
            (8, 255),
            (10, 0x08),
            (10, 0x80),
        ] {
            let mut m = pt.clone();
            m[off] = v;
            assert!(AudioData::parse(&m).is_err(), "off {off}");
        }
        // Reserved byte is ignored on receipt.
        let mut m = pt.clone();
        m[11] = 0x55;
        assert_eq!(AudioData::parse(&m).unwrap().reserved, 0x55);
        // Random garbage.
        let mut x: u64 = 0x1234_5678;
        for len in [0usize, 1, 31, 32, 33, 100, 1432, 1500] {
            let buf: Vec<u8> = (0..len)
                .map(|_| {
                    x ^= x << 13;
                    x ^= x >> 7;
                    x ^= x << 17;
                    x as u8
                })
                .collect();
            let _ = AudioData::parse(&buf);
            let _ = AudioParity::parse(&buf);
            let _ = AudioSubscribe::parse(&buf);
            let _ = AudioData::from_region(0, 0, 0, &buf);
        }
        // Region with non-zero padding.
        let mut region = pcm16_packet(1).region();
        region.push(1);
        assert!(AudioData::from_region(1, 0, 1, &region).is_err());
        region.pop();
        region.push(0);
        assert!(AudioData::from_region(1, 0, 1, &region).is_ok());
        assert!(AudioData::from_region(1, 0, 4, &region).is_err());
    }

    #[test]
    fn parity_and_subscribe_codecs() {
        let p = AudioParity {
            epoch: 1,
            fec_group: 7,
            group_size: 4,
            parity: vec![0xAA; 983],
        };
        let pt = p.encode().unwrap();
        assert_eq!(pt.len(), 12 + 983);
        assert_eq!(&pt[8..12], &[4, 4, 0x03, 0xd7]);
        assert_eq!(AudioParity::parse(&pt).unwrap(), p);
        for n in 0..pt.len() {
            assert!(AudioParity::parse(&pt[..n]).is_err());
        }
        for (off, v) in [(8usize, 3u8), (9, 0), (9, 5), (10, 0x06)] {
            let mut m = pt.clone();
            m[off] = v;
            assert!(AudioParity::parse(&m).is_err(), "off {off}");
        }
        let mut m = pt.clone();
        m.push(0);
        assert!(AudioParity::parse(&m).is_err());
        let mut bad = p.clone();
        bad.parity = vec![0; 22];
        assert!(bad.encode().is_err());
        bad.parity = vec![0; 1424];
        assert!(bad.encode().is_err());

        let s = AudioSubscribe {
            stream_epoch: 0,
            recv_buffer_ms: 150,
        };
        let b = s.encode();
        assert_eq!(b, vec![0, 0, 0, 0, 0, 150, 0, 0]);
        assert_eq!(AudioSubscribe::parse(&b).unwrap(), s);
        assert!(AudioSubscribe::parse(&b[..7]).is_err());
        assert!(AudioSubscribe::parse(&[0u8; 9]).is_err());
    }
}
