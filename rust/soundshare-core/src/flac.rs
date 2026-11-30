//! Per-packet FLAC frames (SPEC §8.4): one self-contained subset frame of 512 mono samples at
//! 48 kHz, 16 or 24 bit, frame number = `stream_pos / 512`. Pure Rust: `flacenc` encodes,
//! `symphonia` decodes from a synthetic STREAMINFO. The frame header is normalized to the exact
//! codes the spec requires (explicit 48 kHz rate code) and both CRCs are verified on receipt.

#![deny(
    clippy::indexing_slicing,
    clippy::unwrap_used,
    clippy::expect_used,
    clippy::panic
)]

use std::panic::{catch_unwind, AssertUnwindSafe};

use flacenc::component::BitRepr;
use flacenc::error::Verify;
use flacenc::source::Fill;
use symphonia::core::audio::{AudioBufferRef, Signal};
use symphonia::core::codecs::{CodecParameters, Decoder, DecoderOptions, CODEC_TYPE_FLAC};
use symphonia::core::formats::Packet;

use crate::error::{Error, Result};
use crate::limits::FLAC_BLOCK;

/// Synthetic 16-bit STREAMINFO (34 bytes, SPEC §8.4).
pub const STREAMINFO_16: [u8; 34] = streaminfo(16);
/// Synthetic 24-bit STREAMINFO (34 bytes, SPEC §8.4).
pub const STREAMINFO_24: [u8; 34] = streaminfo(24);

/// min/max block 512, min/max frame 0, 48 kHz, 1 channel, `bits`, total 0, MD5 0.
pub const fn streaminfo(bits: u32) -> [u8; 34] {
    let mut s = [0u8; 34];
    s[0] = 0x02; // min block 512
    s[1] = 0x00;
    s[2] = 0x02; // max block 512
    s[3] = 0x00;
    // bytes 4..10: min/max frame size 0
    // 20 bits sample rate | 3 bits (channels-1) | 5 bits (bps-1) | 36 bits total samples
    let sr: u32 = 48_000;
    s[10] = (sr >> 12) as u8;
    s[11] = (sr >> 4) as u8;
    let bps1 = bits - 1;
    s[12] = (((sr & 0x0F) << 4) as u8) | ((bps1 >> 4) as u8 & 0x01);
    s[13] = ((bps1 & 0x0F) << 4) as u8;
    s
}

/// Header codes required by §8.4.
const BLOCK_CODE_512: u8 = 0b1001;
const RATE_CODE_48K: u8 = 0b1010;
const SIZE_CODE_16: u8 = 0b100;
const SIZE_CODE_24: u8 = 0b110;

fn size_code(bits: u32) -> Result<u8> {
    match bits {
        16 => Ok(SIZE_CODE_16),
        24 => Ok(SIZE_CODE_24),
        _ => Err(Error::Unsupported("flac bit depth")),
    }
}

/// FLAC CRC-8 (poly 0x07, init 0).
pub fn crc8(data: &[u8]) -> u8 {
    let mut c: u8 = 0;
    for &b in data {
        c ^= b;
        for _ in 0..8 {
            c = if c & 0x80 != 0 {
                (c << 1) ^ 0x07
            } else {
                c << 1
            };
        }
    }
    c
}

/// FLAC CRC-16 (poly 0x8005, init 0).
pub fn crc16(data: &[u8]) -> u16 {
    let mut c: u16 = 0;
    for &b in data {
        c ^= u16::from(b) << 8;
        for _ in 0..8 {
            c = if c & 0x8000 != 0 {
                (c << 1) ^ 0x8005
            } else {
                c << 1
            };
        }
    }
    c
}

/// Decodes FLAC's UTF-8-like coded number; rejects overlong encodings. Returns (value, len).
fn decode_utf8_number(b: &[u8]) -> Result<(u64, usize)> {
    let first = *b.first().ok_or(Error::Truncated)?;
    let (len, mut v) = match first.leading_ones() {
        0 => return Ok((u64::from(first), 1)),
        2 => (2usize, u64::from(first & 0x1F)),
        3 => (3, u64::from(first & 0x0F)),
        4 => (4, u64::from(first & 0x07)),
        5 => (5, u64::from(first & 0x03)),
        6 => (6, u64::from(first & 0x01)),
        _ => return Err(Error::Decode("flac: bad frame number")),
    };
    for i in 1..len {
        let c = *b.get(i).ok_or(Error::Truncated)?;
        if c & 0xC0 != 0x80 {
            return Err(Error::Decode("flac: bad frame number"));
        }
        v = (v << 6) | u64::from(c & 0x3F);
    }
    let min = match len {
        2 => 0x80,
        3 => 0x800,
        4 => 0x1_0000,
        5 => 0x20_0000,
        _ => 0x400_0000,
    };
    if v < min {
        return Err(Error::Decode("flac: overlong frame number"));
    }
    Ok((v, len))
}

