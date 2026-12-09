# SoundShare: handoff and project state

Last updated 2026-12-08. A new Claude session should read this file first (start with §0). CLAUDE.md and AUDIT.md were deleted on 2026-12-04 (the user called them outdated), so this file is now the only entry point. Older chat transcripts are not needed.

## 0. Session 2026-12-07/08 (read first)

### Repo and branches
- **`main` and `devenv` both point at `ff53f6d`** ("Party and Surround fixes, release build setup, developer workspace"), one squashed commit by the user on top of `9fcf1ac`. It was force-pushed once to replace 9 split commits; nothing before `9fcf1ac` changed.
- **Working copy: `~/Placeholder_Devs/ss2`** (fresh clone). `~/Placeholder_Devs/SoundShare` is an older checkout (at `d7356bd`) with a large **uncommitted, unpushed** UI rewrite (Home/Join/Cast screens, `ui/nearby/`, R8 rules). Its Rust is identical to `9fcf1ac`. `NearbyScanner`/`NearbyProtocol` and the R8 rules were ported from it; the rest was not.
- **Git preferences (user):** one commit per push (`git add -A`, one commit, `git push`). **No Claude/AI attribution** in commits (no co-author lines, no "generated with"). Commit or push only when asked.
- **Two developers:** the user works on `main` (everything except `devenv/`); a friend works on the `devenv` branch **only inside `devenv/`** (UI experiments, HRTF). Merges are conflict-free as long as neither edits the other's files. Rules: `devenv/README.md`.

### Environment notes
- Toolchain is all present (JDK 17, SDK 36, NDK 28.2.13676358, Rust + Android targets, cargo-ndk, PipeWire headers). `~/.zshrc` sets `ANDROID_HOME=~/Android/Sdk` and `ANDROID_NDK_HOME`; non-interactive shells get `/opt/android-sdk` from `/etc/profile.d`, so **export both before running Gradle** from a tool. `local.properties` (`sdk.dir=/home/adhithya/Android/Sdk`) is gitignored and must exist.
- **Release signing:** keystore `~/keystores/soundshare-release.jks`; passwords in `~/.gradle/gradle.properties` (`SOUNDSHARE_RELEASE_STORE_FILE/_STORE_PASSWORD/_KEY_ALIAS/_KEY_PASSWORD`). Nothing secret is in the repo; without those properties `assembleRelease` builds unsigned. The user must back both files up. The release key differs from the debug key, so switching a phone between debug and release needs an uninstall.
- **Release build:** R8 + resource shrinking (`app/proguard-rules.pro` keeps the JNI entry points, native callbacks and the `SettingsFragment.notifyChange` reflection call). Release tasks also produce per-ABI APKs; `app-arm64-v8a-release.apk` is about 11.5 MB (was 72 MB). R8 prints harmless "kotlin metadata" warnings (no Kotlin reflection is used).
- Logcat tags: `SoundShare51` (Rust engine, Party and Surround), `SoundSharePipe` (Java).

### What `ff53f6d` changed
| Area | Change | Key files |
|---|---|---|
| Party clock | Receiver's clock UDP socket is no longer `connect()`ed: a host on Wi-Fi **and** its own hotspot answers from the hotspot address, so every reply was dropped (receiver stuck on "Syncing"). Replies are accepted from the host's clock port at any address (AEAD-authenticated). Logs pairing, reply source, lock changes, 5 s not-locked summary, connection ends. Regression test. | `rust/soundshare-jni/src/fileshare/engine.rs` |
| Party phones | Host and receivers show the same count; Connected devices lists every phone by name ("Host", "This phone"; receiver finds itself by name). `connectedCount` everywhere means "other phones" (0 = none); the Party badge adds this phone. | `FileShareController`, `FileShareFragment` (`onPartyPhones`), `MainActivityComposeHost`, `PartyScreen`, `SharedMusicPlayerScreen` |
| Party Find host | Uses `ui/nearby/NearbyScanner` (one scan for all modes, reply source address); join form lists every party. The old scan wrote only to `FileShareFragment`, which is **never attached** in the Compose app (it is only a sink forwarder: never gate on `isAdded()`). | `ui/nearby/`, `MainActivity.onScanForHost`, `PartyScreen` |
| Party queue | Delete button per row; closing the sheet commits a pending removal (it was lost before). | `PartyQueueSheet`, `PartyQueueRemoveTest` |
| Surround mode | 5.1 (default) / Dolby Atmos switch: 5.1 plays an E-AC-3 JOC track's core 5.1 mix with the plain E-AC-3 decoder; Atmos uses the JOC decoder, OpenJOC fallback (OpenJOC is also the last resort in 5.1 mode). JNI `nativeHostSetSourceFile(h, fd, atmos)`. Switching while hosting reopens the file unless FLAC/WAV. | `media_ndk.rs`, `host.rs`, `jni_api.rs`, `SurroundService/Bridge/ViewModel/Screen` |
| Surround m4a | Android's storage provider reports **every `.m4a` as `audio/mpeg`**, so the pre-check refused Dolby M4A as lossy. Containers that may hold Dolby/lossless (m4a, mp4, mkv, mka, flac, wav, ec3, eac3, ac3, ac4) now always reach native. | `SurroundUi.sourceProblem` |
| Surround playback | Host pause/resume (epoch continues on digital silence; speakers stay locked), play from start (reopen), position and length (symphonia `n_frames`, Dolby `durationUs`). JNI `nativeHostSetPaused`, `nativeHostGetPlayback`. Media player + hosting screen controls; no more endless "live" state for files. **No seeking.** Pause is heard after the playout delay. | `host.rs`, `source.rs`, `media_ndk.rs`, `jni_api.rs`, `MainActivityComposeHost`, `SurroundScreen` |
| Dev workspace | `devenv/` (root) compiled into the app module (`app/build.gradle.kts` source dirs + `devenv/dependencies.gradle.kts`). Opened by tapping the Settings title 5 times (`ui/settings/DevEnvironmentEntry.kt`, by class name). Ships a UI playground and an HRTF sandbox (`HrtfRenderer` + `SimpleBinauralRenderer` placeholder). It is also in release builds. | `devenv/`, `SoundShareTopBar(onTitleTap)`, manifest |

