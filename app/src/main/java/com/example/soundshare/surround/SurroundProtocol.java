package com.example.soundshare.surround;

import java.util.Locale;

/**
 * Pure-Java surround constants and helpers (SPEC docs/SURROUND_SPEC.md §1.2, §4, §11.1, §12.1,
 * §16.4-§16.6). No Android or native dependencies: JVM unit tests use this class and never
 * trigger {@code System.loadLibrary} (SPEC §16.1).
 */
public final class SurroundProtocol {
    private SurroundProtocol() {}

    // ---- ports (SPEC §1.2) ----
    public static final int PORT_CTRL = 5010;
    public static final int PORT_AUDIO = 5011;
    public static final int PORT_CLOCK = 5012;
    public static final int PORT_DISCOVERY = 5013;

    // ---- error codes (SPEC §16.4) ----
    public static final int OK = 0;
    public static final int ERR_INVALID_ARG = -1;
    public static final int ERR_INVALID_HANDLE = -2;
    public static final int ERR_INVALID_STATE = -3;
    public static final int ERR_PANIC = -4;
    public static final int ERR_IO = -5;
    public static final int ERR_PORT_IN_USE = -6;
    public static final int ERR_TIMEOUT = -7;
    public static final int ERR_AUTH_FAILED = -8;
    public static final int ERR_PEER_CAP = -9;
    public static final int ERR_LOCKED_OUT = -10;
    public static final int ERR_VERSION_MISMATCH = -11;
    public static final int ERR_ROLE_TAKEN = -12;
    public static final int ERR_AUDIO_DEVICE = -13;
    public static final int ERR_UNSUPPORTED = -14;
    public static final int ERR_NO_NETWORK = -15;
    public static final int ERR_LEGACY_ACTIVE = -16;
    public static final int ERR_NOT_AVAILABLE = -17;
    public static final int ERR_DECODE = -18;
    public static final int ERR_INTERNAL = -19;

    // ---- states (SPEC §16.6) ----
    public static final int STATE_IDLE = 0;
    public static final int STATE_DISCOVERING = 1;
    public static final int STATE_CONNECTING = 2;
    public static final int STATE_AUTHENTICATING = 3;
    public static final int STATE_CONNECTED = 4;
    public static final int STATE_STREAMING = 5;
    public static final int STATE_CALIBRATING = 6;
    public static final int STATE_DISCONNECTED = 7;
    public static final int STATE_ERROR = 8;
    public static final int STATE_HOST_LISTENING = 20;
    public static final int STATE_HOST_STREAMING = 21;
    public static final int STATE_HOST_CALIBRATING = 22;

    // ---- telemetry slots (SPEC §16.5) ----
    public static final int TELEMETRY_SLOTS = 16;
    public static final int T_STATE = 0, T_ROLE = 1, T_RTT_US = 2, T_OFFSET_US = 3,
            T_OFFSET_SIGMA_US = 4, T_PLL_PPM_X100 = 5, T_BUFFER_MS = 6, T_PKTS = 7,
            T_FEC_RECOVERED = 8, T_LOST = 9, T_LATE = 10, T_AUTH_FAIL = 11,
            T_CLOCK_LOCKED = 12, T_PLL_LOCKED = 13, T_PEER_COUNT = 14, T_EPOCH = 15;

    // ---- host peer events (SPEC §16.3) ----
    public static final int PEER_JOINED = 1, PEER_LEFT = 2, PEER_AUTH_FAILED = 3,
            PEER_ROLE_CHANGED = 4;

    // ---- roles (SPEC §12.1; RL/RR are aliases of SL/SR) ----
    public static final int ROLE_STANDBY = 255;
    public static final int ROLE_ANY = 255;
    private static final String[] ROLE_NAMES = {"FL", "FR", "FC", "LFE", "SL (RL)", "SR (RR)"};

    // ---- modes (SESSION_CONFIG.mode, SPEC §7) and host flags (SPEC §16.2) ----
    public static final int MODE_PCM16 = 1, MODE_PCM24 = 2, MODE_FLAC16 = 3, MODE_FLAC24 = 4;
    public static final int HOST_FLAG_BASS_MGMT = 1;
    public static final int HOST_FLAG_UPMIX = 2;

    // ---- capabilities (CLIENT_HELLO caps, SPEC §5.3) ----
    public static final int CAP_PCM16 = 1, CAP_PCM24 = 2, CAP_FLAC16 = 4, CAP_FLAC24 = 8,
            CAP_MIC_CALIBRATOR = 16, CAP_AAUDIO_TIMESTAMP = 32;
    /** Every lossless codec plus AAudio timestamps. */
    public static final int PEER_CAPS = CAP_PCM16 | CAP_PCM24 | CAP_FLAC16 | CAP_FLAC24
            | CAP_AAUDIO_TIMESTAMP;

