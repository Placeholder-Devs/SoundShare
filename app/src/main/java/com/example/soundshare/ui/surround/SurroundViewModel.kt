package com.example.soundshare.ui.surround

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DiscoveredSurroundHost
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SurroundCodecMode
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
import com.example.soundshare.ui.state.SurroundUiState
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareMotion
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

enum class SurroundValidationError {
    INVALID_IPV4,
    INVALID_CODE,
    INVALID_LATENCY,
}

data class HostSpeakerSheetModel(
    val peerId: Int,
    val name: String,
    val role: SurroundRole,
    val lastCalibrationNote: String?,
)

private data class LocalSurroundState(
    val isHostSelected: Boolean = false,
    val hostNameInput: String = "",
    val hostNameEdited: Boolean = false,
    val codecMode: SurroundCodecMode = SurroundCodecMode.PCM_24,
    val bassManagement: Boolean = false,
    val virtual51: Boolean = false,
    val atmos: Boolean = false,
    val pendingRestartHost: Boolean = false,
    val hostIpInput: String = "",
    val codeInput: String = "",
    val deviceLatencyInput: String = "",
    val deviceLatencyInitialized: Boolean = false,
    val localErrorMessage: String? = null,
    val nudgeError: String? = null,
    val validationError: SurroundValidationError? = null,
    val micPermissionDenied: Boolean = false,
    val dismissedSilentHintKey: Long = -1L,
    val lastPeerState: Int = SurroundProtocol.STATE_IDLE,
    val scanTimedOut: Boolean = false,
)

