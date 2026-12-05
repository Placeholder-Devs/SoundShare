package com.example.soundshare.ui.settings

import android.content.Context
import com.example.soundshare.SettingsFragment
import com.example.soundshare.ui.theme.SoundShareThemeMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsRepositoryTest {

    private lateinit var context: Context
    private lateinit var repo: SettingsRepository
    private val receivedKeys = mutableListOf<String>()
    private val globalKeys = mutableListOf<String>()

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences(SettingsFragment.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        receivedKeys.clear()
        globalKeys.clear()
        SettingsFragment.setOnSettingsChangedListener { key -> globalKeys.add(key) }
        repo = SettingsRepository(context) { key -> receivedKeys.add(key) }
    }

    @After
    fun tearDown() {
        repo.release()
        SettingsFragment.setOnSettingsChangedListener(null)
    }

    @Test
    fun allPreservedAndNewKeys_roundTripAndNotifyListeners() {
        repo.updateClientName("  Studio Pixel  ")
        repo.updateHandedness(true)
        repo.updateReachMode(false)
        repo.updateThemeMode(SoundShareThemeMode.LIGHT)
        repo.updateHapticFeedback(false)
        repo.updateKeepScreenOn(true)
        repo.updateOnlineLyricsEnabled(true)
        repo.updateBufferIndex(5) // 512
        repo.updateDefaultQualityPreset(4) // Maximum
        repo.updateAutoPauseHeadsetCompat(false)
        repo.updatePerfMode(2) // Power saving
        repo.updateAudioGain(3) // +9 dB
        repo.updateChannelMode(1) // Mono downmix
        repo.updateTcpNoDelay(false)
        repo.updateSocketMultiplier(8)
        repo.updateConnTimeoutSeconds(6)
        repo.updateCustomPortText("6200")
        repo.updateAutoReconnect(false)
        repo.updateWakeLockEnabled(false)

        val prefs = context.getSharedPreferences(SettingsFragment.PREFS_NAME, Context.MODE_PRIVATE)
        assertEquals("Studio Pixel", prefs.getString(SettingsFragment.KEY_CLIENT_NAME, ""))
        assertEquals("left", prefs.getString(SettingsRepository.KEY_UI_HANDEDNESS, ""))
        assertFalse(prefs.getBoolean(SettingsRepository.KEY_UI_REACH_MODE, true))
        assertEquals("light", prefs.getString(SettingsRepository.KEY_UI_THEME_MODE, ""))
        assertFalse(SettingsFragment.isHapticFeedback(context))
        assertTrue(SettingsFragment.isKeepScreenOn(context))
        assertTrue(SettingsFragment.isOnlineLyricsEnabled(context))
        assertEquals(512, SettingsFragment.getBufferSize(context))
        assertEquals(4, prefs.getInt(SettingsRepository.KEY_DEFAULT_QUALITY_PRESET, 2))
        assertFalse(SettingsFragment.isAutoPauseOnHeadset(context))
        assertEquals(2, SettingsFragment.getPerfMode(context))
        assertEquals(9, SettingsFragment.getAudioGainDb(context))
        assertEquals(1, SettingsFragment.getChannelMode(context))
        assertFalse(SettingsFragment.isTcpNoDelay(context))
        assertEquals(8, SettingsFragment.getSocketMultiplier(context))
        assertEquals(6000, SettingsFragment.getConnTimeoutMs(context))
        assertEquals(6200, SettingsFragment.getCustomStreamPort(context))
        assertFalse(SettingsFragment.isAutoReconnect(context))
        assertFalse(SettingsFragment.isWakeLockEnabled(context))

        assertTrue(receivedKeys.contains(SettingsFragment.KEY_CUSTOM_PORT))
        assertTrue(receivedKeys.contains(SettingsFragment.KEY_ONLINE_LYRICS))
        assertTrue(globalKeys.contains(SettingsFragment.KEY_CUSTOM_PORT))
        assertTrue(globalKeys.contains(SettingsFragment.KEY_ONLINE_LYRICS))
    }

    @Test
    fun customPortValidation_rejectsReservedAndOutOfRangeWithoutSaving() {
        repo.updateCustomPortText("6100")
        assertEquals(6100, SettingsFragment.getCustomStreamPort(context))
        assertNull(repo.snapshot.value.settings.customPortError)

        val reservedSamples = listOf("5001", "5007", "5010", "5015", "80", "70000")
        for (bad in reservedSamples) {
            repo.updateCustomPortText(bad)
            val err = repo.snapshot.value.settings.customPortError
            assertNotNull("Expected error for port $bad", err)
            assertTrue(err!!.contains("5001–5007"))
            assertTrue(err.contains("5010–5015"))
            // Saved port must stay 6100
            assertEquals(6100, SettingsFragment.getCustomStreamPort(context))
        }

        // Blank clears error without overwriting saved port
        repo.updateCustomPortText("")
        assertNull(repo.snapshot.value.settings.customPortError)
        assertEquals(6100, SettingsFragment.getCustomStreamPort(context))
    }

    @Test
    fun resetToDefaults_clearsAllKeysAndNotifiesReset() {
        repo.updateCustomPortText("6200")
        repo.updateCustomPortText("5012")
        repo.updateDefaultQualityPreset(6)
        repo.updateHandedness(true)

        repo.resetToDefaults()

        val snap = repo.snapshot.value
        assertEquals(5000, SettingsFragment.getCustomStreamPort(context))
        assertEquals("5000", snap.settings.customPortText)
        assertNull(snap.settings.customPortError)
        assertEquals(2, snap.defaultQualityPresetIndex)
        assertFalse(snap.settings.isLeftHanded)
        assertTrue(snap.settings.reachMode)
        assertEquals(SoundShareThemeMode.SYSTEM, snap.settings.themeMode)
        assertEquals("reset", receivedKeys.last())
        assertEquals("reset", globalKeys.last())
    }

    private fun SettingsRepository.updateAutoPauseHeadsetCompat(enabled: Boolean) {
        updateAutoPauseOnHeadset(enabled)
    }
}
