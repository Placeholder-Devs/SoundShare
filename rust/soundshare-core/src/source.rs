//! Host local-file source (SPEC §2.1, §12.1): symphonia demux + decode of lossless containers
//! only (FLAC, WAV, MKV with FLAC/PCM), channel mapping to wire order, and source
//! sample-rate conversion to 48 kHz. Only lossless decoders are compiled in.
//!
//! Dolby surround files (E-AC-3, E-AC-3 JOC / Atmos, AC-3, AC-4) are decoded outside symphonia
//! by an [`ExternalDecoder`] (SPEC §12.1a, D24): the Android platform decoder in
//! `soundshare-jni`. Their output is lossy and never bit-perfect (§12.2).

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;

use symphonia::core::audio::{AudioBufferRef, Signal};
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::{FormatOptions, FormatReader};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

use crate::dsp::channels::ChannelMap;
use crate::dsp::Frame6;
use crate::error::{Error, Result};
use crate::limits::SAMPLE_RATE;
use crate::resampler::{Resampler, SincTable};

/// One decoded block in wire order.
#[derive(Debug, Clone, PartialEq)]
pub enum SourceBlock {
    /// Integer samples at `bits` (bit-exact eligible).
    Int { bits: u32, frames: Vec<[i32; 6]> },
    /// Float samples, full scale ±1.
    Float(Vec<Frame6>),
}

impl SourceBlock {
    pub fn len(&self) -> usize {
        match self {
            Self::Int { frames, .. } => frames.len(),
            Self::Float(f) => f.len(),
        }
    }
    pub fn is_empty(&self) -> bool {
        self.len() == 0
    }
    /// Converts to float frames.
    pub fn to_float(&self) -> Vec<Frame6> {
        match self {
            Self::Int { bits, frames } => {
                let s = 1.0 / f64::from(1u32 << (bits - 1));
                frames.iter().map(|f| f.map(|v| f64::from(v) * s)).collect()
            }
            Self::Float(f) => f.clone(),
        }
    }
}

/// Most planes an external decoder may report (Android caps decoder output at 24).
pub const MAX_EXTERNAL_CHANNELS: usize = 24;

/// A decoder outside symphonia for a format it lacks (SPEC §12.1a, D24). Output is interleaved
/// `f32` (full scale ±1) in the decoder's plane order; `channel_map` routes it to wire order.
/// Implementations must not block for long: `next_interleaved` runs on the host's pump.
pub trait ExternalDecoder: Send {
    /// Output sample rate in Hz.
    fn sample_rate(&self) -> u32;
    /// Routes the decoder's planes to wire roles (`source_channels` = planes per frame).
    fn channel_map(&self) -> &ChannelMap;
    /// The next decoded block (`len` a multiple of the plane count); `Ok(None)` at end of
    /// stream.
    fn next_interleaved(&mut self) -> Result<Option<Vec<f32>>>;
    /// A short name for logs, such as the platform codec name.
    fn name(&self) -> &str;
    /// Stream length in frames at [`Self::sample_rate`], if the container declares one.
    fn total_frames(&self) -> Option<u64> {
        None
    }
}

enum Backend {
    Symphonia {
        reader: Box<dyn FormatReader>,
        decoder: Box<dyn Decoder>,
        track_id: u32,
    },
    External(Box<dyn ExternalDecoder>),
}

/// A decoded local file.
pub struct FileSource {
    backend: Backend,
    sample_rate: u32,
    bits: Option<u32>,
    map: ChannelMap,
    total_frames: Option<u64>,
    emitted: u64,
    poisoned: bool,
}

/// Error reported when symphonia panics on a hostile file (§16.4 `ERR_DECODE`, -18).
const PANIC_ERR: Error = Error::Decode("source decoder panicked");

fn sym_err(e: SymError) -> Error {
    match e {
        SymError::IoError(io) => Error::Io(io.to_string()),
        SymError::Unsupported(_) => Error::Unsupported("container or codec"),
        _ => Error::Decode("source decode"),
    }
}

