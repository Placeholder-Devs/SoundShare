package com.example.soundshare.ui.surround

import android.net.Uri
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundService
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.state.SurroundCodecMode
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundUiState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SurroundViewModelTest {

    @Test
    fun unavailableEngine_emitsUnavailableState() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(available = false),
        )
        val vm = SurroundViewModel(bridge)

        val state = vm.uiState.value
        assertTrue(state is SurroundUiState.Unavailable)
        assertEquals(SurroundProtocol.NOT_AVAILABLE_MESSAGE, (state as SurroundUiState.Unavailable).message)
    }

    @Test
    fun idleHostOptions_passedToStartHost() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(available = true, defaultDeviceName = "Pixel 8"),
        )
        val vm = SurroundViewModel(bridge)

        vm.selectHostMode(true)
        vm.updateHostName("Living Room")
        vm.selectCodecMode(SurroundCodecMode.FLAC_24)
        vm.setBassManagement(true)
        vm.setIdleVirtual51(true)
        vm.startSession()

        assertEquals(1, bridge.startHostCalls.size)
        val call = bridge.startHostCalls.single()
        assertEquals("Living Room", call.hostName)
        assertEquals(SurroundCodecMode.FLAC_24, call.codecMode)
        assertTrue(call.bassMgmt)
        assertTrue(call.virtual51)
    }

    @Test
    fun surroundMode_defaultsTo51_andAtmosIsPassedWithPickedFile() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(available = true, defaultDeviceName = "Pixel 8"),
        )
        val vm = SurroundViewModel(bridge)
        vm.selectHostMode(true)

        val idle = vm.uiState.value as SurroundUiState.Idle
        assertFalse(idle.atmos)
        vm.onSourceFilePicked(Uri.parse("content://x/song.m4a"), "audio/mp4", "song.m4a")
        assertEquals(false, bridge.lastPickAtmos)

        vm.setAtmos(true)
        ShadowLooper.shadowMainLooper().idle()
        assertTrue((vm.uiState.value as SurroundUiState.Idle).atmos)
        assertTrue(bridge.reopenCalls.isEmpty()) // not hosting: nothing to reopen
        vm.onSourceFilePicked(Uri.parse("content://x/song.m4a"), "audio/mp4", "song.m4a")
        assertEquals(true, bridge.lastPickAtmos)
    }

    @Test
    fun hostFile_pauseResumeRestart_andPositionShown() {
        val playing = SurroundEngineSnapshot(
            available = true,
            phase = SurroundUi.PHASE_RUNNING,
            serviceMode = SurroundService.MODE_HOST,
            hasEngine = true,
            engineState = SurroundProtocol.STATE_HOST_STREAMING,
            hostName = "Studio Host",
            hostStreamInfo = "Now streaming: Run It Up.m4a  00:05",
            hostHasFile = true,
            hostPaused = false,
            hostPositionMs = 65_000,
            hostDurationMs = 258_000,
        )
        val bridge = FakeSurroundBridge(playing)
        val vm = SurroundViewModel(bridge)
        ShadowLooper.shadowMainLooper().idle()

        val active = vm.uiState.value as SurroundUiState.HostActive
        assertTrue(active.hasFile)
        assertFalse(active.isPaused)
        assertEquals("1:05 / 4:18", active.elapsedText)

        vm.toggleHostPause()
        bridge.emit(playing.copy(hostPaused = true))
        vm.toggleHostPause()
        assertEquals(listOf(true, false), bridge.pauseCalls)

        vm.restartHostTrack()
        assertEquals(listOf(false), bridge.restartCalls) // 5.1 mode by default

        // No file (e.g. stream stopped): the controls do nothing.
        bridge.emit(playing.copy(hostHasFile = false))
        vm.toggleHostPause()
        vm.restartHostTrack()
        assertEquals(2, bridge.pauseCalls.size)
        assertEquals(1, bridge.restartCalls.size)
    }

    @Test
    fun surroundMode_switchWhileHosting_reopensCurrentFile() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_HOST,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_HOST_STREAMING,
                hostName = "Studio Host",
                hostMode = SurroundProtocol.MODE_PCM24,
                hostFlags = 0,
            ),
        )
        val vm = SurroundViewModel(bridge)

        vm.setAtmos(true)
        vm.setAtmos(true) // no change: no second reopen
        vm.setAtmos(false)
        ShadowLooper.shadowMainLooper().idle()

        assertEquals(listOf(true, false), bridge.reopenCalls)
        assertFalse((vm.uiState.value as SurroundUiState.HostActive).atmos)
    }

    @Test
    fun hostActive_virtual51RestartFlow_stopsAndRestartsWithVirtual51() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_HOST,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_HOST_STREAMING,
                hostName = "Studio Host",
                hostMode = SurroundProtocol.MODE_PCM24,
                hostFlags = 0,
                hostStreamInfo = "Now streaming: Song.flac  00:12\nReceiving: Centre (Pixel 8)",
                rosterIds = listOf(1),
                rosterRoles = listOf(SurroundRole.FC.index),
                rosterNames = listOf("Pixel 8"),
            ),
        )
        val vm = SurroundViewModel(bridge)
        ShadowLooper.shadowMainLooper().idle()

        val initial = vm.uiState.value as SurroundUiState.HostActive
        assertFalse(initial.virtual51)
        assertTrue(initial.banners.any { it.actionLabel == SurroundViewModel.HOST_VIRTUAL51_TURN_ON_TOKEN })

        vm.toggleActiveVirtual51(enable = true)
        assertTrue(bridge.stopCalled)

        // Simulate service finishing shutdown -> PHASE_IDLE
        bridge.emit(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_IDLE,
                serviceMode = 0,
                hasEngine = false,
                engineState = SurroundProtocol.STATE_IDLE,
                defaultDeviceName = "Studio Host",
            ),
        )
        ShadowLooper.shadowMainLooper().idle()

        assertEquals(1, bridge.startHostCalls.size)
        assertTrue(bridge.startHostCalls.single().virtual51)
    }

    @Test
    fun hostActive_calibrating_pulsesCalRolesSequentially() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_HOST,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_HOST_CALIBRATING,
                calRoles = listOf(SurroundRole.FL.index, SurroundRole.FR.index),
                rosterIds = listOf(1, 2),
                rosterRoles = listOf(SurroundRole.FL.index, SurroundRole.FR.index),
                rosterNames = listOf("Left", "Right"),
            ),
        )
        val vm = SurroundViewModel(
            bridge = bridge,
            chirpPulseDurationMs = 150L,
            chirpStepPeriodMs = 500L,
        )

        ShadowLooper.shadowMainLooper().idle()
        val atStart = vm.uiState.value as SurroundUiState.HostActive
        assertTrue(atStart.slots.first { it.role == SurroundRole.FL }.isPulsingChirp)
        assertFalse(atStart.slots.first { it.role == SurroundRole.FR }.isPulsingChirp)

        // After 150ms pulse ends, both off during inter-chirp gap
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(160))
        val inGap = vm.uiState.value as SurroundUiState.HostActive
        assertFalse(inGap.slots.first { it.role == SurroundRole.FL }.isPulsingChirp)
        assertFalse(inGap.slots.first { it.role == SurroundRole.FR }.isPulsingChirp)

        // At 500ms second role pulses
        ShadowLooper.shadowMainLooper().idleFor(Duration.ofMillis(350))
        val secondSlot = vm.uiState.value as SurroundUiState.HostActive
        assertFalse(secondSlot.slots.first { it.role == SurroundRole.FL }.isPulsingChirp)
        assertTrue(secondSlot.slots.first { it.role == SurroundRole.FR }.isPulsingChirp)
    }

    @Test
    fun hostActive_calibrateDisabledReason_matchesSurroundUi() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_HOST,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_HOST_LISTENING,
            ),
        )
        val vm = SurroundViewModel(bridge)
        ShadowLooper.shadowMainLooper().idle()

        val state = vm.uiState.value as SurroundUiState.HostActive
        assertFalse(state.calibrateEnabled)
        assertEquals(
            SurroundUi.hostCalibrationRefusal(SurroundProtocol.ERR_INVALID_STATE, false, false, false),
            state.calibrateDisabledReason,
        )
    }

    @Test
    fun peerActive_nudgeRespects100msD23CapAndReset() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_PEER,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_CONNECTED,
                role = SurroundRole.FL.index,
                roleOffsetUs = 99_500, // +99.5 ms role offset
                nudgeUs = 0,
            ),
        )
        val vm = SurroundViewModel(bridge)
        ShadowLooper.shadowMainLooper().idle()

        // +1 ms would bring total to 100.5 ms > 100 ms -> blocked with OFFSET_LIMIT_MESSAGE
        vm.nudge(+1)
        ShadowLooper.shadowMainLooper().idle()
        val afterBlocked = vm.uiState.value as SurroundUiState.PeerActive
        assertEquals(SurroundProtocol.OFFSET_LIMIT_MESSAGE, afterBlocked.nudgeError)
        assertEquals(0, bridge.getCachedNudgeUs())

        // -1 ms stays under 100 ms -> succeeds
        vm.nudge(-1)
        ShadowLooper.shadowMainLooper().idle()
        val afterMinus = vm.uiState.value as SurroundUiState.PeerActive
        assertNull(afterMinus.nudgeError)
        assertEquals(-1_000, bridge.getCachedNudgeUs())

        // Reset returns nudge to 0
        vm.resetNudge()
        ShadowLooper.shadowMainLooper().idle()
        assertEquals(0, bridge.getCachedNudgeUs())
    }

    @Test
    fun peerActive_connectValidationAndDeviceLatencyValidation() {
        val bridge = FakeSurroundBridge(
            SurroundEngineSnapshot(
                available = true,
                phase = SurroundUi.PHASE_RUNNING,
                serviceMode = SurroundService.MODE_PEER,
                hasEngine = true,
                engineState = SurroundProtocol.STATE_IDLE,
            ),
        )
        val vm = SurroundViewModel(bridge)
        ShadowLooper.shadowMainLooper().idle()

        vm.updateHostIpInput("not-an-ip")
        vm.connectOrDisconnect()
        ShadowLooper.shadowMainLooper().idle()
        assertEquals(SurroundValidationError.INVALID_IPV4, vm.validationError.value)

        vm.updateHostIpInput("192.168.1.20")
        vm.updateCodeInput("123")
        vm.connectOrDisconnect()
        ShadowLooper.shadowMainLooper().idle()
        assertEquals(SurroundValidationError.INVALID_CODE, vm.validationError.value)

        vm.updateCodeInput("739204")
        vm.connectOrDisconnect()
        ShadowLooper.shadowMainLooper().idle()
        assertNull(vm.validationError.value)
        assertEquals("192.168.1.20" to "739204", bridge.lastConnectArgs)

        // Device latency range 0..200 ms
        vm.updateDeviceLatencyInput("250")
        vm.saveDeviceLatency()
        ShadowLooper.shadowMainLooper().idle()
        assertEquals(SurroundValidationError.INVALID_LATENCY, vm.validationError.value)

        vm.updateDeviceLatencyInput("45")
        vm.saveDeviceLatency()
        ShadowLooper.shadowMainLooper().idle()
        assertNull(vm.validationError.value)
        assertEquals(45_000, bridge.getCachedDeviceLatencyUs())
    }
}

