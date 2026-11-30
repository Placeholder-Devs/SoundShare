//! PipeWire adapter (feature `pipewire`, SPEC §18): the 6-channel virtual sink
//! `soundshare_surround` (`media.class = Audio/Sink`, FL FR FC LFE RL RR, 48 kHz, F32) whose
//! process callback hands `(frames_received_before_this_buffer, pw_time.now, PCM)` to the engine
//! (§8.7), and the optional `--local-output` mono playback stream for the D10 local LFE.
//!
//! Lifecycle: everything lives on one dedicated thread that owns the PipeWire main loop. The
//! returned [`PwHandle`] is the drop guard: dropping it (normal exit, SIGINT/SIGTERM path, or a
//! panic unwinding `main`) quits the loop and destroys both streams, which removes the sink node.
//! If the process dies outright, the PipeWire server removes the client's nodes itself. The
//! user's default sink is never changed.
//!
//! Uses `pipewire` 0.9 (SPEC §15.2, D19: 0.8 does not compile against libpipewire 1.6 headers).

use std::sync::mpsc::{sync_channel, SyncSender};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;

use pipewire as pw;
use pw::properties::properties;
use pw::spa;
use pw::spa::pod::Pod;
use pw::spa::sys as spa_sys;

use crate::lfe_out::LfeScheduler;

/// The sink's node name (SPEC §18).
pub const SINK_NODE_NAME: &str = "soundshare_surround";
/// The local LFE playback node name.
pub const LFE_NODE_NAME: &str = "soundshare_surround_lfe";

/// What to create.
pub struct PwOptions {
    /// Create the 6-channel virtual sink (capture source).
    pub sink: bool,
    /// Create the local LFE playback stream fed from this scheduler (`--local-output`).
    pub local_lfe: Option<Arc<Mutex<LfeScheduler>>>,
}

/// Captured buffer: `(frames received before this buffer, pw_time.now ns, interleaved F32)`.
pub type CaptureChunk = (u64, i64, Vec<f32>);

/// Drop guard for the PipeWire thread.
pub struct PwHandle {
    quit: Option<pw::channel::Sender<()>>,
    thread: Option<JoinHandle<()>>,
}

impl PwHandle {
    /// Quits the loop and waits until both streams are destroyed.
    pub fn stop(&mut self) {
        if let Some(q) = self.quit.take() {
            let _ = q.send(());
        }
        if let Some(t) = self.thread.take() {
            let _ = t.join();
        }
    }
}

impl Drop for PwHandle {
    fn drop(&mut self) {
        self.stop();
    }
}

fn format_pod(channels: u32, positions: &[u32]) -> Result<Vec<u8>, String> {
    let mut info = spa::param::audio::AudioInfoRaw::new();
    info.set_format(spa::param::audio::AudioFormat::F32LE);
    info.set_rate(48_000);
    info.set_channels(channels);
    let mut pos = [0u32; spa::param::audio::MAX_CHANNELS];
    for (d, s) in pos.iter_mut().zip(positions) {
        *d = *s;
    }
    info.set_position(pos);
    let obj = spa::pod::Object {
        type_: spa_sys::SPA_TYPE_OBJECT_Format,
        id: spa_sys::SPA_PARAM_EnumFormat,
        properties: info.into(),
    };
    spa::pod::serialize::PodSerializer::serialize(
        std::io::Cursor::new(Vec::new()),
        &spa::pod::Value::Object(obj),
    )
    .map(|(c, _)| c.into_inner())
    .map_err(|e| format!("format pod: {e:?}"))
}

/// `pw_stream_get_time_n` (pipewire-rs has no safe wrapper for it).
fn stream_time(stream: &pw::stream::Stream) -> Option<pw::sys::pw_time> {
    // SAFETY: `pw_time` is plain old data; the stream pointer is valid for the callback's
    // duration and the exact struct size is passed, as the API requires.
    unsafe {
        let mut t: pw::sys::pw_time = std::mem::zeroed();
        let rc = pw::sys::pw_stream_get_time_n(
            stream.as_raw_ptr(),
            &mut t,
            std::mem::size_of::<pw::sys::pw_time>(),
        );
        (rc == 0).then_some(t)
    }
}

