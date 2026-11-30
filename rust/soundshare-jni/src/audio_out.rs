//! Device output (SPEC §0.3 item 3, §11.2, §16.7). On Android: a low-latency AAudio stream via
//! the `ndk` crate (mono, 48 kHz, f32) whose data callback only drains a lock-free SPSC ring.
//! Elsewhere (§15.3): a paced, draining null sink. A thread pops the ring at exactly
//! 48 kHz·(1 + drift) of CLOCK_MONOTONIC and synthesizes `(framePosition, timeNanos)` the way
//! AAudio reports them, so the RA6 gate, PLL seeding and `Playout` run on Linux as on a device.

use std::sync::atomic::AtomicBool;
use std::sync::atomic::Ordering;
use std::sync::Arc;

use crate::ring::{OutCounters, SpscRing};

/// An open output stream. Not `Send` on Android (the AAudio handle stays on the render thread).
pub struct AudioOut {
    #[cfg(target_os = "android")]
    stream: ndk::audio::AudioStream,
    #[cfg(not(target_os = "android"))]
    null: null_sink::NullSink,
    pub ring: Arc<SpscRing>,
    pub counters: Arc<OutCounters>,
    disconnected: Arc<AtomicBool>,
    /// Samples per frame in `ring` (1 = surround mono, 2 = File Share stereo, interleaved).
    channels: usize,
}

/// Ring capacity in samples (~85 ms at 48 kHz); the render thread keeps it far below full.
pub const RING_CAPACITY: usize = 4096;

impl AudioOut {
    /// [`Self::open`] with a playback tap recording every frame the null sink plays (tests).
    #[cfg(not(target_os = "android"))]
    pub fn open_tapped(tap: Option<Arc<PlaybackTap>>) -> Result<Self, i32> {
        Self::open_channels_tapped(1, tap)
    }

    /// [`Self::open_channels`] with a playback tap (non-Android tests).
    #[cfg(not(target_os = "android"))]
    pub fn open_channels_tapped(
        channels: usize,
        tap: Option<Arc<PlaybackTap>>,
    ) -> Result<Self, i32> {
        let channels = channels.clamp(1, 2);
        let ring = Arc::new(SpscRing::new(RING_CAPACITY * channels));
        let counters = Arc::new(OutCounters::default());
        let disconnected = Arc::new(AtomicBool::new(false));
        let null = null_sink::NullSink::start(ring.clone(), counters.clone(), tap, channels)?;
        Ok(Self {
            null,
            ring,
            counters,
            disconnected,
            channels,
        })
    }

    /// Opens and starts the mono stream. Errors are §16.4 codes (`ERR_AUDIO_DEVICE`).
    pub fn open() -> Result<Self, i32> {
        Self::open_channels(1)
    }

    /// Opens and starts a 48 kHz float stream of 1 or 2 channels. With 2 channels the ring holds
    /// interleaved frames, and the counters and timestamps are in frames.
    pub fn open_channels(channels: usize) -> Result<Self, i32> {
        let channels = channels.clamp(1, 2);
        let ring = Arc::new(SpscRing::new(RING_CAPACITY * channels));
        let counters = Arc::new(OutCounters::default());
        let disconnected = Arc::new(AtomicBool::new(false));
        #[cfg(target_os = "android")]
        {
            let stream = open_aaudio(
                ring.clone(),
                counters.clone(),
                disconnected.clone(),
                channels,
            )?;
            Ok(Self {
                stream,
                ring,
                counters,
                disconnected,
                channels,
            })
        }
        #[cfg(not(target_os = "android"))]
        {
            let null = null_sink::NullSink::start(ring.clone(), counters.clone(), None, channels)?;
            Ok(Self {
                null,
                ring,
                counters,
                disconnected,
                channels,
            })
        }
    }

    /// Samples per frame in the ring.
    pub fn channels(&self) -> usize {
        self.channels
    }

    /// Frames currently buffered in the ring.
    pub fn ring_frames(&self) -> usize {
        self.ring.len() / self.channels
    }

    /// Frames ever pushed into the ring.
    pub fn ring_frames_written(&self) -> u64 {
        self.ring.written() / self.channels as u64
    }

    /// `AAudioStream_getTimestamp(CLOCK_MONOTONIC)` as `(framePosition, timeNanos)`, or `None`
    /// unless it returned `AAUDIO_OK` (§11.2.4 check 1). Never called from the data callback.
    pub fn timestamp(&self) -> Option<(u64, i64)> {
        #[cfg(target_os = "android")]
        {
            let ts = self.stream.timestamp(ndk::audio::Clockid::Monotonic).ok()?;
            let fp = u64::try_from(ts.frame_position).ok()?;
            Some((fp, ts.time_nanoseconds))
        }
        #[cfg(not(target_os = "android"))]
        {
            Some(self.null.timestamp(&self.counters))
        }
    }

