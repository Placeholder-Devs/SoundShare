//! Real-time 7.1 binaural playback runtime (`BinauralRuntime`).
//!
//! Architecture:
//! - Caller/control methods validate inputs, prepare HRIR packs (`parse_hrir_wav_bytes` +
//!   `prepare_hrir_pack` + `run_hrir_self_check`), and probe/open media files OFF the render thread.
//! - A dedicated background decode thread (`binaural-dec`) feeds a bounded 8-channel 48 kHz queue
//!   (+ optional isolated `dynamic_only` 8-channel queue for Atmos `mute_bed`) and pushes
//!   sample-locked OAMD object updates into [`OamdTimeline`].
//! - A dedicated render thread (`binaural-ren`) owns [`Binaural71Engine`], [`Synthetic71TestSource`],
//!   [`MovingObjectTestSource`], and `AudioOut::open_channels(2)`. It never blocks on UI, JNI, or
//!   file decoding, and publishes telemetry snapshots via `try_lock` so the `binaural-cb` thread
//!   can emit binary telemetry at 30 Hz.

use std::collections::VecDeque;
use std::fs::File;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, Receiver, Sender};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::thread::JoinHandle;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use soundshare_core::dsp::binaural::{
    map_51_to_71, parse_hrir_wav_bytes, prepare_hrir_pack, run_hrir_self_check, Binaural71Engine,
    BinauralParams, BinauralTelemetry, HeSuViRightOrder, MovingObjectTestSource, ObjectTrajectory,
    PreparedHrir, SpatialMode, SpatialPoint, Speaker71, Surround51Mapping, Synthetic71TestSource,
    TestSourcePattern, BLOCK_SIZE, MAX_BASS_BOOST_DB, NUM_71_CHANNELS, SAMPLE_RATE_48K,
};
use soundshare_core::error::code::*;
use soundshare_core::error::{Error, Result};

use crate::audio_out::AudioOut;
#[cfg(not(target_os = "android"))]
use crate::audio_out::PlaybackTap;

use super::decoder::{
    AtmosDecoderPreference, BinauralMediaDecoder, DolbyDecodeStatusCode, MediaProbeInfo,
    OamdElementKind, OamdObjectSample,
};

/// Number of scalar floats in `onTelemetry(float[] scalars, byte[] packedObjects)`.
pub const TELEMETRY_SCALAR_COUNT: usize = 39;

/// Event kinds matching `NativeBinauralEngine.EV_*`.
pub const EV_STATE: i32 = 1;
pub const EV_PACK_LOADED: i32 = 2;
pub const EV_SELF_CHECK: i32 = 3;
pub const EV_TRACK_INFO: i32 = 4;
pub const EV_ERROR: i32 = 5;

const MEDIA_QUEUE_CAPACITY_FRAMES: usize = 48_000; // 1.0 s @ 48 kHz
const OAMD_TIMELINE_MAX_FRAMES: usize = 1024;
const RECORD_TYPE_ATMOS_OAMD: u8 = 1;
const RECORD_TYPE_ACOUSTIC_BAND: u8 = 2;
const MAX_PACKED_RECORDS: usize = 32;

/// Discrete event delivered to Java / test sink.
#[derive(Debug, Clone)]
pub struct BinauralEvent {
    pub kind: i32,
    pub a: i64,
    pub b: i64,
    pub text: String,
    pub payload: Vec<u8>,
}

/// Latest telemetry snapshot polled at 30 Hz by the callback thread.
#[derive(Debug, Clone)]
pub struct TelemetrySnapshot {
    pub scalars: [f32; TELEMETRY_SCALAR_COUNT],
    pub packed_objects: Vec<u8>,
}

impl Default for TelemetrySnapshot {
    fn default() -> Self {
        let mut s = [0.0f32; TELEMETRY_SCALAR_COUNT];
        s[0] = -96.0;
        s[1] = -96.0;
        s[2] = -96.0;
        s[3] = -96.0;
        for slot in s.iter_mut().take(13).skip(5) {
            *slot = -96.0;
        }
        for slot in s.iter_mut().take(21).skip(13) {
            *slot = 1.0;
        }
        s[27] = -1.0;
        s[28] = 8.0;
        s[31] = 2.0; // CHANNEL_ESTIMATE
        Self {
            scalars: s,
            packed_objects: vec![RECORD_TYPE_ACOUSTIC_BAND, 0],
        }
    }
}

/// Event & telemetry sink implemented by JNI and test harnesses.
pub trait BinauralSink: Send + Sync {
    fn emit_event(&self, event: BinauralEvent);
    fn emit_telemetry(&self, scalars: [f32; TELEMETRY_SCALAR_COUNT], packed_objects: Vec<u8>);
}

/// Shared telemetry mailbox updated non-blockingly (`try_lock`) on the render thread.
pub struct SharedTelemetry {
    pub latest: Mutex<TelemetrySnapshot>,
    pub active: AtomicBool,
}

impl Default for SharedTelemetry {
    fn default() -> Self {
        Self {
            latest: Mutex::new(TelemetrySnapshot::default()),
            active: AtomicBool::new(false),
        }
    }
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|p| p.into_inner())
}

// ============================================================================
// Sample-clock-synced OAMD Timeline
// ============================================================================

#[derive(Debug, Clone)]
struct OamdKeyframe {
    start_sample: u64,
    ramp_samples: u16,
    objects: Vec<OamdObjectSample>,
}

#[derive(Debug, Default)]
struct OamdTimeline {
    frames: VecDeque<OamdKeyframe>,
    has_data: bool,
}

impl OamdTimeline {
    fn clear(&mut self) {
        self.frames.clear();
        self.has_data = false;
    }

    fn push_updates(&mut self, updates: &[OamdObjectSample]) {
        if updates.is_empty() {
            return;
        }
        for &u in updates {
            self.insert_sample(u);
        }
        self.has_data = !self.frames.is_empty();
    }

    fn insert_sample(&mut self, u: OamdObjectSample) {
        if let Some(last) = self.frames.back_mut() {
            if last.start_sample == u.start_sample {
                if let Some(existing) = last.objects.iter_mut().find(|o| o.object_id == u.object_id)
                {
                    *existing = u;
                } else {
                    last.objects.push(u);
                }
                return;
            }
            if u.start_sample > last.start_sample {
                self.frames.push_back(OamdKeyframe {
                    start_sample: u.start_sample,
                    ramp_samples: u.ramp_samples,
                    objects: vec![u],
                });
                while self.frames.len() > OAMD_TIMELINE_MAX_FRAMES {
                    self.frames.pop_front();
                }
                return;
            }
        }
        // Binary search insertion (e.g. loop wrap or out-of-order).
        let pos = self
            .frames
            .binary_search_by_key(&u.start_sample, |f| f.start_sample);
        match pos {
            Ok(idx) => {
                if let Some(kf) = self.frames.get_mut(idx) {
                    if let Some(existing) =
                        kf.objects.iter_mut().find(|o| o.object_id == u.object_id)
                    {
                        *existing = u;
                    } else {
                        kf.objects.push(u);
                    }
                }
            }
            Err(idx) => {
                // On loop wrap back near 0 while tail frames exist, clear stale future frames.
                if idx == 0
                    && self
                        .frames
                        .front()
                        .is_some_and(|f| f.start_sample.saturating_sub(u.start_sample) > 48_000)
                {
                    self.frames.clear();
                    self.frames.push_back(OamdKeyframe {
                        start_sample: u.start_sample,
                        ramp_samples: u.ramp_samples,
                        objects: vec![u],
                    });
                    return;
                }
                self.frames.insert(
                    idx,
                    OamdKeyframe {
                        start_sample: u.start_sample,
                        ramp_samples: u.ramp_samples,
                        objects: vec![u],
                    },
                );
                while self.frames.len() > OAMD_TIMELINE_MAX_FRAMES {
                    self.frames.pop_front();
                }
            }
        }
    }