/// Forces a volume-type control back to unity (SPEC §18: the bit-exact path needs gain 1.0).
fn force_unity(stream: &pw::stream::Stream, id: u32, ctrl: *const pw::sys::pw_stream_control) {
    if ctrl.is_null() {
        return;
    }
    // SAFETY: PipeWire passes a valid control description for the callback's duration;
    // `values` points to `n_values` floats.
    let (vals, unity): (Vec<f32>, f32) = unsafe {
        let c = &*ctrl;
        let n = c.n_values as usize;
        let v = if c.values.is_null() || n == 0 {
            Vec::new()
        } else {
            std::slice::from_raw_parts(c.values, n).to_vec()
        };
        (
            v,
            if id == spa_sys::SPA_PROP_mute {
                0.0
            } else {
                1.0
            },
        )
    };
    if vals.iter().any(|v| (*v - unity).abs() > 1e-6) {
        log::warn!(
            "sink volume/mute changed (control {id}: {vals:?}); forcing unity gain, the bit-exact \
             path requires it"
        );
        eprintln!(
            "warning: soundshare_surround volume changed; reset to 100 % (unity gain is required)"
        );
        let _ = stream.set_control(id, &vec![unity; vals.len().max(1)]);
    }
}

/// Starts the PipeWire thread. Returns once both streams are connected (or with the error).
pub fn start(opts: PwOptions, capture_tx: SyncSender<CaptureChunk>) -> Result<PwHandle, String> {
    let (ready_tx, ready_rx) = sync_channel::<Result<pw::channel::Sender<()>, String>>(1);
    let thread = std::thread::Builder::new()
        .name("ss51-pipewire".into())
        .spawn(move || {
            if let Err(e) = run(opts, capture_tx, &ready_tx) {
                let _ = ready_tx.send(Err(e));
            }
        })
        .map_err(|e| e.to_string())?;
    match ready_rx.recv() {
        Ok(Ok(quit)) => Ok(PwHandle {
            quit: Some(quit),
            thread: Some(thread),
        }),
        Ok(Err(e)) => {
            let _ = thread.join();
            Err(format!("PipeWire: {e}"))
        }
        Err(_) => {
            let _ = thread.join();
            Err("PipeWire thread exited".into())
        }
    }
}

struct SinkData {
    frames: u64,
    channels: usize,
    tx: SyncSender<CaptureChunk>,
    dropped: u64,
}

