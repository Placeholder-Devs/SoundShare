package com.example.soundshare.ui.home

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.soundshare.ui.shell.QrCodeScannerHelper
import com.example.soundshare.ui.shell.ShellBridge
import com.example.soundshare.ui.shell.ShellViewModel
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.theme.SoundShareThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShellViewModelTest {

    private lateinit var prefs: SharedPreferences
    private lateinit var bridge: FakeShellBridge

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences(ShellViewModel.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        bridge = FakeShellBridge()
    }

    @Test
    fun firstLaunchShowsHandednessPrompt_andPersistsChoices() {
        val vm = ShellViewModel(prefs, bridge)
        assertTrue(vm.uiState.value.showHandednessPrompt)
        assertFalse(vm.ergonomics.value.isLeftHanded)

        vm.chooseHandedness(isLeftHanded = true)
        assertFalse(vm.uiState.value.showHandednessPrompt)
        assertTrue(vm.ergonomics.value.isLeftHanded)
        assertEquals(
            ShellViewModel.HANDEDNESS_LEFT,
            prefs.getString(ShellViewModel.KEY_UI_HANDEDNESS, null),
        )
        assertTrue(prefs.getBoolean(ShellViewModel.KEY_UI_HANDEDNESS_PROMPTED, false))
    }

    @Test
    fun skipHandednessPrompt_marksPromptedAndKeepsRightDefault() {
        val vm = ShellViewModel(prefs, bridge)
        vm.skipHandednessPrompt()
        assertFalse(vm.uiState.value.showHandednessPrompt)
        assertFalse(vm.ergonomics.value.isLeftHanded)
        assertTrue(prefs.getBoolean(ShellViewModel.KEY_UI_HANDEDNESS_PROMPTED, false))
    }

    @Test
    fun sharedPreferencesUpdates_propagateThemeAndErgonomics() {
        val vm = ShellViewModel(prefs, bridge)
        prefs.edit()
            .putString(ShellViewModel.KEY_UI_THEME_MODE, ShellViewModel.THEME_DARK)
            .putBoolean(ShellViewModel.KEY_UI_REACH_MODE, false)
            .putString(ShellViewModel.KEY_UI_HANDEDNESS, ShellViewModel.HANDEDNESS_LEFT)
            .commit()

        assertEquals(SoundShareThemeMode.DARK, vm.themeMode.value)
        assertFalse(vm.ergonomics.value.reachMode)
        assertTrue(vm.ergonomics.value.isLeftHanded)
    }

    @Test
    fun systemBackFromActiveSession_returnsHomeKeepingSessionAlive() {
        val vm = ShellViewModel(prefs, bridge)
        vm.requestHostParty()
        assertEquals(AppDestination.PARTY, vm.activeDestination.value)

        bridge.activeSession.value = SessionBarModel(
            mode = ActiveMode.PARTY,
            title = "Party",
            statusLine = "Hosting",
            ledStatus = LedStatus.LIVE,
            connectedCount = 1,
        )
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(vm.onSystemBack())
        assertEquals(AppDestination.HOME, vm.activeDestination.value)
        assertNotNull(vm.uiState.value.activeSession)
        assertFalse(vm.onSystemBack())
    }

    @Test
    fun handleJoinUri_routesPartyAndSurroundDeepLinks() {
        val vm = ShellViewModel(prefs, bridge)
        val ok = vm.handleJoinUri(
            "soundshare://join?v=1&m=surround&h=192.168.1.42&c=739204&n=Studio",
        )
        assertTrue(ok)
        assertEquals(AppDestination.SURROUND, vm.activeDestination.value)
        assertEquals("192.168.1.42:739204", bridge.lastSurroundJoin)

        assertFalse(vm.handleJoinUri("https://example.com"))
    }

    @Test
    fun conflictDialog_promptsAndStopsActiveBeforeStartingNewMode() {
        val vm = ShellViewModel(prefs, bridge)
        bridge.activeSession.value = SessionBarModel(
            mode = ActiveMode.PARTY,
            title = "Party",
            statusLine = "Hosting",
            ledStatus = LedStatus.LIVE,
            connectedCount = 1,
        )
        shadowOf(Looper.getMainLooper()).idle()

        vm.requestHostSurround()
        val conflict = vm.uiState.value.conflictDialog
        assertNotNull(conflict)
        assertEquals(ActiveMode.PARTY, conflict!!.activeMode)
        assertEquals(ActiveMode.SURROUND, conflict.requestedMode)
        assertEquals(AppDestination.HOME, vm.activeDestination.value)

        vm.confirmModeConflict()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(bridge.stoppedCalled)
        assertNull(vm.uiState.value.conflictDialog)
        assertEquals(AppDestination.SURROUND, vm.activeDestination.value)
        assertTrue(bridge.surroundHostStarted)
    }

    @Test
    fun nearbyHostClick_routesDirectToReceiveAndPartyToEnterCode() {
        val vm = ShellViewModel(prefs, bridge)

        vm.onNearbyHostClicked(
            NearbyHostItem(
                mode = ActiveMode.PARTY,
                name = "Party Host",
                ip = "192.168.1.10",
                isEncrypted = true,
            ),
        )
        assertEquals(ActiveMode.PARTY, vm.enterCodePrefill.value?.mode)
        assertEquals("192.168.1.10", vm.enterCodePrefill.value?.hostIp)
        vm.dismissEnterCodeSheet()

        vm.onNearbyHostClicked(
            NearbyHostItem(
                mode = ActiveMode.DIRECT_SEND,
                name = "Stream Host",
                ip = "192.168.1.55",
                isEncrypted = false,
            ),
        )
        assertEquals(AppDestination.DIRECT_RECEIVE, vm.activeDestination.value)
        assertEquals("192.168.1.55", bridge.lastDirectReceiveIp)
    }

    @Test
    fun filterNearbyHosts_excludesOwnIpsNonRoutableAndDeduplicates() {
        val vm = ShellViewModel(prefs, bridge)
        val filtered = vm.filterNearbyHosts(
            hosts = listOf(
                NearbyHostItem(ActiveMode.PARTY, "Party", "192.168.1.42", isEncrypted = true),
                NearbyHostItem(ActiveMode.PARTY, "Party", "192.168.1.50", isEncrypted = true),
                NearbyHostItem(ActiveMode.PARTY, "Living Room", "192.168.1.50", isEncrypted = true),
                NearbyHostItem(ActiveMode.PARTY, "Party", "192.0.0.4", isEncrypted = true),
                NearbyHostItem(ActiveMode.SURROUND, "Loopback", "127.0.0.1", isEncrypted = true),
                NearbyHostItem(ActiveMode.DIRECT_SEND, "LinkLocal", "169.254.1.9", isEncrypted = false),
                NearbyHostItem(ActiveMode.DIRECT_SEND, "Zero", "0.0.0.0", isEncrypted = false),
            ),
            ownIps = setOf("192.168.1.42"),
        )
        assertEquals(1, filtered.size)
        assertEquals("192.168.1.50", filtered.first().ip)
        assertEquals("Living Room", filtered.first().name)
    }

    @Test
    fun qrCodeScannerHelper_reportsUnavailableWithoutPlayServices() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertFalse(QrCodeScannerHelper.isBasicEnvironmentSupported(context))
        var callbackValue: Boolean? = null
        QrCodeScannerHelper.checkAvailability(context) { available ->
            callbackValue = available
        }
        assertEquals(false, callbackValue)
    }

    private class FakeShellBridge : ShellBridge {
        override val activeSession = MutableStateFlow<SessionBarModel?>(null)
        var surroundHostStarted = false
        var lastSurroundJoin: String? = null
        var lastDirectReceiveIp: String? = null
        var stoppedCalled = false

        override suspend fun scanNearbyHosts(): List<NearbyHostItem> = emptyList()
        override fun startPartyHost() {}
        override fun joinParty(hostIp: String, code6: String) {}
        override fun startSurroundHost() {
            surroundHostStarted = true
        }
        override fun joinSurround(hostIp: String, code6: String) {
            lastSurroundJoin = "$hostIp:$code6"
        }
        override fun startDirectSend() {}
        override fun joinDirectReceive(hostIp: String) {
            lastDirectReceiveIp = hostIp
        }
        override fun openDirectDuplex(hostIp: String?) {}
        override suspend fun stopActiveSession(): Boolean {
            stoppedCalled = true
            activeSession.value = null
            return true
        }
        override fun stopActiveSessionAsync() {
            activeSession.value = null
        }
    }
}
