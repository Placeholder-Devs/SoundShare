package com.example.soundshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Headless SharedPreferences settings contract retained for frozen services,
 * {@link LyricsHelper}, {@link MainActivity}, and Compose {@code SettingsRepository}
 * without Fragment or XML view dependencies.
 */
public class SettingsFragment {

    public static final String PREFS_NAME = "soundshare_settings";

    // Keys
    public static final String KEY_BUFFER_INDEX = "buffer_index";
    public static final String KEY_PERF_MODE = "perf_mode";
    public static final String KEY_AUDIO_GAIN = "audio_gain_db";
    public static final String KEY_CHANNEL_MODE = "channel_mode";
    public static final String KEY_AUTO_PAUSE_ON_HEADSET = "auto_pause_headset";

    public static final String KEY_TCP_NODELAY = "tcp_nodelay";
    public static final String KEY_SOCKET_MULTIPLIER = "socket_multiplier";
    public static final String KEY_CONN_TIMEOUT = "conn_timeout";
    public static final String KEY_CUSTOM_PORT = "custom_stream_port";
    public static final String KEY_AUTO_RECONNECT = "auto_reconnect";

    public static final String KEY_CLIENT_NAME = "client_name";
    public static final String KEY_ONLINE_LYRICS = "online_lyrics_enabled";
    public static final String KEY_KEEP_SCREEN_ON = "keep_screen_on";
    public static final String KEY_WAKELOCK_ENABLED = "wakelock_enabled";
    public static final String KEY_HAPTIC_FEEDBACK = "haptic_feedback";

    /** Default audio stream port (must match MainActivity/the C client: 5000). */
    public static final int DEFAULT_STREAM_PORT = 5000;

    // Buffer size options: 0=Auto, then powers of 2 and common sizes
    private static final int[] BUFFER_VALUES = {
            0, 32, 64, 128, 256, 512, 1024, 2048, 4096, 4800, 9600, 19200, 48000
    };

    public interface OnSettingsChangedListener {
        void onSettingChanged(String key);
    }

    private static volatile OnSettingsChangedListener globalSettingsListener;

    public static void setOnSettingsChangedListener(OnSettingsChangedListener listener) {
        globalSettingsListener = listener;
    }

    private static void notifyChange(String key) {
        OnSettingsChangedListener listener = globalSettingsListener;
        if (listener != null) {
            listener.onSettingChanged(key);
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    // ===== STATIC HELPERS for reading settings from MainActivity & Services =====

    public static int getBufferSize(Context ctx) {
        SharedPreferences p = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        int idx = p.getInt(KEY_BUFFER_INDEX, 0);
        if (idx < 0 || idx >= BUFFER_VALUES.length) return 0;
        return BUFFER_VALUES[idx];
    }

    public static int getPerfMode(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_PERF_MODE, 0);
    }

    public static int getAudioGainDb(Context ctx) {
        int idx = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_AUDIO_GAIN, 0);
        switch (idx) {
            case 1: return 3;
            case 2: return 6;
            case 3: return 9;
            default: return 0;
        }
    }

    public static float getAudioGainMultiplier(Context ctx) {
        int db = getAudioGainDb(ctx);
        if (db == 0) return 1.0f;
        return (float) Math.pow(10.0, db / 20.0);
    }

    public static int getChannelMode(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_CHANNEL_MODE, 0);
    }

    public static boolean isAutoPauseOnHeadset(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_PAUSE_ON_HEADSET, true);
    }

    public static boolean isTcpNoDelay(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_TCP_NODELAY, true);
    }

    public static int getSocketMultiplier(Context ctx) {
        return clamp(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_SOCKET_MULTIPLIER, 4), 1, 16);
    }

    public static int getConnTimeoutMs(Context ctx) {
        int secs = clamp(ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_CONN_TIMEOUT, 3), 1, 10);
        return secs * 1000;
    }

    public static int getCustomStreamPort(Context ctx) {
        int p = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getInt(KEY_CUSTOM_PORT, DEFAULT_STREAM_PORT);
        // Older builds accepted 5001-5007 (the app's own control ports); never use those.
        return NetUtils.isAllowedCustomPort(p) ? p : DEFAULT_STREAM_PORT;
    }

    public static boolean isAutoReconnect(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_RECONNECT, true);
    }

    public static String getClientName(Context ctx) {
        String name = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_CLIENT_NAME, "");
        if (name == null || name.trim().isEmpty()) {
            return Build.MANUFACTURER + " " + Build.MODEL;
        }
        return name.trim();
    }

    public static boolean isOnlineLyricsEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_ONLINE_LYRICS, false);
    }

    public static void setOnlineLyricsEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_ONLINE_LYRICS, enabled)
                .apply();
        notifyChange(KEY_ONLINE_LYRICS);
    }

    public static boolean isKeepScreenOn(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_KEEP_SCREEN_ON, false);
    }

    public static boolean isWakeLockEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_WAKELOCK_ENABLED, true);
    }

    public static boolean isHapticFeedback(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_HAPTIC_FEEDBACK, true);
    }

    /**
     * In-place DSP audio processor for 16-bit stereo PCM samples.
     * Applies channel routing (Mode 0: Stereo, Mode 1: Mono Downmix, Mode 2: Invert L/R)
     * and digital gain amplification with hard clipping prevention.
     */
    public static void applyDspProcessing(byte[] buffer, int offset, int length,
                                          float gainMultiplier, int channelMode) {
        AudioPipelineUtils.applyDsp(buffer, offset, length, gainMultiplier, channelMode, 2, 2);
    }
}