impl FileSource {
    /// Opens any lossless source. `ext_hint` is a file extension like `"flac"` or `"wav"`.
    /// User files are untrusted: a panic inside symphonia is caught and reported as
    /// `Error::Decode` (`ERR_DECODE`).
    pub fn open(src: Box<dyn MediaSource>, ext_hint: Option<&str>) -> Result<Self> {
        catch_unwind(AssertUnwindSafe(|| Self::open_inner(src, ext_hint))).unwrap_or(Err(PANIC_ERR))
    }

    fn open_inner(src: Box<dyn MediaSource>, ext_hint: Option<&str>) -> Result<Self> {
        let mss = MediaSourceStream::new(src, Default::default());
        let mut hint = Hint::new();
        if let Some(e) = ext_hint {
            hint.with_extension(e);
        }
        let probed = symphonia::default::get_probe()
            .format(
                &hint,
                mss,
                &FormatOptions::default(),
                &MetadataOptions::default(),
            )
            .map_err(sym_err)?;
        let reader = probed.format;
        let track = reader
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or(Error::Unsupported("no audio track"))?;
        let params = track.codec_params.clone();
        let track_id = track.id;
        // Lossless only (§12.1). Other crates in the build may compile more symphonia
        // decoders in (File Share decodes MP3/Vorbis/ALAC locally), so gate explicitly.
        if !is_lossless_codec(params.codec) {
            return Err(Error::Unsupported("lossy or unknown codec"));
        }
        let decoder = symphonia::default::get_codecs()
            .make(&params, &DecoderOptions::default())
            .map_err(|_| Error::Unsupported("lossy or unknown codec"))?;
        let sample_rate = params
            .sample_rate
            .ok_or(Error::Unsupported("unknown sample rate"))?;
        let map = match params.channels {
            Some(ch) => ChannelMap::from_channels(ch)?,
            None => return Err(Error::Unsupported("unknown channel layout")),
        };
        Ok(Self {
            backend: Backend::Symphonia {
                reader,
                decoder,
                track_id,
            },
            sample_rate,
            bits: params.bits_per_sample,
            map,
            total_frames: params.n_frames.filter(|&n| n > 0),
            emitted: 0,
            poisoned: false,
        })
    }

    /// Wraps an external decoder (SPEC §12.1a). Its output is float, so it is never
    /// bit-exact; the rate must be one `SourceSrc` accepts.
    pub fn from_external(dec: Box<dyn ExternalDecoder>) -> Result<Self> {
        let sample_rate = dec.sample_rate();
        if !(8_000..=384_000).contains(&sample_rate) {
            return Err(Error::Unsupported("source sample rate"));
        }
        let map = dec.channel_map().clone();
        if map.source_channels == 0
            || map.source_channels > MAX_EXTERNAL_CHANNELS
            || map.routes.len() != map.source_channels
        {
            return Err(Error::Unsupported("unknown channel layout"));
        }
        Ok(Self {
            backend: Backend::External(dec),
            sample_rate,
            bits: None,
            map,
            total_frames: None,
            emitted: 0,
            poisoned: false,
        })
    }

    /// The external decoder's name, or `None` for a symphonia (lossless) source.
    pub fn external_decoder(&self) -> Option<&str> {
        match &self.backend {
            Backend::External(d) => Some(d.name()),
            Backend::Symphonia { .. } => None,
        }
    }

    pub fn sample_rate(&self) -> u32 {
        self.sample_rate
    }
    pub fn channel_map(&self) -> &ChannelMap {
        &self.map
    }
    /// Declared source depth, if known.
    pub fn source_bits(&self) -> Option<u32> {
        self.bits
    }
    /// Declared stream length in frames at [`Self::sample_rate`], if known.
    pub fn total_frames(&self) -> Option<u64> {
        match &self.backend {
            Backend::External(d) => d.total_frames(),
            Backend::Symphonia { .. } => self.total_frames,
        }
    }

    /// Decodes the next packet. `Ok(None)` at end of stream. A panic inside symphonia is
    /// caught, reported as `Error::Decode` (`ERR_DECODE`) and poisons this source: every later
    /// call returns the same error.
    pub fn next_block(&mut self) -> Result<Option<SourceBlock>> {
        if self.poisoned {
            return Err(PANIC_ERR);
        }
        match catch_unwind(AssertUnwindSafe(|| self.next_block_inner())) {
            Ok(r) => r,
            Err(_) => {
                self.poisoned = true;
                Err(PANIC_ERR)
            }
        }
    }

