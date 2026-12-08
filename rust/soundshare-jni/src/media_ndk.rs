//! Platform Dolby decoding for the file host (SPEC §12.1a, D24): E-AC-3, E-AC-3 JOC (Atmos),
//! AC-3 and AC-4 tracks in any container Android's `MediaExtractor` reads (MP4/M4A, MKV, raw),
//! decoded by the phone's own `MediaCodec` decoder through the NDK (`libmediandk`).
//!
//! Surround has two modes, chosen by the host's `atmos` flag:
//! - **5.1** (default): an Atmos (E-AC-3 JOC) track is decoded by the plain E-AC-3 decoder,
//!   which plays its backward-compatible 5.1 core mix and skips object rendering.
//! - **Atmos**: the JOC decoder renders the objects and heights into 5.1, and when the phone
//!   has no Dolby decoder, the open-source OpenJOC renderer does it instead (`openjoc_dec`,
//!   D24b). `debug.soundshare.force_openjoc=1` forces that path for testing.
//!
//! In either mode OpenJOC is the last resort for an E-AC-3 track no platform decoder starts.
//!
//! The decoder runs on its own thread (`ss51-dec`) and decodes ahead into a bounded channel, so
//! the host pump never waits on `MediaCodec`. Output is lossy and never bit-perfect (§12.2).
//! Atmos height content is rendered by the platform decoder: we ask for at most 6 output
//! channels, and any extra planes it still reports are folded by [`route_android_mask`].
//!
//! The layout and sample-format helpers are platform-independent and unit-tested on the build
//! host; the `MediaCodec` binding exists only on Android.

use soundshare_core::dsp::channels::{ChannelMap, PlaneRoute, Role};
use soundshare_core::error::{Error, Result};
use soundshare_core::source::{ExternalDecoder, MAX_EXTERNAL_CHANNELS};

/// Track MIME types this module decodes, in `MediaFormat` spelling.
pub const DOLBY_MIMES: [&str; 4] = ["audio/eac3-joc", "audio/eac3", "audio/ac3", "audio/ac4"];

/// Output channels requested from the decoder (`max-output-channel-count`): 5.1, so the
/// platform renders Atmos objects and heights into the bed itself.
pub const REQUESTED_CHANNELS: i32 = 6;

/// Decoders to try for a track MIME, best first. In Atmos mode an Atmos track uses the JOC
/// decoder (objects rendered) and falls back to the plain E-AC-3 decoder (its 5.1 core mix);
/// in 5.1 mode that order is reversed, so the core mix is played. Non-Dolby MIMEs → none.
pub fn decoder_mimes(track_mime: &str, atmos: bool) -> Vec<&'static str> {
    match track_mime {
        "audio/eac3-joc" if atmos => vec!["audio/eac3-joc", "audio/eac3"],
        "audio/eac3-joc" => vec!["audio/eac3", "audio/eac3-joc"],
        "audio/eac3" => vec!["audio/eac3"],
        "audio/ac3" => vec!["audio/ac3", "audio/eac3"],
        "audio/ac4" => vec!["audio/ac4"],
        _ => vec![],
    }
}

// Android `AudioFormat.CHANNEL_OUT_*` bits (`channel-mask`), in interleaving order.
const FRONT_LEFT: u32 = 0x4;
const FRONT_RIGHT: u32 = 0x8;
const FRONT_CENTER: u32 = 0x10;
const LOW_FREQUENCY: u32 = 0x20;
const BACK_LEFT: u32 = 0x40;
const BACK_RIGHT: u32 = 0x80;
const FRONT_LEFT_OF_CENTER: u32 = 0x100;
const FRONT_RIGHT_OF_CENTER: u32 = 0x200;
const SIDE_LEFT: u32 = 0x800;
const SIDE_RIGHT: u32 = 0x1000;
const TOP_CENTER: u32 = 0x2000;
const TOP_FRONT_LEFT: u32 = 0x4000;
const TOP_FRONT_CENTER: u32 = 0x8000;
const TOP_FRONT_RIGHT: u32 = 0x10000;
const TOP_BACK_LEFT: u32 = 0x20000;
const TOP_BACK_RIGHT: u32 = 0x80000;
const TOP_SIDE_LEFT: u32 = 0x100000;
const TOP_SIDE_RIGHT: u32 = 0x200000;
const BOTTOM_FRONT_LEFT: u32 = 0x400000;
const BOTTOM_FRONT_CENTER: u32 = 0x800000;
const BOTTOM_FRONT_RIGHT: u32 = 0x1000000;
const LOW_FREQUENCY_2: u32 = 0x2000000;
const FRONT_WIDE_LEFT: u32 = 0x4000000;
const FRONT_WIDE_RIGHT: u32 = 0x8000000;

const MINUS_3DB: f64 = std::f64::consts::FRAC_1_SQRT_2;

/// The Android default mask for a plane count when the decoder reports none.
fn default_mask(channels: usize) -> Option<u32> {
    match channels {
        1 => Some(FRONT_CENTER),
        2 => Some(FRONT_LEFT | FRONT_RIGHT),
        6 => Some(FRONT_LEFT | FRONT_RIGHT | FRONT_CENTER | LOW_FREQUENCY | BACK_LEFT | BACK_RIGHT),
        8 => Some(
            FRONT_LEFT
                | FRONT_RIGHT
                | FRONT_CENTER
                | LOW_FREQUENCY
                | BACK_LEFT
                | BACK_RIGHT
                | SIDE_LEFT
                | SIDE_RIGHT,
        ),
        _ => None,
    }
}