    /// The device reported an error (e.g. `AAUDIO_ERROR_DISCONNECTED` on a route change).
    pub fn is_disconnected(&self) -> bool {
        #[cfg(target_os = "android")]
        {
            self.disconnected.load(Ordering::Acquire)
        }
        #[cfg(not(target_os = "android"))]
        {
            self.disconnected.load(Ordering::Acquire)
        }
    }

    /// Device burst size in frames (render granularity hint).
    pub fn burst_frames(&self) -> usize {
        #[cfg(target_os = "android")]
        {
            usize::try_from(self.stream.frames_per_burst())
                .unwrap_or(192)
                .clamp(32, 2048)
        }
        #[cfg(not(target_os = "android"))]
        {
            null_sink::BURST_FRAMES
        }
    }
}

#[cfg(target_os = "android")]
impl Drop for AudioOut {
    fn drop(&mut self) {
        let _ = self.stream.request_stop();
    }
}

#[cfg(target_os = "android")]
fn open_aaudio(
    ring: Arc<SpscRing>,
    counters: Arc<OutCounters>,
    disconnected: Arc<AtomicBool>,
    channels: usize,
) -> Result<ndk::audio::AudioStream, i32> {
    use ndk::audio::{
        AudioCallbackResult, AudioContentType, AudioDirection, AudioFormat, AudioPerformanceMode,
        AudioSharingMode, AudioStreamBuilder, AudioUsage,
    };
    use soundshare_core::error::code::ERR_AUDIO_DEVICE;

    let builder = AudioStreamBuilder::new().map_err(|_| ERR_AUDIO_DEVICE)?;
    let stream = builder
        .direction(AudioDirection::Output)
        .sharing_mode(AudioSharingMode::Shared)
        .performance_mode(AudioPerformanceMode::LowLatency)
        .format(AudioFormat::PCM_Float)
        .channel_count(channels as i32)
        .sample_rate(48_000)
        .usage(AudioUsage::Media)
        .content_type(AudioContentType::Music)
        .data_callback(Box::new(move |_s, data, num_frames| {
            // Real-time thread: no allocation, no locks, no logging, no JVM (§16.7).
            let n = usize::try_from(num_frames).unwrap_or(0);
            if data.is_null() || n == 0 {
                return AudioCallbackResult::Continue;
            }
            // SAFETY: AAudio hands us `num_frames` frames of `channels`-channel PCM_Float (the
            // channel count was verified after open).
            let out = unsafe { std::slice::from_raw_parts_mut(data.cast::<f32>(), n * channels) };
            let got = ring.pop(out);
            for s in out.iter_mut().skip(got) {
                *s = 0.0;
            }
            // The render thread only pushes whole frames.
            let got_frames = got / channels;
            counters.on_callback(n as u64, (n - got_frames.min(n)) as u64);
            AudioCallbackResult::Continue
        }))
        .error_callback(Box::new(move |_s, _err| {
            disconnected.store(true, Ordering::Release);
        }))
        .open_stream()
        .map_err(|_| ERR_AUDIO_DEVICE)?;
    if stream.sample_rate() != 48_000 || stream.channel_count() != channels as i32 {
        return Err(ERR_AUDIO_DEVICE);
    }
    stream.request_start().map_err(|_| ERR_AUDIO_DEVICE)?;
    Ok(stream)
}

/// Everything one null-sink stream played (non-Android test hook): sample `f` is presented at
/// `start_ns + f·10⁹/rate_hz + latency_ns` local CLOCK_MONOTONIC, exactly the model behind the
/// sink's synthesized timestamps. A re-opened stream restarts the recording.
#[cfg(not(target_os = "android"))]
#[derive(Debug, Default)]
pub struct PlaybackTap {
    inner: std::sync::Mutex<TapData>,
}

#[cfg(not(target_os = "android"))]
#[derive(Debug, Default, Clone)]
pub struct TapData {
    pub samples: Vec<f32>,
    pub start_ns: i64,
    pub rate_hz: f64,
    pub latency_ns: i64,
}

#[cfg(not(target_os = "android"))]
impl PlaybackTap {
    pub fn snapshot(&self) -> TapData {
        self.inner.lock().map(|g| g.clone()).unwrap_or_default()
    }
    fn restart(&self, start_ns: i64, rate_hz: f64, latency_ns: i64) {
        if let Ok(mut g) = self.inner.lock() {
            *g = TapData {
                samples: Vec::with_capacity(48_000 * 30),
                start_ns,
                rate_hz,
                latency_ns,
            };
        }
    }
    fn record(&self, s: &[f32]) {
        if let Ok(mut g) = self.inner.lock() {
            g.samples.extend_from_slice(s);
        }
    }
}

/// Test hook (non-Android only): DAC clock error of the null sink in ppm, applied to streams
/// opened afterwards, so PLL seeding has a real drift to measure (§11.2.1).
#[cfg(not(target_os = "android"))]
pub fn set_null_sink_dac_drift_ppm(ppm: f64) {
    null_sink::DRIFT_PPM_BITS.store(ppm.to_bits(), Ordering::Release);
}