    fn sample_at(&self, sample_cursor: u64, out: &mut Vec<OamdObjectSample>) {
        out.clear();
        if self.frames.is_empty() {
            return;
        }
        if self.frames.len() == 1 {
            if let Some(f) = self.frames.front() {
                out.extend_from_slice(&f.objects);
            }
            return;
        }
        if let Some(first) = self.frames.front() {
            if sample_cursor <= first.start_sample {
                out.extend_from_slice(&first.objects);
                return;
            }
        }
        if let Some(last) = self.frames.back() {
            if sample_cursor >= last.start_sample {
                let ramp = u64::from(last.ramp_samples);
                let elapsed = sample_cursor.saturating_sub(last.start_sample);
                if ramp == 0 || elapsed >= ramp || self.frames.len() < 2 {
                    out.extend_from_slice(&last.objects);
                    return;
                }
                let prev = &self.frames[self.frames.len() - 2];
                let alpha = (elapsed as f32 / ramp as f32).clamp(0.0, 1.0);
                interpolate_frames(prev, last, alpha, out);
                return;
            }
        }

        // Find index of first frame with start_sample > sample_cursor.
        let next_idx = self
            .frames
            .partition_point(|f| f.start_sample <= sample_cursor);
        if next_idx == 0 {
            if let Some(f) = self.frames.front() {
                out.extend_from_slice(&f.objects);
            }
            return;
        }
        let cur = &self.frames[next_idx - 1];
        let ramp = u64::from(cur.ramp_samples);
        let elapsed = sample_cursor.saturating_sub(cur.start_sample);
        if ramp > 0 && elapsed < ramp && next_idx >= 2 {
            let prev = &self.frames[next_idx - 2];
            let alpha = (elapsed as f32 / ramp as f32).clamp(0.0, 1.0);
            interpolate_frames(prev, cur, alpha, out);
        } else {
            out.extend_from_slice(&cur.objects);
        }
    }
}

fn interpolate_frames(
    prev: &OamdKeyframe,
    target: &OamdKeyframe,
    alpha: f32,
    out: &mut Vec<OamdObjectSample>,
) {
    for t in &target.objects {
        if let Some(p) = prev.objects.iter().find(|o| o.object_id == t.object_id) {
            if p.active && t.active {
                out.push(OamdObjectSample {
                    object_id: t.object_id,
                    start_sample: t.start_sample,
                    ramp_samples: t.ramp_samples,
                    x: p.x + (t.x - p.x) * alpha,
                    y: p.y + (t.y - p.y) * alpha,
                    z: p.z + (t.z - p.z) * alpha,
                    gain_db: p.gain_db + (t.gain_db - p.gain_db) * alpha,
                    kind: t.kind,
                    active: true,
                });
                continue;
            }
        }
        out.push(*t);
    }
}

// ============================================================================
// Bounded Media Decode Queue + Decode Worker
// ============================================================================

struct MediaQueueInner {
    full: VecDeque<[f32; 8]>,
    dyn_only: VecDeque<[f32; 8]>,
    has_dyn: bool,
    is_51_layout: bool,
    /// Sample position of `full[0]`.
    head_sample: u64,
    eof: bool,
    failed: bool,
    pending_seek_ms: Option<u64>,
    pending_reconfigure: Option<(bool, AtmosDecoderPreference, u64)>,
    looping: bool,
    generation: u64,
}

struct SharedMediaQueue {
    inner: Mutex<MediaQueueInner>,
    cv: Condvar,
    stop: AtomicBool,
    oamd: Mutex<OamdTimeline>,
}

impl SharedMediaQueue {
    fn new(has_dyn: bool, is_51_layout: bool, looping: bool) -> Self {
        Self {
            inner: Mutex::new(MediaQueueInner {
                full: VecDeque::with_capacity(MEDIA_QUEUE_CAPACITY_FRAMES),
                dyn_only: VecDeque::with_capacity(if has_dyn {
                    MEDIA_QUEUE_CAPACITY_FRAMES
                } else {
                    0
                }),
                has_dyn,
                is_51_layout,
                head_sample: 0,
                eof: false,
                failed: false,
                pending_seek_ms: None,
                pending_reconfigure: None,
                looping,
                generation: 0,
            }),
            cv: Condvar::new(),
            stop: AtomicBool::new(false),
            oamd: Mutex::new(OamdTimeline::default()),
        }
    }

    fn shutdown(&self) {
        self.stop.store(true, Ordering::Release);
        self.cv.notify_all();
    }
}

struct MediaSession {
    info: Arc<Mutex<MediaProbeInfo>>,
    queue: Arc<SharedMediaQueue>,
    thread: Option<JoinHandle<()>>,
}

impl MediaSession {
    fn start(
        mut decoder: BinauralMediaDecoder,
        looping: bool,
        sink: Arc<dyn BinauralSink>,
    ) -> Result<Self> {
        let info = decoder.info().clone();
        let queue = Arc::new(SharedMediaQueue::new(
            info.can_mute_bed,
            info.is_51_layout,
            looping,
        ));
        let shared_info = Arc::new(Mutex::new(info));
        let info_for_thread = shared_info.clone();
        let q = queue.clone();
        let handle = std::thread::Builder::new()
            .name("binaural-dec".into())
            .spawn(move || decode_thread_loop(&mut decoder, &q, &info_for_thread, &sink))
            .map_err(|_| Error::Internal("binaural-dec thread spawn"))?;
        Ok(Self {
            info: shared_info,
            queue,
            thread: Some(handle),
        })
    }

    fn request_seek(&self, pos_ms: u64) -> u64 {
        let mut g = lock(&self.queue.inner);
        g.pending_seek_ms = Some(pos_ms);
        g.generation = g.generation.saturating_add(1);
        g.full.clear();
        g.dyn_only.clear();
        g.eof = false;
        g.head_sample = pos_ms.saturating_mul(u64::from(SAMPLE_RATE_48K)) / 1000;
        let gen = g.generation;
        drop(g);
        lock(&self.queue.oamd).clear();
        self.queue.cv.notify_all();
        gen
    }

    fn request_mute_bed(&self, mute_bed: bool, atmos_pref: AtmosDecoderPreference) -> bool {
        if !lock(&self.info).can_mute_bed {
            return false;
        }
        let mut g = lock(&self.queue.inner);
        if g.has_dyn {
            let pos_ms = g.head_sample.saturating_mul(1000) / u64::from(SAMPLE_RATE_48K);
            g.pending_reconfigure = Some((mute_bed, atmos_pref, pos_ms));
        } else if mute_bed {
            // Tier 1 OEM Dolby -> Tier 2 OpenJOC Bed-Muted Mode: retain up to 30 ms of Tier 1 audio
            // so the 15 ms ramp in Binaural71Engine fades out the Tier 1 bed mix without clicks.
            const CROSSFADE_TAIL_FRAMES: usize = 1440;
            if g.full.len() > CROSSFADE_TAIL_FRAMES {
                g.full.truncate(CROSSFADE_TAIL_FRAMES);
            }
            let tail_len = g.full.len();
            g.dyn_only.clear();
            g.dyn_only.resize(tail_len, [0.0; 8]);
            g.has_dyn = true;
            g.generation = g.generation.saturating_add(1);
            let switch_sample = g.head_sample.saturating_add(tail_len as u64);
            let switch_pos_ms = switch_sample.saturating_mul(1000) / u64::from(SAMPLE_RATE_48K);
            g.pending_reconfigure = Some((true, atmos_pref, switch_pos_ms));
        }
        drop(g);
        self.queue.cv.notify_all();
        true
    }

