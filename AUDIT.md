# SoundShare Android App (APK): Audit

**Date:** 2026-11-25 · **Commit:** `ebc6ef2` (main) · **Scope:** everything that goes into the APK: `app/src/main` (manifest, Java, resources), `app/build.gradle.kts`, `gradle/libs.versions.toml`. The Linux C client (`c/`) and `_backup/` are **out of scope**.

> **Why this is a source audit and not a binary one:** No built `.apk` was found on this machine, and there's no JDK or Android SDK to build one. The APK is compiled entirely from the files above, so this report covers everything in it, but four binary checks are still open. They're listed in [Still to check on the built APK](#still-to-check-on-the-built-apk).

**What was reviewed:** the manifest (permissions, exported components, backup), every network listener and parser (ports 5000–5004, File Share sync, UDP discovery), the notification PendingIntents, broadcast receivers, MediaProjection capture, file storage, outbound HTTP (the lyrics lookups), logging, lifecycle, and the release build config.

---

## Summary

The defensive basics are mostly in place. All PendingIntents are immutable and have an explicit package, the runtime receiver is `RECEIVER_NOT_EXPORTED`, network strings have length limits, file names from the network are sanitized, and IPs are redacted in logs.

The main risk is in the design: **every port accepts anyone on the same network, with no pairing, authentication or encryption.** On a shared Wi-Fi network (dorm, office, café, hotel), anyone on it can listen to the phone's audio, control its player, download its File Share queue and fill its storage.

| # | Severity | Finding |
|---|---|---|
| 1 | 🔴 High | No authentication or encryption on any port. Anyone on the network can listen, control playback and send fake chat |
| 2 | 🔴 High | File Share hands every queued song to whoever sends a single `SYNC_INIT_REQ` byte |
| 3 | 🟠 Medium | No size cap on incoming File Share transfers, so storage can be filled |
| 4 | 🟠 Medium | Unlimited connections and threads, and some sockets never time out (denial of service from the network) |
| 5 | 🟠 Medium | Sessions are owned by `MainActivity`, and `onDestroy()` stops every stream |
| 6 | 🟡 Low | Duplex header fields aren't validated |
| 7 | 🟡 Low | Race on File Share queue reorder and remove |
| 8 | 🟡 Low | Duplex accept never times out |
| 9 | 🟡 Low | Lyrics lookups send track details to two third-party APIs automatically |
| 10 | 🟡 Low | Release build: no R8, `com.example` app ID, version never bumped |
| 11 | 🔵 Info | Maintainability: 7.2k-line `MainActivity`, 45 raw threads, 114 `catch (Exception)` |
| 12 | 🔵 Info | Tests don't cover any of the parsers that read untrusted input |

---

## Findings

### 1. 🔴 No authentication or encryption on any port
**Where:** all listeners bind to every interface (`new InetSocketAddress(port)` / `new ServerSocket(port)`): chat `MainActivity.java:2400`, ping/control `:2672`, audio stream `:3024`, duplex `:3987`, duplex chat `:4498`, File Share sync `:6087`. UDP discovery `:4833` answers anyone.

Anyone on the same network, with no prompt shown to the user, can:
- **Listen in:** connect to 5000 and receive the captured system audio. Capture uses `USAGE_MEDIA | USAGE_GAME | USAGE_UNKNOWN` (`:2913`), so anything another app plays under those usages is included, not just the music.
- **Take control:** send `CTRL_PAUSE` / `CTRL_RESUME` / `CTRL_SKIP_*` to 5001, which drives the host's media player through `MediaMetadataHelper` (`:~2723`).
- **Impersonate:** send chat messages under any sender name, and fake "now playing" title, artist and art on 5002.
- **Snoop:** all traffic, chat included, is plaintext TCP.

The only sign of a connection is the receiver counter.

**Fix, in order:**
1. Add a pairing code: the host shows a 6-digit code and the receiver types it in.
2. Do an HMAC challenge-response with a key derived from that code on **every** port, not just the first.
3. Optionally, show "Allow 192.168.x.y?" on the host for each new peer.
4. Longer term, use TLS with PSK (or Noise) using the same key, so chat and metadata aren't plaintext.
5. Only start listeners while the device is on Wi-Fi or Ethernet. This is cheap, and you already have `unregisterLanNetworkCallback`.

### 2. 🔴 File Share gives every queued song to whoever asks
**Where:** `MainActivity.java:6154-6210` (`case SYNC_INIT_REQ` → `transferAllAvailableTracksToPeer(peer)`)

Any client that connects to the sync port and sends `0x3D` gets **every audio file in the host's queue** uploaded to it. Together with #1, that means anyone running a scanner on the network can download the user's music, with no visible prompt beyond the peer count. Once pairing from #1 exists, gate this on it.

### 3. 🟠 No size cap on incoming transfers
**Where:** `MainActivity.java:5957` (`long actualSize = dis.readLong()`), and the size announcements at `:6279` and `:6554`

The peer chooses the size, up to 2⁶³ bytes, and the file is written to `getCacheDir()`. A peer can fill internal storage, which can make the system unstable. The size announced in `SYNC_FILE_INCOMING` (`trSize`) is also never compared with the size sent in the transfer header.

**Fix:** Reject `actualSize` if it's ≤ 0, if it's above a cap (for example 1 GB), if it doesn't equal the announced `trSize`, or if it's larger than `getCacheDir().getUsableSpace()` minus a margin.

Also: cached `fileshare_*` files are only deleted in `stopFileShare()` (`:7165`). If the process is killed, they stay behind. Delete stale `fileshare_*` files on startup.

### 4. 🟠 Unlimited connections, and sockets that never time out
**Where:**
- Stream accept loop `:3038-3060`: adds to `connectedClients` with no maximum.
- Sync accept `:6090-6106`: a new thread per peer, no maximum, no `setSoTimeout`.
- Chat clients: `client.setSoTimeout(0)` at `:2407`.

A device on the network that opens hundreds of connections and goes quiet will tie up hundreds of threads and sockets forever. Each stream client also gets its own copy of every audio chunk, so CPU and bandwidth grow with the number of clients.

**Fix:** Cap connections per service (for example 8 receivers and 8 sync peers), refuse new ones above the cap, set read timeouts plus keepalive pings, and close a connection that hasn't finished its handshake within about 5 s.

### 5. 🟠 Sessions are owned by the Activity, not the services
**Where:** `MainActivity.java:1601-1613`

```java
protected void onDestroy() {
    ...
    stopStreaming(); stopReceiving(); onDuplexStop(); stopFileShare();
    stopForegroundService(); stopReceiverService();
```

`AudioCaptureService` and `AudioReceiveService` only provide the notification and keep the process alive. All the sockets, `AudioRecord` and `AudioTrack` belong to `MainActivity`. So whenever Android destroys the activity, every stream stops, even though a foreground "mediaProjection" or "mediaPlayback" service is running for exactly that purpose. That includes the user swiping the app out of Recents (the task is removed), "Don't keep activities", and some OEM memory-pressure behavior. On Android 14 and later, the system also expects the work a mediaProjection FGS stands for to live in that service.

**Fix:** Move the session engine (sockets, capture, playback) into the services, or into a process-wide singleton that the services own, and have the Activity bind to it for UI updates. This also removes most of the god-class problem (#11).

### 6. 🟡 Duplex header isn't validated
**Where:** `MainActivity.java:4175-4225`

`remoteSR`, `remoteCh` and `remoteEnc` come from the peer and are used directly. With `remoteCh = 0`, line 4223 divides by zero (`bytesPerFrame = 0`). A large `remoteSR` makes `bytesPerSec` overflow. An unknown `remoteEnc` makes `AudioTrack.Builder` throw. None of these crash the app today, because the outer `catch (Exception)` at `:4315` turns them into a disconnect, but the user only sees a generic error.

**Fix:** Reuse the allow-list from `readFormatHeader` (`:1674`): `isValidSampleRate`, channels in {1, 2}, and only the encodings the app actually sends.

### 7. 🟡 Race on File Share queue edits
**Where:** `MainActivity.java:6344-6368`, `:6592-6614`, `:6370-6388`, and the UI paths at `:5155` and `:5177`

`fileShareQueue` is a `CopyOnWriteArrayList`, so each call on it is safe by itself. But "check size, `remove(from)`, `add(to)`, fix `currentPlayingQueueIndex`" runs on several peer threads and the UI thread at once. If two peers reorder or remove at the same time, the app can throw `IndexOutOfBoundsException` (killing that peer's thread) or leave the play index pointing at the wrong song. `playQueueTrack` already posts to `mainHandler`, so make **every** queue change do the same, and the race goes away.

### 8. 🟡 Duplex accept never times out
**Where:** `MainActivity.java:3987-3989`. `setSoTimeout(0)` followed by one `accept()`.

Every other server here polls with a 1 s timeout and checks a running flag. This one can only be stopped by closing `duplexServerSocket` from another thread. Check that every stop path does that, or switch to the same polling loop the others use.

### 9. 🟡 Privacy: automatic lyrics lookups
**Where:** `LyricsHelper.java:181-270`

For every track played in File Share, the title, artist, album and duration are sent to `lrclib.net` and `api.lyrics.ovh`. There's no setting to turn this off, and it isn't mentioned in the UI. HTTPS is used, which is good.

- **Before Play release:** declare it in the Data Safety form (app activity → music files / app interactions, shared with third parties), or add a "Fetch lyrics online" toggle in Settings, off by default or asked on first use.
- `readStream()` (`:412`) has no size limit. Cap responses at about 1 MB.
- `conn.disconnect()` is never called, so connections can stay open until garbage collection runs.

### 10. 🟡 Release build config
`app/build.gradle.kts`:
- `isMinifyEnabled = false`: there's no R8 shrinking or obfuscation, the APK is larger, and decompiling it gives back the readable source. Turn on `isMinifyEnabled = true` and `isShrinkResources = true` and test. `MediaMetadataHelper$NLService` is declared in the manifest, so R8 keeps it automatically.
- `applicationId = "com.example.soundshare"`: Play rejects `com.example.*`. Change it **before** the first public release, because it can't be changed afterwards.
- `versionCode = 1` / `versionName = "1.0"` have never been bumped.
- There's no `signingConfig` for release. That's fine if you sign outside Gradle, but make sure the keystore isn't in the repo. `.gitignore` already covers `*.jks` and `*.keystore` ✅.
- `libs.versions.toml` pins AGP **8.9.1**, but `CLAUDE.md` says **8.13.2**. Update one of them.

### 11. 🔵 Maintainability
`MainActivity.java` is **7,214 lines**, with 45 `new Thread(...)` calls and 114 `catch (Exception ...)` blocks. Findings #4, #5 and #7 all come from this. Suggested split: `StreamServer`, `StreamClient`, `DuplexSession`, `FileShareSync`, `DiscoveryService`, a plain-Java `ProtocolCodec` for all the parsing, and a couple of named `ExecutorService`s instead of raw threads.

`CLAUDE.md` is out of date: it says ~2,500 lines and 4 fragments, but `FileShareFragment`, `LyricsHelper`, `NetUtils`, `PipelineLog` and others now exist.

### 12. 🔵 Tests
The unit tests cover `NetUtils`, `AudioPipelineUtils` and `PipelineLog`, and there are 2 instrumented tests. None of them touch the code that reads network input, because those parsers are private methods inside `MainActivity`: `readFormatHeader`, `readChatMessage`, `readUtfField`, the duplex header and both sync `switch` blocks. Once they're in a `ProtocolCodec` class, unit-test them with truncated streams, a length of 0xFFFF, negative ints, a zero channel count, and unknown command bytes.

---

## Already done well ✅
- **Manifest:** both services are `exported="false"`. `NLService` is exported, but only the system can bind to it (`BIND_NOTIFICATION_LISTENER_SERVICE`). The launcher activity reads only two boolean extras (`from_notification`, `mark_read`), and all they do is clear notifications (`MainActivity.java:949`), so they're harmless. There's no `usesCleartextTraffic`, and none of the risky permissions (`MANAGE_EXTERNAL_STORAGE`, `SYSTEM_ALERT_WINDOW`, location).
- **PendingIntents:** all 20+ are `FLAG_IMMUTABLE`, and the broadcast ones use `setPackage(getPackageName())`.
- **Receiver:** registered with `ContextCompat.RECEIVER_NOT_EXPORTED` (`MainActivity.java:799`).
- **Parsing:** string fields are bounded (≤4096 for UTF fields, ≤1024/65000 for chat, ≤64 KB for every `readShort() & 0xFFFF`), album art ≤1.5 MB with oversized art skipped so the stream stays in sync, the stream header has an allow-list, and FLAC frames are capped at `chunkSize*2`.
- **Files:** network-supplied track IDs and names go through `NetUtils.sanitizeFileName` (cache files and lyrics cache), partial downloads are deleted, transfers have a 15 s read timeout, and saved songs go through MediaStore under `Music/SoundShare`.
- **MediaProjection:** a fresh consent is requested for each session, `registerCallback` is used, and the consent result isn't reused.
- **Wake locks:** a 12 h timeout and not reference-counted.
- **Logging:** `PipelineLog` redacts IPs, and `d()` is gated by `isLoggable`. Chat text isn't logged.
- **Backup:** per-device settings are excluded from cloud backup and device transfer.

---

## Still to check on the built APK

These need the actual `.apk`. Build it with `./gradlew assembleRelease`; it comes out at `app/build/outputs/apk/release/`.

| Check | Command | What to look for |
|---|---|---|
| Merged manifest | `aapt2 dump xmltree app-release.apk --file AndroidManifest.xml` | Permissions or exported components added by libraries (androidx.media adds a `MediaButtonReceiver` only if declared) |
| Signing | `apksigner verify --verbose --print-certs app-release.apk` | v2/v3 signature present, release cert (not the debug one) |
| Debuggable flag | `aapt2 dump badging app-release.apk \| grep -i debuggable` | Must be absent in release |
| Contents and size | `unzip -l app-release.apk` | No stray files (`.lrc` test files, keystores, `*.properties`), and a sensible dex size once R8 is on |
| Automated scan (optional) | [MobSF](https://github.com/MobSF/Mobile-Security-Framework-MobSF) in Docker, or `pip install androguard` | A second opinion on the binary |
| Lint | `./gradlew lintRelease` | Report at `app/build/reports/lint-results-release.html` |

Install a JDK 17+ first (on CachyOS: `sudo pacman -S jdk17-openjdk`), and the Android command-line tools for `aapt2` and `apksigner`.

---

## Suggested order of work
1. **#3, #4, #8** are small, local fixes (size caps, connection caps, timeouts).
2. **#1 + #2:** pairing and authentication. This is the largest change and the most important one before anyone uses the app on a network they don't control.
3. **#5 + #11:** move the session engine into the services. Doing this makes #7 easy to fix too.
4. **#6, #9, #12:** validation, privacy toggle, parser tests.
5. **#10** before publishing.

---

*Repo note, not part of the APK:* `.gitignore` ends with `*.md`, so Git will ignore new Markdown files, including this one. Remove that line if you want to commit `AUDIT.md`.
