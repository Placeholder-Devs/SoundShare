package com.example.soundshare.surround;

import java.util.Locale;

/**
 * Pure-Java UI logic of the 5.1 Surround screen: the Start/Stop state machine, source-file
 * checks and messages, and the host's stream-status text. No Android dependencies (JVM tests).
 */
public final class SurroundUi {
    private SurroundUi() {}

    // ---- session phase (SurroundService.sessionPhase) ----
    public static final int PHASE_IDLE = 0;
    /** start() called; the service has not created the engine yet. */
    public static final int PHASE_STARTING = 1;
    /** An engine exists (or the FGS is up after a failed engine start). */
    public static final int PHASE_RUNNING = 2;
    /** Stop requested; the engine is being destroyed. */
    public static final int PHASE_STOPPING = 3;

    /** Phase from the service's facts (the single source of truth for the button). */
    public static int phase(boolean destroying, boolean hasEngine, boolean foreground, boolean active) {
        if (destroying) return PHASE_STOPPING;
        if (hasEngine || foreground) return PHASE_RUNNING;
        if (active) return PHASE_STARTING;
        return PHASE_IDLE;
    }

    public static String startStopLabel(int phase) {
        switch (phase) {
            case PHASE_STARTING: return "Stop";
            case PHASE_RUNNING: return "Stop";
            case PHASE_STOPPING: return "Stopping…";
            default: return "Start";
        }
    }

    /** Stop stays available while starting (it cancels the start); disabled only while stopping. */
    public static boolean startStopEnabled(int phase) {
        return phase != PHASE_STOPPING;
    }

    /** True if pressing the button means Stop (otherwise Start). */
    public static boolean buttonStops(int phase) {
        return phase == PHASE_STARTING || phase == PHASE_RUNNING;
    }

    /** The Speaker/Host choice is only editable when nothing runs. */
    public static boolean modeSelectable(int phase) {
        return phase == PHASE_IDLE;
    }

    // ---- plain-language labels (the protocol names FL/FR/... stay in logs and diagnostics) ----
    private static final String[] ROLE_LABELS = {
            "Front left", "Front right", "Centre", "Subwoofer", "Surround left", "Surround right"};

    /** A speaker position in everyday words; standby is "No position yet". */
    public static String roleLabel(int role) {
        if (role >= 0 && role < ROLE_LABELS.length) return ROLE_LABELS[role];
        return role == SurroundProtocol.ROLE_STANDBY ? "No position yet" : "Unknown position";
    }

    private static final String[] ROLE_SHORT = {"Front left", "Front right", "Centre", "Sub", "Rear left", "Rear right"};

    /** Short label for the room map ("Front left", "Sub", ...). */
    public static String roleShort(int role) {
        return role >= 0 && role < ROLE_SHORT.length ? ROLE_SHORT[role] : "";
    }

    /** Phone names indexed by role 0..5 from a roster (standby and unknown roles are skipped). */
    public static String[] namesByRole(int[] roles, String[] names) {
        String[] out = new String[6];
        if (roles == null || names == null) return out;
        for (int i = 0; i < Math.min(roles.length, names.length); i++) {
            int r = roles[i];
            if (r < 0 || r >= 6) continue;
            out[r] = out[r] == null ? names[i] : out[r] + " + " + names[i];
        }
        return out;
    }

    /** The six positions in role-index order (for the position picker). */
    public static String[] roleLabels() {
        return ROLE_LABELS.clone();
    }

    /** The headline status: what is happening, in words a non-engineer understands. */
    public static String statusTitle(int state) {
        switch (state) {
            case SurroundProtocol.STATE_IDLE: return "Not running";
            case SurroundProtocol.STATE_DISCOVERING: return "Looking for hosts…";
            case SurroundProtocol.STATE_CONNECTING: return "Connecting…";
            case SurroundProtocol.STATE_AUTHENTICATING: return "Pairing…";
            case SurroundProtocol.STATE_CONNECTED: return "Connected";
            case SurroundProtocol.STATE_STREAMING: return "Playing";
            case SurroundProtocol.STATE_CALIBRATING: return "Calibrating…";
            case SurroundProtocol.STATE_DISCONNECTED: return "Disconnected";
            case SurroundProtocol.STATE_ERROR: return "Something went wrong";
            case SurroundProtocol.STATE_HOST_LISTENING: return "Hosting";
            case SurroundProtocol.STATE_HOST_STREAMING: return "Hosting · playing";
            case SurroundProtocol.STATE_HOST_CALIBRATING: return "Hosting · calibrating";
            default: return SurroundProtocol.stateName(state);
        }
    }

