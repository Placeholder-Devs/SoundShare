package com.example.soundshare.surround;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Locale;

/**
 * Per-device static latency cache (SPEC §11.1): the device's acoustic lag after the AAudio
 * presentation timestamp ({@code device_latency_us}, 0..200 000) and the user's ±1 ms nudge
 * ({@code nudge_us}, ±50 000), keyed by a normalized device model.
 *
 * <p>Stored in its own SharedPreferences file {@value #PREFS_NAME} (SPEC §1.2: never
 * {@code soundshare_settings}). Secrets (pairing codes, keys) are never stored here.
 * The {@link Store} indirection keeps this class JVM-unit-testable.
 */
public final class SurroundDeviceCache {
    public static final String PREFS_NAME = "soundshare_surround";
    static final String KEY_LATENCY_PREFIX = "device_latency_us.";
    static final String KEY_NUDGE_PREFIX = "nudge_us.";
    private static final int MAX_KEY_LEN = 64;

    /** Minimal key-value store (SharedPreferences in the app, a map in tests). */
    public interface Store {
        int getInt(String key, int def);
        void putInt(String key, int value);
        void remove(String key);
        boolean contains(String key);
    }

    private final Store store;

    public SurroundDeviceCache(Store store) {
        if (store == null) throw new IllegalArgumentException("store");
        this.store = store;
    }

    /** Cache backed by the {@value #PREFS_NAME} SharedPreferences file. */
    public static SurroundDeviceCache forContext(Context c) {
        final SharedPreferences p = c.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        return new SurroundDeviceCache(new Store() {
            @Override public int getInt(String key, int def) {
                try {
                    return p.getInt(key, def);
                } catch (ClassCastException e) {
                    return def;
                }
            }
            @Override public void putInt(String key, int value) { p.edit().putInt(key, value).apply(); }
            @Override public void remove(String key) { p.edit().remove(key).apply(); }
            @Override public boolean contains(String key) { return p.contains(key); }
        });
    }

    /**
     * Normalized device key from {@code Build.MANUFACTURER} and {@code Build.MODEL}: lowercase,
     * every character outside [a-z0-9._-] becomes '_', at most 64 characters, "unknown" if empty.
     */
    public static String deviceKey(String manufacturer, String model) {
        String raw = ((manufacturer == null ? "" : manufacturer.trim()) + "_"
                + (model == null ? "" : model.trim())).toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && sb.length() < MAX_KEY_LEN; i++) {
            char ch = raw.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9')
                    || ch == '.' || ch == '_' || ch == '-';
            sb.append(ok ? ch : '_');
        }
        String s = sb.toString();
        boolean allUnderscore = true;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) != '_') {
                allUnderscore = false;
                break;
            }
        }
        return allUnderscore ? "unknown" : s;
    }

    /** Stored device latency (µs), clamped to 0..200 000; 0 when unknown. */
    public int getDeviceLatencyUs(String deviceKey) {
        return SurroundProtocol.clampDeviceLatencyUs(store.getInt(KEY_LATENCY_PREFIX + deviceKey, 0));
    }

    /** Stores the clamped latency and returns the stored value. */
    public int setDeviceLatencyUs(String deviceKey, long latencyUs) {
        int v = SurroundProtocol.clampDeviceLatencyUs(latencyUs);
        store.putInt(KEY_LATENCY_PREFIX + deviceKey, v);
        return v;
    }

    public boolean hasDeviceLatency(String deviceKey) {
        return store.contains(KEY_LATENCY_PREFIX + deviceKey);
    }

    /** Stored nudge (µs), clamped to ±50 000; 0 when unset. */
    public int getNudgeUs(String deviceKey) {
        return SurroundProtocol.clampNudgeUs(store.getInt(KEY_NUDGE_PREFIX + deviceKey, 0));
    }

    /** Stores the clamped nudge and returns the stored value. */
    public int setNudgeUs(String deviceKey, long nudgeUs) {
        int v = SurroundProtocol.clampNudgeUs(nudgeUs);
        store.putInt(KEY_NUDGE_PREFIX + deviceKey, v);
        return v;
    }

    /** Applies one ±1 ms step (SPEC §11.1) and returns the new stored nudge. */
    public int nudge(String deviceKey, int direction) {
        return setNudgeUs(deviceKey, SurroundProtocol.nudgeStep(getNudgeUs(deviceKey), direction));
    }

    /**
     * D23 (SPEC §16.10): after a host-driven role offset change, persists
     * {@code nudge′ = min(nudge, 100 000 − role_offset)}. Returns the stored nudge.
     */
    public int reduceNudgeFor(String deviceKey, int roleOffsetUs) {
        int cur = getNudgeUs(deviceKey);
        int reduced = SurroundProtocol.reducedNudge(cur, roleOffsetUs);
        return reduced == cur ? cur : setNudgeUs(deviceKey, reduced);
    }

    static final String KEY_PREFERRED_ROLE = "preferred_role";

    /** The role this speaker requests automatically after connecting (255 = any free). */
    public int getPreferredRole() {
        int r = store.getInt(KEY_PREFERRED_ROLE, SurroundProtocol.ROLE_ANY);
        return SurroundProtocol.isValidRoleRequest(r) ? r : SurroundProtocol.ROLE_ANY;
    }

    public void setPreferredRole(int role) {
        store.putInt(KEY_PREFERRED_ROLE,
                SurroundProtocol.isValidRoleRequest(role) ? role : SurroundProtocol.ROLE_ANY);
    }

    /** Forgets both values for this device. */
    public void reset(String deviceKey) {
        store.remove(KEY_LATENCY_PREFIX + deviceKey);
        store.remove(KEY_NUDGE_PREFIX + deviceKey);
    }
}