/// Builds the wire routing for a decoder output of `channels` planes with Android channel
/// mask `mask` (0 = not reported: the Android default for the count). Planes are interleaved in
/// ascending mask-bit order. Rules (mirroring core's `ChannelMap::from_channels`):
/// - FL FR FC LFE map directly; mono maps to FC.
/// - Side and back pairs map to SL/SR; when both exist (7.1) the back pair folds in at -3 dB.
/// - Heights, wides, bottoms and centre-fronts fold into the nearest bed speaker at -3 dB;
///   LFE2 folds into LFE at -3 dB. Back/top-back centre (no single bed speaker) is dropped.
pub fn route_android_mask(mask: u32, channels: usize) -> Result<ChannelMap> {
    let mask = if mask == 0 {
        default_mask(channels).ok_or(Error::Unsupported("unknown channel layout"))?
    } else {
        mask
    };
    if mask.count_ones() as usize != channels {
        return Err(Error::Unsupported(
            "channel mask does not match channel count",
        ));
    }
    if channels == 1 {
        return ChannelMap::from_routes(
            vec![PlaneRoute {
                dest: Some(Role::FC),
                gain: 1.0,
            }],
            MAX_EXTERNAL_CHANNELS,
        );
    }
    let has_side = mask & (SIDE_LEFT | SIDE_RIGHT) != 0;
    let has_back = mask & (BACK_LEFT | BACK_RIGHT) != 0;
    let back_gain = if has_side && has_back { MINUS_3DB } else { 1.0 };
    let mut routes = Vec::with_capacity(channels);
    for bit in 0..32 {
        let flag = 1u32 << bit;
        if mask & flag == 0 {
            continue;
        }
        let (dest, gain) = match flag {
            FRONT_LEFT => (Some(Role::FL), 1.0),
            FRONT_RIGHT => (Some(Role::FR), 1.0),
            FRONT_CENTER => (Some(Role::FC), 1.0),
            LOW_FREQUENCY => (Some(Role::LFE), 1.0),
            SIDE_LEFT => (Some(Role::SL), 1.0),
            SIDE_RIGHT => (Some(Role::SR), 1.0),
            BACK_LEFT => (Some(Role::SL), back_gain),
            BACK_RIGHT => (Some(Role::SR), back_gain),
            FRONT_LEFT_OF_CENTER | TOP_FRONT_LEFT | FRONT_WIDE_LEFT | BOTTOM_FRONT_LEFT => {
                (Some(Role::FL), MINUS_3DB)
            }
            FRONT_RIGHT_OF_CENTER | TOP_FRONT_RIGHT | FRONT_WIDE_RIGHT | BOTTOM_FRONT_RIGHT => {
                (Some(Role::FR), MINUS_3DB)
            }
            TOP_CENTER | TOP_FRONT_CENTER | BOTTOM_FRONT_CENTER => (Some(Role::FC), MINUS_3DB),
            TOP_BACK_LEFT | TOP_SIDE_LEFT => (Some(Role::SL), MINUS_3DB),
            TOP_BACK_RIGHT | TOP_SIDE_RIGHT => (Some(Role::SR), MINUS_3DB),
            LOW_FREQUENCY_2 => (Some(Role::LFE), MINUS_3DB),
            _ => (None, 0.0),
        };
        routes.push(PlaneRoute { dest, gain });
    }
    ChannelMap::from_routes(routes, MAX_EXTERNAL_CHANNELS)
}

/// Android `AudioFormat.ENCODING_*` values for `pcm-encoding`.
pub mod encoding {
    pub const PCM_16BIT: i32 = 2;
    pub const PCM_8BIT: i32 = 3;
    pub const PCM_FLOAT: i32 = 4;
    pub const PCM_24BIT_PACKED: i32 = 21;
    pub const PCM_32BIT: i32 = 22;
}

/// Converts one decoder output buffer (little-endian, `pcm-encoding` `enc`) to `f32`. A
/// trailing partial sample is ignored. Unknown encodings → `Unsupported`.
pub fn pcm_to_f32(bytes: &[u8], enc: i32) -> Result<Vec<f32>> {
    Ok(match enc {
        encoding::PCM_16BIT => bytes
            .chunks_exact(2)
            .map(|b| f32::from(i16::from_le_bytes([b[0], b[1]])) / 32_768.0)
            .collect(),
        encoding::PCM_8BIT => bytes
            .iter()
            .map(|&b| (f32::from(b) - 128.0) / 128.0)
            .collect(),
        encoding::PCM_FLOAT => bytes
            .chunks_exact(4)
            .map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]]))
            .collect(),
        encoding::PCM_24BIT_PACKED => bytes
            .chunks_exact(3)
            .map(|b| (i32::from_le_bytes([0, b[0], b[1], b[2]]) >> 8) as f32 / 8_388_608.0)
            .collect(),
        encoding::PCM_32BIT => bytes
            .chunks_exact(4)
            .map(|b| i32::from_le_bytes([b[0], b[1], b[2], b[3]]) as f32 / 2_147_483_648.0)
            .collect(),
        _ => return Err(Error::Unsupported("decoder PCM encoding")),
    })
}

/// Opens a decoder for the first Dolby track of `file` (SPEC §12.1a): the platform decoder, or
/// OpenJOC for an E-AC-3 track the phone can't decode. `atmos` picks Atmos object rendering
/// over the 5.1 core mix for Atmos tracks (see the module docs). Off Android, or when the file
/// has no Dolby track or nothing can decode it, → `Unsupported`.
pub fn open_platform_decoder(
    file: std::fs::File,
    atmos: bool,
) -> Result<Box<dyn ExternalDecoder>> {
    #[cfg(target_os = "android")]
    {
        android::NdkDecoder::open(file, atmos).map(|d| Box::new(d) as Box<dyn ExternalDecoder>)
    }
    #[cfg(not(target_os = "android"))]
    {
        let _ = (file, atmos);
        Err(Error::Unsupported("no platform decoder on this OS"))
    }
}