fn encode_utf8_number(v: u32) -> Vec<u8> {
    let v = u64::from(v);
    if v < 0x80 {
        return vec![v as u8];
    }
    let len = match v {
        0..=0x7FF => 2,
        0x800..=0xFFFF => 3,
        0x1_0000..=0x1F_FFFF => 4,
        0x20_0000..=0x3FF_FFFF => 5,
        _ => 6,
    };
    let mut out = vec![0u8; len];
    let mut x = v;
    for slot in out.iter_mut().skip(1).rev() {
        *slot = 0x80 | (x & 0x3F) as u8;
        x >>= 6;
    }
    let prefix: u8 = !(0xFFu8 >> len);
    if let Some(f) = out.first_mut() {
        *f = prefix | x as u8;
    }
    out
}

/// Parsed and validated frame header.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FrameHeader {
    pub bits: u32,
    pub frame_number: u64,
    /// Header length including the CRC-8 byte.
    pub header_len: usize,
}

/// Parses a frame header and requires exactly the §8.4 codes for `bits`, plus a valid CRC-8.
pub fn parse_frame_header(frame: &[u8], bits: u32) -> Result<FrameHeader> {
    let want_size = size_code(bits)?;
    let b0 = *frame.first().ok_or(Error::Truncated)?;
    let b1 = *frame.get(1).ok_or(Error::Truncated)?;
    let b2 = *frame.get(2).ok_or(Error::Truncated)?;
    let b3 = *frame.get(3).ok_or(Error::Truncated)?;
    if b0 != 0xFF || b1 != 0xF8 {
        // Sync 0b11111111111110, reserved 0, blocking strategy 0 (fixed).
        return Err(Error::Decode("flac: bad sync or blocking strategy"));
    }
    if b2 >> 4 != BLOCK_CODE_512 || b2 & 0x0F != RATE_CODE_48K {
        return Err(Error::Decode("flac: block size or rate code"));
    }
    if b3 >> 4 != 0 || (b3 >> 1) & 0x07 != want_size || b3 & 1 != 0 {
        return Err(Error::Decode("flac: channel or sample size code"));
    }
    let rest = frame.get(4..).ok_or(Error::Truncated)?;
    let (frame_number, n) = decode_utf8_number(rest)?;
    if frame_number >= 1 << 31 {
        return Err(Error::Decode("flac: frame number"));
    }
    let crc_at = 4 + n;
    let crc = *frame.get(crc_at).ok_or(Error::Truncated)?;
    let covered = frame.get(..crc_at).ok_or(Error::Truncated)?;
    if crc8(covered) != crc {
        return Err(Error::Decode("flac: header CRC-8"));
    }
    Ok(FrameHeader {
        bits,
        frame_number,
        header_len: crc_at + 1,
    })
}

/// Verifies the frame's trailing CRC-16.
pub fn verify_crc16(frame: &[u8]) -> Result<()> {
    let n = frame.len().checked_sub(2).ok_or(Error::Truncated)?;
    let body = frame.get(..n).ok_or(Error::Truncated)?;
    let tail = frame.get(n..).ok_or(Error::Truncated)?;
    let got = u16::from_be_bytes([
        *tail.first().ok_or(Error::Truncated)?,
        *tail.get(1).ok_or(Error::Truncated)?,
    ]);
    if crc16(body) != got {
        return Err(Error::Decode("flac: frame CRC-16"));
    }
    Ok(())
}

/// MSB-first bit reader over untrusted bytes.
struct Bits<'a> {
    b: &'a [u8],
    pos: usize,
}

