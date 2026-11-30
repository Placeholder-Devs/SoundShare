package com.example.soundshare.surround;

import java.util.Locale;

/**
 * Pure-Java Phase 3 calibration helpers (SPEC §13): microphone source selection, the single
 * pre-sized capture buffer, the first-sample timestamp and result texts. No Android or native
 * dependencies, so the JVM unit tests cover them.
 */
public final class SurroundCalibration {
    private SurroundCalibration() {}

    /** {@code MediaRecorder.AudioSource.VOICE_RECOGNITION}. */
    public static final int SOURCE_VOICE_RECOGNITION = 6;
    /** {@code MediaRecorder.AudioSource.UNPROCESSED} (API 24+). */
    public static final int SOURCE_UNPROCESSED = 9;

    public static final int SAMPLE_RATE = 48_000;
    /** Hard cap of one capture (SPEC §13, §14): 5 s. */
    public static final int MAX_SAMPLES = 240_000;
    /** The mic opens at least this long before capture_start (SPEC §13). */
    public static final long PRE_ROLL_NS = 500_000_000L;
    /** It reads until capture_start + capture_ms + this. */
    public static final long TAIL_NS = 100_000_000L;

    /**
     * {@code UNPROCESSED} when {@code AudioManager.getProperty(PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)}
     * is "true", otherwise {@code VOICE_RECOGNITION}.
     */
    public static int chooseAudioSource(String unprocessedSupportedProperty) {
        return "true".equalsIgnoreCase(unprocessedSupportedProperty == null ? null
                : unprocessedSupportedProperty.trim())
                ? SOURCE_UNPROCESSED : SOURCE_VOICE_RECOGNITION;
    }

    /** When to start the one AudioRecord and how many samples its one buffer holds. */
    public static final class Plan {
        /** CLOCK_MONOTONIC ns at which recording should start. */
        public final long startAtNs;
        /** Exact sample count of the single pre-allocated buffer (≤ 240 000). */
        public final int samples;

        Plan(long startAtNs, int samples) {
            this.startAtNs = startAtNs;
            this.samples = samples;
        }
    }

    /**
     * Plans the capture of {@code [captureStart − 500 ms, captureStart + duration + 100 ms)}.
     * A late CAL_ARM shortens the pre-roll (recording starts now); a plan is impossible (null)
     * when capture_start has already passed or the duration is out of range (1000..3500 ms).
     * The buffer never exceeds {@link #MAX_SAMPLES}.
     */
    public static Plan plan(long nowNs, long captureStartNs, int durationMs) {
        if (durationMs < 1000 || durationMs > 3500) return null;
        if (nowNs >= captureStartNs) return null;
        long endNs = captureStartNs + durationMs * 1_000_000L + TAIL_NS;
        long startAt = Math.max(nowNs, captureStartNs - PRE_ROLL_NS);
        long samples = samplesFor(endNs - startAt);
        if (samples > MAX_SAMPLES) {
            samples = MAX_SAMPLES;
            startAt = endNs - (long) MAX_SAMPLES * 1_000_000_000L / SAMPLE_RATE;
        }
        return new Plan(startAt, (int) samples);
    }

    /** ceil(ns · 48 000 / 10⁹). */
    static long samplesFor(long ns) {
        if (ns <= 0) return 0;
        return (ns * SAMPLE_RATE + 999_999_999L) / 1_000_000_000L;
    }

    /**
     * CLOCK_MONOTONIC time of {@code pcm[0]} from {@code AudioRecord.getTimestamp(ts,
     * TIMEBASE_MONOTONIC)} (SPEC §13): {@code ts.nanoTime − (ts.framePosition −
     * framesReadBeforePcm0)·10⁹/48 000}. Returns 0 (capture failed) for a non-positive result.
     */
    public static long firstSampleNs(long tsNanoTime, long tsFramePosition, long framesReadBeforePcm0) {
        long frames = tsFramePosition - framesReadBeforePcm0;
        long v = tsNanoTime - Math.round(frames * (1_000_000_000.0 / SAMPLE_RATE));
        return v > 0 ? v : 0;
    }

    /** True if a capture of {@code samples} starting at {@code firstNs} covers the window. */
    public static boolean covers(long firstNs, int samples, long captureStartNs, int durationMs) {
        if (firstNs <= 0 || firstNs > captureStartNs) return false;
        long end = firstNs + (long) samples * 1_000_000_000L / SAMPLE_RATE;
        return end >= captureStartNs + durationMs * 1_000_000L;
    }

    /** One line per slot for the host's result list. */
    public static String slotResult(int role, int roleOffsetUs, int status) {
        String r = SurroundProtocol.roleName(role);
        if (status == 0) {
            return r + ": " + String.format(Locale.ROOT, "%+.2f ms", roleOffsetUs / 1000.0) + " applied";
        }
        if (status == 1) return r + ": not detected, unchanged";
        return r + ": " + SurroundProtocol.calibrationStatus(status);
    }

    /** Progress text for the calibrating phone. */
    public static String progress(long nowNs, long captureStartNs, int durationMs) {
        if (nowNs < captureStartNs) {
            long ms = (captureStartNs - nowNs) / 1_000_000L;
            return String.format(Locale.ROOT, "Calibration: keep quiet, measuring in %.1f s", ms / 1000.0);
        }
        if (nowNs < captureStartNs + durationMs * 1_000_000L + TAIL_NS) {
            return "Calibration: listening to each speaker…";
        }
        return "Calibration: analysing…";
    }
}