    /// True after symphonia panicked; the source must be dropped.
    pub fn is_poisoned(&self) -> bool {
        self.poisoned
    }

    fn next_block_inner(&mut self) -> Result<Option<SourceBlock>> {
        let (reader, decoder, track_id) = match &mut self.backend {
            Backend::Symphonia {
                reader,
                decoder,
                track_id,
            } => (reader, decoder, *track_id),
            Backend::External(d) => {
                return Ok(match d.next_interleaved()? {
                    Some(pcm) => Some(route_interleaved(&pcm, &self.map)),
                    None => None,
                })
            }
        };
        loop {
            let packet = match reader.next_packet() {
                Ok(p) => p,
                Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                    return Ok(None)
                }
                Err(SymError::ResetRequired) => return Ok(None),
                Err(e) => return Err(sym_err(e)),
            };
            if packet.track_id() != track_id {
                continue;
            }
            let decoded = match decoder.decode(&packet) {
                Ok(d) => d,
                Err(SymError::DecodeError(_)) => continue, // skip a corrupt packet
                Err(e) => return Err(sym_err(e)),
            };
            let mut block = convert(&decoded, self.bits, &self.map)?;
            // Trim encoder padding past the declared stream length.
            if let Some(total) = self.total_frames {
                let left =
                    usize::try_from(total.saturating_sub(self.emitted)).unwrap_or(usize::MAX);
                if left == 0 {
                    return Ok(None);
                }
                match &mut block {
                    SourceBlock::Int { frames, .. } => frames.truncate(left),
                    SourceBlock::Float(frames) => frames.truncate(left),
                }
            }
            self.emitted = self.emitted.saturating_add(block.len() as u64);
            return Ok(Some(block));
        }
    }
}

/// The codecs a surround file source accepts: FLAC and the PCM family (exactly the decoders
/// this crate enables itself).
pub fn is_lossless_codec(c: symphonia::core::codecs::CodecType) -> bool {
    use symphonia::core::codecs::*;
    const OK: [CodecType; 39] = [
        CODEC_TYPE_FLAC,
        CODEC_TYPE_PCM_S32LE,
        CODEC_TYPE_PCM_S32LE_PLANAR,
        CODEC_TYPE_PCM_S32BE,
        CODEC_TYPE_PCM_S32BE_PLANAR,
        CODEC_TYPE_PCM_S24LE,
        CODEC_TYPE_PCM_S24LE_PLANAR,
        CODEC_TYPE_PCM_S24BE,
        CODEC_TYPE_PCM_S24BE_PLANAR,
        CODEC_TYPE_PCM_S16LE,
        CODEC_TYPE_PCM_S16LE_PLANAR,
        CODEC_TYPE_PCM_S16BE,
        CODEC_TYPE_PCM_S16BE_PLANAR,
        CODEC_TYPE_PCM_S8,
        CODEC_TYPE_PCM_S8_PLANAR,
        CODEC_TYPE_PCM_U32LE,
        CODEC_TYPE_PCM_U32LE_PLANAR,
        CODEC_TYPE_PCM_U32BE,
        CODEC_TYPE_PCM_U32BE_PLANAR,
        CODEC_TYPE_PCM_U24LE,
        CODEC_TYPE_PCM_U24LE_PLANAR,
        CODEC_TYPE_PCM_U24BE,
        CODEC_TYPE_PCM_U24BE_PLANAR,
        CODEC_TYPE_PCM_U16LE,
        CODEC_TYPE_PCM_U16LE_PLANAR,
        CODEC_TYPE_PCM_U16BE,
        CODEC_TYPE_PCM_U16BE_PLANAR,
        CODEC_TYPE_PCM_U8,
        CODEC_TYPE_PCM_U8_PLANAR,
        CODEC_TYPE_PCM_F32LE,
        CODEC_TYPE_PCM_F32LE_PLANAR,
        CODEC_TYPE_PCM_F32BE,
        CODEC_TYPE_PCM_F32BE_PLANAR,
        CODEC_TYPE_PCM_F64LE,
        CODEC_TYPE_PCM_F64LE_PLANAR,
        CODEC_TYPE_PCM_F64BE,
        CODEC_TYPE_PCM_F64BE_PLANAR,
        CODEC_TYPE_PCM_ALAW,
        CODEC_TYPE_PCM_MULAW,
    ];
    OK.contains(&c)
}