impl Bits<'_> {
    fn bit(&mut self) -> Result<u32> {
        let byte = *self.b.get(self.pos / 8).ok_or(Error::Truncated)?;
        let v = (byte >> (7 - (self.pos % 8))) & 1;
        self.pos += 1;
        Ok(u32::from(v))
    }
    fn read(&mut self, n: u32) -> Result<u32> {
        let mut v = 0u32;
        for _ in 0..n {
            v = (v << 1) | self.bit()?;
        }
        Ok(v)
    }
    fn skip(&mut self, n: usize) -> Result<()> {
        let end = self.pos.checked_add(n).ok_or(Error::Truncated)?;
        if end > self.b.len() * 8 {
            return Err(Error::Truncated);
        }
        self.pos = end;
        Ok(())
    }
}

/// Subframe kind as seen by [`check_subset`].
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SubframeKind {
    Constant,
    Verbatim,
    Fixed { order: u32, partition_order: u32 },
    Lpc { order: u32, partition_order: u32 },
}

/// Checks the subset constraints of §8.4 on the single subframe: LPC order ≤ 12, Rice
/// partition order ≤ 8, FIXED order ≤ 4, no reserved types or coding methods.
pub fn check_subset(frame: &[u8], hdr: &FrameHeader) -> Result<SubframeKind> {
    let body = frame.get(hdr.header_len..).ok_or(Error::Truncated)?;
    let mut bs = Bits { b: body, pos: 0 };
    if bs.bit()? != 0 {
        return Err(Error::Decode("flac: subframe padding bit"));
    }
    let ty = bs.read(6)?;
    let mut wasted = 0u32;
    if bs.bit()? == 1 {
        wasted = 1;
        while bs.bit()? == 0 {
            wasted += 1;
            if wasted >= hdr.bits {
                return Err(Error::Decode("flac: wasted bits"));
            }
        }
    }
    let bps = hdr.bits - wasted;
    let residual = |bs: &mut Bits<'_>| -> Result<u32> {
        let method = bs.read(2)?;
        if method > 1 {
            return Err(Error::Decode("flac: reserved residual coding"));
        }
        let po = bs.read(4)?;
        if po > 8 {
            return Err(Error::Decode("flac: partition order > 8"));
        }
        Ok(po)
    };
    match ty {
        0 => Ok(SubframeKind::Constant),
        1 => Ok(SubframeKind::Verbatim),
        8..=12 => {
            let order = ty - 8;
            bs.skip((order * bps) as usize)?;
            let partition_order = residual(&mut bs)?;
            Ok(SubframeKind::Fixed {
                order,
                partition_order,
            })
        }
        32..=63 => {
            let order = ty - 31;
            if order > 12 {
                return Err(Error::Decode("flac: LPC order > 12"));
            }
            bs.skip((order * bps) as usize)?;
            let precision = bs.read(4)?;
            if precision == 0x0F {
                return Err(Error::Decode("flac: LPC precision"));
            }
            let _shift = bs.read(5)?;
            bs.skip((order * (precision + 1)) as usize)?;
            let partition_order = residual(&mut bs)?;
            Ok(SubframeKind::Lpc {
                order,
                partition_order,
            })
        }
        _ => Err(Error::Decode("flac: reserved subframe type")),
    }
}

/// Encoder for one mono 48 kHz stream at 16 or 24 bit.
pub struct FlacEncoder {
    bits: u32,
    config: flacenc::error::Verified<flacenc::config::Encoder>,
    stream_info: flacenc::component::StreamInfo,
    fb: flacenc::source::FrameBuf,
}

impl FlacEncoder {
    pub fn new(bits: u32) -> Result<Self> {
        size_code(bits)?;
        let mut cfg = flacenc::config::Encoder::default();
        cfg.block_size = FLAC_BLOCK;
        cfg.multithread = false;
        // Subset: LPC order ≤ 12 (flacenc default 10; its Rice partition order is ≤ 3 at 512).
        cfg.subframe_coding.qlpc.lpc_order = 10;
        cfg.stereo_coding.use_leftside = false;
        cfg.stereo_coding.use_rightside = false;
        cfg.stereo_coding.use_midside = false;
        let config = cfg
            .into_verified()
            .map_err(|_| Error::Internal("flacenc config"))?;
        let stream_info = flacenc::component::StreamInfo::new(48_000, 1, bits as usize)
            .map_err(|_| Error::Internal("flacenc stream info"))?;
        let fb = flacenc::source::FrameBuf::with_size(1, FLAC_BLOCK)
            .map_err(|_| Error::Internal("flacenc framebuf"))?;
        Ok(Self {
            bits,
            config,
            stream_info,
            fb,
        })
    }

