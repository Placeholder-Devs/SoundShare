//! Local track decoding for File Share (FILESHARE_SYNC_SPEC §3, D-FS1 hybrid).
//!
//! Every device decodes the same file bytes to the same 48 kHz **stereo** sample timeline:
//! - symphonia (FLAC, WAV/PCM, MP3, Vorbis, ALAC) with gapless trimming and accurate seeks:
//!   identical code, so identical PCM on every phone;
//! - the phone's own `MediaCodec` (AAC, Opus, anything else) on Android, see `ndk_dec`.
//!
//! Multichannel files are folded down to stereo here: File Share never plays surround.
//! Non-48 kHz sources are resampled with core's polyphase resampler; a seek restarts the
//! resampler at the native frame nearest to the target, so a device that seeks lands within half
//! a native sample (≤ 11 µs at 44.1 kHz) of one that played through.

use std::collections::VecDeque;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;

use soundshare_core::error::{Error, Result};
use soundshare_core::resampler::{Resampler, SincTable};
use symphonia::core::audio::{Channels, SampleBuffer, SignalSpec};
use symphonia::core::codecs::{Decoder, DecoderOptions, CODEC_TYPE_NULL};
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::{FormatOptions, FormatReader, SeekMode, SeekTo};
use symphonia::core::io::{MediaSource, MediaSourceStream};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::probe::Hint;

/// A decoder of one track to stereo frames at its native rate.
pub trait PcmDecoder: Send {
    fn rate(&self) -> u32;
    /// Total frames at the native rate, after gapless trimming, if the container says.
    fn len_frames(&self) -> Option<u64>;
    /// Makes the next `read` start exactly at native frame `frame` (0 = first audible frame).
    fn seek(&mut self, frame: u64) -> Result<()>;
    /// The next decoded stereo frames; `Ok(None)` at the end of the track.
    fn read(&mut self) -> Result<Option<Vec<[f32; 2]>>>;
    /// Short name for logs.
    fn name(&self) -> &str;
}

const MINUS_3DB: f32 = std::f32::consts::FRAC_1_SQRT_2;

/// Stereo fold-down weights `(to_left, to_right)` for one channel of a symphonia layout.
fn fold_weights(ch: Channels) -> Vec<(f32, f32)> {
    let n = ch.count();
    if n == 1 {
        return vec![(1.0, 1.0)];
    }
    let mut w = Vec::with_capacity(n);
    for c in ch.iter() {
        let g = if c == Channels::FRONT_LEFT
            || c == Channels::FRONT_LEFT_CENTRE
            || c == Channels::FRONT_LEFT_WIDE
        {
            (1.0, 0.0)
        } else if c == Channels::FRONT_RIGHT
            || c == Channels::FRONT_RIGHT_CENTRE
            || c == Channels::FRONT_RIGHT_WIDE
        {
            (0.0, 1.0)
        } else if c == Channels::FRONT_CENTRE || c == Channels::REAR_CENTRE {
            (MINUS_3DB, MINUS_3DB)
        } else if c == Channels::SIDE_LEFT
            || c == Channels::REAR_LEFT
            || c == Channels::TOP_FRONT_LEFT
            || c == Channels::TOP_REAR_LEFT
        {
            (MINUS_3DB, 0.0)
        } else if c == Channels::SIDE_RIGHT
            || c == Channels::REAR_RIGHT
            || c == Channels::TOP_FRONT_RIGHT
            || c == Channels::TOP_REAR_RIGHT
        {
            (0.0, MINUS_3DB)
        } else if c == Channels::LFE1 || c == Channels::LFE2 {
            (0.0, 0.0)
        } else {
            (0.5, 0.5)
        };
        w.push(g);
    }
    // Keep the louder side at or below unity gain (no clipping from the fold-down).
    let (sl, sr) = w
        .iter()
        .fold((0.0f32, 0.0f32), |(a, b), &(l, r)| (a + l, b + r));
    let norm = sl.max(sr).max(1.0);
    w.into_iter().map(|(l, r)| (l / norm, r / norm)).collect()
}

