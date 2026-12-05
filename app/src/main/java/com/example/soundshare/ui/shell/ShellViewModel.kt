package com.example.soundshare.ui.shell

import android.content.Context
import android.content.SharedPreferences
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.soundshare.ui.components.JoinUriPayload
import com.example.soundshare.ui.components.parseJoinUri
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.ModeConflictDialogModel
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class EnterCodePrefill(
    val mode: ActiveMode = ActiveMode.PARTY,
    val hostIp: String = "",
)

/**
 * Coordinates top-level navigation, Home discovery state, mutual-exclusion conflicts,
 * QR/deep-link routing, and SharedPreferences-backed ergonomics/theme preferences.
 */
class ShellViewModel(
    private val prefs: SharedPreferences,
    private val bridge: ShellBridge,
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        HomeUiState.Ready(
            showHandednessPrompt = !prefs.getBoolean(KEY_UI_HANDEDNESS_PROMPTED, false),
            activeSession = bridge.activeSession.value,
        ),
    )
    val uiState: StateFlow<HomeUiState.Ready> = _uiState.asStateFlow()

    private val _activeDestination = MutableStateFlow(AppDestination.HOME)
    val activeDestination: StateFlow<AppDestination> = _activeDestination.asStateFlow()

    private val _ergonomics = MutableStateFlow(readErgonomics(prefs))
    val ergonomics: StateFlow<SoundShareErgonomics> = _ergonomics.asStateFlow()

    private val _themeMode = MutableStateFlow(readThemeMode(prefs))
    val themeMode: StateFlow<SoundShareThemeMode> = _themeMode.asStateFlow()

    private val _discoveryError = MutableStateFlow<String?>(null)
    val discoveryError: StateFlow<String?> = _discoveryError.asStateFlow()

    private val _scannerNotice = MutableStateFlow<String?>(null)
    val scannerNotice: StateFlow<String?> = _scannerNotice.asStateFlow()

    private val _showHostSheet = MutableStateFlow(false)
    val showHostSheet: StateFlow<Boolean> = _showHostSheet.asStateFlow()

    private val _enterCodePrefill = MutableStateFlow<EnterCodePrefill?>(null)
    val enterCodePrefill: StateFlow<EnterCodePrefill?> = _enterCodePrefill.asStateFlow()

    private var scanJob: Job? = null
    private var conflictJob: Job? = null
    private var pendingModeAction: (() -> Unit)? = null

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
        when (key) {
            KEY_UI_HANDEDNESS, KEY_UI_REACH_MODE -> _ergonomics.value = readErgonomics(sp)
            KEY_UI_THEME_MODE -> _themeMode.value = readThemeMode(sp)
            KEY_UI_HANDEDNESS_PROMPTED -> {
                val prompted = sp.getBoolean(KEY_UI_HANDEDNESS_PROMPTED, false)
                _uiState.update { it.copy(showHandednessPrompt = !prompted) }
            }
        }
    }

    init {
        prefs.registerOnSharedPreferenceChangeListener(prefListener)
        viewModelScope.launch {
            bridge.activeSession.collect { session ->
                _uiState.update { it.copy(activeSession = session) }
            }
        }
    }

    override fun onCleared() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onCleared()
    }

    fun chooseHandedness(isLeftHanded: Boolean) {
        prefs.edit()
            .putString(KEY_UI_HANDEDNESS, if (isLeftHanded) HANDEDNESS_LEFT else HANDEDNESS_RIGHT)
            .putBoolean(KEY_UI_HANDEDNESS_PROMPTED, true)
            .apply()
        _ergonomics.value = readErgonomics(prefs)
        _uiState.update { it.copy(showHandednessPrompt = false) }
    }

    fun skipHandednessPrompt() {
        prefs.edit()
            .putBoolean(KEY_UI_HANDEDNESS_PROMPTED, true)
            .apply()
        _uiState.update { it.copy(showHandednessPrompt = false) }
    }

    fun refreshNearbyHosts() {
        scanJob?.cancel()
        _discoveryError.value = null
        _uiState.update { it.copy(isScanning = true, scanTimedOut = false) }
        scanJob = viewModelScope.launch {
            try {
                val result = withTimeoutOrNull(SoundShareMotion.DISCOVERY_SHIMMER_MAX_MS) {
                    bridge.scanNearbyHosts()
                }
                if (result == null) {
                    _uiState.update {
                        it.copy(
                            isScanning = false,
                            scanTimedOut = true,
                        )
                    }
                } else {
                    _uiState.update {
                        it.copy(
                            nearbyHosts = result,
                            isScanning = false,
                            scanTimedOut = result.isEmpty(),
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _discoveryError.value = t.message?.takeIf { it.isNotBlank() }
                _uiState.update { it.copy(isScanning = false, scanTimedOut = false) }
            }
        }
    }

    fun openHostSheet() {
        _showHostSheet.value = true
    }

    fun dismissHostSheet() {
        _showHostSheet.value = false
    }

    fun openEnterCodeSheet(
        mode: ActiveMode = ActiveMode.PARTY,
        hostIp: String = "",
    ) {
        val normalizedMode = when (mode) {
            ActiveMode.PARTY,
            ActiveMode.SURROUND,
            ActiveMode.DIRECT_RECEIVE,
            ActiveMode.DIRECT_DUPLEX,
            -> mode
            ActiveMode.DIRECT_SEND -> ActiveMode.DIRECT_RECEIVE
            ActiveMode.NONE -> ActiveMode.PARTY
        }
        _enterCodePrefill.value = EnterCodePrefill(mode = normalizedMode, hostIp = hostIp)
    }

    fun dismissEnterCodeSheet() {
        _enterCodePrefill.value = null
    }

    fun onNearbyHostClicked(host: NearbyHostItem) {
        if (host.incompatibility != null) return
        when (host.mode) {
            ActiveMode.PARTY, ActiveMode.SURROUND -> {
                if (!host.pairingOpen && host.mode == ActiveMode.SURROUND) return
                openEnterCodeSheet(mode = host.mode, hostIp = host.ip)
            }
            ActiveMode.DIRECT_SEND, ActiveMode.DIRECT_RECEIVE -> {
                requestJoinDirectReceive(host.ip)
            }
            ActiveMode.DIRECT_DUPLEX -> {
                requestJoinDirectDuplex(host.ip)
            }
            ActiveMode.NONE -> Unit
        }
    }

    fun requestHostParty() {
        dismissHostSheet()
        launchOrConfirmConflict(ActiveMode.PARTY, alwaysConflictOnSameMode = false) {
            bridge.startPartyHost()
            _activeDestination.value = AppDestination.PARTY
        }
    }

    fun requestHostSurround() {
        dismissHostSheet()
        launchOrConfirmConflict(ActiveMode.SURROUND, alwaysConflictOnSameMode = false) {
            bridge.startSurroundHost()
            _activeDestination.value = AppDestination.SURROUND
        }
    }

    fun requestHostDirectSend() {
        dismissHostSheet()
        launchOrConfirmConflict(ActiveMode.DIRECT_SEND, alwaysConflictOnSameMode = false) {
            bridge.startDirectSend()
            _activeDestination.value = AppDestination.DIRECT_SEND
        }
    }

    fun requestHostDirectDuplex() {
        dismissHostSheet()
        launchOrConfirmConflict(ActiveMode.DIRECT_DUPLEX, alwaysConflictOnSameMode = false) {
            bridge.openDirectDuplex(null)
            _activeDestination.value = AppDestination.DIRECT_DUPLEX
        }
    }

    fun requestJoinParty(hostIp: String, code6: String) {
        dismissEnterCodeSheet()
        launchOrConfirmConflict(ActiveMode.PARTY, alwaysConflictOnSameMode = true) {
            bridge.joinParty(hostIp.trim(), code6.trim())
            _activeDestination.value = AppDestination.PARTY
        }
    }

    fun requestJoinSurround(hostIp: String, code6: String) {
        dismissEnterCodeSheet()
        launchOrConfirmConflict(ActiveMode.SURROUND, alwaysConflictOnSameMode = true) {
            bridge.joinSurround(hostIp.trim(), code6.trim())
            _activeDestination.value = AppDestination.SURROUND
        }
    }

    fun requestJoinDirectReceive(hostIp: String) {
        dismissEnterCodeSheet()
        launchOrConfirmConflict(ActiveMode.DIRECT_RECEIVE, alwaysConflictOnSameMode = true) {
            bridge.joinDirectReceive(hostIp.trim())
            _activeDestination.value = AppDestination.DIRECT_RECEIVE
        }
    }

    fun requestJoinDirectDuplex(hostIp: String) {
        dismissEnterCodeSheet()
        launchOrConfirmConflict(ActiveMode.DIRECT_DUPLEX, alwaysConflictOnSameMode = true) {
            bridge.openDirectDuplex(hostIp.trim())
            _activeDestination.value = AppDestination.DIRECT_DUPLEX
        }
    }

    fun handleJoinUri(rawUri: String?): Boolean {
        val payload: JoinUriPayload = parseJoinUri(rawUri) ?: return false
        when (payload.mode) {
            "party" -> requestJoinParty(payload.hostIpv4, payload.code6)
            "surround" -> requestJoinSurround(payload.hostIpv4, payload.code6)
            else -> return false
        }
        _scannerNotice.value = null
        return true
    }

    fun reportScannerNotice(message: String?) {
        _scannerNotice.value = message
    }

    fun clearScannerNotice() {
        _scannerNotice.value = null
    }

    fun confirmModeConflict() {
        val currentDialog = _uiState.value.conflictDialog ?: return
        if (currentDialog.isStopping) return
        val action = pendingModeAction ?: return
        _uiState.update {
            it.copy(conflictDialog = currentDialog.copy(isStopping = true))
        }
        conflictJob?.cancel()
        conflictJob = viewModelScope.launch {
            val stopped = try {
                bridge.stopActiveSession()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            _uiState.update { it.copy(conflictDialog = null) }
            if (stopped) {
                pendingModeAction = null
                action()
            } else {
                pendingModeAction = null
            }
        }
    }

    fun dismissModeConflict() {
        conflictJob?.cancel()
        pendingModeAction = null
        _uiState.update { it.copy(conflictDialog = null) }
    }

    fun openSettings() {
        _activeDestination.value = AppDestination.SETTINGS
    }

    fun openActiveSession() {
        val session = _uiState.value.activeSession ?: return
        val dest = session.mode.toDestination()
        if (dest != AppDestination.HOME) {
            _activeDestination.value = dest
        }
    }

    fun stopActiveSessionFromBar() {
        bridge.stopActiveSessionAsync()
    }

    fun navigateTo(destination: AppDestination) {
        _activeDestination.value = destination
    }

    /**
     * System Back from any active session or Settings returns to Home while keeping
     * any active session alive and SessionBar docked.
     */
    fun onSystemBack(): Boolean {
        if (_activeDestination.value != AppDestination.HOME) {
            _activeDestination.value = AppDestination.HOME
            return true
        }
        return false
    }

    private fun launchOrConfirmConflict(
        requestedMode: ActiveMode,
        alwaysConflictOnSameMode: Boolean,
        action: () -> Unit,
    ) {
        val current = _uiState.value.activeSession
        if (current == null || current.mode == ActiveMode.NONE) {
            action()
            return
        }
        if (current.mode == requestedMode && !alwaysConflictOnSameMode) {
            _activeDestination.value = requestedMode.toDestination()
            return
        }
        pendingModeAction = action
        _uiState.update {
            it.copy(
                conflictDialog = ModeConflictDialogModel(
                    activeMode = current.mode,
                    requestedMode = requestedMode,
                    isStopping = false,
                ),
            )
        }
    }

    companion object {
        const val PREFS_NAME = "soundshare_settings"
        const val KEY_UI_HANDEDNESS = "ui_handedness"
        const val KEY_UI_REACH_MODE = "ui_reach_mode"
        const val KEY_UI_THEME_MODE = "ui_theme_mode"
        const val KEY_UI_HANDEDNESS_PROMPTED = "ui_handedness_prompted"

        const val HANDEDNESS_RIGHT = "right"
        const val HANDEDNESS_LEFT = "left"

        const val THEME_SYSTEM = "system"
        const val THEME_LIGHT = "light"
        const val THEME_DARK = "dark"

        fun readErgonomics(prefs: SharedPreferences): SoundShareErgonomics {
            val handedness = prefs.getString(KEY_UI_HANDEDNESS, HANDEDNESS_RIGHT)
            val reachMode = prefs.getBoolean(KEY_UI_REACH_MODE, true)
            return SoundShareErgonomics(
                isLeftHanded = handedness == HANDEDNESS_LEFT,
                reachMode = reachMode,
            )
        }

        fun readThemeMode(prefs: SharedPreferences): SoundShareThemeMode {
            return when (prefs.getString(KEY_UI_THEME_MODE, THEME_SYSTEM)) {
                THEME_LIGHT -> SoundShareThemeMode.LIGHT
                THEME_DARK -> SoundShareThemeMode.DARK
                else -> SoundShareThemeMode.SYSTEM
            }
        }

        fun factory(
            context: Context,
            bridge: ShellBridge,
        ): ViewModelProvider.Factory {
            val appPrefs = context.applicationContext.getSharedPreferences(
                PREFS_NAME,
                Context.MODE_PRIVATE,
            )
            return object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ShellViewModel(appPrefs, bridge) as T
                }
            }
        }
    }
}