    pub fn bits(&self) -> u32 {
        self.bits
    }

    /// Encodes exactly 512 samples as one frame with `frame_number`. The header is rewritten to
    /// the §8.4 codes and both CRCs are recomputed.
    pub fn encode_frame(&mut self, samples: &[i32], frame_number: u32) -> Result<Vec<u8>> {
        if samples.len() != FLAC_BLOCK {
            return Err(Error::InvalidArg("flac frame needs 512 samples"));
        }
        if frame_number >= 1 << 31 {
            return Err(Error::InvalidArg("frame number"));
        }
        let (lo, hi) = crate::pcm::sample_range(self.bits);
        if samples.iter().any(|&s| s < lo || s > hi) {
            return Err(Error::InvalidArg("sample out of range"));
        }
        self.fb
            .fill_interleaved(samples)
            .map_err(|_| Error::Internal("flacenc fill"))?;
        let frame = flacenc::encode_fixed_size_frame(
            &self.config,
            &self.fb,
            frame_number as usize,
            &self.stream_info,
        )
        .map_err(|_| Error::Internal("flacenc encode"))?;
        // B2 guard (flacenc 0.4.0 defect): its partitioned-Rice search packs per-parameter
        // costs as `bits << 4 | p` in u32 assuming costs fit in 28 bits, but merged partition
        // costs are not re-clamped, so for loud 24-bit residuals (≳ 2^19) the cost of small
        // Rice parameters wraps and p = 0 "wins". The result is a valid but absurd frame (about
        // 2^23 unary bits per sample: hundreds of MB) whose *writing* never finishes in useful
        // time. Encoding itself is bounded and `count_bits()` is O(1), so check before writing:
        // no correct encoding needs more than a VERBATIM subframe, which we then emit instead.
        if frame.count_bits() > verbatim_frame_len(self.bits, frame_number) * 8 {
            return verbatim_frame(samples, self.bits, frame_number);
        }
        let mut sink = flacenc::bitsink::ByteSink::new();
        frame
            .write(&mut sink)
            .map_err(|_| Error::Internal("flacenc write"))?;
        let mut out = sink.as_slice().to_vec();
        normalize_header(&mut out, self.bits, frame_number)?;
        Ok(out)
    }
}

/// The canonical §8.4 frame header for `bits` and `frame_number`, including its CRC-8.
fn frame_header(bits: u32, frame_number: u32) -> Result<Vec<u8>> {
    let mut hdr = vec![
        0xFF,
        0xF8,
        (BLOCK_CODE_512 << 4) | RATE_CODE_48K,
        size_code(bits)? << 1,
    ];
    hdr.extend_from_slice(&encode_utf8_number(frame_number));
    hdr.push(crc8(&hdr));
    Ok(hdr)
}

/// Exact byte length of a VERBATIM frame of 512 samples: the header (4 bytes, the UTF-8 frame
/// number and the CRC-8), one subframe-header byte, 512·bits/8 sample bytes and the CRC-16.
/// That is 1545 B at 24-bit and 1033 B at 16-bit for frame 0.
pub fn verbatim_frame_len(bits: u32, frame_number: u32) -> usize {
    4 + encode_utf8_number(frame_number).len() + 1 + 1 + FLAC_BLOCK * bits as usize / 8 + 2
}

/// A self-contained §8.4 subset frame with one VERBATIM subframe (type 0b000001, no wasted
/// bits): bounded size and work for any input. 512 × 16 or 24 bits is byte-aligned, so no
/// padding is needed before the CRC-16.
fn verbatim_frame(samples: &[i32], bits: u32, frame_number: u32) -> Result<Vec<u8>> {
    if samples.len() != FLAC_BLOCK {
        return Err(Error::InvalidArg("flac frame needs 512 samples"));
    }
    let mut out = frame_header(bits, frame_number)?;
    out.reserve(1 + FLAC_BLOCK * bits as usize / 8 + 2);
    out.push(0b0000_0010); // padding 0, type VERBATIM, no wasted bits
    for &s in samples {
        let b = s.to_be_bytes();
        match bits {
            16 => out.extend_from_slice(b.get(2..4).unwrap_or(&[0, 0])),
            _ => out.extend_from_slice(b.get(1..4).unwrap_or(&[0, 0, 0])),
        }
    }
    let c = crc16(&out);
    out.extend_from_slice(&c.to_be_bytes());
    Ok(out)
}