/// Folds interleaved `channels`-channel samples into stereo frames.
pub fn fold_interleaved(pcm: &[f32], weights: &[(f32, f32)]) -> Vec<[f32; 2]> {
    let n = weights.len().max(1);
    pcm.chunks_exact(n)
        .map(|f| {
            if n == 2 {
                return [clean(f.first()), clean(f.get(1))];
            }
            let (mut l, mut r) = (0.0f32, 0.0f32);
            for (&s, &(a, b)) in f.iter().zip(weights) {
                let s = if s.is_finite() { s } else { 0.0 };
                l += s * a;
                r += s * b;
            }
            [l, r]
        })
        .collect()
}

fn clean(s: Option<&f32>) -> f32 {
    s.copied().filter(|v| v.is_finite()).unwrap_or(0.0)
}

/// symphonia-backed decoder (local playback only; the file is the user's or a verified copy).
pub struct SymphoniaDecoder {
    reader: Box<dyn FormatReader>,
    decoder: Box<dyn Decoder>,
    track_id: u32,
    rate: u32,
    len: Option<u64>,
    /// `ts → frames` when the timebase is not 1/rate: (numer·rate, denom).
    tb: Option<(u64, u64)>,
    weights: Vec<(f32, f32)>,
    /// Frames still to drop from the next packets (accurate seek).
    discard_until: Option<u64>,
    buf: Option<SampleBuffer<f32>>,
    name: String,
    poisoned: bool,
}

fn sym_err(e: SymError) -> Error {
    match e {
        SymError::IoError(io) => Error::Io(io.to_string()),
        SymError::Unsupported(_) => Error::Unsupported("container or codec"),
        _ => Error::Decode("track decode"),
    }
}

const PANIC_ERR: Error = Error::Decode("track decoder panicked");

impl SymphoniaDecoder {
    /// Opens `src`. A panic inside symphonia (hostile file) is caught.
    pub fn open(src: Box<dyn MediaSource>, ext_hint: Option<&str>) -> Result<Self> {
        catch_unwind(AssertUnwindSafe(|| Self::open_inner(src, ext_hint))).unwrap_or(Err(PANIC_ERR))
    }

    fn open_inner(src: Box<dyn MediaSource>, ext_hint: Option<&str>) -> Result<Self> {
        let mss = MediaSourceStream::new(src, Default::default());
        let mut hint = Hint::new();
        if let Some(e) = ext_hint {
            hint.with_extension(e);
        }
        let opts = FormatOptions {
            enable_gapless: true,
            ..Default::default()
        };
        let probed = symphonia::default::get_probe()
            .format(&hint, mss, &opts, &MetadataOptions::default())
            .map_err(sym_err)?;
        let reader = probed.format;
        let track = reader
            .tracks()
            .iter()
            .find(|t| t.codec_params.codec != CODEC_TYPE_NULL)
            .ok_or(Error::Unsupported("no audio track"))?;
        let params = track.codec_params.clone();
        let track_id = track.id;
        let decoder = symphonia::default::get_codecs()
            .make(&params, &DecoderOptions::default())
            .map_err(|_| Error::Unsupported("codec"))?;
        let rate = params
            .sample_rate
            .filter(|r| (8_000..=384_000).contains(r))
            .ok_or(Error::Unsupported("sample rate"))?;
        let channels = params
            .channels
            .unwrap_or(Channels::FRONT_LEFT | Channels::FRONT_RIGHT);
        if channels.count() == 0 || channels.count() > 32 {
            return Err(Error::Unsupported("channel layout"));
        }
        let tb = params.time_base.and_then(|tb| {
            let (n, d) = (u64::from(tb.numer), u64::from(tb.denom));
            if d == 0 || (n == 1 && d == u64::from(rate)) {
                None
            } else {
                Some((n.saturating_mul(u64::from(rate)), d))
            }
        });
        let name = symphonia::default::get_codecs()
            .get_codec(params.codec)
            .map(|d| d.short_name.to_owned())
            .unwrap_or_else(|| "symphonia".to_owned());
        Ok(Self {
            reader,
            decoder,
            track_id,
            rate,
            len: params.n_frames.filter(|&n| n > 0),
            tb,
            weights: fold_weights(channels),
            discard_until: None,
            buf: None,
            name,
            poisoned: false,
        })
    }