    fn request_decoder_preference(
        &self,
        mute_bed: bool,
        atmos_pref: AtmosDecoderPreference,
    ) -> bool {
        let is_dolby = {
            let info = lock(&self.info);
            info.is_atmos_joc || info.dolby_status != DolbyDecodeStatusCode::NotDolby
        };
        if !is_dolby {
            return false;
        }
        let mut g = lock(&self.queue.inner);
        let pos_ms = g.head_sample.saturating_mul(1000) / u64::from(SAMPLE_RATE_48K);
        g.pending_reconfigure = Some((mute_bed, atmos_pref, pos_ms));
        drop(g);
        self.queue.cv.notify_all();
        true
    }

    fn set_looping(&self, looping: bool) {
        let mut g = lock(&self.queue.inner);
        g.looping = looping;
        self.queue.cv.notify_all();
    }
}

impl Drop for MediaSession {
    fn drop(&mut self) {
        self.queue.shutdown();
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

fn emit_track_info(sink: &Arc<dyn BinauralSink>, info: &MediaProbeInfo) {
    let dolby = info.dolby_status as i64;
    let ch = i64::from(info.effective_channels) & 0xFF;
    let sr = i64::from(info.native_sample_rate) & 0xFF_FFFF;
    let atmos_bit = if info.is_atmos_joc { 1i64 } else { 0i64 };
    let mute_bed_bit = if info.can_mute_bed { 1i64 } else { 0i64 };
    let b_packed = dolby | (ch << 8) | (sr << 16) | (atmos_bit << 40) | (mute_bed_bit << 41);

    sink.emit_event(BinauralEvent {
        kind: EV_TRACK_INFO,
        a: i64::from(info.selected_track_idx),
        b: b_packed,
        text: format!("{}\n{}", info.codec_label, info.decoder_name),
        payload: info.format_tracks_payload(),
    });
}

fn decode_thread_loop(
    decoder: &mut BinauralMediaDecoder,
    queue: &SharedMediaQueue,
    shared_info: &Arc<Mutex<MediaProbeInfo>>,
    sink: &Arc<dyn BinauralSink>,
) {
    let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        while !queue.stop.load(Ordering::Acquire) {
            let (pending_seek, pending_reconfigure) = {
                let mut g = lock(&queue.inner);
                (g.pending_seek_ms.take(), g.pending_reconfigure.take())
            };
            if let Some((mute_bed, atmos_pref, pos_ms)) = pending_reconfigure {
                match decoder.reconfigure_dolby(mute_bed, atmos_pref, pos_ms) {
                    Ok((changed, reopened_at_sample)) => {
                        let info = decoder.info().clone();
                        *lock(shared_info) = info.clone();
                        let mut g = lock(&queue.inner);
                        g.is_51_layout = info.is_51_layout;
                        g.has_dyn = info.can_mute_bed;
                        if let Some(landed_sample) = reopened_at_sample {
                            g.generation = g.generation.saturating_add(1);
                            g.full.clear();
                            g.dyn_only.clear();
                            g.eof = false;
                            g.head_sample = landed_sample;
                        }
                        drop(g);
                        if reopened_at_sample.is_some() {
                            lock(&queue.oamd).clear();
                        }
                        if changed {
                            emit_track_info(sink, &info);
                        }
                    }
                    Err(e) => {
                        sink.emit_event(BinauralEvent {
                            kind: EV_ERROR,
                            a: i64::from(e.code()),
                            b: 0,
                            text: e.to_string(),
                            payload: Vec::new(),
                        });
                    }
                }
            }
            if let Some(pos_ms) = pending_seek {
                match decoder.seek_ms(pos_ms) {
                    Ok(landed_sample) => {
                        let mut g = lock(&queue.inner);
                        if g.pending_seek_ms.is_none() {
                            g.full.clear();
                            g.dyn_only.clear();
                            g.eof = false;
                            g.head_sample = landed_sample;
                        }
                        drop(g);
                        lock(&queue.oamd).clear();
                    }
                    Err(e) => {
                        sink.emit_event(BinauralEvent {
                            kind: EV_ERROR,
                            a: i64::from(e.code()),
                            b: 0,
                            text: e.to_string(),
                            payload: Vec::new(),
                        });
                    }
                }
                continue;
            }

            // Wait for space in bounded queue.
            let (seek_gen, should_continue) = {
                let mut g = lock(&queue.inner);
                while (g.full.len() >= MEDIA_QUEUE_CAPACITY_FRAMES || g.eof)
                    && g.pending_seek_ms.is_none()
                    && g.pending_reconfigure.is_none()
                    && !queue.stop.load(Ordering::Acquire)
                {
                    if g.eof && g.looping {
                        break;
                    }
                    let res = queue
                        .cv
                        .wait_timeout(g, Duration::from_millis(50))
                        .unwrap_or_else(|p| p.into_inner());
                    g = res.0;
                }
                if queue.stop.load(Ordering::Acquire) {
                    return;
                }
                if g.pending_seek_ms.is_some() || g.pending_reconfigure.is_some() {
                    (g.generation, false)
                } else if g.eof && g.looping {
                    g.pending_seek_ms = Some(0);
                    (g.generation, false)
                } else {
                    (g.generation, true)
                }
            };
            if !should_continue {
                continue;
            }

            let blk = match decoder.next_block() {
                Ok(Some(b)) => b,
                Ok(None) => {
                    let looping = {
                        let mut g = lock(&queue.inner);
                        if g.looping {
                            g.pending_seek_ms = Some(0);
                            true
                        } else {
                            g.eof = true;
                            false
                        }
                    };
                    if looping {
                        let _ = decoder.seek_ms(0);
                        lock(&queue.oamd).clear();
                    }
                    continue;
                }
                Err(e) => {
                    let mut g = lock(&queue.inner);
                    g.failed = true;
                    g.eof = true;
                    drop(g);
                    sink.emit_event(BinauralEvent {
                        kind: EV_ERROR,
                        a: i64::from(e.code()),
                        b: 0,
                        text: e.to_string(),
                        payload: Vec::new(),
                    });
                    return;
                }
            };

            if !blk.oamd_updates.is_empty() {
                lock(&queue.oamd).push_updates(&blk.oamd_updates);
            }

            let mut g = lock(&queue.inner);
            if g.pending_seek_ms.is_some() || g.generation != seek_gen {
                // Seek superseded this block; drop it cleanly.
                continue;
            }
            if g.full.is_empty() {
                g.head_sample = blk.start_sample;
            }
            g.full.extend(blk.frames_full);
            if g.has_dyn {
                if let Some(dyn_frames) = blk.frames_dyn_only {
                    g.dyn_only.extend(dyn_frames);
                }
            }
            drop(g);
        }
    }));
    if r.is_err() {
        let mut g = lock(&queue.inner);
        g.failed = true;
        g.eof = true;
        drop(g);
        sink.emit_event(BinauralEvent {
            kind: EV_ERROR,
            a: i64::from(ERR_PANIC),
            b: 0,
            text: "decode thread panicked".to_owned(),
            payload: Vec::new(),
        });
    }
}

