//! Platform decoding for File Share (D-FS1 hybrid, option B part): AAC (incl. HE-AAC), Opus
//! and anything else symphonia lacks, decoded by the phone's own `MediaCodec` through the NDK.
//! The decoder is asked for stereo output (`max-output-channel-count = 2`); any extra planes are
//! folded down. Output frames are placed by their presentation time, so a seek lands on the
//! exact native frame (decode-and-discard from the previous sync sample).
//!
//! Platform decoders differ in how they trim encoder priming, so tracks decoded here are only
//! guaranteed frame-aligned between phones with the same decoder (FT-D2 device gate).

const MINUS_3DB: f32 = std::f32::consts::FRAC_1_SQRT_2;

/// Stereo fold-down weights for decoder planes described by an Android `channel-mask`.
/// Mask 0 means the Android default order for the count (FL FR FC LFE BL BR SL SR).
pub fn android_fold_weights(mask: u32, channels: usize) -> Vec<(f32, f32)> {
    if channels == 1 {
        return vec![(1.0, 1.0)];
    }
    const DEFAULT: [u32; 8] = [0x4, 0x8, 0x10, 0x20, 0x40, 0x80, 0x800, 0x1000];
    let mut bits = Vec::with_capacity(channels);
    if mask != 0 && mask.count_ones() as usize == channels {
        for b in 0..32 {
            if mask & (1 << b) != 0 {
                bits.push(1u32 << b);
            }
        }
    } else {
        bits.extend(DEFAULT.iter().copied().take(channels));
        while bits.len() < channels {
            bits.push(0);
        }
    }
    let w: Vec<(f32, f32)> = bits
        .iter()
        .map(|&b| match b {
            0x4 | 0x100 | 0x4000 | 0x20000 | 0x400000 | 0x4000000 => (1.0, 0.0),
            0x8 | 0x200 | 0x10000 | 0x80000 | 0x1000000 | 0x8000000 => (0.0, 1.0),
            0x10 | 0x400 | 0x2000 | 0x8000 | 0x40000 | 0x800000 => (MINUS_3DB, MINUS_3DB),
            0x40 | 0x800 | 0x100000 => (MINUS_3DB, 0.0),
            0x80 | 0x1000 | 0x200000 => (0.0, MINUS_3DB),
            0x20 | 0x2000000 => (0.0, 0.0),
            _ => (0.5, 0.5),
        })
        .collect();
    let (sl, sr) = w
        .iter()
        .fold((0.0f32, 0.0f32), |(a, b), &(l, r)| (a + l, b + r));
    let norm = sl.max(sr).max(1.0);
    w.into_iter().map(|(l, r)| (l / norm, r / norm)).collect()
}

/// Native frame of a presentation time (µs), rounded to nearest.
pub fn pts_to_frame(pts_us: i64, rate: u32) -> u64 {
    let v = (i128::from(pts_us.max(0)) * i128::from(rate) + 500_000) / 1_000_000;
    u64::try_from(v).unwrap_or(u64::MAX)
}

#[cfg(target_os = "android")]
pub use android::NdkPcmDecoder;

#[cfg(target_os = "android")]
mod android {
    use std::ffi::{c_char, c_long, CStr, CString};
    use std::os::fd::AsRawFd;

    use super::{android_fold_weights, pts_to_frame};
    use crate::fileshare::decode::{fold_interleaved, PcmDecoder};
    use crate::media_ndk::pcm_to_f32;
    use soundshare_core::error::{Error, Result};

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
    const SEEK_PREVIOUS_SYNC: i32 = 0;
    const SAMPLE_FLAG_ENCRYPTED: u32 = 2;
    const BUFFER_FLAG_END_OF_STREAM: u32 = 4;
    const INFO_TRY_AGAIN_LATER: isize = -1;
    const INFO_OUTPUT_FORMAT_CHANGED: isize = -2;
    const PCM_FLOAT: i32 = 4;
    const PCM_16BIT: i32 = 2;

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
        fn AMediaExtractor_seekTo(ex: *mut AMediaExtractor, time_us: i64, mode: i32) -> i32;

        fn AMediaFormat_delete(f: *mut AMediaFormat) -> i32;
        fn AMediaFormat_getInt32(f: *mut AMediaFormat, name: *const c_char, out: *mut i32) -> bool;
        fn AMediaFormat_getInt64(f: *mut AMediaFormat, name: *const c_char, out: *mut i64) -> bool;
        fn AMediaFormat_getString(
            f: *mut AMediaFormat,
            name: *const c_char,
            out: *mut *const c_char,
        ) -> bool;
        fn AMediaFormat_setInt32(f: *mut AMediaFormat, name: *const c_char, value: i32);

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
        fn AMediaCodec_flush(c: *mut AMediaCodec) -> i32;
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

