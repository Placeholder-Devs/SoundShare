# CLAUDE.md

**SoundShare:** an Android app (Java) that streams audio over local Wi-Fi, plus a new Rust **5.1 surround** system (Rust core, JNI library, Linux PipeWire host).

**Start here:** read `docs/HANDOFF.md`. It holds the current state, the open bugs, pending user decisions, the environment, the gates and the rules. Don't load the big specs whole; grep their `## ` headings and read only the section you need.

## Layout
- `app/src/main/java/com/example/soundshare/*.java`: the legacy app (MainActivity is about 7,200 lines). Frozen except for the approved edits (HANDOFF §4).
- `app/src/main/java/com/example/soundshare/surround/`: the 5.1 Android UI and service.
- `rust/soundshare-core`: protocol, crypto, DSP, sync and calibration. `rust/soundshare-jni` builds `libsoundshare_jni.so`. `rust/soundshare-linux` is the PipeWire host.
- `docs/SURROUND_SPEC.md`: the 5.1 contract (decisions in §22). `docs/FILESHARE_SYNC_SPEC.md`: the Phase 4 design (not approved yet). `AUDIT.md`: the legacy app audit.
- Ignore `c/` (Linux C client, out of scope), `_backup/` and `main_activity_java_v*.java`.

## Must-know
- Start every shell command with: `export PATH="$HOME/.cargo/bin:$PATH" ANDROID_HOME="$HOME/Android/Sdk" ANDROID_NDK_HOME="$HOME/Android/Sdk/ndk/28.2.13676358"`
- **Don't commit** unless the user asks (everything is currently uncommitted on `main`).
- AGP is pinned at 8.9.1. `rust/Cargo.toml` must stay byte-identical to SURROUND_SPEC §15.2. Never change spec test vectors or PLL gains; if a gate fails, escalate to the user.
- Never touch the user's PipeWire default sink or their `virtual-surround-7.1-flat` nodes. Never install on a device without asking.
- Gates and test counts: HANDOFF §3.
