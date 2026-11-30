package com.example.soundshare.surround;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

/** JVM tests for {@link SurroundDeviceCache} with an in-memory store (no Android runtime). */
public class SurroundDeviceCacheTest {

    private static final class MapStore implements SurroundDeviceCache.Store {
        final Map<String, Integer> map = new HashMap<>();
        @Override public int getInt(String key, int def) {
            Integer v = map.get(key);
            return v == null ? def : v;
        }
        @Override public void putInt(String key, int value) { map.put(key, value); }
        @Override public void remove(String key) { map.remove(key); }
        @Override public boolean contains(String key) { return map.containsKey(key); }
    }

    private MapStore store;
    private SurroundDeviceCache cache;
    private static final String KEY = "google_pixel_8";

    @Before
    public void setUp() {
        store = new MapStore();
        cache = new SurroundDeviceCache(store);
    }

    @Test
    public void prefsFileIsSeparateFromLegacySettings() {
        assertEquals("soundshare_surround", SurroundDeviceCache.PREFS_NAME);
        assertFalse("soundshare_settings".equals(SurroundDeviceCache.PREFS_NAME));
    }

    @Test
    public void defaultsAreZero() {
        assertEquals(0, cache.getDeviceLatencyUs(KEY));
        assertEquals(0, cache.getNudgeUs(KEY));
        assertFalse(cache.hasDeviceLatency(KEY));
    }

    @Test
    public void deviceLatencyRoundTripAndClamp() {
        assertEquals(35_000, cache.setDeviceLatencyUs(KEY, 35_000));
        assertEquals(35_000, cache.getDeviceLatencyUs(KEY));
        assertTrue(cache.hasDeviceLatency(KEY));
        assertEquals(200_000, cache.setDeviceLatencyUs(KEY, 999_999));
        assertEquals(0, cache.setDeviceLatencyUs(KEY, -5));
        // A corrupted stored value is clamped on read.
        store.putInt(SurroundDeviceCache.KEY_LATENCY_PREFIX + KEY, 7_000_000);
        assertEquals(200_000, cache.getDeviceLatencyUs(KEY));
    }

    @Test
    public void nudgeStepsOfOneMillisecondWithinFiftyMs() {
        assertEquals(1_000, cache.nudge(KEY, +1));
        assertEquals(2_000, cache.nudge(KEY, +5)); // direction sign only
        assertEquals(1_000, cache.nudge(KEY, -1));
        for (int i = 0; i < 100; i++) cache.nudge(KEY, +1);
        assertEquals(50_000, cache.getNudgeUs(KEY));
        for (int i = 0; i < 200; i++) cache.nudge(KEY, -1);
        assertEquals(-50_000, cache.getNudgeUs(KEY));
        assertEquals(-50_000, cache.nudge(KEY, -1));
        assertEquals(-50_000, cache.nudge(KEY, 0));
    }

    @Test
    public void valuesArePerDevice() {
        cache.setDeviceLatencyUs("a_b", 10_000);
        cache.setDeviceLatencyUs("c_d", 20_000);
        assertEquals(10_000, cache.getDeviceLatencyUs("a_b"));
        assertEquals(20_000, cache.getDeviceLatencyUs("c_d"));
        cache.reset("a_b");
        assertEquals(0, cache.getDeviceLatencyUs("a_b"));
        assertEquals(20_000, cache.getDeviceLatencyUs("c_d"));
    }

    @Test
    public void deviceKeyNormalization() {
        assertEquals("google_pixel_8", SurroundDeviceCache.deviceKey("Google", "Pixel 8"));
        assertEquals("samsung_sm-s918b", SurroundDeviceCache.deviceKey(" samsung ", "SM-S918B"));
        assertEquals("unknown", SurroundDeviceCache.deviceKey(null, null));
        assertEquals("unknown", SurroundDeviceCache.deviceKey("", ""));
        assertEquals("x_a_b_c", SurroundDeviceCache.deviceKey("x", "a/b=c"));
        StringBuilder longModel = new StringBuilder();
        for (int i = 0; i < 100; i++) longModel.append('m');
        assertEquals(64, SurroundDeviceCache.deviceKey("v", longModel.toString()).length());
    }

    @Test(expected = IllegalArgumentException.class)
    public void nullStoreRejected() {
        new SurroundDeviceCache(null);
    }

    @Test
    public void hostDrivenOffsetReducesThePersistedNudge() {
        cache.setNudgeUs(KEY, 8_000);
        assertEquals(8_000, cache.reduceNudgeFor(KEY, 90_000));
        assertEquals(8_000, cache.getNudgeUs(KEY));
        assertEquals(3_000, cache.reduceNudgeFor(KEY, 97_000));
        assertEquals(3_000, cache.getNudgeUs(KEY));
        // A lower role offset later never raises the nudge back.
        assertEquals(3_000, cache.reduceNudgeFor(KEY, 0));
        cache.setNudgeUs(KEY, -4_000);
        assertEquals(-4_000, cache.reduceNudgeFor(KEY, 100_000));
    }

    @Test
    public void extremeStoredOrRequestedValuesStayInRange() {
        assertEquals(-50_000, cache.setNudgeUs(KEY, Integer.MIN_VALUE));
        assertEquals(50_000, cache.setNudgeUs(KEY, Integer.MAX_VALUE));
        assertEquals(0, cache.setDeviceLatencyUs(KEY, Integer.MIN_VALUE));
        store.putInt(SurroundDeviceCache.KEY_NUDGE_PREFIX + KEY, Integer.MIN_VALUE);
        assertEquals(-50_000, cache.getNudgeUs(KEY));
        // Host-driven reduction with an absurd role offset never wraps.
        cache.setNudgeUs(KEY, 10_000);
        assertEquals(-50_000, cache.reduceNudgeFor(KEY, Integer.MAX_VALUE));
        assertEquals(-50_000, cache.reduceNudgeFor(KEY, Integer.MIN_VALUE));
    }

    @Test
    public void preferredRoleDefaultsToAnyAndIsValidated() {
        assertEquals(255, cache.getPreferredRole());
        cache.setPreferredRole(3);
        assertEquals(3, cache.getPreferredRole());
        cache.setPreferredRole(9);
        assertEquals(255, cache.getPreferredRole());
        store.putInt(SurroundDeviceCache.KEY_PREFERRED_ROLE, -7);
        assertEquals(255, cache.getPreferredRole());
    }
}