#[cfg(not(target_os = "android"))]
mod null_sink {
    use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
    use std::sync::Arc;
    use std::thread::JoinHandle;
    use std::time::Duration;

    use super::PlaybackTap;
    use crate::ring::{OutCounters, SpscRing};

    /// Consumption granularity (2 ms), like a low-latency AAudio burst.
    pub const BURST_FRAMES: usize = 96;
    /// Fixed output latency after a frame leaves the ring (DAC + "acoustic" path).
    const LATENCY_NS: i64 = 10_000_000;
    pub static DRIFT_PPM_BITS: AtomicU64 = AtomicU64::new(0);

    pub struct NullSink {
        stop: Arc<AtomicBool>,
        thread: Option<JoinHandle<()>>,
        start_ns: i64,
        rate_hz: f64,
    }

    impl NullSink {
        pub fn start(
            ring: Arc<SpscRing>,
            counters: Arc<OutCounters>,
            tap: Option<Arc<PlaybackTap>>,
            channels: usize,
        ) -> Result<Self, i32> {
            let ppm = f64::from_bits(DRIFT_PPM_BITS.load(Ordering::Acquire));
            let ppm = if ppm.is_finite() {
                ppm.clamp(-5_000.0, 5_000.0)
            } else {
                0.0
            };
            let rate_hz = 48_000.0 * (1.0 + ppm * 1e-6);
            let start_ns = crate::sys::mono_ns();
            if let Some(t) = &tap {
                t.restart(start_ns, rate_hz, LATENCY_NS);
            }
            let stop = Arc::new(AtomicBool::new(false));
            let st = stop.clone();
            let thread = std::thread::Builder::new()
                .name("ss51-nullsink".into())
                .spawn(move || {
                    let mut buf = [0f32; 2048];
                    let ch = channels.clamp(1, 2);
                    while !st.load(Ordering::Acquire) {
                        let elapsed = (crate::sys::mono_ns() - start_ns).max(0) as f64;
                        let due = (elapsed * rate_hz * 1e-9) as u64;
                        let mut done = counters.device_frames.load(Ordering::Acquire);
                        while done < due {
                            let n = ((due - done) as usize).min(buf.len() / ch);
                            let slice = &mut buf[..n * ch];
                            let got = ring.pop(slice);
                            slice[got..].fill(0.0);
                            if let Some(t) = &tap {
                                t.record(slice);
                            }
                            counters.on_callback(n as u64, (n - (got / ch).min(n)) as u64);
                            done += n as u64;
                        }
                        std::thread::sleep(Duration::from_millis(2));
                    }
                })
                .map_err(|_| soundshare_core::error::code::ERR_AUDIO_DEVICE)?;
            Ok(Self {
                stop,
                thread: Some(thread),
                start_ns,
                rate_hz,
            })
        }

        /// `(framePosition, timeNanos)`: the latest consumed frame and its presentation time.
        pub fn timestamp(&self, counters: &OutCounters) -> (u64, i64) {
            let fp = counters.device_frames.load(Ordering::Acquire);
            let t = self.start_ns + (fp as f64 * 1e9 / self.rate_hz).round() as i64 + LATENCY_NS;
            (fp, t)
        }
    }

    impl Drop for NullSink {
        fn drop(&mut self) {
            self.stop.store(true, Ordering::Release);
            if let Some(t) = self.thread.take() {
                let _ = t.join();
            }
        }
    }
}

#[cfg(all(test, not(target_os = "android")))]
mod tests {
    use super::*;
    use crate::ts::{TsGate, TsVerdict};

    #[test]
    fn null_sink_drains_at_48k_with_plausible_timestamps() {
        set_null_sink_dac_drift_ppm(0.0);
        let out = AudioOut::open().unwrap_or_else(|_| panic!("open"));
        let mut gate = TsGate::new();
        let block = [0.25f32; 96];
        let t0 = crate::sys::mono_ns();
        let mut accepted = 0;
        let mut next_poll = t0 + 100_000_000;
        while crate::sys::mono_ns() - t0 < 1_000_000_000 {
            while out.ring.len() + 96 <= 960 {
                out.ring.push(&block);
            }
            let now = crate::sys::mono_ns();
            if now >= next_poll {
                next_poll = now + 100_000_000;
                let dev = out.counters.device_frames.load(Ordering::Acquire);
                if let TsVerdict::Accept(_) = gate.check(out.timestamp(), now, dev) {
                    accepted += 1;
                }
            }
            std::thread::sleep(std::time::Duration::from_millis(2));
        }
        let consumed = out.counters.device_frames.load(Ordering::Acquire);
        // ~1 s at 48 kHz (scheduling slack allowed), all from the ring after start-up.
        assert!((44_000..=49_500).contains(&consumed), "consumed {consumed}");
        assert!(accepted >= 8, "accepted {accepted}");
        assert_eq!(gate.rejected_total(), 0);
        let silence = out.counters.silence_frames.load(Ordering::Acquire);
        assert!(silence < 2_000, "underrun silence {silence}");
    }
}