Gates at `ff53f6d`: 324 JVM unit tests pass, all Rust tests pass, clippy clean on the host and `cargo ndk -t arm64-v8a clippy -p soundshare-jni --lib` (`--all-targets` fails for Android because some integration tests are host-only; that predates this session). Every split commit compiled before the squash.

### Devices (user's)
- Host **SM-S948B** (Galaxy S26 Ultra): Wi-Fi "SIVARAJ" `192.168.1.6` **and** hotspot `swlan0` `10.207.155.27` at the same time. Has `c2.dolby.eac3.decoder` (eac3-joc).
- Receiver **SM-G990B2**: joins over the S26's hotspot.
- **Verified on device:** the clock fix (locks in about 0.4-0.7 s, plays); release APK smoke test on the S26 (launch, Party host, Find host with no host, Surround host, mode switch, Settings, Cast mic refusal).
- **Not yet verified on device:** Surround pause/restart and progress; m4a in Surround; queue delete; the phone list; Find host finding a real host; the devenv 5 taps; whether 5.1 vs Atmos sounds different on the Dolby decoder.

### Known open items (not fixed)
- **Surround has the same clock bug as Party had:** `rust/soundshare-jni/src/peer.rs:644` `connect()`s its UDP sockets, so a Surround speaker fails when the host is on Wi-Fi plus hotspot. Fix it the same way (accept by port, rely on AEAD).
- Party **Re-sync** only re-sends the L/R channel mode; it does not restart clock sync (misleading button).
- The host's invite/QR shows its Wi-Fi IP; with the clock fix, hotspot guests work with it.
- Surround has no seeking; files without a declared length show position only.
- devenv's 5-tap gesture also works in release builds (make it debug-only if wanted).

## 0b. Changes 2026-11-30 to 2026-12-04

- **Everything is committed and on GitHub** (`origin/main`, Placeholder-Devs/SoundShare). Commits: `aeac009` (the user, 2026-11-30: all the 5.1 + Phase 4 work), `755cd4f` (the co-developer, 2026-12-01: UI restructure), `2ed0a2c` (the co-developer, 2026-12-04: `*.md` ignored and all docs untracked), then the README + HANDOFF commit (2026-12-04).
- **The UI was restructured on 2026-12-01 by the co-developer.** The bottom nav now has 4 tabs: **Direct** (`DirectFragment`: a segmented Send / Receive / Two-way switcher hosting the old Stream, Receive and Duplex fragments), **Party** (`FileShareFragment`, the Phase 4 engine), **Surround** (`surround/SurroundFragment`, 1585 lines; `SurroundActivity` is still in the manifest) and **Settings**. New shared views are in `ui/` (`ConnectPanelView`, `InlineBannerView`, `PairingCodeView`). MainActivity (now about 5,450 lines) and every legacy fragment changed. **The E1-E4 / H1-H3 legacy-isolation rule in §4 no longer describes the code.** Treat it as historical until the user sets a new rule. The `cargoNdkBuild` hook now finds cargo and the NDK by itself (CARGO_HOME, local.properties, `ndk/28.2.13676358`, or the newest NDK).
- **Gates haven't been run since `755cd4f`.** The test counts in §3 are from 2026-11-30. `rust/target`, `app/build` and the debug APK were deleted on 2026-12-04 to free disk space, so the first build is a full rebuild.
- **Docs policy (replaces D8):** `.gitignore` ignores `*.md` except `README.md`, `docs/HANDOFF.md` and `rust/soundshare-jni/tests/fixtures/README.md` (the Apache-2.0 attribution for the OpenJOC fixture). `docs/SURROUND_SPEC.md`, `docs/FILESHARE_SYNC_SPEC.md` and `.claude/agents/*.md` exist **only locally** and are not on GitHub. The README was rewritten for the 4-tab app.
- **Two outside reviews (2026-12-04)** of the GitHub repo: see §6F. The user wants them kept as context. **No direction has been decided yet.**
- Still in the tree, to be cleaned up when the user decides: `_backup/`, `main_activity_java_v1-4.java`, an untracked `SoundShare_Redesign/` folder (an older copy of the app with a 5-tab menu; ignore it), and the `docs/screenshots/` images (they show the old UI). There's no LICENSE.

