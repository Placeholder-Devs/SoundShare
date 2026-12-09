package com.example.soundshare.binaural;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * JNI facade for SoundShare Spatial 7.1 / Atmos (`libsoundshare_jni.so`, `binaural/`).
 *
 * <p>Loading is guarded so JVM unit tests and `-Psurround.skipRust=true` builds see
 * {@link #isAvailable()} == {@code false} without throwing {@link UnsatisfiedLinkError}.
 * Handles are opaque {@code u64} registry IDs (>= 1). Negative returns are error codes matching
 * {@code SURROUND_SPEC §16.4}.
 */
public final class NativeBinauralEngine {
    public static final int BINAURAL_ABI_VERSION = 1;

    // ---- Error codes (mirroring SURROUND_SPEC §16.4) ----
    public static final int OK = 0;
    public static final int ERR_INVALID_ARG = -1;
    public static final int ERR_INVALID_HANDLE = -2;
    public static final int ERR_INVALID_STATE = -3;
    public static final int ERR_PANIC = -4;
    public static final int ERR_IO = -5;
    public static final int ERR_UNSUPPORTED = -14;
    public static final int ERR_NOT_AVAILABLE = -17;
    public static final int ERR_DECODE = -18;
    public static final int ERR_INTERNAL = -19;

    // ---- Callback event kinds ----
    public static final int EV_STATE = 1;
    public static final int EV_PACK_LOADED = 2;
    public static final int EV_SELF_CHECK = 3;
    public static final int EV_TRACK_INFO = 4;
    public static final int EV_ERROR = 5;

    // ---- Spatial modes & mappings ----
    public static final int MODE_BYPASS = 0;
    public static final int MODE_VIRTUAL_STEREO = 1;
    public static final int MODE_UPMIX_71 = 2;
    public static final int MODE_NATIVE_71 = 3;

    public static final int MAP_51_DUAL_SPREAD = 0;
    public static final int MAP_51_SIDE_ONLY = 1;
    public static final int MAP_51_BACK_ONLY = 2;

    public static final int HESUVI_ORDER_AUTO = 0;
    public static final int HESUVI_ORDER_IPSILATERAL_FIRST = 1;
    public static final int HESUVI_ORDER_LEFT_FIRST = 2;
    public static final int HESUVI_ORDER_SPLIT_7_7 = 3;

    public static final int ATMOS_DECODER_PHONE_DOLBY = 0;
    public static final int ATMOS_DECODER_OPEN_JOC = 1;

    public static final int ALL_SPEAKERS_MASK = 0xFF;

    private static final boolean AVAILABLE;

    static {
        boolean ok = false;
        try {
            System.loadLibrary("soundshare_jni");
            ok = nativeGetBinauralAbiVersion() == BINAURAL_ABI_VERSION;
        } catch (UnsatisfiedLinkError | SecurityException ignored) {
            ok = false;
        }
        AVAILABLE = ok;
    }

    private NativeBinauralEngine() {}

    /** Never throws; false when built with `-Psurround.skipRust=true` or on JVM unit tests. */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /** Callbacks invoked from the dedicated `binaural-cb` native daemon thread. */
    public interface Callback {
        void onBinauralEvent(int kind, long a, long b, @Nullable String text, @Nullable byte[] payload);

        void onTelemetry(@NonNull float[] scalars, @Nullable byte[] packedObjects);
    }

    // ---- Safe wrapper helpers (no-op / ERR_NOT_AVAILABLE when native library is absent) ----

    public static long create(@NonNull Callback cb) {
        return AVAILABLE ? nativeCreate(cb) : ERR_NOT_AVAILABLE;
    }

    public static void destroy(long handle) {
        if (AVAILABLE && handle > 0) {
            nativeDestroy(handle);
        }
    }

    public static int loadHrirPack(
            long handle,
            @NonNull String id,
            @NonNull String name,
            @NonNull byte[] wavBytes,
            int orderHint) {
        return AVAILABLE ? nativeLoadHrirPack(handle, id, name, wavBytes, orderHint) : ERR_NOT_AVAILABLE;
    }

    public static int setParams(
            long handle,
            int mode,
            int map51,
            boolean bypass,
            boolean muteBed,
            float headroomDb,
            float lfeGainDb,
            @NonNull float[] chGains8,
            int muteMask,
            int soloIdx,
            float bassBoostDb) {
        return AVAILABLE
                ? nativeSetParams(handle, mode, map51, bypass, muteBed, headroomDb, lfeGainDb, chGains8, muteMask, soloIdx, bassBoostDb)
                : ERR_NOT_AVAILABLE;
    }

    public static int setMuteBed(long handle, boolean muteBed) {
        return AVAILABLE ? nativeSetMuteBed(handle, muteBed) : ERR_NOT_AVAILABLE;
    }

    public static int setAtmosDecoderPreference(long handle, int pref) {
        return AVAILABLE ? nativeSetAtmosDecoderPreference(handle, pref) : ERR_NOT_AVAILABLE;
    }

    public static int openMediaFd(
            long handle,
            int detachedFd,
            @Nullable String displayName,
            @Nullable String extHint,
            int requestedTrackIndex) {
        return AVAILABLE
                ? nativeOpenMediaFd(handle, detachedFd, displayName, extHint, requestedTrackIndex)
                : ERR_NOT_AVAILABLE;
    }

    public static int clearMediaSource(long handle) {
        return AVAILABLE ? nativeClearMediaSource(handle) : ERR_NOT_AVAILABLE;
    }

    public static int setTestSource(
            long handle,
            int patternId,
            int trajectoryId,
            float speed,
            int toneIdx,
            float manualX,
            float manualY) {
        return AVAILABLE
                ? nativeSetTestSource(handle, patternId, trajectoryId, speed, toneIdx, manualX, manualY)
                : ERR_NOT_AVAILABLE;
    }

    public static int triggerPing(long handle, int speakerIdx) {
        return AVAILABLE ? nativeTriggerPing(handle, speakerIdx) : ERR_NOT_AVAILABLE;
    }

    public static int play(long handle) {
        return AVAILABLE ? nativePlay(handle) : ERR_NOT_AVAILABLE;
    }

    public static int pause(long handle) {
        return AVAILABLE ? nativePause(handle) : ERR_NOT_AVAILABLE;
    }

    public static int resume(long handle) {
        return AVAILABLE ? nativeResume(handle) : ERR_NOT_AVAILABLE;
    }

    public static int stop(long handle) {
        return AVAILABLE ? nativeStop(handle) : ERR_NOT_AVAILABLE;
    }

    public static int seekMs(long handle, long posMs) {
        return AVAILABLE ? nativeSeekMs(handle, posMs) : ERR_NOT_AVAILABLE;
    }

    public static int setLooping(long handle, boolean loop) {
        return AVAILABLE ? nativeSetLooping(handle, loop) : ERR_NOT_AVAILABLE;
    }

    // ---- Native JNI declarations (exact signatures implemented in rust/soundshare-jni/src/binaural/jni_binaural.rs) ----

    public static native int nativeGetBinauralAbiVersion();

    public static native long nativeCreate(@NonNull Callback cb);

    public static native void nativeDestroy(long handle);

    public static native int nativeLoadHrirPack(
            long handle,
            @NonNull String id,
            @NonNull String name,
            @NonNull byte[] wavBytes,
            int orderHint);

    public static native int nativeSetParams(
            long handle,
            int mode,
            int map51,
            boolean bypass,
            boolean muteBed,
            float headroomDb,
            float lfeGainDb,
            @NonNull float[] chGains8,
            int muteMask,
            int soloIdx,
            float bassBoostDb);

    public static native int nativeSetMuteBed(long handle, boolean muteBed);

    public static native int nativeSetAtmosDecoderPreference(long handle, int pref);

    public static native int nativeOpenMediaFd(
            long handle,
            int detachedFd,
            @Nullable String displayName,
            @Nullable String extHint,
            int requestedTrackIndex);

    public static native int nativeClearMediaSource(long handle);

    public static native int nativeSetTestSource(
            long handle,
            int patternId,
            int trajectoryId,
            float speed,
            int toneIdx,
            float manualX,
            float manualY);

    public static native int nativeTriggerPing(long handle, int speakerIdx);

    public static native int nativePlay(long handle);

    public static native int nativePause(long handle);

    public static native int nativeResume(long handle);

    public static native int nativeStop(long handle);

    public static native int nativeSeekMs(long handle, long posMs);

    public static native int nativeSetLooping(long handle, boolean loop);
}
