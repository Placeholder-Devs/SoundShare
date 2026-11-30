# SoundShare File Share Sync v2 (FS2): Design for Approval

| Field | Value |
|---|---|
| Status | **APPROVED 2026-11-30 and IMPLEMENTED** (see §10 "As built" for where the code differs from this design). Device testing pending. |
| Phase | 4, Step 0 |
| Date | 2026-11-29 |
| Baseline | the working tree after the 5.1 Surround build (`docs/SURROUND_SPEC.md` v1.1 rev 13b); legacy File Share code as below |
| Owner | surround-architect (only this agent edits this file) |
| Related | `docs/SURROUND_SPEC.md`: §5 SPAKE2, §6 envelope, §10 clock, §11 PLL (D15), §11.2.4 step gate, §11.2.5 offset steps (D22), §11.1 clamp (D23), §1.4 legacy edits; `AUDIT.md` #1-#5, #7 |

**Goal.** Bring the existing File Share mode to the surround system's inter-device accuracy: about **±250 µs** (95th percentile) between devices. It uses the soundshare-core sync engine: Min-RTT Kalman clock, seeded drift PLL and sample-accurate scheduling via AAudio timestamps. There is **no pitch nudging and no corrective seeking**. The queue, file transfer, UI, lyrics and notifications behave as today. This phase deliberately breaks legacy isolation, for **File Share only**.

All file:line references are to the current working tree. `MA` = `app/src/main/java/com/example/soundshare/MainActivity.java`, and `FSF` = `FileShareFragment.java` in the same package.

---

## 1. Current state (reconnaissance)