fn route_int(planes: &[Vec<i32>], bits: u32, map: &ChannelMap) -> SourceBlock {
    let n = planes.first().map_or(0, Vec::len);
    if map.integer_exact && bits <= 24 {
        let mut frames = vec![[0i32; 6]; n];
        for (plane, route) in planes.iter().zip(&map.routes) {
            if let Some(d) = route.dest {
                for (f, &s) in frames.iter_mut().zip(plane) {
                    f[d.index()] = s;
                }
            }
        }
        return SourceBlock::Int { bits, frames };
    }
    let scale = 1.0 / (1u64 << (bits - 1)) as f64;
    let mut frames = vec![[0f64; 6]; n];
    for (plane, route) in planes.iter().zip(&map.routes) {
        if let Some(d) = route.dest {
            for (f, &s) in frames.iter_mut().zip(plane) {
                f[d.index()] += f64::from(s) * scale * route.gain;
            }
        }
    }
    SourceBlock::Float(frames)
}

fn route_float(planes: &[Vec<f64>], map: &ChannelMap) -> SourceBlock {
    let n = planes.first().map_or(0, Vec::len);
    let mut frames = vec![[0f64; 6]; n];
    for (plane, route) in planes.iter().zip(&map.routes) {
        if let Some(d) = route.dest {
            for (f, &s) in frames.iter_mut().zip(plane) {
                f[d.index()] += s * route.gain;
            }
        }
    }
    SourceBlock::Float(frames)
}

/// Routes interleaved float frames (`map.source_channels` planes) to wire order. A trailing
/// partial frame is dropped.
fn route_interleaved(pcm: &[f32], map: &ChannelMap) -> SourceBlock {
    let n = map.source_channels.max(1);
    let frames = pcm
        .chunks_exact(n)
        .map(|frame| {
            let mut out = [0f64; 6];
            for (&s, route) in frame.iter().zip(&map.routes) {
                // A platform decoder is not trusted to be finite (D18 W-1): NaN/inf → silence.
                if let (Some(d), true) = (route.dest, s.is_finite()) {
                    out[d.index()] += f64::from(s) * route.gain;
                }
            }
            out
        })
        .collect();
    SourceBlock::Float(frames)
}

fn planes_of<T: symphonia::core::sample::Sample, U>(
    b: &symphonia::core::audio::AudioBuffer<T>,
    f: impl Fn(T) -> U,
) -> Vec<Vec<U>> {
    (0..b.spec().channels.count())
        .map(|c| b.chan(c).iter().map(|&s| f(s)).collect())
        .collect()
}

fn convert(
    buf: &AudioBufferRef<'_>,
    declared_bits: Option<u32>,
    map: &ChannelMap,
) -> Result<SourceBlock> {
    Ok(match buf {
        AudioBufferRef::S8(b) => route_int(&planes_of(b, i32::from), 8, map),
        AudioBufferRef::S16(b) => route_int(&planes_of(b, i32::from), 16, map),
        AudioBufferRef::S24(b) => route_int(&planes_of(b, |s| s.inner()), 24, map),
        AudioBufferRef::S32(b) => {
            let bits = declared_bits.unwrap_or(32).clamp(8, 32);
            let shift = 32 - bits;
            route_int(&planes_of(b, |s| s >> shift), bits, map)
        }
        AudioBufferRef::U8(b) => route_int(&planes_of(b, |s| i32::from(s) - 128), 8, map),
        AudioBufferRef::U16(b) => route_int(&planes_of(b, |s| i32::from(s) - 32768), 16, map),
        AudioBufferRef::U24(b) => {
            route_int(&planes_of(b, |s| s.inner() as i32 - (1 << 23)), 24, map)
        }
        AudioBufferRef::U32(b) => {
            let p = planes_of(b, |s| (f64::from(s) - 2_147_483_648.0) / 2_147_483_648.0);
            route_float(&p, map)
        }
        AudioBufferRef::F32(b) => route_float(&planes_of(b, f64::from), map),
        AudioBufferRef::F64(b) => route_float(&planes_of(b, |s| s), map),
    })
}