## Layout and rules carried over from CLAUDE.md

- `app/src/main/java/com/example/soundshare/*.java`: the legacy app plus the tab fragments. `fileshare/`: the Party controller. `surround/`: the 5.1 UI and service. `ui/`: shared views.
- `rust/soundshare-core`: protocol, crypto, DSP, sync, calibration. `rust/soundshare-jni`: `libsoundshare_jni.so`. `rust/soundshare-linux`: the PipeWire host.
- Ignore `c/` (out of scope), `_backup/`, `main_activity_java_v*.java` and `SoundShare_Redesign/`.
- Commit only when the user asks.

> **Token tip:** don't resume the old long session. Its transcript is huge, and reloading it eats about 85% of the context. Start a **new** session and say: *"Read docs/HANDOFF.md and continue from 'Open work'."* Read the large specs **one section at a time** (`grep -n '^## '` first, then read only the section you need). Don't load whole files.

---

## 1. What exists

| Part | Path | Status |
|---|---|---|
| Legacy Android app (Stream / Receive / Duplex / File Share / Settings, Java) | `app/src/main/java/com/example/soundshare/*.java` | Unchanged apart from approved edits E1-E4, hooks H1-H3 and the Phase 4 File Share rewrite (§4). Security issues (§6E) are **still open for Stream/Receive/Duplex**; File Share's (#1-#4) are fixed by Phase 4. |
| **File Share sync (Phase 4, stereo "party mode")** | `rust/soundshare-core/src/fileshare/`, `rust/soundshare-jni/src/fileshare/`, `app/.../fileshare/` | **Built 2026-11-30, not yet tested on phones.** Every phone plays the whole stereo track on one host timeline (surround clock + PLL; **no surround roles**). Details and deviations: FILESHARE_SYNC_SPEC §10 |
| **5.1 Surround system, Rust core** | `rust/soundshare-core/` | Done. Protocol, SPAKE2, AEAD, FEC, FLAC/PCM, clock (Kalman), PLL with seeding, playout, DSP, capture_clock, calibration analyser |
| **Surround JNI library** (`libsoundshare_jni.so`) | `rust/soundshare-jni/` | Done. **Real-device bugs open** (§6A) |
| **Surround Android UI** | `app/src/main/java/com/example/soundshare/surround/` | Done. **Real-device bugs open** (§6A) |
| **Linux PipeWire host** | `rust/soundshare-linux/` | Done. 6-channel virtual sink, authenticated host, TUI, local LFE, calibration |
| Linux C client (old File Share) | `c/` | **Out of scope.** Don't touch it |
| Backups | `_backup/`, `main_activity_java_v*.java` | Ignore |
| Surround spec (the contract, rev 13b) | `docs/SURROUND_SPEC.md` (about 1500 lines) | §22 lists decisions D1-D23 |
| File Share sync design (Phase 4) | `docs/FILESHARE_SYNC_SPEC.md` | Approved 2026-11-30; §10 = as built |
| Legacy APK audit | (`AUDIT.md`, deleted 2026-12-04) | The findings are summarised in §6E |

All of this is committed on `main` and pushed (see §0). Commit only when the user asks.

Debug APK: `app/build/outputs/apk/debug/app-debug.apk` (debug key, arm64-v8a, armeabi-v7a and x86_64). It was deleted on 2026-12-04, so rebuild it before the next device test.

## 2. Environment (CachyOS)

Non-interactive shells don't load the user's shell config. **Start every command with:**
```bash
export PATH="$HOME/.cargo/bin:$PATH" ANDROID_HOME="$HOME/Android/Sdk" ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/28.2.13676358"
```

- **Rust:** 1.100, with the targets aarch64/armv7/x86_64-linux-android. cargo-ndk 4.1.2.
- **JDK 17:** `/usr/lib/jvm/java-17-openjdk`, pinned in `gradle.properties`. Run `./gradlew --stop` if the daemon has a stale PATH.
- **Android SDK:** `~/Android/Sdk` (platform 36, build-tools 36.0.0, NDK 28.2.13676358). `local.properties` sets `sdk.dir`. `adb` is at `~/Android/Sdk/platform-tools/adb` and is not on PATH.
- **PipeWire:** 1.6.11 with dev headers. Crate `pipewire = "0.9"` (D19); the `pipewire` feature is **off by default**.
- The user's own PipeWire nodes `effect_input/output.virtual-surround-7.1-flat` (from `~/.config/pipewire`) are **not ours. Never touch them or the default sink.**

## 3. Gates (all must pass before calling anything done)