/// Rewrites the header to the canonical §8.4 form and recomputes CRC-8 and CRC-16.
fn normalize_header(frame: &mut Vec<u8>, bits: u32, frame_number: u32) -> Result<()> {
    // flacenc writes: FFF8, (block code << 4 | rate code 0 = "from STREAMINFO"), (chan, size),
    // UTF-8 frame number, CRC-8. Locate its header length, then splice ours in.
    let b2 = *frame.get(2).ok_or(Error::Internal("flac header"))?;
    if frame.first() != Some(&0xFF) || frame.get(1) != Some(&0xF8) || b2 >> 4 != BLOCK_CODE_512 {
        return Err(Error::Internal("unexpected flacenc header"));
    }
    let (_, n) = decode_utf8_number(frame.get(4..).ok_or(Error::Internal("flac header"))?)
        .map_err(|_| Error::Internal("flacenc frame number"))?;
    let old_len = 4 + n + 1;
    let hdr = frame_header(bits, frame_number)?;
    let tail_end = frame
        .len()
        .checked_sub(2)
        .ok_or(Error::Internal("flac frame"))?;
    let body = frame
        .get(old_len..tail_end)
        .ok_or(Error::Internal("flac frame"))?
        .to_vec();
    let mut out = hdr;
    out.extend_from_slice(&body);
    let c = crc16(&out);
    out.extend_from_slice(&c.to_be_bytes());
    *frame = out;
    Ok(())
}

/// Peer-side decoder (symphonia) with strict pre-validation.
pub struct FlacDecoder {
    bits: u32,
    inner: Box<dyn Decoder>,
}

impl FlacDecoder {
    pub fn new(bits: u32) -> Result<Self> {
        Ok(Self {
            bits,
            inner: Self::make(bits)?,
        })
    }

    fn make(bits: u32) -> Result<Box<dyn Decoder>> {
        let si = match bits {
            16 => STREAMINFO_16,
            24 => STREAMINFO_24,
            _ => return Err(Error::Unsupported("flac bit depth")),
        };
        let mut params = CodecParameters::new();
        params
            .for_codec(CODEC_TYPE_FLAC)
            .with_sample_rate(48_000)
            .with_bits_per_sample(bits)
            .with_extra_data(Box::from(&si[..]));
        let dec =
            symphonia::default::codecs::FlacDecoder::try_new(&params, &DecoderOptions::default())
                .map_err(|_| Error::Internal("symphonia flac init"))?;
        Ok(Box::new(dec))
    }

