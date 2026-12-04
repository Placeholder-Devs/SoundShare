# SoundShare

Play the same audio on several phones over local Wi-Fi, in sync.

SoundShare is an Android app with a Rust audio engine. One phone hosts; the others join with a 6-digit code and play along. The engine keeps every device on one shared clock. On a test bench (loopback), devices stay within about 25 µs of each other at the 95th percentile.

> **Status: early, not yet tested on real phones.** Almost all testing so far has run in automated tests on one machine. Party mode, Atmos playback and the current UI have not been tried on real phones yet. Surround has played on two phones once. Expect bugs.

## What's in the app

The app has four tabs.

| Tab | What it does | Engine |
|---|---|---|
| **Party** | Shared queue: anyone in the party can add songs, and each song is copied to every phone. All phones play the full stereo track in sync. Synced lyrics, L/R speaker mode, late join. | Rust (paired + encrypted) |
| **Surround** | 5.1 over phones. Each phone takes one speaker role (FL, FR, FC, LFE, SL, SR). The host does the mixing (upmix, 140 Hz bass crossover). Mic calibration lines up delays and levels. | Rust (paired + encrypted) |
| **Direct** | The original one-to-one modes: Send (capture the phone's system audio and stream it), Receive, and Two-way. Includes chat. | Legacy Java |
| **Settings** | Buffers, quality presets, ports. | |

**Direct is not secure.** It has no pairing and no encryption, and it listens on every network interface. Only use it on a network you trust. Party and Surround both require the pairing code and encrypt everything.

### Supported files

| Mode | Formats |
|---|---|
| Party | FLAC, WAV, ALAC, MP3, Ogg Vorbis. AAC and Opus are decoded by each phone's own decoder. |
| Surround (phone host) | Local files only: FLAC, WAV, or MKA/MKV holding FLAC or PCM. Dolby E-AC-3, AC-3 and AC-4 (including Atmos) use the phone's Dolby decoder if it has one. Without one, Atmos falls back to [OpenJOC](https://github.com/chyinan/OpenJOC). MP3 and AAC are refused. |
| Surround (Linux host) | Any app's audio through a PipeWire virtual 5.1 sink, a WAV file, or raw PCM on stdin. |

A phone host can't capture audio from other apps (Spotify, YouTube) in Party or Surround yet. Only Direct → Send can.

## How the sync engine works

- **Pairing:** the host shows a 6-digit code. Peers prove they know it using SPAKE2, which never sends the code over the network. Every packet after that is encrypted and authenticated with ChaCha20-Poly1305.
- **Transport:** audio is sent over UDP as lossless PCM or FLAC frames, with 4:1 XOR parity so a lost packet can be rebuilt. Control traffic uses TCP.
- **Clock:** a Kalman filter estimates each phone's clock offset from the host. A drift PLL (phase-locked loop) then makes tiny sample inserts or drops to stay locked. The target is ±250 µs at p95 after 10 s. That target has not been measured on real hardware yet.
- **Playout:** each phone plays from a lock-free ring buffer fed by a render thread, through AAudio on Android and PipeWire on Linux.

| Port | Protocol | Use |
|---|---|---|
| 5010 | TCP | Surround: pairing, then encrypted control |
| 5011 / 5012 / 5013 | UDP | Surround: audio + parity / clock / discovery |
| 5014 / 5015 | TCP / UDP | Party: control / clock |
| 5000-5007 | TCP / UDP | Direct (legacy, unencrypted) |

## Repository layout

```text
app/                    Android app (Java)
  .../soundshare/        legacy Direct modes, MainActivity, Party UI
  .../soundshare/fileshare/   Party controller (calls the Rust engine)
  .../soundshare/surround/    Surround UI, service, mic calibrator
  .../soundshare/ui/          shared views (connect panel, pairing code)
rust/
  soundshare-core/      protocol, crypto, FEC, codecs, clock, PLL, DSP, calibration
  soundshare-jni/       libsoundshare_jni.so for Android (AAudio, MediaCodec, Party engine)
  soundshare-linux/     Linux host: PipeWire 5.1 sink, terminal UI
c/                      old Linux C client (no longer compatible, not maintained)
```

## Building

**Requirements:** JDK 17, Android SDK (platform 36, build-tools 36.0.0), NDK 28.2.13676358, Rust (stable) with the Android targets, and `cargo-ndk`.

```bash
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk

export ANDROID_HOME="$HOME/Android/Sdk"
export ANDROID_NDK_HOME="$ANDROID_HOME/ndk/28.2.13676358"

./gradlew :app:assembleDebug        # also builds the Rust library through cargo-ndk
./gradlew :app:testDebugUnitTest    # JVM unit tests
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. If cargo-ndk or the NDK is missing, Gradle skips the Rust build with a warning. The APK then has no Party or Surround engine. You can also skip it on purpose with `-Psurround.skipRust=true`.

Rust tests and lints, from `rust/`:

```bash
cargo test --workspace
cargo clippy --workspace --all-targets -- -D warnings
```

### Linux host

The Linux host needs PipeWire development headers and is built with the `pipewire` feature:

```bash
cd rust
cargo run --release -p soundshare-linux --features pipewire -- host --source pipewire
```

This creates a virtual 5.1 output device. Play anything into it, and phones running Surround → Speaker can join with the code shown in the terminal. Other sources: `--source wav:<file>` or `--source stdin`. Press `s` in the terminal UI to start the stream, and `c` to calibrate.

## Requirements to run

- Android 12 (API 31) or newer.
- All devices on the same Wi-Fi network or hotspot. Guest networks and networks with client isolation block the UDP traffic, and phones won't hear anything.

## License

No license has been chosen yet. Until one is added, all rights are reserved.

Bundled third-party code: the Figtree font (SIL OFL 1.1, see `app/src/main/assets/licenses/`) and OpenJOC (Apache-2.0).
