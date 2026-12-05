package com.example.soundshare.ui.surround

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.ui.settings.SettingsRepository
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme

/**
 * Standalone Compose bridge for [com.example.soundshare.surround.SurroundActivity]
 * (launched when tapping the Surround foreground service notification).
 */
class SurroundActivityComposeHost(
    private val activity: ComponentActivity,
) {
    private val settingsRepository = SettingsRepository(activity.applicationContext, null)
    private val settingsViewModel = SettingsViewModelAccessor(settingsRepository)
    private val surroundBridge = ServiceSurroundBridge(activity.applicationContext)
    private val surroundViewModel = SurroundViewModel(surroundBridge)

    fun createContentView(): ComposeView = ComposeView(activity).apply {
        setContent {
            val snapshot by settingsViewModel.snapshot.collectAsStateWithLifecycle()
            SoundShareTheme(
                themeMode = snapshot.settings.themeMode,
                ergonomics = SoundShareErgonomics(
                    isLeftHanded = snapshot.settings.isLeftHanded,
                    reachMode = snapshot.settings.reachMode,
                ),
            ) {
                SurroundScreen(
                    viewModel = surroundViewModel,
                    onBack = { activity.finish() },
                    hapticEnabled = snapshot.settings.hapticFeedback,
                )
            }
        }
    }

    fun dispose() {
        surroundBridge.unbind()
        settingsRepository.release()
    }

    private class SettingsViewModelAccessor(repository: SettingsRepository) {
        val snapshot = repository.snapshot
    }
}