    /** The channel shown big in the speaker's display ("Front left", or "No spot yet"). */
    public static String channelReadout(int role) {
        return role >= 0 && role < ROLE_LABELS.length ? ROLE_LABELS[role] : "No spot yet";
    }

    /**
     * Text for a status readout: trimmed, with runs of whitespace collapsed. Case and punctuation
     * are kept (sentence case; the 14-segment display font is retired).
     */
    public static String readout(String text) {
        if (text == null) return "";
        return text.trim().replaceAll("\\s+", " ");
    }

    /** The speaker's position line. */
    public static String positionLine(int role) {
        return role == SurroundProtocol.ROLE_STANDBY
                ? "No position yet: choose one below."
                : "This phone plays: " + roleLabel(role);
    }

    /**
     * Warns that stereo songs leave some speakers silent: while streaming without Virtual 5.1
     * and a speaker holds the centre, subwoofer or a surround position. The host can't tell
     * whether the file is stereo (5.1 files play on every position), so this is phrased as
     * "if". Empty when it doesn't apply.
     */
    public static String silentRoleHint(boolean streaming, boolean upmix, int[] roles) {
        if (!streaming || upmix || roles == null) return "";
        StringBuilder silent = new StringBuilder();
        for (int r : roles) {
            if (r >= 2 && r <= 5) {
                String l = roleLabel(r);
                if (silent.indexOf(l) >= 0) continue;
                if (silent.length() > 0) silent.append(", ");
                silent.append(l);
            }
        }
        if (silent.length() == 0) return "";
        return "If this song is stereo, " + silent + " stay silent. To fill every speaker: "
                + "Stop, tick \"Fill all speakers from stereo songs\", then Start again.";
    }

    /** The Advanced fold's toggle text. */
    public static String advancedLabel(boolean open) {
        return open ? "Hide advanced settings" : "Advanced settings";
    }

    // ---- source files (core FileSource: lossless containers only) ----
    public static final String SUPPORTED_FORMATS =
            "Supported: FLAC, WAV (PCM) and MKA/MKV with FLAC or PCM audio (lossless), plus "
                    + "Dolby Digital, Dolby Digital Plus and Dolby Atmos (E-AC-3, AC-4) in M4A/MP4/MKV, "
                    + "using this phone's Dolby decoder, or the built-in open-source decoder for Atmos "
                    + "(decoded, not bit-perfect). MP3, AAC, OGG/Opus, other lossy formats and "
                    + "DRM-protected files are not supported.";

    private static final String[] LOSSY_MIME = {
            "audio/mpeg", "audio/mp3", "audio/aac", "audio/x-aac", "audio/ogg", "audio/opus", "audio/vorbis", "audio/webm",
            "audio/3gpp", "audio/3gpp2", "audio/amr", "audio/amr-wb", "audio/x-ms-wma",
            "audio/midi", "audio/x-midi"};
    /** Extensions of containers that may hold lossless or Dolby audio: native decides. */
    private static final String[] MAY_PLAY_EXT = {
            "flac", "wav", "mka", "mkv", "m4a", "mp4", "ec3", "eac3", "ac3", "ac4"};
    private static final String[] LOSSY_EXT = {
            "mp3", "m4b", "aac", "ogg", "oga", "opus", "wma", "amr", "3gp", "webm",
            "mid", "midi"};