From `rust/`:
```bash
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo clippy -p soundshare-linux --all-targets --features pipewire -- -D warnings
cargo test --workspace            # last green 2026-11-30: 320 passed (core 177+12 integration, jni 73+7 incl. fileshare_e2e, linux 25+26). Run it twice. KNOWN FLAKE: lan_e2e failed on "lost" packets in 2 of 6 full runs (always the first run), 0 of 9 alone; not investigated, transport/peer code untouched
cargo test -p soundshare-linux --features pipewire
cargo test -p soundshare-linux --features pipewire --test e2e_binary -- --ignored   # real ports 5010-5013; ports must be free
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 build --release -p soundshare-jni
# 16 KB pages: every LOAD segment must show 0x4000
for f in target/*-linux-android*/release/libsoundshare_jni.so; do llvm-readelf -lW "$f" | grep LOAD; done
```

From the repo root:
```bash
./gradlew :app:assembleDebug :app:testDebugUnitTest --console=plain   # last green 2026-11-30: 99 JVM tests (48 legacy + 47 surround + 4 fileshare)
~/Android/Sdk/build-tools/36.0.0/zipalign -c -P 16 -v 4 app/build/outputs/apk/debug/app-debug.apk
git diff --stat -- app/           # legacy diff must contain ONLY the E1-E4 / H1-H3 edits + the Phase 4 File Share region of MainActivity
```

**PipeWire smoke test (`pipewire_smoke`)** fails on this desktop at "default sink unchanged": WirePlumber makes the test's temporary `soundshare_surround` sink the default while it exists, then restores it. It's environmental (linux code untouched); confirm afterwards with `pactl get-default-sink`.

**Real-port tests** (`linux_host_xtest`, `e2e_binary`) bind 5010-5013. Never run two of them at once; an xtest "skip" means it **didn't run**. After any real-binary run, confirm that no `soundshare` process, open port or PipeWire node is left behind.

## 4. Hard rules

1. **Legacy isolation (historical; the 2026-12-01 UI restructure went past it, see §0. Ask the user what replaces it):** the old Java app may only change by:
   - **E1:** `NetUtils.isAllowedCustomPort` excludes 5010-5013, plus 1 test;
   - **E2:** one line in `MainActivity.activeOtherMode` (two-way exclusion with Surround);
   - **E3:** the `NetUtils` javadoc and the `SettingsFragment.java:232-233` port text;
   - **H1:** manifest entries for the surround activity and service (`exported=false`, **no new permissions**);
   - **H2:** the Gradle `cargoNdkBuild` hook;
   - **H3:** a MainActivity row of 15 lines, including E2;
   - **E4 (Phase 4):** `isAllowedCustomPort` excludes 5010-5015 (+1 test, Settings text);
   - **Phase 4:** the MainActivity File Share region now delegates to `fileshare.FileShareController` (old 5006 protocol removed, user chose "new protocol only").

   Anything more needs the user's approval.
2. `rust/Cargo.toml` must be **byte-identical** to the SURROUND_SPEC §15.2 block. Never hand-edit `Cargo.lock`.
3. Don't change spec test vectors (§20) or the D15 PLL gains. If a gate fails, **escalate to the user; never retune silently.**
4. AGP stays at **8.9.1** (D12).
5. Every core decoder or validator must be panic-free on hostile input: no unwrap/expect/indexing panics, and overflow-safe arithmetic (an `i32::MIN` bug was found once).
6. No installs on a device without asking the user.
7. `.gitignore` ignores only the top-level `/bin/`, `/gen/` and `/out/` (fixed 2026-12-04), so `src/bin/` in Rust crates is fine. `app/src/main/jniLibs/` is ignored: never commit prebuilt `.so` files.

## 5. How the 5.1 system works (short version)

- **Ports:** TCP **5010** (SPAKE2 handshake, then encrypted control); UDP **5011** (audio + 4:1 XOR FEC parity), **5012** (clock), **5013** (discovery, `SS_SURROUND_DISCOVER:1`). Legacy uses 5000-5007, and File Share transfers use ephemeral ports.
- **Pairing:** the host shows a 6-digit code. SPAKE2 (spake2 0.4.0) feeds HKDF, then ChaCha20-Poly1305 per direction and stream, with a replay window of 256. Limits: 6 peers, 2 handshakes at a time, a 5 s handshake timeout (50 ms slices), bans after 3 failures, and a new code after 5.
- **Roles:** FL FR FC LFE SL SR (indices 0-5). **A peer with no role (standby) receives no audio.** The host does all DSP (upmix, 140 Hz LFE crossover at −6 dB, dither); peers only play. File sources are bit-exact; capture sources never are.
- **Timing:**
  - Kalman clock filter.
  - Drift PLL seeded at 1.5 s and refined until 10 s (D15).
  - Target: **±250 µs p95 from 10 s**, within ±450 ppm of drift.
  - A plausibility gate (G = 20 ms) handles jumps: Step, Reanchor or CappedInsert (§11.2.4).
  - Offset changes apply instantly as a single crossfaded Step (D22).
  - `role_offset + nudge ≤ 100 ms` (D23).