fn run(
    opts: PwOptions,
    capture_tx: SyncSender<CaptureChunk>,
    ready: &SyncSender<Result<pw::channel::Sender<()>, String>>,
) -> Result<(), String> {
    pw::init();
    let e = |x: pw::Error| x.to_string();
    let mainloop = pw::main_loop::MainLoopRc::new(None).map_err(e)?;
    let context = pw::context::ContextRc::new(&mainloop, None).map_err(e)?;
    let core = context.connect_rc(None).map_err(e)?;
    let (quit_tx, quit_rx) = pw::channel::channel::<()>();
    let ml = mainloop.clone();
    let _quit = quit_rx.attach(mainloop.loop_(), move |()| ml.quit());

    // ---- 6-channel virtual sink (capture side) ----
    let sink = if opts.sink {
        let stream = pw::stream::StreamBox::new(
            &core,
            SINK_NODE_NAME,
            properties! {
                *pw::keys::MEDIA_TYPE => "Audio",
                *pw::keys::MEDIA_CATEGORY => "Capture",
                *pw::keys::MEDIA_CLASS => "Audio/Sink",
                *pw::keys::NODE_NAME => SINK_NODE_NAME,
                *pw::keys::NODE_DESCRIPTION => "SoundShare 5.1 Surround",
                *pw::keys::AUDIO_CHANNELS => "6",
                "audio.position" => "[ FL FR FC LFE RL RR ]",
                "audio.rate" => "48000",
                "node.always-process" => "true",
                "stream.dont-remix" => "true",
            },
        )
        .map_err(e)?;
        let data = SinkData {
            frames: 0,
            channels: 6,
            tx: capture_tx,
            dropped: 0,
        };
        let listener = stream
            .add_local_listener_with_user_data(data)
            .control_info(|stream, _d, id, ctrl| {
                if id == spa_sys::SPA_PROP_volume
                    || id == spa_sys::SPA_PROP_channelVolumes
                    || id == spa_sys::SPA_PROP_mute
                {
                    force_unity(stream, id, ctrl);
                }
            })
            .process(|stream, d| {
                let now = stream_time(stream).map(|t| t.now);
                let Some(mut buf) = stream.dequeue_buffer() else {
                    return;
                };
                let datas = buf.datas_mut();
                let Some(data) = datas.first_mut() else {
                    return;
                };
                let size = data.chunk().size() as usize;
                let offset = data.chunk().offset() as usize;
                let Some(bytes) = data.data() else {
                    return;
                };
                let end = offset.saturating_add(size).min(bytes.len());
                let bytes = &bytes[offset.min(end)..end];
                let frame_bytes = 4 * d.channels;
                let n = bytes.len() / frame_bytes;
                if n == 0 {
                    return;
                }
                let mut v = Vec::with_capacity(n * d.channels);
                for s in bytes[..n * frame_bytes].chunks_exact(4) {
                    v.push(f32::from_le_bytes([s[0], s[1], s[2], s[3]]));
                }
                let before = d.frames;
                d.frames += n as u64;
                // §8.7 / §18: observe(frames_received_before_this_buffer, pw_time.now).
                let ts = now.unwrap_or_else(crate::sys::mono_ns);
                if d.tx.try_send((before, ts, v)).is_err() {
                    d.dropped += 1;
                }
            })
            .register()
            .map_err(e)?;
        let pod = format_pod(
            6,
            &[
                spa_sys::SPA_AUDIO_CHANNEL_FL,
                spa_sys::SPA_AUDIO_CHANNEL_FR,
                spa_sys::SPA_AUDIO_CHANNEL_FC,
                spa_sys::SPA_AUDIO_CHANNEL_LFE,
                spa_sys::SPA_AUDIO_CHANNEL_RL,
                spa_sys::SPA_AUDIO_CHANNEL_RR,
            ],
        )?;
        let mut params = [Pod::from_bytes(&pod).ok_or("format pod")?];
        stream
            .connect(
                spa::utils::Direction::Input,
                None,
                pw::stream::StreamFlags::MAP_BUFFERS | pw::stream::StreamFlags::RT_PROCESS,
                &mut params,
            )
            .map_err(e)?;
        Some((stream, listener))
    } else {
        None
    };

    // ---- D10 local LFE playback on the default sink ----
    let lfe = if let Some(sched) = opts.local_lfe {
        let stream = pw::stream::StreamBox::new(
            &core,
            LFE_NODE_NAME,
            properties! {
                *pw::keys::MEDIA_TYPE => "Audio",
                *pw::keys::MEDIA_CATEGORY => "Playback",
                *pw::keys::MEDIA_ROLE => "Music",
                *pw::keys::NODE_NAME => LFE_NODE_NAME,
                *pw::keys::NODE_DESCRIPTION => "SoundShare local LFE",
                *pw::keys::AUDIO_CHANNELS => "1",
            },
        )
        .map_err(e)?;
        let listener = stream
            .add_local_listener_with_user_data((sched, Vec::<f32>::new()))
            .process(|stream, (sched, scratch)| {
                let t = stream_time(stream);
                let Some(mut buf) = stream.dequeue_buffer() else {
                    return;
                };
                // pw_time.size: samples the resampler requested for this quantum (since 1.1.0).
                let requested = t.as_ref().map_or(0, |t| t.size as usize);
                let datas = buf.datas_mut();
                let Some(data) = datas.first_mut() else {
                    return;
                };
                let n = {
                    let Some(bytes) = data.data() else { return };
                    let cap = bytes.len() / 4;
                    let n = if requested > 0 {
                        requested.min(cap)
                    } else {
                        cap
                    };
                    scratch.resize(n, 0.0);
                    // Presentation time of this buffer's first sample on host CLOCK_MONOTONIC.
                    let play_us = t
                        .as_ref()
                        .map_or(crate::sys::mono_ns() as f64 / 1000.0, |t| {
                            let delay = (t.delay as f64 + t.buffered as f64)
                                * f64::from(t.rate.num.max(1))
                                / f64::from(t.rate.denom.max(1));
                            t.now as f64 / 1000.0 + delay * 1e6
                        });
                    match sched.try_lock() {
                        Ok(mut s) => s.render(scratch, play_us),
                        Err(_) => scratch.iter_mut().for_each(|v| *v = 0.0),
                    }
                    for (dst, v) in bytes.chunks_exact_mut(4).zip(scratch.iter()) {
                        dst.copy_from_slice(&v.to_le_bytes());
                    }
                    n
                };
                let chunk = data.chunk_mut();
                *chunk.offset_mut() = 0;
                *chunk.stride_mut() = 4;
                *chunk.size_mut() = (n * 4) as u32;
            })
            .register()
            .map_err(e)?;
        let pod = format_pod(1, &[spa_sys::SPA_AUDIO_CHANNEL_MONO])?;
        let mut params = [Pod::from_bytes(&pod).ok_or("format pod")?];
        stream
            .connect(
                spa::utils::Direction::Output,
                None,
                pw::stream::StreamFlags::AUTOCONNECT
                    | pw::stream::StreamFlags::MAP_BUFFERS
                    | pw::stream::StreamFlags::RT_PROCESS,
                &mut params,
            )
            .map_err(e)?;
        Some((stream, listener))
    } else {
        None
    };

    ready
        .send(Ok(quit_tx))
        .map_err(|_| "caller gone".to_string())?;
    mainloop.run();
    // Destroy the streams (and so the sink node) before the loop goes away.
    drop(lfe);
    drop(sink);
    Ok(())
}
