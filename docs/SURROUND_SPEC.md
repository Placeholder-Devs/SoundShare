# SoundShare 5.1 Surround: Canonical Wire, ABI and Build Contract

| Field | Value |
|---|---|
| Spec version | **1.1, final Phase 1 contract** (wire `proto_ver = 1`, JNI `SURROUND_ABI_VERSION = 1`) |
| Status | Normative and user-approved (decisions in §22). Phase 1 and 2 agents implement against this file byte for byte. |
| Baseline | `main` @ `ebc6ef2`. v1.0 written 2026-11-25, v1.1 amended 2026-11-25, v1.1 rev 2 (documentation and legacy exceptions only: §1.4 E3, §12.3, §18, §21, §22; no wire, vector or core change) 2026-11-25, v1.1 rev 3 (verifier gaps W3, W4, W7 and doc gaps: §2.1, §4, §5.4, §8.1, new §8.7, §10.1, §13, §16.2, §17.2, §18, §20 TV9 wording, §22 D1/D13/D14; no wire or vector change) 2026-11-26, v1.1 rev 4 (W5 Option 1: §11.2 hard-resync rule, new §11.2.1-§11.2.3, §22 D15; no §8.7, wire or vector change) 2026-11-26, v1.1 rev 5 (§8.7 capture-only defaults window 30 s / 512 points, CT1/CT1e/CT5, normative §8.7 implementation rules, §11.2.1 parameter note, §13 half-open windows, §22 D16; PLL contract, PG/PR/PS, wire and vectors unchanged) 2026-11-26, v1.1 rev 6 (W-A step gate, re-anchor and caps, new §11.2.4, timestamp and observe sanity rules, RA/CT9-CT11 tests; W-B capture nominal rate ≤ 48 kHz; wording fixes; §22 D17; wire, vectors, D15 gains and PG/PR/PS results unchanged) 2026-11-26, v1.1 rev 7 (additive: W-1 non-finite measurements + RA7; W-2 host stop on sustained clock_fault in §8.7, §16.8, §17.2 and §18 with tests; CT4/CT10/RA1 wording; confirmed-step poll note; §22 D18; no wire, vector, ABI-signature or D15 change) 2026-11-26, v1.1 rev 7a (W-1 wording: `elapsed` advances on a non-finite poll, matching pll.rs) 2026-11-26, v1.1 rev 8 (B1: `pipewire = "0.9"` in §15.2; soundshare-linux `pipewire` feature non-default; §18/§21 gate wording; §22 D19; no wire, vector, ABI or gain change) 2026-11-26, v1.1 rev 9 (text only: §12.2/§11.2/§18/D2 bit-perfect host path = file sources only; §11.2.4 device-frame domain; §16.3 + §19 discovery incompatibility prefixes; §21 Linux E2E command) 2026-11-27, v1.1 rev 10 (§13 leading-edge arrival detector + tests CA1-CA6, §22 D20; TV9/TV11, wire and CAL_REPORT layout unchanged) 2026-11-27, v1.1 rev 11 (text only: §13 host calibration rules H1-H7, §7 CAL_ABORT reason meanings reconciled with values unchanged, §14 timeout granularity, §16.9, §18 local LFE silenced, §22 D21) 2026-11-28, v1.1 rev 12 (D22: instant offset steps, new §11.2.5 + OC1-OC5, §13 Result, new §16.10 + JCE1, §18; no wire, vector, D15-gain or gate change) 2026-11-28, v1.1 rev 13 (D23 positive-shift clamp in §11.1/§11.2.5/§14/§16/§17 + OC6; §16.10 render-thread wording; no wire, vector, ABI or gate change) 2026-11-28, v1.1 rev 13a (overflow-safe offset range checks in §11.1/§16.2, plus i32::MIN/MAX in OC5/OC6) 2026-11-29, v1.1 rev 13b (JCE1 criteria made wander-independent in §16.10/D22) 2026-11-29, v1.1 rev 14 (D24: Dolby file sources through the Android platform decoder, with the OpenJOC Atmos fallback; new §12.1a, §12.2 bullet, §15.3 jni deps, §17 pre-check; no wire, vector, ABI-signature, root Cargo.toml or gain change) 2026-11-29 |
| Owner | surround-architect (only this agent edits this file) |

Keywords **MUST**, **MUST NOT**, **SHOULD** and **MAY** are used as in RFC 2119. Where this file conflicts with an agent definition in `.claude/agents/*.md`, **this file wins**. Known overrides are listed in §0.3.

---

## 0. Ground rules

### 0.1 Sources of truth
- `PROJECT_INFO.md` **does not exist** in the repo at `ebc6ef2`. The agent definitions name it as ground truth, so the code at `ebc6ef2` was used instead. `CLAUDE.md` is stale. It says AGP 8.13.2, 5 ports, about 2,500 lines and 4 fragments. The actual state is AGP **8.9.1** (`gradle/libs.versions.toml`), fixed ports 5000-5007, a 7,214-line `MainActivity`, and 5 tabs.
- User decisions recorded in §22 take precedence over every agent definition.

### 0.2 Notation
- `u8/u16/u32/u64` are unsigned and `i16/i32/i64` are two's-complement signed. **Every multi-byte integer on the wire is big-endian (network order)**, including PCM samples (§8.2). The only exceptions are Java-to-native PCM handed across JNI (§16.2), which never touches the wire, and the SPAKE2 group elements and scalars (§5.4), which use the little-endian encodings of the `spake2` crate.
- `off` is the byte offset from the start of the named structure. `[n]` is an n-byte array. `||` is concatenation.
- Strings on the wire are UTF-8 with an explicit length. They are never NUL-terminated. ASCII labels in derivations have no terminator.
- "µs" means microseconds of **CLOCK_MONOTONIC**. On Rust this is `clock_gettime(CLOCK_MONOTONIC)`. On Java it is `System.nanoTime()/1000`. This is the same clock AAudio and `AudioRecord.getTimestamp(TIMEBASE_MONOTONIC)` report. `CLOCK_BOOTTIME` and wall-clock time MUST NOT be used.

### 0.3 Overrides of agent-definition text (this spec wins; all user-approved)
1. **The native library is `libsoundshare_jni.so`** (`System.loadLibrary("soundshare_jni")`), not `libsoundshare_core.so`. A cdylib named `soundshare_core` would collide with the `soundshare_core` rlib.
2. **Wire channel names are `FL FR FC LFE SL SR`**. `RL` is an alias of `SL` and `RR` is an alias of `SR`: wire index 4 and 5 (§12.1). UIs MAY show "SL (RL)".
3. **AAudio is accessed through the `ndk` crate (`ndk::audio`)**, not `oboe` (C++ build) or `cpal`. `cpal` does not expose `AAudioStream_getTimestamp`, which the PLL needs (§11).
4. **Pairing is SPAKE2, not HMAC challenge-response on a code-derived PSK.** The agent definitions say "6-digit pairing → HKDF-SHA256 PSK → HMAC challenge-response". That chain is replaced by: 6-digit code → **SPAKE2 (RustCrypto `spake2` 0.4, Ed25519 group, A/B identities)** → HKDF-SHA256 key schedule bound to the session ID and transcript → HMAC-SHA256 key confirmation (client first) → ChaCha20-Poly1305. The ephemeral X25519 exchange of spec v1.0 is **removed**: SPAKE2 is already an ephemeral Diffie-Hellman exchange, so X25519 added nothing. The verifier checks against §5.
5. **The calibration capture is `500 ms × (N + 1)`** (3.5 s for 6 speakers), with chirps 500 ms apart. It is not "3-second" (§13).
6. **Legacy edits:** apart from the additive hooks, exactly three legacy edits are allowed (§1.4, E1, E2 and E3). The MainActivity budget of at most 15 added lines *includes* E2.

---

## 1. Legacy isolation (hard requirement)

### 1.1 Legacy resources the surround system MUST NOT touch, bind, reuse or alter

| Resource | Value | Where |
|---|---|---|
| TCP audio stream | **5000** (default, user-configurable, see §1.2) | `MainActivity.PORT`, `SettingsFragment.DEFAULT_STREAM_PORT` |
| TCP ping/latency + control | **5001** | `PING_PORT` |
| TCP chat + metadata | **5002** | `CHAT_PORT` |
| TCP duplex audio | **5003** | `DUPLEX_PORT` |
| TCP duplex chat | **5004** | `DUPLEX_CHAT_PORT` |
| (reserved, declared, unused) | **5005** | `FILE_SHARE_PORT` |
| TCP File Share sync control | **5006** | `SYNC_CTRL_PORT` |
| UDP discovery (all legacy modes) | **5007** | `FILE_DISCOVERY_PORT` |
| File Share transfer | ephemeral (`new ServerSocket(0)`) | `MainActivity.java:5715,5819` |
| Discovery requests | `SS_DISCOVER_STREAM`, `SS_DISCOVER_DUPLEX`, `SS_DISCOVER_FILE`, `SS_DISCOVER_ALL` | `MainActivity.java:4644-4857`, `c/src/net_util.c` |
| Discovery replies | `SS_HOST_STREAM:<ip>`, `SS_HOST_DUPLEX:<ip>`, `SS_HOST_FILE:<ip>`, `SS_HOST_<MODE>:<ip>` | same |
| Legacy discovery filter | the server ignores anything not starting with `SS_DISCOVER_` | `MainActivity.java:4844` |
| Magics | `0x53534844` "SSHD" (stream header), `0x53534644` "SSFD" (File Share) | `AudioPipelineUtils.HEADER_MAGIC`, `FILE_SHARE_MAGIC` |
| Notification IDs / channels | 2001 `soundshare_capture`, 2002 `soundshare_receive`, 2005 `soundshare_fileshare_playback`, 7777 `soundshare_chat_alert` | services and helpers |
| Lock tags | `soundshare:capture_wakelock`, `soundshare:receive_wakelock`, `soundshare:capture_wifilock(_ll)`, `soundshare:receive_wifilock(_ll)`, `soundshare:discovery` | services, `MainActivity:4904` |
| SharedPreferences file | `soundshare_settings` | `SettingsFragment.PREFS_NAME` |
| Bottom navigation | exactly 5 items: Stream, Receive, Duplex, File Share, Settings | `res/menu/bottom_nav_menu.xml` |
| Linux C client | everything in `c/` (uses 5000-5007, `SS_DISCOVER_FILE`) | out of scope, zero edits |

### 1.2 New resources (all distinct from the above)

| Resource | Value |
|---|---|
| TCP pairing / control / roles / calibration | **5010** |
| UDP lossless audio + 4:1 XOR FEC | **5011** |
| UDP clock sync (Min-RTT Kalman) | **5012** |
| UDP discovery | **5013** |
| Discovery strings | `SS_SURROUND_DISCOVER`, `SS_SURROUND_HOST:` (they do not start with `SS_DISCOVER_`, so even a misdirected packet is ignored by the legacy responder) |
| Wire magic | `0x53533531` "SS51" |
| Notification | ID **2010**, channel `soundshare_surround` |
| Lock tags | `soundshare:surround_wakelock`, `soundshare:surround_wifilock`, `soundshare:surround_wifilock_ll`, `soundshare:surround_discovery` |
| SharedPreferences file | `soundshare_surround` (never write `soundshare_settings`) |
| Java package | `com.example.soundshare.surround` |
| Layouts and resources | prefix `surround_` |

**Custom-port collision:** before E1 (§1.4), `NetUtils.isAllowedCustomPort` let a user set the legacy stream port to 5010. E1 closes this. A previously saved custom port in 5010-5013 then falls back to 5000 automatically, through the existing `SettingsFragment.getCustomStreamPort`. Other apps can still hold the ports, so the surround host MUST still handle `EADDRINUSE` on any of its four sockets by failing cleanly with `ERR_PORT_IN_USE` (-6). The UI text is "Port <n> is in use by another app."

### 1.3 MainActivity launch hook (Android agent; at most 15 added lines in total, *including* E2)
- `Theme.Soundshare` is `NoActionBar` and `activity_main.xml` has no Toolbar, so **there is no options menu to hook**. The entry point is a slim full-width row ("5.1 Surround ›", 40 dp, `@color/nav_bg`). It is created in code in `onCreate` after `bottomNav` is set up, and inserted into the root `LinearLayout` directly above the 1 dp divider, i.e. `root.addView(row, root.indexOfChild(bottomNav) - 1)`. It is **not** a `BottomNavigationView` item.
- On click: `String other = activeOtherMode("Surround");`. If it is non-null, show a `Toast` with `modeBusyMessage(other)` and return. Otherwise `startActivity(new Intent(this, com.example.soundshare.surround.SurroundActivity.class))`. The argument MUST be `"Surround"`, not `null`. With E2 in place, `null` would report Surround itself as busy and lock the user out of the running surround session.

**Mutual exclusion is two-way** (user-approved):
- *Legacy → Surround blocked:* this happens through E2. Every legacy start path already calls `activeOtherMode(...)` and shows `modeBusyMessage`, e.g. "Surround is active. Stop Surround first (only one mode can run at a time)".
- *Surround → legacy blocked:* the launch gate above, plus defense in depth in `SurroundService.start(Context)`. That method MUST return `ERR_LEGACY_ACTIVE` (-16) and not start while `AudioCaptureService` (Stream, Duplex host) or `AudioReceiveService` (Receive, File Share) is running. It checks with `ActivityManager.getRunningServices(Integer.MAX_VALUE)`, which still returns the caller's own services. This catches `SurroundActivity` being reopened from Recents after a legacy mode was started.

### 1.4 Approved legacy edits: E1, E2 and E3 are the only ones (user-approved 2026-11-25)
**E1, E2 and E3 are the ONLY permitted changes to existing legacy code or text.** The surround-verifier treats them as approved exceptions and FAILs any other change to a legacy line. The purely additive hooks are also allowed: H1 the manifest entries (§17.1), H2 the Gradle task (§17.3), H3 the launch row (§1.3).

| ID | File | Function | Exact change |
|---|---|---|---|
| **E1** | `app/src/main/java/com/example/soundshare/NetUtils.java` | `static boolean isAllowedCustomPort(int p)` | Replace exactly the line `return p < 5001 \|\| p > 5007;` with `return (p < 5001 \|\| p > 5007) && (p < 5010 \|\| p > 5013);`. One line, nothing else in the file. |
| **E1-test** | `app/src/test/java/com/example/soundshare/NetUtilsTest.java` | new method only | Add `@Test public void isAllowedCustomPortExcludesSurroundPorts()` asserting `false` for 5010, 5011, 5012, 5013 and `true` for 5008, 5009, 5014. The existing `isAllowedCustomPort()` test stays unchanged and MUST still pass. The JVM test count goes from 46 to 47. |
| **E2** | `app/src/main/java/com/example/soundshare/MainActivity.java` | `private String activeOtherMode(String self)` | Insert exactly one line immediately before its final `return null;`: `if (!"Surround".equals(self) && com.example.soundshare.surround.SurroundService.isActive()) return "Surround";` |

E2 contract for `SurroundService.isActive()`: `public static boolean`. It reads a `private static volatile boolean`, never throws and does no I/O. It becomes `true` synchronously in `SurroundService.start(Context)` *before* `startForegroundService`. It becomes `false` only after `nativeDestroy` has returned and the service has stopped. Like the legacy modes, this means a stopping session still counts as busy.

**E3: text that E1 makes stale (approved).** Two parts, matched literally. Every other character of both files stays unchanged. The dashes in E3b are U+2013 (en dash), the same character as the current source.

| ID | File | Location | Current line (exact) | New line (exact) |
|---|---|---|---|---|
| **E3a** | `app/src/main/java/com/example/soundshare/NetUtils.java` | javadoc directly above `isAllowedCustomPort` (line 82) | `    /** True for 1025..65535 excluding SoundShare's fixed ports 5001..5007. */` | `    /** True for 1025..65535 excluding SoundShare's fixed ports 5001..5007 and 5010..5013. */` |
| **E3b-1** | `app/src/main/java/com/example/soundshare/SettingsFragment.java` | `etCustomPort.setError(...)` string, line 232 | `                    etCustomPort.setError("Use 1025–65535. Ports 5001–5007 are reserved by "` | `                    etCustomPort.setError("Use 1025–65535. Ports 5001–5007 and 5010–5013 are reserved by "` |
| **E3b-2** | same | same string, line 233 | `                            + "SoundShare (ping, chat, duplex, file share, sync, discovery). "` | `                            + "SoundShare (ping, chat, duplex, file share, sync, discovery, 5.1 surround). "` |

Line 234 (`+ "Default: " + DEFAULT_STREAM_PORT);`) is unchanged. The message the user then sees is: "Use 1025–65535. Ports 5001–5007 and 5010–5013 are reserved by SoundShare (ping, chat, duplex, file share, sync, discovery, 5.1 surround). Default: 5000". E3 changes no logic and no test count. A legacy diff therefore contains exactly: E1 (1 line), E1-test (1 new method), E2 (1 line), E3 (3 lines), plus the additive hooks H1-H3.

---

## 2. Roles and ownership

| Term | Meaning |
|---|---|
| **Host** | Owns the session, the pairing code, ports 5010-5013, the source, all DSP, encoding, FEC, encryption, fan-out, the clock responder and calibration orchestration. Implementations: `soundshare-linux` (primary) and `soundshare-jni` host mode on Android. The Android host offers a local file source in Phase 2, and MediaProjection stereo capture in Phase 2b (§17.2). **The Android host does not play any channel locally in v1.** |
| **Peer** | One speaker. It plays **exactly one** wire channel (its role), mono. Implementation: Android `SurroundService` + `soundshare-jni`. Linux peers are out of scope for v1. |
| **Calibrator** | A peer with capability bit `MIC_CALIBRATOR` that records the Phase 3 chirps. |

### 2.1 Processing ownership (who does what)

| Stage | Side | Crate |
|---|---|---|
| Multichannel file decode (symphonia, lossless containers only) | Host | core |
| PipeWire 6-ch virtual sink capture | Host (Linux) | linux |
| Stereo capture (MediaProjection) or stereo file to Virtual 5.1 upmix (§12.4) | **Host only** | core |
| 140 Hz LR4 bass management (§12.3) | **Host only** | core |
| Source sample-rate conversion to 48 kHz (if source ≠ 48 kHz) | Host | core |
| **Capture-side drift correction** (capture-clock estimator + variable-ratio resampling onto exactly 48 kHz of host CLOCK_MONOTONIC, §8.7). Applies to capture sources only: Android MediaProjection/`AudioRecord` and the PipeWire sink. File sources are paced by CLOCK_MONOTONIC and need none | Host | **core** (`capture_clock`). linux/jni supply only `(frame_pos, mono_ns)` timestamps and the PCM |
| Per-role channel extraction, quantization / TPDF dither | Host | core |
| PCM / FLAC encode, 4:1 XOR FEC, AEAD, per-peer unicast fan-out | Host | core (+ linux/jni sockets) |
| Clock-sync responder (UDP 5012) | Host | core + linux/jni |
| Chirp injection (Phase 3) | Host | core |
| AEAD verify, replay window, FEC recovery, jitter buffer, FLAC decode | Peer | core |
| Concealment (2 ms raised-cosine), clock-sync client + Kalman | Peer | core |
| Drift PLL + fractional resampler, AAudio output | Peer | core (PLL/resampler), jni (AAudio) |
| Mic capture (Java `AudioRecord`) + matched-filter analysis | Calibrator | Java + core |

Peers never run bass management or upmixing. Every peer runs the same receive pipeline regardless of role.

---

## 3. Ports and sockets

| Port | Proto | Bound by | Purpose | Auth |
|---|---|---|---|---|
| 5010 | TCP | Host (listen) | Pairing handshake, then encrypted control (§5, §7) | Handshake, then AEAD |
| 5011 | UDP | Host | Host→peer audio + parity, peer→host `AUDIO_SUBSCRIBE` | AEAD on every datagram |
| 5012 | UDP | Host | Peer→host `CLOCK_REQ`, host→peer `CLOCK_RESP` | AEAD on every datagram |
| 5013 | UDP | Host | `SS_SURROUND_DISCOVER` responder | Pre-auth, no secrets (§4) |

- Peers use **ephemeral** local ports for everything. The host sends audio and clock replies to the source `ip:port` of the peer's latest authenticated `AUDIO_SUBSCRIBE` / `CLOCK_REQ`. That `ip` MUST equal the peer's TCP 5010 remote IP. Datagrams from any other IP are dropped.
- IPv4 only in v1. Maximum UDP datagram: **1472 bytes** (1500-byte MTU minus 28). Every sender MUST stay ≤ 1472. Receivers MUST drop larger datagrams and MUST receive into a fixed 1500-byte buffer.
- The host binds 5010-5013 to `0.0.0.0`. Hotspot mode and broadcast reception need this. It MUST immediately drop or close any source address that is not RFC 1918 (10/8, 172.16/12, 192.168/16), 100.64/10 or 169.254/16. On Android, every socket (TCP and UDP, host and peer) MUST be bound to the LAN `Network` via `android_setsocknetwork(net_handle, fd)` when a network handle ≠ 0 is passed (§16). This mirrors `MainActivity.bindToLan`. Java passes 0 (unbound) when the target IP is on a non-LAN local subnet, which mirrors `isOnNonLanLocalSubnet` (hotspot host that is also a Wi-Fi client).
- TCP sockets: `TCP_NODELAY` on, `SO_KEEPALIVE` on.

---

## 4. Discovery (UDP 5013)