- **Calibration:**
  - One mic capture of 500 ms × (N+1), with log chirps (2-16 kHz) spaced 500 ms apart.
  - The core finds each chirp with a **leading-edge** FFT matched filter (D20).
  - The host turns the reports into offsets (§13, H1-H6).
  - **The host answers "busy" (CAL_ABORT reason 1) when there's no stream, no roles assigned, or a calibration is already running.**
- **Android:**
  - `SurroundService` (an FGS) owns `NativeSurroundEngine` (21 native methods, 8 callbacks on the thread `ss51-cb`).
  - A render thread owns `Playout`. The AAudio data callback only drains a lock-free ring.
  - The Android host plays **files only, and doesn't play locally** (D7).
  - Phase 2b (MediaProjection capture host) is **not built**.
- **Linux:** `soundshare-linux host --source pipewire|wav:<path>|stdin [--local-output] --mode pcm16|pcm24|flac16|flac24`. TUI commands: `s` starts a stream, `c [peer]` calibrates.

**Decisions D1-D23** (details in SURROUND_SPEC §22):

| | |
|---|---|
| **D1** | SPAKE2 pairing |
| **D2** | Bit-perfect means the transport plus file sources |
| **D3 / D4** | Legacy edits E1 and E2 |
| **D5** | Calibration uses one capture |
| **D6** | LFE at −6 dB |
| **D7** | The Android host doesn't play locally |
| **D8** | `*.md` un-ignored (superseded 2026-12-04: only README and HANDOFF are tracked, see §0) |
| **D9** | The library is named `libsoundshare_jni.so` |
| **D10** | The Linux host plays local LFE when no peer holds the LFE role |
| **D11** | Legacy edit E3 |
| **D12** | AGP stays at 8.9.1 |
| **D13** | Core owns capture drift correction |
| **D14** | Discovery accepts version digits 1-9 |
| **D15** | PLL seeding and refinement; the ±250 µs target |
| **D16** | Capture window of 30 s / 512 points |
| **D17** | Capture rate ≤ 48 kHz |
| **D18** | NaN handling (W-1) and the clock-fault stop after 10 s (W-2) |
| **D19** | pipewire 0.9, feature off by default |
| **D20** | Leading-edge calibration detector |
| **D21** | Host calibration rules H1-H6 |
| **D22** | Offsets apply instantly |
| **D23** | Total positive shift ≤ 100 ms |

## 6. Open work, in priority order

### A. Real-device bugs: STILL BROKEN ON REAL PHONES (top priority)
**User report, 2026-11-29 (after the fixes below):** *"They didn't play despite getting a role by requesting, when hosted on a phone."* So with an **Android phone as host**, speaker phones connect and hold a role, yet **no audio plays**. The cause is **unknown**. All host-side tests pass (`lan_e2e`, `teardown`, `linux_host_xtest`; jni host → jni peer streams at about 100% on loopback/LAN), so the failure is something that only happens on real phones or real Wi-Fi.

**Answered 2026-11-29:** every phone ran the new APK. The phones were on a hotspot from a third device. The file picked was an **.m4a**. That format is unsupported whatever its codec (AAC is lossy; ALAC is lossless, but symphonia is built only with `flac, wav, pcm, mkv`). `SurroundUi.sourceProblem` refuses `.m4a` / `audio/mp4` before native, so nothing streamed, and that alone explains the silence. **Next: retest with a FLAC or WAV file**, and ask whether the host's stream panel showed the "Can't play … M4A (lossy)" refusal. If it didn't, the refusal UI has a bug. (A wording nit: the message calls every M4A lossy, but ALAC isn't.)

**Root cause found 2026-11-29 (logcat from the host phone, a Samsung SM-S948B):** picked files were **silently dropped**. The picker stops `SurroundActivity`; `onStop` unbinds and sets `service = null`; the result is delivered right after `onStart`, before the asynchronous rebind connects; and `onFilePicked` returned early when `s == null`. So nothing reached native (no log line, no refusal message), and the panel kept saying "Pick a lossless file to start". The speaker side was fine: it joined, subscribed to UDP audio and took a role. **Fix:** `SurroundActivity.pendingPick` holds the URI and is handled in `onServiceConnected`. APK rebuilt; 89 JVM tests green; the legacy diff is unchanged. **Device retest 2026-11-29: WORKS.** Host SM-S948B to speaker SM-A156E with a FLAC file: about 34.7k packets received, with 272 lost and 130 late. The speaker was silent on FC because the file was **stereo**: with Virtual 5.1 off, FC/LFE/SL/SR carry nothing. It played fine on another role. A possible UX fix (needs approval): warn on the host, or on the speaker, when a speaker's role is silent for a stereo source. The user then asked about Dolby Atmos .m4a files; see §6B "Atmos".

