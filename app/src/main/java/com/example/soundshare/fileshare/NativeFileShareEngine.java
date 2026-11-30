package com.example.soundshare.fileshare;

/**
 * JNI entry points of the File Share sync engine (FILESHARE_SYNC_SPEC §2.5) in
 * {@code libsoundshare_jni.so}. Stereo party playback: every phone plays the whole track on one
 * shared timeline, kept in sync by the Rust engine (Kalman clock, drift PLL, AAudio timestamps).
 *
 * <p>Handles are opaque; every method is safe to call from any thread. Events arrive on one
 * native thread ({@code fs-cb}) through {@link Callback#onFsEvent}.
 */
public final class NativeFileShareEngine {
    public static final int FS_ABI_VERSION = 1;

    // Event kinds (rust/soundshare-jni/src/fileshare/engine.rs, module ev).
    public static final int EV_STATE = 1;
    public static final int EV_CODE = 2;
    public static final int EV_QUEUE = 3;
    public static final int EV_TIMELINE = 4;
    public static final int EV_PEERS = 5;
    public static final int EV_PROGRESS = 6;
    public static final int EV_MESSAGE = 7;

    // Session states (EV_STATE a).
    public static final int ST_IDLE = 0;
    public static final int ST_HOSTING = 1;
    public static final int ST_CONNECTING = 2;
    public static final int ST_AUTHENTICATING = 3;
    public static final int ST_CONNECTED = 4;
    public static final int ST_DISCONNECTED = 5;

    // Play states (EV_TIMELINE a).
    public static final int PLAY_STOPPED = 0;
    public static final int PLAY_PLAYING = 1;
    public static final int PLAY_PAUSED = 2;

    // nativeFsRequest actions.
    public static final int ACT_PLAY = 1;
    public static final int ACT_PAUSE = 2;
    public static final int ACT_SEEK = 3;
    public static final int ACT_TRACK = 4;
    public static final int ACT_NEXT = 5;
    public static final int ACT_PREV = 6;
    public static final int ACT_TOGGLE = 7;
    public static final int ACT_STOP = 8;

    private static final boolean LOADED;

    static {
        boolean ok;
        try {
            System.loadLibrary("soundshare_jni");
            ok = true;
        } catch (Throwable t) {
            ok = false;
        }
        LOADED = ok;
    }

    private NativeFileShareEngine() {}

    /** True when the native library loaded and speaks this ABI. */
    public static boolean isAvailable() {
        if (!LOADED) return false;
        try {
            return nativeFsAbiVersion() == FS_ABI_VERSION;
        } catch (Throwable t) {
            return false;
        }
    }

    public interface Callback {
        /** {@code kind} = EV_*; the meaning of a, b, s and data depends on it. */
        void onFsEvent(int kind, int a, long b, String s, byte[] data);
    }

    public static native int nativeFsAbiVersion();

    /** Returns a handle (> 0) or a negative error code. */
    public static native long nativeFsCreate(boolean host, String deviceName, String cacheDir,
                                             Callback cb);

    public static native void nativeFsDestroy(long h);

    public static native int nativeFsHostStart(long h, long netHandle);

    public static native int nativeFsConnect(long h, String hostIp, String code6, long netHandle);

    /** Takes ownership of {@code detachedFd}. Returns the new track id (32 hex) or null. */
    public static native String nativeFsAddTrack(long h, int detachedFd, String name,
                                                 String artist, String album, String mime,
                                                 int durationMs, String formatDesc);

    public static native int nativeFsRequest(long h, int action, String trackId, long posMs);

    public static native int nativeFsRemove(long h, String trackId);

    public static native int nativeFsMove(long h, String trackId, int toIndex);

    /** 0 = stereo, 1 = left speaker only, 2 = right speaker only. */
    public static native int nativeFsSetChannelMode(long h, int mode);

    public static native int nativeFsSetFreeBytes(long h, long freeBytes);

    /** Audible position of the current track in ms, or -1. */
    public static native long nativeFsGetPositionMs(long h);

    /**
     * {@code out[12]}: state, play state, position ms, devices, clock locked, rtt µs, clock σ µs,
     * PLL ppm×100, underrun frames, PLL locked, queue length, current index.
     */
    public static native int nativeFsGetStatus(long h, long[] out);
}