    /** Peer caps; MIC_CALIBRATOR only on a device with a microphone (SPEC §13 Trigger). */
    public static int peerCaps(boolean hasMicrophone) {
        return PEER_CAPS | (hasMicrophone ? CAP_MIC_CALIBRATOR : 0);
    }

    // ---- local offsets (SPEC §11.1) ----
    public static final int NUDGE_STEP_US = 1_000;
    public static final int NUDGE_MAX_US = 50_000;
    public static final int DEVICE_LATENCY_MAX_US = 200_000;

    /** onCalibrationResult status base for CAL_ABORT (status = base + abort reason). */
    public static final int CAL_STATUS_ABORT_BASE = 16;

    /** Exact UI text of the sustained capture clock-fault stop (SPEC §17.2, D18). */
    public static final String CLOCK_FAULT_MESSAGE =
            "The capture clock is out of range. Surround stopped. Tap Start to try again.";
    /** Exact UI text when the native library is absent (SPEC §16.1). */
    public static final String NOT_AVAILABLE_MESSAGE =
            "Surround engine is not included in this build";

    /** Discovery name prefixes native uses for hosts with another proto_ver (SPEC §4, §19). */
    static final String DISCOVERED_TOO_NEW = "!new:";
    static final String DISCOVERED_TOO_OLD = "!old:";

    /** Role display name, "Standby" for 255, "?" otherwise. */
    public static String roleName(int role) {
        if (role >= 0 && role < ROLE_NAMES.length) return ROLE_NAMES[role];
        if (role == ROLE_STANDBY) return "Standby";
        return "?";
    }

    /** Picker entries in wire order (index = role). */
    public static String[] roleNames() {
        return ROLE_NAMES.clone();
    }

    public static boolean isValidRoleRequest(int role) {
        return (role >= 0 && role <= 5) || role == ROLE_ANY;
    }