    fn ts_to_frames(&self, ts: u64) -> u64 {
        match self.tb {
            None => ts,
            Some((n, d)) => {
                u64::try_from(u128::from(ts) * u128::from(n) / u128::from(d)).unwrap_or(u64::MAX)
            }
        }
    }

    fn frames_to_ts(&self, f: u64) -> u64 {
        match self.tb {
            None => f,
            Some((n, d)) if n > 0 => {
                u64::try_from(u128::from(f) * u128::from(d) / u128::from(n)).unwrap_or(u64::MAX)
            }
            Some(_) => f,
        }
    }

    fn read_inner(&mut self) -> Result<Option<Vec<[f32; 2]>>> {
        loop {
            let packet = match self.reader.next_packet() {
                Ok(p) => p,
                Err(SymError::IoError(e)) if e.kind() == std::io::ErrorKind::UnexpectedEof => {
                    return Ok(None)
                }
                Err(SymError::ResetRequired) => return Ok(None),
                Err(e) => return Err(sym_err(e)),
            };
            if packet.track_id() != self.track_id {
                continue;
            }
            let start = self.ts_to_frames(packet.ts());
            let decoded = match self.decoder.decode(&packet) {
                Ok(d) => d,
                Err(SymError::DecodeError(_)) => continue,
                Err(e) => return Err(sym_err(e)),
            };
            let spec: SignalSpec = *decoded.spec();
            let frames = decoded.frames();
            if frames == 0 {
                continue;
            }
            let need = frames * spec.channels.count();
            if self.buf.as_ref().map_or(true, |b| b.capacity() < need) {
                self.buf = Some(SampleBuffer::new(frames as u64, spec));
            }
            let Some(buf) = self.buf.as_mut() else {
                continue;
            };
            buf.copy_interleaved_ref(decoded);
            if spec.channels.count() != self.weights.len() {
                self.weights = fold_weights(spec.channels);
            }
            let mut out = fold_interleaved(buf.samples(), &self.weights);
            if let Some(target) = self.discard_until {
                let end = start.saturating_add(out.len() as u64);
                if end <= target {
                    continue;
                }
                let drop = usize::try_from(target.saturating_sub(start)).unwrap_or(0);
                out.drain(..drop.min(out.len()));
                self.discard_until = None;
            }
            if out.is_empty() {
                continue;
            }
            return Ok(Some(out));
        }
    }
}

impl PcmDecoder for SymphoniaDecoder {
    fn rate(&self) -> u32 {
        self.rate
    }
    fn len_frames(&self) -> Option<u64> {
        self.len
    }
    fn seek(&mut self, frame: u64) -> Result<()> {
        if self.poisoned {
            return Err(PANIC_ERR);
        }
        let ts = self.frames_to_ts(frame);
        let track_id = self.track_id;
        let r = catch_unwind(AssertUnwindSafe(|| {
            self.reader
                .seek(SeekMode::Accurate, SeekTo::TimeStamp { ts, track_id })
        }));
        match r {
            Ok(Ok(_)) => {
                self.decoder.reset();
                self.discard_until = Some(frame);
                Ok(())
            }
            Ok(Err(e)) => Err(sym_err(e)),
            Err(_) => {
                self.poisoned = true;
                Err(PANIC_ERR)
            }
        }
    }
    fn read(&mut self) -> Result<Option<Vec<[f32; 2]>>> {
        if self.poisoned {
            return Err(PANIC_ERR);
        }
        match catch_unwind(AssertUnwindSafe(|| self.read_inner())) {
            Ok(r) => r,
            Err(_) => {
                self.poisoned = true;
                Err(PANIC_ERR)
            }
        }
    }
    fn name(&self) -> &str {
        &self.name
    }
}