#[cfg(target_os = "android")]
mod android {
    //! `libmediandk` binding (API 21+, all used symbols exist at minSdk 31; hand-declared like
    //! `sys.rs`). Every pointer is owned by one RAII wrapper and used only on the decoder
    //! thread.

    use std::ffi::{c_char, c_long, CStr, CString};
    use std::os::fd::AsRawFd;
    use std::panic::{catch_unwind, AssertUnwindSafe};
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::sync::mpsc::{sync_channel, Receiver, RecvTimeoutError, SyncSender};
    use std::sync::Arc;
    use std::time::Duration;

    use super::{decoder_mimes, pcm_to_f32, route_android_mask, DOLBY_MIMES, REQUESTED_CHANNELS};
    use soundshare_core::dsp::channels::ChannelMap;
    use soundshare_core::error::{Error, Result};
    use soundshare_core::source::{ExternalDecoder, MAX_EXTERNAL_CHANNELS};

    #[repr(C)]
    struct AMediaExtractor {
        _p: [u8; 0],
    }
    #[repr(C)]
    struct AMediaFormat {
        _p: [u8; 0],
    }
    #[repr(C)]
    struct AMediaCodec {
        _p: [u8; 0],
    }
    #[repr(C)]
    #[derive(Default)]
    struct AMediaCodecBufferInfo {
        offset: i32,
        size: i32,
        presentation_time_us: i64,
        flags: u32,
    }

    const AMEDIA_OK: i32 = 0;
    const SAMPLE_FLAG_ENCRYPTED: u32 = 2;
    const BUFFER_FLAG_END_OF_STREAM: u32 = 4;
    const INFO_TRY_AGAIN_LATER: isize = -1;
    const INFO_OUTPUT_FORMAT_CHANGED: isize = -2;