    /**
     * Checks a picked file before it reaches native. Returns null when it may be playable
     * (known lossless, or unknown: native decides), else a message for the user.
     */
    public static String sourceProblem(String mimeType, String displayName) {
        String mime = mimeType == null ? "" : mimeType.trim().toLowerCase(Locale.ROOT);
        String ext = extension(displayName);
        // A container that can hold lossless or Dolby audio goes to native, whatever MIME type
        // the picker reports: Android's storage provider guesses the type from the extension
        // and calls every .m4a "audio/mpeg" (MP3), which refused Dolby Atmos M4A files.
        // Native refuses an AAC or DRM-protected one with its own message.
        for (String e : MAY_PLAY_EXT) {
            if (ext.equals(e)) return null;
        }
        for (String m : LOSSY_MIME) {
            if (mime.equals(m)) return lossyMessage(displayName, ext);
        }
        for (String e : LOSSY_EXT) {
            if (ext.equals(e)) return lossyMessage(displayName, ext);
        }
        if (!mime.isEmpty() && !mime.startsWith("audio/") && !mime.startsWith("video/x-matroska")
                && !mime.equals("video/mp4") && !mime.equals("application/octet-stream") && !mime.equals("application/x-flac")) {
            return "\"" + nameOr(displayName) + "\" is not an audio file. " + SUPPORTED_FORMATS;
        }
        return null;
    }

    private static String lossyMessage(String name, String ext) {
        String kind = ext.isEmpty() ? "a lossy format" : ext.toUpperCase(Locale.ROOT) + " (lossy)";
        return "Can't play \"" + nameOr(name) + "\": " + kind
                + ". 5.1 Surround plays lossless audio and Dolby formats only. " + SUPPORTED_FORMATS;
    }

    /** Message for a native error returned by nativeHostSetSourceFile. */
    public static String sourceErrorMessage(int code, String displayName) {
        String n = nameOr(displayName);
        switch (code) {
            case SurroundProtocol.OK:
                return "";
            case SurroundProtocol.ERR_UNSUPPORTED:
                return "Can't play \"" + n + "\": format not supported (an M4A is often AAC or "
                        + "DRM-protected, and Dolby needs a phone with a Dolby decoder). "
                        + SUPPORTED_FORMATS;
            case SurroundProtocol.ERR_DECODE:
                return "Can't play \"" + n + "\": the file could not be decoded. " + SUPPORTED_FORMATS;
            case SurroundProtocol.ERR_IO:
                return "Can't read \"" + n + "\". Pick it again, or copy it to the phone first. "
                        + SUPPORTED_FORMATS;
            case SurroundProtocol.ERR_INVALID_STATE:
                return "Start hosting first, then pick a file.";
            default:
                return "Can't play \"" + n + "\": " + SurroundProtocol.errorMessage(code);
        }
    }

    /** Message for a refused nativeHostStartCalibration. */
    public static String calibrationRefusal(int code) {
        switch (code) {
            case SurroundProtocol.ERR_INVALID_STATE:
                return "Calibration needs a playing file and at least one speaker with a role "
                        + "(and no calibration already running).";
            case SurroundProtocol.ERR_UNSUPPORTED:
                return "That speaker has no microphone: choose another phone to calibrate with.";
            case SurroundProtocol.ERR_INVALID_ARG:
                return "That speaker is no longer connected.";
            default:
                return SurroundProtocol.errorMessage(code);
        }
    }

    static String extension(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return "";
        return name.substring(dot + 1).trim().toLowerCase(Locale.ROOT);
    }

    private static String nameOr(String n) {
        return n == null || n.trim().isEmpty() ? "this file" : n.trim();
    }

    // ---- host stream status (D7: the Android host never plays audio itself) ----
    public static final String HOST_NO_LOCAL_AUDIO =
            "This phone sends the music and does not play audio itself; speaker phones play it.";

    /** What to do first, before Start was pressed. */
    public static String idleHint(boolean host) {
        return host ? "Press Start, then choose music. Speaker phones join with the pairing code."
                : "Press Start, then find the host and enter its pairing code.";
    }