/// 6-channel sample-rate converter to 48 kHz (float path).
pub struct SourceSrc {
    ratio: f64,
    chans: Vec<Resampler>,
    pending: std::collections::VecDeque<Frame6>,
}

impl SourceSrc {
    /// `src_rate` → 48 kHz. Fails for rates outside 8 kHz..=384 kHz.
    pub fn new(src_rate: u32) -> Result<Self> {
        if !(8_000..=384_000).contains(&src_rate) {
            return Err(Error::Unsupported("source sample rate"));
        }
        let ratio = f64::from(src_rate) / f64::from(SAMPLE_RATE);
        let table = Arc::new(SincTable::for_ratio(ratio));
        Ok(Self {
            ratio,
            chans: (0..6).map(|_| Resampler::new(table.clone())).collect(),
            pending: std::collections::VecDeque::new(),
        })
    }

    /// Input samples consumed per output sample.
    pub fn ratio(&self) -> f64 {
        self.ratio
    }

    /// Queues input frames and returns every output frame that can be produced.
    pub fn process(&mut self, input: &[Frame6]) -> Vec<Frame6> {
        self.pending.extend(input.iter().copied());
        let mut out = Vec::with_capacity((input.len() as f64 / self.ratio) as usize + 2);
        // Each output advances by `ratio`; it needs ceil(frac + ratio) new inputs at most.
        while self.pending.len() as f64 >= self.ratio.ceil() + 1.0 {
            let mut frame = [0f64; 6];
            // All channels share the same phase, so pull the same frames for each.
            let start_len = self.pending.len();
            let mut consumed = 0usize;
            for (c, r) in self.chans.iter_mut().enumerate() {
                let mut k = 0usize;
                let pending = &self.pending;
                frame[c] = r.next_sample(self.ratio, &mut || {
                    let v = pending.get(k).map_or(0.0, |f| f[c]);
                    k += 1;
                    v
                });
                consumed = k;
            }
            for _ in 0..consumed.min(start_len) {
                self.pending.pop_front();
            }
            out.push(frame);
        }
        out
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing, clippy::panic)]
mod tests {
    use super::*;

    #[test]
    fn only_lossless_codecs_pass_the_gate() {
        use symphonia::core::codecs::*;
        assert!(is_lossless_codec(CODEC_TYPE_FLAC));
        assert!(is_lossless_codec(CODEC_TYPE_PCM_S16LE));
        assert!(is_lossless_codec(CODEC_TYPE_PCM_F64BE_PLANAR));
        for c in [
            CODEC_TYPE_MP3,
            CODEC_TYPE_AAC,
            CODEC_TYPE_VORBIS,
            CODEC_TYPE_OPUS,
            CODEC_TYPE_ALAC,
            CODEC_TYPE_NULL,
        ] {
            assert!(!is_lossless_codec(c), "{c:?}");
        }
    }
    use std::io::Cursor;

    fn wav_extensible(
        channels: u16,
        bits: u16,
        rate: u32,
        mask: u32,
        frames: &[Vec<i32>],
    ) -> Vec<u8> {
        let bps = usize::from(bits / 8);
        let mut data = Vec::new();
        for f in frames {
            for &s in f {
                data.extend_from_slice(&s.to_le_bytes()[..bps]);
            }
        }
        let block_align = channels * bits / 8;
        let mut v = Vec::new();
        v.extend_from_slice(b"RIFF");
        v.extend_from_slice(&((4 + 8 + 40 + 8 + data.len()) as u32).to_le_bytes());
        v.extend_from_slice(b"WAVEfmt ");
        v.extend_from_slice(&40u32.to_le_bytes());
        v.extend_from_slice(&0xFFFEu16.to_le_bytes());
        v.extend_from_slice(&channels.to_le_bytes());
        v.extend_from_slice(&rate.to_le_bytes());
        v.extend_from_slice(&(rate * u32::from(block_align)).to_le_bytes());
        v.extend_from_slice(&block_align.to_le_bytes());
        v.extend_from_slice(&bits.to_le_bytes());
        v.extend_from_slice(&22u16.to_le_bytes());
        v.extend_from_slice(&bits.to_le_bytes());
        v.extend_from_slice(&mask.to_le_bytes());
        // KSDATAFORMAT_SUBTYPE_PCM
        v.extend_from_slice(&[
            0x01, 0x00, 0x00, 0x00, 0x00, 0x00, 0x10, 0x00, 0x80, 0x00, 0x00, 0xAA, 0x00, 0x38,
            0x9B, 0x71,
        ]);
        v.extend_from_slice(b"data");
        v.extend_from_slice(&(data.len() as u32).to_le_bytes());
        v.extend_from_slice(&data);
        v
    }