    /** Exactly six ASCII digits (leading zeros allowed). */
    public static boolean isValidCode6(String s) {
        if (s == null || s.length() != 6) return false;
        for (int i = 0; i < 6; i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /** Dotted-quad IPv4 literal. */
    public static boolean isValidIpv4(String ip) {
        return parseIpv4(ip) != null;
    }

    /** RFC 1918, 100.64/10 or 169.254/16 (the sources a surround host accepts, SPEC §3). */
    public static boolean isAllowedSurroundIp(String ip) {
        int[] o = parseIpv4(ip);
        if (o == null) return false;
        if (o[0] == 10) return true;
        if (o[0] == 172 && o[1] >= 16 && o[1] <= 31) return true;
        if (o[0] == 192 && o[1] == 168) return true;
        if (o[0] == 100 && o[1] >= 64 && o[1] <= 127) return true;
        return o[0] == 169 && o[1] == 254;
    }

    static int[] parseIpv4(String ip) {
        if (ip == null) return null;
        String[] parts = ip.trim().split("\\.", -1);
        if (parts.length != 4) return null;
        int[] o = new int[4];
        for (int i = 0; i < 4; i++) {
            String p = parts[i];
            if (p.isEmpty() || p.length() > 3) return null;
            int v = 0;
            for (int k = 0; k < p.length(); k++) {
                char ch = p.charAt(k);
                if (ch < '0' || ch > '9') return null;
                v = v * 10 + (ch - '0');
            }
            if (v > 255) return null;
            o[i] = v;
        }
        return o;
    }

    /** Clamps a nudge to ±50 ms. */
    public static int clampNudgeUs(long v) {
        return (int) Math.max(-NUDGE_MAX_US, Math.min(NUDGE_MAX_US, v));
    }

    /** One ±1 ms nudge step from {@code current} (direction sign only). */
    public static int nudgeStep(int current, int direction) {
        int d = Integer.signum(direction) * NUDGE_STEP_US;
        return clampNudgeUs((long) current + d);
    }

    /** D23 (SPEC §11.1): {@code role_offset + nudge ≤ +100 000 µs}. */
    public static final int POSITIVE_SHIFT_MAX_US = 100_000;
    /** Exact UI text when a nudge would exceed the D23 limit (SPEC §11.1, §16.10, §17.2). */
    public static final String OFFSET_LIMIT_MESSAGE =
            "Total delay for this speaker can't exceed 100 ms.";

    /** D23: true if {@code roleOffset + nudge} stays within +100 ms. */
    public static boolean offsetsFit(int roleOffsetUs, int nudgeUs) {
        return (long) roleOffsetUs + nudgeUs <= POSITIVE_SHIFT_MAX_US;
    }

    /**
     * D23 host-driven reduction, mirroring native: {@code nudge′ = min(nudge, 100 000 − role_offset)}
     * on ROLE_ASSIGN / CAL_RESULT (SPEC §16.10).
     */
    public static int reducedNudge(int nudgeUs, int roleOffsetUs) {
        long cap = (long) POSITIVE_SHIFT_MAX_US - roleOffsetUs;
        return (int) Math.min(nudgeUs, cap);
    }

    /** Clamps a device latency to 0..200 ms. */
    public static int clampDeviceLatencyUs(long v) {
        return (int) Math.max(0, Math.min(DEVICE_LATENCY_MAX_US, v));
    }

    public static int hostFlags(boolean bassMgmt, boolean upmix) {
        return (bassMgmt ? HOST_FLAG_BASS_MGMT : 0) | (upmix ? HOST_FLAG_UPMIX : 0);
    }

    public static String modeName(int mode) {
        switch (mode) {
            case MODE_PCM16: return "PCM 16-bit";
            case MODE_PCM24: return "PCM 24-bit";
            case MODE_FLAC16: return "FLAC 16-bit";
            case MODE_FLAC24: return "FLAC 24-bit";
            default: return "?";
        }
    }

    public static String stateName(int s) {
        switch (s) {
            case STATE_IDLE: return "Idle";
            case STATE_DISCOVERING: return "Scanning";
            case STATE_CONNECTING: return "Connecting";
            case STATE_AUTHENTICATING: return "Pairing";
            case STATE_CONNECTED: return "Connected (standby)";
            case STATE_STREAMING: return "Playing";
            case STATE_CALIBRATING: return "Calibrating";
            case STATE_DISCONNECTED: return "Disconnected";
            case STATE_ERROR: return "Error";
            case STATE_HOST_LISTENING: return "Hosting (waiting for a source)";
            case STATE_HOST_STREAMING: return "Hosting (streaming)";
            case STATE_HOST_CALIBRATING: return "Hosting (calibrating)";
            default: return "State " + s;
        }
    }

    /** User-facing text for an error code (never includes secrets). */
    public static String errorMessage(int code) {
        switch (code) {
            case OK: return "";
            case ERR_INVALID_ARG: return "Invalid input.";
            case ERR_INVALID_HANDLE:
            case ERR_INVALID_STATE: return "Not possible right now.";
            case ERR_PANIC: return "The surround engine hit an internal error. Stop and start again.";
            case ERR_IO: return "Network error.";
            case ERR_PORT_IN_USE: return portInUseMessage(0);
            case ERR_TIMEOUT: return "The host did not answer in time.";
            case ERR_AUTH_FAILED: return "Wrong pairing code. Check the code on the host and try again.";
            case ERR_PEER_CAP: return "The host is full or not accepting new speakers.";
            case ERR_LOCKED_OUT: return "Too many wrong codes. Wait a minute and try again.";
            case ERR_VERSION_MISMATCH: return "The host uses a different surround version.";
            case ERR_ROLE_TAKEN: return "That speaker role is already taken.";
            case ERR_AUDIO_DEVICE: return "Audio device error.";
            case ERR_UNSUPPORTED: return "Not supported (lossless FLAC/WAV/MKV only).";
            case ERR_NO_NETWORK: return "No Wi-Fi or hotspot network.";
            case ERR_LEGACY_ACTIVE:
                return "Another SoundShare mode is active. Stop it first (only one mode can run at a time)";
            case ERR_NOT_AVAILABLE: return NOT_AVAILABLE_MESSAGE;
            case ERR_DECODE: return "The file could not be decoded.";
            case ERR_INTERNAL: return "Internal error.";
            default: return "Error " + code + ".";
        }
    }

    /**
     * "Port &lt;n&gt; is in use by another app." (SPEC §1.2). Native reports only the error code,
     * so {@code port <= 0} names the surround range.
     */
    public static String portInUseMessage(int port) {
        String p = port > 0 ? Integer.toString(port) : PORT_CTRL + "–" + PORT_DISCOVERY;
        return "Port " + p + " is in use by another app.";
    }

    /** Host-mode message for {@code onStateChanged}; the clock-fault stop has its exact text. */
    public static String hostStateMessage(int state, int error) {
        if (state == STATE_HOST_LISTENING && error == ERR_AUDIO_DEVICE) return CLOCK_FAULT_MESSAGE;
        return error == OK ? stateName(state) : errorMessage(error);
    }

    /** Calibration result status text. */
    public static String calibrationStatus(int status) {
        if (status == 0) return "applied";
        if (status == 1) return "unchanged (slot failed)";
        if (status > CAL_STATUS_ABORT_BASE) {
            switch (status - CAL_STATUS_ABORT_BASE) {
                case 1: return "aborted: busy";
                case 2: return "aborted: timeout";
                case 3: return "aborted: microphone error";
                case 4: return "aborted by user";
                default: return "aborted";
            }
        }
        return "status " + status;
    }

    /** A discovery result (SPEC §4): replies are hints; connect to {@link #replyIp}. */
    public static final class DiscoveredHost {
        public final String replyIp;
        public final String advertisedIp;
        public final int sessionId;
        public final boolean pairing;
        public final String name;
        /** null when compatible, else "host too new" / "host too old". */
        public final String incompatibility;

        DiscoveredHost(String replyIp, String advertisedIp, int sessionId, boolean pairing,
                       String name, String incompatibility) {
            this.replyIp = replyIp;
            this.advertisedIp = advertisedIp;
            this.sessionId = sessionId;
            this.pairing = pairing;
            this.name = name;
            this.incompatibility = incompatibility;
        }

        public boolean isCompatible() {
            return incompatibility == null;
        }

        public String sessionHex() {
            return String.format(Locale.ROOT, "%08x", sessionId);
        }

        /** One line for the scan list. */
        public String label() {
            String n = name.isEmpty() ? "Host" : name;
            if (!isCompatible()) return n + " (" + replyIp + ", " + incompatibility + ")";
            return n + " (" + replyIp + (pairing ? ")" : ", not accepting new speakers)");
        }
    }

    /** Builds a {@link DiscoveredHost} from the {@code onDiscovered} callback arguments. */
    public static DiscoveredHost parseDiscovered(String replyIp, String advertisedIp, int sessionId,
                                                 boolean pairing, String rawName) {
        String name = rawName == null ? "" : rawName;
        String inc = null;
        if (name.startsWith(DISCOVERED_TOO_NEW)) {
            inc = "host too new";
            name = name.substring(DISCOVERED_TOO_NEW.length());
        } else if (name.startsWith(DISCOVERED_TOO_OLD)) {
            inc = "host too old";
            name = name.substring(DISCOVERED_TOO_OLD.length());
        }
        return new DiscoveredHost(replyIp == null ? "" : replyIp,
                advertisedIp == null ? "" : advertisedIp, sessionId, pairing && inc == null,
                name, inc);
    }

    /** Multi-line live telemetry (RTT, clock, PLL, FEC) for the UI. */
    public static String formatTelemetry(long[] t, boolean host) {
        if (t == null || t.length < TELEMETRY_SLOTS) return "";
        StringBuilder sb = new StringBuilder();
        if (host) {
            sb.append("Speakers: ").append(t[T_PEER_COUNT])
                    .append("   Epoch: ").append(t[T_EPOCH]).append('\n');
            sb.append(String.format(Locale.ROOT, "Worst RTT: %.1f ms\n", t[T_RTT_US] / 1000.0));
            sb.append("Packets: ").append(t[T_PKTS]).append("   FEC recovered: ")
                    .append(t[T_FEC_RECOVERED]).append('\n');
            sb.append("Lost: ").append(t[T_LOST]).append("   Late: ").append(t[T_LATE])
                    .append("   Auth failures: ").append(t[T_AUTH_FAIL]);
            return sb.toString();
        }
        sb.append("Role: ").append(roleName((int) t[T_ROLE]))
                .append("   Epoch: ").append(t[T_EPOCH]).append('\n');
        sb.append(String.format(Locale.ROOT, "RTT: %.1f ms   Clock: %s (±%.0f µs)\n",
                t[T_RTT_US] / 1000.0, t[T_CLOCK_LOCKED] != 0 ? "locked" : "syncing",
                (double) t[T_OFFSET_SIGMA_US]));
        sb.append(String.format(Locale.ROOT, "PLL: %+.2f ppm %s   Buffer: %d ms\n",
                t[T_PLL_PPM_X100] / 100.0, t[T_PLL_LOCKED] != 0 ? "(locked)" : "(tracking)",
                t[T_BUFFER_MS]));
        sb.append("Packets: ").append(t[T_PKTS]).append("   FEC recovered: ")
                .append(t[T_FEC_RECOVERED]).append('\n');
        sb.append("Lost: ").append(t[T_LOST]).append("   Late: ").append(t[T_LATE])
                .append("   Auth failures: ").append(t[T_AUTH_FAIL]);
        return sb.toString();
    }

    /** "+3 ms" style label for a µs offset. */
    public static String formatOffsetMs(int us) {
        return String.format(Locale.ROOT, "%+d ms", us / 1000);
    }
}