**Next steps:**
1. Get logcat from host AND speaker while reproducing (the command is below). Without it, don't guess-fix.
2. Use the new on-screen diagnostics to classify the failure:
   - the host's stream panel: is a file "Now streaming"? Do speakers report packets?
   - the speaker's diagnosis line: waiting for the host / no audio arriving (UDP 5011) / clock not syncing (UDP 5012) / audio output failed.
3. Main suspects, in order:
   1. **UDP between the phones is blocked or mis-routed:** Wi-Fi client/AP isolation, a guest network, the host not sending UDP audio from the right interface, or the network handle given to `android_setsocknetwork`. Look for `peer N holds role R but no AUDIO_SUBSCRIBE arrived`.
   2. **The file never streams:** a lossy or unsupported file, the picker fd / `nativeHostSetSourceFile` handoff failing on the device, or the epoch never starting. Look for `source file rejected` or no `stream start epoch`.
   3. **The peer never starts playout:** the clock never locks over real Wi-Fi, so STREAM_START waits for the first clock sync; or `check_stream_start_plausible` rejects the start.
   4. **AAudio on the device:** open failure, a format that isn't float/mono/48k, or every timestamp rejected by RA6 so it reopens in a loop. Look for `AAudio open failed`, `AAudio timestamp rejected` or `reopening stream`.
   5. **A difference between the Android host and the Linux host:** a useful test is the Linux host (`soundshare-linux host --source wav:<file>`) with the same speaker phones. If the phones play from Linux but not from the Android host, the bug is in the jni host path (`host.rs` / `host_io.rs`).
4. Consider adding a host-side self-test or a "loopback speaker" mode to prove the host sends audio without a second phone.

**Earlier fixes that are in this APK, but didn't solve "no audio on real phones":**

1. **Stop didn't stop.**
   - Root cause: `SurroundService.isActive()` was only cleared in `onDestroy`, which never ran while the activity was still bound.
   - Fixed with: `stopSession()`, a `sessionPhase()` state machine, and a TCP connect that can be cancelled in 50 ms slices.
   - Tests: `rust/soundshare-jni/tests/teardown.rs`. Host stop takes about 200 ms and speaker stop about 139 ms.
2. **Speakers connected but never played.**
   - Root cause: a speaker in standby (no role) gets no audio, the host had no role-assign control, and the speaker never requested a role.
   - Fixed with: an automatic role request on connect, using the preferred role or "any free"; plain-language diagnostics on the speaker; a stream panel on the host (now playing, which speakers hold which role, packets, a "no audio arriving" warning); lossy file picks rejected with a persistent message listing FLAC / WAV / MKA-MKV (FLAC or PCM).
3. **"Calibration busy"** was a symptom of bug 2. The refusal now says why: not playing, no speaker has a role, already calibrating, mic, or setup change.

4. **Screen stuck on "Starting…" / Stop does nothing after one Start→Stop cycle (found on device 2026-11-29, FIXED, awaiting retest).** `dumpsys` showed the service running in the foreground while the activity's ConnectionRecord was `DEAD`. The activity binds with flag 0 (doesn't keep the service alive), so a completed Stop destroys the service and Android calls `onBindingDied`. That wasn't handled, so the screen kept the destroyed instance and never connected to the next one. Fix: `SurroundActivity.conn.onBindingDied` unbinds and rebinds (flag 0, only while started).

**Manual test** (after the next fix):
1. Host phone: Host (file) → Start → note the code.
2. Speaker phone: Speaker → Start → Scan → enter the code. It should show "Role: FL".
3. Host: choose a FLAC or WAV file. It should show "Now streaming…" and the speaker should play.
4. An MP3 is refused with a clear message.
5. Calibration works while streaming.
6. Stop on either side returns to Start within about 2 s.

**If it fails:** `adb logcat -v time SoundShare51:V AAudio:V AudioStreamInternal:V AudioTrack:W AndroidRuntime:E ActivityManager:I DEBUG:E libc:F *:S` on both phones. Key warning: `peer N holds role R but no AUDIO_SUBSCRIBE arrived` means UDP is blocked, for example by Wi-Fi client isolation or a guest network.

**Known gaps, each needing an ABI change and a user decision:** no host-side "stop playback but keep the session" control, and no host-side role assignment (speakers request roles themselves).

Gates after the fix: 290 Rust tests, 89 JVM tests, all green; the legacy diff is unchanged.

### A2. UI: REDESIGNED 2026-11-30 (the user rejected the purple-neon app and the cyan "AV receiver" 5.1 screen as cyber/AI-looking)
- **Palette (Happy Hues, chosen by me after the user said "do what u want"):**
  - **Dark mode:** palette #10. Background #004643, headline #fffffe, body #abd1c6, button #f9bc60 with #001e1d text, alert #e16162.
  - **Light mode:** palette #5. Background #f2f7f5, headline #00473e, body #475d5b, button #faae2b with #00473e text, alert #fa5246.
  - **Derived steps** (mixes of those colours, WCAG-checked: body ≥ 6.4:1, hint ≥ 3:1):
    - dark: surface #0F514E, surface_2 #1F5C5A, deep #003432, divider #1B5C58, hint #6FA098;
    - light: surface #FFFFFE, surface_2 #E3ECEA, deep #E8F0EE, divider #D5E2DF, hint #7A8B89, alert text #BC3E34.
  - **Rule:** mustard is only ever a button fill, never text (it is 1.7:1 on the light background).