    #[link(name = "mediandk")]
    extern "C" {
        fn AMediaExtractor_new() -> *mut AMediaExtractor;
        fn AMediaExtractor_delete(ex: *mut AMediaExtractor) -> i32;
        fn AMediaExtractor_setDataSourceFd(
            ex: *mut AMediaExtractor,
            fd: i32,
            offset: i64,
            length: i64,
        ) -> i32;
        fn AMediaExtractor_getTrackCount(ex: *mut AMediaExtractor) -> usize;
        fn AMediaExtractor_getTrackFormat(
            ex: *mut AMediaExtractor,
            idx: usize,
        ) -> *mut AMediaFormat;
        fn AMediaExtractor_selectTrack(ex: *mut AMediaExtractor, idx: usize) -> i32;
        fn AMediaExtractor_readSampleData(
            ex: *mut AMediaExtractor,
            buffer: *mut u8,
            capacity: usize,
        ) -> isize;
        fn AMediaExtractor_getSampleFlags(ex: *mut AMediaExtractor) -> u32;
        fn AMediaExtractor_getSampleTime(ex: *mut AMediaExtractor) -> i64;
        fn AMediaExtractor_advance(ex: *mut AMediaExtractor) -> bool;

        fn AMediaFormat_delete(f: *mut AMediaFormat) -> i32;
        fn AMediaFormat_getInt32(f: *mut AMediaFormat, name: *const c_char, out: *mut i32) -> bool;
        fn AMediaFormat_getInt64(f: *mut AMediaFormat, name: *const c_char, out: *mut i64) -> bool;
        fn AMediaFormat_getString(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut *const c_char,
        ) -> bool;
        fn AMediaFormat_setInt32(f: *mut AMediaFormat, name: *const c_char, value: i32);
        fn AMediaFormat_setString(f: *mut AMediaFormat, name: *const c_char, value: *const c_char);

        fn AMediaCodec_createDecoderByType(mime: *const c_char) -> *mut AMediaCodec;
        fn AMediaCodec_configure(
            c: *mut AMediaCodec,
            format: *const AMediaFormat,
            surface: *mut std::ffi::c_void,
            crypto: *mut std::ffi::c_void,
            flags: u32,
        ) -> i32;
        fn AMediaCodec_start(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_stop(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_delete(c: *mut AMediaCodec) -> i32;
        fn AMediaCodec_getName(c: *mut AMediaCodec, out: *mut *mut c_char) -> i32;
        fn AMediaCodec_releaseName(c: *mut AMediaCodec, name: *mut c_char);
        fn AMediaCodec_dequeueInputBuffer(c: *mut AMediaCodec, timeout_us: i64) -> isize;
        fn AMediaCodec_getInputBuffer(c: *mut AMediaCodec, idx: usize, size: *mut usize)
            -> *mut u8;
        fn AMediaCodec_queueInputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            offset: c_long,
            size: usize,
            time_us: u64,
            flags: u32,
        ) -> i32;
        fn AMediaCodec_dequeueOutputBuffer(
            c: *mut AMediaCodec,
            info: *mut AMediaCodecBufferInfo,
            timeout_us: i64,
        ) -> isize;
        fn AMediaCodec_getOutputBuffer(
            c: *mut AMediaCodec,
            idx: usize,
            size: *mut usize,
        ) -> *mut u8;
        fn AMediaCodec_releaseOutputBuffer(c: *mut AMediaCodec, idx: usize, render: bool) -> i32;
        fn AMediaCodec_getOutputFormat(c: *mut AMediaCodec) -> *mut AMediaFormat;
    }

    extern "C" {
        /// bionic libc; `value` must hold `PROP_VALUE_MAX` (92) bytes.
        fn __system_property_get(name: *const c_char, value: *mut c_char) -> i32;
    }

    /// Debug switch for testing the open-source path on a phone that has a Dolby decoder:
    /// `adb shell setprop debug.soundshare.force_openjoc 1` (any app may read `debug.*`).
    fn force_openjoc() -> bool {
        let mut v = [0 as c_char; 92];
        // SAFETY: NUL-terminated name; `v` is PROP_VALUE_MAX bytes and NUL-filled.
        let n = unsafe {
            __system_property_get(key(b"debug.soundshare.force_openjoc\0"), v.as_mut_ptr())
        };
        n > 0 && v[0] == b'1' as c_char
    }

    /// Static NUL-terminated `MediaFormat` keys.
    fn key(k: &'static [u8]) -> *const c_char {
        debug_assert_eq!(k.last(), Some(&0));
        k.as_ptr().cast()
    }
    const KEY_MIME: &[u8] = b"mime\0";
    const KEY_DURATION: &[u8] = b"durationUs\0";
    const KEY_SAMPLE_RATE: &[u8] = b"sample-rate\0";
    const KEY_CHANNEL_COUNT: &[u8] = b"channel-count\0";
    const KEY_CHANNEL_MASK: &[u8] = b"channel-mask\0";
    const KEY_PCM_ENCODING: &[u8] = b"pcm-encoding\0";
    const KEY_MAX_OUTPUT_CHANNELS: &[u8] = b"max-output-channel-count\0";

    struct Extractor(*mut AMediaExtractor);
    impl Drop for Extractor {
        fn drop(&mut self) {
            // SAFETY: created by AMediaExtractor_new, deleted exactly once.
            unsafe { AMediaExtractor_delete(self.0) };
        }
    }

    struct Format(*mut AMediaFormat);
    impl Drop for Format {
        fn drop(&mut self) {
            // SAFETY: returned owned by getTrackFormat/getOutputFormat, deleted exactly once.
            unsafe { AMediaFormat_delete(self.0) };
        }
    }
    impl Format {
        fn int(&self, k: &'static [u8]) -> Option<i32> {
            let mut v = 0i32;
            // SAFETY: valid format, NUL-terminated key, out-pointer to a live i32.
            unsafe { AMediaFormat_getInt32(self.0, key(k), &mut v) }.then_some(v)
        }
        fn int64(&self, k: &'static [u8]) -> Option<i64> {
            let mut v = 0i64;
            // SAFETY: valid format and NUL-terminated key; `v` is a live out-param.
            unsafe { AMediaFormat_getInt64(self.0, key(k), &mut v) }.then_some(v)
        }
        fn string(&self, k: &'static [u8]) -> Option<String> {
            let mut p: *const c_char = std::ptr::null();
            // SAFETY: as above; the returned string is owned by the format and copied at once.
            if !unsafe { AMediaFormat_getString(self.0, key(k), &mut p) } || p.is_null() {
                return None;
            }
            // SAFETY: non-null NUL-terminated string valid while the format lives.
            Some(unsafe { CStr::from_ptr(p) }.to_string_lossy().into_owned())
        }
    }

    struct Codec(*mut AMediaCodec);
    impl Drop for Codec {
        fn drop(&mut self) {
            // SAFETY: created by createDecoderByType; stop is harmless when not started.
            unsafe {
                AMediaCodec_stop(self.0);
                AMediaCodec_delete(self.0);
            }
        }
    }
    impl Codec {
        fn name(&self) -> String {
            let mut p: *mut c_char = std::ptr::null_mut();
            // SAFETY: valid codec; the name is released with releaseName right after copying.
            unsafe {
                if AMediaCodec_getName(self.0, &mut p) != AMEDIA_OK || p.is_null() {
                    return "platform decoder".to_owned();
                }
                let n = CStr::from_ptr(p).to_string_lossy().into_owned();
                AMediaCodec_releaseName(self.0, p);
                n
            }
        }
    }

    /// The decoded format, known after the decoder's first output-format change.
    #[derive(Clone, PartialEq)]
    struct OutFormat {
        rate: u32,
        channels: usize,
        mask: u32,
        encoding: i32,
    }

    impl OutFormat {
        fn read(f: &Format) -> Result<Self> {
            let rate = f
                .int(KEY_SAMPLE_RATE)
                .and_then(|r| u32::try_from(r).ok())
                .ok_or(Error::Unsupported("decoder sample rate"))?;
            let channels = f
                .int(KEY_CHANNEL_COUNT)
                .and_then(|c| usize::try_from(c).ok())
                .filter(|&c| (1..=MAX_EXTERNAL_CHANNELS).contains(&c))
                .ok_or(Error::Unsupported("decoder channel count"))?;
            Ok(Self {
                rate,
                channels,
                mask: f.int(KEY_CHANNEL_MASK).map_or(0, |m| m as u32),
                encoding: f
                    .int(KEY_PCM_ENCODING)
                    .unwrap_or(super::encoding::PCM_16BIT),
            })
        }
    }

    enum Msg {
        Block(Vec<f32>),
        End,
        Fail(Error),
    }

    struct Ready {
        rate: u32,
        map: ChannelMap,
        name: String,
        /// Track length from the container (`durationUs`), if declared.
        duration_us: Option<u64>,
    }

    /// The platform decoder seen by `FileSource` (SPEC §12.1a).
    pub struct NdkDecoder {
        rx: Receiver<Msg>,
        stop: Arc<AtomicBool>,
        rate: u32,
        map: ChannelMap,
        name: String,
        done: bool,
        duration_us: Option<u64>,
    }

    /// Blocks decoded ahead: about 0.5 s of E-AC-3 (1536 frames per block).
    const AHEAD_BLOCKS: usize = 16;
    /// How long `open` waits for the first decoded block.
    const OPEN_TIMEOUT: Duration = Duration::from_secs(5);
    /// How long the pump waits for a block before declaring the decoder stalled.
    const BLOCK_TIMEOUT: Duration = Duration::from_millis(500);
    /// `MediaCodec` dequeue timeout on the decoder thread.
    const DEQUEUE_US: i64 = 10_000;

    impl NdkDecoder {
        pub fn open(file: std::fs::File, atmos: bool) -> Result<Self> {
            let (ready_tx, ready_rx) = sync_channel::<Result<Ready>>(1);
            let (tx, rx) = sync_channel::<Msg>(AHEAD_BLOCKS);
            let stop = Arc::new(AtomicBool::new(false));
            let stop_t = stop.clone();
            std::thread::Builder::new()
                .name("ss51-dec".into())
                .spawn(move || {
                    let ready_err = ready_tx.clone();
                    let r = catch_unwind(AssertUnwindSafe(|| {
                        decode_thread(&file, atmos, &ready_tx, &tx, &stop_t)
                    }));
                    let err = match r {
                        Ok(Ok(())) => return,
                        Ok(Err(e)) => e,
                        Err(_) => Error::Decode("platform decoder panicked"),
                    };
                    // Before `Ready` this fails `open`; after it, the pump sees the error.
                    if ready_err.try_send(Err(err.clone())).is_err() {
                        let _ = tx.send(Msg::Fail(err));
                    }
                })
                .map_err(|_| Error::Internal("decoder thread spawn"))?;
            match ready_rx.recv_timeout(OPEN_TIMEOUT) {
                Ok(Ok(r)) => Ok(Self {
                    rx,
                    stop,
                    rate: r.rate,
                    map: r.map,
                    name: r.name,
                    done: false,
                    duration_us: r.duration_us,
                }),
                Ok(Err(e)) => Err(e),
                Err(_) => {
                    stop.store(true, Ordering::Release);
                    Err(Error::Decode("platform decoder did not start"))
                }
            }
        }
    }

    impl Drop for NdkDecoder {
        fn drop(&mut self) {
            // The thread also exits when its next send finds `rx` gone.
            self.stop.store(true, Ordering::Release);
        }
    }

    impl ExternalDecoder for NdkDecoder {
        fn sample_rate(&self) -> u32 {
            self.rate
        }
        fn channel_map(&self) -> &ChannelMap {
            &self.map
        }
        fn next_interleaved(&mut self) -> Result<Option<Vec<f32>>> {
            if self.done {
                return Ok(None);
            }
            match self.rx.recv_timeout(BLOCK_TIMEOUT) {
                Ok(Msg::Block(b)) => Ok(Some(b)),
                Ok(Msg::End) | Err(RecvTimeoutError::Disconnected) => {
                    self.done = true;
                    Ok(None)
                }
                Ok(Msg::Fail(e)) => {
                    self.done = true;
                    Err(e)
                }
                Err(RecvTimeoutError::Timeout) => Err(Error::Decode("platform decoder stalled")),
            }
        }
        fn name(&self) -> &str {
            &self.name
        }
        fn total_frames(&self) -> Option<u64> {
            self.duration_us
                .map(|us| (u128::from(us) * u128::from(self.rate) / 1_000_000) as u64)
                .filter(|&f| f > 0)
        }
    }

    /// Picks the first Dolby track: (index, its format, its MIME).
    fn find_track(ex: &Extractor) -> Result<(usize, Format, String)> {
        // SAFETY: valid extractor with a data source.
        let n = unsafe { AMediaExtractor_getTrackCount(ex.0) };
        for i in 0..n {
            // SAFETY: i < track count; the returned format is owned by us.
            let p = unsafe { AMediaExtractor_getTrackFormat(ex.0, i) };
            if p.is_null() {
                continue;
            }
            let f = Format(p);
            if let Some(m) = f.string(KEY_MIME) {
                if DOLBY_MIMES.contains(&m.as_str()) {
                    return Ok((i, f, m));
                }
            }
        }
        Err(Error::Unsupported("no Dolby audio track"))
    }

    /// Creates and starts the best available decoder for `track_mime`.
    fn start_codec(
        track: &Format,
        track_mime: &str,
        atmos: bool,
    ) -> Result<(Codec, &'static str)> {
        for mime in decoder_mimes(track_mime, atmos) {
            let Ok(cm) = CString::new(mime) else { continue };
            // SAFETY: NUL-terminated MIME; a null return means no decoder for it.
            let p = unsafe { AMediaCodec_createDecoderByType(cm.as_ptr()) };
            if p.is_null() {
                continue;
            }
            let codec = Codec(p);
            // SAFETY: valid format and NUL-terminated keys/values; the format is ours.
            unsafe {
                AMediaFormat_setString(track.0, key(KEY_MIME), cm.as_ptr());
                AMediaFormat_setInt32(track.0, key(KEY_MAX_OUTPUT_CHANNELS), REQUESTED_CHANNELS);
                AMediaFormat_setInt32(track.0, key(KEY_PCM_ENCODING), super::encoding::PCM_FLOAT);
            }
            // SAFETY: valid codec and format; no surface, no crypto (DRM is refused).
            let ok = unsafe {
                AMediaCodec_configure(
                    codec.0,
                    track.0,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    0,
                ) == AMEDIA_OK
                    && AMediaCodec_start(codec.0) == AMEDIA_OK
            };
            if ok {
                return Ok((codec, mime));
            }
            log::warn!("platform decoder for {mime} failed to start");
        }
        Err(Error::Unsupported(
            "this phone has no decoder for this Dolby format",
        ))
    }

    fn decode_thread(
        file: &std::fs::File,
        atmos: bool,
        ready: &SyncSender<Result<Ready>>,
        tx: &SyncSender<Msg>,
        stop: &AtomicBool,
    ) -> Result<()> {
        let len = file
            .metadata()
            .map_err(|e| Error::Io(e.to_string()))
            .and_then(|m| i64::try_from(m.len()).map_err(|_| Error::Unsupported("file size")))?;
        // SAFETY: plain constructor; null means out of memory.
        let p = unsafe { AMediaExtractor_new() };
        if p.is_null() {
            return Err(Error::Internal("AMediaExtractor_new"));
        }
        let ex = Extractor(p);
        // SAFETY: the fd stays open for the extractor's lifetime (`file` outlives `ex`).
        if unsafe { AMediaExtractor_setDataSourceFd(ex.0, file.as_raw_fd(), 0, len) } != AMEDIA_OK {
            return Err(Error::Unsupported("container"));
        }
        let (idx, track, track_mime) = find_track(&ex)?;
        let duration_us = track
            .int64(KEY_DURATION)
            .and_then(|d| u64::try_from(d).ok())
            .filter(|&d| d > 0);
        // SAFETY: idx is a valid track index.
        if unsafe { AMediaExtractor_selectTrack(ex.0, idx) } != AMEDIA_OK {
            return Err(Error::Unsupported("track"));
        }
        let openjoc_ok = matches!(track_mime.as_str(), "audio/eac3-joc" | "audio/eac3");
        let started = if atmos && openjoc_ok && force_openjoc() {
            log::warn!("debug.soundshare.force_openjoc=1: skipping the platform decoder");
            Err(Error::Unsupported("platform decoder skipped"))
        } else {
            start_codec(&track, &track_mime, atmos)
        };
        let (codec, mime) = match started {
            Ok(c) => c,
            // Option 2 (D24b): no platform decoder for this track → OpenJOC (Atmos/JOC only).
            // Also the last resort in 5.1 mode: rendering beats refusing the file.
            Err(e) if openjoc_ok => {
                log::info!("no platform decoder for {track_mime} ({e}); trying OpenJOC");
                return openjoc_thread(&ex, ready, tx, stop, duration_us);
            }
            Err(e) => return Err(e),
        };
        let name = codec.name();
        let mode = if atmos { "Atmos" } else { "5.1" };
        log::info!("platform decoder {name} ({mime}) for a {track_mime} track, {mode} mode");

        let mut fmt: Option<OutFormat> = None;
        let mut ready_sent = false;
        let mut input_done = false;
        let mut info = AMediaCodecBufferInfo::default();
        while !stop.load(Ordering::Acquire) {
            if !input_done {
                feed_input(&ex, &codec, &mut input_done)?;
            }
            // SAFETY: valid started codec; `info` is a live out-struct.
            let r = unsafe {
                AMediaCodec_dequeueOutputBuffer(
                    codec.0,
                    &mut info,
                    if input_done { DEQUEUE_US } else { 0 },
                )
            };
            if r == INFO_TRY_AGAIN_LATER {
                if !input_done {
                    std::thread::sleep(Duration::from_millis(1));
                }
                continue;
            }
            if r == INFO_OUTPUT_FORMAT_CHANGED || (r >= 0 && fmt.is_none()) {
                // SAFETY: valid codec; the returned format is owned by us.
                let p = unsafe { AMediaCodec_getOutputFormat(codec.0) };
                if p.is_null() {
                    return Err(Error::Decode("decoder output format"));
                }
                let f = OutFormat::read(&Format(p))?;
                if ready_sent && fmt.as_ref() != Some(&f) {
                    return Err(Error::Unsupported(
                        "decoder output format changed mid-stream",
                    ));
                }
                fmt = Some(f);
                if r < 0 {
                    continue;
                }
            }
            if r < 0 {
                continue; // INFO_OUTPUT_BUFFERS_CHANGED and other info codes
            }
            let Some(f) = fmt.clone() else { continue };
            let oidx = r as usize;
            let mut cap = 0usize;
            // SAFETY: oidx was just dequeued; the buffer stays valid until released below.
            let base = unsafe { AMediaCodec_getOutputBuffer(codec.0, oidx, &mut cap) };
            let off = usize::try_from(info.offset).unwrap_or(0);
            let size = usize::try_from(info.size).unwrap_or(0);
            let pcm = if base.is_null() || off.saturating_add(size) > cap || size == 0 {
                Vec::new()
            } else {
                // SAFETY: [off, off + size) lies inside the `cap`-byte output buffer.
                let bytes = unsafe { std::slice::from_raw_parts(base.add(off), size) };
                pcm_to_f32(bytes, f.encoding)?
            };
            // SAFETY: releases the buffer dequeued above; no rendering.
            unsafe { AMediaCodec_releaseOutputBuffer(codec.0, oidx, false) };
            let eos = info.flags & BUFFER_FLAG_END_OF_STREAM != 0;
            if !pcm.is_empty() {
                if !ready_sent {
                    let map = route_android_mask(f.mask, f.channels)?;
                    log::info!(
                        "platform decoder output: {} Hz, {} ch, mask 0x{:x}, encoding {}",
                        f.rate,
                        f.channels,
                        f.mask,
                        f.encoding
                    );
                    if ready
                        .send(Ok(Ready {
                            rate: f.rate,
                            map,
                            name: name.clone(),
                            duration_us,
                        }))
                        .is_err()
                    {
                        return Ok(()); // open timed out and gave up
                    }
                    ready_sent = true;
                }
                if tx.send(Msg::Block(pcm)).is_err() {
                    return Ok(()); // the source was dropped
                }
            }
            if eos {
                if !ready_sent {
                    return Err(Error::Decode("no audio decoded"));
                }
                let _ = tx.send(Msg::End);
                return Ok(());
            }
        }
        Ok(())
    }

    /// The extractor's samples as one raw E-AC-3 byte stream, for OpenJOC.
    struct ExtractorRead<'a> {
        ex: &'a Extractor,
        buf: Vec<u8>,
        pos: usize,
        len: usize,
        done: bool,
    }

