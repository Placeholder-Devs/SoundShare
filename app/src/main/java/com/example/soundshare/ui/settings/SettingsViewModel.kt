package com.example.soundshare.ui.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.soundshare.SettingsFragment
import com.example.soundshare.ui.state.SettingsUiState
import com.example.soundshare.ui.theme.SoundShareThemeMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

data class SettingsScreenUiState(
    val settings: SettingsUiState = SettingsUiState(),
    val defaultQualityPresetIndex: Int = SettingsRepository.DEFAULT_QUALITY_PRESET_INDEX,
    val advancedExpanded: Boolean = false,
    val qualitySelectorExpanded: Boolean = false,
    val showResetConfirmDialog: Boolean = false,
    val resetFeedbackVisible: Boolean = false,
)

class SettingsViewModel(
    private val repository: SettingsRepository,
    private val ownsRepository: Boolean = false,
) : ViewModel() {

    private data class EphemeralUiState(
        val advancedExpanded: Boolean = false,
        val qualitySelectorExpanded: Boolean = false,
        val showResetConfirmDialog: Boolean = false,
        val resetFeedbackVisible: Boolean = false,
    )

    private val ephemeral = MutableStateFlow(EphemeralUiState())

    val uiState: StateFlow<SettingsScreenUiState> = combine(
        repository.snapshot,
        ephemeral,
    ) { snapshot, ui ->
        SettingsScreenUiState(
            settings = snapshot.settings,
            defaultQualityPresetIndex = snapshot.defaultQualityPresetIndex,
            advancedExpanded = ui.advancedExpanded,
            qualitySelectorExpanded = ui.qualitySelectorExpanded,
            showResetConfirmDialog = ui.showResetConfirmDialog,
            resetFeedbackVisible = ui.resetFeedbackVisible,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsScreenUiState(
            settings = repository.snapshot.value.settings,
            defaultQualityPresetIndex = repository.snapshot.value.defaultQualityPresetIndex,
        ),
    )

    fun refreshDiagnostics() {
        repository.refreshFromPlatform()
    }

    fun onClientNameChanged(name: String) {
        clearResetFeedback()
        repository.updateClientName(name)
    }

    fun onLeftHandedChanged(isLeftHanded: Boolean) {
        clearResetFeedback()
        repository.updateHandedness(isLeftHanded)
    }

    fun onReachModeChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateReachMode(enabled)
    }

    fun onThemeModeChanged(mode: SoundShareThemeMode) {
        clearResetFeedback()
        repository.updateThemeMode(mode)
    }

    fun onHapticFeedbackChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateHapticFeedback(enabled)
    }

    fun onKeepScreenOnChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateKeepScreenOn(enabled)
    }

    fun onOnlineLyricsChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateOnlineLyricsEnabled(enabled)
    }

    fun onBufferIndexChanged(index: Int) {
        clearResetFeedback()
        repository.updateBufferIndex(index)
    }

    fun onDefaultQualityPresetChanged(presetIndex: Int) {
        clearResetFeedback()
        repository.updateDefaultQualityPreset(presetIndex)
        ephemeral.update { it.copy(qualitySelectorExpanded = false) }
    }

    fun onToggleQualitySelector() {
        ephemeral.update { it.copy(qualitySelectorExpanded = !it.qualitySelectorExpanded) }
    }

    fun onAutoPauseHeadsetChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateAutoPauseOnHeadset(enabled)
    }

    fun onToggleAdvanced() {
        ephemeral.update { it.copy(advancedExpanded = !it.advancedExpanded) }
    }

    fun onPerfModeChanged(index: Int) {
        clearResetFeedback()
        repository.updatePerfMode(index)
    }

    fun onAudioGainChanged(index: Int) {
        clearResetFeedback()
        repository.updateAudioGain(index)
    }

    fun onChannelModeChanged(index: Int) {
        clearResetFeedback()
        repository.updateChannelMode(index)
    }

    fun onTcpNoDelayChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateTcpNoDelay(enabled)
    }

    fun onSocketMultiplierChanged(multiplier: Int) {
        clearResetFeedback()
        repository.updateSocketMultiplier(multiplier)
    }

    fun onConnTimeoutSecondsChanged(seconds: Int) {
        clearResetFeedback()
        repository.updateConnTimeoutSeconds(seconds)
    }

    fun onCustomPortTextChanged(text: String) {
        clearResetFeedback()
        repository.updateCustomPortText(text)
    }

    fun onAutoReconnectChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateAutoReconnect(enabled)
    }

    fun onWakeLockChanged(enabled: Boolean) {
        clearResetFeedback()
        repository.updateWakeLockEnabled(enabled)
    }

    fun onOpenBatterySettings(context: Context): Boolean =
        repository.openBatterySettings(context)

    fun onRequestReset() {
        ephemeral.update { it.copy(showResetConfirmDialog = true) }
    }

    fun onDismissResetDialog() {
        ephemeral.update { it.copy(showResetConfirmDialog = false) }
    }

    fun onConfirmReset() {
        repository.resetToDefaults()
        ephemeral.update {
            it.copy(
                showResetConfirmDialog = false,
                resetFeedbackVisible = true,
                qualitySelectorExpanded = false,
            )
        }
    }

    fun onDismissResetFeedback() {
        clearResetFeedback()
    }

    private fun clearResetFeedback() {
        if (ephemeral.value.resetFeedbackVisible) {
            ephemeral.update { it.copy(resetFeedbackVisible = false) }
        }
    }

    override fun onCleared() {
        if (ownsRepository) {
            repository.release()
        }
    }

    companion object {
        fun factory(
            context: Context,
            listener: SettingsFragment.OnSettingsChangedListener? = null,
        ): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                val repo = SettingsRepository(context.applicationContext, listener)
                return SettingsViewModel(repo, ownsRepository = true) as T
            }
        }
    }
}
