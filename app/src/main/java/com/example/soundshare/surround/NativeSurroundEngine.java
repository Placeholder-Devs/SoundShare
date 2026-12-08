package com.example.soundshare.surround;

/**
 * JNI facade for {@code libsoundshare_jni.so} (SPEC docs/SURROUND_SPEC.md §16, ABI version 1).
 *
 * <p>Handles are opaque registry IDs (never pointers); a negative {@code long} from a create
 * call is a §16.4 error code. Callbacks arrive on the single native thread {@code ss51-cb};
 * implementations must hand off to their own handler and return quickly.
 *
 * <p>When the library is missing (APK built without the Rust step) {@link #isAvailable()} is
 * false and no native method may be called.
 */
public final class NativeSurroundEngine {
    public static final int SURROUND_ABI_VERSION = 1;

    private static final boolean AVAILABLE;

    static {
        boolean ok;
        try {
            System.loadLibrary("soundshare_jni");
            ok = nativeGetAbiVersion() == SURROUND_ABI_VERSION;
        } catch (UnsatisfiedLinkError | SecurityException e) {
            ok = false;
        }
        AVAILABLE = ok;
    }

    private NativeSurroundEngine() {}

    /** True if the native library loaded and its ABI version matches. Never throws. */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /** SPEC §16.3. All methods are called from the {@code ss51-cb} thread. */
    public interface Callback {
        void onStateChanged(int state, int error);
        void onDiscovered(String replyIp, String advertisedIp, int sessionId, boolean pairing, String name);
        void onRoleChanged(int role, int roleOffsetUs);
        void onRoster(int[] peerIds, int[] roles, String[] names);
        /** Host only. Show it; never log it. */
        void onPairingCode(String code6);
        void onPeerEvent(int peerId, int event, int role, String name);
        void onCalibrationArm(int calId, long captureStartMonoNs, int durationMs, int[] roles, long[] chirpMonoNs);
        void onCalibrationResult(int calId, int roleOffsetUs, int status);
    }

    // ---- SPEC §16.2 (exact names and descriptors) ----
    static native int nativeGetAbiVersion();
    static native String nativeGetBuildInfo();
    static native long nativeCreatePeer(String deviceName, int caps, Callback cb);
    static native long nativeCreateHost(String hostName, int mode, int flags, Callback cb);
    static native void nativeDestroy(long h);
    static native int nativeStartDiscovery(long h, long netHandle, int timeoutMs);
    static native int nativeStopDiscovery(long h);
    static native int nativeConnect(long h, String hostIpv4, String code6, long netHandle);
    static native int nativeDisconnect(long h);
    static native int nativeRequestRole(long h, int role);
    static native int nativeSetOffsets(long h, int nudgeUs, int deviceLatencyUs);
    static native int nativeGetTelemetry(long h, long[] out16);
    static native int nativeRequestCalibration(long h);
    static native int nativeSubmitCalibrationCapture(long h, int calId, short[] pcm, long firstSampleMonoNs);
    static native int nativeHostStart(long h, long netHandle);
    static native int nativeHostStop(long h);
    /** {@code atmos}: render Atmos tracks with object rendering instead of their 5.1 core mix. */
    static native int nativeHostSetSourceFile(long h, int detachedFd, boolean atmos);
    /** Pauses (digital silence, same epoch) or resumes the current file. */
    static native int nativeHostSetPaused(long h, boolean paused);
    /** {@code out3} = [paused 0/1, position ms, duration ms (0 = unknown)]; no file → ERR_INVALID_STATE. */
    static native int nativeHostGetPlayback(long h, long[] out3);
    static native int nativeHostSubmitPcm(long h, java.nio.ByteBuffer direct, int frames, int channels, long captureMonoNs);
    static native int nativeHostRotateCode(long h);
    static native int nativeHostStartCalibration(long h, int calibratorPeerId);
    static native int nativeHostKick(long h, int peerId);

    /** Native build string, or null when unavailable. */
    public static String buildInfo() {
        if (!AVAILABLE) return null;
        try {
            return nativeGetBuildInfo();
        } catch (Throwable t) {
            return null;
        }
    }
}