/// Stereo sample-rate converter to 48 kHz (both channels share one phase).
struct StereoSrc {
    ratio: f64,
    l: Resampler,
    r: Resampler,
    pending: VecDeque<[f32; 2]>,
}

impl StereoSrc {
    fn new(rate: u32) -> Self {
        let ratio = f64::from(rate) / 48_000.0;
        let table = Arc::new(SincTable::for_ratio(ratio));
        Self {
            ratio,
            l: Resampler::new(table.clone()),
            r: Resampler::new(table),
            pending: VecDeque::new(),
        }
    }

    fn process(&mut self, input: &[[f32; 2]], out: &mut Vec<[f32; 2]>) {
        self.pending.extend(input.iter().copied());
        while self.pending.len() as f64 >= self.ratio.ceil() + 1.0 {
            let mut k = 0usize;
            let pending = &self.pending;
            let l = self.l.next_sample(self.ratio, &mut || {
                let v = pending.get(k).map_or(0.0, |f| f64::from(f[0]));
                k += 1;
                v
            });
            let mut k2 = 0usize;
            let r = self.r.next_sample(self.ratio, &mut || {
                let v = pending.get(k2).map_or(0.0, |f| f64::from(f[1]));
                k2 += 1;
                v
            });
            for _ in 0..k.min(self.pending.len()) {
                self.pending.pop_front();
            }
            out.push([l as f32, r as f32]);
        }
    }
}

/// A track decoded to 48 kHz stereo, addressed in 48 kHz track positions.
pub struct TrackReader {
    dec: Box<dyn PcmDecoder>,
    src: Option<StereoSrc>,
    rate: u32,
    /// 48 kHz position of the next frame returned by [`Self::next_block`].
    pos: u64,
    eof: bool,
}

impl TrackReader {
    pub fn new(dec: Box<dyn PcmDecoder>) -> Self {
        let rate = dec.rate();
        Self {
            src: (rate != 48_000).then(|| StereoSrc::new(rate)),
            dec,
            rate,
            pos: 0,
            eof: false,
        }
    }

    pub fn decoder_name(&self) -> &str {
        self.dec.name()
    }

    /// Track length in 48 kHz samples, if known: `floor(native · 48 000 / rate)`.
    pub fn len48(&self) -> Option<u64> {
        let n = self.dec.len_frames()?;
        u64::try_from(u128::from(n) * 48_000 / u128::from(self.rate.max(1))).ok()
    }

    /// Position of the next frame.
    pub fn pos(&self) -> u64 {
        self.pos
    }

    /// Continue from 48 kHz position `pos48`.
    pub fn seek(&mut self, pos48: u64) -> Result<()> {
        let native = if self.rate == 48_000 {
            pos48
        } else {
            let num = u128::from(pos48) * u128::from(self.rate);
            u64::try_from((num + 24_000) / 48_000).unwrap_or(u64::MAX)
        };
        self.dec.seek(native)?;
        if self.rate != 48_000 {
            self.src = Some(StereoSrc::new(self.rate));
        }
        self.pos = pos48;
        self.eof = false;
        Ok(())
    }

    /// The next block of 48 kHz stereo frames (empty at the end of the track).
    pub fn next_block(&mut self) -> Result<Vec<[f32; 2]>> {
        let mut out = Vec::new();
        while out.is_empty() && !self.eof {
            match self.dec.read()? {
                Some(native) => match self.src.as_mut() {
                    Some(s) => s.process(&native, &mut out),
                    None => out = native,
                },
                None => self.eof = true,
            }
        }
        self.pos = self.pos.saturating_add(out.len() as u64);
        Ok(out)
    }

    pub fn is_eof(&self) -> bool {
        self.eof
    }
}

/// `Read + Seek` over a shared file with its own offset (`pread`), so several decoders and
/// the uploader can read one file at once.
pub struct PreadSource {
    file: Arc<std::fs::File>,
    pos: u64,
    len: u64,
}

impl PreadSource {
    pub fn new(file: Arc<std::fs::File>) -> Self {
        let len = file.metadata().map(|m| m.len()).unwrap_or(0);
        Self { file, pos: 0, len }
    }
}

