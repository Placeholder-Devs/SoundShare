package com.example.soundshare.ui.direct

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import com.example.soundshare.R
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectQualityPreset
import com.example.soundshare.ui.state.DirectReceiveUiState
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.InlineBannerModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class DirectChatMode {
    SEND,
    RECEIVE,
    DUPLEX,
}

/**
 * Bridge contract implemented by the host Activity / service controller in Gate 3.
 * Keeps existing Java MediaProjection, TCP/UDP sockets, and foreground services untouched.
 */
interface DirectBridge {
    fun startCasting(presetIndex: Int)
    fun stopCasting()
    fun toggleSendPlayPause()
    fun retryMediaProjectionConsent()
    fun onSendBannerAction(banner: InlineBannerModel) {}

    fun scanForStreamHost()
    fun startReceiving(hostIp: String)
    fun stopReceiving()
    fun toggleReceivePlayPause()
    fun skipReceivePrev()
    fun skipReceiveNext()

    fun scanForDuplexHost()
    fun startDuplexHost()
    fun joinDuplex(hostIp: String)
    fun stopDuplex()
    fun toggleDuplexPlayPause()
    fun skipDuplexPrev()
    fun skipDuplexNext()

    fun sendChatMessage(mode: DirectChatMode, message: String)
}

object DirectPresets {
    const val DEFAULT_INDEX = 2

    fun fromResources(context: Context): List<DirectQualityPreset> = listOf(
        DirectQualityPreset(
            index = 0,
            name = context.getString(R.string.direct_preset_0_name),
            detail = context.getString(R.string.direct_preset_0_detail),
        ),
        DirectQualityPreset(
            index = 1,
            name = context.getString(R.string.direct_preset_1_name),
            detail = context.getString(R.string.direct_preset_1_detail),
        ),
        DirectQualityPreset(
            index = 2,
            name = context.getString(R.string.direct_preset_2_name),
            detail = context.getString(R.string.direct_preset_2_detail),
        ),
        DirectQualityPreset(
            index = 3,
            name = context.getString(R.string.direct_preset_3_name),
            detail = context.getString(R.string.direct_preset_3_detail),
        ),
        DirectQualityPreset(
            index = 4,
            name = context.getString(R.string.direct_preset_4_name),
            detail = context.getString(R.string.direct_preset_4_detail),
        ),
        DirectQualityPreset(
            index = 5,
            name = context.getString(R.string.direct_preset_5_name),
            detail = context.getString(R.string.direct_preset_5_detail),
        ),
        DirectQualityPreset(
            index = 6,
            name = context.getString(R.string.direct_preset_6_name),
            detail = context.getString(R.string.direct_preset_6_detail),
        ),
    )
}

@Composable
fun rememberDirectPresets(): List<DirectQualityPreset> {
    val items = listOf(
        DirectQualityPreset(
            index = 0,
            name = stringResource(R.string.direct_preset_0_name),
            detail = stringResource(R.string.direct_preset_0_detail),
        ),
        DirectQualityPreset(
            index = 1,
            name = stringResource(R.string.direct_preset_1_name),
            detail = stringResource(R.string.direct_preset_1_detail),
        ),
        DirectQualityPreset(
            index = 2,
            name = stringResource(R.string.direct_preset_2_name),
            detail = stringResource(R.string.direct_preset_2_detail),
        ),
        DirectQualityPreset(
            index = 3,
            name = stringResource(R.string.direct_preset_3_name),
            detail = stringResource(R.string.direct_preset_3_detail),
        ),
        DirectQualityPreset(
            index = 4,
            name = stringResource(R.string.direct_preset_4_name),
            detail = stringResource(R.string.direct_preset_4_detail),
        ),
        DirectQualityPreset(
            index = 5,
            name = stringResource(R.string.direct_preset_5_name),
            detail = stringResource(R.string.direct_preset_5_detail),
        ),
        DirectQualityPreset(
            index = 6,
            name = stringResource(R.string.direct_preset_6_name),
            detail = stringResource(R.string.direct_preset_6_detail),
        ),
    )
    return remember(items) { items }
}

/**
 * Coordinates Direct Send, Direct Receive, and Direct Two-Way UI states over [DirectBridge].
 */