**Request** (peer → `255.255.255.255:5013`, each interface's directed broadcast, and optionally a unicast IP the user typed). The peer sends the same probe pattern as the legacy `scanForHost`: 3 rounds, 300 ms apart.

```
"SS_SURROUND_DISCOVER:1"   (22 ASCII bytes; ":1" = highest proto_ver the peer speaks)
```
The host MUST also accept the bare 20-byte form `SS_SURROUND_DISCOVER` and treat it as `:1`.
**Version digit rule (W7):** in the 22-byte form, byte 20 is `:` and byte 21 is one ASCII digit **`1`-`9`**. That digit is the highest `proto_ver` the peer speaks. A v1 host MUST answer every digit `1`-`9` and always put **its own** `proto_ver` in the reply. It does not echo the peer's. This lets a newer peer find an older host and show "host too old" (§19) instead of seeing nothing. A peer that gets a reply whose `proto_ver` it does not speak MUST list the host as incompatible ("host too new" or "host too old") and MUST NOT connect. The host MUST ignore silently: digit `0`, any non-digit, more than one digit, any separator other than `:`, and any other content or length (anything except 20 or 22 bytes).

**Reply** (host → the request's source `ip:port`, unicast, ASCII, ≤ 96 bytes total):
```
SS_SURROUND_HOST:<proto_ver>:<ipv4>:<session_id 8 lowercase hex>:<pairing 0|1>:<name>
e.g. SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk
```
- `name` is the host name filtered to `[A-Za-z0-9 ._-]` and cut to 32 characters. `pairing = 1` means the host is accepting new peers (fewer than 6 authenticated).
- The peer MUST connect to the **UDP source address of the reply**. `<ipv4>` is informational only. Replies are untrusted hints. Only the pairing handshake proves anything.
- Host limits: answer only while a host session exists; at most 20 replies/s in total and 2 replies/s per source IP; ignore sources outside the private ranges in §3. Discovery is the only pre-authentication listener in the system. It carries no secrets, and users can bypass it by typing the IP.
- Android peers hold a `MulticastLock` tagged `soundshare:surround_discovery`, non-reference-counted, **only** while scanning.

---

## 5. Pairing and key derivation (TCP 5010): SPAKE2

### 5.1 Pairing code and session
- The host draws the code from a CSPRNG, uniform over `000000`-`999999`, and shows it as 6 digits with leading zeros. It lives only in RAM, MUST NOT be logged, and MUST NOT be persisted.
- `session_id` (u32) is drawn from the CSPRNG once per host session and is never 0.
- **Rotation and bans (online-guess limits):** with SPAKE2, each handshake that fails key confirmation is exactly one online guess. The code rotates (new code, same `session_id`) after **5 failed confirmations in total** against the current code, and also when the user asks. A source IP that fails **3** is banned for **60 s**. Its connections are closed on accept.
- **Peer retry rule:** a rogue host also gets only one guess per handshake, so a peer MUST NOT reconnect automatically after a failed handshake (`BAD_MAC`, a bad server confirmation, or a SPAKE2 error). The user has to confirm the code again. Automatic reconnect is allowed only to a host and `session_id` that this peer has already authenticated with.

### 5.2 TCP framing
Every TCP 5010 frame is `len u16` followed by `len` bytes, with `1 ≤ len ≤ 4096`. A frame outside these bounds is a protocol error: close the connection immediately.
Before authentication completes, the body is a cleartext handshake message whose first byte is the type. After `SERVER_AUTH`, **every** frame in both directions is a secure envelope (§6) with `stream = 0x01`. The connection state decides which applies. No byte on the wire signals it.

### 5.3 Handshake messages (cleartext, exact sizes)
Order: `CLIENT_HELLO` → `SERVER_HELLO` → `CLIENT_AUTH` → (host verifies) → `SERVER_AUTH` → (peer verifies) → secure.
**The client proves first.** The host MUST NOT send `SERVER_AUTH` until `client_confirm` has passed a constant-time check. A message with the wrong type, or the wrong size for its type, in a given state gets `AUTH_FAIL MALFORMED` and the connection closes.

**CLIENT_HELLO** (peer→host), `len = 10 + name_len`
| off | size | field |
|---|---|---|
| 0 | 1 | type = `0x01` |
| 1 | 4 | magic = `0x53533531` |
| 5 | 1 | proto_ver = `1` |
| 6 | 2 | caps (bit0 PCM16, bit1 PCM24, bit2 FLAC16, bit3 FLAC24, bit4 MIC_CALIBRATOR, bit5 AAUDIO_TIMESTAMP, bits 6-15 = 0) |
| 8 | 1 | device_kind (1 = Android, 2 = Linux; others rejected) |
| 9 | 1 | name_len (0..32) |
| 10 | name_len | device name, UTF-8 (host replaces control characters before display) |

**SERVER_HELLO** (host→peer), `len = 47 + name_len`
| off | size | field |
|---|---|---|
| 0 | 1 | type = `0x02` |
| 1 | 4 | magic |
| 5 | 1 | proto_ver = `1` |
| 6 | 4 | session_id |
| 10 | 1 | peer_id (1..6, reserved for this connection now and freed if the handshake fails) |
| 11 | 2 | host_caps (same bit meanings) |
| 13 | 33 | `msg_b`: the host's SPAKE2 message = `0x42` ('B') ‖ 32-byte compressed Edwards point Y. A fresh scalar is drawn **per connection** and never reused |
| 46 | 1 | name_len (0..32) |
| 47 | name_len | host name, UTF-8 |

**CLIENT_AUTH** (peer→host), `len = 66`
| off | size | field |
|---|---|---|
| 0 | 1 | type = `0x03` |
| 1 | 33 | `msg_a`: the peer's SPAKE2 message = `0x41` ('A') ‖ 32-byte point X |
| 34 | 32 | `client_confirm` |

**SERVER_AUTH** (host→peer), `len = 33`: `type 0x04` + `server_confirm[32]`.
**AUTH_FAIL** (either direction), `len = 2`: `type 0x05` + `reason u8`. The sender closes right after it. Reasons: `0x01 BAD_VERSION`, `0x02 BAD_MAC` (confirmation failed, which in practice means a wrong code), `0x03 BUSY` (peer cap reached), `0x04 LOCKED_OUT`, `0x05 MALFORMED` (this includes every SPAKE2 `finish()` error: `WrongLength`, `BadSide`, `CorruptMessage`), `0x06 TIMEOUT`, `0x07 NOT_PAIRING`.

The peer sends `msg_a` only after it has received `SERVER_HELLO`, because its password includes `session_id`. A peer that receives a bad `server_confirm` closes **without** sending anything else, raises `ERR_AUTH_FAILED`, and follows the retry rule in §5.1.

### 5.4 SPAKE2 parameters and key schedule
SPAKE2 is computed by the RustCrypto crate **`spake2 = "0.4.0"`** (`Spake2::<Ed25519Group>`), asymmetric A/B mode. The **peer is side A** (`start_a`) and the **host is side B** (`start_b`). The crate's message format is used unchanged: 1 side byte followed by the 32-byte compressed point.
```
id_A      = "SS51-peer-v1"                                   (12 bytes ASCII)
id_B      = "SS51-host-v1"                                   (12 bytes ASCII)
password  = "SS51-pw-v1" || be32(session_id) || 6 ASCII digits   (20 bytes)
peer:  (st_a, msg_a) = Spake2::<Ed25519Group>::start_a(&Password::new(password), &Identity::new(id_A), &Identity::new(id_B))
host:  (st_b, msg_b) = Spake2::<Ed25519Group>::start_b(&Password::new(password), &Identity::new(id_A), &Identity::new(id_B))
K_spake   = st_a.finish(&msg_b) = st_b.finish(&msg_a)          (32 bytes)
TH        = SHA-256(CLIENT_HELLO body || SERVER_HELLO body || msg_a)   # bodies exclude the 2-byte len; msg_b is inside SERVER_HELLO
OKM       = HKDF-SHA256(salt = "SS51-keys-v1" || be32(session_id), ikm = K_spake,
                        info = "SS51 session keys v1" || TH, L = 128)
kc_client = OKM[0..32]     kc_server = OKM[32..64]
k_h2p     = OKM[64..96]    # every host→peer envelope (TCP ctrl, UDP audio, UDP clock)
k_p2h     = OKM[96..128]   # every peer→host envelope
client_confirm = HMAC-SHA256(kc_client, "SS51 client confirm" || TH)
server_confirm = HMAC-SHA256(kc_server, "SS51 server confirm" || TH)
```
- Confirmation MACs are compared in constant time (`hmac::Mac::verify_slice` or `subtle`).
- For reference, the crate's internals (independently reimplemented to produce §20) are as follows:
  - `pw_scalar` is HKDF-SHA256(salt empty, ikm password, info `"SPAKE2 pw"`, L 48), read big-endian, mod ℓ.
  - `X = x·B + pw_scalar·M` and `Y = y·B + pw_scalar·N`, with the crate's `M` = `15cfd18e…a02312` and `N` = `f04f2e7e…e583c3`.
  - `K_spake = SHA-256(SHA-256(pw) ‖ SHA-256(id_A) ‖ SHA-256(id_B) ‖ X ‖ Y ‖ K)`.
- In production the scalar comes from the OS RNG (`start_a`/`start_b`, crate feature `getrandom`). Tests inject a fixed RNG through `start_a_with_rng`/`start_b_with_rng` (§20 TV1).
- **Zeroization: zeroize everything the pinned crates permit.** `soundshare-core` MUST zeroize on drop (via `zeroize`) every secret buffer it owns: the password bytes, the pairing code, `K_spake`, `OKM`, the key schedule (confirmation keys) and the traffic keys. It MUST pass the SPAKE2 state to `finish()` *by value*, so the state is consumed and never kept. `#![forbid(unsafe_code)]` stays in force. No unsafe workaround is allowed to reach crate internals. **Accepted residual (§22 D1):** the `spake2` 0.4.0 `Spake2` struct (`xy_scalar`, `password_vec`, `password_scalar`; `spake2-0.4.0/src/lib.rs`) and `spake2::Password` (a plain `Vec<u8>`) have no `Drop`/`Zeroize`. Neither do the HKDF PRK inside `hkdf::Hkdf` or the inner and outer states of `hmac::Hmac`. These copies are freed without wiping. The peer keeps the code in RAM so it can reconnect automatically for the life of an *already authenticated* host session. Every reconnect is a full new handshake, with new SPAKE2 scalars and seq reset to 0.

### 5.5 Limits and timeouts
- At most **6 authenticated peers**. At most **2 handshakes in progress** in total, and at most 1 per source IP. Above either cap, the host accepts and immediately closes. It sends `AUTH_FAIL BUSY` only once a CLIENT_HELLO has been parsed.
- **Handshake timeout 5 s**, measured from `accept()` until SERVER_AUTH is sent (host) or received (peer). Socket read timeout is 5 s during the handshake.
- After authentication, both sides send `KEEPALIVE` every **2 s**. The read timeout is **10 s**, after which the connection closes. Closing TCP ends that peer's session: the host frees the slot and stops UDP fan-out to it.

---

## 6. Secure envelope (TCP post-auth frames and every UDP 5011/5012 datagram)

### 6.1 Secure header, 20 bytes; AAD = these 20 bytes exactly
| off | size | field |
|---|---|---|
| 0 | 4 | magic `0x53533531` |
| 4 | 1 | version `0x01` |
| 5 | 1 | stream: `0x01` CTRL (TCP 5010), `0x02` AUDIO (UDP 5011), `0x03` CLOCK (UDP 5012) |
| 6 | 1 | msg_type (per stream, §7 / §8 / §10) |
| 7 | 1 | peer_id (1..6), always the peer's ID in **both** directions |
| 8 | 4 | session_id |
| 12 | 8 | seq |

Followed by `ciphertext (same length as plaintext) || tag[16]`.

### 6.2 AEAD
- Algorithm: **ChaCha20-Poly1305 (RFC 8439)**, 32-byte key, 12-byte nonce, 16-byte tag.
- Key: `k_h2p` when dir = 0, `k_p2h` when dir = 1.
- **Nonce (12 bytes):** `stream u8 || dir u8 (0x00 h→p, 0x01 p→h) || peer_id u8 || 0x00 || seq u64`
- `seq` is a separate counter for each `(peer session, dir, stream)`. It starts at 0, rises by 1 for every envelope sent (data and parity share the AUDIO h→p counter), and **never** repeats under a key. A sender reaching 2^63 MUST close the session. Seq does not reset when the stream epoch changes.
- Receivers MUST check, before decrypting, that magic, version, stream (matching the socket), session_id and peer_id (a known authenticated peer whose source IP matches) are all valid. They then decrypt. If the tag fails, they drop the packet and count `auth_fail`. Only after decryption succeeds do they update replay state and parse the plaintext.
- Rate limiting of failures: more than 100 tag failures in 1 s from one IP means datagrams from that IP are ignored for 30 s.

### 6.3 Replay protection
- **TCP (stream 0x01):** `seq` MUST equal the expected next value exactly. Any other value closes the connection.
- **UDP (streams 0x02, 0x03):** a sliding window of **W = 256** over the highest authenticated seq `H`:
  - `seq > H`: accept, shift the window, `H = seq`.
  - `H - 255 ≤ seq ≤ H` and the bit is not yet set: accept and set the bit.
  - bit already set, or `seq < H - 255`: drop (`replay` counter).
  - Window example (after accepting 0..9): seq 5 → drop (duplicate). seq 10 → accept. seq 300 → accept (H = 300). Now the window floor is 300 - 255 = 45, so seq 44 → drop (too old) and seq 45 → accept.

### 6.4 Envelope sizes
`datagram_len = 20 + plaintext_len + 16`. A UDP datagram shorter than 36 + the minimum plaintext for its msg_type is dropped. A TCP frame has `len = 20 + plaintext_len + 16 ≤ 4096`, so the control plaintext is at most 4060 bytes.

---

## 7. Control messages (stream 0x01, TCP 5010, encrypted)

`msg_type` is in the secure header, and the plaintext is the payload only. Types `0x80`-`0xFE` are optional extensions: unknown ones MUST be ignored. Unknown types below `0x80` are a protocol error: close. Reserved fields MUST be sent as 0 and ignored on receipt. A payload length that differs from the exact size in this table is a protocol error (`MALFORMED`).

| Type | Name | Dir | Plaintext layout (BE) | Size |
|---|---|---|---|---|
| 0x10 | SESSION_CONFIG | h→p | `sample_rate u32 (=48000)`, `mode u8` (1 PCM16, 2 PCM24, 3 FLAC16, 4 FLAC24), `playout_delay_ms u16` (60..500, default 150), `bass_mgmt u8` (0/1), `crossover_hz u16` (=140), `upmix u8` (0 discrete, 1 VIRTUAL_5_1), `reserved u8` | 12 |
| 0x11 | ROLE_REQUEST | p→h | `role u8` (0..5, or 0xFF = any free) | 1 |
| 0x12 | ROLE_ASSIGN | h→p | `role u8` (0..5, or 0xFF = standby), `role_offset_us i32` (-100000..+100000) | 5 |
| 0x13 | STREAM_START | h→p | `stream_epoch u32` (≥1, rises by 1 for each start), `start_pts_us u64`, `mode u8` | 13 |
| 0x14 | STREAM_STOP | h→p | `stream_epoch u32`, `reason u8` (0 user, 1 source ended, 2 error, 3 reconfigure) | 5 |
| 0x15 | ROLE_DENIED | h→p | `role u8`, `reason u8` (1 taken, 2 invalid) | 2 |
| 0x16 | ROSTER | h→p | `count u8 (0..6)`, then `count ×` {`peer_id u8`, `role u8`, `state u8` (0 standby, 1 playing, 2 calibrating), `name_len u8 (0..32)`, `name`} | 1..217 |
| 0x20 | TELEMETRY | p→h, 1 Hz | `rtt_us u32`, `offset_us i64`, `offset_sigma_us u32`, `pll_ppm_x100 i32`, `buffer_ms u16`, `pkts_received u32`, `fec_recovered u32`, `lost u32`, `late u32`, `auth_fail u32` | 42 |
| 0x30 | CAL_ARM | h→calibrator | `cal_id u32`, `capture_start_pts_us u64`, `capture_ms u16` (MUST equal `500 × (slot_count + 1)`, so 1000..3500), `slot_count u8 (1..6)`, then `slot_count ×` {`role u8`, `chirp_pts_us u64`} | 15 + 9n |
| 0x32 | CAL_REPORT | calibrator→h | `cal_id u32`, `slot_count u8`, then `n ×` {`role u8`, `arrival_host_us u64`, `snr_db_x10 u16`, `status u8` (0 ok, 1 not found, 2 ambiguous)} | 5 + 12n |
| 0x33 | CAL_RESULT | h→p | `cal_id u32`, `role_offset_us i32` (the new total, which replaces the ROLE_ASSIGN value), `status u8` (0 applied, 1 unchanged: slot failed) | 9 |
| 0x34 | CAL_ABORT | either | `cal_id u32`, `reason u8` (1 busy: busy, no stream, or no assigned roles; 2 timeout: report deadline passed; 3 mic error: the target peer lacks `MIC_CALIBRATOR`, or its mic failed; 4 user: the setup changed mid-calibration, or an operator or user abort). A refusal of a `CAL_REQUEST` uses `cal_id = 0` (§13 H2) | 5 |
| 0x35 | CAL_REQUEST | p→h | `reserved u32` | 4 |
| 0x40 | KEEPALIVE | either, every 2 s | `mono_us u64` | 8 |
| 0x7E | BYE | either | `reason u8` (0 normal, 1 shutdown, 2 kicked, 3 protocol error) | 1 |

Sequence after authentication: the host sends `SESSION_CONFIG`, `ROLE_ASSIGN` (standby or a remembered role) and `ROSTER`, then `STREAM_START` if it is streaming. Roles are **unique**. The host is authoritative, and a request for a taken role gets `ROLE_DENIED`. The host re-sends `ROSTER` whenever membership or roles change. A configuration change mid-stream is done with `STREAM_STOP reason 3` → `SESSION_CONFIG` → `STREAM_START epoch+1`.

---

## 8. Audio stream (stream 0x02, UDP 5011)

### 8.1 Global format
- **48 000 Hz only** in v1. Peers MUST reject `SESSION_CONFIG.sample_rate ≠ 48000`. Each peer stream carries **one mono channel**: the peer's role.
- The emitted sample clock **is** host CLOCK_MONOTONIC at exactly 48 kHz:
  `pts_us(stream_pos) = start_pts_us + floor(stream_pos × 1 000 000 / 48 000)`.
  A host whose source clock is not tied to CLOCK_MONOTONIC MUST correct its drift on the capture side before packetizing. That covers Android `AudioRecord` and hardware-clocked PipeWire sources. It does so with `soundshare_core::capture_clock` (§8.7). Receivers MUST drop packets whose `pts_us` differs from the formula by more than 1 µs.
- `start_pts_us = host_now + playout_delay_ms × 1000 + 50 000` at the moment of `STREAM_START`.
- Lossless only. **No Opus or any lossy codec, anywhere** (the verifier greps for `opus`).

### 8.2 Codecs and exact payload framing
| codec id | Name | Sample encoding | Allowed `sample_count` |
|---|---|---|---|
| 0x01 | PCM_S16BE | signed 16-bit, 2 bytes, MSB first | 480 (mode PCM16, 10 ms, 960 B); 512 (FLAC16 fallback, 1024 B) |
| 0x02 | PCM_S24BE | signed 24-bit **packed**, 3 bytes, MSB first | 240 (mode PCM24, 5 ms, 720 B); 256 (FLAC24 fallback, 768 B) |
| 0x03 | FLAC | one subset FLAC frame (§8.4) | 512 (10.667 ms) |

Allowed `(mode, codec, sample_count, flags)` combinations. Anything else is dropped:
- PCM16: `(0x01, 480)`
- PCM24: `(0x02, 240)`
- FLAC16: `(0x03, 512)`, or `(0x01, 512, FALLBACK_SPLIT)`
- FLAC24: `(0x03, 512)`, or `(0x02, 256, FALLBACK_SPLIT)` sent **twice** (stream_pos p and p+256)

`payload_len` MUST equal `sample_count × bytes_per_sample` for PCM.

### 8.3 AUDIO_DATA (msg_type 0x01, h→p): plaintext = 32-byte inner header + payload
| off | size | field |
|---|---|---|
| 0 | 4 | stream_epoch |
| 4 | 4 | fec_group (data packet k of the epoch → `k / 4`) |
| 8 | 1 | fec_index (`k % 4`, 0..3) |
| **9** | 1 | codec (**start of the FEC-protected region**) |
| 10 | 1 | flags: bit0 EPOCH_START (k = 0), bit1 FALLBACK_SPLIT, bit2 CAL_SIGNAL, bits 3-7 = 0 |
| 11 | 1 | reserved = 0 |
| 12 | 2 | sample_count |
| 14 | 2 | payload_len (≤ 1400) |
| 16 | 8 | stream_pos (sample index of the first sample within the epoch, starts at 0) |
| 24 | 8 | pts_us |
| 32 | payload_len | payload |

Continuity: `stream_pos[k+1] = stream_pos[k] + sample_count[k]`.
**FEC-protected region** of a data packet = plaintext bytes `[9, 32 + payload_len)`, length `23 + payload_len`.

### 8.4 FLAC frame framing (FLAC16 / FLAC24)
- Exactly **one** FLAC frame per AUDIO_DATA packet: frame header + 1 subframe + CRC-16. No `fLaC` marker, no STREAMINFO, no metadata blocks on the wire.
- Frame header MUST be: blocking strategy 0 (fixed), block-size code `0b1001` (= 512), sample-rate code `0b1010` (48 kHz), channel assignment `0b0000` (mono), sample-size code `0b100` (16-bit) or `0b110` (24-bit), and frame number (UTF-8 coded) = `stream_pos / 512`, with a valid CRC-8. Every frame can therefore be decoded on its own.
- Subset constraints: LPC order ≤ 12, Rice partition order ≤ 8, any of CONSTANT, VERBATIM, FIXED or LPC subframes, wasted-bits allowed.
- Peer decoder: build it from this synthetic 34-byte STREAMINFO (min/max block 512, min/max frame 0, 48 kHz, 1 ch, total 0, MD5 0):
  - 16-bit: `020002000000000000000bb800f00000000000000000000000000000000000000000`
  - 24-bit: `020002000000000000000bb801700000000000000000000000000000000000000000`

  The decoder MUST reject any frame whose header disagrees with the session (rate, depth, channels, block size) or whose CRC-8 or CRC-16 fails. The decoded output MUST be exactly 512 samples.
- **Size cap and fallback:** if an encoded frame is larger than **1400 bytes** (only possible for 24-bit noise-like input, since the 16-bit worst case is about 1043 B), the host MUST send those 512 samples instead as PCM fallback packets (§8.2) with `FALLBACK_SPLIT` set. Each fallback packet uses one FEC slot.
- Encoder: pure Rust (`flacenc`). Decoder: pure Rust (`symphonia` FLAC). **No C dependencies (no libFLAC).**

### 8.5 AUDIO_SUBSCRIBE (msg_type 0x10, p→h): plaintext 8 bytes
`stream_epoch u32` (0 = current), `recv_buffer_ms u16`, `reserved u16`. The peer sends it every **1 s** from its audio socket after authentication. The host sends audio to the latest valid source `ip:port` and **stops 5 s after the last subscribe**. The host caps subscribes at 5/s per peer.

### 8.6 Datagram sizes
| Packet | Size (bytes) | Rate per peer |
|---|---|---|
| PCM16 data | 20 + 32 + 960 + 16 = **1028** | 100/s data + 25/s parity ≈ 1.03 Mbit/s |
| PCM24 data | 20 + 32 + 720 + 16 = **788** | 200/s + 50/s ≈ 1.58 Mbit/s |
| FLAC data (max) | 20 + 32 + 1400 + 16 = **1468** | 93.75/s + 23.4/s (typically about 50% of PCM bit-rate) |
| Parity (max) | 20 + 12 + (23 + 1400) + 16 = **1471** | |
| AUDIO_SUBSCRIBE | 44 | 1/s |

At 6 peers × PCM24, about 9.5 Mbit/s goes to the host's uplink. This is fine on 802.11ac and above. On 2.4 GHz 802.11n the UI SHOULD recommend PCM16 or FLAC.

### 8.7 Capture-side drift correction (`soundshare_core::capture_clock`; W4 decision: core owns it)
**Ownership.** All estimation and resampling lives in `soundshare-core`. It is pure logic: no I/O, no threads, no `unsafe`, and deterministic. `soundshare-linux` and `soundshare-jni` only push PCM and timestamp pairs. The corrector runs **before** upmix and bass management, on the capture's own channel count. Its output is the 48 kHz stream whose `stream_pos` / `pts` follow §8.1 exactly.

**Model.**
- An input frame index `frame_pos` counts every frame pushed, from 0 = the first frame ever pushed.
- The corrector keeps a least-squares fit `F(t) = a + b·t`, the input frame position captured at host monotonic time t. `b` is the measured capture rate in frames per second of CLOCK_MONOTONIC.
- **Output frame `n` (= `stream_pos`) is the input signal evaluated at fractional input position `p(n) = F(anchor_ns + n·10⁹/48000)`.** Input positions below 0 read as silence.
- Constant timestamp offsets (buffer or driver delay) shift only the latency, never the rate, so they are harmless as long as they are consistent.

**Anchor.** `anchor_ns = start_pts_us·1000 − playout_delay_ms·10⁶ − 50·10⁶`. This is the `host_now` used in §8.1's `start_pts` formula. Capture-to-presentation latency is therefore exactly `playout_delay_ms + 50 ms`. Capture MUST already be running, with at least one `observe()`, before `STREAM_START` is sent.

**API (exact).**
```rust
pub struct CaptureClockParams {
    pub nominal_rate_hz: u32,    // source nominal rate: 48_000 for AudioRecord and the PipeWire sink; 8_000..=48_000 (W-B, D17)
    pub update_interval_ms: u32, // 100: at most one accepted timestamp per 100 ms of mono time; extras are ignored (not errors)
    pub window_s: f64,           // 30.0: least-squares window (points older than this are dropped). Capture-only default (D16)
    pub max_points: usize,       // 512 (≥ 300 points that a 30 s window holds at 1 point / 100 ms). Capture-only default (D16)
    pub min_span_s: f64,         // 1.0: until the points span this, the slope is nominal_rate_hz (fit only the intercept)
    pub outlier_us: f64,         // 2_000.0: a point whose |residual| vs the current fit exceeds this is rejected
    pub phase_tc_s: f64,         // 2.0: phase-correction time constant
    pub ppm_limit: f64,          // 1_000.0: clamp of the ratio around nominal (same ±0.1 % as §11.2)
    pub resync_us: f64,          // 20_000.0: hard-resync threshold on |phase_err_us|
}
impl Default for CaptureClockParams { /* the values above */ }

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct CaptureClockStatus {
    pub rate_hz: f64,        // fitted b once the points span ≥ min_span_s (even while clock_fault); nominal before that
    pub ppm: f64,            // (rate_hz / nominal_rate_hz − 1) · 1e6, unclamped
    pub ratio: f64,          // input frames consumed per output frame for the current block
    pub phase_err_us: f64,   // (p(n) − q(n)) / rate_hz · 1e6 at the last block boundary
    pub locked: bool,        // span ≥ min_span_s && |ppm| ≤ ppm_limit
    pub clock_fault: bool,   // |ppm| > ppm_limit (ratio is being clamped)
    pub resyncs: u64,
    pub rejected_points: u64,
    pub fit_restarts: u64,   // rule 2 outlier restarts + rule 5 recoveries (D17)
}

pub struct CaptureDriftCorrector { /* … */ }
impl CaptureDriftCorrector {
    /// channels 1..=6 (else Error::InvalidArg); nominal_rate_hz outside 8_000..=48_000 → Error::Unsupported (D17:
    /// the default PLL sinc table is only alias-free for r_nom ≤ 1; > 48 kHz sources use the file path, §2.1).
    pub fn new(params: CaptureClockParams, channels: usize, anchor_ns: i64) -> Result<Self>;
    /// Input frame `frame_pos` was captured at CLOCK_MONOTONIC `mono_ns`. Either value going
    /// backwards (vs the last accepted point) → Error::InvalidArg, state unchanged.
    pub fn observe(&mut self, frame_pos: u64, mono_ns: i64) -> Result<()>;
    /// Appends interleaved input frames in [-1, 1). len % channels != 0 → Error::InvalidArg.
    pub fn push(&mut self, interleaved: &[f64]) -> Result<()>;
    /// Writes whole interleaved 48 kHz output frames into `out`; returns frames written.
    /// Never blocks; produces only frames whose input (plus taps/2 look-ahead) has been pushed.
    pub fn pull(&mut self, out: &mut [f64]) -> usize;
    pub fn status(&self) -> CaptureClockStatus;
}
```
**Control law (block = 4800 output frames = 100 ms; ratio is constant within a block).**
- Resampling uses the existing `resampler::Resampler` (default PLL table), one per channel, all sharing one phase.
- `q(n)` is the input position the resampler will actually use for output `n`. At the very first output, `q(0)` is set to `p(0)` directly. That is not counted as a resync.
- At each block boundary:
  - `r_ff = b / 48000`
  - `ratio = r_ff + (p(n) − q(n)) / (phase_tc_s · 48000)`
  - clamp `ratio` to `r_nom · [1 − ppm_limit·1e-6, 1 + ppm_limit·1e-6]`, where `r_nom = nominal_rate_hz / 48000`.
- If `|phase_err_us| > resync_us`: drop (positive error) or repeat (negative error) `round(p(n) − q(n))` input frames, with a 2 ms raised-cosine crossfade (as in §11.2), then `resyncs += 1`. **The magnitude is clamped** (D17): a drop never exceeds the pushed-but-unconsumed input, and a repeat never exceeds the retained 1 s history.
- **No timestamps at all** (or only 1 point): run open-loop at exactly `ratio = r_nom`, with `locked = false`.

**Implementation rules (normative; they resolve the Phase 1 ambiguities):**
1. **Output pacing (corrected in rev 6).** `pull` produces output frame `n` only once every input frame the resampler actually reads for it has been pushed: **`pushed_frames ≥ floor(q(n)) + taps/2 + 1`**. `q(n)` is the real read position. **`p(n)` never gates output.** It only drives the control law, so an absurd fit can never stall `pull`. The rev 5 `max(p(n), q(n))` gate is withdrawn. The corrector never reads an unpushed frame and never invents one.
2. **Outliers (shared `LinearClockFit` behavior; this documents what is implemented and changes nothing for the PLL):**
   - Each candidate point's residual is taken against the **current** fit, evaluated at the point's `mono_ns`. With exactly one point, the current fit is the nominal slope through that point. With no points, the candidate is accepted.
   - `|residual| > outlier_us` → rejected (`rejected_points += 1`).
   - After **5 consecutive** rejections, the fit restarts: all earlier points are discarded and the 5th rejected point becomes the first point. `locked` is then false again until `min_span_s` is reached. Only points that pass rule 5's plausibility checks (a) and (c) can count toward, or become, a restart point.
   - The PLL gate (§11.2.3, jitter ≤ 100 µs ≪ 2 ms) never triggers this rule, so PG/PR/PS are unaffected.
3. **Degenerate fits.** With no timestamps, `q(0) = 0` and `p(n) = n·r_nom`. With exactly one point, `F` is the nominal slope through that point.
4. **Buffering bound.** At most **2 s of unconsumed input** plus **1 s of consumed history** is retained, in frames at `nominal_rate_hz`. A `push` beyond the unconsumed cap discards the oldest unconsumed frames. Any read of a discarded position, or of one older than the retained history, yields silence. Memory is at most `3 s × nominal_rate_hz × channels × 8 B`: 6.9 MB for 6 channels at 48 kHz, 2.3 MB for stereo.
5. **`observe()` plausibility (D17, core-side; core cannot read the clock).** A point is rejected with `Err(InvalidArg)`, state unchanged, `rejected_points += 1` and **not** counted toward rule 2, if:
   - (a) `frame_pos > frames_pushed_total + nominal_rate_hz`, i.e. a timestamp for a frame more than 1 s beyond the pushed input;
   - (b) it goes backwards against the last accepted point `(f0, t0)`: `frame_pos < f0` or `mono_ns ≤ t0`;
   - (c) `frame_pos − f0 ≥ nominal_rate_hz / 10` and `|((frame_pos − f0) / ((mono_ns − t0)·1e-9)) / nominal_rate_hz − 1| > 0.01`.
   - **Recovery:** if 5 consecutive points are rejected under (b) or (c), and those 5 are strictly increasing in both values, each passes (a), and each consecutive pair passes the 1 % rate test of (c), the fit restarts from those 5 points (`fit_restarts += 1`). This recovers from a genuine timestamp-domain jump. A hostile repeated pattern such as `(u64::MAX, i64::MAX) ×5` fails (a) and the strict-increase test, so it can never become the fit.
6. **Re-base on restart (D17).** On every fit restart (rule 2 or rule 5), the corrector adds a constant offset to `p(n)` so that `p(n) = q(n)` at the restart. No resync happens, `phase_err_us` restarts from 0, and output stays continuous. Rate tracking then continues from the new fit.

**Timestamp sources.**
- *Android (jni):* each `nativeHostSubmitPcm` passes `captureMonoNs`, the CLOCK_MONOTONIC time of the buffer's first frame (§16.2). Native calls `observe(frames_submitted_before_this_buffer, captureMonoNs)` and skips the call when `captureMonoNs == 0`.
- *Linux:* in the PipeWire process callback, `observe(frames_received_before_this_buffer, pw_time.now)` using `pw_stream_get_time_n`. If the graph is timer-driven, the fit simply measures about 0 ppm.

**Sustained clock fault: host action (W-2, D18; implemented in linux and jni, not core).**
- The host reads `CaptureClockStatus.clock_fault` once per corrector block (4800 output frames = 100 ms).
- After **100 consecutive blocks (10 s)** with `clock_fault == true`, the host stops the stream **exactly once**:
  1. it sends `STREAM_STOP {stream_epoch, reason 2 (error)}` to every connected peer (an existing message, no wire change);
  2. it stops the capture source and sends no further `AUDIO_DATA` or `AUDIO_PARITY` for that epoch;
  3. it **keeps the session**: TCP connections, pairing, roster, KEEPALIVE and the clock responder stay up, and the host returns to listening.
- There is **no automatic restart**. A user action starts a new epoch.
- The counter resets to 0 on any block with `clock_fault == false` and at every new epoch.
- Sources without a corrector (file, WAV, stdin) never trigger it.
- This bounds the out-of-envelope case (|d| > 1000 ppm). There, q-only pacing runs output `|d| − 1000` ppm fast, and a clamped crossfaded resync fires every block. That behavior is accepted for at most 10 s.

**Tests `soundshare-core` MUST pass** (simulated time, no sleeping):
- The true capture clock is `R = 48000·(1 + d·1e-6)` from `t0`.
- `observe` is called every 480 input frames, with uniform ±300 µs timestamp jitter from xorshift64* seeded `0x5353_3531`.
- The input is a 1 kHz sine at −1 dBFS of capture time.

| ID | Case | Pass criteria |
|---|---|---|
| CT1 | d ∈ {−900, −200, 0, +200, +900}, 120 s, default params | at **every block boundary (each 100 ms) with t ≥ 15 s**: `locked`, `\|phase_err_us\| ≤ 250`, `\|ppm − d\| ≤ 10`; output frames produced between host t = 15 s and 75 s = 2 880 000 ± 48 |
| CT1e | clamp edge: d = ±1000, 120 s, default params | ratio inside the clamp at every block; no panic; output frames between t = 15 s and 75 s = 2 880 000 ± 48. **No assertion** on `locked`, `ppm` or `phase_err_us`, because d sits exactly on `ppm_limit` and `locked` may toggle |
| CT2 | d = ±1500, 60 s | `clock_fault` true, ratio always inside the clamp, `resyncs ≥ 1`, no panic, no unbounded buffering (pending input ≤ 1 s) |
| CT3 | d = 0, no jitter | after 15 s `\|ratio − 1\| ≤ 1e-9`; output THD+N ≤ −100 dBFS (same criterion as §11.2) |
| CT4 | bad input | a backwards `frame_pos` or `mono_ns` gives `Err(InvalidArg)` and a status unchanged apart from `rejected_points += 1`; `push` with `len % channels ≠ 0` gives `Err`; one point offset by 5 ms gives `rejected_points += 1` and a ppm change < 1 |
| CT5 | d = +200, 60 s; `observe` suppressed for capture times t ∈ [30 s, 33 s) while PCM is still pushed | `resyncs == 0` over the **whole run**; `\|phase_err_us\| ≤ 250` at **every block boundary with t ≥ 15 s**, which includes the gap and the 27 s after it. Before 15 s, the start-up transient is excluded (about 320 µs at t ≈ 1.15 s is expected, when the fit first reaches its 1 s span) |
| CT6 | nominal 44 100 Hz, d = 0 | output 2 880 000 ± 48 frames per 60 s; `ratio` ≈ 0.91875 |
| CT7 | never `observe` | `ratio == r_nom` exactly, `locked == false`, output count follows the nominal mapping |
| CT8 | determinism | two identical runs give bit-identical output |
| CT9 | hostile `observe` (D17): CT1 harness, d = +200; at t = 20 s call `observe(u64::MAX, i64::MAX)` 5 times | each call gives `Err(InvalidArg)`; `rejected_points` +5; `fit_restarts` unchanged; the CT1 criteria still hold at every block with t ≥ 15 s, including the output count |
| CT10 | plausibility categories and recovery (D17): CT1 harness, d = +200 | (a) `frame_pos = pushed + 48 001`, (b) backwards, and (c) a point 100 ms later at +2 % rate each give `Err` with only `rejected_points` changed. Then, from t = 30 s, every later `mono_ns` is shifted by −2 s: after exactly 5 rejections `fit_restarts == 1`, `resyncs == 0` over the whole run, `\|phase_err_us\| ≤ 250` at every block with t ≥ 36 s, and every complete 1 s window of host time **after the first** yields 48 000 ± 48 output frames (no stall). The first window is excluded because it is partial: output starts at the anchor, t = 0.25 s in the harness |
| CT11 | W-B nominal range (D17) | `new()` with nominal 7 999, 48 001, 96 000 or 384 000 gives `Err(Unsupported)`; 8 000, 44 100 and 48 000 give `Ok` |

---

## 9. 4:1 XOR FEC

### 9.1 AUDIO_PARITY (msg_type 0x02, h→p): plaintext = 12-byte header + parity
| off | size | field |
|---|---|---|
| 0 | 4 | stream_epoch |
| 4 | 4 | fec_group |
| 8 | 1 | fec_index = **4** |
| 9 | 1 | group_size (4; 1..3 only for the last group before STREAM_STOP) |
| 10 | 2 | xor_len = max over the group of `(23 + payload_len_i)` |
| 12 | xor_len | parity = XOR over `i < group_size` of Region_i zero-padded to xor_len |

- The host sends parity **immediately after** the last data packet of the group. Groups never span epochs. When stopping mid-group, the host emits a parity with `group_size = number of data packets sent`.
- **Recovery (bit-exact):** if exactly one data packet `j` of a group is missing and the parity has arrived, `Region_j = parity XOR (Region_i zero-padded, all i ≠ j)`. Rebuild the packet from `stream_epoch`, `fec_group`, `fec_index = j` and Region_j: codec, flags, reserved, sample_count, payload_len, stream_pos, pts_us, payload = `Region_j[23 .. 23 + payload_len]`. Validate it exactly like a received packet: `payload_len ≤ xor_len - 23`, allowed combination, pts formula, continuity. The authenticity of the recovered packet follows from the authenticated inputs. Count it as `fec_recovered`.
- **Two or more losses in a group:** conceal (§11.4). There is no retransmission, ever.
- A receiver waits for recovery until that packet's playout deadline (§11.3), not longer.
- Added latency: one group is 40 ms (PCM16), 20 ms (PCM24) or 42.7 ms (FLAC). The minimum `playout_delay_ms` of 60 covers this.

---

## 10. Clock sync (stream 0x03, UDP 5012)

| Type | Name | Dir | Plaintext | Datagram |
|---|---|---|---|---|
| 0x01 | CLOCK_REQ | p→h | `t1_us u64` (peer monotonic, taken just before send) | 44 B |
| 0x02 | CLOCK_RESP | h→p | `t1_us u64` (echo), `t2_us u64` (host receive time, taken at socket read before decryption), `t3_us u64` (host send time, taken immediately before encryption) | 60 B |

- The peer takes `t4_us` at socket read, before decryption.
- `θ = ((t2 - t1) + (t3 - t4)) / 2` is the host-minus-peer offset (i64, floor division). `δ = (t4 - t1) - (t3 - t2)` is the RTT. Drop the sample if `δ < 0`, if `δ > 100 000`, or if `t1` does not match an outstanding request.
- Rate: **20 Hz** for the first 3 s after authentication and after any network change, then **4 Hz**. The host rate-limits CLOCK_REQ to 50/s per peer and replies only to authenticated requests.

### 10.1 Min-RTT Kalman (owned by `soundshare-core::clock`; peer side)
- **Min-RTT selection:** keep the last 8 accepted samples. After each new sample, take the one with the smallest δ. Feed it to the filter only if it has not been fed before.
- **State:** `x = [θ_us, skew_ppm]` (skew in µs/s). Prediction over Δt seconds: `F = [[1, Δt], [0, 1]]`, `Q = diag(q_θ·Δt, q_s·Δt)` with default `q_θ = 100 µs²/s` and `q_s = 0.01 ppm²/s`.
- **Measurement:** `z = θ_sample`, `H = [1, 0]`, `R = σ0² + ((δ - δ_floor)/2)²` with `σ0 = 150 µs`, where `δ_floor` is the minimum δ over the last 64 accepted samples.
- **Init:** `θ = z`, **`skew_ppm = 0`**, `P = diag((δ/2)², 100)`.
- **Outlier gate:** when locked, reject if `|z - θ_pred| > 4·sqrt(H P Hᵀ + R)`. After 5 rejections in a row, re-initialize.
- **Outputs:** `offset_us = θ`, `offset_sigma_us = sqrt(P00)`, `skew_ppm`. `clock_locked = (sqrt(P00) < 500) && (accepted ≥ 8)`.
- Conversion: `peer_time = host_time - θ`.

The constants are defaults in `soundshare-core` (`clock::KalmanParams::default()`). They live only there, because only peers consume them.

---

## 11. Scheduling, drift PLL and concealment (peer)

### 11.1 Target presentation time
```
target_dac_us(stream_pos) = pts_us(stream_pos) - θ + role_offset_us + nudge_us - device_latency_us
```
- `role_offset_us` is host-authoritative (ROLE_ASSIGN / CAL_RESULT). Positive means play **later**.
- `nudge_us` is peer-local: the UI changes it in ±1000 µs steps, limited to ±50 000. It is persisted in `SurroundDeviceCache`. Positive means later.
- **Total positive-shift clamp (D23):** `role_offset_us + nudge_us ≤ +100 000 µs`, which is the jitter buffer's 100 ms headroom (§14). The per-field ranges still apply as well. `device_latency_us` (which plays earlier) is not part of the clamp.
  - `Schedule::set_role_offset`, `Schedule::set_local_offsets` and `Playout::apply_offset_change` return `Err(InvalidArg)` **and change nothing** if the resulting pair would exceed the limit.
  - A `CAL_RESULT` cannot exceed it on its own, because results are clamped to [0, 100 000].
  - **Host-driven overflow:** if a `CAL_RESULT` or `ROLE_ASSIGN` would push `role_offset + current nudge` over the limit, the peer first **reduces its nudge to fit** (`nudge = 100 000 − role_offset`, never below the −50 000 floor, which the ranges guarantee). It then applies the pair as one step (§11.2.5).
  - **User-driven overflow:** a `nativeSetOffsets` that would exceed the limit returns `ERR_INVALID_ARG` (−1), changes nothing, and the UI shows exactly: "Total delay for this speaker can't exceed 100 ms."
- **Overflow-safe checks (MUST):** every range check on `role_offset_us`, `nudge_us` and `device_latency_us`, and the D23 sum, MUST be correct for **all** `i32` inputs, including `i32::MIN` and `i32::MAX`.
  - Use range containment, e.g. `(-50_000..=50_000).contains(&nudge_us)`, never `abs()`, which overflows at `i32::MIN`.
  - Compute the sum in `i64`: `i64::from(role_offset_us) + i64::from(nudge_us) ≤ 100_000`.
  - Any out-of-range value returns `Err(InvalidArg)` (`ERR_INVALID_ARG` at the JNI boundary) with nothing changed. It never panics or wraps.
- `device_latency_us` is peer-local and persisted per device model (0..200 000). It is the acoustic lag after the AAudio presentation timestamp. Positive means the device is late, so the peer schedules earlier.

### 11.2 Drift PLL (`soundshare-core::pll`, driven by `AAudioStream_getTimestamp(CLOCK_MONOTONIC)`)
- Every **100 ms**, read `(framePosition, timeNanos)`. Map `framePosition` to the `stream_pos` written at that output frame. The peer tracks this mapping across the resampler. Then `e_us = timeNanos/1000 - target_dac_us(that stream_pos)`. **Positive e = playing late.**
- `e_f += 0.2 × (e - e_f)`. Integrator `I += e_f × Δt`, limited so that `|Ki·I| ≤ 500 ppm`.
- `ppm = clamp(Kp·e_f/1000 + Ki·I/1000, -1000, +1000)` with defaults `Kp = 20 ppm/ms` and `Ki = 2 ppm/(ms·s)`.
- **Ratio** `r = 1 + ppm × 1e-6`, the input samples consumed per output sample, **clamped to [0.999, 1.001]**. `r > 1` speeds up playback.
- **Hard resync (gradual):** if `|e_f| > 20 ms`, drop or insert `round(e_f × 0.048)` input samples with a 2 ms raised-cosine crossfade, and reset `e_f` and the lock timer. **`I` is retained** (D15), so the seeded drift estimate survives. The output for that poll is `ppm = clamp(Ki·I/1000, ±1000)`. In SEEDING, `I` is 0 anyway. Re-seeding rules are in §11.2.1. **Steps** (one-poll jumps of more than 20 ms: startup misalignment, θ re-init, timeline changes) and every magnitude cap are handled by the plausibility gate of §11.2.4, which runs before this rule.
- `pll_locked = |e_f| < 500 µs` held for 2 s.
- **Bit-perfect scope (user-approved):** the ±0.1 % resampling happens **only at playback, on the peer**. The wire stays lossless (PCM/FLAC + XOR FEC), and "bit-perfect" in this project means the transport and the host path for **file sources** (§12.2), never capture sources and never the speaker output.
- **Resampler:** polyphase windowed-sinc, ≥ 32 taps, ≥ 256 phases with linear interpolation between phases. Required: THD+N ≤ -100 dBFS for a 1 kHz -1 dBFS sine at `r = 1.0005`. Cubic or Hermite interpolation is **not** acceptable.


#### 11.2.1 Integrator seeding (D15, user-approved 2026-11-26)
The gains `Kp`, `Ki`, `α` and all limits above are **unchanged**. Seeding only sets the integrator's starting value. It then refines it from timestamps for the first 10 s, so the loop does not have to integrate the clock drift from zero (≈ 830 µs peak and ≈ 53 s settling without seeding).

**Drift to cancel.** `u* = skew_ppm − dac_ppm`, in ppm. This is the correcting ppm that holds `e` constant.
- `skew_ppm` is the Kalman skew (§10.1, host relative to peer, positive = host fast). It is used **only while `clock_locked`**.
- `dac_ppm = (rate_hz / nominal_rate_hz − 1)·10⁶`, where `rate_hz` is the least-squares slope of AAudio `framePosition` against `timeNanos` (peer CLOCK_MONOTONIC). `nominal_rate_hz` is the AAudio stream's sample rate (48 000).
- Sign check: a DAC running fast needs `ratio < 1`, and a host clock running fast needs `ratio > 1`.

**Shared code (exact).** The fit is the least-squares estimator inside §8.7, factored into a crate-internal type that both users share. §8.7's behavior does not change:
```rust
pub(crate) struct LinearClockFit { /* … */ }
impl LinearClockFit {
    pub(crate) fn new(window_s: f64, max_points: usize, min_interval_ms: u32, outlier_us: f64, nominal_rate_hz: u32) -> Self;
    pub(crate) fn observe(&mut self, frame_pos: u64, mono_ns: i64) -> Result<bool>; // Ok(false): skipped (interval) or rejected (outlier); Err(InvalidArg): went backwards
    pub(crate) fn rate_hz(&self) -> Option<f64>;   // LS slope in frames/s; None with < 2 points
    pub(crate) fn span_s(&self) -> f64;
    pub(crate) fn len(&self) -> usize;
    pub(crate) fn clear(&mut self);
}
```
- **Shared:** the monotonicity check, minimum-interval acceptance, outlier rejection (§8.7 rule), window and `max_points` eviction, and the slope.
- **Not shared:** the intercept, anchor and phase logic (`F(t)`, `p(n)`), the §8.7 ratio law, and the resampler.
- **Parameters:** `CaptureDriftCorrector` uses its `CaptureClockParams` defaults, **`(30.0, 512, 100, 2000.0, nominal)`** (D16). PLL seeding uses **`(10.0, 128, 50, 2000.0, 48000)`**, unchanged. The two are separate instances with different constructor arguments of the same type. The 50 ms interval means 100 ms polls with jitter are never skipped.

**API (exact; additions to `soundshare_core::pll`, existing `update()` kept as the bare PI step).**
```rust
pub struct SeedParams {
    pub min_s: f64,                 // 1.5   earliest SEEDING exit
    pub max_s: f64,                 // 3.0   latest SEEDING exit
    pub min_points: usize,          // 8
    pub min_span_s: f64,            // 1.0
    pub fallback_min_points: usize, // 2
    pub fallback_min_span_s: f64,   // 0.5
    pub refine_every_s: f64,        // 1.0
    pub refine_end_s: f64,          // 10.0  (elapsed since start_seeding)
    pub seed_limit_ppm: f64,        // 500.0 (= integ_limit_ppm)
    pub reseed_resyncs: u32,        // 3
    pub reseed_window_s: f64,       // 60.0
}
impl Default for SeedParams { /* the values above */ }
#[derive(Clone, Copy, Debug, PartialEq, Eq)] pub enum PllState { Seeding, Refining, Tracking }
#[derive(Clone, Copy, Debug, PartialEq, Eq)] pub enum SeedQuality { Full, DacOnly, None }

impl DriftPll {
    pub fn with_seed_params(params: PllParams, seed: SeedParams) -> Self; // new(p) == with_seed_params(p, SeedParams::default())
    /// Full reset (I = 0, e_f unset, fit cleared, resync history cleared), elapsed = 0, state = Seeding.
    pub fn start_seeding(&mut self);
    /// The single entry point used by soundshare-jni every 100 ms.
    /// aaudio_ts = Some((framePosition, timeNanos)) from AAudioStream_getTimestamp(CLOCK_MONOTONIC), None if it failed.
    /// skew_ppm = Some(Kalman skew) only while clock_locked.
    pub fn poll(&mut self, e_us: f64, dt_s: f64, aaudio_ts: Option<(u64, i64)>, skew_ppm: Option<f64>) -> PllUpdate;
    /// New STREAM_START epoch on the same session and the same AAudio stream: e_f unset, lock timer = 0; I and state kept.
    pub fn on_new_epoch(&mut self);
    pub fn state(&self) -> PllState;
    pub fn seed_quality(&self) -> Option<SeedQuality>; // None while Seeding
    pub fn seed_ppm(&self) -> Option<f64>;             // last applied u (seed or refinement)
}
// PllUpdate gains `pub state: PllState`, plus (rev 6, D17):
//   `pub resync_kind: Option<ResyncKind>`: Some iff resync_samples is Some; identifies the phase-zeroing
//      resync explicitly (replaces the |n| ≤ 960 harness heuristic);
//   `pub held: bool`: true iff the §11.2.4 gate held this measurement.
// #[derive(Clone, Copy, Debug, PartialEq, Eq)]
// pub enum ResyncKind { PhaseZero, Gradual, Step, Reanchor, CappedInsert }
// PllParams gains `pub capacity_us: f64` (default 250_000.0; jni sets (playout_delay_ms + 100)·1000 from SESSION_CONFIG).
// TELEMETRY wire fields are unchanged.
```

**State machine** (`elapsed` = time since `start_seeding`, summed from `dt_s`):
- **Entering SEEDING.** `start_seeding()` is called on:
  - AAudio stream open or re-open, including after `AAUDIO_ERROR_DISCONNECTED` or a route change;
  - every new authenticated session (a rejoin);
  - the re-seed rule below.
- **SEEDING.** On each poll, in this order:
  1. `fit.observe(ts)` if `ts` is Some.
  2. `e_f` filter. The first measurement is taken as is.
  3. If `|e_f| > 20 ms`, startup hard resync. It does not count toward re-seeding.
  4. **Output `ratio = 1.0`, `ppm = 0`.** The PI does not run.
- **SEEDING exit (checked after step 3).**
  - **Full:** `elapsed ≥ min_s` ∧ `fit.len() ≥ 8` ∧ `fit.span_s() ≥ 1.0` ∧ **`fit.rate_hz().is_some()`** (dac defined) ∧ `skew_ppm.is_some()`.
  - Otherwise, at `elapsed ≥ max_s` (3.0 s), the fallback applies:
    - `fit.len() ≥ 2` ∧ `span ≥ 0.5` ∧ `fit.rate_hz().is_some()` → **Full** if skew is present, otherwise **DacOnly** (skew term taken as 0).
    - Fewer points than that → **None** (`u0 = 0`). This is the plain §11.2 loop.
- **On exit:**
  1. `u0 = clamp(skew.unwrap_or(0) − dac_ppm, ±seed_limit_ppm)`.
  2. **`I = 1000·u0/Ki`**, so the integrator's output equals `u0`.
  3. **Phase zeroing:** a hard resync of `round(e_f × 0.048)` samples, skipped if 0. It does not count toward re-seeding.
  4. `e_f = 0`, and the filter continues from 0.
  5. State becomes REFINING, or TRACKING if quality is None. That exit poll still outputs `ratio = 1.0` plus the resync. The PI starts on the next poll.
- **REFINING (until `elapsed ≥ refine_end_s`).**
  - `fit.observe(ts)` continues.
  - At the first poll with `elapsed ≥ m·refine_every_s`, for each m = 2, 3, … 10:
    - `u_new = clamp(skew.unwrap_or(0) − dac_ppm, ±seed_limit_ppm)`
    - `I += 1000·(u_new − u_applied)/Ki`, then the integrator clamp
    - `u_applied = u_new`
    - DacOnly is upgraded to Full once skew is present.
  - Then the normal PI step runs: filter → resync check → `I += e_f·Δt` → clamp → output.
  - At `elapsed ≥ refine_end_s`: `fit.clear()`, and the state becomes **TRACKING**.
- **TRACKING.** The §11.2 PI loop, unchanged except that a hard resync retains `I`.
  - **Re-seed rule:** if `reseed_resyncs` (3) TRACKING or REFINING hard resyncs fall within any sliding `reseed_window_s` (60 s), call `start_seeding()`.
- **New epoch, same session and same AAudio stream:** `on_new_epoch()`. No re-seed, because the drift estimate is still valid.
- **Timestamp loss:** `aaudio_ts = None` polls simply add no fit point. If SEEDING never collects enough points, the `max_s` fallback applies. Timestamps rejected by jni (§11.2.4) never reach `poll`.

#### 11.2.2 Sync target (normative, D15)
Each speaker's true presentation error `e_true` is the actual DAC presentation time of a `stream_pos`, in host time, minus its §11.1 target. It MUST stay within **±250 µs at the 95th percentile from 10 s after stream start or rejoin**. That moment is `start_seeding`. It also MUST NOT exceed **500 µs at any point after 2 s**. Any two speakers therefore stay within about 500 µs of each other.
- In the field, `e_f` (telemetry) is the observable proxy, and Phase 3 calibration measures acoustic alignment.
- The normative check is the simulation gate in §11.2.3.
- The design envelope for tracking is `|skew − dac| ≤ 450 ppm`. Steady drift beyond ±500 ppm cannot be held with the unchanged limits (Kp would need 25 ms of error). It is covered only by the robustness cases.

#### 11.2.3 PLL simulation gate (normative; `soundshare-core` test, deterministic)
**Harness.** Simulated time only, no sleeping. `DriftPll::default()` gains with default `SeedParams`, driven only through `start_seeding()` and `poll()`.
- **Step:** `dt = 0.1 s`, steps j = 1..3000 (300 s), `t = j·0.1`.
- Per step, in order:
  1. Plant: `e_true += (D − u)·0.1` with `D = skew_true − dac_true` (µs/s). `u` is the `ppm` returned by the previous `poll` (0 before the first poll).
  2. Measurement: `e = e_true + 150·g` (µs), with `g` from RNG_θ.
  3. AAudio timestamp (always supplied):
     - `framePosition = round_half_even(48000·(1 + dac_true·1e-6)·t)`
     - `timeNanos = round_half_even(t·1e9 + J·1000·(2·v − 1))`, with `v` from RNG_ts and J in µs.
  4. Skew: `skew_ppm = Some(skew_true + 2.0)` (a fixed +2 ppm Kalman bias) if `t ≥ lock_at`, else `None`.
  5. `poll(e, 0.1, Some(ts), skew)`. If it returns `resync_samples = Some(n)`, the plant applies `e_true −= n / 0.048`.
- **RNG:** xorshift64*. On each call: `x ^= x >> 12; x ^= x << 25; x ^= x >> 27; out = x · 0x2545F4914F6CDD1D` (wrapping).
  - `uniform = (out >> 11) · 2⁻⁵³`
  - `g = sqrt(−2·ln(1 − u₁))·cos(2π·u₂)`, using two consecutive uniforms per Gaussian.
  - Each step draws one Gaussian from RNG_θ and one uniform from RNG_ts.
  - Seeds: `RNG_θ = 0x5353_3531_504C_4C31 + k`, `RNG_ts = 0x5353_3531_5453_4A31 + k` (wrapping add). **Every case runs k = 0..7, and every k must pass.**
- **Metrics** on `e_true` after each step:
  - `p95` = nearest-rank 95th percentile of `|e_true|` over steps with `t ≥ 10 s` (sort ascending, index `ceil(0.95·N) − 1`).
  - `max2` = max `|e_true|` over `t ≥ 2 s`.
  - `resyncs` counts every update with `resync_kind` ≠ `PhaseZero`. This gives the same counts as rev 4 (the gate of §11.2.4 never fires in these cases).

| ID | dac_true (ppm) | skew_true (ppm) | D | lock_at (s) | J (µs) | Pass criteria (every k) | Reference model, worst over k |
|---|---|---|---|---|---|---|---|
| PG1 | −20 | +30 | +50 | 0 | 20 | p95 ≤ 250, max2 ≤ 500, resyncs = 0, quality Full, Tracking at t ≥ 10 s | 82.7 / 164.2 |
| PG2 | +35 | −15 | −50 | 0 | 20 | same | 88.4 / 160.8 |
| PG3 | 0 | 0 | 0 | 0 | 20 | same | 79.2 / 143.6 |
| PG4 | −300 | +150 | +450 | 0 | 20 | same | 182.0 / 343.3 |
| PG5 | +300 | −150 | −450 | 0 | 20 | same | 197.5 / 361.5 |
| PG6 (rejoin, late clock lock) | −20 | +30 | +50 | 2.2 | 20 | same (SEEDING waits for lock) | 65.7 / 115.0 |
| PG7 (coarse timestamps) | −20 | +30 | +50 | 0 | 100 | same | 88.5 / 172.1 |
| PR1 (robustness) | −600 | +400 | +1000 | 0 | 20 | no panic; `|ppm| ≤ 1000` always; `seed_ppm` = +500 (clamped); 1 ≤ resyncs ≤ 6. **Not** a latency gate | resyncs 3 |
| PR2 (robustness) | +600 | −400 | −1000 | 0 | 20 | mirror of PR1 (`seed_ppm` = −500) | resyncs 3 |
| PS (harness sanity) | −20 | +30 | +50 | 0 | 20 | same plant, but seeding disabled (`update()` only): 700 ≤ max2 ≤ 950 µs. This shows the plant matches the unseeded loop | max2 830.5 |

- The reference model is the architect's independent Python implementation of this exact harness (`pll_gate_sim.py`). Its numbers are informational; the pass criteria are what is normative.
- **Escalation (D15):** if any PG case fails in core, the engineer MUST NOT retune `Kp`, `Ki`, `α`, the limits or `SeedParams`, and MUST NOT loosen the criteria. The failure is reported to the coordinator, who escalates to the user.

#### 11.2.4 Step handling: plausibility gate, re-anchor and caps (W-A, D17)
The gains are unchanged, so this is not a D15 retune.
- `G = resync_us = 20 000 µs`.
- `C = capacity_us = (playout_delay_ms + 100) × 1000 µs`, the jitter-buffer capacity of §14. That is 160-600 ms, 250 ms by default.
- `C_samples = round(C × 0.048)`.

**Gate (in `poll`, before the `e_f` filter, in every state).** Let `dev = |e − e_f|` if `e_f` is set, otherwise `|e|`.
- `dev ≤ G`: normal processing (§11.2, §11.2.1).
- `dev > G`: the sample is a **candidate step**.
  - It is **confirmed** if the immediately preceding poll also produced a candidate `h` with `|e − h| ≤ G`. Then act on `e` (below).
  - Otherwise store `h = e` and return **held**: `held = true`, `ratio` and `ppm` unchanged from the previous poll, no resync. `e_f`, `I`, the lock timer and the seeding fit are untouched, and the held poll's timestamp is not added to the fit. `elapsed` still advances by `dt`.
  - A candidate not confirmed by the next poll is discarded as a glitch (`glitches += 1`).
- This is what makes a single bad measurement harmless, whatever its size.

**Action on a confirmed step** `e` (`n = round(e × 0.048)`; positive = late):
| Condition | `resync_kind` | Action |
|---|---|---|
| `\|e\| ≤ C` | `Step` | drop or insert `n` with the 2 ms raised-cosine crossfade |
| `e > C` | `Reanchor` | **O(1) re-anchor forward:** drop `n` through the bounded skip below. Work is O(capacity) whatever `n` is. 2 ms raised-cosine crossfade into whatever follows (silence if absent) |
| `e < −C` | `CappedInsert` | insert exactly **`C_samples`** of silence (`resync_samples = −C_samples`), with 2 ms fade-out before and fade-in after (the §11.4 `w(n)`). The remaining error is handled by later polls |

After any of the three: `e_f` is reset to 0, the lock timer to 0, **`I` is retained**, and the state machine stays where it is. SEEDING keeps its fit and `elapsed`. **Confirmed steps never count toward the "3 resyncs in 60 s" re-seed rule and never trigger re-seeding.** Only `Gradual` hard resyncs (`|e_f| > G` reached through the filter) count, as before. `PhaseZero` never counts. **The confirming poll itself** runs no PI step: it returns the previous `ratio` and `ppm` together with the resync, and does not add its timestamp to the seeding fit.

**Non-finite measurements (W-1, D18).** If `e` is NaN or ±∞, `poll` makes no update of any kind. `ratio` and `ppm` are unchanged, there is no resync, and `held = false`. **`elapsed` and the re-seed window clock (time since construction) still advance by `dt`**, because wall time passes and the seeding and refinement schedule is time-based. This matches `poll`, which adds `dt` before the non-finite check. `e_f`, `I`, the lock timer and the seeding fit are untouched, and the timestamp is not added to the fit. **Any pending candidate is discarded and counted as a glitch** (`glitches += 1`). A non-finite poll can therefore never bridge two candidates into a confirmed step.

**Caps and boundedness (normative for core):**
- No single insert exceeds `C_samples`. The total inserted silence pending in the stage never exceeds `C_samples`, so at most one capped insert is outstanding.
- `Playout::on_timestamp` MUST NOT call `poll` while inserted silence is still pending. It returns `None`.
- Drops may be any size, but `AudioReceiver::skip(n)` MUST cost O(min(n, capacity)). For `n ≥` the unread capacity it clears the ring and sets `read_pos = read_pos.saturating_add(n)`.
- `Stage.pos` and all stream-position arithmetic MUST saturate. There is no overflow or panic for any `n` up to `i64::MAX` in magnitude.
- Gradual, Step and PhaseZero inserts satisfy the cap by construction (`|e| ≤ C`).

**AAudio timestamp sanity (MUST, in soundshare-jni, before `Playout::on_timestamp`).** `now` is CLOCK_MONOTONIC taken at the `getTimestamp` call. A timestamp is accepted only if all of these hold:
1. `AAudioStream_getTimestamp(CLOCK_MONOTONIC)` returned `AAUDIO_OK`.
2. `0 < timeNanos` and `now − 1 s ≤ timeNanos ≤ now + 1 s`.
3. `framePosition ≤ device_frames_written`. This is the **AAudio device-frame domain**: every frame handed to the device, both ring samples and underrun silence. jni keeps that counter, and maps an accepted `framePosition` back to the `Playout` frame (`Playout::frames_rendered()` domain) through its underrun log before calling `on_timestamp`.
4. Against the last accepted `(fp0, t0)`: `framePosition ≥ fp0` and `timeNanos > t0`. If `Δt ≥ 50 ms` and `Δframe > 0`, also `|Δframe / (Δt·48 000) − 1| ≤ 0.01`. `Δframe = 0` (a device stall) is allowed.

A rejected timestamp is not passed on, so that poll makes no PLL update. A counter is incremented and a rate-limited log written. After **50 consecutive** rejections (5 s), jni treats it as an AAudio fault: it closes and reopens the stream, which calls `start_seeding` (§11.2.1), and resets `(fp0, t0)`. This sanity check is implemented as a pure, host-testable function `aaudio_ts_plausible(last: Option<(u64, i64)>, ts: (u64, i64), now_ns: i64, frames_rendered: u64) -> bool`. Its `frames_rendered` argument is the device-frame counter `device_frames_written`, not `Playout::frames_rendered()`.

**STREAM_START plausibility (peer; a semantic rule, no wire change).** Once the clock is locked, a `STREAM_START` with `start_pts_us > peer_now_us + θ + playout_delay_ms·1000 + 50 000 + 2 000 000` is invalid: it is more than 2 s beyond the §8.1 formula. The peer sends `BYE` reason 3 and closes the connection (`ERR_INVALID_STATE`). Past values are legitimate, because late joiners receive an old epoch's `start_pts`.

**Tests `soundshare-core` MUST pass** (using the §11.2.3 harness and PG1 parameters with k = 0 and `capacity_us = 250 000` unless stated; C_samples = 12 000):
| ID | Case | Pass criteria |
|---|---|---|
| RA1 | a single wild sample: at step j = 500 (t = 50.0 s) the measurement is `e = −5 000 000 000 µs` for that step only (as from `timeNanos = 0`) | that poll returns `held = true`; `glitches == 1`; no resync over the run other than the seeding `PhaseZero`; PG1 criteria (p95 ≤ 250, max2 ≤ 500) still hold |
| RA2 | forward step: at j = 500 the plant applies `e_true += 3 000 000 µs` once | j = 500 is held; j = 501 returns `resync_kind = Reanchor` with `n = round(e·0.048)`; exactly one Reanchor and no other step kinds over the run; `I` is bit-identical just before and after; `max \|e_true\| ≤ 500 µs` for t ≥ 52.2 s; p95 ≤ 250 µs over t ≥ 60 s |
| RA3 | backward step: at j = 500 the plant applies `e_true −= 3 100 000 µs` once. The harness models pending silence: after a CappedInsert of `n` it does not call `poll` for the next `ceil(\|n\|/4800)` steps, and the plant applies `e_true −= n/0.048` at the insert | exactly **12** CappedInsert updates, each with `n = −12 000`, then exactly one `Step` with `\|e\| ≤ C`; never more than 12 000 samples of inserted silence pending; `I` unchanged across the event; `max \|e_true\| ≤ 500 µs` from 2 s after that Step |
| RA4 | saturation (playout level, counting `SampleSource`) | `Stage` drops of `u64::MAX/2` (twice) and `i64::MAX` do not panic; positions saturate at `u64::MAX`; each skip performs at most `capacity/64 + 2` block reads |
| RA5 | invariance | every §11.2.3 PG1-PG7, PR1-PR2 and PS case with the gate active gives `held == 0`, `glitches == 0`, no Step, Reanchor or CappedInsert, and `e_true` trajectories bit-identical to the gate-less loop. The architect model shows max `\|e − e_f\|` ≤ 1.01 ms in every case and seed, far below G = 20 ms |
| RA6 (soundshare-jni) | `aaudio_ts_plausible` | rejects `timeNanos = 0`, `now + 1.001 s`, `now − 1.001 s`, a decreasing `framePosition`, a non-increasing `timeNanos`, `framePosition > device_frames_written` (device-frame domain, check 3), and an implied rate of +1.5 %; accepts a 48 kHz sequence with ±20 µs jitter and a stall (`Δframe = 0`). 50 consecutive rejections produce one reopen request |
| RA7 | non-finite between candidates (W-1): measurement-only events in the PG1 harness, k = 0. j = 500: `e = +5 000 000 µs`; j = 501: `e = NaN`; j = 502: `e = +5 000 000 µs`; j ≥ 503 normal | j = 500 is held; j = 501 makes no update and `glitches == 1`; j = 502 is held again as a new candidate; j = 503 discards it (`glitches == 2`). No `Step`, `Reanchor` or `CappedInsert` over the run, and PG1 criteria (p95 ≤ 250, max2 ≤ 500) still hold |

#### 11.2.5 Offset changes take effect instantly (D22, user decision 2026-11-28)
**Problem it solves.** If the PLL slewed an offset change in, a change below 20 ms would converge with a time constant of about 50 s. A second calibration within about a minute would then re-measure the unapplied remainder and roughly double the offsets, because §13 computes `new = old + delta` on the assumption that `old` is already in effect.

**Rule.** Every change of the peer's local timeline shift `S = role_offset_us + nudge_us − device_latency_us` (§11.1) **while a `Playout` exists** is applied as **one immediate crossfaded timeline step**. It is never slewed by the PLL.
- `Δ = S_new − S_old` µs; positive means play later.
- `n = −round_half_even(Δ × 0.048)` samples, in the stage convention (positive = drop, negative = insert).
- The step uses the Stage's existing crossfaded drop/insert, the same mechanism and 2 ms raised-cosine crossfade as a §11.2.4 `Step`. The residual timeline error is at most 0.5 sample (10.4 µs) of rounding.

**Triggers** (all of them, whichever comes first):
1. `CAL_RESULT` with `status 0` whose `role_offset_us` differs from the current value. `status 1` changes nothing.
2. `ROLE_ASSIGN` whose `role_offset_us` differs from the current value.
3. `nativeSetOffsets` (nudge or device latency) that changes `S`.

Before a `Playout` exists (before playback starts), the change only updates the `Schedule` and no step is made.

**Timing.** The step is applied **at the first render at or after receipt** of the trigger (or after the `nativeSetOffsets` call). A `CAL_RESULT` can only be sent after the calibrator's report, which needs the complete capture. Its receipt is therefore always after the calibration silence window has played out. The rule is equivalent to "the first render at or after max(CAL_RESULT receipt, capture end)" and needs no wire field.

**Interaction with the PLL** (the step is a known, intentional shift, not a measurement):
- It does **not** go through `poll` and produces no `PllUpdate`.
- `e_f`, `I` (bit-identical), the lock timer, the seeding fit, `elapsed` and the PLL state are all untouched.
- It never counts toward and never triggers re-seeding, and it is never counted as a glitch.
- **No poll is made for any timestamp whose `framePosition` (Playout frame domain) is earlier than the step's completion frame.** That is the output frame at which the stage has finished the shift: after the crossfade for a drop, or after the last inserted sample for an insert. `Playout::on_timestamp` returns `None` for those timestamps. The first poll afterwards therefore sees the same error as before the change, within ±1 sample, and the §11.2.4 gate never holds it.
- A §11.2.4 candidate pending at the moment of the change is **discarded without being counted** as a glitch, because its timeline no longer exists.

**Size.**
- **Drops** (Δ < 0) of any size use the bounded skip of §11.2.4.
- **Inserts** (Δ > 0) obey the §11.2.4 cap. An insert larger than `C_samples` is split into chunks of at most `C_samples` each, executed back to back, with the next chunk queued once the previous one has been consumed. Polls are suppressed until the last chunk completes.
- In practice calibration offsets are at most 100 ms, which is below C (≥ 160 ms), so a calibration result is always a single chunk.
- Positive shifts use up the jitter buffer's 100 ms headroom (§14). The D23 clamp (§11.1: `role_offset + nudge ≤ +100 000 µs`) guarantees they never exceed it. A positive step is therefore always at most 100 ms, which is below C, so it is always a single chunk. Chunking only remains reachable through device-latency changes and the OC4 test.

**Core API (exact; additions to `soundshare_core::playout`).**
```rust
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct OffsetStep {
    pub delta_us: i64,  // S_new − S_old, µs (positive = play later)
    pub samples: i64,   // −round_half_even(delta_us·0.048); stage convention (positive = drop, negative = insert)
    pub chunks: u32,    // stage actions: 1 for a drop or an insert ≤ C_samples, otherwise ceil(|samples| / C_samples); 0 if samples == 0
}
impl Playout {
    /// D22: applies a change of S = role_offset + nudge − device_latency as one immediate crossfaded step.
    /// Range-checks exactly like Schedule::set_role_offset / set_local_offsets, including the D23 clamp
    /// role_offset_us + nudge_us ≤ 100 000 (Err(InvalidArg) with nothing changed).
    /// Updates `sched`, queues the stage action for the next render, suppresses polls until it completes, and
    /// discards any pending §11.2.4 candidate without counting it. Returns Ok(None) if S is unchanged.
    pub fn apply_offset_change(&mut self, sched: &mut Schedule, role_offset_us: i32, nudge_us: i32,
                               device_latency_us: i32) -> Result<Option<OffsetStep>>;
    /// True while an offset step is queued or not yet fully rendered.
    pub fn offset_step_pending(&self) -> bool;
}
```
If `samples == 0` (|Δ| < 10.42 µs), the schedule is updated and no stage action happens. This still returns `Some(OffsetStep { chunks: 0, .. })`.

**Tests `soundshare-core` MUST pass** (playout level). The harness:
- an ideal simulated device: `framePosition` = Playout frames rendered, `timeNanos = t_dev0 + frames·10⁹/48 000 + 20 ms` output latency;
- an ideal source;
- a `Playout` in TRACKING at steady state (`|e| ≤ 1 µs`);
- `capacity_us = 250 000`, so `C_samples = 12 000`.

| ID | Case | Pass criteria |
|---|---|---|
| OC1 | `apply_offset_change` with role offset +7 300 µs (calibration result) | returns `OffsetStep { delta_us: 7300, samples: −350, chunks: 1 }`; exactly one stage insert of 350 samples with a 2 ms crossfade at the next render; no poll for timestamps before the completion frame; `I` bit-identical; no `PllUpdate` resync, no glitch, no re-seed, state unchanged; first poll afterwards `\|e − e_before\| ≤ 1 sample` (20.8 µs) |
| OC2 | −7 300 µs | `samples: +350`, exactly one crossfaded drop; otherwise as OC1 |
| OC3 | +5 µs (rounds to 0) | `Some(OffsetStep { delta_us: 5, samples: 0, chunks: 0 })`; schedule updated; no stage action; no suppression |
| OC4 | +300 000 µs (above C) | `samples: −14 400, chunks: 2` (12 000 + 2 400, back to back); pending inserted silence never exceeds 12 000; polls suppressed until the second chunk completes; then `\|e − e_before\| ≤ 1 sample` |
| OC5 | invariance | PG1-PG7, PR1-PR2, PS and RA1-RA7 make no offset change, so they are unchanged; `apply_offset_change` with out-of-range arguments gives `Err(InvalidArg)` and nothing changes, including `i32::MIN` and `i32::MAX` for each of `role_offset_us`, `nudge_us` and `device_latency_us`, with no panic or overflow (also via `Schedule::set_role_offset` / `set_local_offsets`) |
| OC6 | D23 clamp | `(role 80 000, nudge 20 000)` is accepted (sum = 100 000); `(role 80 000, nudge 21 000)` gives `Err(InvalidArg)` from `apply_offset_change`, `set_role_offset` and `set_local_offsets` alike, with schedule, stage and PLL unchanged; `(role 100 000, nudge −50 000)` and `(role −100 000, nudge 50 000)` are accepted; `(i32::MAX, i32::MAX)`, `(i32::MIN, i32::MIN)`, `(100 000, i32::MAX)` and `(i32::MAX, 0)` give `Err(InvalidArg)` with no panic and nothing changed |

### 11.3 Deadlines
A packet whose first sample would be needed by the AAudio write cursor in less than **5 ms** (decode margin) is late. It is dropped and counted in `late`. FEC recovery is attempted until the same deadline for the missing packet.

### 11.4 Concealment (2 or more losses in a group, or a late packet)
Missing samples are exact zeros, sized exactly from `stream_pos` and `sample_count`. The last 96 samples (2 ms) before the gap are multiplied by `w(n) = 0.5·(1 + cos(π·n/96))` for n = 0..95. The first 96 samples after the gap are multiplied by `1 - w(n)`. Counted in `lost`.

---

## 12. DSP (host, `soundshare-core::dsp`; all filters in f64)

### 12.1 Channel order (wire role index)
| index | 0 | 1 | 2 | 3 | 4 | 5 |
|---|---|---|---|---|---|---|
| role | FL | FR | FC | LFE | SL (=RL) | SR (=RR) |

PipeWire sink positions `FL FR FC LFE RL RR` map one-to-one onto 0..5. symphonia channel flags: `SIDE_LEFT` or `REAR_LEFT` → SL, `SIDE_RIGHT` or `REAR_RIGHT` → SR. If both are present (7.1), fold rear into side at ×0.70710678. More than 8 source channels is rejected (`ERR_UNSUPPORTED`).

### 12.1a Dolby file sources (D24; Android file host only)
- **Order of attempts** in `nativeHostSetSourceFile`: core's symphonia `FileSource` first (lossless only, unchanged). Only if it returns `Unsupported` is the same file (a `dup` of the fd) offered to the platform decoder in `soundshare-jni::media_ndk`. Any other symphonia error is returned as before.
- **Platform decoder:** NDK `AMediaExtractor` + `AMediaCodec` (`libmediandk`, hand-declared like §15.3). The first track whose MIME is `audio/eac3-joc`, `audio/eac3`, `audio/ac3` or `audio/ac4` is decoded. Decoder preference: `eac3-joc` → `eac3-joc`, then `eac3` (bed only); `ac3` → `ac3`, then `eac3`; others → their own MIME. The format is configured with `max-output-channel-count = 6` (the platform renders Atmos objects and heights into 5.1) and `pcm-encoding = float`; 16-bit, 8-bit, 24-bit packed and 32-bit output are also accepted. No crypto object is passed: a sample flagged `ENCRYPTED` (DRM) fails with `ERR_UNSUPPORTED`. AAC and every other MIME stay refused (`ERR_UNSUPPORTED`).
- **Layout:** output planes are routed by the Android `channel-mask` (ascending bit order; 0 means the Android default for 1, 2, 6 or 8 planes). FL FR FC LFE map directly, mono maps to FC, side and back pairs map to SL/SR, and with both present (7.1) the back pair folds in at ×0.70710678. Front-of-centre, wide, top and bottom planes fold into the nearest bed speaker at ×0.70710678, LFE2 folds into LFE at ×0.70710678, and back-centre planes are dropped. At most 24 planes; the mask's bit count must equal `channel-count`.
- **Open-source fallback (D24b, option 2):** if no platform decoder starts for an `audio/eac3-joc` or `audio/eac3` track, the same thread feeds the extractor's raw samples (≤ 64 KiB each; an `ENCRYPTED` sample fails) to **OpenJOC** (`soundshare-jni::openjoc_dec`), which renders 5.1 (`FL FR FC LFE Ls Rs`, default config: speaker mode, line DRC). OpenJOC decodes **E-AC-3 JOC only**; any other stream it can't start on returns `ERR_UNSUPPORTED`. Its FFmpeg-based loaders (`load_eac3*`) MUST NOT be called. Every OpenJOC call is under `catch_unwind`. `debug.soundshare.force_openjoc=1` (an Android system property) skips the platform decoder, for testing only.
- **Threading:** decoding runs on thread `ss51-dec`, at most 16 blocks ahead of the host pump (bounded channel). `open` waits ≤ 5 s for the first decoded block; the pump treats 500 ms without a block as `ERR_DECODE`. Non-finite samples become 0. A panic on the decoder thread is reported as `ERR_DECODE`.
- **Core API:** `soundshare_core::source::ExternalDecoder` (sample rate, `ChannelMap`, interleaved `f32` blocks, name), `FileSource::from_external`, `FileSource::external_decoder`, `ChannelMap::from_routes`. Off Android, `open_platform_decoder` always returns `Unsupported`, so the Linux host and host tests behave as before.
- **Java pre-check (§17):** `.m4a`/`.mp4`, `audio/mp4`, `audio/x-m4a`, `video/mp4` and the Dolby MIMEs reach native (they may hold Dolby or AAC; native decides). `.m4b` and the other lossy formats stay refused before native.

### 12.2 Bit-perfect statement (be precise in UI and docs)
- **Transport is always bit-exact:** what the host packetizes is what the peer decodes, including FEC-recovered packets.
- **Host path is bit-exact for file sources only**, and only when all of the following hold: the source is a 48 kHz integer PCM or FLAC **file**, `upmix = 0`, `bass_mgmt = 0`, gain is 1.0, and the session bit depth ≥ the source bit depth. Samples are then copied as integers with no float round trip.
- **Dolby file sources (§12.1a) are never bit-exact:** the codec is lossy and the platform decoder outputs float. UIs MUST describe them as "decoded, not bit-perfect".
- **Capture sources are never bit-exact.** The PipeWire sink (Linux) and MediaProjection/`AudioRecord` (Android) always pass through the capture-side drift corrector, which resamples (§8.7). The PipeWire path therefore always resamples and dithers, even when no DSP is active, and UIs MUST label it "not bit-perfect".
- Otherwise (any capture source, any DSP, resampling, or depth reduction): processing in f64 and **TPDF dither** (±1 LSB, xorshift64* seeded with `session_id ^ (role << 32)`) at the session depth.
- **Peer playback is not bit-exact**, because the drift resampler (§11.2) runs on playback to keep devices in sync. This is user-approved: "bit-perfect" means **transport + host path for file sources** (§22, D2). UI and docs MUST NOT claim bit-perfect speaker output or bit-perfect capture.

### 12.3 Bass management: 140 Hz 4th-order Linkwitz-Riley
- LR4 = two cascaded identical RBJ Butterworth biquads, `Q = 1/√2`, `fc = crossover_hz = 140`, `fs = 48000`, Direct Form I with f64 state. Coefficients are in §20, TV8.
- With `bass_mgmt = 1` and an LFE destination present:
  `main_c = HP_LR4(c)` for c ∈ {FL, FR, FC, SL, SR}
  `LFE_out = sat(0.5 × LP_LR4(LFE_in + FL + FR + FC + SL + SR))`: a fixed **-6 dB**, with **no +10 dB LFE in-band boost** (user-approved, §22 D6)
  where `sat` clamps to [-1, 1) and counts clips.
- LFE destination = the peer holding role 3. On a **Linux** host with no LFE peer, it is the host's local output when `--local-output` is given. The <140 Hz `LFE_out` is then played at pts on host time. This is user-confirmed behavior (§22, D10). The Android host has no local output in v1.
- **No LFE destination:** bass management is forced off, mains pass through full-range, and `LFE_in × 0.70710678` is added to FL and to FR.
- With `bass_mgmt = 0` and an LFE peer present: `LFE_out = LFE_in` (no filtering).

### 12.4 Virtual 5.1 upmix (`upmix = 1`; host; only for 2-channel sources)
```
M = 0.5(L+R), S = 0.5(L-R)
FL = L ; FR = R ; FC = 0.70710678·M
LFE_in = (bass_mgmt ? 0 : LP_LR4(M))
SL = 0.70710678 · delay_480(LP1_7000(S)) ; SR = -SL
```
`delay_480` is a 10 ms delay. `LP1_7000` is a one-pole low-pass: `y += a(x - y)`, with `a = 1 - exp(-2π·7000/48000)`. The result then goes through bass management (§12.3) if enabled. A 6-channel source with `upmix = 1` passes through unchanged.

---

## 13. Phase 3 calibration (one mic, one uninterrupted capture of 500 ms × (N + 1))

- **Trigger:** the user taps "Calibrate with this phone" in `SurroundActivity`. That peer must have `MIC_CALIBRATOR` set and the activity in the **foreground**: no `microphone` FGS type is added, and mic access is while-in-use only. The peer sends `CAL_REQUEST`. The host answers with `CAL_ARM` to that peer, or with `CAL_ABORT busy`.
- **Schedule (host):** `N = slot_count` (1..6) is the number of assigned roles. Slots go to those roles in role-index order.
  - `capture_start_pts = host_now + 1 500 000 µs`, **rounded up** (by less than 125 µs) so that `capture_start_pts − start_pts_us` is a multiple of **125 µs** (6 samples). Every `chirp_pts_i` (spaced at multiples of 500 000 µs) then falls exactly on a sample of the stream, so offsets carry no per-role quantization error (up to 20.8 µs otherwise). Rule H1 below.
  - slot i (0-based): **`chirp_pts_i = capture_start_pts + 500 000 × (i + 1)`**
  - **`capture_ms = 500 × (N + 1)`**: N slots of 500 ms plus a 500 ms tail. For 6 speakers this is 3500 ms, and the last chirp starts at +3000 ms and ends at +3100 ms. That leaves 400 ms of reverb tail after the end of the 6th chirp, all inside the capture.
- **Signal:** a log (exponential) sine sweep from 2 kHz to 16 kHz, **T = 100 ms (4800 samples)**, amplitude 0.5, with 5 ms (240-sample) raised-cosine fade-in and fade-out:
  `x(n) = 0.5·w(n)·sin(2π·f0·K·(e^{t/K} - 1))`, `t = n/48000`, `K = T / ln(f1/f0)`, `n = 0..4799`, with
  `w(n) = 0.5·(1 − cos(π·n/240))` for `n < 240`; `w(n) = 0.5·(1 − cos(π·(4799 − n)/240))` for `n ≥ 4560`; `w(n) = 1` otherwise.
  Integer form (TV9 and injection at 16-bit): `round_half_to_even(x(n)·32767)`, clamped to [−32768, 32767]. At 24-bit: `round_half_to_even(x(n)·8388607)`.
  The host injects it into role i's stream at `chirp_pts_i`, after bass management and without dither (`CAL_SIGNAL` flag).
- **Silence window:** over the half-open interval **`[capture_start_pts - 200 ms, capture_start_pts + capture_ms)`**, every role carries exact digital silence, flagged `CAL_SIGNAL`, except for its own chirp. The Linux host's local LFE output (`--local-output`, §18) is silenced over the same window (H6). Program audio resumes after the window closes.
- **Capture (Java `SurroundMicCalibrator`):**
  - Source: `AudioSource.UNPROCESSED` if `AudioManager.getProperty(PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)` is `"true"`, otherwise `VOICE_RECOGNITION`.
  - Format: 48 kHz, mono, `ENCODING_PCM_16BIT`.
  - Open **one** `AudioRecord` ≥ 500 ms before `capture_start` and read **continuously** until `capture_start + capture_ms + 100 ms`. **Never stop, pause or reopen the mic between chirps.**
  - The time of `pcm[0]` comes from `AudioRecord.getTimestamp(ts, TIMEBASE_MONOTONIC)`: `first_ns = ts.nanoTime - (ts.framePosition - frames_read_before_pcm0) × 1e9/48000`.
  - Hand the whole buffer to native. For N = 6 this is at least 4.1 s, and the hard cap is 240 000 samples (5 s).
- **Analysis (core):**
  - For each slot, run an FFT matched filter (cross-correlation with the reference chirp) over the half-open interval **`[chirp_local - 50 ms, chirp_local + 350 ms)`**, matching TV11 and the code. These windows do not overlap at 500 ms spacing.
  - **Arrival = leading edge (D20).** The direct path, not the strongest arrival, decides alignment. The procedure below is normative and deterministic, all in f64:
    1. **Window and lags.**
       - `s0 = ceil((chirp_local_ns − 50 000 000 − first_ns) · 48 000 / 10⁹)` is the capture index of lag 0.
       - Lags are `k = 0 … W−1`, with `W = 19 200`, which covers the 400 ms half-open window.
       - The input `x[i] = pcm[s0 + i] / 32768` for `i = 0 … W + 4798`. Samples outside the captured buffer are 0.
    2. **Matched filter.** `r[k] = Σ_{m=0}^{4799} x[k+m]·c[m]`, where `c[m]` is the f64 reference chirp `x(m)` of the Signal formula (unquantized). Compute it with a real-to-complex FFT (`rustfft`) of size **`N = 32 768`**, the smallest power of two ≥ `(W + 4799) + 4799`, so there is no circular wrap: `R = FFT(x_padded) · conj(FFT(c_padded))`. The forward transform uses `e^{−2πi·kn/N}`, and the inverse is scaled by `1/N`.
    3. **Envelope = magnitude of the analytic signal of `r`**, computed in the same FFT domain:
       - bins `1 … N/2−1` are multiplied by 2;
       - bins `N/2+1 … N−1` are set to 0;
       - bins 0 and `N/2` are left unchanged;
       - then `z = IFFT(R′)` and `A[k] = |z[k]|` for `k < W`.

       *Why this envelope:* the 2-16 kHz correlation oscillates at the carrier (a period of 3-24 samples). Local maxima of a plain `|r|` would be individual carrier cycles, so "the earliest maximum within 6 dB" would land on a ripple of the main lobe and jitter by several samples. The analytic envelope has exactly one smooth maximum per arrival and costs only one extra IFFT.
    4. **Noise floor and SNR.** `noise = median(A[k]², k < W)`. For an even `W` this is the mean of the two middle values of the sorted array. `snr(k) = 10·log10(A[k]² / noise)` in dB.
    5. **Local maxima.** `k` is a local maximum iff `A[k] > A[k−d]` and `A[k] ≥ A[k+d]` for every `d = 1 … 8` with the index inside `[0, W)`. That is a ±8-sample (±167 µs) neighbourhood, and ties go to the earlier index. Two local maxima are therefore always at least 9 samples apart.
    6. **Candidates.** Local maxima with `A[k] ≥ A_max · 10^(−6/20)`, i.e. within 6 dB of the global envelope peak `A_max` over the window, **and** `snr(k) ≥ 15 dB`.
    7. **Leading edge.** `k*` is the **earliest** candidate. A later, stronger arrival such as a reflection is expected and is not an error.
    8. **Sub-sample refinement.** Parabolic interpolation on the envelope:
       - `δ = 0.5·(A[k*−1] − A[k*+1]) / (A[k*−1] − 2A[k*] + A[k*+1])`, clamped to `[−0.5, 0.5]`;
       - `δ = 0` if the denominator is ≥ 0, or if `k*` is 0 or `W−1`.
       - `arrival_local_ns = first_ns + (s0 + k* + δ)·10⁹ / 48 000`.
    9. **Status (CAL_REPORT `status u8`, wire unchanged).**
       - **1 not found:** there are no candidates. The reported arrival and SNR are those of the global peak.
       - **2 ambiguous:** another candidate `k2 ≠ k*` has `|k2 − k*| < 96` (2 ms) and `|20·log10(A[k2]/A[k*])| ≤ 6 dB`. This is an unresolvable onset. `k*` is still reported, but the host treats the slot as failed.
       - **0 ok:** otherwise.
       - `snr_db_x10 = clamp(round_half_even(10·snr(k*)), 0, 65 535)`. For status 1, the global peak's SNR is used.
    10. **Known limit:** a direct path more than 6 dB below the strongest arrival is not a candidate. The analyser then reports the strongest early arrival (test CA3).
  - **Tests `soundshare-core` MUST pass (D20).**
    - Synthetic capture: `capture[n] = 0.001·g_n + Σ_i gain_i · x(n − τ_i)`.
      - `x(u)` is the Signal formula evaluated at fractional `u`, with `w(u)` the same window as a continuous function and 0 outside `[0, 4799]`.
      - `g_n` is the §11.2.3 Gaussian from xorshift64* seeded `0x5353_3531_4341_4C31`.
      - The capture is fed to the analyser as PCM16, `pcm[n] = clamp(round_half_even(capture[n]·32768), −32768, 32767)`.
    - The window starts at `s0 = 0`, with `t₀ = 4800.37` samples. The result is checked as the lag `k* + δ`.
    - The reference-model column comes from the architect's independent model (`calib_le_model.py`) and is informational.

    | ID | Arrivals `(τ, gain)` | Pass criteria | Reference model |
    |---|---|---|---|
    | CA1 | `(t₀, 0.1)`, `(t₀+192, 0.1·10^(3/20))`: reflection **+3 dB** at **+4 ms** | status 0; lag within **t₀ ± 1 sample** | 4800.360 (−0.010) |
    | CA2 | `(t₀, 0.1)`: single arrival | status 0; lag within t₀ ± 1; exactly one candidate | 4800.362 |
    | CA3 | `(t₀, 0.1·10^(−12/20))`, `(t₀+192, 0.1)`: reflection-only (direct −12 dB) | status 0; lag within (t₀ + 192) ± 1 | 4992.364 |
    | CA4 | `(14 400.6, 0.1)`: late onset (+300 ms into the window) | status 0; lag within 14 400.6 ± 1 | 14 400.605 |
    | CA5 | `(t₀, 0.1)`, `(t₀+48, 0.1)`: equal strength, 1 ms apart | status 2 (ambiguous) | status 2 |
    | CA6 | none: noise only | status 1 (not found) | status 1 (max SNR 12.9 dB) |
  - `arrival_host_us = arrival_local_us + θ`. Send `CAL_REPORT`.
- **Result (host):**
  - `e_i = arrival_host_i - chirp_pts_i`. This already includes the acoustic path to the listening position, which is intended.
  - Over the ok slots: `delta_i = max_j(e_j) - e_i`, `new_off_i = old_off_i + delta_i`, then normalize `new_off_i -= min_k(new_off_k)` and clamp to [0, 100 000].
  - **Offsets are stored per peer** (`peer_id`, i.e. per physical speaker position), not per role (H4). `old_off_i` is the current stored offset of the peer holding slot i's role, and that is what `compute_offsets` reads. The new value is stored on that peer and carried in **every later `ROLE_ASSIGN`** for that peer, even if its role changes.
  - Send `CAL_RESULT` to each peer. Failed slots get `status 1`, offset unchanged.
  - **Peers apply a `status 0` result instantly** (D22, §11.2.5): one crossfaded timeline step at the first render after receipt, never a PLL slew. The `old_off_i` that the next calibration reads is therefore already fully in effect, so back-to-back calibrations converge (second deltas ≈ 0) instead of doubling.
- **Timeout:** no `CAL_REPORT` by `capture_start + capture_ms + 5 s` → `CAL_ABORT timeout`, and normal audio resumes.
- **Host calibration rules (normative for every host: Linux and the Android file host; D21):**
  - **H1 capture-start rounding:** as in Schedule. `capture_start_pts` is rounded **up** to the next value with `(capture_start_pts − start_pts_us) mod 125 = 0`, using integer µs.
  - **H2 refusals and aborts:** `CAL_REQUEST` carries no id, so a refusal is `CAL_ABORT {cal_id = 0, reason}`. Reasons:
    - **1** (busy): a calibration is already running, no stream is running, or no roles are assigned.
    - **3** (mic error): the requesting or target peer lacks `MIC_CALIBRATOR`.
    - After `CAL_ARM`, the host sends `CAL_ABORT {cal_id, reason}` to the calibrator, with reason **4** when the setup changes mid-calibration (a slot peer leaves, roles change, the stream stops before the capture has ended, or an operator abort), or reason **2** when the report deadline passes.
    - A calibrator whose mic fails sends `CAL_ABORT {cal_id, 3}`.
  - **H3 termination:**
    - **A calibrator disconnect** cancels the calibration with **nothing sent**.
    - **A stream stop after the capture has ended** (`host_now ≥ capture_start + capture_ms`) does **not** abort, because the report is still valid.
    - **A `CAL_ABORT` from the calibrator** ends the calibration, with no reply.
    - In every case normal audio resumes and no offsets change.
  - **H4 per-peer offsets:** as in Result.
  - **H5 reports:** a `CAL_REPORT` that arrives **before** the deadline is accepted, even if it is early. Reports from any peer other than the armed calibrator, or with a `cal_id` other than the active one, are **ignored** (no reply, no state change).
  - **H6 local output:** the Linux host's local LFE output is silenced over the silence window. The Android host has no local output (D7).
  - **H7 verification (informational):** with these rules, the Linux implementation's closed-loop simulated-mic test gives offset errors ≤ 0.9 µs whatever the mic latency `L_mic`. That is expected, because `L_mic` is common to every slot and normalizes out. The Android file host MUST implement H1-H6 identically (§16.9).

---

## 14. Limits and security requirements (maps to AUDIT.md findings)

| Item | Bound / rule | AUDIT # |
|---|---|---|
| Listeners | 5010/5011/5012 accept nothing except a handshake or AEAD-verified envelopes. 5013 is the only pre-auth responder and is rate-limited with no secrets | 1 |
| Encryption | All control, audio and clock traffic is ChaCha20-Poly1305 with per-direction keys | 1 |
| Online guessing | SPAKE2 gives one guess per handshake. 5 failed confirmations per code → rotate. 3 per IP → 60 s ban. Peers never retry automatically after a failed handshake | 1 |
| Authenticated peers | ≤ 6 | 4 |
| Concurrent handshakes | ≤ 2 in total, ≤ 1 per IP | 4 |
| Handshake timeout | 5 s from accept. **Implementation note:** enforce it against a CLOCK_MONOTONIC deadline checked at ≤ 50 ms granularity, e.g. socket reads with timeouts of ≤ 50 ms, or a poll loop. A single 5 s socket read can fire up to about 0.5 s late because of kernel timer-wheel slack | 4, 8 |
| Post-auth read timeout | 10 s with 2 s keepalive | 4 |
| Accept loops | poll with a 1 s timeout and check a running flag (no blocking `accept()` forever) | 8 |
| TCP frame | 1..4096 bytes. Control plaintext ≤ 4060. Exact sizes per type | 3, 6 |
| Names | ≤ 32 bytes, valid UTF-8 or rejected (`MALFORMED`) | 6 |
| UDP datagram | ≤ 1472 sent. > 1472 or < minimum dropped. Fixed 1500 B receive buffer | 3 |
| Audio fields | allow-list combinations (§8.2), `payload_len ≤ 1400`, pts formula, continuity | 6 |
| Peer jitter buffer | ≤ (playout_delay_ms + 100 ms) of samples. Packets beyond it are dropped. The 100 ms headroom bounds the total positive timeline shift: `role_offset_us + nudge_us ≤ +100 000 µs` (D23, §11.1) | 3 |
| Calibration buffer | ≤ 240 000 samples | 3 |
| Rate limits | discovery 20/s total and 2/s per IP; clock 50/s per peer; subscribe 5/s per peer; tag failures > 100/s → 30 s ignore | 4 |
| Lifecycle | the Rust session is owned by `SurroundService`, never by `SurroundActivity.onDestroy()` | 5 |
| Secrets | code, keys and transcripts never logged and never persisted. Zeroize on drop. IPs in logs go through `PipelineLog.redactIps`-equivalent redaction | 1 |
| Parsers | every parser is a pure function in core, with unit tests on truncated input, max lengths, zero or negative values and unknown types | 12 |

**Offline attacks are closed:** a passive or active attacker learns nothing from a SPAKE2 transcript that lets it test codes offline. A rogue host answering discovery gets exactly one online guess per handshake the user starts. Its odds are 10^-6 per attempt, and peers never retry automatically (§5.1). **Residual risk:** an attacker on the LAN who sees the host's screen, or the code typed in, can still pair. The host shows the roster with each peer's name and IP so the user can kick unknown peers (`nativeHostKick`, or the Linux TUI).

---

## 15. Rust workspace plan

### 15.1 Layout (Phase 1, rust-core-engineer creates all of it, including the stubs)
```
rust/
  Cargo.toml                 # workspace root: core agent ONLY
  Cargo.lock                 # committed
  .cargo/config.toml         # android agent ONLY (§17.4)
  soundshare-core/           # lib (rlib), crate name soundshare_core, no I/O to audio devices
  soundshare-jni/            # cdylib + rlib, [lib] name = "soundshare_jni"
  soundshare-linux/          # bin "soundshare-linux" + lib for integration tests
```
Phase 1 stubs: `soundshare-jni/Cargo.toml` + `src/lib.rs` (empty) and `soundshare-linux/Cargo.toml` + `src/main.rs` (`fn main() {}`), each depending on `soundshare-core = { path = "../soundshare-core" }`. Both MUST compile before Phase 2 starts. **In Phase 2 nobody edits `rust/Cargo.toml`.** Member crates add deps in their own `Cargo.toml`, as `{ workspace = true }` or with an explicit version when the dep is not in the shared table.

### 15.2 Root `rust/Cargo.toml` (normative content)
```toml
[workspace]
resolver = "2"
members = ["soundshare-core", "soundshare-jni", "soundshare-linux"]

[workspace.package]
edition = "2021"
rust-version = "1.80"
version = "0.1.0"
license = "UNLICENSED"

[workspace.dependencies]
soundshare-core   = { path = "soundshare-core" }
# crypto (RustCrypto, pure Rust; spake2 0.4.0 sha256 c5482afe85a0b6ce956c945401598dbc527593c77ba51d0a87a586938b1b893a)
chacha20poly1305  = "0.10"
hkdf              = "0.12"
hmac              = "0.12"
sha2              = "0.10"
spake2            = { version = "0.4.0", features = ["getrandom"] }   # Ed25519 group; pulls curve25519-dalek 4
rand_core         = { version = "0.6", features = ["getrandom"] }
subtle            = "2.5"
zeroize           = { version = "1", features = ["derive"] }
# audio (pure Rust; NO opus, NO lossy codec features)
symphonia         = { version = "0.5", default-features = false, features = ["flac", "wav", "pcm", "mkv"] }
flacenc           = "0.4"
rustfft           = "6"
# util
thiserror         = "2"
log               = "0.4"
# jni (used by soundshare-jni only)
jni               = "0.21"
# linux (used by soundshare-linux only)
pipewire          = "0.9"
clap              = { version = "4", features = ["derive"] }
signal-hook       = "0.3"
# dev
hex               = "0.4"

[profile.release]
opt-level = 3
lto = "thin"
codegen-units = 1
panic = "unwind"        # REQUIRED: catch_unwind at the JNI boundary is useless under abort
strip = "symbols"
debug = false

[profile.dev]
panic = "unwind"
```
These are the minimum compatible versions. The core agent resolves them once and commits `Cargo.lock`. If a version cannot be resolved, the core agent may change it **in Phase 1 only** and must report the change. `rust/Cargo.toml` MUST stay byte-identical to the block above.

**`pipewire` 0.8 → 0.9 (D19, user-approved 2026-11-26).** `libspa` follows it, because it is pulled in by `pipewire`.
- **Reason:** `pipewire 0.8` pulls `libspa 0.8.0`, whose bindgen 0.69.5 bindings do not compile against the installed PipeWire 1.6.11 headers (`no field 'data'/'size' on type 'spa_pod_builder'`).
- **Evidence** (linux-pipewire-engineer, scratch crates):
  - `pipewire = "0.9"` resolves to 0.9.2 (MSRV 1.77, below the workspace `rust-version` of 1.80) with bindgen 0.72.1.
  - It builds and passes a real smoke test: a 6-port sink, `pw_time.now` in CLOCK_MONOTONIC, a 48000.0 Hz rate and clean teardown.
- **Scope:** this is the only change to the block. It is applied to `rust/Cargo.toml` verbatim.

### 15.3 Per-crate rules
- **soundshare-core:** `#![forbid(unsafe_code)]`. It is pure logic: it never opens audio devices, and it binds sockets only when the linux or jni crate asks it to (a `net` module may wrap `std::net`). It holds every wire codec, the crypto, FEC, clock, PLL, resampler, DSP, FLAC and the calibrator. Its test vectors are §20, mandatory.
- **soundshare-jni:** `crate-type = ["cdylib", "rlib"]`, `[lib] name = "soundshare_jni"`. Android-only deps go under `[target.'cfg(target_os = "android")'.dependencies]`: `ndk = { version = "0.9", features = ["audio", "api-level-31"] }` and `android_logger = "0.14"`. `android_setsocknetwork` is declared by hand as `extern "C"` against `libandroid`; the §12.1a NDK media calls likewise against `libmediandk`. D24b adds `openjoc-api` (`default-features = false`, so no embedded HRTF assets) and `openjoc-container` as git dependencies pinned to `rev = "a4ed13b8f48d7350bb100d1903f895944d4f862f"` of `https://github.com/chyinan/OpenJOC` (Apache-2.0; edition 2024, MSRV 1.89, above the workspace's declared 1.80; the toolchain is 1.100). Changing the rev requires a fresh review. On a non-Android host, the AAudio sink is a null or stub sink, so `cargo check -p soundshare-jni` and `cargo test -p soundshare-jni` build and run on Linux.
- **soundshare-linux:** the cargo feature `pipewire` is **non-default** (`[features] default = []`, `pipewire = ["dep:pipewire"]`; D19). This means `cargo build/test --workspace` needs no PipeWire.
  - **Without the feature,** the binary supports only `--source wav:<path>` and `--source stdin` (interleaved 6-ch S24_3LE or S16LE at 48 kHz, chosen with `--stdin-format`).
  - `--source pipewire` and `--local-output` then exit before any socket is bound, with status 2 and the message `this build has no PipeWire support; rebuild with --features pipewire`.
  - **With `--features pipewire`,** everything in §18 is available.
  - Linux-only deps go under `cfg(target_os = "linux")`.

---

## 16. JNI ABI contract (`com.example.soundshare.surround.NativeSurroundEngine`)

### 16.1 Loading
```java
public final class NativeSurroundEngine {
    public static final int SURROUND_ABI_VERSION = 1;
    private static final boolean AVAILABLE;            // static init:
    // try { System.loadLibrary("soundshare_jni"); AVAILABLE = nativeGetAbiVersion() == 1; }
    // catch (UnsatisfiedLinkError | SecurityException e) { AVAILABLE = false; }
    public static boolean isAvailable();               // never throws
    ...
}
```
JVM unit tests MUST NOT trigger `System.loadLibrary`. Put pure-Java protocol helpers in separate classes such as `SurroundProtocol`. When `isAvailable()` is false, `SurroundActivity` shows "Surround engine is not included in this build" and disables every control.

### 16.2 Native methods (all `static native`; exact names and descriptors)
Exported symbol = `Java_com_example_soundshare_surround_NativeSurroundEngine_<name>`. Handles are opaque registry IDs (u64 ≥ 1, never reused, **not pointers**), so a double destroy is harmless. A negative `long` from a create call is an error code.

| Method | Descriptor | Returns |
|---|---|---|
| `int nativeGetAbiVersion()` | `()I` | 1 |
| `String nativeGetBuildInfo()` | `()Ljava/lang/String;` | e.g. `"soundshare-jni 0.1.0 proto 1"` |
| `long nativeCreatePeer(String deviceName, int caps, Callback cb)` | `(Ljava/lang/String;ILcom/example/soundshare/surround/NativeSurroundEngine$Callback;)J` | handle or error |
| `long nativeCreateHost(String hostName, int mode, int flags, Callback cb)` | `(Ljava/lang/String;IILcom/example/soundshare/surround/NativeSurroundEngine$Callback;)J` | handle or error. `flags`: bit0 bass_mgmt, bit1 upmix |
| `void nativeDestroy(long h)` | `(J)V` | stops everything, joins threads ≤ 2 s |
| `int nativeStartDiscovery(long h, long netHandle, int timeoutMs)` | `(JJI)I` | 0 or error. Results via `onDiscovered` |
| `int nativeStopDiscovery(long h)` | `(J)I` | |
| `int nativeConnect(long h, String hostIpv4, String code6, long netHandle)` | `(JLjava/lang/String;Ljava/lang/String;J)I` | 0 = started (async). Outcome via `onStateChanged` |
| `int nativeDisconnect(long h)` | `(J)I` | sends BYE |
| `int nativeRequestRole(long h, int role)` | `(JI)I` | role 0..5 or 255 |
| `int nativeSetOffsets(long h, int nudgeUs, int deviceLatencyUs)` | `(JII)I` | range-checked (§11.1), including the D23 clamp `role_offset + nudgeUs ≤ 100 000`. The checks are overflow-safe for every `int` (range containment, sum in 64-bit), so `Integer.MIN_VALUE`/`MAX_VALUE` are rejected cleanly. Otherwise returns `ERR_INVALID_ARG`, changing nothing |
| `int nativeGetTelemetry(long h, long[] out16)` | `(J[J)I` | fills exactly 16 slots (§16.5). No allocation |
| `int nativeRequestCalibration(long h)` | `(J)I` | peer: sends CAL_REQUEST |
| `int nativeSubmitCalibrationCapture(long h, int calId, short[] pcm, long firstSampleMonoNs)` | `(JI[SJ)I` | pcm.length ≤ 240000 |
| `int nativeHostStart(long h, long netHandle)` | `(JJ)I` | binds 5010-5013 |
| `int nativeHostStop(long h)` | `(J)I` | |
| `int nativeHostSetSourceFile(long h, int detachedFd)` | `(JI)I` | native **takes ownership** of the fd (`ParcelFileDescriptor.detachFd()`) |
| `int nativeHostSubmitPcm(long h, java.nio.ByteBuffer direct, int frames, int channels, long captureMonoNs)` | `(JLjava/nio/ByteBuffer;IIJ)I` | Phase 2b capture source. Direct buffer, interleaved S16 **little-endian native order**, channels 2 or 6, frames ≤ 4800. `captureMonoNs` = CLOCK_MONOTONIC ns of this buffer's first frame. It is computed from the latest `AudioRecord.getTimestamp(ts, TIMEBASE_MONOTONIC)` as `ts.nanoTime + (bufferStartFrame − ts.framePosition)·10⁹/48000`, or 0 if no timestamp is available yet. Native feeds it to `capture_clock` (§8.7) |
| `int nativeHostRotateCode(long h)` | `(J)I` | new code via `onPairingCode` |
| `int nativeHostStartCalibration(long h, int calibratorPeerId)` | `(JI)I` | peer_id 1..6 |
| `int nativeHostKick(long h, int peerId)` | `(JI)I` | |

`netHandle` = `android.net.Network.getNetworkHandle()` of the LAN network, or 0 for unbound (§3). `SurroundService` keeps its **own** `ConnectivityManager.NetworkCallback` with the same request as `MainActivity.registerLanNetworkCallback`: WIFI | ETHERNET, `INTERNET` capability removed. `MainActivity.lanNetwork` is private and owned by the activity.

### 16.3 Callback interface (`NativeSurroundEngine.Callback`)
All callbacks come from **one** native thread named `ss51-cb`, attached as a daemon. They never run on the audio or network threads. Java MUST hand off to its own handler and return quickly. If a callback throws, native code runs `ExceptionCheck` → `ExceptionDescribe` → `ExceptionClear` and carries on. The JVM never sees a pending exception from native code.

| Method | Descriptor | Notes |
|---|---|---|
| `void onStateChanged(int state, int error)` | `(II)V` | states in §16.6. `error` is 0 or a code from §16.4 |
| `void onDiscovered(String replyIp, String advertisedIp, int sessionId, boolean pairing, String name)` | `(Ljava/lang/String;Ljava/lang/String;IZLjava/lang/String;)V` | **v1 incompatibility convention (normative):** for a host whose reply `proto_ver` this peer does not speak (§4), native prefixes `name` with **`!new:`** (host newer) or **`!old:`** (host older) and forces `pairing = false`. `!` and `:` can never appear in a `filter_name` output, so the prefix is unambiguous. The UI MUST show such hosts as "host too new" / "host too old" and MUST NOT offer to connect |
| `void onRoleChanged(int role, int roleOffsetUs)` | `(II)V` | role 255 = standby |
| `void onRoster(int[] peerIds, int[] roles, String[] names)` | `([I[I[Ljava/lang/String;)V` | arrays of equal length ≤ 6 |
| `void onPairingCode(String code6)` | `(Ljava/lang/String;)V` | host only. The UI shows it and never logs it |
| `void onPeerEvent(int peerId, int event, int role, String name)` | `(IIILjava/lang/String;)V` | host. event 1 joined, 2 left, 3 auth failed, 4 role changed |
| `void onCalibrationArm(int calId, long captureStartMonoNs, int durationMs, int[] roles, long[] chirpMonoNs)` | `(IJI[I[J)V` | times already converted to the **local** monotonic clock |
| `void onCalibrationResult(int calId, int roleOffsetUs, int status)` | `(III)V` | |

### 16.4 Error codes (int; 0 = OK; also used in `onStateChanged.error`)
| Code | Name | Code | Name |
|---|---|---|---|
| 0 | OK | -10 | ERR_LOCKED_OUT |
| -1 | ERR_INVALID_ARG | -11 | ERR_VERSION_MISMATCH |
| -2 | ERR_INVALID_HANDLE | -12 | ERR_ROLE_TAKEN |
| -3 | ERR_INVALID_STATE | -13 | ERR_AUDIO_DEVICE |
| -4 | ERR_PANIC (Rust panic caught; engine is poisoned and only `nativeDestroy` is valid) | -14 | ERR_UNSUPPORTED |
| -5 | ERR_IO | -15 | ERR_NO_NETWORK |
| -6 | ERR_PORT_IN_USE | -16 | ERR_LEGACY_ACTIVE (Java only) |
| -7 | ERR_TIMEOUT | -17 | ERR_NOT_AVAILABLE (Java only: library missing) |
| -8 | ERR_AUTH_FAILED | -18 | ERR_DECODE |
| -9 | ERR_PEER_CAP | -19 | ERR_INTERNAL |

AUTH_FAIL reasons map to errors: BAD_VERSION→-11, BAD_MAC→-8, BUSY→-9, LOCKED_OUT→-10, MALFORMED→-5, TIMEOUT→-7, NOT_PAIRING→-9.

### 16.5 Telemetry array (`long[16]`)
`0 state, 1 role, 2 rtt_us, 3 offset_us, 4 offset_sigma_us, 5 pll_ppm_x100, 6 buffer_ms, 7 pkts_received, 8 fec_recovered, 9 lost, 10 late, 11 auth_fail, 12 clock_locked (0/1), 13 pll_locked (0/1), 14 peer_count (host) or 0, 15 stream_epoch`.

### 16.6 States
`0 IDLE, 1 DISCOVERING, 2 CONNECTING, 3 AUTHENTICATING, 4 CONNECTED (standby), 5 STREAMING, 6 CALIBRATING, 7 DISCONNECTED, 8 ERROR, 20 HOST_LISTENING, 21 HOST_STREAMING, 22 HOST_CALIBRATING`.

### 16.7 Panic and thread safety (mandatory)
- **Every** `extern "system" fn` body is `std::panic::catch_unwind(AssertUnwindSafe(|| ...))`. On panic, it returns `ERR_PANIC`: `-4` for `int`, `-4L` for create, `null` for `String`, nothing for `void`. It poisons the handle and logs through `android_logger`. Panics in native threads (callback, audio, network) are caught at the thread entry and turn into `onStateChanged(ERROR, -4)`.
- No JNI local-reference leaks in loops: use `with_local_frame`. Cache `Callback` as a `GlobalRef` plus method IDs looked up at create time. Release the `GlobalRef` in destroy.
- The AAudio data callback MUST NOT allocate, lock a contended mutex, log or call into the JVM. It reads from a lock-free SPSC ring.
- Methods may be called from any Java thread. The registry is a `Mutex<HashMap<u64, Arc<Engine>>>`. The lock is never held across blocking I/O.

### 16.8 Host-mode clock-fault stop (W-2, D18)
The §8.7 sustained-clock-fault rule is implemented in the soundshare-jni host engine (Rust, at the single marked hook). When it fires:
- Native sends `STREAM_STOP` reason 2 to every peer and stops the capture source.
- It calls **`onStateChanged(20 /* HOST_LISTENING */, -13 /* ERR_AUDIO_DEVICE */)` exactly once**. Existing state and error codes, no ABI change.
- Every later `nativeHostSubmitPcm` call returns `ERR_INVALID_STATE` (-3), until a new stream is started.

**Tests** (Rust, host-testable, no JVM; a recording callback sink and a mock peer transport). The PCM and timestamps are fed through the same Rust entry point that `nativeHostSubmitPcm` calls.
| ID | Case | Pass criteria |
|---|---|---|
| JCF1 | stereo PCM with `captureMonoNs` consistent with d = +1500 ppm, 30 s | exactly one callback `(20, −13)`, at the first block completing 100 consecutive `clock_fault` blocks; exactly one `STREAM_STOP {epoch, 2}` per mock peer; no `AUDIO_DATA`/`AUDIO_PARITY` for that epoch afterwards; the next submit returns −3; peers stay authenticated (KEEPALIVE seen ≥ 5 s later) |
| JCF2 | d = +200 ppm, 120 s | no `(20, −13)` callback and no `STREAM_STOP` |
| JCF3 | scripted `clock_fault` sequence: 99 true + 1 false, repeated 20 times, then 100 true | no stop during the repetitions; exactly one stop at the end of the final 100 |

### 16.9 Host-mode calibration (Android file host, D21)
The soundshare-jni host engine implements the §13 host calibration rules **H1-H6 exactly as the Linux host does**: capture-start rounding to 125 µs, `cal_id = 0` refusals, the reason meanings, the termination rules, per-peer offsets carried in later `ROLE_ASSIGN`s, and acceptance or ignore rules for reports. The Android host has no local output, so H6 does not apply. Tests MUST cover H1 (the rounding, and chirps on exact samples), H2 (each refusal reason), H3 (a calibrator disconnect sends nothing; a stream stop after the capture ends does not abort) and H5 (an early report is accepted; wrong peer or wrong `cal_id` is ignored).

### 16.10 Offset changes in jni (D22)
- **Threading (corrected in rev 13).** In soundshare-jni, a dedicated **render thread** owns `Playout` and renders into a lock-free SPSC ring. The AAudio data callback **only drains that ring**: it does no allocation, takes no lock, makes no JVM call and never touches `Playout` (§16.7).
- On `CAL_RESULT` (`status 0`), on `ROLE_ASSIGN` with a changed `role_offset_us`, and on `nativeSetOffsets`, native posts an offset-change command to the **render thread** through a lock-free or bounded channel.
- The render thread calls `Playout::apply_offset_change` **before it renders its next block**. "First render at or after receipt" (§11.2.5) means the render thread's next block. Frames already in the ring play out unchanged, and the completion frame used for poll suppression accounts for them.
- **D23 nudge reduction:** for a host-driven change (`CAL_RESULT`, `ROLE_ASSIGN`) that would exceed the clamp, native computes `nudge′ = min(nudge, 100 000 − role_offset)` **before** calling `apply_offset_change`, so core never sees an over-limit pair. Java mirrors the same formula on `onRoleChanged(role, roleOffsetUs)` / `onCalibrationResult(calId, roleOffsetUs, status)` and persists `nudge′` in `SurroundDeviceCache` (the existing nudge path; no ABI change).
- Before playback starts, native updates the `Schedule` only.
- `onRoleChanged(role, roleOffsetUs)` and `onCalibrationResult(calId, roleOffsetUs, status)` fire as before, with the new value. No ABI change.
- `nativeSetOffsets` still range-checks (§11.1, including D23) and returns `ERR_INVALID_ARG` with nothing changed. `SurroundActivity` then shows "Total delay for this speaker can't exceed 100 ms." and keeps the previous nudge.

**Test JCE1 (cal_e2e, soundshare-jni):**
- Run two calibrations back to back. The second `CAL_REQUEST` is sent as soon as the first `CAL_RESULT` has been applied, i.e. once `offset_step_pending()` is false.
- Let `truth_k,i` be the harness's **independently measured true playback offset** of slot i's speaker at calibration k (k = 1, 2), from its ground-truth loopback measurement. Let `delta_i` be the second calibration's correction for slot i (§13 Result).
- **(a) Nothing left to correct:** for every slot with status 0 in the second calibration, `|delta_i − (truth_2,i − truth_1,i)| ≤ 21 µs`. The real timeline may wander by tens of µs between the two runs (within the §11.2.2 ±250 µs target), and this criterion excludes that wander. The raw `|delta_i|` therefore need not be within 21 µs.
- **(b) No doubling (gross bound):** for every slot with status 0, `|delta_i| ≤ 250 µs`, the §11.2.2 sync target. The pre-D22 regression, where the second calibration re-measured the unapplied remainder, shows as about +7 300 µs (7.3 ms → 14.3 ms).

---

## 17. Android integration (additive only)

### 17.1 Manifest (add inside `<application>`; no new permissions needed)
```xml
<activity android:name=".surround.SurroundActivity" android:exported="false"
          android:configChanges="orientation|screenSize|screenLayout|smallestScreenSize|uiMode" />
<service android:name=".surround.SurroundService" android:exported="false"
         android:foregroundServiceType="mediaPlayback|mediaProjection" />
```
The permissions it relies on are already declared: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`, `RECORD_AUDIO`, `CHANGE_WIFI_MULTICAST_STATE`, `WAKE_LOCK`, `ACCESS_WIFI_STATE`, `ACCESS_NETWORK_STATE`, `INTERNET` and `POST_NOTIFICATIONS`.

### 17.2 SurroundService
- It owns the engine handle, a `PARTIAL_WAKE_LOCK` (`soundshare:surround_wakelock`, 12 h timeout, not reference-counted), the Wi-Fi locks (`HIGH_PERF` + `LOW_LATENCY`, tags in §1.2), the `NetworkCallback`, and notification 2010.
- `startForeground(..., FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)` covers peer mode and file host mode. It adds `| MEDIA_PROJECTION` only after a fresh MediaProjection consent (capture host mode).
- **Decision: MediaProjection capture IS allowed for the Android host in v1, as Phase 2b.** Two-way mutual exclusion (§1.3, E2) means a surround capture can never run alongside the legacy Stream or Duplex projection, which removes the conflict that blocked it in v1.0. Conditions:
  1. It starts only after peer mode and the file host have passed the Phase 2 verifier.
  2. Each session asks `MediaProjectionManager.createScreenCaptureIntent()` for consent again, and the token is never reused. Consent is requested from `SurroundActivity`, and the result goes to `SurroundService`, which owns the `MediaProjection` and calls `registerCallback`. `onStop` ends the capture source and sends `STREAM_STOP reason 1`.
  3. `AudioPlaybackCaptureConfiguration` uses the same usages as legacy (`USAGE_MEDIA | USAGE_GAME | USAGE_UNKNOWN`), at 48 kHz stereo `ENCODING_PCM_16BIT`.
  4. The source is stereo, so `upmix = 1` (Virtual 5.1, §12.4) is forced, and the UI labels the stream "Virtual 5.1 (not bit-perfect)".
  5. Capture-side drift correction is mandatory: `soundshare_core::capture_clock::CaptureDriftCorrector` (§8.7), fed by `captureMonoNs` (§16.2). The Java side supplies only PCM and timestamps.
- **Offset clamp (D23):** the ±1 ms nudge control in `SurroundActivity` refuses a step that would make `role_offset + nudge` exceed 100 ms, showing "Total delay for this speaker can't exceed 100 ms." When a `CAL_RESULT` or `ROLE_ASSIGN` reduces the nudge (§16.10), the displayed and persisted nudge follow the reduced value.
- **Clock-fault stop (D18):** on `onStateChanged(20, −13)` while hosting from capture, `SurroundService` stops the `AudioRecord` and the MediaProjection, keeps the FGS and the session, and updates notification 2010. `SurroundActivity` shows exactly: "The capture clock is out of range. Surround stopped. Tap Start to try again." It does not restart automatically (§16.8).
- Copy the deferred-stop pattern of `AudioReceiveService` (no `stopSelf` before `startForeground`).
- Swiping `SurroundActivity` away MUST NOT stop playback. The activity binds to and unbinds from the service. Only explicit Stop or the notification action calls `nativeDestroy`.

### 17.3 Gradle hook (`app/build.gradle.kts`, additive)
```kotlin
val rustJniOut = layout.buildDirectory.dir("rustJniLibs")
android { sourceSets["main"].jniLibs.srcDir(rustJniOut) }   // do NOT set android.ndkVersion
val cargoNdkBuild by tasks.registering(Exec::class) {
    workingDir = rootProject.file("rust")
    commandLine("cargo", "ndk", "-t", "arm64-v8a", "-t", "armeabi-v7a", "-t", "x86_64",
        "--platform", "31", "-o", rustJniOut.get().asFile.absolutePath,
        "build", "--release", "-p", "soundshare-jni")
    onlyIf {   // graceful skip: the APK then ships without the .so and isAvailable() == false
        val skip = (project.findProperty("surround.skipRust") as String?) == "true"
        val ndk = System.getenv("ANDROID_NDK_HOME") ?: System.getenv("ANDROID_NDK_ROOT")
        val hasCargoNdk = runCatching { ProcessBuilder("cargo", "ndk", "--version").start().waitFor() == 0 }.getOrDefault(false)
        (!skip && ndk != null && file(ndk).isDirectory && hasCargoNdk).also { if (!it) logger.warn("surround: skipping Rust build (cargo-ndk/NDK missing or surround.skipRust=true)") }
    }
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("JniLibFolders") }
     .configureEach { dependsOn(cargoNdkBuild) }    // NOT preBuild: unit tests never build Rust
```
`packaging.jniLibs.useLegacyPackaging` MUST stay at its default (false for minSdk 31). With AGP ≥ 8.5.1 (here 8.9.1), `.so` files are then stored uncompressed and 16 KB zip-aligned.

### 17.4 Android 16 KB page size (`rust/.cargo/config.toml`, android agent)
```toml
[target.aarch64-linux-android]
rustflags = ["-C", "link-arg=-Wl,-z,max-page-size=16384"]
[target.x86_64-linux-android]
rustflags = ["-C", "link-arg=-Wl,-z,max-page-size=16384"]
[target.armv7-linux-androideabi]
rustflags = ["-C", "link-arg=-Wl,-z,max-page-size=16384"]
```
- Recommended NDK: **r28c (`28.2.13676358`) or newer**. It defaults to 16 KB, and the explicit flag is still REQUIRED.
- Verification: `llvm-readelf -lW libsoundshare_jni.so | grep LOAD` must show `Align 0x4000` on every LOAD segment (`llvm-readelf` 23.1.5 is installed). APK: `zipalign -c -P 16 -v 4 app-debug.apk`.

---

## 18. Linux host contract (`soundshare-linux`)
- CLI: `soundshare-linux host [--mode pcm16|pcm24|flac16|flac24] [--playout-ms 60..500] [--no-bass-mgmt] [--upmix] [--local-output] [--name <≤32>] [--source pipewire|wav:<path>|stdin] [--stdin-format s16le|s24le]`. The default mode is `pcm24`.
- `--local-output` (user-confirmed, §22 D10): whenever no peer holds the LFE role, the host plays the <140 Hz `LFE_out` on its default PipeWire sink, at pts on host time. When an LFE peer is present, the local output plays nothing. **During a calibration** the local output is silenced over the §13 silence window (H6). Peer offsets (§11.2.5, D22) do **not** apply to the local output, which is not a peer, is never a calibration slot, and plays at pts with its own fixed latency compensation. v1 does not calibrate it.
- Capture-side drift correction: the PipeWire source feeds `capture_clock` (§8.7) with `observe(frames_received_before_this_buffer, pw_time.now)` from `pw_stream_get_time_n`. WAV, stdin and file sources are paced by CLOCK_MONOTONIC and are not corrected.
- **Build gates (D19):** the PipeWire-dependent parts (the sink and its lifecycle, `capture_clock` fed from `pw_time.now`, `--local-output`) exist only with **`--features pipewire`**. Their tests run with `cargo test -p soundshare-linux --features pipewire`. The default `cargo test -p soundshare-linux` still MUST pass, and covers everything else: pairing, discovery, the protocol tests below, WAV/stdin sources, LCF1-LCF4 (core corrector or scripted status), and the no-PipeWire error exit for `--source pipewire` and `--local-output`.
- PipeWire sink: `node.name = "soundshare_surround"`, `media.class = "Audio/Sink"`, `audio.channels = 6`, `audio.position = [FL FR FC LFE RL RR]`, `audio.rate = 48000`. Volume is forced to 1.0, and a warning is printed when it changes, so the stream level is not altered before capture. The PipeWire path is never bit-exact (§12.2), because the corrector always resamples it. The sink is removed on `SIGINT` / `SIGTERM` and on panic, using a drop guard plus `signal-hook`.
- Terminal UI: pairing code, chosen LAN IP, roster (role, name, RTT, loss, FEC recovered, late), mode toggle keys.
- **Clock-fault stop (W-2, D18):** the PipeWire source applies the §8.7 sustained-clock-fault rule at the single marked hook. When it fires, the host:
  - logs one error;
  - sends `STREAM_STOP` reason 2 to every peer and stops capture, keeping the session (the process keeps running and the exit code is unaffected);
  - shows exactly `Capture clock fault: measured <ppm> ppm (limit ±1000). Stream stopped. Check the PipeWire clock source, then press s to start again.`, where `<ppm>` is `CaptureClockStatus.ppm` formatted `{:+.0}`.
  - The key **`s`** starts a new epoch; it is a no-op while streaming. There is no automatic restart.
- Clock-fault tests (Phase 2 DoD; simulated time, the core corrector driven by the §8.7 CT harness or a scripted status sequence, and loopback test peers):
  - **LCF1:** d = +1500, 30 s. The stop fires exactly once, at the first block completing 100 consecutive `clock_fault` blocks. Each peer receives exactly one `STREAM_STOP {epoch, 2}`. No `AUDIO_DATA`/`AUDIO_PARITY` follows for that epoch. Peers stay authenticated (KEEPALIVE seen ≥ 5 s later). The TUI status equals the exact string, with `<ppm>` = `+1000` or more (the fitted value, e.g. `+1500`).
  - **LCF2:** d = +200, 120 s. It never fires.
  - **LCF3:** scripted status, 99 true + 1 false repeated 20 times, then 100 true. No stop during the repetitions; exactly one stop at the end.
  - **LCF4:** a WAV source for 60 s. It never fires, because there is no corrector.
- Integration tests (Phase 2 DoD): bad PIN rejected with `AUTH_FAIL 0x02` (SPAKE2 confirmation mismatch); a reflected `msg_b` rejected with `AUTH_FAIL 0x05`; a 7th peer gets `BUSY`; handshake idle → closed at 5 s ± 0.5; CLOCK_REQ/RESP round trip against core; replay of a captured datagram is dropped.

---

## 19. Versioning and compatibility
- `proto_ver` in the hellos. v1 peers and hosts accept only `1`, otherwise `AUTH_FAIL BAD_VERSION`. Discovery advertises the version so the UI can say "host too new or old".
- Any change to a byte layout, label, algorithm, port or the meaning of a field → `proto_ver 2`, plus a new spec section. New control messages MAY be added within v1 only as types `0x80`-`0xFE` (ignorable).
- JNI: changing a method, descriptor, error code, callback or telemetry slot → `SURROUND_ABI_VERSION + 1`. Java and native must match exactly, otherwise `isAvailable()` is false.
- **v2 note:** the `!new:` / `!old:` name prefixes in `onDiscovered` (§16.3) are a v1 convention that avoids an ABI change. ABI v2 SHOULD replace them with an explicit `int compat` argument (0 compatible, 1 host newer, −1 host older) and pass the plain host name.
- Spec edits: only the architect changes this file. Implementations cite section numbers in comments (for example `// SPEC §8.3`).

---

## 20. Test vectors (normative)

**Provenance.** Every value below was computed by independent pure-Python implementations: ChaCha20-Poly1305, HKDF and HMAC (self-checked against RFC 8439 §2.8.2 and RFC 5869 A.1), and an Ed25519 SPAKE2. The SPAKE2 implementation was written from the `spake2` 0.4.0 source (crate sha256 `c5482afe…893a`, matches crates.io). Before producing any SS51 value, it reproduced **all of the crate's own known-answer tests byte for byte**: `test_asymmetric` (msg1 `416fc960…2af9`, msg2 `42354e97…9309`, key `712295de…20c1`), `test_password_to_scalar`, `test_hash_ab` (`d59d9ba9…3efd`) and `test_serialize_basepoint`. The scripts are `vectors2.py`, `vectors_dsp.py`, `spake2_ref.py` and `ref.py` in the architect's scratchpad. Nothing below was generated by `soundshare-core` itself, so Phase 1 tests are a true cross-check.

Common inputs: code `"123456"`, `session_id = 0x1a2b3c4d`, `peer_id = 3`.

**TV1 SPAKE2 inputs**
```
password      = 535335312d70772d76311a2b3c4d313233343536            ("SS51-pw-v1" || 1a2b3c4d || "123456", 20 B)
pw_scalar(LE) = 9e5a1b3405adf556c71184c2eff04323135d90308b392151edef496b55941508
id_A = "SS51-peer-v1"   id_B = "SS51-host-v1"
peer RNG bytes (64, fed to start_a_with_rng) = 400a2b0efe6d386fc04f1b8b8693cd3226aab65a0ab6378025ca38e43bbbbb0a 00×32
host RNG bytes (64, fed to start_b_with_rng) = c1c283628a29d1f446bc540d3f2e650f066e406b31d6dff42ab414b0e6e2760b 00×32
```
The first 32 bytes are each side's scalar in little-endian form, already below ℓ. The upper 32 bytes are zero. curve25519-dalek 4 `Scalar::random` (64-byte wide reduction) and any 32-byte mod-ℓ reduction therefore give the same scalar. The test RNG MUST return exactly these 64 bytes from its first `fill_bytes` call.

**TV2 Handshake** (peer caps 0x003f, kind 1, name "Pixel"; host caps 0x001f, name "Desk")
```
CLIENT_HELLO frame = 000f015353353101003f0105506978656c
msg_b              = 42836bef4f144d379949c2a3dbf643655b858c8af185a00237efa69cebdb72a9f7
SERVER_HELLO frame = 00330253533531011a2b3c4d03001f42836bef4f144d379949c2a3dbf643655b858c8af185a00237efa69cebdb72a9f7044465736b
msg_a              = 41efc7ebeda60658a68f21457caf8ccb3c6547880083a4875d7a92a69d303cd86e
K_spake            = 04e3b9036e5d8f43d9ef169dc354c7f6699712b670a3c6cd4571b4d181f7e532
TH                 = 8ac436370064c4c50cb403d14183ea66a1e3ba1a29051f65f54e6edfa620c7a7
kc_client          = d7a415ac53794eb8278fa110fdbe3cab1be3a35cca5f5e98592e46b86fd6f4d4
kc_server          = bbd739da9ae8420415d0c0caf1be1065db3c9a99da3e1b389fd3a5597c5eb08b
k_h2p              = af3217cd5cc9cf6fc32bcdd325667921884fca48cce31f5ca1a6bdbecc5b4e9b
k_p2h              = 281288affbd065cf5caee3fec9519e385defd55a630c392bae7b617b9aa55b5c
client_confirm     = 2c7847a0c4b5dcdcce98fbf9afe982dab368f31f24d7e604331d895171d5dab5
server_confirm     = 63c7244bc2662c33d645484269dd8012364ef1558c2a62d8a4834bc5954f0282
CLIENT_AUTH frame  = 00420341efc7ebeda60658a68f21457caf8ccb3c6547880083a4875d7a92a69d303cd86e2c7847a0c4b5dcdcce98fbf9afe982dab368f31f24d7e604331d895171d5dab5
SERVER_AUTH frame  = 00210463c7244bc2662c33d645484269dd8012364ef1558c2a62d8a4834bc5954f0282
```
**TV2-neg Wrong code** (peer typed `"123457"`, host has `"123456"`, same scalars)
```
msg_a (peer)                 = 41627035aeae4e3d0aea78e551de16706797be6d1dd64d1ad08b5466ff6129d0c3
client_confirm (peer sends)  = f47aba9ad8a9e3eaeb19aa3be21d0cfb80664b8b4f9dd17ccba3bcb054c99bd9
confirm the host expects     = 83c117a83a542c92835879e301ea567cccff37a391d5f4e8cc7d1284a1221763
→ host MUST answer AUTH_FAIL 0x02 BAD_MAC and count one failure for the code and for the IP
Reflection: host's finish(msg_b) on its own msg_b → crate Error::BadSide → AUTH_FAIL 0x05
```
The envelope vectors below use `k_h2p` and `k_p2h` from TV2 as **direct inputs**. Envelope tests MAY hard-code these keys, so they do not depend on the handshake code.

**TV3 SESSION_CONFIG** (h→p, CTRL seq 0; PCM16, 150 ms, bass_mgmt 1, 140 Hz, upmix 0)
```
plaintext = 0000bb8001009601008c0000
nonce     = 010003000000000000000000
frame     = 003053533531010110031a2b3c4d00000000000000001ee2b162226fbffb779428f1e9a23e2d8f0adcde847290fe12dad720
```
**TV4 Clock** (t1 = 5000000123, t2 = 9000004500, t3 = 9000004620, t4 = 5000003000; both seq 7)
```
CLOCK_REQ  nonce    = 030103000000000000000007
CLOCK_REQ  datagram = 53533531010301031a2b3c4d0000000000000007be763269c5013dc81318db894f11f41483c31b1fe48f2c46   (44 B)
CLOCK_RESP datagram = 53533531010302031a2b3c4d0000000000000007ed91c8d887a7f7b00d34acca6a130e0abc4fd58207c4a39ebb2ea399d4582bdea2dc5d46fec478fd   (60 B)
θ = 4000002998 µs, δ = 2757 µs
```
**TV5 AUDIO_DATA PCM16** (h→p AUDIO seq 42; epoch 1, group 0, index 0, flags EPOCH_START; `start_pts_us = 9000150000`; packet k sample i = `((480k + i) × 37) mod 65536 − 32768` as i16 BE)
```
inner header (32 B) = 00000001000000000001010001e003c0000000000000000000000002187363f0
payload[0..16]      = 80008025804a806f809480b980de8103      sha256(payload) = ba9907f6a730ba7a8c0d70f6d91a2eb3276c6d0b6e163afc1d7a7a6fa9eb3b8b
secure header       = 53533531010201031a2b3c4d000000000000002a
nonce               = 02000300000000000000002a
ciphertext[0..16]   = 4b7ec211320f303e77498ab853c22673
tag                 = 410cce66450e751c5af434ca790995e3
datagram 1028 B, sha256 = b0619cadd62b5d31f18212b55f0c5ece1b15e712afdb01af37ac079633fc2b5a
```
**TV6 FEC parity** over TV5 packets k = 0..3 (k ≥ 1 have flags 0, stream_pos 480k), sent as AUDIO seq 46
```
xor_len = 983 ; parity[0..23] = 00010000000000000000000000078000000000000083c0
sha256(parity) = 35a0b5b75b1f091f203bc47cc2eaad2ddc03907093858b1a5eabb71b11986fce
parity datagram 1031 B, sha256 = 2fc379227934d53154a3d528f8ca3f93230977dcf56b0cb89f5e7e29b3330b0c
Dropping k = 2 and XOR-recovering it MUST reproduce Region_2 bit-for-bit.
```
**TV7 Sample packing**
```
PCM_S24BE [-1, 0, 1, 8388607, -8388608, 0x123456] = ffffff0000000000017fffff800000123456
PCM_S16BE [-1, 0, 1, 32767, -32768, 0x1234]       = ffff000000017fff80001234
```
**TV8 LR4 140 Hz @ 48 kHz** (each of the 2 cascaded biquads; `y = b0x + b1x1 + b2x2 − a1y1 − a2y2`)
```
LP b0 b1 b2 = 8.2883843987261276e-05 0.00016576768797452255 8.2883843987261276e-05
HP b0 b1 b2 = 0.98712518667153004 -1.9742503733430601 0.98712518667153004
a1 a2 (both) = -1.9740846056550854 0.97441614103103436
LR4 LP impulse y[0..3] = 6.8697315941046673e-09 5.4601789146227457e-08 2.1663612472693274e-07 5.9003051003387951e-07
LR4 HP impulse y[0..3] = 0.97441613416130302 -0.050504756745674895 -0.049187587553377599 -0.047888024783938637
(tolerance 1e-12 relative)
```
**TV9 Calibration chirp** (§13 formula, including the explicit `w(n)`; unchanged in v1.1)
```
x[1..4] = 5.5445872239427682e-06 4.2851210770756798e-05 0.00013635799569419591 0.0002968698295164268
x[2400] = -0.39018305349088783   (tolerance 1e-9)
sha256 of round_half_to_even(x·32767), clamped, as S16BE, 4800 samples = 004df05259f9a405a7f4965952f1fce4f2cbf9813bc4386f2f49a56f0ac6753b
```
**TV10 Discovery**
```
request = 53535f535552524f554e445f444953434f5645523a31   ("SS_SURROUND_DISCOVER:1")
reply   = "SS_SURROUND_HOST:1:192.168.1.20:1a2b3c4d:1:Desk"
```
**TV11 Calibration schedule** (N = 6, `capture_start_pts = 10000000000`)
```
capture_ms   = 3500
chirp_pts    = 10000500000 10001000000 10001500000 10002000000 10002500000 10003000000
silence      = [9999800000, 10003500000)
windows      = [10000450000,10000850000) [10000950000,10001350000) [10001450000,10001850000)
               [10001950000,10002350000) [10002450000,10002850000) [10002950000,10003350000)
CAL_REPORT deadline = 10008500000
```
**TV-FLAC Synthetic STREAMINFO:** see §8.4 (16-bit `…0bb800f0…`, 24-bit `…0bb80170…`).

### 20.1 What the Phase 1 tests MUST assert (`soundshare-core`)
1. **SPAKE2 via the crate:** `start_b_with_rng` / `start_a_with_rng`, using a test RNG that yields the TV1 bytes, produce exactly `msg_b` and `msg_a`. Both `finish` calls return `K_spake`.
2. **Handshake codec:** serializing TV2 gives the exact CLIENT_HELLO, SERVER_HELLO, CLIENT_AUTH and SERVER_AUTH frames. TH, all four OKM keys and both confirmations match. Parsing each frame and re-serializing it is the identity.
3. **TV2-neg:** the host-side verifier rejects `client_confirm_sent`, and a reflected `msg_b` is rejected as `MALFORMED`.
4. **Envelopes:** TV3, TV4, TV5 and TV6 seal to exactly the given bytes, open back to the plaintext, and fail to open if any single bit of header, ciphertext or tag is flipped.
5. **Replay and FEC:** the replay-window sequence in §6.3; TV6 recovery of index 2.
6. **Codecs and DSP:** TV7, TV8, TV9, the TV11 schedule arithmetic, and the STREAMINFO bytes.

**Nothing has to be generated in Phase 1.** All vectors are normative as published. If the `spake2` crate at the version pinned in `Cargo.lock` does not reproduce TV2, Phase 1 MUST stop and report it. It MUST NOT re-derive the vectors.

---

## 21. Toolchain report (re-probed 2026-11-25 for v1.1; CachyOS, kernel 7.3.6)

| Tool | Result | Blocks | Install / note |
|---|---|---|---|
| `rustc` / `cargo` | **1.100.0** / **1.100.0** | none | in `~/.cargo/bin`, which is **not on PATH in non-login shells**: every agent command MUST use `export PATH="$HOME/.cargo/bin:$PATH"` or absolute paths |
| Rust targets | **installed**: `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android` (+ host `x86_64-unknown-linux-gnu`) | none | |
| `cargo-ndk` | **4.1.2** (`~/.cargo/bin/cargo-ndk`) | none by itself | same PATH caveat. The Gradle `onlyIf` probe (§17.3) runs `cargo ndk` from Gradle's environment, so a Gradle daemon started without `~/.cargo/bin` on PATH skips the Rust build |
| JDK | **OpenJDK 17.0.21.1** at `/usr/lib/jvm/java-17-openjdk` | none | matches the `org.gradle.java.home` pin in `gradle.properties` |
| Android SDK (platform 36, build-tools, platform-tools: `aapt2`, `apksigner`, `zipalign`, `adb`) | **missing** (`ANDROID_HOME` / `ANDROID_SDK_ROOT` unset, no `~/Android/Sdk`, no `local.properties`) | **every `./gradlew` task**, including the 46 (47 after E1) JVM tests, because android.jar is needed; APK checks; device tests | `paru -S android-sdk-cmdline-tools-latest`, or the cmdline-tools zip into `~/Android/Sdk/cmdline-tools/latest`; then `sdkmanager --licenses && sdkmanager "platform-tools" "platforms;android-36" "build-tools;36.0.0"`; `export ANDROID_HOME=~/Android/Sdk`; `echo "sdk.dir=$HOME/Android/Sdk" > local.properties` |
| Android NDK | **missing** (`ANDROID_NDK_HOME` / `ANDROID_NDK_ROOT` unset) | **Android `.so` linking** and the 16 KB check on a real `.so` | `sdkmanager "ndk;28.2.13676358"`; `export ANDROID_NDK_HOME=$ANDROID_HOME/ndk/28.2.13676358` |
| Gradle wrapper | 8.13; runnable once the SDK exists (the first run downloads Gradle and AGP 8.9.1) | as for the SDK | |
| PipeWire / `pw-cli` / `libpipewire-0.3` dev | 1.6.11 / 1.6.11 / 1.6.11; `libspa-0.2` present | none (`pipewire` crate 0.9.2 builds against these headers; 0.8 does not, D19) | the PipeWire gates are `cargo build/test -p soundshare-linux --features pipewire` |
| `pkg-config`, `clang` / `libclang` / `llvm-readelf` | pkgconf 3.0.11; LLVM 23.1.5 | none | |

### 21.1 Fallback build behavior (exact)
1. **Unblocked now:** `cargo build/test --workspace` on Linux. This covers core, linux (default features, no PipeWire) and jni (host build with the null audio sink). The PipeWire gates are additionally `cargo build/test -p soundshare-linux --features pipewire`, which this machine supports. The Linux end-to-end binary test needs a live PipeWire session and is `#[ignore]`d by default. Run it with `cargo test -p soundshare-linux --features pipewire --test e2e_binary -- --ignored`. `cargo check --target aarch64-linux-android -p soundshare-jni` type-checks. It does not link.
2. **Blocked (no NDK):** `cargo ndk … build` cannot link Android `.so` files. Gradle's `cargoNdkBuild` is skipped (`onlyIf` fails), and an APK built later ships without the `.so`, with `isAvailable() == false`.
3. **Blocked (no SDK):** every Gradle gate: `./gradlew test`, `assembleDebug`, lint, APK checks. Android Java can be written but not compiled. The surround-verifier MUST report these gates as **BLOCKED (toolchain: Android SDK/NDK)**, never PASS.
4. **No PipeWire headers** (not the case here): the default `cargo build -p soundshare-linux` gives WAV/stdin sources only (D19). Only `--features pipewire` needs the headers.
5. **AGP stays at 8.9.1** (user decision, §22 D12). compileSdk-36 warnings from AGP 8.9.1 are **expected and acceptable**. They are not a gate failure, and no agent may bump AGP or change `gradle/libs.versions.toml` to silence them.

---

## 22. Resolved decisions (user-approved 2026-11-25)

| # | Decision | Where |
|---|---|---|
| D1 | **SPAKE2 replaces HMAC-PSK.** RustCrypto `spake2` 0.4.0, Ed25519, A = peer and B = host, fixed identities, the session ID inside the password, an HKDF key schedule bound to the session ID and transcript, and HMAC key confirmation with the client proving first. X25519 is removed. The 5 s timeout, rotation after 5 failures, the 3-failure 60 s IP ban, and the no-auto-retry rule are kept. **Accepted residual:** core zeroizes everything the pinned crates permit. The internal state of `spake2` 0.4.0 (`Spake2`, `Password`), the `hkdf` PRK and the `hmac` states are not wiped, because they have no `Zeroize` and `unsafe` is forbidden | §0.3, §5, §5.4, §14, §15.2, §20 |
| D2 | **Lossless wire; resampling only at playback.** PCM/FLAC + XOR FEC on the wire. The ±0.1 % PLL resampler runs only on the peer. "Bit-perfect" means **transport + host path for file sources** (rev 9: capture sources are always resampled by the §8.7 corrector, so they are never bit-exact) | §11.2, §12.2 |
| D3 | **E1 approved:** a 1-line `NetUtils.isAllowedCustomPort` change excluding 5010-5013, plus a new unit test | §1.4 |
| D4 | **E2 approved:** a 1-line `activeOtherMode` addition, making mutual exclusion two-way. Consequence decided by the architect: **the Android host MAY use MediaProjection capture in v1, as Phase 2b**, under the conditions in §17.2 | §1.3, §1.4, §17.2 |
| D5 | **Calibration:** one continuous capture of `500 ms × (N + 1)` (3.5 s for 6), chirps at `capture_start + 500 ms × (i + 1)`, silence window `[start − 200 ms, start + capture_ms)` | §7, §13, §20 TV11 |
| D6 | **LFE at −6 dB**, no +10 dB in-band boost | §12.3 |
| D7 | **The Android host does not play locally** in v1 | §2, §12.3 |
| D8 | `.gitignore` no longer ignores `*.md` (changed by the coordinator), so this spec is tracked | §0.1 |
| D9 | The native library is **`libsoundshare_jni.so`** | §0.3, §16.1 |
| D10 | **Linux host local LFE:** with `--local-output`, the Linux host plays the <140 Hz `LFE_out` on its default PipeWire sink whenever **no peer holds the LFE role** (at pts, on host time) | §12.3, §18 |
| D11 | **E3 approved:** the stale port text left by E1 (the NetUtils javadoc and the Settings error string) is updated with exact literal text. E1, E2 and E3 are the only permitted legacy edits | §1.4 |
| D12 | **AGP stays at 8.9.1.** Do not bump it. compileSdk-36 warnings are expected and acceptable | §21.1 |
| D13 | **Capture-side drift correction is owned by core** (`capture_clock`, architect decision on verifier item W4). linux/jni supply only timestamps and PCM | §2.1, §8.7, §16.2, §17.2, §18 |
| D14 | **Discovery answers version digits `1`-`9`** with the host's own `proto_ver` (architect ruling on verifier item W7). Everything else is ignored | §4, §19 |
| D15 | **W5 Option 1 approved (2026-11-26): integrator seeding.** A 1.5 s AAudio least-squares fit (code shared with §8.7 via `LinearClockFit`) plus the Kalman skew preloads `I` with the correcting ppm (±500 clamp). The initial phase is zeroed by a hard resync. The seed is refined once a second until 10 s. Hard resyncs retain `I`. The normative sync target is ±250 µs p95 from 10 s and ≤ 500 µs after 2 s, checked by the §11.2.3 gate. Gains are unchanged. **Option 2 (retune) is rejected** unless the gate fails in simulation, and a failure escalates to the user. It is never retuned silently | §11.2, §11.2.1-§11.2.3 |
| D16 | **§8.7 CT1 conflict ruling (architect, 2026-11-26).** CT1 could not pass at a 10 s window: about 6 ppm σ against a ±10 ppm limit checked continuously. The fix is **capture-only**: the `CaptureClockParams` defaults become `window_s = 30.0`, `max_points = 512`. The worst modeled \|ppm − d\| is 3.8 ppm over d ∈ ±1000, reproduced independently. CT1 tests ±900; ±1000 moves to CT1e (clamp edge), and `ppm_limit` stays 1000. **The PLL's `LinearClockFit` instance (10 s, 128, 50 ms), its behavior and the PG/PR/PS gates are unchanged.** Capture-to-presentation latency is unchanged (anchor-defined, `playout_delay + 50 ms`). The fit memory grows from 2 to 8 KiB. A genuine rate ramp is followed with about 15 s of lag (≈ 0.25 ppm at 1 ppm/min), which the phase term absorbs | §8.7, §11.2.1 |
| D17 | **Step and timestamp hardening (verifier W-A) and capture rate range (W-B), architect ruling 2026-11-26.** W-A: a plausibility gate holds any single sample more than 20 ms from `e_f` and acts only on a confirmed step. Steps ≤ C (`playout_delay + 100 ms`) are crossfaded. Steps > C late re-anchor forward in O(1) via a bounded, saturating skip. Steps > C early insert at most C of silence at a time. Confirmed steps keep `I` and never count toward or trigger re-seeding. jni MUST sanity-check AAudio timestamps. A STREAM_START more than 2 s in the future is a protocol error. `capture_clock` gains `observe()` plausibility, a consistent-points recovery, re-base on restart, q-only output pacing (withdrawing rev 5's `max(p, q)`) and clamped resync magnitudes. W-B: capture `nominal_rate_hz` is restricted to 8-48 kHz (higher rates use the file path). D15 gains, wire and vectors are unchanged. PG/PR/PS results are unchanged by construction (RA5) | §8.7, §11.2, §11.2.1, §11.2.3, §11.2.4 |
| D18 | **Audit #3 low-severity rulings (architect, 2026-11-26; additive).** W-1: a non-finite `e` makes no PLL update (only `elapsed` and the re-seed window clock advance by `dt`) and discards any pending candidate as a glitch, so it can never bridge a confirmed step (RA7). W-2: after 10 s (100 consecutive blocks) of `clock_fault`, the host sends `STREAM_STOP` reason 2 once, stops capture, keeps the session and does not restart automatically. Linux shows a fixed TUI line and starts again on `s`; jni raises `onStateChanged(20, −13)` once (LCF1-4, JCF1-3). No wire, vector, ABI-signature or D15 change | §8.7, §11.2.4, §16.8, §17.2, §18 |
| D19 | **B1 approved (user, 2026-11-26): `pipewire = "0.9"` and a non-default `pipewire` feature.** 0.8 → libspa 0.8.0 (bindgen 0.69.5) fails against the PipeWire 1.6.11 headers (`spa_pod_builder` has no `data`/`size`). 0.9 resolves to 0.9.2 (MSRV 1.77 < 1.80, bindgen 0.72.1) and passed a real smoke test (a 6-port sink, CLOCK_MONOTONIC `pw_time.now`, 48000.0 Hz, clean teardown). soundshare-linux builds and tests without PipeWire by default. Without the feature, `--source pipewire` and `--local-output` exit with status 2 and a clear message. The PipeWire gates are `--features pipewire`. No wire, vector, ABI or gain change | §15.2, §15.3, §18, §21 |
| D20 | **Leading-edge calibration detector (user's Phase 3 instruction: a "rustfft leading-edge detector").** The arrival is the earliest local maximum (±8 samples) of the analytic-signal envelope of the FFT matched filter that is within 6 dB of the window's peak and has SNR ≥ 15 dB over the median of the squared envelope. It is refined by a parabolic fit. A later, stronger reflection is expected. The slot is ambiguous only if two candidates within 6 dB of each other are closer than 2 ms. Tests CA1-CA6. TV9/TV11, the wire and the CAL_REPORT layout are unchanged | §13 |
| D21 | **Phase 3 host-calibration rules made normative (from the Linux implementation, 2026-11-28).** H1: round `capture_start` up to a 125 µs multiple from `start_pts`, so chirps land on exact samples. H2: refusals use `cal_id = 0`; reasons 1 busy/no stream/no roles, 2 deadline, 3 no `MIC_CALIBRATOR` or mic failure, 4 setup change or operator abort (the §7 values are unchanged, and their meanings are clarified). H3: a calibrator disconnect cancels silently; a stream stop after the capture ends does not abort; a calibrator `CAL_ABORT` ends it. H4: per-peer offsets are carried in later `ROLE_ASSIGN`s. H5: early reports are accepted, and wrong peer or wrong `cal_id` is ignored. H6: the local LFE is silenced in the calibration window. Also: the §14 handshake-timeout granularity note (≤ 50 ms). No wire, vector or ABI change | §7, §13, §14, §16.9, §18 |
| D22 | **Offset changes take effect instantly (user decision, 2026-11-28).** Any change of `S = role_offset + nudge − device_latency` while playing (from `CAL_RESULT` status 0, a changed `ROLE_ASSIGN` offset, or `nativeSetOffsets`) is applied at the first render after receipt as one crossfaded timeline step of `−round_half_even(Δ·0.048)` samples, using the Stage's Step mechanism. It is not a PLL event: `I`, `e_f`, the lock timer and the state are untouched, it never counts toward or triggers re-seeding, there is no glitch, and polls are suppressed until it has rendered. Inserts above C are chunked. API: `Playout::apply_offset_change` / `OffsetStep`. Tests OC1-OC5 and JCE1 (back-to-back calibrations: each second-run delta matches the independently measured truth change within ±21 µs, and |delta| ≤ 250 µs, so nothing doubles). No wire, vector or D15-gain change; PG/PR/PS/RA unchanged | §11.2.5, §13, §16.10, §18 |
| D23 | **Total positive timeline shift clamped (user decision, 2026-11-28).** `role_offset_us + nudge_us ≤ +100 000 µs`, the jitter buffer's 100 ms headroom (§14). The per-field ranges still apply. The core setters and `apply_offset_change` reject over-limit pairs with `Err(InvalidArg)` and change nothing. Host-driven overflow (`CAL_RESULT`/`ROLE_ASSIGN`) reduces the peer's nudge to `100 000 − role_offset`, mirrored and persisted by Java through the existing callbacks. A user `nativeSetOffsets` overflow returns `ERR_INVALID_ARG`, with the UI message "Total delay for this speaker can't exceed 100 ms." Test OC6. No wire, vector or ABI change | §11.1, §11.2.5, §14, §16.2, §16.10, §17.2 |
| D24 | **Dolby file sources (user decision, 2026-11-29).** The user asked for Dolby Atmos `.m4a` playback: option 3 (the phone's own licensed Dolby decoder through `MediaCodec`) where the phone has one, else option 2 (an open-source decoder). Implemented: option 3 through the NDK in `soundshare-jni::media_ndk` (§12.1a), with no new crate and no JNI signature change. **D24b (user-approved 2026-11-29, after a security review of the pinned commit):** option 2 is OpenJOC (`github.com/chyinan/OpenJOC`, Apache-2.0, pure Rust, E-AC-3 **JOC only**, self-described as experimental, not on crates.io), a pinned git dependency of `soundshare-jni` (§15.3), so the root `Cargo.toml` is unchanged. Order: symphonia (lossless) → platform `eac3-joc` → platform `eac3` (the full 5.1 core) → OpenJOC. Lossy, never bit-perfect (§12.2) | §12.1a, §12.2, §17 |

**There are no open questions.** (Not done, by choice: Dolby on the Linux host, which would need an MP4 demuxer.)