    /** "mm:ss" (or "h:mm:ss"). */
    public static String formatElapsed(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.ROOT, "%02d:%02d", m, sec);
    }

    /**
     * The host's stream panel: what plays, for how long, and who actually receives it.
     *
     * @param state host state (20 listening, 21 streaming, 22 calibrating)
     * @param sourceName the current or last file (null: none picked yet)
     * @param elapsedMs time since the stream started (streaming only)
     * @param roles roster roles; {@code names} the matching speaker names
     */
    public static String hostStreamInfo(int state, String sourceName, boolean finished,
                                        long elapsedMs, int[] roles, String[] names) {
        StringBuilder sb = new StringBuilder();
        boolean streaming = state == SurroundProtocol.STATE_HOST_STREAMING
                || state == SurroundProtocol.STATE_HOST_CALIBRATING;
        if (streaming) {
            sb.append("Now streaming: ").append(nameOr(sourceName)).append("  ")
                    .append(formatElapsed(elapsedMs)).append('\n');
        } else if (finished && sourceName != null) {
            sb.append("Finished: ").append(nameOr(sourceName)).append(". Choose more music.\n");
        } else {
            sb.append("Nothing playing. Choose music to start.\n");
        }
        int n = roles == null || names == null ? 0 : Math.min(roles.length, names.length);
        StringBuilder rx = new StringBuilder();
        int speakers = 0;
        for (int i = 0; i < n; i++) {
            speakers++;
            if (roles[i] == SurroundProtocol.ROLE_STANDBY) continue;
            if (rx.length() > 0) rx.append(", ");
            rx.append(roleLabel(roles[i])).append(" (").append(names[i]).append(')');
        }
        if (speakers == 0) {
            sb.append("No speakers connected: nothing is being heard.");
        } else if (rx.length() == 0) {
            sb.append(speakers).append(speakers == 1 ? " speaker" : " speakers")
                    .append(" connected but none has a position yet: nothing is being heard.");
        } else {
            sb.append(streaming ? "Receiving: " : "Speakers: ").append(rx);
        }
        return sb.toString();
    }

    // ---- peer diagnostics (real-device debugging; derived from the §16.5 telemetry) ----

    /**
     * One plain-language line saying what a speaker is waiting for, or what is wrong.
     *
     * @param t telemetry (16 slots)
     * @param audioError the AAudio output failed to open (ERR_AUDIO_DEVICE seen)
     * @param streamingForMs how long the peer has been in STREAMING (0 if not)
     */
    public static String peerDiagnosis(long[] t, boolean audioError, long streamingForMs) {
        if (t == null || t.length < SurroundProtocol.TELEMETRY_SLOTS) return "";
        int st = (int) t[SurroundProtocol.T_STATE];
        int role = (int) t[SurroundProtocol.T_ROLE];
        long epoch = t[SurroundProtocol.T_EPOCH];
        long pkts = t[SurroundProtocol.T_PKTS];
        boolean clock = t[SurroundProtocol.T_CLOCK_LOCKED] != 0;
        if (st == SurroundProtocol.STATE_CONNECTING) return "Connecting to the host…";
        if (st == SurroundProtocol.STATE_AUTHENTICATING) return "Pairing (checking the code)…";
        if (st != SurroundProtocol.STATE_CONNECTED && st != SurroundProtocol.STATE_STREAMING
                && st != SurroundProtocol.STATE_CALIBRATING) {
            return "";
        }
        if (audioError) {
            return "Problem: this phone's audio output could not be opened. Close other audio apps and reconnect.";
        }
        if (role == SurroundProtocol.ROLE_STANDBY) {
            return "Connected, but this speaker has no role yet, so it receives no audio. "
                    + "Choose a role and tap Request role.";
        }
        if (epoch == 0) {
            return "Ready as " + SurroundProtocol.roleName(role)
                    + ". Waiting for the host to play a file.";
        }
        if (!clock && streamingForMs > 3000) {
            return "Problem: clock sync with the host is not working (UDP port 5012 may be blocked "
                    + "between the phones, e.g. a guest network or Wi-Fi client isolation).";
        }
        if (pkts == 0) {
            return streamingForMs > 3000
                    ? "Problem: the host is streaming but no audio arrives (UDP port 5011 may be "
                    + "blocked between the phones, e.g. a guest network or Wi-Fi client isolation)."
                    : "Stream started, waiting for audio…";
        }
        return "Playing " + SurroundProtocol.roleName(role) + " (buffer "
                + t[SurroundProtocol.T_BUFFER_MS] + " ms).";
    }

    /** Compact one-line diagnostics: role, epoch, packets, loss, clock and PLL state. */
    public static String peerDiagnostics(long[] t) {
        if (t == null || t.length < SurroundProtocol.TELEMETRY_SLOTS) return "";
        return String.format(Locale.ROOT,
                "Diagnostics: state %d, role %s, epoch %d, pkts %d, lost %d, late %d, fec %d, "
                        + "auth fail %d, clock %s, pll %s",
                t[SurroundProtocol.T_STATE], SurroundProtocol.roleName((int) t[SurroundProtocol.T_ROLE]),
                t[SurroundProtocol.T_EPOCH], t[SurroundProtocol.T_PKTS], t[SurroundProtocol.T_LOST],
                t[SurroundProtocol.T_LATE], t[SurroundProtocol.T_FEC_RECOVERED],
                t[SurroundProtocol.T_AUTH_FAIL], t[SurroundProtocol.T_CLOCK_LOCKED] != 0 ? "locked" : "syncing",
                t[SurroundProtocol.T_PLL_LOCKED] != 0 ? "locked" : "tracking");
    }

    /**
     * Host warning when speakers hold roles while streaming but report no packets (their 1 Hz
     * TELEMETRY totals, host telemetry slot 7). Empty when all is well.
     */
    public static String hostDeliveryWarning(boolean streaming, long streamingForMs, int rolesHeld,
                                             long speakerPkts) {
        if (!streaming || rolesHeld == 0 || streamingForMs < 4000 || speakerPkts > 0) return "";
        return "Problem: speakers hold roles but report no audio. UDP (ports 5011-5012) may be "
                + "blocked between the phones (guest network or Wi-Fi client isolation).";
    }

    /**
     * Why a calibration request was refused (CAL_ABORT reason 1 = busy, 3 = mic), as precisely
     * as this phone can tell: the wire carries only the reason code (SPEC §13 H2).
     */
    public static String calibrationAbortReason(int reason, boolean hostStreaming, boolean anyRole,
                                                boolean ownRole) {
        switch (reason) {
            case 1:
                if (!hostStreaming) return "Calibration refused: the host is not playing a file. Pick a file on the host first.";
                if (!anyRole) return "Calibration refused: no speaker has a role yet. Request a role on each speaker.";
                return "Calibration refused: another calibration is already running. Try again in a few seconds.";
            case 2:
                return "Calibration timed out: the host got no result in time. Try again.";
            case 3:
                return ownRole || anyRole
                        ? "Calibration failed: the microphone could not be used (permission, busy mic, or the screen was left)."
                        : "Calibration refused: this phone was not accepted as a microphone.";
            case 4:
                return "Calibration cancelled: the speaker setup changed (a speaker left, roles changed, or playback stopped).";
            default:
                return "Calibration aborted.";
        }
    }

    /** Host-side refusal of nativeHostStartCalibration, with the precise cause. */
    public static String hostCalibrationRefusal(int code, boolean streaming, boolean anyRole,
                                                boolean calibrating) {
        if (code == SurroundProtocol.ERR_INVALID_STATE) {
            if (calibrating) return "A calibration is already running.";
            if (!streaming) return "Calibration needs a playing file: choose a file first.";
            if (!anyRole) return "Calibration needs at least one speaker with a role.";
        }
        return calibrationRefusal(code);
    }

    // ---- Phase 3 UI helpers (pure Java, covered by SurroundUiTest) ----

    private static final String[] ROLE_CODES = {"FL", "FR", "FC", "LFE", "SL", "SR"};

    /** Short canonical channel code ("FL", "FR", "FC", "LFE", "SL", "SR"), or "" for standby. */
    public static String roleCode(int role) {
        return role >= 0 && role < ROLE_CODES.length ? ROLE_CODES[role] : "";
    }

    /** Unmistakable role badge text ("Role: FL — Front left"). */
    public static String roleBadgeText(int role) {
        if (role >= 0 && role < ROLE_CODES.length) {
            return "Role: " + ROLE_CODES[role] + " — " + roleLabel(role);
        }
        if (role == SurroundProtocol.ROLE_STANDBY) {
            return "Role: Standby — No position yet";
        }
        return "Role: Unknown";
    }

    /** Speaker sheet role summary ("FL — Front left", or "Standby — No position yet"). */
    public static String speakerSheetRoleLabel(int role) {
        if (role >= 0 && role < ROLE_CODES.length) {
            return ROLE_CODES[role] + " — " + roleLabel(role);
        }
        if (role == SurroundProtocol.ROLE_STANDBY) {
            return "Standby — No position yet";
        }
        return "Unknown position";
    }

    /** "1:23 / 4:18", or "1:23" when the length is unknown (0). */
    public static String playbackText(long positionMs, long durationMs) {
        String pos = clockText(positionMs);
        return durationMs > 0 ? pos + " / " + clockText(durationMs) : pos;
    }

    private static String clockText(long ms) {
        long s = Math.max(0, ms) / 1000;
        long h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0
                ? String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec)
                : String.format(Locale.ROOT, "%d:%02d", m, sec);
    }

    /**
     * Whether the 5.1 / Dolby Atmos mode can change how this file plays. False only for files
     * that can't hold a Dolby track (FLAC, WAV); anything else (MKA/MKV, M4A, ...) may.
     */
    public static boolean surroundModeAffects(String fileName) {
        if (fileName == null) return true;
        switch (extension(fileName.trim().toLowerCase(Locale.ROOT))) {
            case "flac":
            case "wav":
                return false;
            default:
                return true;
        }
    }

    /** Short format badge ("FLAC", "WAV", "Atmos", "Dolby", "MKV", "MKA", "M4A", "MP4"), or "". */
    public static String formatBadge(String fileName) {
        if (fileName == null || fileName.trim().isEmpty()) return "";
        String lower = fileName.trim().toLowerCase(Locale.ROOT);
        String ext = extension(lower);
        boolean atmos = lower.contains("atmos");
        switch (ext) {
            case "flac": return "FLAC";
            case "wav": return "WAV";
            case "ec3":
            case "eac3":
            case "ac4":
            case "ac3":
                return atmos ? "Atmos" : "Dolby";
            case "mkv": return atmos ? "Atmos" : "MKV";
            case "mka": return "MKA";
            case "m4a": return atmos ? "Atmos" : "M4A";
            case "mp4": return atmos ? "Atmos" : "MP4";
            default: return "";
        }
    }

    /** True if any speaker holds FC, LFE, SL, or SR (roles 2..5) while streaming without upmix. */
    public static boolean hasSilentSurroundRoles(boolean streaming, boolean upmix, int[] roles) {
        if (!streaming || upmix || roles == null) return false;
        for (int r : roles) {
            if (r >= 2 && r <= 5) return true;
        }
        return false;
    }

    /** Host inline banner text when stereo tracks leave FC/LFE/SL/SR silent. */
    public static String silentRoleBannerText(boolean streaming, boolean upmix, int[] roles) {
        if (!hasSilentSurroundRoles(streaming, upmix, roles)) return "";
        return "Stereo track playing — Centre, Subwoofer, and Surround roles are silent unless Virtual 5.1 is on.";
    }

    /** Speaker inline hint when holding FC/LFE/SL/SR while host streams. */
    public static String peerSilentRoleHint(boolean streaming, int role) {
        if (!streaming || role < 2 || role > 5) return "";
        return "If the host plays a stereo track without Virtual 5.1, this position stays silent. Switch to Front left or Front right, or ask the host to turn on Virtual 5.1.";
    }

    /** Quiet tabular telemetry summary for the Speaker two-tier status block. */
    public static String peerTelemetryCaption(long[] t) {
        if (t == null || t.length < SurroundProtocol.TELEMETRY_SLOTS) return "";
        String clock = t[SurroundProtocol.T_CLOCK_LOCKED] != 0 ? "clock locked" : "clock syncing";
        return String.format(Locale.ROOT,
                "UDP %d · %d pkts · %d lost · %d ms buf · %s",
                SurroundProtocol.PORT_AUDIO,
                t[SurroundProtocol.T_PKTS],
                t[SurroundProtocol.T_LOST],
                t[SurroundProtocol.T_BUFFER_MS],
                clock);
    }

    /** Extracts any leading source error/status prefix from {@link SurroundService#hostStreamInfo()}. */
    public static String extractHostSourceError(String hostStreamInfo) {
        if (hostStreamInfo == null || hostStreamInfo.isEmpty()) return "";
        int marker = findHostInfoMarker(hostStreamInfo);
        if (marker <= 0) return "";
        return hostStreamInfo.substring(0, marker).trim();
    }

    /** Extracts the active/finished filename from {@link SurroundService#hostStreamInfo()}. */
    public static String extractHostTrackName(String hostStreamInfo) {
        if (hostStreamInfo == null || hostStreamInfo.isEmpty()) return "";
        int marker = findHostInfoMarker(hostStreamInfo);
        String tail = marker >= 0 ? hostStreamInfo.substring(marker) : hostStreamInfo;
        int nl = tail.indexOf('\n');
        String first = nl >= 0 ? tail.substring(0, nl) : tail;
        if (first.startsWith("Now streaming: ")) {
            String rest = first.substring("Now streaming: ".length());
            int sep = rest.lastIndexOf("  ");
            return (sep > 0 ? rest.substring(0, sep) : rest).trim();
        }
        if (first.startsWith("Finished: ")) {
            String rest = first.substring("Finished: ".length());
            int end = rest.lastIndexOf(". Choose more music.");
            return (end > 0 ? rest.substring(0, end) : rest).trim();
        }
        return "";
    }

    /** Extracts elapsed time ("mm:ss" / "h:mm:ss") from {@link SurroundService#hostStreamInfo()}. */
    public static String extractHostTrackElapsed(String hostStreamInfo) {
        if (hostStreamInfo == null || hostStreamInfo.isEmpty()) return "";
        int marker = findHostInfoMarker(hostStreamInfo);
        String tail = marker >= 0 ? hostStreamInfo.substring(marker) : hostStreamInfo;
        int nl = tail.indexOf('\n');
        String first = nl >= 0 ? tail.substring(0, nl) : tail;
        if (first.startsWith("Now streaming: ")) {
            String rest = first.substring("Now streaming: ".length());
            int sep = rest.lastIndexOf("  ");
            if (sep > 0 && sep + 2 < rest.length()) {
                return rest.substring(sep + 2).trim();
            }
        }
        return "";
    }

    /** Extracts the receiving/speakers summary lines (without delivery warning or source error). */
    public static String extractHostReceivingLine(String hostStreamInfo) {
        if (hostStreamInfo == null || hostStreamInfo.isEmpty()) return "";
        int marker = findHostInfoMarker(hostStreamInfo);
        String tail = marker >= 0 ? hostStreamInfo.substring(marker) : hostStreamInfo;
        String[] lines = tail.split("\n");
        StringBuilder out = new StringBuilder();
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i].trim();
            if (line.isEmpty() || line.startsWith("Problem: speakers hold roles")) continue;
            if (out.length() > 0) out.append('\n');
            out.append(line);
        }
        return out.toString();
    }

    private static int findHostInfoMarker(String s) {
        int best = -1;
        for (String prefix : new String[]{"Now streaming: ", "Finished: ", "Nothing playing."}) {
            int idx = s.indexOf(prefix);
            if (idx >= 0 && (best < 0 || idx < best)) best = idx;
        }
        return best;
    }

    /** Picks the best peer index to calibrate with (first holding a role, else first connected). */
    public static int firstCalibratablePeerIndex(int[] ids, int[] roles) {
        if (ids == null || roles == null) return -1;
        int n = Math.min(ids.length, roles.length);
        if (n <= 0) return -1;
        for (int i = 0; i < n; i++) {
            if (roles[i] != SurroundProtocol.ROLE_STANDBY) return i;
        }
        return 0;
    }
}