    fn read_all(src: &mut FileSource) -> Vec<SourceBlock> {
        let mut v = Vec::new();
        while let Some(b) = src.next_block().unwrap() {
            v.push(b);
        }
        v
    }

    #[test]
    fn wav_51_24bit_is_bit_exact_in_wire_order() {
        let frames: Vec<Vec<i32>> = (0..3000)
            .map(|i| {
                (0..6)
                    .map(|c| ((i * 104_729 + c * 7_777) % 16_000_000) - 8_000_000)
                    .collect()
            })
            .collect();
        let wav = wav_extensible(6, 24, 48_000, 0x3F, &frames);
        let mut src = FileSource::open(Box::new(Cursor::new(wav)), Some("wav")).unwrap();
        assert_eq!(src.sample_rate(), 48_000);
        assert!(src.channel_map().integer_exact);
        let mut got = Vec::new();
        for b in read_all(&mut src) {
            match b {
                SourceBlock::Int { bits, frames } => {
                    assert_eq!(bits, 24);
                    got.extend(frames);
                }
                SourceBlock::Float(_) => panic!("expected integer path"),
            }
        }
        assert_eq!(got.len(), 3000);
        for (g, f) in got.iter().zip(&frames) {
            assert_eq!(g.as_slice(), f.as_slice());
        }
    }

    #[test]
    fn flac_file_51_decodes_bit_exact() {
        use flacenc::component::BitRepr;
        use flacenc::error::Verify;
        let n = 9000usize;
        let inter: Vec<i32> = (0..n * 6)
            .map(|k| (((k as i64 * 2_654_435_761) >> 7) % 30_000) as i32)
            .collect();
        let source = flacenc::source::MemSource::from_samples(&inter, 6, 16, 48_000);
        let cfg = flacenc::config::Encoder::default().into_verified().unwrap();
        let stream = flacenc::encode_with_fixed_block_size(&cfg, source, 4096).unwrap();
        let mut sink = flacenc::bitsink::ByteSink::new();
        stream.write(&mut sink).unwrap();
        let mut src = FileSource::open(
            Box::new(Cursor::new(sink.as_slice().to_vec())),
            Some("flac"),
        )
        .unwrap();
        let mut got = Vec::new();
        for b in read_all(&mut src) {
            match b {
                SourceBlock::Int { bits, frames } => {
                    assert_eq!(bits, 16);
                    got.extend(frames);
                }
                SourceBlock::Float(_) => panic!("expected integer path"),
            }
        }
        assert_eq!(got.len(), n);
        for (i, g) in got.iter().enumerate() {
            assert_eq!(g.as_slice(), &inter[i * 6..i * 6 + 6], "frame {i}");
        }
    }