// ============================================================================
// Render Thread & Runtime Commands
// ============================================================================

enum RenderCmd {
    LoadPreparedPack(PreparedHrir),
    SetParams(BinauralParams),
    SetMuteBed(bool),
    SetAtmosDecoderPreference(AtmosDecoderPreference),
    SetTestSource {
        pattern: TestSourcePattern,
        trajectory: ObjectTrajectory,
        speed: f32,
        tone: u8,
        manual_x: f32,
        manual_y: f32,
    },
    TriggerPing(Speaker71),
    SetMediaSession(MediaSession),
    ClearMediaSource,
    Play,
    Pause,
    Resume,
    Stop,
    SeekMs(u64),
    SetLooping(bool),
    Shutdown,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum ActiveSourceKind {
    TestSynthetic,
    TestMovingObject,
    Media,
}

/// Complete native runtime for one `NativeBinauralEngine` handle.
pub struct BinauralRuntime {
    cmd_tx: Sender<RenderCmd>,
    render_thread: Option<JoinHandle<()>>,
    sink: Arc<dyn BinauralSink>,
    shared_telemetry: Arc<SharedTelemetry>,
    current_params: Mutex<BinauralParams>,
    current_atmos_pref: Mutex<AtmosDecoderPreference>,
    last_media_gen: AtomicU64,
}

impl BinauralRuntime {
    /// Starts the runtime using the default platform output (`AudioOut::open_channels(2)`).
    pub fn new(sink: Arc<dyn BinauralSink>) -> Result<Self> {
        Self::new_internal(
            sink,
            #[cfg(not(target_os = "android"))]
            None,
        )
    }

    /// Host-test constructor capturing rendered stereo PCM via [`PlaybackTap`].
    #[cfg(not(target_os = "android"))]
    pub fn new_with_tap(
        sink: Arc<dyn BinauralSink>,
        tap: Option<Arc<PlaybackTap>>,
    ) -> Result<Self> {
        Self::new_internal(sink, tap)
    }

    fn new_internal(
        sink: Arc<dyn BinauralSink>,
        #[cfg(not(target_os = "android"))] tap: Option<Arc<PlaybackTap>>,
    ) -> Result<Self> {
        let (cmd_tx, cmd_rx) = mpsc::channel::<RenderCmd>();
        let shared_telemetry = Arc::new(SharedTelemetry::default());
        let st_clone = shared_telemetry.clone();
        let sink_clone = sink.clone();

        let render_thread = std::thread::Builder::new()
            .name("binaural-ren".into())
            .spawn(move || {
                render_thread_main(
                    cmd_rx,
                    sink_clone,
                    st_clone,
                    #[cfg(not(target_os = "android"))]
                    tap,
                );
            })
            .map_err(|_| Error::Internal("binaural-ren thread spawn"))?;

        Ok(Self {
            cmd_tx,
            render_thread: Some(render_thread),
            sink,
            shared_telemetry,
            current_params: Mutex::new(BinauralParams::default()),
            current_atmos_pref: Mutex::new(AtmosDecoderPreference::default()),
            last_media_gen: AtomicU64::new(0),
        })
    }

    pub fn shared_telemetry(&self) -> Arc<SharedTelemetry> {
        self.shared_telemetry.clone()
    }

    pub fn load_hrir_pack(&self, id: &str, name: &str, wav_bytes: &[u8], order_hint: i32) -> i32 {
        let order = u8::try_from(order_hint)
            .ok()
            .and_then(HeSuViRightOrder::from_u8)
            .unwrap_or(HeSuViRightOrder::Auto);
        let pack = match parse_hrir_wav_bytes(wav_bytes, id, name, order) {
            Ok(p) => p,
            Err(msg) => {
                self.sink.emit_event(BinauralEvent {
                    kind: EV_ERROR,
                    a: i64::from(ERR_INVALID_ARG),
                    b: 0,
                    text: msg,
                    payload: Vec::new(),
                });
                return ERR_INVALID_ARG;
            }
        };

        let layout_code = pack.layout as i64;
        let orig_rate = i64::from(pack.original_sample_rate);
        let impulse_len = pack.impulse_length as i64;
        let sample_rate = i64::from(pack.sample_rate);

        let report = run_hrir_self_check(&pack);
        let prepared = prepare_hrir_pack(&pack, BLOCK_SIZE);

        if self
            .cmd_tx
            .send(RenderCmd::LoadPreparedPack(prepared))
            .is_err()
        {
            return ERR_INVALID_STATE;
        }

        self.sink.emit_event(BinauralEvent {
            kind: EV_PACK_LOADED,
            a: (layout_code & 0xFF) | ((orig_rate & 0xFFFF) << 8) | ((impulse_len & 0xFFFF) << 24),
            b: sample_rate,
            text: id.to_owned(),
            payload: Vec::new(),
        });

        let mut sc_payload = Vec::with_capacity(20);
        for v in [
            report.fl_left_right_db,
            report.fr_right_left_db,
            report.fl_right_crossfeed_rms,
            report.front_rear_difference_db,
            report.fc_center_balance_db,
        ] {
            sc_payload.extend_from_slice(&v.to_le_bytes());
        }
        let now_ms = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_millis() as i64)
            .unwrap_or(0);
        self.sink.emit_event(BinauralEvent {
            kind: EV_SELF_CHECK,
            a: if report.passed { 1 } else { 0 },
            b: now_ms,
            text: report.message,
            payload: sc_payload,
        });

        OK
    }