    fn key(k: &'static [u8]) -> *const c_char {
        k.as_ptr().cast()
    }
    const KEY_MIME: &[u8] = b"mime\0";
    const KEY_SAMPLE_RATE: &[u8] = b"sample-rate\0";
    const KEY_CHANNEL_COUNT: &[u8] = b"channel-count\0";
    const KEY_CHANNEL_MASK: &[u8] = b"channel-mask\0";
    const KEY_PCM_ENCODING: &[u8] = b"pcm-encoding\0";
    const KEY_DURATION: &[u8] = b"durationUs\0";
    const KEY_MAX_OUTPUT_CHANNELS: &[u8] = b"max-output-channel-count\0";

    struct Extractor(*mut AMediaExtractor);
    impl Drop for Extractor {
        fn drop(&mut self) {
            // SAFETY: created by AMediaExtractor_new, deleted exactly once.
            unsafe { AMediaExtractor_delete(self.0) };
        }
    }
    // SAFETY: the extractor is only ever used by the one thread that owns the decoder.
    unsafe impl Send for Extractor {}

    struct Format(*mut AMediaFormat);
    impl Drop for Format {
        fn drop(&mut self) {
            // SAFETY: owned format, deleted exactly once.
            unsafe { AMediaFormat_delete(self.0) };
        }
    }
    impl Format {
        fn int(&self, k: &'static [u8]) -> Option<i32> {
            let mut v = 0i32;
            // SAFETY: valid format, NUL-terminated key, live out-pointer.
            unsafe { AMediaFormat_getInt32(self.0, key(k), &mut v) }.then_some(v)
        }
        fn int64(&self, k: &'static [u8]) -> Option<i64> {
            let mut v = 0i64;
            // SAFETY: as above.
            unsafe { AMediaFormat_getInt64(self.0, key(k), &mut v) }.then_some(v)
        }
        fn string(&self, k: &'static [u8]) -> Option<String> {
            let mut p: *const c_char = std::ptr::null();
            // SAFETY: as above; the string is owned by the format and copied at once.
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
    // SAFETY: as for `Extractor`.
    unsafe impl Send for Codec {}

    pub struct NdkPcmDecoder {
        // Field order: the codec is dropped before the extractor and the file.
        codec: Codec,
        ex: Extractor,
        _file: std::fs::File,
        rate: u32,
        channels: usize,
        encoding: i32,
        weights: Vec<(f32, f32)>,
        len: Option<u64>,
        input_done: bool,
        eof: bool,
        discard_until: Option<u64>,
        name: String,
    }

    impl NdkPcmDecoder {
        pub fn open(file: std::fs::File) -> Result<Self> {
            let len = file
                .metadata()
                .map_err(|e| Error::Io(e.to_string()))
                .and_then(|m| i64::try_from(m.len()).map_err(|_| Error::Unsupported("size")))?;
            // SAFETY: plain constructor; null = out of memory.
            let p = unsafe { AMediaExtractor_new() };
            if p.is_null() {
                return Err(Error::Internal("AMediaExtractor_new"));
            }
            let ex = Extractor(p);
            // SAFETY: the fd stays open as long as the extractor (`_file` field).
            if unsafe { AMediaExtractor_setDataSourceFd(ex.0, file.as_raw_fd(), 0, len) }
                != AMEDIA_OK
            {
                return Err(Error::Unsupported("container"));
            }
            // SAFETY: valid extractor.
            let n = unsafe { AMediaExtractor_getTrackCount(ex.0) };
            let mut found = None;
            for i in 0..n {
                // SAFETY: i < track count; the format is ours.
                let f = unsafe { AMediaExtractor_getTrackFormat(ex.0, i) };
                if f.is_null() {
                    continue;
                }
                let f = Format(f);
                if let Some(m) = f.string(KEY_MIME) {
                    if m.starts_with("audio/") {
                        found = Some((i, f, m));
                        break;
                    }
                }
            }
            let (idx, fmt, mime) = found.ok_or(Error::Unsupported("no audio track"))?;
            // SAFETY: idx is a valid track index.
            if unsafe { AMediaExtractor_selectTrack(ex.0, idx) } != AMEDIA_OK {
                return Err(Error::Unsupported("track"));
            }
            let cm = CString::new(mime.as_str()).map_err(|_| Error::Unsupported("mime"))?;
            // SAFETY: NUL-terminated MIME; null = no decoder.
            let c = unsafe { AMediaCodec_createDecoderByType(cm.as_ptr()) };
            if c.is_null() {
                return Err(Error::Unsupported("no platform decoder for this format"));
            }
            let codec = Codec(c);
            // SAFETY: valid format; NUL-terminated keys.
            unsafe {
                AMediaFormat_setInt32(fmt.0, key(KEY_MAX_OUTPUT_CHANNELS), 2);
                AMediaFormat_setInt32(fmt.0, key(KEY_PCM_ENCODING), PCM_FLOAT);
            }
            // SAFETY: valid codec and format; no surface, no crypto (DRM is refused).
            let ok = unsafe {
                AMediaCodec_configure(
                    codec.0,
                    fmt.0,
                    std::ptr::null_mut(),
                    std::ptr::null_mut(),
                    0,
                ) == AMEDIA_OK
                    && AMediaCodec_start(codec.0) == AMEDIA_OK
            };
            if !ok {
                return Err(Error::Unsupported("platform decoder failed to start"));
            }
            let rate = fmt
                .int(KEY_SAMPLE_RATE)
                .and_then(|r| u32::try_from(r).ok())
                .filter(|r| (8_000..=384_000).contains(r))
                .ok_or(Error::Unsupported("sample rate"))?;
            let channels = fmt
                .int(KEY_CHANNEL_COUNT)
                .and_then(|c| usize::try_from(c).ok())
                .filter(|c| (1..=24).contains(c))
                .unwrap_or(2);
            let dur = fmt.int64(KEY_DURATION).filter(|&d| d > 0);
            log::info!("File Share: platform decoder for {mime} ({rate} Hz)");
            Ok(Self {
                codec,
                ex,
                _file: file,
                rate,
                channels,
                encoding: PCM_16BIT,
                weights: android_fold_weights(0, channels),
                len: dur.map(|d| pts_to_frame(d, rate)),
                input_done: false,
                eof: false,
                discard_until: None,
                name: format!("platform {mime}"),
            })
        }

        fn feed_input(&mut self) -> Result<()> {
            while !self.input_done {
                // SAFETY: valid started codec; timeout 0 never blocks.
                let i = unsafe { AMediaCodec_dequeueInputBuffer(self.codec.0, 0) };
                if i < 0 {
                    return Ok(());
                }
                let iidx = i as usize;
                let mut cap = 0usize;
                // SAFETY: iidx was just dequeued.
                let buf = unsafe { AMediaCodec_getInputBuffer(self.codec.0, iidx, &mut cap) };
                if buf.is_null() {
                    return Err(Error::Decode("decoder input buffer"));
                }
                // SAFETY: `buf` is a `cap`-byte buffer owned by the codec until queued.
                let n = unsafe { AMediaExtractor_readSampleData(self.ex.0, buf, cap) };
                if n < 0 {
                    // SAFETY: queues an empty end-of-stream buffer.
                    unsafe {
                        AMediaCodec_queueInputBuffer(
                            self.codec.0,
                            iidx,
                            0,
                            0,
                            0,
                            BUFFER_FLAG_END_OF_STREAM,
                        )
                    };
                    self.input_done = true;
                    return Ok(());
                }
                // SAFETY: valid extractor positioned on the sample just read.
                let flags = unsafe { AMediaExtractor_getSampleFlags(self.ex.0) };
                if flags & SAMPLE_FLAG_ENCRYPTED != 0 {
                    // SAFETY: return the buffer before failing.
                    unsafe { AMediaCodec_queueInputBuffer(self.codec.0, iidx, 0, 0, 0, 0) };
                    return Err(Error::Unsupported("DRM-protected track"));
                }
                // SAFETY: as above.
                let t = unsafe { AMediaExtractor_getSampleTime(self.ex.0) }.max(0) as u64;
                // SAFETY: queues the n bytes just written into buffer iidx.
                unsafe { AMediaCodec_queueInputBuffer(self.codec.0, iidx, 0, n as usize, t, 0) };
                // SAFETY: valid extractor.
                unsafe { AMediaExtractor_advance(self.ex.0) };
            }
            Ok(())
        }
    }

    impl PcmDecoder for NdkPcmDecoder {
        fn rate(&self) -> u32 {
            self.rate
        }
        fn len_frames(&self) -> Option<u64> {
            self.len
        }
        fn seek(&mut self, frame: u64) -> Result<()> {
            let us = i64::try_from(u128::from(frame) * 1_000_000 / u128::from(self.rate.max(1)))
                .unwrap_or(i64::MAX);
            // SAFETY: valid extractor and codec; flush drops every queued buffer.
            unsafe {
                AMediaExtractor_seekTo(self.ex.0, us, SEEK_PREVIOUS_SYNC);
                AMediaCodec_flush(self.codec.0);
            }
            self.input_done = false;
            self.eof = false;
            self.discard_until = Some(frame);
            Ok(())
        }
        fn read(&mut self) -> Result<Option<Vec<[f32; 2]>>> {
            let mut info = AMediaCodecBufferInfo::default();
            let mut idle = 0u32;
            while !self.eof {
                self.feed_input()?;
                // SAFETY: valid started codec; `info` is a live out-struct.
                let r = unsafe { AMediaCodec_dequeueOutputBuffer(self.codec.0, &mut info, 10_000) };
                if r == INFO_TRY_AGAIN_LATER {
                    idle += 1;
                    if idle > 300 {
                        return Err(Error::Decode("platform decoder stalled"));
                    }
                    continue;
                }
                if r == INFO_OUTPUT_FORMAT_CHANGED {
                    // SAFETY: valid codec; the returned format is ours.
                    let p = unsafe { AMediaCodec_getOutputFormat(self.codec.0) };
                    if !p.is_null() {
                        let f = Format(p);
                        if let Some(rate) =
                            f.int(KEY_SAMPLE_RATE).and_then(|r| u32::try_from(r).ok())
                        {
                            if rate != self.rate {
                                return Err(Error::Unsupported("decoder changed the sample rate"));
                            }
                        }
                        if let Some(c) = f
                            .int(KEY_CHANNEL_COUNT)
                            .and_then(|c| usize::try_from(c).ok())
                            .filter(|c| (1..=24).contains(c))
                        {
                            self.channels = c;
                        }
                        let mask = f.int(KEY_CHANNEL_MASK).map_or(0, |m| m as u32);
                        self.weights = android_fold_weights(mask, self.channels);
                        self.encoding = f.int(KEY_PCM_ENCODING).unwrap_or(PCM_16BIT);
                    }
                    continue;
                }
                if r < 0 {
                    continue;
                }
                let oidx = r as usize;
                let mut cap = 0usize;
                // SAFETY: oidx was just dequeued; valid until released below.
                let base = unsafe { AMediaCodec_getOutputBuffer(self.codec.0, oidx, &mut cap) };
                let off = usize::try_from(info.offset).unwrap_or(0);
                let size = usize::try_from(info.size).unwrap_or(0);
                let pcm = if base.is_null() || off.saturating_add(size) > cap || size == 0 {
                    Vec::new()
                } else {
                    // SAFETY: [off, off + size) lies inside the `cap`-byte buffer.
                    let bytes = unsafe { std::slice::from_raw_parts(base.add(off), size) };
                    pcm_to_f32(bytes, self.encoding)?
                };
                // SAFETY: releases the buffer dequeued above.
                unsafe { AMediaCodec_releaseOutputBuffer(self.codec.0, oidx, false) };
                if info.flags & BUFFER_FLAG_END_OF_STREAM != 0 {
                    self.eof = true;
                }
                let mut out = fold_interleaved(&pcm, &self.weights);
                if out.is_empty() {
                    continue;
                }
                if let Some(target) = self.discard_until {
                    let start = pts_to_frame(info.presentation_time_us, self.rate);
                    let end = start.saturating_add(out.len() as u64);
                    if end <= target {
                        continue;
                    }
                    let drop = usize::try_from(target.saturating_sub(start)).unwrap_or(0);
                    out.drain(..drop.min(out.len()));
                    self.discard_until = None;
                    if out.is_empty() {
                        continue;
                    }
                }
                return Ok(Some(out));
            }
            Ok(None)
        }
        fn name(&self) -> &str {
            &self.name
        }
    }
}

#[cfg(test)]
#[allow(clippy::unwrap_used, clippy::indexing_slicing)]
mod tests {
    use super::*;

    #[test]
    fn fold_weights_follow_the_android_mask() {
        assert_eq!(android_fold_weights(0, 1), vec![(1.0, 1.0)]);
        assert_eq!(android_fold_weights(0xC, 2), vec![(1.0, 0.0), (0.0, 1.0)]);
        let w = android_fold_weights(0xFC, 6);
        assert_eq!(w.len(), 6);
        assert_eq!(w[3], (0.0, 0.0), "LFE dropped");
        assert!(w[0].0 > w[2].0 && w[2].0 == w[2].1, "centre to both");
        let sum: f32 = w.iter().map(|x| x.0).sum();
        assert!(sum <= 1.0 + 1e-6, "no clipping: {sum}");
        // A mask that disagrees with the count falls back to the default order.
        assert_eq!(android_fold_weights(0x4, 2), vec![(1.0, 0.0), (0.0, 1.0)]);
        assert_eq!(pts_to_frame(1_000_000, 44_100), 44_100);
        assert_eq!(pts_to_frame(-5, 48_000), 0);
        assert_eq!(pts_to_frame(23, 44_100), 1);
    }
}