### 1.1 Components and ownership
| Concern | Where | Notes |
|---|---|---|
| Ports and opcodes | `MA:129-146` | TCP 5006 `SYNC_CTRL_PORT` control; 5005 declared but unused; UDP 5007 discovery; opcodes `0x30`-`0x3D`, with `0x36` = FILE_READY and no `0x35` |
| Peer object | `MA:4943-4966`, list `MA:4968` | `clockOffset` in ms per peer; `initialized` set on INIT (FIX_PLAN #26). **No connection cap** (AUDIT #4) |
| Start host / join | `MA:4976-5008` | `activeOtherMode("File Share")` gate; host starts discovery (`MA:4987`), the control server and the FGS `AudioReceiveService` `MODE_FILESHARE` (`MA:3811`) |
| Mutual exclusion | `MA:1002-1012` | already includes File Share and Surround (E2) |
| Lifecycle | `MA:~1623` (`onDestroy` → `stopFileShare`) | session owned by the Activity; the FGS only keeps the process alive (AUDIT #5) |
| Stereo mode | `MA:5016-5032` | `MediaPlayer.setVolume(1,0)` / `(0,1)`: per-device left or right speaker |
| UI callbacks | `FSF:42-59` | host, join, stop, scan, pick, play/pause, seek, next/prev, select, remove, move, download, save, stereo mode, copy IP |
| Seek bar | `FSF:307-325` | `onSyncSeek(progress)` on release |
| Lyrics display | `FSF:464-500`, `LyricsHelper.java:39-70` | driven by `updatePlayback(posMs, …)` from a 50 ms UI loop. `ParsedLyrics.getCurrentLineIndex(posMs)`; LRC/LRCLIB/lyrics.ovh sources (`LyricsHelper.java:89-250`) |
| Notification and media session | `FileShareNotificationHelper.java:28-31, 69-113, 163-175` | broadcasts `FILE_PLAY_PAUSE`/`NEXT`/`PREV`/`STOP` → `MA:435-444`. **`onSeekTo` only updates UI state and never seeks** (`:111-113`, a pre-existing gap) |
| Queue model | `FileQueueItem.java:8-54` | id (`currentTimeMillis` + random), name, artist, album, size, MIME, duration, format description, local Uri/path, `isReady` |

### 1.2 Accepted formats
- The picker is `"audio/*"` (`MA:4971-4973`). Anything `MediaPlayer` can play is accepted.
- `getAudioFormatDescription` (`MA:7200-7214`) recognizes **FLAC, MP3, AAC/M4A/MP4, WAV, OGG Vorbis and Opus**. Everything else is shown as "<EXT> Audio" and still plays, e.g. AMR or 3GP.
- The C client's GUI filter is `*.flac *.mp3 *.wav *.m4a *.ogg` (`c/src/gui.c:1298-1302`).

### 1.3 Wire protocol (TCP 5006, cleartext, big-endian `DataOutputStream`)
| Op | Payload | Where |
|---|---|---|
| `0x30` CLOCK_REQ | `t1 i64` (ms, wall clock) | client `MA:6449-6478`; host `MA:6157-6167` |
| `0x31` CLOCK_RSP | `t1, t2, t3 i64` (ms) | same |
| `0x32` PLAY | `pos i64 ms`, `playAt i64` (host wall ms) | `MA:5570-5589`, `6405-6411`, `6650-6656` |
| `0x33` PAUSE | `pos`, `pauseAt` | `MA:6412-6418`, `6657-6663` |
| `0x34` SEEK | `pos`, `playAt` | `MA:6419-6425`, `6664-6670` |
| `0x36` FILE_READY | `id (u16 len + UTF-8)` | `MA:6068-6073`, `6306-6351`, `6581-6599` |
| `0x37` FILE_INCOMING | `id, name, size i64, mime, port i32` | `MA:5733-5752`, `6283-6305`, `6558-6580` |
| `0x38` QUEUE_ADD | `id, name, artist, album, size i64, mime, durMs i32, durStr, fmt` | `MA:5523-5566`, `6228-6282`, `6496-6557` |
| `0x39` TRACK_CHANGE | `index i32`, `playAt i64` | `MA:5352-5366`, `5618-5635`, `6352-6358`, `6600-6606` |
| `0x3A` QUEUE_REMOVE | `id` | `MA:5146-5182`, `6385-6404`, `6631-6649` |
| `0x3B` QUEUE_REORDER | `from i32`, `to i32` (indices) | `MA:5185-5219`, `6359-6384`, `6607-6630` |
| `0x3C` TIME_PULSE | `index i32`, `pos i64 ms`, `hostTime i64` | `MA:5591-5608`, `6671-6716` |
| `0x3D` INIT_REQ | (none) | client `MA:6487-6490`; host `MA:6169-6227` (snapshot, `TRACK_CHANGE +650 ms`, transfer all) |
| File transfer | ephemeral `ServerSocket(0)`; stream `SSFD 0x53534644, id, size i64, bytes` | `MA:5686-6094`, 15 s timeouts, no size cap (AUDIT #3) |

**Protocol properties that constrain any migration:**
- **There is no length framing.** An unknown opcode desyncs the stream.
  - The Android host's peer `switch` has no `default` (`MA:6151-6431`).
  - The C server has `default: break` (`c/src/server.c:629`), which skips only the opcode byte and then misparses the payload as opcodes.
  - **New opcodes therefore cannot be sent to old peers.**
- **The host is a relay.** Receivers may issue PLAY, PAUSE, SEEK, TRACK_CHANGE and queue edits; the host applies each locally and rebroadcasts it (`MA:6405-6425`).
- **The queue is index-based** (REORDER and TRACK_CHANGE use indices), which is race-prone (AUDIT #7).
- **No authentication** (AUDIT #1): INIT uploads every file to anyone who asks (AUDIT #2).

### 1.4 Every place timing is decided today
| # | Decision | Where | Value or method |
|---|---|---|---|
| T1 | Clock source | everywhere | **`System.currentTimeMillis()`**, a wall clock that NTP or carrier time sync can step, at ms resolution |
| T2 | Clock offset | `MA:6449-6478` | 8 NTP samples, 25 ms apart, median of samples 3 and 4. Computed **once at join**, never refreshed, no drift model |
| T3 | Play / resume lead | `MA:5070`, `5074` | now + 450 ms |
| T4 | Seek lead (while playing) | `MA:5095`, `5099` | now + 450 ms |
| T5 | Pause lead | `MA:5056`, `5060` (60 ms), `5108`, `5112` (40 ms, seek while paused) | |
| T6 | Track change lead | `MA:5341`, `5345` | now + 750 ms |
| T7 | Join and catch-up lead | `MA:6215`, `6337` | now + 650 ms |
| T8 | Local start | `MA:7020-7073` | `Handler.postDelayed` on the **main thread** (ms timer, UI-thread jitter), then `MediaPlayer.start()` (device output latency **not compensated**). If late: `seekTo(pos + lateness)` |
| T9 | Local pause | `MA:7075-7117` | `postDelayed` → `MediaPlayer.pause()` |
| T10 | Drift correction | `MA:6976-6980` (host pulse every 3 s), `MA:6671-6716` (receiver) | `expected = hostPos + (now − hostTime)`. **> 600 ms → seekTo; > 35 ms → speed 1.02/0.98; else 1.0** (`adjustPlaybackSpeed` `MA:6997-7018`) |
| T11 | Position for UI and lyrics | `MA:6960-6988` | `MediaPlayer.getCurrentPosition()` every 50 ms (decoder position, not audible position) |
| T12 | Auto-advance | `MA:6894-6903` | host `onCompletion` → `changeAndPlayTrack(next)`, a new 750 ms lead, so it is **never gapless** |
| T13 | Previous-track rule | `MA:5129-5138` | > 3 s in → seek 0 |
| C1 | C client clock | `c/src/time_util.c:7-9` | `CLOCK_REALTIME` ms |
| C2 | C client drift | `c/src/client.c:29-75` | > 400 ms seek; > 25 ms ±2 % rate (GStreamer `playbin`, `c/src/audio_player.c:43, 232-242`) |
| C3 | C host pulse | `c/src/server.c:~646-685` | every **500 ms** (Android host: 3 s) |
| C4 | C host leads | `c/src/server.c:435, 542, 953, 985, 996` | +650 ms |

**Why today's sync is tens of ms at best:**
- a one-shot ms offset that is never updated (T2);
- uncompensated per-device output latency (T8);
- a main-thread ms timer (T8);
- audible 2 % pitch steps as the only fine control (T10);
- positions measured at the decoder, not at the DAC (T11).

---

## 2. Proposed architecture

### 2.1 Split
| Layer | Owns | Language |
|---|---|---|
| **soundshare-core** (new module `fileshare`, plus a stereo generalization of `playout`) | track timeline and scheduler; decode-to-48 kHz frame source; stereo `Playout`; FS2 wire codecs; transfer framing; reuse of `clock` (Kalman), `pll` (D15 + seeding), `playout` (Schedule, Stage, §11.2.4 gate, §11.2.5 offset steps), `handshake`/`envelope` (if S1, §5) | Rust |
| **soundshare-jni** (new `fileshare` engine beside `peer` and `host`) | FS2 sockets (TCP 5014, UDP 5015), the clock client and responder, the decode thread, the render thread + AAudio (reusing `audio_out`/`ring`/`ts` and the §11.2.4 timestamp sanity), transfer I/O to app-provided paths | Rust |
| **Java** (new package `com.example.soundshare.fileshare`, plus minimal hooks in `MainActivity`/`FSF`) | UI, queue model and editing, picker, metadata, lyrics, notification and media session, MediaCodec PCM feeder (option D-B/D-H), legacy-fallback selection, persistence | Java |

**Every device plays through the engine, including the host.** The host is just the device whose clock defines host time (θ = 0). It runs the same Playout and PLL against its own AAudio timestamps, so host and receivers are aligned to the same timeline rather than "receivers follow the host's MediaPlayer".

### 2.2 Timeline model (core `fileshare::TrackTimeline`)
The host is authoritative. The state of the shared player is a single record:
```
epoch u32, track_id (≤ 64 B), state ∈ {Stopped, Playing, Paused}, anchor_host_us u64, anchor_pos u64
```
`anchor_pos` is in **48 kHz track samples**. Sample 0 is the first sample after encoder-delay trimming (§3).
- **Playing:** `pos(t) = anchor_pos + floor((t − anchor_host_us) · 48 000 / 10⁶)` for `t ≥ anchor_host_us`.
- **Paused:** position frozen at `anchor_pos`, with nothing audible from `anchor_host_us` on (a 2 ms fade-out ends exactly there).
- Every change creates a **new epoch**. That covers play, pause, seek, track change and auto-advance.

**Mapping onto the existing playout:** a Playing epoch is exactly a surround stream epoch.
- `Schedule::new(start_pts_us)` with `start_pts_us = anchor_host_us − anchor_pos · 10⁶/48 000`, computed in i128 or f64 and exact to < 1 µs.
- `target_dac_us(pos) = pts(pos) − θ + S`, with S = role_offset (0 for File Share) + nudge − device_latency (§11.1). This is unchanged, so the D23 clamp, the D22 instant offset steps and SurroundDeviceCache latencies all apply as is.

| Operation | Host action (in host monotonic µs) | Lead (proposed default) |
|---|---|---|
| Play / resume | new epoch, Playing, `anchor_host = now + L_play`, `anchor_pos = current pos` | `L_play = 250 ms` (was 450) |
| Pause | new epoch, Paused, `anchor_host = now + L_pause`, `anchor_pos = pos(anchor_host)` | `L_pause = 60 ms` (same) |
| Seek | new epoch, same state, `anchor_pos = target`, `anchor_host = now + L_play` | 250 ms |
| Track change / skip | new epoch, new `track_id`, `anchor_pos = 0` | `L_track = 500 ms` (was 750) |
| Auto-advance (**gapless**) | next epoch with `anchor_host = end_host_us(current)`, `anchor_pos = 0`, issued ≥ `L_track` before the end. Done only if every peer has reported the next track ready, otherwise falls back to `L_track` after readiness | 0 gap |
| Join / late join | the host sends the current timeline; the joiner starts at `pos(now + L_play)` once its file is ready | 250 ms |

The leads cover the network (2 ms typical), decode preroll and the PLL's first poll. They are constants in `TimelineParams` and are tested (§7).

### 2.3 Device pipeline (per device, jni)
```
file ──► Decoder (symphonia, or MediaCodec PCM pushed from Java) ──► SourceSrc → 48 kHz, 2-ch f64
     ──► TrackSource (positions in 48 kHz track samples, sample-exact seek)
     ──► StereoPlayout (Stage drop/insert, 2 resamplers sharing one phase, the D15 PLL)
     ──► channel mode (stereo / left-only / right-only) ──► render thread ──► SPSC ring ──► AAudio
```
- **PLL input:** AAudio `(framePosition, timeNanos)`, sanity-checked per §11.2.4 in the device-frame domain, then `Playout::on_timestamp`.
- **θ and skew:** come from the Kalman filter over UDP 5015, using the surround §10 messages. The host uses θ = 0 and skew = 0.
- **While Paused or Stopped:** the AAudio stream keeps running and outputs silence. `on_timestamp` makes no PLL poll, because there is no target. `I` is retained, so resume is accurate immediately. The stream closes after 60 s of continuous pause; the next play re-seeds (§11.2.1).
- **Pitch:** there is no pitch nudging. The only rate control is the PLL's ±1000 ppm resampler (inaudible), plus §11.2.4 steps for genuine timeline jumps.

### 2.4 New and changed core APIs (Rust, exact proposal)
```rust
// soundshare_core::playout (generalisation; mono API and behaviour unchanged)
pub trait FrameSource {                       // interleaved frames by stream position
    fn channels(&self) -> usize;              // 1 or 2
    fn read(&mut self, out: &mut [f32]);      // out.len() = frames × channels
    fn skip(&mut self, frames: usize);        // bounded, saturating (§11.2.4)
}
impl Playout {
    /// channels ∈ {1, 2}; channels = 1 is bit-identical to Playout::new.
    pub fn with_channels(start_pos: u64, pll: PllParams, channels: usize) -> Result<Self>;
    pub fn render_frames<S: FrameSource>(&mut self, out: &mut [f32], src: &mut S);
    /// New epoch on the same AAudio stream: keeps the PLL (I, state, seed), resets stage and position
    /// mapping to start_pos, discards any pending §11.2.4 candidate without counting it. No poll until
    /// the first frame of the new epoch is rendered.
    pub fn restart_epoch(&mut self, sched: &Schedule, start_pos: u64);
    /// End the epoch at stream position end_pos: samples ≥ end_pos are silence, with a 96-sample
    /// raised-cosine fade-out ending exactly at end_pos. Polls stop after end_pos is rendered.
    pub fn schedule_stop(&mut self, end_pos: u64);
    pub fn is_stopped(&self) -> bool;
    /// Audible stream position (presented at the DAC now), from the checkpoint mapping and the
    /// latest accepted AAudio timestamp; drives UI and lyrics.
    pub fn presented_pos(&self, now_mono_ns: i64, last_ts: (u64, i64)) -> Option<f64>;
}

// soundshare_core::fileshare (new)
pub const FS_RATE: u32 = 48_000;
#[derive(Clone, Copy, Debug, PartialEq, Eq)] pub enum PlayState { Stopped, Playing, Paused }
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct TrackTimeline { pub epoch: u32, pub track_id: TrackId, pub state: PlayState,
                           pub anchor_host_us: u64, pub anchor_pos: u64 }
impl TrackTimeline {
    pub fn pos_at(&self, host_us: u64) -> u64;                 // saturating
    pub fn start_pts_us(&self) -> i128;                         // anchor_host − anchor_pos·10⁶/48000
    pub fn end_host_us(&self, track_len: u64) -> Option<u64>;  // Playing only
}
pub struct TimelineParams { pub l_play_us: u64, pub l_pause_us: u64, pub l_track_us: u64 } // 250 000 / 60 000 / 500 000
pub struct FsScheduler { /* host: current timeline + epoch counter */ }
impl FsScheduler {
    pub fn new(p: TimelineParams) -> Self;
    pub fn play(&mut self, now_us: u64) -> TrackTimeline;
    pub fn pause(&mut self, now_us: u64) -> TrackTimeline;
    pub fn seek(&mut self, now_us: u64, pos: u64) -> TrackTimeline;
    pub fn change_track(&mut self, now_us: u64, id: TrackId) -> TrackTimeline;
    pub fn auto_advance(&mut self, next: TrackId, cur_len: u64) -> Option<TrackTimeline>; // gapless
    pub fn current(&self) -> &TrackTimeline;
}
pub trait PcmDecoder: Send {
    fn native_rate(&self) -> u32; fn channels(&self) -> u16;
    fn len_frames(&self) -> Option<u64>;                 // native rate, after gapless trim
    fn seek_exact(&mut self, native_frame: u64) -> Result<()>;
    fn read(&mut self, out: &mut [f32]) -> Result<usize>;  // interleaved, returns frames; 0 = end
}
pub struct SymphoniaDecoder;  // impl PcmDecoder; FormatOptions { enable_gapless: true }, SeekMode::Accurate
pub struct PushDecoder;       // impl PcmDecoder; fed by Java MediaCodec PCM (§3), bounded queue ≤ 2 s
pub struct TrackSource;       // impl FrameSource: decoder → SourceSrc(48 kHz) → ≤ 2 ch; positions in FS_RATE samples
impl TrackSource { pub fn open(dec: Box<dyn PcmDecoder>) -> Result<Self>; pub fn seek(&mut self, pos48: u64) -> Result<()>;
                   pub fn len48(&self) -> Option<u64>; }
pub enum ChannelMode { Stereo, LeftOnly, RightOnly }   // legacy semantics: mute the other output (MA:5021-5032)
// FS2 wire codecs (§4), each with parse/encode and exact size checks, plus the transfer framing (§4.3).
```
Decoding happens on the jni decode thread, never on the render thread. `TrackSource` feeds a bounded SPSC frame queue of ≤ 2 s, and the render thread's `FrameSource` reads from that queue.

### 2.5 New JNI API (proposal): `com.example.soundshare.fileshare.NativeFileShareEngine`
It lives in the same library (`libsoundshare_jni.so`) with its own `FS_ABI_VERSION = 1`, so the surround ABI is untouched. All methods are `static native`, handles are registry IDs, every entry point uses `catch_unwind`, and the error codes are those of SURROUND §16.4.

| Method | Purpose |
|---|---|
| `long nativeFsCreate(boolean host, String name, String cacheDir, Callback cb)` | create an engine |
| `void nativeFsDestroy(long h)` | stop and join threads within 2 s |
| `int nativeFsHostStart(long h, long netHandle)` | bind TCP 5014 / UDP 5015; with S1, `onFsPairingCode` follows |
| `int nativeFsConnect(long h, String ipv4, String code6OrNull, long netHandle)` | join; result via `onFsState` |
| `int nativeFsAddLocalTrack(long h, String trackId, int detachedFd, long size, String mime)` | registers a local file (native owns the fd); hashes it, may offer it to peers |
| `int nativeFsSetDecoderBackend(long h, String trackId, int backend)` | 0 = symphonia, 1 = MediaCodec push (decided per §3) |
| `int nativeFsPushPcm(long h, String trackId, ByteBuffer direct, int frames, int ch, int rate, long firstNativeFrame)` | MediaCodec path; returns `ERR_INVALID_STATE` when the queue is full (backpressure) |
| `int nativeFsRequest(long h, int action, String trackId, long pos48)` | play, pause, seek, track, next or prev. The host schedules directly; a receiver sends `FS_REQUEST` |
| `int nativeFsQueueEdit(long h, int op, byte[] payload)` | add, remove or move, by track id (§4.2) |
| `int nativeFsAcceptFile(long h, int transferId, String path)` / `nativeFsRejectFile(long h, int transferId, int reason)` | answer an `onFsFileOffer` |
| `int nativeFsSetChannelMode(long h, int mode)`, `int nativeFsSetOffsets(long h, int nudgeUs, int deviceLatencyUs)` | per device (D22/D23 semantics) |
| `long nativeFsGetPositionMs(long h)` | audible position for UI and lyrics (from `presented_pos`), or −1 |
| `int nativeFsGetTelemetry(long h, long[] out16)` | the SURROUND §16.5 layout, plus slot 14 = connected peers |

Callbacks (one `fs-cb` thread, exceptions cleared):
- `onFsState(int state, int error)`
- `onFsPairingCode(String code)` (S1 only)
- `onFsPeerEvent(int peerId, int event, String name)`
- `onFsTimeline(int epoch, String trackId, int state, long anchorPos48, long anchorLocalMonoNs)`
- `onFsQueue(int op, byte[] payload)`
- `onFsFileOffer(int transferId, String trackId, String name, long size)`
- `onFsFileProgress(int transferId, long done, long total)`
- `onFsFileDone(int transferId, boolean ok, String path)`
- `onFsTrackNeedsPcm(String trackId, long fromNativeFrame)` (MediaCodec path: start or reposition the feeder)

---

## 3. Decoding lossy formats (user decision D-FS1)
The surround rule "NO lossy codec features" (SURROUND §15.2) is about the **transport**. File Share transfers the original file bytes, so decoding is local playback only. Whatever is chosen, **every device must decode a given track to the same sample timeline.** Otherwise priming and encoder-delay differences of 529-2112 samples (11-44 ms) defeat a ±250 µs target.

| Option | Coverage | Licensing (not legal advice) | APK size | Gapless / cross-device determinism | CPU |
|---|---|---|---|---|---|
| **A. symphonia only** (enable `mp3`, `aac`, `vorbis`, `alac`, `isomp4`, `ogg` for local decode) | FLAC, WAV/PCM, MP3, Vorbis, ALAC, AAC-**LC**. **No Opus** (symphonia 0.5 has no Opus decoder), **no HE-AAC / HE-AACv2**, no AMR | MPL-2.0 code. MP3 patents have expired. Shipping your own **AAC** decoder can bring patent-pool obligations for commercial distribution (platform codecs are OEM-licensed) | about +0.4-0.8 MB per ABI (estimate) | **Best:** the same code on every device gives bit-identical PCM and the same gapless trim (`enable_gapless`), and exact seek (`SeekMode::Accurate`) | moderate (pure Rust; fine on phones) |
| **B. Android MediaCodec only** (Java `MediaExtractor` + `MediaCodec` → `nativeFsPushPcm`) | everything the platform plays (MP3, AAC incl. HE, Vorbis, Opus, FLAC, WAV, AMR) | platform-licensed | 0 | **Weakest:** decoder implementations, and their handling of priming and `KEY_ENCODER_DELAY`/`KEY_ENCODER_PADDING`, vary by OEM and Android version. Exact seek needs decode-and-discard from the previous sync frame. **Needs a cross-device alignment check per format** | low (often hardware) |
| **H. Hybrid (recommended)** | A for FLAC, WAV/PCM, MP3, Vorbis, ALAC; B for AAC (incl. HE), Opus and anything else | no AAC decoder shipped in the app | about +0.3-0.5 MB per ABI | A-level determinism for the common formats. For B tracks, an **explicit trim rule:** sample 0 = the first output sample after `KEY_ENCODER_DELAY` frames, applied in Java, not by the codec, with codec-side trimming disabled where the platform allows. A **cross-device alignment test gates B formats** (§7 FT-D2) | moderate |

**Recommendation: H.**
- The host chooses the backend per track: symphonia if it can decode the track, otherwise MediaCodec. It announces the choice in `FS_QUEUE_ADD` (`backend` field) so **all devices use the same backend for a track**.
- If B-format alignment fails on a device pair, the UI marks the track "sync ±1 frame" rather than blocking playback.
- If the user prefers to avoid any MediaCodec dependency, A is acceptable but drops Opus and HE-AAC. Those tracks would show "format not supported for synced playback". The user must also accept the AAC-LC licensing question.

---

## 4. Wire protocol and compatibility (user decision D-FS2)

### 4.1 Options
| Option | What | Old Android peers | C client (`c/`) | Security fit | Complexity |
|---|---|---|---|---|---|
| **W1. Dual stack (recommended)** | the new FS2 protocol on new ports TCP 5014 / UDP 5015; the legacy 5006 protocol frozen and kept as a fallback | keep working through legacy 5006 (ms sync as today) | keeps working as host or receiver | clean: FS2 can be authenticated (S1), with legacy behind a toggle | medium: the legacy code path stays (frozen) |
| W2. Hard break | FS2 only; legacy server, client and MediaPlayer sync removed | can't join (must update) | broken until ported (out of scope) | cleanest | low |
| W3. In-band negotiation on 5006 | e.g. a sentinel `t1` in CLOCK_REQ to detect new hosts, then new opcodes | — | — | **incompatible:** stays cleartext and unframed; unknown opcodes desync old peers (§1.3) | high and fragile |

**Recommendation: W1.**
- A joiner tries TCP **5014** first (1 s connect timeout) and falls back to **5006** if refused.
- Discovery is unchanged: the legacy UDP 5007 `SS_DISCOVER_FILE` / `SS_HOST_FILE:<ip>`. Joiners already take the host IP from the packet source address (`MA:4764`), and unknown discovery strings are ignored by both legacy responders (`MA:4863-4875`, `c/src/net_util.c:315`). An optional `SS_DISCOVER_FILE2` probe is not needed.
- A new host serves FS2 always, and serves legacy 5006 only when **"Allow older devices"** is on (D-FS4).
- **Mixed sessions:** legacy receivers get legacy commands derived from the host's FS2 timeline:
  - `playAt_wall = currentTimeMillis() + (anchor_host_us − now_mono_us)/1000`;
  - `TIME_PULSE` every 3 s carries the host's **audible** position.
- Legacy peers therefore stay at legacy accuracy, and FS2 peers get ±250 µs.

**Ports:** 5014/5015 are distinct from legacy 5000-5007 and surround 5010-5013. Surround and File Share are mutually exclusive (`MA:1002-1012`), but distinct ports avoid any protocol confusion.
- Requires the legacy edit **E4**: extend the E1 exclusion in `NetUtils.isAllowedCustomPort` from `5010..5013` to `5010..5015`, plus the matching E1-test and E3 text (D-FS5).

### 4.2 FS2 framing (if S1: the SURROUND §5/§6 machinery with separate labels)
- **Handshake (S1):** identical to SURROUND §5.3-§5.4, but:
  - identities `"SS51FS-peer-v1"` / `"SS51FS-host-v1"`;
  - password `"SS51FS-pw-v1" ‖ be32(session_id) ‖ code`;
  - HKDF salt `"SS51FS-keys-v1"` and info `"SS51FS session keys v1" ‖ TH`;
  - magic **`0x53534632` "SSF2"** in hellos and secure headers.

  The distinct labels and magic make cross-protocol reuse of a transcript impossible. Rotation, bans, client-proves-first, the 5 s handshake (≤ 50 ms granularity), 2 s keepalive and 10 s read timeout are all as in SURROUND §5.5. The **peer cap is 8** (D-FS8).
- **Streams:** `0x01` CTRL (TCP), `0x03` CLOCK (UDP 5015, the SURROUND §10 messages and Kalman), `0x04` FILE (TCP, interleaved with CTRL).
- **Frame cap:** TCP frames are ≤ 4096 B for CTRL and ≤ 16 448 B for FILE (16 KiB of data + headers).

CTRL messages (FS2 namespace; big-endian; every string has a u16 length and is capped as shown; reserved fields 0):

| Type | Name | Dir | Payload |
|---|---|---|---|
| 0x10 | FS_SESSION_INFO | h→p | `proto u8 = 1`, `l_play_ms u16`, `l_track_ms u16`, `l_pause_ms u16`, `name ≤ 32` |
| 0x20 | FS_QUEUE_SNAPSHOT | h→p | `count u16 ≤ 1000`, then `count × QueueItem` (split across frames: `seq u16`, `last u8`) |
| 0x21 | FS_QUEUE_ADD | either (the host validates and rebroadcasts) | `QueueItem` = `track_id ≤ 64`, `name ≤ 256`, `artist ≤ 256`, `album ≤ 256`, `size u64 ≤ 1 GiB`, `mime ≤ 64`, `duration_ms u32`, `format_desc ≤ 64`, `sha256 [32]`, `backend u8` (§3), `owner_peer u8` |
| 0x22 | FS_QUEUE_REMOVE | either | `track_id` |
| 0x23 | FS_QUEUE_MOVE | either | `track_id`, `to_index u16`: **by id**, applied by the host in order (fixes AUDIT #7) |
| 0x30 | FS_TIMELINE | h→p | `epoch u32`, `track_id`, `state u8`, `anchor_host_us u64`, `anchor_pos u64`. **The only playback-state message;** it replaces PLAY/PAUSE/SEEK/TRACK_CHANGE/TIME_PULSE. Sent on every change and on join |
| 0x31 | FS_REQUEST | p→h | `action u8` (1 play, 2 pause, 3 seek, 4 track, 5 next, 6 prev), `track_id`, `pos48 u64`. The host decides and answers with FS_TIMELINE |
| 0x32 | FS_READY | p→h | `track_id`, `flags u8` (bit0 file complete and hash verified, bit1 decoder prepared) |
| 0x40 | FS_FILE_OFFER | sender→receiver | `transfer_id u32`, `track_id`, `size u64`, `sha256 [32]` |
| 0x41 | FS_FILE_ACCEPT | receiver→sender | `transfer_id`, `resume_offset u64` |
| 0x42 | FS_FILE_REJECT | receiver→sender | `transfer_id`, `reason u8` (1 have, 2 no space, 3 too big, 4 busy) |
| 0x43 | FS_FILE_DONE | receiver→sender | `transfer_id`, `ok u8` (hash checked) |
| 0x50 | FS_TELEMETRY | p→h, 1 Hz | the SURROUND 0x20 layout |
| 0x60 | FS_KEEPALIVE | either, 2 s | `mono_us u64` |
| 0x7E | FS_BYE | either | `reason u8` |

FILE stream (0x04) record: `transfer_id u32`, `offset u64`, `data ≤ 16 384 B`.
- At most **one active transfer per direction per connection**.
- Chunks are interleaved with CTRL frames, so control latency stays ≤ about 2 ms at 100 Mbit/s.
- The host relays files from receiver uploads to the other receivers.

### 4.3 Transfer rules (closes AUDIT #2/#3 for FS2)
- A receiver accepts only after checking all of the following, otherwise it sends `FS_FILE_REJECT`:
  - `size` equals the announced `QueueItem.size`;
  - `size ≤ 1 GiB`;
  - `size + 64 MiB ≤ getCacheDir().getUsableSpace()`.
- The file is written to an app-provided path, then SHA-256 verified. A mismatch deletes the file and sends `ok = 0`.
- Stale `fileshare_*` cache files are deleted at app start (AUDIT #3 follow-up).
- With S1, **nothing is sent before authentication**, so INIT-style bulk download by strangers is impossible (AUDIT #2).

---

## 5. Security (user decision D-FS3)
| Option | What | Effort | Impact |
|---|---|---|---|
| **S1. Authenticated FS2 (recommended)** | SPAKE2 pairing + ChaCha20-Poly1305 for CTRL, CLOCK and FILE, reusing core `handshake`/`envelope` with the FS2 labels (§4.2). The host shows a 6-digit code and joiners enter it | core: small (labels and constants reused). jni: medium (FILE stream sealing; transfer I/O is in Rust anyway). Java: small to medium (a code display and an entry dialog in `FSF`) | Fixes AUDIT #1, #2, #3 and #4 for FS2 sessions. The UX gains one code entry per join |
| S2. Cleartext FS2 | the same framing, unauthenticated | smallest | Keeps the AUDIT High findings for File Share |
| S3. S1, plus legacy allowed | S1 with the "Allow older devices" toggle | as S1 | Legacy 5006 stays exposed whenever the toggle is on |

**Recommendation: S1.** FS2 is a new protocol, so adding authentication now costs far less than retrofitting it. **"Allow older devices (unsecured)" defaults to OFF** (D-FS4). When on, the UI warns that older devices connect without a code and that anyone on the network can download the queue.

---

## 6. Legacy-edit scope, lifecycle and behaviour migration

### 6.1 Edits (assuming H + W1 + S1; line counts approximate)
| File | Change | Lines |
|---|---|---|
| `MainActivity.java` File Share region (`MA:4939-7197`) | Route `onFileShareHost`/`Join`/`Stop`, `onSyncPlayPause`/`Seek`/`SkipNext`/`SkipPrev`, `onTrackSelected`/`Removed`/`Moved`, `changeAndPlayTrack` and the picker hand-off to a new `FileShareController` **when the session is FS2**. The legacy branch is kept verbatim behind `if (legacySession)`. `stopFileShare` also tears down the engine. Queue mutations are posted to the main thread (AUDIT #7). | +≈180 / −≈20 |
| `MainActivity.java` legacy-host bridge | Legacy commands (PLAY/PAUSE/SEEK/TRACK_CHANGE/TIME_PULSE) generated from `onFsTimeline` for legacy peers (W1 mixed sessions) | +≈80 |
| `FileShareFragment.java` | pairing-code display (host), a code-entry dialog (join), the "Allow older devices" switch, a sync status line (RTT, offset, locked), the position source switched to `nativeFsGetPositionMs` | +≈90 |
| `FileShareNotificationHelper.java` | make `onSeekTo` actually seek (calls `onSyncSeek`); position from the engine | +≈10 |
| `FileQueueItem.java` | add `sha256`, `backend`, `ownerPeer` fields with getters | +≈15 |
| `LyricsHelper.java` | **none.** Lyrics keep following `updatePlayback(posMs)`, now fed the **audible** position | 0 |
| `NetUtils.java` + `NetUtilsTest.java` (E4) | extend the exclusion to 5010-5015, plus a test for 5014 and 5015 | 1 + test |
| New package `fileshare/` | `FileShareController` (≈400), `NativeFileShareEngine` (≈150), `MediaCodecPcmFeeder` (≈250), `FsProtocol` pure-Java helpers and tests | new |
| Rust | core `fileshare` (≈1500) + `playout` stereo generalization (≈300); jni `fileshare` engine (≈1500) | new |

### 6.2 Removed or retired (FS2 sessions only; frozen in the legacy branch under W1, deleted entirely under W2)
- `System.currentTimeMillis()` scheduling (T1-T9) → host monotonic µs + Kalman θ.
- The one-shot 8-sample clock calibration (T2) → the continuous Kalman filter (SURROUND §10).
- `SYNC_TIME_PULSE` drift correction, **`adjustPlaybackSpeed` ±2 % nudges and the 600 ms corrective seek** (T10) → PLL ±1000 ppm plus §11.2.4 steps.
- `MediaPlayer` playback (`playQueueTrack`, `scheduleLocalPlay`, `pauseLocalAt`) → the engine (AAudio).
- Index-based REORDER and TRACK_CHANGE → id-based messages.

### 6.3 Lifecycle and mutual exclusion
- **Mutual exclusion is unchanged.** File Share is already a mode in `activeOtherMode`, and Surround is excluded both ways (E2). The engine's AAudio output never coexists with Surround's.
- **Ownership (D-FS6): recommended parity.** The engine handle is held by `FileShareController`, which is owned by `MainActivity`, exactly like today's session (it ends on `onDestroy`). The FGS `AudioReceiveService MODE_FILESHARE` (`MA:3811`) stays as is.
- Moving ownership into the service (AUDIT #5) is a recommended follow-up, not part of this phase.
- **Wake and Wi-Fi locks:** as today (`MediaPlayer.setWakeMode` is replaced by the FGS's existing wake and Wi-Fi locks). The engine binds sockets with the LAN `Network` handle (SURROUND §3).

### 6.4 User-visible behaviour
| Behaviour | Today | FS2 |
|---|---|---|
| Inter-device sync | tens of ms; audible 2 % pitch drift steps; seeks above 600 ms | **±250 µs** (p95) after 10 s; no pitch change; seeds within 1.5 s |
| Play / seek latency | 450 ms | **250 ms** |
| Track change / skip | 750 ms | **500 ms** |
| Pause | 60 ms (40 ms seek-paused) | 60 ms, sample-accurate on all devices |
| Auto-advance | a 750 ms gap | **gapless** (when the next track is ready everywhere) |
| Late join | +650 ms, then pulse catch-up | joins the live timeline at +250 ms once the file is ready |
| Position, lyrics and notification | decoder position, 50 ms poll | **audible** position (DAC), 50 ms UI poll |
| Stereo mode L/R | `setVolume` muting | identical semantics in `ChannelMode` (D-FS7) |
| Join | tap the discovered host | tap, then **enter the 6-digit code** (S1) |
| Old devices / C client | — | supported when "Allow older devices" is on (W1), at legacy accuracy |

---

## 7. Sync targets and normative tests (proposed)
**Targets:**
- Between any two FS2 devices: |presentation offset| ≤ 250 µs at the 95th percentile from 10 s after an epoch start, and ≤ 500 µs from 2 s. This is the same as SURROUND §11.2.2.
- Pause: the last non-faded sample is presented within ±1 sample of `anchor_host_us` (in host time).
- Seek and resume on a running stream: ≤ 250 µs from 0.5 s after the epoch start, because `I` is retained.

| ID | Level | Test | Pass |
|---|---|---|---|
| FT-G1 | core | D15 gate PG1-PG7, PR1-PR2, PS, RA1-RA7, OC1-OC6 **unchanged** for the mono Playout | identical results |
| FT-G2 | core | the same gates through `Playout::with_channels(.., 2)` with L = R and L ≠ R signals | the same criteria; channels sample-aligned (0 offset) |
| FT-S1 | core (simulated, deterministic) | 3 simulated devices (DAC drift −50/0/+50 ppm, skew ±30 ppm, §11.2.3 noise and RNG), the same synthetic track, one FS_TIMELINE Playing | pairwise p95 ≤ 250 µs from t ≥ 10 s; max ≤ 500 µs from 2 s |
| FT-S2 | core | in FT-S1: pause at T, resume after 5 s, seek ±60 s, track change, gapless auto-advance | pause within ±1 sample of T; after resume or seek ≤ 250 µs from +0.5 s; gapless boundary sample-exact (no gap, no overlap) |
| FT-S3 | core | late join at t = 40 s | joiner within 250 µs from 10 s after joining |
| FT-D1 | core | symphonia determinism: corpus FLAC, WAV, MP3 CBR/VBR (LAME gapless), Vorbis, ALAC, AAC-LC; decode twice; seek to N = {0, 1, 48 000·37 + 13} | bit-identical PCM; seek position exact |
| FT-D2 | instrumented (≥ 2 device models) | MediaCodec alignment: HE-AAC, AAC-LC, Opus. Decode on each device, cross-correlate against the symphonia or reference decode | alignment within ±1 sample; otherwise the format is flagged "±1 frame" |
| FT-P1 | core / jni | FS2 codecs: every message round-trips; truncated or oversized frames, bad lengths, unknown types and the caps (1 GiB, ≤ 1000 items) are rejected | no panic; exact sizes |
| FT-P2 | jni | S1 handshake with the FS2 labels: vectors generated as in SURROUND §20 (labels differ) | KAT match; a surround transcript is rejected on FS2 (cross-protocol) |
| FT-T1 | jni | transfer: hash mismatch → deleted, `ok = 0`; size ≠ announced → reject; no space → reject; resume offset | as specified |
| FT-C1 | JVM + jni | compatibility: new host ↔ legacy Android receiver (a legacy protocol simulator in JVM tests), legacy host ↔ new receiver (fallback to 5006), C client host ↔ new receiver (integration, `c/` binary) | queue, transfer and play/pause work; legacy accuracy for legacy peers |
| FT-E1 | device E2E (informational gate) | 2 phones + a third phone as calibrator mic, reusing the SURROUND §13 leading-edge analyser on a chirp track | acoustic inter-device offset ≤ 500 µs (includes the acoustic path) |
| FT-R1 | JVM | the 47 legacy JVM tests + the surround JVM tests | all pass |
| FT-R2 | manual / instrumented | File Share regression: pick, add, remove, move, transfer, save, lyrics, notification controls, stereo mode, host and join stop | unchanged behaviour (except §6.4) |

---

## 8. Phasing and ownership (proposed)
| Chunk | Owner | Content | Gate |
|---|---|---|---|
| P4.1 core | rust-core-engineer | `playout` stereo generalization (`with_channels`, `restart_epoch`, `schedule_stop`, `presented_pos`); `fileshare` timeline/scheduler/`TrackSource`; `SymphoniaDecoder` with lossy features **for local decode only** (a separate `local-decode` feature; the §15.2 transport rule is unchanged); `PushDecoder`; FS2 codecs (+ S1 labels) | FT-G1, FT-G2, FT-S1..S3, FT-D1, FT-P1, FT-P2 |
| P4.2 jni | android-surround-engineer | `fileshare` engine: sockets, clock, decode and render threads, transfer I/O, JNI API §2.5 | FT-T1, host tests of the engine, no regressions of the surround jni tests |
| P4.3 Java | android-surround-engineer | `fileshare/` package, `MainActivity`/`FSF`/notification hooks (§6.1), MediaCodec feeder, legacy bridge, pairing UI, E4 | FT-C1, FT-R1, FT-R2 |
| P4.4 verify | surround-verifier | legacy-edit audit against §6.1 (an approved list like SURROUND §1.4), security review, gates | all of the above; FT-D2 and FT-E1 on devices when available |

The `c/` client is **out of scope**. Under W1 it keeps working through legacy 5006. Porting it to FS2 would be a separate phase, if the user wants it.

**Prerequisite:** the SDK/NDK on this machine for any device gate (SURROUND §21).

---

## 9. Open decisions for the user (each with a recommendation)
| # | Decision | Recommendation |
|---|---|---|
| D-FS1 | Decoder strategy: A symphonia-only / B MediaCodec-only / **H hybrid** | **H.** symphonia for FLAC/WAV/MP3/Vorbis/ALAC; MediaCodec for AAC (incl. HE) and Opus; same backend on every device per track; FT-D2 gates the MediaCodec formats |
| D-FS2 | Wire compatibility: **W1 dual stack** / W2 hard break / W3 in-band | **W1.** FS2 on 5014/5015 with the frozen legacy 5006 fallback (keeps old app versions and the C client working) |
| D-FS3 | Security: **S1 SPAKE2 + AEAD now** / S2 cleartext / S3 S1 + legacy | **S1** (it fixes AUDIT #1-#4 for File Share at small marginal cost) |
| D-FS4 | Default of "Allow older devices (unsecured)" | **OFF** (with S1), with a warning when enabled. ON if the user prioritizes old-device and C-client compatibility over security |
| D-FS5 | New ports 5014/5015, and legacy edit E4 (`isAllowedCustomPort` exclusion → 5010-5015) | **Yes** |
| D-FS6 | Session ownership | **Parity with today** (Activity-owned); moving it into the service (AUDIT #5) is a follow-up |
| D-FS7 | Stereo-mode semantics | **Keep legacy** (mute the other output). Option: "left channel on both speakers" for single-speaker phones |
| D-FS8 | FS2 peer cap | **8** (AUDIT #4 suggestion) |
| D-FS9 | Gapless auto-advance (new behaviour) | **Yes**, falling back to a 500 ms lead when a peer isn't ready |
| D-FS10 | Control authority | **Host-authoritative:** receivers send `FS_REQUEST` and the host schedules. This is what the relay does today, without conflicting double-scheduling |
| D-FS11 | Lead times (250 / 60 / 500 ms) | **Yes**; tunable constants, verified by FT-S2 |
| D-FS12 | `c/` client | **Out of scope** (works via legacy under W1) |


---

## 10. As built (2026-11-30)

**User decisions (2026-11-30):** D-FS1 **H** (hybrid); D-FS2 **W2, new protocol only** (old app versions and the `c/` client can no longer join File Share); D-FS3 **S1** (code + encryption); D-FS4..D-FS12 as recommended. In the user's words, "its just party mode": every connected phone plays the **whole stereo track** in sync. File Share has **no surround roles and no upmix**; multichannel files are folded down to stereo.

**Where the code is:**
| Part | Path |
|---|---|
| Timeline + scheduler (gapless via `cont_len`) | `rust/soundshare-core/src/fileshare/timeline.rs` |
| FS2 messages | `rust/soundshare-core/src/fileshare/msg.rs` |
| Stereo playout | `rust/soundshare-core/src/fileshare/stereo.rs` |
| Decoders (symphonia; Android MediaCodec via NDK) | `rust/soundshare-jni/src/fileshare/decode.rs`, `ndk_dec.rs` |
| Player (virtual timeline, segments, decode-ahead) | `rust/soundshare-jni/src/fileshare/player.rs` |
| Engine (pairing, TCP 5014 / UDP 5015, files, render) | `rust/soundshare-jni/src/fileshare/engine.rs` |
| JNI (`NativeFileShareEngine`, FS_ABI_VERSION 1) | `rust/soundshare-jni/src/fileshare/jni_fs.rs` |
| Java | `app/.../fileshare/{NativeFileShareEngine,FileShareController,FsProtocol}.java`; MainActivity File Share region |
| Tests | core `fileshare::*`, jni `fileshare::*`, `rust/soundshare-jni/tests/fileshare_e2e.rs`, `app/src/test/.../fileshare/FsProtocolTest.java` |

**Differences from §2-§8 (each chosen to leave the surround contract untouched):**
1. **Crypto labels:** the surround handshake and envelope are reused **unchanged** (same SPAKE2 identities, HKDF labels and `SS51` magic). FS2 is told apart by its ports (5014/5015) and by the `SSF2` marker + proto 1 in FS_SESSION_INFO, the first encrypted message. Per-protocol labels would have meant changing core crypto and the §20 vectors.
2. **Peer cap is 6, not 8** (D-FS8): the handshake's peer-id space is 1..6 (`limits::MAX_PEERS`), so a party is the host plus 6 phones. Raising it is a core protocol change and needs a user decision.
3. **File bytes travel on the CTRL stream** as FILE_DATA (0x43, ≤ 3584 B, one 4096-B frame), not on a separate 0x04 stream. Every file is SHA-256-checked and its size checked against the queue item. Free space comes from Java (`nativeFsSetFreeBytes`); a failed write aborts the transfer cleanly.
4. **Stereo = two lockstep mono `Playout`s** (`StereoPlayout`) instead of `Playout::with_channels`. Every playout decision depends only on positions and timestamps, so both channels stay sample-identical, and the D15 mono playout is unchanged. A test checks each channel against a mono reference through drift, a 30 ms step and an offset change.
5. **One virtual timeline per session:** the PLL target (`Schedule.start_pts_us = T0`) never moves. Each Playing epoch is a source *segment*, cut sample-exactly (2 ms fade) by pause, seek or track change. A gapless continuation starts at exactly `prev.v_start + cont_len − prev.p_start`.
6. **Start alignment:** a device's player is created only after its first accepted AAudio timestamp, so virtual 0 is due exactly when the next rendered frame plays. A guessed latency left about 25 ms of initial error, which the D15 PLL slews out slowly; with the measured latency the initial error is under 1 sample.
7. **The AAudio stream runs for the whole session** (silence while paused). It is not closed after 60 s of pause.
8. **MediaCodec decoding is native** (NDK, `ndk_dec.rs`), not a Java PCM push feeder. Output is placed by presentation time and seeks decode-and-discard from the previous sync sample.
9. **symphonia decoders** `mp3, vorbis, ogg, alac, isomp4` are enabled in `soundshare-jni/Cargo.toml` (the root `Cargo.toml` is unchanged). Because Cargo unifies features, the surround `FileSource` now gates explicitly on FLAC/PCM (`source::is_lossless_codec`), so surround behaviour is unchanged.
10. **Late join and late files:** a device that joins mid-track, or whose copy arrives late, starts 100 ms after its render cursor at the exact due position. The host plays a track as soon as the host has it; peers join in as their copies arrive. Gapless auto-advance happens only when every peer has the next track; otherwise the next track starts at the end with the normal 500 ms lead.
11. **Legacy edits:** the MainActivity File Share region was rewritten. About 2,000 lines of the old TCP 5006 protocol, wall-clock sync, MediaPlayer playback and ±2 % speed nudging were removed; UDP 5007 discovery is kept. Joining asks for the host's 6-digit code, and the host shows it next to its IP. E4: `NetUtils.isAllowedCustomPort` now excludes 5010-5015 (plus a test and the Settings text).

**Measured (loopback, `fileshare_e2e`, host + 2 peers, null-sink DACs):** inter-device presentation offset **p95 ≈ 23-30 µs, max ≈ 30 µs** about 10-12 s after play (target ≤ 250 µs). Pause lands on the same sample on every device (≤ 500 µs check). Peers stop within 3 s of the host leaving.

**Not done / open:**
- device gates FT-D2 (MediaCodec alignment between phone models) and FT-E1 (acoustic);
- re-alignment after an output route change: the PLL re-seeds, so offsets under 20 ms slew out slowly, as in surround;
- the notification's `onSeekTo` still only updates the UI (pre-existing gap);
- received copies are deleted when the session ends (Save to Music still works during it).