    /// A user file whose reads panic after `limit` bytes (stands in for a symphonia panic on a
    /// hostile file).
    struct PanickyFile {
        inner: Cursor<Vec<u8>>,
        limit: u64,
    }
    impl std::io::Read for PanickyFile {
        fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
            if self.inner.position() >= self.limit {
                panic!("simulated decoder panic");
            }
            std::io::Read::read(&mut self.inner, buf)
        }
    }
    impl std::io::Seek for PanickyFile {
        fn seek(&mut self, pos: std::io::SeekFrom) -> std::io::Result<u64> {
            self.inner.seek(pos)
        }
    }
    impl MediaSource for PanickyFile {
        fn is_seekable(&self) -> bool {
            true
        }
        fn byte_len(&self) -> Option<u64> {
            Some(self.inner.get_ref().len() as u64)
        }
    }

    /// W2: symphonia panics on untrusted files are caught and mapped to ERR_DECODE (-18).
    #[test]
    fn symphonia_panics_are_caught() {
        use std::io::Seek;
        let frames: Vec<Vec<i32>> = (0..200_000).map(|i| vec![i % 3000, -(i % 3000)]).collect();
        let wav = wav_extensible(2, 16, 48_000, 0x3, &frames);
        // Panic during probe.
        let f = PanickyFile {
            inner: Cursor::new(wav.clone()),
            limit: 0,
        };
        let e = FileSource::open(Box::new(f), Some("wav")).err().unwrap();
        assert_eq!(e, Error::Decode("source decoder panicked"));
        assert_eq!(e.code(), crate::error::code::ERR_DECODE);
        // Panic during decode: the source is poisoned afterwards.
        let mut inner = Cursor::new(wav);
        inner.seek(std::io::SeekFrom::Start(0)).unwrap();
        let f = PanickyFile {
            inner,
            limit: 100_000,
        };
        let mut src = FileSource::open(Box::new(f), Some("wav")).unwrap();
        let mut got_err = None;
        for _ in 0..10_000 {
            match src.next_block() {
                Ok(Some(_)) => continue,
                Ok(None) => break,
                Err(e) => {
                    got_err = Some(e);
                    break;
                }
            }
        }
        assert_eq!(got_err, Some(Error::Decode("source decoder panicked")));
        assert!(src.is_poisoned());
        assert_eq!(
            src.next_block(),
            Err(Error::Decode("source decoder panicked"))
        );
    }

    #[test]
    fn stereo_16bit_and_rejections() {
        let frames: Vec<Vec<i32>> = (0..100).map(|i| vec![i, -i]).collect();
        let wav = wav_extensible(2, 16, 44_100, 0x3, &frames);
        let mut src = FileSource::open(Box::new(Cursor::new(wav)), Some("wav")).unwrap();
        assert!(src.channel_map().is_stereo());
        assert_eq!(src.sample_rate(), 44_100);
        let b = read_all(&mut src);
        assert!(matches!(&b[0], SourceBlock::Int { bits: 16, .. }));
        // Garbage and empty inputs are errors, not panics.
        assert!(FileSource::open(Box::new(Cursor::new(vec![0u8; 100])), None).is_err());
        assert!(FileSource::open(Box::new(Cursor::new(Vec::new())), Some("flac")).is_err());
        let mut bad = wav_extensible(2, 16, 48_000, 0x3, &frames);
        bad.truncate(60);
        let _ =
            FileSource::open(Box::new(Cursor::new(bad)), Some("wav")).map(|mut s| s.next_block());
    }

    #[test]
    fn src_44k1_to_48k_rate_and_tone() {
        let mut src = SourceSrc::new(44_100).unwrap();
        let w = 2.0 * std::f64::consts::PI * 1000.0 / 44_100.0;
        let input: Vec<Frame6> = (0..44_100)
            .map(|n| [(w * n as f64).sin() * 0.5, 0.0, 0.0, 0.0, 0.0, 0.0])
            .collect();
        let out = src.process(&input);
        assert!((out.len() as i64 - 48_000).abs() < 10, "len {}", out.len());
        // The tone keeps its amplitude after the transient.
        let peak = out[2000..].iter().fold(0.0f64, |m, f| m.max(f[0].abs()));
        assert!((peak - 0.5).abs() < 0.01, "peak {peak}");
        assert!(SourceSrc::new(1000).is_err());
    }

    // ---- external decoders (§12.1a, D24) ----

    use crate::dsp::channels::{PlaneRoute, Role};

    struct FakeDecoder {
        rate: u32,
        map: ChannelMap,
        blocks: Vec<Vec<f32>>,
        panic_next: bool,
    }

    impl ExternalDecoder for FakeDecoder {
        fn sample_rate(&self) -> u32 {
            self.rate
        }
        fn channel_map(&self) -> &ChannelMap {
            &self.map
        }
        fn next_interleaved(&mut self) -> Result<Option<Vec<f32>>> {
            if self.panic_next {
                panic!("hostile stream");
            }
            Ok(if self.blocks.is_empty() {
                None
            } else {
                Some(self.blocks.remove(0))
            })
        }
        fn name(&self) -> &str {
            "fake"
        }
    }

    fn fake(rate: u32, map: ChannelMap, blocks: Vec<Vec<f32>>) -> Box<dyn ExternalDecoder> {
        Box::new(FakeDecoder {
            rate,
            map,
            blocks,
            panic_next: false,
        })
    }

    #[test]
    fn external_routes_float_to_wire_order_and_ends() {
        // 3 planes: FL, FR at -6 dB, and a discarded plane; one trailing partial frame.
        let map = ChannelMap::from_routes(
            vec![
                PlaneRoute {
                    dest: Some(Role::FL),
                    gain: 1.0,
                },
                PlaneRoute {
                    dest: Some(Role::FR),
                    gain: 0.5,
                },
                PlaneRoute {
                    dest: None,
                    gain: 0.0,
                },
            ],
            MAX_EXTERNAL_CHANNELS,
        )
        .unwrap();
        assert!(!map.integer_exact);
        let mut src = FileSource::from_external(fake(
            48_000,
            map,
            vec![vec![0.25, 0.5, 0.9, -0.25, -0.5, 0.9, 0.1]],
        ))
        .unwrap();
        assert_eq!(src.external_decoder(), Some("fake"));
        assert_eq!(src.sample_rate(), 48_000);
        assert_eq!(src.source_bits(), None);
        let Some(SourceBlock::Float(f)) = src.next_block().unwrap() else {
            panic!("expected a float block");
        };
        assert_eq!(
            f,
            vec![
                [0.25, 0.25, 0.0, 0.0, 0.0, 0.0],
                [-0.25, -0.25, 0.0, 0.0, 0.0, 0.0]
            ]
        );
        assert_eq!(src.next_block().unwrap(), None);
    }

    #[test]
    fn external_non_finite_samples_are_silenced() {
        let mut src = FileSource::from_external(fake(
            48_000,
            ChannelMap::by_count(2).unwrap(),
            vec![vec![f32::NAN, f32::INFINITY, 0.5, f32::NEG_INFINITY]],
        ))
        .unwrap();
        let Some(SourceBlock::Float(f)) = src.next_block().unwrap() else {
            panic!("expected a float block");
        };
        assert_eq!(f, vec![[0.0; 6], [0.5, 0.0, 0.0, 0.0, 0.0, 0.0]]);
    }

    #[test]
    fn external_panic_poisons_the_source() {
        let mut src = FileSource::from_external(Box::new(FakeDecoder {
            rate: 48_000,
            map: ChannelMap::by_count(6).unwrap(),
            blocks: vec![],
            panic_next: true,
        }))
        .unwrap();
        assert!(matches!(src.next_block(), Err(Error::Decode(_))));
        assert!(src.is_poisoned());
        assert!(matches!(src.next_block(), Err(Error::Decode(_))));
    }

    #[test]
    fn external_rejects_bad_rate_and_layout() {
        let six = ChannelMap::by_count(6).unwrap();
        assert!(matches!(
            FileSource::from_external(fake(4_000, six.clone(), vec![])),
            Err(Error::Unsupported(_))
        ));
        assert!(matches!(
            FileSource::from_external(fake(500_000, six, vec![])),
            Err(Error::Unsupported(_))
        ));
        assert!(ChannelMap::from_routes(vec![], MAX_EXTERNAL_CHANNELS).is_err());
        let many = vec![
            PlaneRoute {
                dest: None,
                gain: 0.0
            };
            MAX_EXTERNAL_CHANNELS + 1
        ];
        assert!(ChannelMap::from_routes(many, MAX_EXTERNAL_CHANNELS).is_err());
    }

    #[test]
    fn symphonia_sources_report_no_external_decoder() {
        let wav = wav_extensible(2, 16, 48_000, 0x3, &[vec![1, 2], vec![3, 4]]);
        let src = FileSource::open(Box::new(Cursor::new(wav)), Some("wav")).unwrap();
        assert_eq!(src.external_decoder(), None);
    }
}