class DirectViewModel(
    private var bridge: DirectBridge? = null,
) : ViewModel() {

    private val _sendState = MutableStateFlow<DirectSendUiState>(DirectSendUiState.Idle())
    val sendState: StateFlow<DirectSendUiState> = _sendState.asStateFlow()

    private val _receiveState = MutableStateFlow<DirectReceiveUiState>(DirectReceiveUiState.Idle())
    val receiveState: StateFlow<DirectReceiveUiState> = _receiveState.asStateFlow()

    private val _duplexState = MutableStateFlow<DirectDuplexUiState>(DirectDuplexUiState.Idle())
    val duplexState: StateFlow<DirectDuplexUiState> = _duplexState.asStateFlow()

    fun attachBridge(bridge: DirectBridge?) {
        this.bridge = bridge
    }

    fun updateSendState(state: DirectSendUiState) {
        _sendState.value = state
    }

    fun updateReceiveState(state: DirectReceiveUiState) {
        _receiveState.value = state
    }

    fun updateDuplexState(state: DirectDuplexUiState) {
        _duplexState.value = state
    }

    // ---- Send Actions ----

    fun selectQualityPreset(presetIndex: Int) {
        _sendState.update { current ->
            if (current is DirectSendUiState.Idle) {
                current.copy(selectedPresetIndex = presetIndex)
            } else {
                current
            }
        }
    }

    fun startCasting() {
        val current = _sendState.value
        val presetIdx = (current as? DirectSendUiState.Idle)?.selectedPresetIndex
            ?: DirectPresets.DEFAULT_INDEX
        bridge?.startCasting(presetIdx)
    }

    fun stopCasting() {
        bridge?.stopCasting()
    }

    fun toggleSendPlayPause() {
        bridge?.toggleSendPlayPause()
    }

    fun retrySendConsent() {
        bridge?.retryMediaProjectionConsent()
    }

    fun dismissSendConsentError() {
        _sendState.update { current ->
            if (current is DirectSendUiState.Idle) current.copy(consentError = null) else current
        }
    }

    fun dismissSendBanner(banner: InlineBannerModel) {
        _sendState.update { current ->
            if (current is DirectSendUiState.Live) {
                current.copy(banners = current.banners.filterNot { it == banner })
            } else {
                current
            }
        }
    }

    fun triggerSendBannerAction(banner: InlineBannerModel) {
        bridge?.onSendBannerAction(banner)
    }

    // ---- Receive Actions ----

    fun updateReceiveHostIp(rawInput: String) {
        val sanitized = sanitizeIpv4Input(rawInput)
        _receiveState.update { current ->
            if (current is DirectReceiveUiState.Idle) {
                current.copy(hostIpInput = sanitized, errorBanner = null)
            } else {
                current
            }
        }
    }

    fun scanForStreamHost() {
        _receiveState.update { current ->
            if (current is DirectReceiveUiState.Idle) {
                current.copy(isScanning = true, scanTimedOut = false, errorBanner = null)
            } else {
                current
            }
        }
        bridge?.scanForStreamHost()
    }

    fun startReceiving() {
        val ip = (_receiveState.value as? DirectReceiveUiState.Idle)?.hostIpInput?.trim().orEmpty()
        if (ip.isNotEmpty()) {
            bridge?.startReceiving(ip)
        }
    }

    fun stopReceiving() {
        bridge?.stopReceiving()
    }

    fun toggleReceivePlayPause() {
        bridge?.toggleReceivePlayPause()
    }

    fun skipReceivePrev() {
        bridge?.skipReceivePrev()
    }

    fun skipReceiveNext() {
        bridge?.skipReceiveNext()
    }

    fun dismissReceiveErrorBanner() {
        _receiveState.update { current ->
            when (current) {
                is DirectReceiveUiState.Idle -> current.copy(errorBanner = null)
                is DirectReceiveUiState.Live -> current.copy(errorBanner = null)
            }
        }
    }

    // ---- Duplex Actions ----

    fun updateDuplexHostIp(rawInput: String) {
        val sanitized = sanitizeIpv4Input(rawInput)
        _duplexState.update { current ->
            if (current is DirectDuplexUiState.Idle) {
                current.copy(hostIpInput = sanitized, errorBanner = null)
            } else {
                current
            }
        }
    }

    fun scanForDuplexHost() {
        _duplexState.update { current ->
            if (current is DirectDuplexUiState.Idle) {
                current.copy(isScanning = true, scanTimedOut = false, errorBanner = null)
            } else {
                current
            }
        }
        bridge?.scanForDuplexHost()
    }

    fun startDuplexHost() {
        bridge?.startDuplexHost()
    }

    fun joinDuplex() {
        val ip = (_duplexState.value as? DirectDuplexUiState.Idle)?.hostIpInput?.trim().orEmpty()
        if (ip.isNotEmpty()) {
            bridge?.joinDuplex(ip)
        }
    }

    fun stopDuplex() {
        bridge?.stopDuplex()
    }

    fun toggleDuplexPlayPause() {
        bridge?.toggleDuplexPlayPause()
    }

    fun skipDuplexPrev() {
        bridge?.skipDuplexPrev()
    }

    fun skipDuplexNext() {
        bridge?.skipDuplexNext()
    }

    fun dismissDuplexErrorBanner() {
        _duplexState.update { current ->
            when (current) {
                is DirectDuplexUiState.Idle -> current.copy(errorBanner = null)
                is DirectDuplexUiState.Live -> current.copy(errorBanner = null)
            }
        }
    }

    // ---- Room Chat Actions ----

    fun sendChatMessage(mode: DirectChatMode, message: String) {
        val trimmed = message.trim()
        if (trimmed.isNotEmpty()) {
            bridge?.sendChatMessage(mode, trimmed)
        }
    }

    fun markChatRead(mode: DirectChatMode) {
        when (mode) {
            DirectChatMode.SEND -> _sendState.update { current ->
                if (current is DirectSendUiState.Live) current.copy(unreadChatCount = 0) else current
            }
            DirectChatMode.RECEIVE -> _receiveState.update { current ->
                if (current is DirectReceiveUiState.Live) current.copy(unreadChatCount = 0) else current
            }
            DirectChatMode.DUPLEX -> _duplexState.update { current ->
                if (current is DirectDuplexUiState.Live) current.copy(unreadChatCount = 0) else current
            }
        }
    }

    internal companion object {
        fun sanitizeIpv4Input(raw: String): String =
            raw.filter { it.isDigit() || it == '.' }.take(15)
    }
}