- **Tokens:** `values/ss_tokens.xml` and `values-night/ss_tokens.xml` (`ss_*`). Every legacy colour name (`colors.xml`) and every `ss51_*` colour (`surround_colors.xml`) is mapped onto them. Day/night follows the system (DayNight theme, `ss_light_bars`).
- **Type:** Figtree (OFL; 400/500/600, `res/font/figtree*.ttf`, licence in `assets/licenses/`) everywhere. DSEG14 and Michroma were removed. Sentence case throughout: no ALL-CAPS, no tracked labels, no "›"/"·" decorations. Captions are at least 12 sp.
- **Shapes:**
  - Surfaces are flat tone steps (20 dp, no borders, shadows, gradients or glows).
  - Primary buttons are a mustard fill (14 dp). Secondary buttons are outlined. Stop is a quiet fill with alert-coloured text.
  - The pairing code is six digit tiles (3 + 3).
  - The room map is flat, with no glow and Figtree labels.
- **Structure:**
  - File Share: Now playing and the queue come before the speaker-mode card. The host's code shows on its own line under the IP.
  - Surround: one primary action (Start / Connect / Choose music) per state; the title matches the other tabs.
  - Copy: plain-language labels.
- **Not seen on a device yet** (no emulator here; adding Paparazzi for screenshots was blocked by the sandbox). Look at both light and dark mode on a phone and send screenshots for a critique pass.

### B. User decisions pending (ask; don't assume)
- **Should the Android host also play one role** (changing D7)? The user's real complaint was about peers not playing (A2), so re-ask only after A2 is fixed.
- **Atmos / Dolby (D24, user decision 2026-11-29): "option 3 where the phone has a Dolby decoder, else option 2".**
  - **Done (option 3), not yet tested on a device:** `rust/soundshare-jni/src/media_ndk.rs` decodes E-AC-3 / E-AC-3 JOC (Atmos) / AC-3 / AC-4 tracks with the phone's own `MediaCodec` through the NDK (`libmediandk`), asking for 5.1 output. It plugs into core through `ExternalDecoder` / `FileSource::from_external` (SPEC §12.1a). No JNI signature change and no new crate. The Java pre-check now lets `.m4a`/`.mp4` through (native refuses AAC and DRM). The user's host phone (SM-S948B) has `c2.dolby.eac3.decoder.eac3-joc` (16 ch), plus eac3 (8 ch), ac3 (6 ch) and ac4 (16 ch).
  - **Done (D24b, option 2 fallback), not yet tested on a device:** `rust/soundshare-jni/src/openjoc_dec.rs` uses OpenJOC (`github.com/chyinan/OpenJOC`, Apache-2.0, pinned `rev a4ed13b8…`, `default-features = false`, so no 2 × 18 MB HRTF assets). It is a git dependency in `soundshare-jni/Cargo.toml` (root Cargo.toml unchanged). When no platform decoder starts for an eac3-joc/eac3 track, `media_ndk` feeds the extractor's raw samples to OpenJOC (Atmos/JOC only; plain E-AC-3 stays unsupported on such phones). Security review (2026-11-29): no networking; `unsafe` only in a wasm clock and an x86 AVX FIR; OpenJOC's `load_eac3*` (spawns ffmpeg/ffprobe) is never called; about 70 panic points, all behind `catch_unwind`. Tests use the 32 KiB fixture `tests/fixtures/openjoc-joc.ec3`: real Atmos decodes to audible 5.1, and fuzzed/garbage input never panics. Size: `.so` +1.6 MB arm64, +1.1 MB armv7, +2.0 MB x86_64; APK 24.8 → 30.7 MB. **Test it on the Samsung:** `adb shell setprop debug.soundshare.force_openjoc 1` skips the platform decoder (set 0 to undo).
  - Still not offered: discrete 7.1/7.1.4 roles (a protocol change).
- **Phase 4 (File Share sync): DECIDED 2026-11-30** (hybrid decoder, new protocol only, code + encryption, the rest as recommended). See C.
- **Open decision (Phase 4):** the party is capped at host + 6 phones (the handshake's peer-id space); 8+ needs a core protocol change.

### C. Phase 4 File Share: BUILT 2026-11-30, device test next
- What it is: File Share keeps its queue, file sharing, lyrics, notification and L/R speaker mode, but timing now comes from the surround engine. All phones (host included) play the full **stereo** track through AAudio, with a seeded drift PLL against one host timeline (Kalman clock over encrypted UDP 5015). Joining needs the 6-digit code that the host shows next to its IP. Old app versions and the `c/` client can't join any more (user's choice).
- Loopback measurement: about 25 µs p95 between devices (old method: tens of ms, with ±2 % speed nudges = audible echo).
- **Device test:**
  1. Host phone → File Share → Host; note the code next to the IP.
  2. Second phone → Scan or type the IP → Join → enter the code.
  3. Add songs on either phone; each gets copied to every phone (progress card).
  4. Play: both phones in sync, no echo; also pause/seek/next from either phone, L/R mode, late join while playing, Stop on the host ends the peers.