class SurroundViewModel(
    private val bridge: SurroundBridge,
    private val chirpPulseDurationMs: Long = SoundShareMotion.CHIRP_PULSE_MS.toLong(),
    private val chirpStepPeriodMs: Long = 500L,
) : ViewModel() {

    private val localState = MutableStateFlow(LocalSurroundState())
    private val pulsingChirpRole = MutableStateFlow<Int?>(null)
    private val _selectedSpeakerSheet = MutableStateFlow<HostSpeakerSheetModel?>(null)
    val selectedSpeakerSheet: StateFlow<HostSpeakerSheetModel?> = _selectedSpeakerSheet.asStateFlow()

    private val _showPositionSheet = MutableStateFlow(false)
    val showPositionSheet: StateFlow<Boolean> = _showPositionSheet.asStateFlow()

    private var chirpJob: Job? = null

    val deviceLatencyInput: StateFlow<String> = combine(
        bridge.snapshots,
        localState,
    ) { snap, local ->
        if (local.deviceLatencyInitialized) {
            local.deviceLatencyInput
        } else if (snap.hasCachedDeviceLatency) {
            (snap.deviceLatencyUs / 1000).toString()
        } else {
            ""
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val validationError: StateFlow<SurroundValidationError?> = localState
        .map { it.validationError }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val micPermissionDenied: StateFlow<Boolean> = localState
        .map { it.micPermissionDenied }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val uiState: StateFlow<SurroundUiState> = combine(
        bridge.snapshots,
        localState,
        pulsingChirpRole,
    ) { snap, local, pulsingRole ->
        mapToUiState(snap, local, pulsingRole)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = mapToUiState(bridge.snapshots.value, localState.value, null),
    )

    init {
        viewModelScope.launch {
            bridge.snapshots.collect { snap ->
                handleSnapshotSideEffects(snap)
            }
        }
        viewModelScope.launch {
            bridge.snapshots
                .map { Triple(it.engineState, it.calRoles, it.hasEngine) }
                .distinctUntilChanged()
                .collect { (engineState, calRoles, hasEngine) ->
                    val calibrating = hasEngine && (
                        engineState == SurroundProtocol.STATE_HOST_CALIBRATING ||
                            engineState == SurroundProtocol.STATE_CALIBRATING
                        )
                    updateChirpPulseJob(calibrating, calRoles)
                }
        }
    }

    fun onBind() {
        bridge.bind()
    }

    fun onUnbind() {
        bridge.unbind()
    }

    fun selectHostMode(host: Boolean) {
        localState.update { it.copy(isHostSelected = host, localErrorMessage = null) }
    }

    fun updateHostName(name: String) {
        localState.update { it.copy(hostNameInput = name, hostNameEdited = true) }
    }

    fun selectCodecMode(mode: SurroundCodecMode) {
        localState.update { it.copy(codecMode = mode) }
    }

    fun setBassManagement(enabled: Boolean) {
        localState.update { it.copy(bassManagement = enabled) }
    }

    fun setIdleVirtual51(enabled: Boolean) {
        localState.update { it.copy(virtual51 = enabled) }
    }

    /** 5.1 (false, default) or Dolby Atmos (true); while hosting, reopens the current file. */
    fun setAtmos(enabled: Boolean) {
        if (localState.value.atmos == enabled) return
        localState.update { it.copy(atmos = enabled) }
        val snap = bridge.snapshots.value
        if (snap.hasEngine && snap.serviceMode == 2 && snap.phase != SurroundUi.PHASE_STOPPING) {
            val rc = bridge.hostReopenSource(enabled)
            if (rc != SurroundProtocol.OK) {
                localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
            }
        }
    }

    fun startSession() {
        val snap = bridge.snapshots.value
        val local = localState.value
        localState.update { it.copy(localErrorMessage = null, validationError = null) }
        val rc = if (local.isHostSelected) {
            val resolvedName = if (local.hostNameEdited) {
                local.hostNameInput.trim().ifEmpty { snap.defaultDeviceName }
            } else {
                snap.defaultDeviceName
            }
            bridge.startHost(
                hostName = resolvedName,
                codecMode = local.codecMode,
                bassMgmt = local.bassManagement,
                virtual51 = local.virtual51,
            )
        } else {
            bridge.startPeer(snap.defaultDeviceName)
        }
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun stopSession() {
        _selectedSpeakerSheet.value = null
        _showPositionSheet.value = false
        localState.update {
            it.copy(
                pendingRestartHost = false,
                localErrorMessage = null,
                micPermissionDenied = false,
            )
        }
        bridge.stopSession()
    }

    fun hostRotateCode() {
        val rc = bridge.hostRotateCode()
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun hostRestartFromClockFault() {
        val rc = bridge.hostRestart()
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun toggleActiveVirtual51(enable: Boolean? = null) {
        val snap = bridge.snapshots.value
        if (snap.phase == SurroundUi.PHASE_STOPPING) return
        val currentlyOn = (snap.hostFlags and SurroundProtocol.HOST_FLAG_UPMIX) != 0
        val targetOn = enable ?: !currentlyOn
        val codec = SurroundCodecMode.entries.firstOrNull { it.wireValue == snap.hostMode }
            ?: localState.value.codecMode
        val bass = (snap.hostFlags and SurroundProtocol.HOST_FLAG_BASS_MGMT) != 0
        localState.update {
            it.copy(
                isHostSelected = true,
                hostNameInput = snap.hostName.ifBlank { it.hostNameInput },
                hostNameEdited = snap.hostName.isNotBlank() || it.hostNameEdited,
                codecMode = codec,
                bassManagement = bass,
                virtual51 = targetOn,
                pendingRestartHost = true,
            )
        }
        bridge.stopSession()
    }

    /** Host: pauses or resumes the playing file. */
    fun toggleHostPause() {
        val snap = bridge.snapshots.value
        if (!snap.hostHasFile) return
        val rc = bridge.hostSetPaused(!snap.hostPaused)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    /** Host: plays the current file again from the start (same Surround mode). */
    fun restartHostTrack() {
        if (!bridge.snapshots.value.hostHasFile) return
        val rc = bridge.hostRestartSource(localState.value.atmos)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun onSourceFilePicked(uri: Uri, mimeType: String?, displayName: String?) {
        val rc = bridge.hostSetSourceUri(uri, mimeType, displayName, localState.value.atmos)
        if (rc != SurroundProtocol.OK && rc != SurroundProtocol.ERR_UNSUPPORTED) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun dismissSourceError() {
        bridge.clearSourceMessage()
    }

    fun hostStartCalibrationFirstPeer() {
        val snap = bridge.snapshots.value
        val ids = snap.rosterIds.toIntArray()
        val roles = snap.rosterRoles.toIntArray()
        val idx = SurroundUi.firstCalibratablePeerIndex(ids, roles)
        if (idx < 0) {
            val streaming = snap.engineState == SurroundProtocol.STATE_HOST_STREAMING ||
                snap.engineState == SurroundProtocol.STATE_HOST_CALIBRATING
            val msg = SurroundUi.hostCalibrationRefusal(
                SurroundProtocol.ERR_INVALID_STATE,
                streaming,
                false,
                snap.engineState == SurroundProtocol.STATE_HOST_CALIBRATING,
            )
            localState.update { it.copy(localErrorMessage = msg) }
            return
        }
        hostCalibrateWithSpeaker(ids[idx])
    }

    fun hostCalibrateWithSpeaker(peerId: Int) {
        _selectedSpeakerSheet.value = null
        val rc = bridge.hostStartCalibration(peerId)
        if (rc != SurroundProtocol.OK) {
            val snap = bridge.snapshots.value
            val streaming = snap.engineState == SurroundProtocol.STATE_HOST_STREAMING ||
                snap.engineState == SurroundProtocol.STATE_HOST_CALIBRATING
            val anyRole = snap.rosterRoles.any { it != SurroundProtocol.ROLE_STANDBY }
            val msg = SurroundUi.hostCalibrationRefusal(
                rc,
                streaming,
                anyRole,
                snap.engineState == SurroundProtocol.STATE_HOST_CALIBRATING,
            )
            localState.update { it.copy(localErrorMessage = msg) }
        }
    }

    fun hostKickSpeaker(peerId: Int) {
        _selectedSpeakerSheet.value = null
        val rc = bridge.hostKick(peerId)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun openSpeakerSheetForRole(role: SurroundRole) {
        val snap = bridge.snapshots.value
        val n = minOf(snap.rosterIds.size, snap.rosterRoles.size, snap.rosterNames.size)
        for (i in 0 until n) {
            if (snap.rosterRoles[i] == role.index) {
                openSpeakerSheet(
                    peerId = snap.rosterIds[i],
                    role = role,
                    name = snap.rosterNames[i].ifBlank { "Speaker" },
                )
                return
            }
        }
    }

    fun openSpeakerSheetForChip(chip: PhoneChipModel) {
        val snap = bridge.snapshots.value
        val idx = snap.rosterIds.indexOf(chip.id)
        val role = if (idx >= 0 && idx < snap.rosterRoles.size) {
            SurroundRole.fromIndex(snap.rosterRoles[idx])
        } else {
            SurroundRole.STANDBY
        }
        openSpeakerSheet(chip.id, role, chip.name)
    }

    private fun openSpeakerSheet(peerId: Int, role: SurroundRole, name: String) {
        val snap = bridge.snapshots.value
        val code = SurroundUi.roleCode(role.index)
        val roleName = SurroundProtocol.roleName(role.index)
        val calLine = if (code.isNotEmpty()) {
            snap.calLines.firstOrNull { line ->
                line.startsWith("$code:") || line.startsWith("$roleName:")
            }
        } else {
            null
        }
        val note = when {
            calLine != null -> calLine
            snap.calMessage.isNotBlank() -> snap.calMessage
            else -> null
        }
        _selectedSpeakerSheet.value = HostSpeakerSheetModel(
            peerId = peerId,
            name = name,
            role = role,
            lastCalibrationNote = note,
        )
    }

    fun dismissSpeakerSheet() {
        _selectedSpeakerSheet.value = null
    }

    // ---- Peer commands ----

    fun updateHostIpInput(ip: String) {
        localState.update {
            it.copy(
                hostIpInput = ip,
                localErrorMessage = null,
                validationError = if (it.validationError == SurroundValidationError.INVALID_IPV4) null else it.validationError,
            )
        }
    }

    fun selectDiscoveredHost(host: DiscoveredSurroundHost) {
        if (!host.pairing || host.incompatibility != null) return
        updateHostIpInput(host.replyIp)
    }

    fun updateCodeInput(code: String) {
        val clean = code.filter { it.isDigit() }.take(6)
        localState.update {
            it.copy(
                codeInput = clean,
                localErrorMessage = null,
                validationError = if (it.validationError == SurroundValidationError.INVALID_CODE) null else it.validationError,
            )
        }
    }

    fun startDiscovery(timeoutMs: Int = DEFAULT_DISCOVERY_TIMEOUT_MS) {
        localState.update { it.copy(localErrorMessage = null, scanTimedOut = false) }
        val rc = bridge.startDiscovery(timeoutMs)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun connectOrDisconnect() {
        val snap = bridge.snapshots.value
        if (isPeerSessionState(snap.engineState)) {
            val rc = bridge.disconnect()
            if (rc != SurroundProtocol.OK) {
                localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
            }
            return
        }
        val ip = localState.value.hostIpInput.trim()
        val code = localState.value.codeInput.trim()
        if (!SurroundProtocol.isValidIpv4(ip)) {
            localState.update {
                it.copy(
                    validationError = SurroundValidationError.INVALID_IPV4,
                    localErrorMessage = null,
                )
            }
            return
        }
        if (!SurroundProtocol.isValidCode6(code)) {
            localState.update {
                it.copy(
                    validationError = SurroundValidationError.INVALID_CODE,
                    localErrorMessage = null,
                )
            }
            return
        }
        localState.update { it.copy(validationError = null, localErrorMessage = null) }
        val rc = bridge.connect(ip, code)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun openPositionSheet() {
        _showPositionSheet.value = true
    }

    fun dismissPositionSheet() {
        _showPositionSheet.value = false
    }

    fun selectPeerRole(roleIndex: Int) {
        _showPositionSheet.value = false
        bridge.setPreferredRole(roleIndex)
        val rc = bridge.requestRole(roleIndex)
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun nudge(direction: Int) {
        val snap = bridge.snapshots.value
        val prev = bridge.getCachedNudgeUs()
        val next = SurroundProtocol.nudgeStep(prev, direction)
        if (!SurroundProtocol.offsetsFit(snap.roleOffsetUs, next)) {
            localState.update {
                it.copy(
                    nudgeError = SurroundProtocol.OFFSET_LIMIT_MESSAGE,
                    validationError = null,
                )
            }
            return
        }
        bridge.setCachedNudgeUs(next)
        val rc = bridge.setOffsets(next, bridge.getCachedDeviceLatencyUs())
        if (rc == SurroundProtocol.ERR_INVALID_ARG) {
            bridge.setCachedNudgeUs(prev)
            localState.update {
                it.copy(
                    nudgeError = SurroundProtocol.OFFSET_LIMIT_MESSAGE,
                    validationError = null,
                )
            }
        } else if (rc != SurroundProtocol.OK) {
            localState.update {
                it.copy(
                    nudgeError = SurroundProtocol.errorMessage(rc),
                    validationError = null,
                )
            }
        } else {
            localState.update { it.copy(nudgeError = null, validationError = null) }
        }
    }

    fun resetNudge() {
        bridge.setCachedNudgeUs(0)
        val rc = bridge.setOffsets(0, bridge.getCachedDeviceLatencyUs())
        localState.update {
            it.copy(
                nudgeError = if (rc != SurroundProtocol.OK) SurroundProtocol.errorMessage(rc) else null,
                validationError = null,
            )
        }
    }

    fun updateDeviceLatencyInput(value: String) {
        val clean = value.filter { it.isDigit() }.take(3)
        localState.update {
            it.copy(
                deviceLatencyInput = clean,
                deviceLatencyInitialized = true,
                validationError = if (it.validationError == SurroundValidationError.INVALID_LATENCY) null else it.validationError,
                nudgeError = null,
            )
        }
    }

    fun saveDeviceLatency() {
        val raw = deviceLatencyInput.value.trim()
        val ms = if (raw.isEmpty()) 0L else raw.toLongOrNull()
        if (ms == null || ms < 0L || ms > 200L) {
            localState.update {
                it.copy(
                    validationError = SurroundValidationError.INVALID_LATENCY,
                    nudgeError = null,
                )
            }
            return
        }
        val us = bridge.setCachedDeviceLatencyUs((ms * 1000L).toInt())
        val rc = bridge.setOffsets(bridge.getCachedNudgeUs(), us)
        localState.update {
            it.copy(
                deviceLatencyInput = (us / 1000).toString(),
                deviceLatencyInitialized = true,
                validationError = null,
                nudgeError = if (rc != SurroundProtocol.OK) SurroundProtocol.errorMessage(rc) else null,
            )
        }
    }

    fun requestPeerCalibration() {
        localState.update { it.copy(micPermissionDenied = false, localErrorMessage = null) }
        val rc = bridge.requestCalibration()
        if (rc != SurroundProtocol.OK) {
            localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
        }
    }

    fun onMicPermissionDenied() {
        localState.update { it.copy(micPermissionDenied = true) }
    }

    fun dismissSilentRoleHint() {
        val snap = bridge.snapshots.value
        val epoch = snap.telemetry?.getOrNull(SurroundProtocol.T_EPOCH) ?: 0L
        val key = (epoch shl 8) or (snap.role and 0xFF).toLong()
        localState.update { it.copy(dismissedSilentHintKey = key) }
    }

    private fun handleSnapshotSideEffects(snap: SurroundEngineSnapshot) {
        val local = localState.value
        if (local.pendingRestartHost && snap.phase == SurroundUi.PHASE_IDLE && !snap.hasEngine) {
            localState.update { it.copy(pendingRestartHost = false) }
            val resolvedName = local.hostNameInput.trim().ifEmpty { snap.defaultDeviceName }
            val rc = bridge.startHost(
                hostName = resolvedName,
                codecMode = local.codecMode,
                bassMgmt = local.bassManagement,
                virtual51 = local.virtual51,
            )
            if (rc != SurroundProtocol.OK) {
                localState.update { it.copy(localErrorMessage = SurroundProtocol.errorMessage(rc)) }
            }
            return
        }

        val wasDiscovering = local.lastPeerState == SurroundProtocol.STATE_DISCOVERING
        val scanJustTimedOut = wasDiscovering &&
            snap.engineState != SurroundProtocol.STATE_DISCOVERING &&
            snap.discoveredHosts.isEmpty()
        if (local.lastPeerState != snap.engineState || scanJustTimedOut) {
            localState.update {
                it.copy(
                    lastPeerState = snap.engineState,
                    scanTimedOut = when {
                        snap.engineState == SurroundProtocol.STATE_DISCOVERING -> false
                        scanJustTimedOut -> true
                        snap.discoveredHosts.isNotEmpty() -> false
                        else -> it.scanTimedOut
                    },
                )
            }
        }
    }

    private fun updateChirpPulseJob(calibrating: Boolean, calRoles: List<Int>) {
        chirpJob?.cancel()
        chirpJob = null
        val validRoles = calRoles.filter { it in 0..5 }
        if (!calibrating || validRoles.isEmpty()) {
            pulsingChirpRole.value = null
            return
        }
        chirpJob = viewModelScope.launch {
            var index = 0
            val offDelay = (chirpStepPeriodMs - chirpPulseDurationMs).coerceAtLeast(0L)
            while (isActive) {
                pulsingChirpRole.value = validRoles[index % validRoles.size]
                delay(chirpPulseDurationMs)
                if (offDelay > 0L) {
                    pulsingChirpRole.value = null
                    delay(offDelay)
                }
                index++
            }
        }
    }

    private fun mapToUiState(
        snap: SurroundEngineSnapshot,
        local: LocalSurroundState,
        pulsingRole: Int?,
    ): SurroundUiState {
        if (!snap.available) {
            return SurroundUiState.Unavailable(SurroundProtocol.NOT_AVAILABLE_MESSAGE)
        }

        val showActive = snap.hasEngine || snap.phase == SurroundUi.PHASE_STOPPING
        if (!showActive) {
            val errMsg = when {
                !local.localErrorMessage.isNullOrBlank() -> local.localErrorMessage
                snap.lastError != SurroundProtocol.OK && snap.message.isNotBlank() -> snap.message
                else -> null
            }
            return SurroundUiState.Idle(
                isHostSelected = local.isHostSelected,
                phase = snap.phase,
                hostName = if (local.hostNameEdited) local.hostNameInput else snap.defaultDeviceName,
                codecMode = local.codecMode,
                bassManagement = local.bassManagement,
                virtual51 = local.virtual51,
                atmos = local.atmos,
                errorBanner = errMsg?.let { InlineBannerModel(message = it, tone = BannerTone.ERROR) },
            )
        }

        val isHostUi = if (snap.hasEngine) snap.serviceMode == 2 else local.isHostSelected
        return if (isHostUi) {
            mapHostActive(snap, local, pulsingRole)
        } else {
            mapPeerActive(snap, local, pulsingRole)
        }
    }

    private fun mapHostActive(
        snap: SurroundEngineSnapshot,
        local: LocalSurroundState,
        pulsingRole: Int?,
    ): SurroundUiState.HostActive {
        val st = snap.engineState
        val isStreaming = st == SurroundProtocol.STATE_HOST_STREAMING ||
            st == SurroundProtocol.STATE_HOST_CALIBRATING
        val isCalibrating = st == SurroundProtocol.STATE_HOST_CALIBRATING
        val upmix = (snap.hostFlags and SurroundProtocol.HOST_FLAG_UPMIX) != 0

        val info = snap.hostStreamInfo
        val trackName = SurroundUi.extractHostTrackName(info)
        val elapsedText = SurroundUi.extractHostTrackElapsed(info)
        val formatBadge = SurroundUi.formatBadge(trackName)
        val sourceErr = SurroundUi.extractHostSourceError(info)

        val rolesArray = snap.rosterRoles.toIntArray()
        val namesArray = snap.rosterNames.toTypedArray()
        val namesByRole = SurroundUi.namesByRole(rolesArray, namesArray)

        val telemetryArr = snap.telemetry?.takeIf { it.size >= SurroundProtocol.TELEMETRY_SLOTS }?.toLongArray()
        val heldCount = snap.rosterRoles.count { it != SurroundProtocol.ROLE_STANDBY }
        val deliveryWarn = if (telemetryArr != null) {
            SurroundUi.hostDeliveryWarning(
                isStreaming,
                snap.hostStreamingElapsedMs,
                heldCount,
                telemetryArr[SurroundProtocol.T_PKTS],
            )
        } else {
            ""
        }

        val slots = ALL_ROLES.map { role ->
            val deviceName = namesByRole[role.index]
            val active = !deviceName.isNullOrBlank()
            SurroundSlotUi(
                role = role,
                deviceName = deviceName,
                isActive = active,
                isStalled = active && deliveryWarn.isNotEmpty(),
                isPulsingChirp = isCalibrating && pulsingRole == role.index,
                isSelf = false,
            )
        }

        val rosterCount = minOf(snap.rosterIds.size, snap.rosterRoles.size, snap.rosterNames.size)
        val roster = (0 until rosterCount).map { i ->
            val r = snap.rosterRoles[i]
            val hasRole = r != SurroundProtocol.ROLE_STANDBY
            val led = when {
                hasRole && deliveryWarn.isNotEmpty() -> LedStatus.ERROR
                hasRole -> LedStatus.LIVE
                else -> LedStatus.WARNING
            }
            PhoneChipModel(
                id = snap.rosterIds[i],
                name = snap.rosterNames[i].ifBlank { "Speaker" },
                status = led,
                roleLabel = SurroundUi.speakerSheetRoleLabel(r),
                canRemove = true,
            )
        }

        val clockFault = st == SurroundProtocol.STATE_HOST_LISTENING &&
            snap.lastError == SurroundProtocol.ERR_AUDIO_DEVICE

        val banners = buildList {
            if (clockFault) {
                add(
                    InlineBannerModel(
                        message = SurroundProtocol.CLOCK_FAULT_MESSAGE,
                        tone = BannerTone.ERROR,
                        actionLabel = HOST_RETRY_ACTION_TOKEN,
                    ),
                )
            }
            if (sourceErr.isNotEmpty()) {
                val opening = sourceErr.startsWith("Opening ")
                add(
                    InlineBannerModel(
                        message = sourceErr,
                        tone = if (opening) BannerTone.INFO else BannerTone.ERROR,
                        dismissible = !opening,
                    ),
                )
            }
            val silentText = SurroundUi.silentRoleBannerText(isStreaming, upmix, rolesArray)
            if (silentText.isNotEmpty()) {
                add(
                    InlineBannerModel(
                        message = silentText,
                        tone = BannerTone.WARNING,
                        actionLabel = HOST_VIRTUAL51_TURN_ON_TOKEN,
                    ),
                )
            }
            if (deliveryWarn.isNotEmpty() && telemetryArr != null) {
                add(
                    InlineBannerModel(
                        message = deliveryWarn,
                        detail = "UDP ${SurroundProtocol.PORT_AUDIO} · ${telemetryArr[SurroundProtocol.T_PKTS]} packets",
                        tone = BannerTone.ERROR,
                    ),
                )
            }
            if (!local.localErrorMessage.isNullOrBlank()) {
                add(
                    InlineBannerModel(
                        message = local.localErrorMessage,
                        tone = BannerTone.ERROR,
                        dismissible = true,
                    ),
                )
            }
        }

        val anyRoleHeld = heldCount > 0
        val calibrateEnabled = isStreaming && !isCalibrating && anyRoleHeld
        val calibrateDisabledReason = if (!calibrateEnabled) {
            SurroundUi.hostCalibrationRefusal(
                SurroundProtocol.ERR_INVALID_STATE,
                isStreaming,
                anyRoleHeld,
                isCalibrating,
            )
        } else {
            null
        }

        return SurroundUiState.HostActive(
            phase = snap.phase,
            engineState = st,
            hostIp = snap.hostIp,
            pairingCode = snap.pairingCode.orEmpty(),
            isStreaming = isStreaming,
            isCalibrating = isCalibrating,
            virtual51 = upmix,
            atmos = local.atmos,
            trackName = trackName,
            formatBadge = formatBadge,
            elapsedText = if (snap.hostHasFile) {
                SurroundUi.playbackText(snap.hostPositionMs, snap.hostDurationMs)
            } else {
                elapsedText
            },
            slots = slots,
            hasFile = snap.hostHasFile,
            isPaused = snap.hostPaused,
            positionMs = snap.hostPositionMs,
            durationMs = snap.hostDurationMs,
            roster = roster,
            calibrationStatus = snap.calMessage,
            calibrationResults = snap.calLines,
            calibrateEnabled = calibrateEnabled,
            calibrateDisabledReason = calibrateDisabledReason,
            telemetry = telemetryArr?.let { buildHostTelemetrySummary(it, deliveryWarn.isNotEmpty()) },
            banners = banners,
            clockFaultRetryAvailable = clockFault,
        )
    }

    private fun mapPeerActive(
        snap: SurroundEngineSnapshot,
        local: LocalSurroundState,
        pulsingRole: Int?,
    ): SurroundUiState.PeerActive {
        val st = snap.engineState
        val isAuthenticated = st == SurroundProtocol.STATE_CONNECTED ||
            st == SurroundProtocol.STATE_STREAMING ||
            st == SurroundProtocol.STATE_CALIBRATING
        val isStreaming = st == SurroundProtocol.STATE_STREAMING ||
            st == SurroundProtocol.STATE_CALIBRATING
        val isCalibrating = st == SurroundProtocol.STATE_CALIBRATING
        val isScanning = st == SurroundProtocol.STATE_DISCOVERING
        val currentRole = SurroundRole.fromIndex(snap.role)

        val telemetryArr = snap.telemetry?.takeIf { it.size >= SurroundProtocol.TELEMETRY_SLOTS }?.toLongArray()
        val diagText = when {
            snap.peerDiagnosis.isNotBlank() -> snap.peerDiagnosis
            telemetryArr != null -> SurroundUi.peerDiagnosis(
                telemetryArr,
                false,
                snap.peerStreamingElapsedMs,
            )
            isAuthenticated -> SurroundUi.positionLine(snap.role)
            else -> ""
        }
        val isProblem = diagText.startsWith("Problem:")
        val diagnosisBanner = if (isAuthenticated && diagText.isNotBlank()) {
            val caption = telemetryArr?.let { SurroundUi.peerTelemetryCaption(it) }?.takeIf { it.isNotBlank() }
            InlineBannerModel(
                message = diagText,
                detail = caption,
                tone = if (isProblem) BannerTone.ERROR else BannerTone.INFO,
            )
        } else {
            null
        }

        val epoch = telemetryArr?.get(SurroundProtocol.T_EPOCH) ?: 0L
        val hintKey = (epoch shl 8) or (snap.role and 0xFF).toLong()
        val silentText = SurroundUi.peerSilentRoleHint(isStreaming, snap.role)
        val silentHintBanner = if (isAuthenticated && silentText.isNotEmpty() && local.dismissedSilentHintKey != hintKey) {
            InlineBannerModel(
                message = silentText,
                tone = BannerTone.WARNING,
                dismissible = true,
            )
        } else {
            null
        }

        val calBanner = when {
            local.micPermissionDenied -> InlineBannerModel(
                message = MIC_DENIED_TOKEN,
                tone = BannerTone.ERROR,
            )
            snap.calMessage.isNotBlank() -> {
                val lower = snap.calMessage.lowercase(Locale.ROOT)
                val calErr = lower.contains("refused") ||
                    lower.contains("failed") ||
                    lower.contains("timed out") ||
                    lower.contains("abort") ||
                    lower.contains("cancelled") ||
                    lower.contains("needs")
                InlineBannerModel(
                    message = snap.calMessage,
                    tone = if (calErr) BannerTone.ERROR else BannerTone.INFO,
                )
            }
            else -> null
        }

        val isEngineErr = snap.lastError != SurroundProtocol.OK ||
            st == SurroundProtocol.STATE_ERROR ||
            st == SurroundProtocol.STATE_DISCONNECTED
        val errBanner = when {
            !local.localErrorMessage.isNullOrBlank() -> InlineBannerModel(
                message = local.localErrorMessage,
                tone = BannerTone.ERROR,
            )
            isEngineErr && snap.message.isNotBlank() -> InlineBannerModel(
                message = snap.message,
                tone = BannerTone.ERROR,
            )
            else -> null
        }

        val pkts = telemetryArr?.get(SurroundProtocol.T_PKTS) ?: 0L
        val clockLocked = telemetryArr?.get(SurroundProtocol.T_CLOCK_LOCKED) != 0L
        val selfStalled = isProblem || (
            st == SurroundProtocol.STATE_STREAMING &&
                snap.peerStreamingElapsedMs > 3000L &&
                (pkts == 0L || !clockLocked)
            )

        val slots = ALL_ROLES.map { role ->
            val isSelf = role == currentRole
            SurroundSlotUi(
                role = role,
                deviceName = if (isSelf) snap.defaultDeviceName.ifBlank { null } else null,
                isActive = isSelf,
                isStalled = isSelf && selfStalled,
                isPulsingChirp = isCalibrating && pulsingRole == role.index,
                isSelf = isSelf,
            )
        }

        val discovered = snap.discoveredHosts.map { d ->
            DiscoveredSurroundHost(
                name = d.name.ifBlank { "Host" },
                replyIp = d.replyIp,
                pairing = d.pairing,
                incompatibility = d.incompatibility,
            )
        }

        return SurroundUiState.PeerActive(
            phase = snap.phase,
            engineState = st,
            isAuthenticated = isAuthenticated,
            isStreaming = isStreaming,
            isCalibrating = isCalibrating,
            hostIpInput = local.hostIpInput,
            codeInput = local.codeInput,
            discoveredHosts = discovered,
            isScanning = isScanning,
            scanTimedOut = local.scanTimedOut,
            currentRole = currentRole,
            roleOffsetUs = snap.roleOffsetUs,
            nudgeUs = snap.nudgeUs,
            deviceLatencyMs = snap.deviceLatencyUs / 1000,
            slots = slots,
            diagnosisBanner = diagnosisBanner,
            silentHintBanner = silentHintBanner,
            calibrationBanner = calBanner,
            errorBanner = errBanner,
            nudgeError = local.nudgeError,
            telemetry = telemetryArr?.let { buildPeerTelemetrySummary(it) },
        )
    }

    private fun buildHostTelemetrySummary(t: LongArray, deliveryStalled: Boolean): TelemetrySummary {
        val rttMs = String.format(Locale.ROOT, "%.1f ms", t[SurroundProtocol.T_RTT_US] / 1000.0)
        val lost = t[SurroundProtocol.T_LOST]
        val late = t[SurroundProtocol.T_LATE]
        val authFail = t[SurroundProtocol.T_AUTH_FAIL]
        val warn = lost > 0L || authFail > 0L || deliveryStalled
        return TelemetrySummary(
            headline = "Speakers: ${t[SurroundProtocol.T_PEER_COUNT]} · Worst RTT: $rttMs · $lost lost",
            metrics = listOf(
                TelemetryMetric("Speakers", t[SurroundProtocol.T_PEER_COUNT].toString()),
                TelemetryMetric("Epoch", t[SurroundProtocol.T_EPOCH].toString()),
                TelemetryMetric("Worst RTT", rttMs),
                TelemetryMetric("Packets", t[SurroundProtocol.T_PKTS].toString()),
                TelemetryMetric("FEC recovered", t[SurroundProtocol.T_FEC_RECOVERED].toString()),
                TelemetryMetric("Lost", lost.toString(), if (lost > 0L) LedStatus.WARNING else LedStatus.IDLE),
                TelemetryMetric("Late", late.toString(), if (late > 0L) LedStatus.WARNING else LedStatus.IDLE),
                TelemetryMetric("Auth failures", authFail.toString(), if (authFail > 0L) LedStatus.ERROR else LedStatus.IDLE),
            ),
            warningHighlight = warn,
        )
    }

    private fun buildPeerTelemetrySummary(t: LongArray): TelemetrySummary {
        val rttMs = String.format(Locale.ROOT, "%.1f ms", t[SurroundProtocol.T_RTT_US] / 1000.0)
        val clockLocked = t[SurroundProtocol.T_CLOCK_LOCKED] != 0L
        val pllLocked = t[SurroundProtocol.T_PLL_LOCKED] != 0L
        val pllText = String.format(
            Locale.ROOT,
            "%+.2f ppm %s",
            t[SurroundProtocol.T_PLL_PPM_X100] / 100.0,
            if (pllLocked) "(locked)" else "(tracking)",
        )
        val lost = t[SurroundProtocol.T_LOST]
        val late = t[SurroundProtocol.T_LATE]
        val authFail = t[SurroundProtocol.T_AUTH_FAIL]
        val clockText = "${if (clockLocked) "Locked" else "Syncing"} (±${t[SurroundProtocol.T_OFFSET_SIGMA_US]} µs)"
        return TelemetrySummary(
            headline = SurroundUi.peerTelemetryCaption(t),
            metrics = listOf(
                TelemetryMetric("Role", SurroundProtocol.roleName(t[SurroundProtocol.T_ROLE].toInt())),
                TelemetryMetric("Epoch", t[SurroundProtocol.T_EPOCH].toString()),
                TelemetryMetric("RTT", rttMs),
                TelemetryMetric("Clock", clockText, if (clockLocked) LedStatus.LIVE else LedStatus.WARNING),
                TelemetryMetric("PLL", pllText, if (pllLocked) LedStatus.LIVE else LedStatus.WARNING),
                TelemetryMetric("Buffer", "${t[SurroundProtocol.T_BUFFER_MS]} ms"),
                TelemetryMetric("Packets", t[SurroundProtocol.T_PKTS].toString()),
                TelemetryMetric("FEC recovered", t[SurroundProtocol.T_FEC_RECOVERED].toString()),
                TelemetryMetric("Lost", lost.toString(), if (lost > 0L) LedStatus.WARNING else LedStatus.IDLE),
                TelemetryMetric("Late", late.toString(), if (late > 0L) LedStatus.WARNING else LedStatus.IDLE),
                TelemetryMetric("Auth failures", authFail.toString(), if (authFail > 0L) LedStatus.ERROR else LedStatus.IDLE),
            ),
            warningHighlight = lost > 0L || !clockLocked || authFail > 0L,
        )
    }

    private fun isPeerSessionState(st: Int): Boolean =
        st == SurroundProtocol.STATE_CONNECTING ||
            st == SurroundProtocol.STATE_AUTHENTICATING ||
            st == SurroundProtocol.STATE_CONNECTED ||
            st == SurroundProtocol.STATE_STREAMING ||
            st == SurroundProtocol.STATE_CALIBRATING

    class Factory(private val bridge: SurroundBridge) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SurroundViewModel(bridge) as T
        }
    }

    companion object {
        const val DEFAULT_DISCOVERY_TIMEOUT_MS = 3500
        const val HOST_RETRY_ACTION_TOKEN = "__SURROUND_HOST_RETRY__"
        const val HOST_VIRTUAL51_TURN_ON_TOKEN = "__SURROUND_VIRTUAL51_ON__"
        const val MIC_DENIED_TOKEN = "__SURROUND_MIC_DENIED__"
        private val ALL_ROLES = listOf(
            SurroundRole.FL,
            SurroundRole.FR,
            SurroundRole.FC,
            SurroundRole.LFE,
            SurroundRole.SL,
            SurroundRole.SR,
        )
    }
}