impl std::io::Read for PreadSource {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        use std::os::unix::fs::FileExt;
        let n = self.file.read_at(buf, self.pos)?;
        self.pos += n as u64;
        Ok(n)
    }
}

impl std::io::Seek for PreadSource {
    fn seek(&mut self, to: std::io::SeekFrom) -> std::io::Result<u64> {
        let target = match to {
            std::io::SeekFrom::Start(p) => Some(p),
            std::io::SeekFrom::End(d) => self.len.checked_add_signed(d),
            std::io::SeekFrom::Current(d) => self.pos.checked_add_signed(d),
        };
        let p = target.ok_or_else(|| std::io::Error::other("seek out of range"))?;
        self.pos = p;
        Ok(p)
    }
}

impl MediaSource for PreadSource {
    fn is_seekable(&self) -> bool {
        true
    }
    fn byte_len(&self) -> Option<u64> {
        Some(self.len)
    }
}

/// Opens the best decoder for a local file (D-FS1): symphonia when it handles the codec,
/// otherwise the platform `MediaCodec` (Android only).
pub fn open_track(file: &Arc<std::fs::File>, ext_hint: Option<&str>) -> Result<TrackReader> {
    match SymphoniaDecoder::open(Box::new(PreadSource::new(file.clone())), ext_hint) {
        Ok(d) => Ok(TrackReader::new(Box::new(d))),
        Err(sym_e) => {
            #[cfg(target_os = "android")]
            {
                use std::os::fd::AsRawFd;
                // A fresh open file description (own offset) for the platform extractor.
                let f = std::fs::File::open(format!("/proc/self/fd/{}", file.as_raw_fd()))
                    .or_else(|_| file.try_clone())
                    .map_err(|e| Error::Io(e.to_string()))?;
                match super::ndk_dec::NdkPcmDecoder::open(f) {
                    Ok(d) => Ok(TrackReader::new(Box::new(d))),
                    Err(e) => {
                        log::warn!("no decoder for this file: symphonia {sym_e}; platform {e}");
                        Err(e)
                    }
                }
            }
            #[cfg(not(target_os = "android"))]
            {
                Err(sym_e)
            }
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
pub(crate) mod tests {
    use super::*;
    use std::io::Cursor;

    /// A 16-bit PCM WAV with `channels` channels; sample value encodes (frame, channel).
    pub fn wav(
        rate: u32,
        channels: u16,
        frames: usize,
        f: impl Fn(usize, usize) -> i16,
    ) -> Vec<u8> {
        let mut data = Vec::with_capacity(frames * usize::from(channels) * 2);
        for i in 0..frames {
            for c in 0..usize::from(channels) {
                data.extend_from_slice(&f(i, c).to_le_bytes());
            }
        }
        let block_align = channels * 2;
        let mut v = Vec::new();
        v.extend_from_slice(b"RIFF");
        v.extend_from_slice(&((36 + data.len()) as u32).to_le_bytes());
        v.extend_from_slice(b"WAVEfmt ");
        v.extend_from_slice(&16u32.to_le_bytes());
        v.extend_from_slice(&1u16.to_le_bytes());
        v.extend_from_slice(&channels.to_le_bytes());
        v.extend_from_slice(&rate.to_le_bytes());
        v.extend_from_slice(&(rate * u32::from(block_align)).to_le_bytes());
        v.extend_from_slice(&block_align.to_le_bytes());
        v.extend_from_slice(&16u16.to_le_bytes());
        v.extend_from_slice(b"data");
        v.extend_from_slice(&(data.len() as u32).to_le_bytes());
        v.extend_from_slice(&data);
        v
    }

    fn reader(bytes: Vec<u8>) -> TrackReader {
        TrackReader::new(Box::new(
            SymphoniaDecoder::open(Box::new(Cursor::new(bytes)), Some("wav")).unwrap(),
        ))
    }

    fn drain(r: &mut TrackReader) -> Vec<[f32; 2]> {
        let mut all = Vec::new();
        loop {
            let b = r.next_block().unwrap();
            if b.is_empty() {
                break;
            }
            all.extend(b);
        }
        all
    }

    #[test]
    fn wav_48k_decodes_and_seeks_sample_exactly() {
        let bytes = wav(48_000, 2, 96_000, |i, c| {
            ((i % 30_000) as i16) * if c == 0 { 1 } else { -1 }
        });
        let mut r = reader(bytes.clone());
        assert_eq!(r.len48(), Some(96_000));
        let all = drain(&mut r);
        assert_eq!(all.len(), 96_000);
        assert_eq!(all[1234][0], 1234.0 / 32768.0);
        assert_eq!(all[1234][1], -1234.0 / 32768.0);
        // Seek is exact and matches the continuous decode.
        for target in [0u64, 1, 4095, 48_000 + 13, 95_999] {
            let mut s = reader(bytes.clone());
            s.seek(target).unwrap();
            let first = s.next_block().unwrap();
            assert_eq!(first[0], all[target as usize], "seek {target}");
            assert_eq!(s.pos(), target + first.len() as u64);
        }
    }

    #[test]
    fn surround_wav_folds_to_stereo_without_clipping() {
        // 5.1 (FL FR FC LFE BL BR as WAVE default order for 6 ch).
        let bytes = wav(48_000, 6, 4800, |_, c| {
            [10_000, 0, 10_000, 30_000, 10_000, 0][c]
        });
        let mut r = reader(bytes);
        let all = drain(&mut r);
        assert_eq!(all.len(), 4800);
        let [l, rr] = all[100];
        assert!(l > 0.3 && l <= 1.0, "left {l}");
        assert!(
            rr > 0.0 && rr < l,
            "right {rr}: only the centre leaks right"
        );
        // LFE (30 000) never reaches stereo: right = FC·(−3 dB)/norm only.
        let mono = reader(wav(48_000, 1, 480, |_, _| 16_384));
        let mut mono = mono;
        let m = drain(&mut mono);
        assert_eq!(m[10][0], m[10][1]);
        assert_eq!(m[10][0], 0.5);
    }

    #[test]
    fn resampled_44k1_seek_matches_continuous_playback() {
        let tone = |i: usize, _c: usize| {
            ((2.0 * std::f64::consts::PI * 441.0 * i as f64 / 44_100.0).sin() * 12_000.0) as i16
        };
        let bytes = wav(44_100, 2, 44_100 * 3, tone);
        let mut r = reader(bytes.clone());
        assert_eq!(r.len48(), Some(144_000));
        let all = drain(&mut r);
        assert!((143_900..=144_000).contains(&all.len()), "{}", all.len());
        let target = 48_000 + 777;
        let mut s = reader(bytes);
        s.seek(target).unwrap();
        let mut got = Vec::new();
        while got.len() < 2000 {
            got.extend(s.next_block().unwrap());
        }
        // After the resampler's warm-up the seeked stream matches the continuous one.
        let mut max_err = 0f32;
        for k in 200..2000 {
            max_err = max_err.max((got[k][0] - all[target as usize + k][0]).abs());
        }
        assert!(max_err < 0.01, "max error {max_err}");
    }

    #[test]
    fn garbage_is_rejected_without_panic() {
        assert!(SymphoniaDecoder::open(Box::new(Cursor::new(vec![0u8; 100])), None).is_err());
        let mut x = 7u32;
        let junk: Vec<u8> = (0..5000)
            .map(|_| {
                x = x.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
                (x >> 24) as u8
            })
            .collect();
        let _ = SymphoniaDecoder::open(Box::new(Cursor::new(junk)), Some("mp3"));
        let mut bad = wav(48_000, 2, 1000, |i, _| i as i16);
        bad.truncate(200);
        if let Ok(d) = SymphoniaDecoder::open(Box::new(Cursor::new(bad)), Some("wav")) {
            let mut r = TrackReader::new(Box::new(d));
            for _ in 0..10 {
                let _ = r.next_block();
            }
        }
    }
}