    /// Largest compressed sample accepted (an E-AC-3 access unit is at most 8 × 4096 bytes).
    const MAX_SAMPLE_BYTES: usize = 64 * 1024;

    impl std::io::Read for ExtractorRead<'_> {
        fn read(&mut self, out: &mut [u8]) -> std::io::Result<usize> {
            while self.pos == self.len {
                if self.done {
                    return Ok(0);
                }
                // SAFETY: `buf` is a live MAX_SAMPLE_BYTES buffer owned by us.
                let n = unsafe {
                    AMediaExtractor_readSampleData(self.ex.0, self.buf.as_mut_ptr(), self.buf.len())
                };
                if n < 0 {
                    self.done = true;
                    return Ok(0);
                }
                // SAFETY: valid extractor positioned on the sample just read.
                let flags = unsafe { AMediaExtractor_getSampleFlags(self.ex.0) };
                if flags & SAMPLE_FLAG_ENCRYPTED != 0 {
                    return Err(std::io::Error::other("DRM-protected track"));
                }
                self.pos = 0;
                self.len = (n as usize).min(self.buf.len());
                // SAFETY: valid extractor.
                if !unsafe { AMediaExtractor_advance(self.ex.0) } {
                    self.done = true;
                }
            }
            let k = out.len().min(self.len - self.pos);
            out[..k].copy_from_slice(&self.buf[self.pos..self.pos + k]);
            self.pos += k;
            Ok(k)
        }
    }

    /// Decodes the selected track with OpenJOC on this (decoder) thread.
    fn openjoc_thread(
        ex: &Extractor,
        ready: &SyncSender<Result<Ready>>,
        tx: &SyncSender<Msg>,
        stop: &AtomicBool,
        duration_us: Option<u64>,
    ) -> Result<()> {
        let reader = ExtractorRead {
            ex,
            buf: vec![0u8; MAX_SAMPLE_BYTES],
            pos: 0,
            len: 0,
            done: false,
        };
        let mut dec = crate::openjoc_dec::OpenJocDecoder::open(reader)?;
        log::info!(
            "OpenJOC output: {} Hz, {} ch",
            dec.rate(),
            dec.map().source_channels
        );
        if ready
            .send(Ok(Ready {
                rate: dec.rate(),
                map: dec.map().clone(),
                name: crate::openjoc_dec::NAME.to_owned(),
                duration_us,
            }))
            .is_err()
        {
            return Ok(());
        }
        while !stop.load(Ordering::Acquire) {
            match dec.next_block()? {
                Some(b) => {
                    if tx.send(Msg::Block(b)).is_err() {
                        return Ok(());
                    }
                }
                None => {
                    let _ = tx.send(Msg::End);
                    return Ok(());
                }
            }
        }
        Ok(())
    }

    /// Queues every input buffer the codec has free (non-blocking).
    fn feed_input(ex: &Extractor, codec: &Codec, input_done: &mut bool) -> Result<()> {
        loop {
            // SAFETY: valid started codec; timeout 0 never blocks.
            let i = unsafe { AMediaCodec_dequeueInputBuffer(codec.0, 0) };
            if i < 0 {
                return Ok(());
            }
            let iidx = i as usize;
            let mut cap = 0usize;
            // SAFETY: iidx was just dequeued.
            let buf = unsafe { AMediaCodec_getInputBuffer(codec.0, iidx, &mut cap) };
            if buf.is_null() {
                return Err(Error::Decode("decoder input buffer"));
            }
            // SAFETY: `buf` is a `cap`-byte buffer owned by the codec until queued.
            let n = unsafe { AMediaExtractor_readSampleData(ex.0, buf, cap) };
            if n < 0 {
                // SAFETY: queues an empty end-of-stream buffer at iidx.
                unsafe {
                    AMediaCodec_queueInputBuffer(codec.0, iidx, 0, 0, 0, BUFFER_FLAG_END_OF_STREAM)
                };
                *input_done = true;
                return Ok(());
            }
            // SAFETY: valid extractor positioned on the sample just read.
            let flags = unsafe { AMediaExtractor_getSampleFlags(ex.0) };
            if flags & SAMPLE_FLAG_ENCRYPTED != 0 {
                // SAFETY: return the buffer before failing.
                unsafe { AMediaCodec_queueInputBuffer(codec.0, iidx, 0, 0, 0, 0) };
                return Err(Error::Unsupported("DRM-protected track"));
            }
            // SAFETY: as above.
            let t = unsafe { AMediaExtractor_getSampleTime(ex.0) }.max(0) as u64;
            // SAFETY: queues the n bytes just written into buffer iidx.
            unsafe { AMediaCodec_queueInputBuffer(codec.0, iidx, 0, n as usize, t, 0) };
            // SAFETY: valid extractor.
            unsafe { AMediaExtractor_advance(ex.0) };
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    fn dests(m: &ChannelMap) -> Vec<(Option<Role>, f64)> {
        m.routes.iter().map(|r| (r.dest, r.gain)).collect()
    }

    #[test]
    fn android_51_mask_is_wire_order() {
        let m = route_android_mask(0xFC, 6).unwrap();
        assert_eq!(
            dests(&m),
            vec![
                (Some(Role::FL), 1.0),
                (Some(Role::FR), 1.0),
                (Some(Role::FC), 1.0),
                (Some(Role::LFE), 1.0),
                (Some(Role::SL), 1.0),
                (Some(Role::SR), 1.0),
            ]
        );
        assert!(m.integer_exact);
        // No mask reported: the Android default for 6 planes is the same layout.
        assert_eq!(route_android_mask(0, 6).unwrap(), m);
    }

    #[test]
    fn android_71_folds_back_pair_into_sides() {
        let m = route_android_mask(0, 8).unwrap();
        let h = MINUS_3DB;
        assert_eq!(
            dests(&m),
            vec![
                (Some(Role::FL), 1.0),
                (Some(Role::FR), 1.0),
                (Some(Role::FC), 1.0),
                (Some(Role::LFE), 1.0),
                (Some(Role::SL), h),
                (Some(Role::SR), h),
                (Some(Role::SL), 1.0),
                (Some(Role::SR), 1.0),
            ]
        );
    }

    #[test]
    fn android_514_heights_fold_into_the_bed() {
        // 5.1.4: FL FR FC LFE BL BR TFL TFR TBL TBR.
        let mask = 0xFC | TOP_FRONT_LEFT | TOP_FRONT_RIGHT | TOP_BACK_LEFT | TOP_BACK_RIGHT;
        let m = route_android_mask(mask, 10).unwrap();
        let d = dests(&m);
        assert_eq!(d[4], (Some(Role::SL), 1.0)); // back pair alone: full gain
        assert_eq!(d[6], (Some(Role::FL), MINUS_3DB));
        assert_eq!(d[7], (Some(Role::FR), MINUS_3DB));
        assert_eq!(d[8], (Some(Role::SL), MINUS_3DB));
        assert_eq!(d[9], (Some(Role::SR), MINUS_3DB));
    }

    #[test]
    fn mono_stereo_and_mismatches() {
        assert_eq!(
            dests(&route_android_mask(0, 1).unwrap()),
            vec![(Some(Role::FC), 1.0)]
        );
        // A mono stream reported as FRONT_LEFT still plays on FC.
        assert_eq!(
            dests(&route_android_mask(FRONT_LEFT, 1).unwrap()),
            vec![(Some(Role::FC), 1.0)]
        );
        assert!(route_android_mask(0, 2).unwrap().is_stereo());
        assert!(route_android_mask(0xFC, 5).is_err()); // mask/count mismatch
        assert!(route_android_mask(0, 3).is_err()); // no default for 3 planes
        assert!(route_android_mask(0, 0).is_err());
        // Back centre is dropped, not misrouted.
        let m = route_android_mask(0x0C | 0x400, 3).unwrap();
        assert_eq!(dests(&m)[2], (None, 0.0));
    }

    #[test]
    fn pcm_conversions() {
        assert_eq!(
            pcm_to_f32(&[0x00, 0x80, 0xFF, 0x7F, 0x00, 0x00], encoding::PCM_16BIT).unwrap(),
            vec![-1.0, 32_767.0 / 32_768.0, 0.0]
        );
        assert_eq!(
            pcm_to_f32(&0.25f32.to_le_bytes(), encoding::PCM_FLOAT).unwrap(),
            vec![0.25]
        );
        assert_eq!(
            pcm_to_f32(
                &[0x00, 0x00, 0x80, 0x00, 0x00, 0x40],
                encoding::PCM_24BIT_PACKED
            )
            .unwrap(),
            vec![-1.0, 0.5]
        );
        assert_eq!(
            pcm_to_f32(&i32::MIN.to_le_bytes(), encoding::PCM_32BIT).unwrap(),
            vec![-1.0]
        );
        assert_eq!(
            pcm_to_f32(&[0, 128, 255], encoding::PCM_8BIT).unwrap()[1],
            0.0
        );
        // A trailing partial sample is ignored; unknown encodings are refused.
        assert_eq!(
            pcm_to_f32(&[1, 2, 3], encoding::PCM_16BIT).unwrap().len(),
            1
        );
        assert!(pcm_to_f32(&[0; 4], 99).is_err());
    }

    #[test]
    fn decoder_preference() {
        // Atmos mode renders objects; 5.1 mode plays the core mix first.
        assert_eq!(
            decoder_mimes("audio/eac3-joc", true),
            ["audio/eac3-joc", "audio/eac3"]
        );
        assert_eq!(
            decoder_mimes("audio/eac3-joc", false),
            ["audio/eac3", "audio/eac3-joc"]
        );
        for atmos in [false, true] {
            assert_eq!(decoder_mimes("audio/ac3", atmos), ["audio/ac3", "audio/eac3"]);
            assert_eq!(decoder_mimes("audio/eac3", atmos), ["audio/eac3"]);
            assert!(decoder_mimes("audio/mp4a-latm", atmos).is_empty()); // AAC stays refused
            for m in DOLBY_MIMES {
                assert!(!decoder_mimes(m, atmos).is_empty());
            }
        }
    }

    #[test]
    fn off_android_there_is_no_platform_decoder() {
        if cfg!(target_os = "android") {
            return;
        }
        let f = std::fs::File::open("/dev/null").unwrap();
        assert!(matches!(
            open_platform_decoder(f, true),
            Err(Error::Unsupported(_))
        ));
    }
}