    /// Decodes one frame into exactly 512 samples appended to `out`. Rejects any header that
    /// disagrees with the session, a frame number ≠ `expected_frame_number`, bad CRCs and
    /// subset violations.
    pub fn decode(
        &mut self,
        frame: &[u8],
        expected_frame_number: u64,
        out: &mut Vec<i32>,
    ) -> Result<()> {
        let hdr = parse_frame_header(frame, self.bits)?;
        if hdr.frame_number != expected_frame_number {
            return Err(Error::Decode("flac: frame number mismatch"));
        }
        verify_crc16(frame)?;
        check_subset(frame, &hdr)?;
        let shift = 32 - self.bits;
        let start = out.len();
        let res = catch_unwind(AssertUnwindSafe(|| -> Result<()> {
            let pkt = Packet::new_from_slice(
                0,
                expected_frame_number * FLAC_BLOCK as u64,
                FLAC_BLOCK as u64,
                frame,
            );
            let buf = self
                .inner
                .decode(&pkt)
                .map_err(|_| Error::Decode("flac: symphonia"))?;
            match buf {
                AudioBufferRef::S32(b) => {
                    if b.spec().channels.count() != 1 || b.frames() != FLAC_BLOCK {
                        return Err(Error::Decode("flac: decoded size"));
                    }
                    out.extend(b.chan(0).iter().map(|&s| s >> shift));
                    Ok(())
                }
                _ => Err(Error::Decode("flac: unexpected sample format")),
            }
        }));
        match res {
            Ok(Ok(())) => Ok(()),
            Ok(Err(e)) => {
                out.truncate(start);
                Err(e)
            }
            Err(_) => {
                // Defense in depth: a decoder panic poisons it; rebuild and report a decode error.
                out.truncate(start);
                self.inner = Self::make(self.bits)?;
                Err(Error::Decode("flac: decoder panicked"))
            }
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn tv_flac_streaminfo_bytes() {
        assert_eq!(
            hex::encode(STREAMINFO_16),
            "020002000000000000000bb800f00000000000000000000000000000000000000000"
        );
        assert_eq!(
            hex::encode(STREAMINFO_24),
            "020002000000000000000bb801700000000000000000000000000000000000000000"
        );
    }

    #[test]
    fn utf8_numbers_roundtrip() {
        for v in [
            0u32,
            1,
            0x7F,
            0x80,
            0x7FF,
            0x800,
            0xFFFF,
            0x1_0000,
            0x1F_FFFF,
            0x20_0000,
            0x3FF_FFFF,
            0x7FFF_FFFF,
        ] {
            let e = encode_utf8_number(v);
            assert_eq!(
                decode_utf8_number(&e).unwrap(),
                (u64::from(v), e.len()),
                "{v:#x}"
            );
        }
        assert!(decode_utf8_number(&[0xC0, 0x80]).is_err()); // overlong
        assert!(decode_utf8_number(&[0x80]).is_err());
        assert!(decode_utf8_number(&[0xFE]).is_err());
        assert!(decode_utf8_number(&[0xC2]).is_err());
        assert!(decode_utf8_number(&[0xC2, 0x00]).is_err());
    }

    fn signal(bits: u32, n: usize, seed: u64, noisy: bool) -> Vec<i32> {
        let amp = ((1i64 << (bits - 1)) - 1) as f64;
        let mut x = seed | 1;
        (0..n)
            .map(|i| {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                if noisy {
                    let r = (x >> 11) as f64 / (1u64 << 53) as f64;
                    ((r * 2.0 - 1.0) * amp) as i32
                } else {
                    let t = i as f64 / 48_000.0;
                    (0.5 * amp * (2.0 * std::f64::consts::PI * 997.0 * t).sin()) as i32
                        + ((x >> 60) as i32 - 8)
                }
            })
            .collect()
    }

    #[test]
    fn encode_decode_bit_exact_and_header_codes() {
        for bits in [16u32, 24] {
            let mut enc = FlacEncoder::new(bits).unwrap();
            let mut dec = FlacDecoder::new(bits).unwrap();
            for (fnum, noisy) in [
                (0u32, false),
                (1, false),
                (127, false),
                (128, true),
                (70_000, false),
            ] {
                let s = signal(bits, 512, u64::from(fnum) + 7, noisy);
                let f = enc.encode_frame(&s, fnum).unwrap();
                let hdr = parse_frame_header(&f, bits).unwrap();
                assert_eq!(hdr.frame_number, u64::from(fnum));
                assert_eq!(f[2], 0x9A);
                assert_eq!(f[3], if bits == 16 { 0x08 } else { 0x0C });
                verify_crc16(&f).unwrap();
                let kind = check_subset(&f, &hdr).unwrap();
                match kind {
                    SubframeKind::Lpc {
                        order,
                        partition_order,
                    } => assert!(order <= 12 && partition_order <= 8),
                    SubframeKind::Fixed {
                        order,
                        partition_order,
                    } => assert!(order <= 4 && partition_order <= 8),
                    _ => {}
                }
                let mut out = Vec::new();
                dec.decode(&f, u64::from(fnum), &mut out).unwrap();
                assert_eq!(out, s, "bits {bits} frame {fnum}");
                if bits == 16 {
                    assert!(
                        f.len() <= 1100,
                        "16-bit worst case stays small: {}",
                        f.len()
                    );
                }
            }
        }
    }

    #[test]
    fn constant_and_extreme_signals() {
        for bits in [16u32, 24] {
            let (lo, hi) = crate::pcm::sample_range(bits);
            let mut enc = FlacEncoder::new(bits).unwrap();
            let mut dec = FlacDecoder::new(bits).unwrap();
            for s in [
                vec![0i32; 512],
                vec![hi; 512],
                vec![lo; 512],
                (0..512).map(|i| if i % 2 == 0 { hi } else { lo }).collect(),
            ] {
                let f = enc.encode_frame(&s, 3).unwrap();
                let mut out = Vec::new();
                dec.decode(&f, 3, &mut out).unwrap();
                assert_eq!(out, s);
            }
            assert!(enc.encode_frame(&[hi + 1; 512], 0).is_err());
            assert!(enc.encode_frame(&[0; 511], 0).is_err());
        }
    }

    #[test]
    fn decoder_rejects_hostile_frames() {
        let mut enc = FlacEncoder::new(16).unwrap();
        let mut dec = FlacDecoder::new(16).unwrap();
        let s = signal(16, 512, 99, false);
        let f = enc.encode_frame(&s, 5).unwrap();
        let mut out = Vec::new();
        // Wrong frame number for the stream position.
        assert!(dec.decode(&f, 6, &mut out).is_err());
        // Wrong session depth.
        assert!(FlacDecoder::new(24)
            .unwrap()
            .decode(&f, 5, &mut out)
            .is_err());
        // Every truncation, zero length and every single-bit flip is rejected without panic.
        for n in 0..f.len() {
            assert!(dec.decode(&f[..n], 5, &mut out).is_err(), "truncated {n}");
        }
        for byte in 0..f.len() {
            for bit in 0..8 {
                let mut m = f.clone();
                m[byte] ^= 1 << bit;
                assert!(dec.decode(&m, 5, &mut out).is_err(), "flip {byte}:{bit}");
            }
        }
        assert!(out.is_empty());
        // Header code variants: rate "from STREAMINFO", other block size, stereo, variable blocking.
        for (off, val) in [(2usize, 0x90u8), (2, 0x8A), (3, 0x18), (1, 0xF9)] {
            let mut m = f.clone();
            m[off] = val;
            let hl = parse_frame_header(&f, 16).unwrap().header_len;
            m[hl - 1] = crc8(&m[..hl - 1]);
            let n = m.len() - 2;
            let c = crc16(&m[..n]);
            m[n..].copy_from_slice(&c.to_be_bytes());
            assert!(dec.decode(&m, 5, &mut out).is_err(), "off {off}");
        }
        // Garbage that passes both CRCs but is not a valid subframe.
        let mut g = vec![0xFF, 0xF8, 0x9A, 0x08, 0x05];
        g.push(crc8(&g));
        g.extend_from_slice(&[0x7E, 0x00, 0x00]); // reserved subframe type
        let c = crc16(&g);
        g.extend_from_slice(&c.to_be_bytes());
        assert!(dec.decode(&g, 5, &mut out).is_err());
        // Random garbage with valid CRCs to exercise symphonia's error paths.
        let mut x = 0xDEAD_BEEFu64;
        for len in [8usize, 20, 100, 700] {
            let mut g = vec![0xFF, 0xF8, 0x9A, 0x08, 0x05];
            g.push(crc8(&g));
            g.push(0x02); // VERBATIM
            for _ in 0..len {
                x ^= x << 13;
                x ^= x >> 7;
                x ^= x << 17;
                g.push(x as u8);
            }
            let c = crc16(&g);
            g.extend_from_slice(&c.to_be_bytes());
            let _ = dec.decode(&g, 5, &mut out);
        }
        // Decoder still works afterwards.
        out.clear();
        dec.decode(&f, 5, &mut out).unwrap();
        assert_eq!(out, s);
    }

    fn xs(seed: u64) -> impl FnMut() -> u64 {
        let mut x = seed | 1;
        move || {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            x
        }
    }

    /// Uniform noise over ±amp (amp ≤ full scale at `bits`).
    fn noise(bits: u32, amp_shift: u32, n: usize, rng: &mut impl FnMut() -> u64) -> Vec<i32> {
        let (lo, hi) = crate::pcm::sample_range(bits);
        let span = (i64::from(hi) - i64::from(lo) + 1) >> amp_shift;
        (0..n)
            .map(|_| ((rng() >> 11) as i64 % span + (i64::from(lo) >> amp_shift)) as i32)
            .collect()
    }

    /// Encodes with a work/size budget and checks a bit-exact round trip.
    fn encode_checked(enc: &mut FlacEncoder, dec: &mut FlacDecoder, s: &[i32], fnum: u32) -> usize {
        let t = std::time::Instant::now();
        let f = enc.encode_frame(s, fnum).unwrap();
        let el = t.elapsed();
        let bits = enc.bits();
        assert!(
            f.len() <= verbatim_frame_len(bits, fnum),
            "frame {} B > verbatim {} B",
            f.len(),
            verbatim_frame_len(bits, fnum)
        );
        assert!(el.as_millis() < 1_000, "encode took {el:?}");
        let hdr = parse_frame_header(&f, bits).unwrap();
        verify_crc16(&f).unwrap();
        check_subset(&f, &hdr).unwrap();
        let mut out = Vec::new();
        dec.decode(&f, u64::from(fnum), &mut out).unwrap();
        assert_eq!(out, s);
        f.len()
    }

    /// B2 repro: 384 samples of full-scale 24-bit noise then 128 zeros (and the reverse) made
    /// flacenc pick Rice parameter 0 for 2^23-sized residuals: a ~413 MB "frame" whose writing
    /// never finished. Now bounded (≤ the verbatim size) and bit-exact.
    #[test]
    fn b2_noise_then_silence_terminates_bounded() {
        let mut enc = FlacEncoder::new(24).unwrap();
        let mut dec = FlacDecoder::new(24).unwrap();
        let mut rng = xs(0x1234_5678_9abc_def1);
        let n = noise(24, 0, 384, &mut rng);
        let mut fwd = n.clone();
        fwd.extend(std::iter::repeat(0).take(128));
        let mut rev = vec![0; 128];
        rev.extend(&n);
        for (name, blk) in [("noise+silence", &fwd), ("silence+noise", &rev)] {
            let len = encode_checked(&mut enc, &mut dec, blk, 0);
            eprintln!(
                "B2 {name}: {len} B (verbatim bound {})",
                verbatim_frame_len(24, 0)
            );
            // Over the 1400 B cap: the Packetizer sends it as the §8.2 PCM fallback.
            assert!(len > crate::limits::FLAC_FRAME_MAX);
        }
    }

    /// B2 fuzz: random 24-bit (and 16-bit) blocks mixing noise of several amplitudes and
    /// silence runs at many split points. Every encode is bounded in time and size and
    /// decodes bit-exactly.
    #[test]
    fn b2_fuzz_noise_and_silence_mixtures() {
        let splits = [
            0usize, 1, 13, 64, 100, 128, 200, 256, 300, 384, 448, 500, 511, 512,
        ];
        let t0 = std::time::Instant::now();
        let (mut frames, mut verbatim_guarded, mut max_len) = (0u32, 0u32, 0usize);
        for bits in [24u32, 16] {
            let mut enc = FlacEncoder::new(bits).unwrap();
            let mut dec = FlacDecoder::new(bits).unwrap();
            for seed in 1..=3u64 {
                let mut rng = xs(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15));
                for amp_shift in [0u32, 1, 2, 4] {
                    for &a in &splits {
                        for pattern in 0..3 {
                            let blk: Vec<i32> =
                                match pattern {
                                    0 => [noise(bits, amp_shift, a, &mut rng), vec![0; 512 - a]]
                                        .concat(),
                                    1 => [vec![0; a], noise(bits, amp_shift, 512 - a, &mut rng)]
                                        .concat(),
                                    _ => {
                                        let b = (a + 512) / 2;
                                        [
                                            noise(bits, amp_shift, a, &mut rng),
                                            vec![0; b - a],
                                            noise(bits, amp_shift, 512 - b, &mut rng),
                                        ]
                                        .concat()
                                    }
                                };
                            let fnum = (rng() % 100_000) as u32;
                            let len = encode_checked(&mut enc, &mut dec, &blk, fnum);
                            if len == verbatim_frame_len(bits, fnum) {
                                verbatim_guarded += 1;
                            }
                            max_len = max_len.max(len);
                            frames += 1;
                        }
                    }
                }
            }
        }
        let el = t0.elapsed();
        eprintln!("B2 fuzz: {frames} frames in {el:?}, {verbatim_guarded} at the verbatim size, max {max_len} B");
        assert!(el.as_secs() < 120, "fuzz took {el:?}");
    }

    #[test]
    fn noise_24bit_may_exceed_cap() {
        let mut enc = FlacEncoder::new(24).unwrap();
        let s = signal(24, 512, 1234, true);
        let f = enc.encode_frame(&s, 0).unwrap();
        // White full-scale 24-bit noise needs ~1.5 KB, i.e. it triggers the §8.4 fallback rule.
        assert!(f.len() > crate::limits::FLAC_FRAME_MAX, "len {}", f.len());
    }
}