- Logcat tag: `SoundShare51`; messages start with "File Share:".
- Known gaps:
  - FT-D2: AAC/Opus go through each phone's MediaCodec and could differ by about 1 frame between phone models.
  - A route change (e.g. Bluetooth) re-seeds the PLL, and small offsets then slew slowly.
  - The notification seek bar doesn't seek (pre-existing).
  - The APK grew to 37.3 MB (decoders + engine).
- Verifier pass (surround-verifier) not run yet.

### D. Needs real hardware (no device has been tested beyond the user's quick try)
1. The APK loads `libsoundshare_jni.so` on arm64, and the 16 KB-page check passes.
2. AAudio playback, timestamps, route changes and reopen.
3. `android_setsocknetwork` on Wi-Fi and hotspot; discovery broadcast and multicast.
4. A real-room mic calibration (UNPROCESSED vs VOICE_RECOGNITION).
5. Multi-phone sync measured against ±250 µs.
6. FGS lifecycle: Doze, swipe-away, notification 2010.
7. Linux ALSA-clocked PipeWire capture.

### E. Not started
- **Legacy-mode security** (the Direct tab; from the deleted AUDIT.md). Phase 4 fixed #2, #3 and #7 for File Share/Party. Still open for Direct (Send / Receive / Two-way):
  1. High: no authentication or encryption on any port (5000-5004), and it listens on 0.0.0.0. Anyone on the network can listen, control playback or send fake chat.
  4. Medium: unlimited connections and threads; some sockets (chat) never time out.
  5. Medium: sessions belong to `MainActivity`, so `onDestroy()` (e.g. a swipe-away) stops every stream.
  6. / 8. Low: Duplex header fields aren't validated, and the Duplex accept never times out.
  9. Low: lyrics lookups send track details to two third-party APIs automatically.
  10. Low: release config (`com.example` ID, no R8, versionCode 1).
  11. / 12. Info: MainActivity size and raw threads; no tests for the parsers of untrusted input.
- Release readiness: the `com.example` app ID, R8 minify, version bump, a LICENSE, and a legal check of shipping OpenJOC.
- Phase 2b capture host.

### F. Outside reviews, 2026-12-04 (context only; no decision yet)
The user pasted two AI reviews of the GitHub repo (claude.ai and Qwen) and asked for them to be kept as context for a later planning pass. Don't act on them until the user picks a direction. Present options and ask.
- **Both say:** freeze features; don't turn SoundShare into a generic music player; the Rust engine is the strong part and the legacy Direct path is the liability (open security findings in §6E); test on real phones before anything else; clean up the repo (backups, LICENSE, app ID, R8).
- **claude.ai:** "works" is unproven (one surround run, ±250 µs never measured, Party/Atmos/new UI never run on phones). Bass management sends <140 Hz to an LFE *phone* that can't play it, so surround only makes sense when phones drive real speakers. The phone host has no app capture (no Spotify/YouTube). Refusing MP3/AAC for surround protects nothing (the host decodes to PCM, and Party already decodes MP3). Real 5.1 content needs A/V sync. Process note: spec churn, stale docs, `git status` pasted as commit messages. Its plan: device-test 4-6 phones and measure sync with a mic → make Party the app, with Surround as a layout option inside a party → offer LFE/surround roles only for real speakers → build Phase 2b capture on Rust, then delete legacy Direct/Duplex/Chat → clean up → only then features or the Play Store.
- **Qwen:** "lossless Sonos" networked-engine framing; a thin Kotlin/Compose UI over JNI; the Linux host as a headless systemd service; mic room calibration and live jitter/PLL metrics as the "killer feature". It has errors: it calls File Share insecure (Phase 4 fixed that), suggests AudioPlaybackCapture *instead of* MediaProjection (it needs a MediaProjection token), and mentions a "June deadline" that doesn't come from the repo.

## 7. How work was run (multi-agent)

Project subagents live in `.claude/agents/`:

| Agent | Owns |
|---|---|
| `surround-architect` | spec docs only |
| `rust-core-engineer` | `rust/Cargo.toml`, `rust/soundshare-core/` |
| `android-surround-engineer` | `rust/soundshare-jni/`, `rust/.cargo/`, `app/.../surround/` and the approved hooks |
| `linux-pipewire-engineer` | `rust/soundshare-linux/` |
| `surround-verifier` | read-only audits |

The pattern is: architect specifies, then engineers implement (never two agents on the same files), then the verifier audits. Each FAIL goes to the owning agent, followed by a re-verify. User decisions always go to the user. Give agents the environment exports from §2 and the rules from §4 in their prompts, because they don't inherit this context.