private data class StartHostCall(
    val hostName: String,
    val codecMode: SurroundCodecMode,
    val bassMgmt: Boolean,
    val virtual51: Boolean,
)

private class FakeSurroundBridge(
    initial: SurroundEngineSnapshot,
) : SurroundBridge {
    private val _snapshots = MutableStateFlow(initial)
    override val snapshots: StateFlow<SurroundEngineSnapshot> = _snapshots.asStateFlow()

    val startHostCalls = mutableListOf<StartHostCall>()
    var stopCalled = false
    var lastConnectArgs: Pair<String, String>? = null
    var lastPickAtmos: Boolean? = null
    val pauseCalls = mutableListOf<Boolean>()
    val restartCalls = mutableListOf<Boolean>()
    val reopenCalls = mutableListOf<Boolean>()
    private var cachedNudgeUs = initial.nudgeUs
    private var cachedDeviceLatencyUs = initial.deviceLatencyUs

    fun emit(snapshot: SurroundEngineSnapshot) {
        _snapshots.value = snapshot
    }

    override fun startHost(
        hostName: String,
        codecMode: SurroundCodecMode,
        bassMgmt: Boolean,
        virtual51: Boolean,
    ): Int {
        startHostCalls.add(StartHostCall(hostName, codecMode, bassMgmt, virtual51))
        return SurroundProtocol.OK
    }

    override fun startPeer(deviceName: String): Int = SurroundProtocol.OK

    override fun stopSession() {
        stopCalled = true
    }

    override fun hostRotateCode(): Int = SurroundProtocol.OK
    override fun hostRestart(): Int = SurroundProtocol.OK
    override fun hostSetSourceUri(uri: Uri, mimeType: String?, displayName: String?, atmos: Boolean): Int {
        lastPickAtmos = atmos
        return SurroundProtocol.OK
    }
    override fun hostSetPaused(paused: Boolean): Int {
        pauseCalls += paused
        return SurroundProtocol.OK
    }
    override fun hostRestartSource(atmos: Boolean): Int {
        restartCalls += atmos
        return SurroundProtocol.OK
    }
    override fun hostReopenSource(atmos: Boolean): Int {
        reopenCalls += atmos
        return SurroundProtocol.OK
    }
    override fun clearSourceMessage() = Unit
    override fun hostStartCalibration(peerId: Int): Int = SurroundProtocol.OK
    override fun hostKick(peerId: Int): Int = SurroundProtocol.OK
    override fun startDiscovery(timeoutMs: Int): Int = SurroundProtocol.OK

    override fun connect(ip: String, code6: String): Int {
        lastConnectArgs = ip to code6
        return SurroundProtocol.OK
    }

    override fun disconnect(): Int = SurroundProtocol.OK
    override fun requestRole(role: Int): Int = SurroundProtocol.OK
    override fun setOffsets(nudgeUs: Int, deviceLatencyUs: Int): Int = SurroundProtocol.OK
    override fun requestCalibration(): Int = SurroundProtocol.OK

    override fun getCachedNudgeUs(): Int = cachedNudgeUs

    override fun setCachedNudgeUs(nudgeUs: Int): Int {
        cachedNudgeUs = SurroundProtocol.clampNudgeUs(nudgeUs.toLong())
        _snapshots.value = _snapshots.value.copy(nudgeUs = cachedNudgeUs)
        return cachedNudgeUs
    }

    override fun getCachedDeviceLatencyUs(): Int = cachedDeviceLatencyUs

    override fun setCachedDeviceLatencyUs(latencyUs: Int): Int {
        cachedDeviceLatencyUs = SurroundProtocol.clampDeviceLatencyUs(latencyUs.toLong())
        _snapshots.value = _snapshots.value.copy(
            deviceLatencyUs = cachedDeviceLatencyUs,
            hasCachedDeviceLatency = true,
        )
        return cachedDeviceLatencyUs
    }

    override fun setPreferredRole(role: Int) = Unit
}