    #[allow(clippy::too_many_arguments)]
    pub fn set_params(
        &self,
        mode: i32,
        map51: i32,
        bypass: bool,
        mute_bed: bool,
        headroom_db: f32,
        lfe_gain_db: f32,
        ch_gains_8: [f32; 8],
        mute_mask: i32,
        solo_idx: i32,
        bass_boost_db: f32,
    ) -> i32 {
        let mode = u8::try_from(mode)
            .ok()
            .and_then(SpatialMode::from_u8)
            .unwrap_or(SpatialMode::Native71);
        let surround51_mapping = u8::try_from(map51)
            .ok()
            .and_then(Surround51Mapping::from_u8)
            .unwrap_or(Surround51Mapping::DualSpread);
        let solo_channel = if (0..=7).contains(&solo_idx) {
            Some(solo_idx as u8)
        } else {
            None
        };
        let params = BinauralParams {
            mode,
            bypass,
            mute_bed,
            surround51_mapping,
            headroom_db: if headroom_db.is_finite() {
                headroom_db.clamp(-24.0, 12.0)
            } else {
                -3.0
            },
            lfe_gain_db: if lfe_gain_db.is_finite() {
                lfe_gain_db.clamp(-24.0, 12.0)
            } else {
                0.0
            },
            channel_gains_db: ch_gains_8,
            mute_mask: (mute_mask & 0xFF) as u8,
            solo_channel,
            bass_boost_db: if bass_boost_db.is_finite() {
                bass_boost_db.clamp(0.0, MAX_BASS_BOOST_DB)
            } else {
                0.0
            },
            room_distance_model: true,
        };
        *lock(&self.current_params) = params.clone();
        if self.cmd_tx.send(RenderCmd::SetParams(params)).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn set_mute_bed(&self, mute_bed: bool) -> i32 {
        lock(&self.current_params).mute_bed = mute_bed;
        if self.cmd_tx.send(RenderCmd::SetMuteBed(mute_bed)).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn set_atmos_decoder_preference(&self, pref_code: i32) -> i32 {
        let Some(pref) = AtmosDecoderPreference::from_i32(pref_code) else {
            return ERR_INVALID_ARG;
        };
        *lock(&self.current_atmos_pref) = pref;
        if self
            .cmd_tx
            .send(RenderCmd::SetAtmosDecoderPreference(pref))
            .is_err()
        {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn open_media_file(
        &self,
        file: File,
        _display_name: Option<&str>,
        ext_hint: Option<&str>,
        requested_track_idx: i32,
    ) -> i32 {
        let mute_bed = lock(&self.current_params).mute_bed;
        let atmos_pref = *lock(&self.current_atmos_pref);
        let decoder = match BinauralMediaDecoder::open_file_with_preferences(
            file,
            ext_hint,
            requested_track_idx,
            mute_bed,
            atmos_pref,
        ) {
            Ok(d) => d,
            Err(e) => {
                let code = e.code();
                self.sink.emit_event(BinauralEvent {
                    kind: EV_ERROR,
                    a: i64::from(code),
                    b: 0,
                    text: e.to_string(),
                    payload: Vec::new(),
                });
                return code;
            }
        };

        let info = decoder.info().clone();
        let looping = true;
        let session = match MediaSession::start(decoder, looping, self.sink.clone()) {
            Ok(s) => s,
            Err(e) => {
                let code = e.code();
                self.sink.emit_event(BinauralEvent {
                    kind: EV_ERROR,
                    a: i64::from(code),
                    b: 0,
                    text: e.to_string(),
                    payload: Vec::new(),
                });
                return code;
            }
        };

        emit_track_info(&self.sink, &info);

        if self
            .cmd_tx
            .send(RenderCmd::SetMediaSession(session))
            .is_err()
        {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn clear_media_source(&self) -> i32 {
        if self.cmd_tx.send(RenderCmd::ClearMediaSource).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn set_test_source(
        &self,
        pattern_id: i32,
        trajectory_id: i32,
        speed: f32,
        tone_idx: i32,
        manual_x: f32,
        manual_y: f32,
    ) -> i32 {
        let pattern = u8::try_from(pattern_id)
            .ok()
            .and_then(TestSourcePattern::from_u8)
            .unwrap_or(TestSourcePattern::Walk71);
        let trajectory = u8::try_from(trajectory_id)
            .ok()
            .and_then(ObjectTrajectory::from_u8)
            .unwrap_or(ObjectTrajectory::Orbit360);
        let tone = u8::try_from(tone_idx).unwrap_or(0).min(2);
        if self
            .cmd_tx
            .send(RenderCmd::SetTestSource {
                pattern,
                trajectory,
                speed,
                tone,
                manual_x,
                manual_y,
            })
            .is_err()
        {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn trigger_ping(&self, speaker_idx: i32) -> i32 {
        let Some(sp) = u8::try_from(speaker_idx)
            .ok()
            .and_then(Speaker71::from_index)
        else {
            return ERR_INVALID_ARG;
        };
        if self.cmd_tx.send(RenderCmd::TriggerPing(sp)).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn play(&self) -> i32 {
        if self.cmd_tx.send(RenderCmd::Play).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn pause(&self) -> i32 {
        if self.cmd_tx.send(RenderCmd::Pause).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn resume(&self) -> i32 {
        if self.cmd_tx.send(RenderCmd::Resume).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn stop(&self) -> i32 {
        if self.cmd_tx.send(RenderCmd::Stop).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn seek_ms(&self, pos_ms: i64) -> i32 {
        let clamped = u64::try_from(pos_ms.max(0)).unwrap_or(0);
        let _ = self.last_media_gen.load(Ordering::Relaxed);
        if self.cmd_tx.send(RenderCmd::SeekMs(clamped)).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn set_looping(&self, looping: bool) -> i32 {
        if self.cmd_tx.send(RenderCmd::SetLooping(looping)).is_err() {
            return ERR_INVALID_STATE;
        }
        OK
    }

    pub fn shutdown(&mut self) {
        let _ = self.cmd_tx.send(RenderCmd::Shutdown);
        if let Some(t) = self.render_thread.take() {
            let t0 = Instant::now();
            while !t.is_finished() && t0.elapsed() < Duration::from_millis(1500) {
                std::thread::sleep(Duration::from_millis(5));
            }
            if t.is_finished() {
                let _ = t.join();
            }
        }
    }
}

impl Drop for BinauralRuntime {
    fn drop(&mut self) {
        self.shutdown();
    }
}

// ============================================================================
// Render Thread Loop
// ============================================================================

struct RenderState {
    dsp: Binaural71Engine,
    params: BinauralParams,
    atmos_pref: AtmosDecoderPreference,
    synth: Synthetic71TestSource,
    moving: MovingObjectTestSource,
    media: Option<MediaSession>,
    source_kind: ActiveSourceKind,
    playing: bool,
    paused: bool,
    looping: bool,
    played_samples: u64,
    last_media_diag_sample: u64,
    out: Option<AudioOut>,
    #[cfg(not(target_os = "android"))]
    tap: Option<Arc<PlaybackTap>>,
    // Pre-allocated scratch buffers (never reallocated in audio loop)
    full_ch: [Vec<f32>; NUM_71_CHANNELS],
    dyn_ch: [Vec<f32>; NUM_71_CHANNELS],
    out_left: Vec<f32>,
    out_right: Vec<f32>,
    interleaved: Vec<f32>,
    oamd_scratch: Vec<OamdObjectSample>,
    packed_objects_scratch: Vec<u8>,
}

impl RenderState {
    fn new(#[cfg(not(target_os = "android"))] tap: Option<Arc<PlaybackTap>>) -> Self {
        Self {
            dsp: Binaural71Engine::new(SAMPLE_RATE_48K, BLOCK_SIZE),
            params: BinauralParams::default(),
            atmos_pref: AtmosDecoderPreference::default(),
            synth: Synthetic71TestSource::new(SAMPLE_RATE_48K),
            moving: MovingObjectTestSource::new(SAMPLE_RATE_48K),
            media: None,
            source_kind: ActiveSourceKind::TestSynthetic,
            playing: false,
            paused: false,
            looping: true,
            played_samples: 0,
            last_media_diag_sample: 0,
            out: None,
            #[cfg(not(target_os = "android"))]
            tap,
            full_ch: core::array::from_fn(|_| vec![0.0f32; BLOCK_SIZE]),
            dyn_ch: core::array::from_fn(|_| vec![0.0f32; BLOCK_SIZE]),
            out_left: vec![0.0f32; BLOCK_SIZE],
            out_right: vec![0.0f32; BLOCK_SIZE],
            interleaved: vec![0.0f32; BLOCK_SIZE * 2],
            oamd_scratch: Vec::with_capacity(32),
            packed_objects_scratch: Vec::with_capacity(2 + MAX_PACKED_RECORDS * 24),
        }
    }

    fn open_output(&mut self, sink: &Arc<dyn BinauralSink>) {
        if self.out.is_some() {
            return;
        }
        #[cfg(target_os = "android")]
        let res = AudioOut::open_channels(2);
        #[cfg(not(target_os = "android"))]
        let res = AudioOut::open_channels_tapped(2, self.tap.clone());
        match res {
            Ok(out) => self.out = Some(out),
            Err(code) => {
                self.playing = false;
                self.paused = false;
                sink.emit_event(BinauralEvent {
                    kind: EV_ERROR,
                    a: i64::from(code),
                    b: 0,
                    text: format!("failed to open stereo audio output ({code})"),
                    payload: Vec::new(),
                });
            }
        }
    }

    fn close_output(&mut self) {
        self.out = None;
    }

    fn emit_state(&self, sink: &Arc<dyn BinauralSink>, status: &str) {
        let (can_mute_bed, is_atmos, duration_ms) =
            self.media.as_ref().map_or((false, false, 0), |m| {
                let info = lock(&m.info);
                (
                    info.can_mute_bed,
                    info.is_atmos_joc,
                    info.duration_ms as i64,
                )
            });
        let a = (if self.playing { 1 } else { 0 })
            | (if self.paused { 1 << 1 } else { 0 })
            | (if can_mute_bed { 1 << 2 } else { 0 })
            | (if is_atmos { 1 << 3 } else { 0 })
            | (if self.params.mute_bed { 1 << 4 } else { 0 });
        sink.emit_event(BinauralEvent {
            kind: EV_STATE,
            a,
            b: duration_ms,
            text: status.to_owned(),
            payload: Vec::new(),
        });
    }

    fn handle_cmd(&mut self, cmd: RenderCmd, sink: &Arc<dyn BinauralSink>) -> bool {
        match cmd {
            RenderCmd::LoadPreparedPack(prep) => {
                log::info!(
                    "Binaural LoadPreparedPack: id={} name={} parts={}",
                    prep.pack_meta().id,
                    prep.pack_meta().name,
                    prep.partitions(),
                );
                self.dsp.load_prepared_pack(prep);
            }
            RenderCmd::SetParams(p) => {
                let mute_changed = p.mute_bed != self.params.mute_bed;
                let mute_bed = p.mute_bed;
                log::info!(
                    "Binaural SetParams: mode={:?} bypass={} mute_bed={} headroom_db={} lfe_db={}",
                    p.mode,
                    p.bypass,
                    p.mute_bed,
                    p.headroom_db,
                    p.lfe_gain_db,
                );
                self.params = p.clone();
                self.dsp.set_params(p);
                if mute_changed {
                    if let Some(m) = self.media.as_ref() {
                        if m.request_mute_bed(mute_bed, self.atmos_pref) && !mute_bed {
                            self.dsp.trigger_crossfade();
                        }
                    }
                    self.emit_state(
                        sink,
                        if self.playing {
                            "playing"
                        } else if self.paused {
                            "paused"
                        } else {
                            "ready"
                        },
                    );
                }
            }
            RenderCmd::SetMuteBed(mute_bed) => {
                if self.params.mute_bed != mute_bed {
                    self.params.mute_bed = mute_bed;
                    self.dsp.set_params(self.params.clone());
                    if let Some(m) = self.media.as_ref() {
                        if m.request_mute_bed(mute_bed, self.atmos_pref) && !mute_bed {
                            self.dsp.trigger_crossfade();
                        }
                    }
                    self.emit_state(
                        sink,
                        if self.playing {
                            "playing"
                        } else if self.paused {
                            "paused"
                        } else {
                            "ready"
                        },
                    );
                }
            }
            RenderCmd::SetAtmosDecoderPreference(pref) => {
                if self.atmos_pref != pref {
                    self.atmos_pref = pref;
                    if let Some(m) = self.media.as_ref() {
                        if m.request_decoder_preference(self.params.mute_bed, pref)
                            && !self.params.mute_bed
                        {
                            self.dsp.trigger_crossfade();
                        }
                    }
                }
            }
            RenderCmd::SetTestSource {
                pattern,
                trajectory,
                speed,
                tone,
                manual_x,
                manual_y,
            } => {
                self.media = None;
                if pattern == TestSourcePattern::MovingObject {
                    self.source_kind = ActiveSourceKind::TestMovingObject;
                    self.moving.set_trajectory(trajectory);
                    self.moving.set_speed(speed);
                    self.moving.set_tone(tone);
                    self.moving.set_manual_position(manual_x, manual_y);
                } else {
                    self.source_kind = ActiveSourceKind::TestSynthetic;
                    self.synth.set_pattern(pattern);
                }
                self.played_samples = 0;
                self.emit_state(sink, if self.playing { "playing" } else { "ready" });
            }
            RenderCmd::TriggerPing(sp) => {
                self.dsp.trigger_ping(sp);
            }
            RenderCmd::SetMediaSession(session) => {
                {
                    let info = lock(&session.info);
                    log::info!(
                        "Binaural SetMediaSession: decoder={} codec={} sr={} ch={} is_51={} is_atmos={} can_mute_bed={} objs={}",
                        info.decoder_name,
                        info.codec_label,
                        info.native_sample_rate,
                        info.effective_channels,
                        info.is_51_layout,
                        info.is_atmos_joc,
                        info.can_mute_bed,
                        info.atmos_total_object_count,
                    );
                }
                session.set_looping(self.looping);
                self.media = Some(session);
                self.source_kind = ActiveSourceKind::Media;
                self.played_samples = 0;
                self.last_media_diag_sample = 0;
                self.dsp.reset_state();
                if self.playing && !self.paused {
                    self.close_output();
                    self.open_output(sink);
                }
                self.emit_state(sink, if self.playing { "playing" } else { "ready" });
            }
            RenderCmd::ClearMediaSource => {
                self.media = None;
                self.source_kind = ActiveSourceKind::TestSynthetic;
                self.played_samples = 0;
                self.dsp.reset_state();
                self.emit_state(sink, if self.playing { "playing" } else { "stopped" });
            }
            RenderCmd::Play => {
                self.playing = true;
                self.paused = false;
                self.open_output(sink);
                self.emit_state(sink, "playing");
            }
            RenderCmd::Pause => {
                if self.playing {
                    self.playing = false;
                    self.paused = true;
                    self.close_output();
                    self.emit_state(sink, "paused");
                }
            }
            RenderCmd::Resume => {
                if !self.playing {
                    self.playing = true;
                    self.paused = false;
                    self.open_output(sink);
                    self.emit_state(sink, "playing");
                }
            }
            RenderCmd::Stop => {
                self.playing = false;
                self.paused = false;
                self.close_output();
                self.dsp.reset_state();
                self.synth.reset();
                self.moving.reset();
                if let Some(m) = self.media.as_ref() {
                    m.request_seek(0);
                }
                self.played_samples = 0;
                self.emit_state(sink, "stopped");
            }
            RenderCmd::SeekMs(pos_ms) => {
                if let Some(m) = self.media.as_ref() {
                    m.request_seek(pos_ms);
                    self.played_samples = pos_ms.saturating_mul(u64::from(SAMPLE_RATE_48K)) / 1000;
                    self.dsp.reset_state();
                    if self.playing && !self.paused {
                        self.close_output();
                        self.open_output(sink);
                    }
                }
            }
            RenderCmd::SetLooping(looping) => {
                self.looping = looping;
                if let Some(m) = self.media.as_ref() {
                    m.set_looping(looping);
                }
            }
            RenderCmd::Shutdown => {
                self.playing = false;
                self.paused = false;
                self.close_output();
                self.media = None;
                return false;
            }
        }
        true
    }

    /// Renders one `BLOCK_SIZE` (256-frame) block and pushes it to `AudioOut`.
    /// Returns `true` if a block was rendered, `false` if waiting on ring or media.
    fn step_render(&mut self, sink: &Arc<dyn BinauralSink>, shared_tel: &SharedTelemetry) -> bool {
        let Some(out) = self.out.as_ref() else {
            return false;
        };
        if out.is_disconnected() {
            self.close_output();
            self.open_output(sink);
            return false;
        }
        let ring_cap_frames = out.ring.capacity() / 2;
        if out.ring_frames() + BLOCK_SIZE > ring_cap_frames.min(1536) {
            return false;
        }

        let mut has_dyn_override = false;
        let mut media_eof_done = false;
        let mut synthetic_point: Option<SpatialPoint> = None;

        match self.source_kind {
            ActiveSourceKind::TestSynthetic => {
                let [c0, c1, c2, c3, c4, c5, c6, c7] = &mut self.full_ch;
                self.synth
                    .next_block([c0, c1, c2, c3, c4, c5, c6, c7], BLOCK_SIZE);
            }
            ActiveSourceKind::TestMovingObject => {
                let [c0, c1, c2, c3, c4, c5, c6, c7] = &mut self.full_ch;
                self.moving
                    .next_block([c0, c1, c2, c3, c4, c5, c6, c7], BLOCK_SIZE);
                synthetic_point = Some(self.moving.current_point());
            }
            ActiveSourceKind::Media => {
                if let Some(m) = self.media.as_ref() {
                    let map51 = self.params.surround51_mapping;
                    let mut g = lock(&m.queue.inner);
                    let is_51 = g.is_51_layout;
                    let avail = g.full.len().min(BLOCK_SIZE);
                    if avail == 0 {
                        if g.eof {
                            media_eof_done = true;
                        } else if out.ring_frames() >= BLOCK_SIZE {
                            // Still have buffered audio; let decode thread deliver first frames.
                            drop(g);
                            return false;
                        } else {
                            // Decoder still priming; fill silence briefly to prevent underrun.
                            for ch in &mut self.full_ch {
                                ch.fill(0.0);
                            }
                        }
                    } else {
                        self.played_samples = g.head_sample;
                        let mut i = 0usize;
                        while i < avail {
                            if let Some(f) = g.full.pop_front() {
                                let mapped = if is_51 {
                                    map_51_to_71(&[f[0], f[1], f[2], f[3], f[6], f[7]], map51)
                                } else {
                                    f
                                };
                                for (ch_idx, &val) in mapped.iter().enumerate() {
                                    self.full_ch[ch_idx][i] = val;
                                }
                                g.head_sample = g.head_sample.saturating_add(1);
                            }
                            if g.has_dyn {
                                if let Some(df) = g.dyn_only.pop_front() {
                                    for (ch_idx, &val) in df.iter().enumerate() {
                                        self.dyn_ch[ch_idx][i] = val;
                                    }
                                    has_dyn_override = true;
                                }
                            }
                            i += 1;
                        }
                        if i < BLOCK_SIZE {
                            for ch in &mut self.full_ch {
                                ch[i..BLOCK_SIZE].fill(0.0);
                            }
                            if has_dyn_override {
                                for ch in &mut self.dyn_ch {
                                    ch[i..BLOCK_SIZE].fill(0.0);
                                }
                            }
                        }
                    }
                    drop(g);
                    m.queue.cv.notify_all();
                } else {
                    for ch in &mut self.full_ch {
                        ch.fill(0.0);
                    }
                }
            }
        }

        if media_eof_done {
            self.playing = false;
            self.paused = false;
            self.close_output();
            self.dsp.reset_state();
            if let Some(m) = self.media.as_ref() {
                m.request_seek(0);
            }
            self.played_samples = 0;
            self.emit_state(sink, "stopped");
            self.publish_telemetry(shared_tel, None);
            return false;
        }

        let in_refs: [&[f32]; NUM_71_CHANNELS] = [
            &self.full_ch[0],
            &self.full_ch[1],
            &self.full_ch[2],
            &self.full_ch[3],
            &self.full_ch[4],
            &self.full_ch[5],
            &self.full_ch[6],
            &self.full_ch[7],
        ];
        let dyn_refs: Option<[&[f32]; NUM_71_CHANNELS]> = if has_dyn_override {
            Some([
                &self.dyn_ch[0],
                &self.dyn_ch[1],
                &self.dyn_ch[2],
                &self.dyn_ch[3],
                &self.dyn_ch[4],
                &self.dyn_ch[5],
                &self.dyn_ch[6],
                &self.dyn_ch[7],
            ])
        } else {
            None
        };

        self.dsp
            .process_block(in_refs, dyn_refs, &mut self.out_left, &mut self.out_right);

        if matches!(self.source_kind, ActiveSourceKind::Media)
            && self
                .played_samples
                .saturating_sub(self.last_media_diag_sample)
                >= 96_000
        {
            self.last_media_diag_sample = self.played_samples;
            let mut in_rms = [0.0f32; NUM_71_CHANNELS];
            for ch in 0..NUM_71_CHANNELS {
                let sq: f32 = self.full_ch[ch].iter().map(|s| s * s).sum();
                in_rms[ch] = (sq / (BLOCK_SIZE as f32)).sqrt();
            }
            let out_l_rms =
                (self.out_left.iter().map(|s| s * s).sum::<f32>() / (BLOCK_SIZE as f32)).sqrt();
            let out_r_rms =
                (self.out_right.iter().map(|s| s * s).sum::<f32>() / (BLOCK_SIZE as f32)).sqrt();
            let oamd_ok = self
                .media
                .as_ref()
                .is_some_and(|m| m.queue.oamd.try_lock().is_ok_and(|o| o.has_data));
            log::debug!(
                "Binaural MediaDiag t={}ms mode={:?} bypass={} mute_bed={} oamd_data={oamd_ok} in_rms={in_rms:.4?} out_lr=({out_l_rms:.4}, {out_r_rms:.4})",
                self.played_samples * 1000 / u64::from(SAMPLE_RATE_48K),
                self.params.mode,
                self.params.bypass,
                self.params.mute_bed,
            );
        }

        for (i, (&l, &r)) in self.out_left.iter().zip(self.out_right.iter()).enumerate() {
            self.interleaved[i * 2] = l;
            self.interleaved[i * 2 + 1] = r;
        }
        if let Some(out) = self.out.as_ref() {
            out.ring.push(&self.interleaved);
        }

        self.publish_telemetry(shared_tel, synthetic_point);
        true
    }

    fn publish_telemetry(
        &mut self,
        shared_tel: &SharedTelemetry,
        synthetic_point: Option<SpatialPoint>,
    ) {
        let ring_frames = self.out.as_ref().map_or(0, |o| o.ring_frames());
        let burst_frames = self.out.as_ref().map_or(96, |o| o.burst_frames());
        let latency_ms = (ring_frames + burst_frames) as f32 / 48.0;
        let underruns = self
            .out
            .as_ref()
            .map_or(0, |o| o.counters.silence_frames.load(Ordering::Relaxed));

        // Sample OAMD timeline at the sample position actually reaching the listener's ears.
        let heard_sample = self.played_samples.saturating_sub(ring_frames as u64);
        self.oamd_scratch.clear();
        let mut tracking_source_code = 2.0f32; // CHANNEL_ESTIMATE
        let mut atmos_total_obj_count = 0.0f32;
        if let Some(m) = self.media.as_ref() {
            if let Ok(info) = m.info.try_lock() {
                atmos_total_obj_count = f32::from(info.atmos_total_object_count);
            }
            if let Ok(oamd_tl) = m.queue.oamd.try_lock() {
                if oamd_tl.has_data {
                    oamd_tl.sample_at(heard_sample, &mut self.oamd_scratch);
                    if !self.oamd_scratch.is_empty() {
                        tracking_source_code = 0.0; // REAL_ATMOS_OAMD
                    }
                }
            }
        }
        if synthetic_point.is_some() {
            tracking_source_code = 1.0; // MANUAL_SYNTHETIC
        }

        let dsp_tel: &BinauralTelemetry = self.dsp.telemetry();
        let mut scalars = [0.0f32; TELEMETRY_SCALAR_COUNT];
        scalars[0] = dsp_tel.left_rms_db;
        scalars[1] = dsp_tel.right_rms_db;
        scalars[2] = dsp_tel.left_peak_db;
        scalars[3] = dsp_tel.right_peak_db;
        scalars[4] = dsp_tel.ild_db;
        scalars[5..13].copy_from_slice(&dsp_tel.channel_rms_db);
        scalars[13..21].copy_from_slice(&dsp_tel.channel_gains_linear);

        let tracked = if let Some(pt) = synthetic_point {
            pt
        } else if !self.oamd_scratch.is_empty() {
            // Compute energy-weighted centroid of active OAMD objects mapped to room [-1..1].
            let mut sum_w = 0.0f32;
            let mut sum_x = 0.0f32;
            let mut sum_y = 0.0f32;
            for o in &self.oamd_scratch {
                if o.active {
                    let w = 10.0_f32.powf((o.gain_db.clamp(-60.0, 12.0)) / 20.0);
                    let rx = (o.x - 0.5) * 2.0;
                    let ry = (0.5 - o.y) * 2.0;
                    sum_w += w;
                    sum_x += rx * w;
                    sum_y += ry * w;
                }
            }
            if sum_w > 1e-6 {
                SpatialPoint {
                    x: (sum_x / sum_w).clamp(-1.0, 1.0),
                    y: (sum_y / sum_w).clamp(-1.0, 1.0),
                    active: true,
                }
            } else {
                dsp_tel.tracked_object
            }
        } else {
            dsp_tel.tracked_object
        };

        scalars[21] = tracked.x;
        scalars[22] = tracked.y;
        scalars[23] = if tracked.active { 1.0 } else { 0.0 };
        scalars[24] = dsp_tel.lfe_pulse_level;
        scalars[25] = f32::from(dsp_tel.active_speaker_mask);
        scalars[26] = f32::from(dsp_tel.moving_object_mask);
        scalars[27] = dsp_tel.pinged_speaker.map_or(-1.0, f32::from);
        scalars[28] = self
            .media
            .as_ref()
            .and_then(|m| m.info.try_lock().ok().map(|i| i.effective_channels as f32))
            .unwrap_or(8.0);
        scalars[29] = latency_ms;
        scalars[30] = if dsp_tel.mute_bed_active { 1.0 } else { 0.0 };
        scalars[31] = tracking_source_code;
        scalars[32] = atmos_total_obj_count;
        scalars[33] = f32::from(dsp_tel.active_band_count);
        scalars[34] = (heard_sample * 1000 / u64::from(SAMPLE_RATE_48K)) as f32;
        scalars[35] = self
            .media
            .as_ref()
            .and_then(|m| m.info.try_lock().ok().map(|i| i.duration_ms as f32))
            .unwrap_or(0.0);
        scalars[36] = if self.playing { 1.0 } else { 0.0 };
        scalars[37] = if self.paused { 1.0 } else { 0.0 };
        scalars[38] = underruns as f32;

        // Pack binary object records (`[recordType: u8, count: u8]` + N * 24 bytes).
        self.packed_objects_scratch.clear();
        if !self.oamd_scratch.is_empty() {
            let count = self.oamd_scratch.len().min(MAX_PACKED_RECORDS);
            self.packed_objects_scratch.push(RECORD_TYPE_ATMOS_OAMD);
            self.packed_objects_scratch.push(count as u8);
            for o in self.oamd_scratch.iter().take(count) {
                // Flags: bit 0 active, bit 1 bed element, bit 2 static object.
                let flags = i32::from(o.active)
                    | match o.kind {
                        OamdElementKind::Bed => 2,
                        OamdElementKind::StaticObject => 4,
                        OamdElementKind::DynamicObject => 0,
                    };
                self.packed_objects_scratch
                    .extend_from_slice(&o.object_id.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&flags.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&o.x.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&o.y.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&o.z.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&o.gain_db.to_le_bytes());
            }
        } else {
            let count = dsp_tel.objects.len().min(MAX_PACKED_RECORDS);
            self.packed_objects_scratch.push(RECORD_TYPE_ACOUSTIC_BAND);
            self.packed_objects_scratch.push(count as u8);
            for obj in dsp_tel.objects.iter().take(count) {
                let band_code = i32::from(obj.band);
                let flags = if obj.active { 1i32 } else { 0 };
                self.packed_objects_scratch
                    .extend_from_slice(&band_code.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&flags.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&obj.x.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&obj.y.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&obj.energy_db.to_le_bytes());
                self.packed_objects_scratch
                    .extend_from_slice(&obj.confidence.to_le_bytes());
            }
        }

        // Non-blocking try_lock publish so render thread NEVER blocks on UI/JNI.
        if let Ok(mut guard) = shared_tel.latest.try_lock() {
            guard.scalars = scalars;
            guard.packed_objects.clear();
            guard
                .packed_objects
                .extend_from_slice(&self.packed_objects_scratch);
        }
        shared_tel
            .active
            .store(self.playing && !self.paused, Ordering::Release);
    }
}

fn render_thread_main(
    cmd_rx: Receiver<RenderCmd>,
    sink: Arc<dyn BinauralSink>,
    shared_tel: Arc<SharedTelemetry>,
    #[cfg(not(target_os = "android"))] tap: Option<Arc<PlaybackTap>>,
) {
    let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let mut state = RenderState::new(
            #[cfg(not(target_os = "android"))]
            tap,
        );
        loop {
            if state.playing && !state.paused {
                while let Ok(cmd) = cmd_rx.try_recv() {
                    if !state.handle_cmd(cmd, &sink) {
                        return;
                    }
                }
                if !state.playing || state.paused {
                    continue;
                }
                if !state.step_render(&sink, &shared_tel) {
                    std::thread::sleep(Duration::from_millis(2));
                }
            } else {
                match cmd_rx.recv() {
                    Ok(cmd) => {
                        if !state.handle_cmd(cmd, &sink) {
                            return;
                        }
                        state.publish_telemetry(&shared_tel, None);
                    }
                    Err(_) => return,
                }
            }
        }
    }));
    if r.is_err() {
        sink.emit_event(BinauralEvent {
            kind: EV_ERROR,
            a: i64::from(ERR_PANIC),
            b: 0,
            text: "binaural render thread panicked".to_owned(),
            payload: Vec::new(),
        });
    }
}
