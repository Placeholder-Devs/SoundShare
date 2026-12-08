package com.example.soundshare.ui.shell

import android.content.Context
import android.content.SharedPreferences
import androidx.annotation.VisibleForTesting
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
                    val filtered = filterAndDeduplicateNearbyHosts(
                        hosts = result,
                        ownIps = bridge.ownDeviceIps(),
                    )
                    _uiState.update {
                        it.copy(
                            nearbyHosts = filtered,
                            isScanning = false,
                            scanTimedOut = filtered.isEmpty(),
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
            ActiveMode.BINAURAL, ActiveMode.NONE -> ActiveMode.PARTY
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
            ActiveMode.BINAURAL, ActiveMode.NONE -> Unit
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

    fun requestOpenBinaural() {
        dismissHostSheet()
        launchOrConfirmConflict(ActiveMode.BINAURAL, alwaysConflictOnSameMode = false) {
            bridge.openBinaural()
            _activeDestination.value = AppDestination.BINAURAL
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
        _scannerNotice.value = null
        _activeDestination.value = AppDestination.SETTINGS
    }

    fun openActiveSession() {
        val session = _uiState.value.activeSession ?: return
        val dest = session.mode.toDestination()
        if (dest != AppDestination.HOME) {
            _scannerNotice.value = null
            _activeDestination.value = dest
        }
    }

    fun stopActiveSessionFromBar() {
        bridge.stopActiveSessionAsync()
    }

    fun navigateTo(destination: AppDestination) {
        _scannerNotice.value = null
        _activeDestination.value = destination
    }

    @VisibleForTesting
    internal fun filterNearbyHosts(
        hosts: List<NearbyHostItem>,
        ownIps: Set<String> = bridge.ownDeviceIps(),
    ): List<NearbyHostItem> = filterAndDeduplicateNearbyHosts(hosts = hosts, ownIps = ownIps)

    /**
     * System Back from any active session or Settings returns to Home while keeping
     * any active session alive and SessionBar docked.
     */
    fun onSystemBack(): Boolean {
        if (_activeDestination.value != AppDestination.HOME) {
            _scannerNotice.value = null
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
        _scannerNotice.value = null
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

/**
 * Excludes self-hosted IPs, invalid/non-routable IPv4 addresses (blank, 0.*, 127.*,
 * 169.254.*, 192.0.0.*, 255.* / multicast), and deduplicates by `(mode, normalizedIp)`,
 * keeping the best entry per `(mode, normalizedIp)` in first-seen order.
 */
internal fun filterAndDeduplicateNearbyHosts(
    hosts: List<NearbyHostItem>,
    ownIps: Set<String> = emptySet(),
): List<NearbyHostItem> {
    if (hosts.isEmpty()) return emptyList()

    val normalizedOwnIps = ownIps.asSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .flatMap { raw ->
            val canonical = parseDiscoverableIpv4(raw)
            if (canonical != null && canonical != raw) sequenceOf(raw, canonical) else sequenceOf(raw)
        }
        .toSet()

    val deduped = LinkedHashMap<Pair<ActiveMode, String>, NearbyHostItem>(hosts.size)
    for (host in hosts) {
        val rawIp = host.ip.trim()
        val normalizedIp = parseDiscoverableIpv4(rawIp) ?: continue
        if (rawIp in normalizedOwnIps || normalizedIp in normalizedOwnIps) continue

        val candidate = if (host.ip == normalizedIp) host else host.copy(ip = normalizedIp)
        val key = candidate.mode to normalizedIp
        val existing = deduped[key]
        if (existing == null || nearbyHostRank(candidate) > nearbyHostRank(existing)) {
            deduped[key] = candidate
        }
    }
    return deduped.values.toList()
}

private fun parseDiscoverableIpv4(rawIp: String): String? {
    val trimmed = rawIp.trim()
    if (trimmed.isEmpty()) return null
    val parts = trimmed.split('.')
    if (parts.size != 4) return null
    val octets = IntArray(4)
    for (i in 0 until 4) {
        val part = parts[i]
        if (part.isEmpty() || part.length > 3) return null
        var value = 0
        for (ch in part) {
            if (ch !in '0'..'9') return null
            value = value * 10 + (ch - '0')
        }
        if (value > 255) return null
        octets[i] = value
    }
    val o0 = octets[0]
    val o1 = octets[1]
    val o2 = octets[2]
    val excluded = o0 == 0 ||
        o0 == 127 ||
        (o0 == 169 && o1 == 254) ||
        (o0 == 192 && o1 == 0 && o2 == 0) ||
        o0 >= 224
    if (excluded) return null
    return "${octets[0]}.${octets[1]}.${octets[2]}.${octets[3]}"
}

private fun nearbyHostRank(item: NearbyHostItem): Int {
    val compatibleScore = if (item.incompatibility == null) 100 else 0
    val pairingScore = if (item.mode != ActiveMode.SURROUND || item.pairingOpen) 20 else 0
    val nameScore = when {
        item.name.isBlank() -> 0
        isGenericHostName(item.name, item.mode) -> 2
        else -> 5
    }
    val encryptedScore = if (item.isEncrypted) 1 else 0
    return compatibleScore + pairingScore + nameScore + encryptedScore
}

private fun isGenericHostName(rawName: String, mode: ActiveMode): Boolean {
    val normalized = rawName.trim().lowercase()
    if (normalized.isEmpty()) return true
    val genericForMode = when (mode) {
        ActiveMode.PARTY -> setOf("party", "soundshare", "host")
        ActiveMode.SURROUND -> setOf("5.1 surround", "surround", "5.1", "soundshare", "host")
        ActiveMode.DIRECT_SEND -> setOf("direct send", "send", "cast", "soundshare", "host")
        ActiveMode.DIRECT_RECEIVE -> setOf("direct receive", "receive", "soundshare", "host")
        ActiveMode.DIRECT_DUPLEX -> setOf("direct two-way", "two-way", "duplex", "soundshare", "host")
        ActiveMode.BINAURAL, ActiveMode.NONE -> setOf("spatial", "binaural", "soundshare", "host")
    }
    return normalized in genericForMode
}
