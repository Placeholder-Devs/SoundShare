package com.example.soundshare.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.SettingsUiState
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class SettingsRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun collapsedAdvanced_darkRightHand_1x() {
        renderAndCapture(
            snapshotName = "settings_collapsed_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            state = sampleState(advancedExpanded = false, batteryExempt = true),
            activeSession = SessionBarModel(
                mode = ActiveMode.SURROUND,
                title = "5.1 Surround",
                statusLine = "Hosting · 3 speakers active",
                ledStatus = LedStatus.LIVE,
                connectedCount = 3,
            ),
        )
    }

    @Test
    fun collapsedAdvanced_darkLeftHand_2x() {
        renderAndCapture(
            snapshotName = "settings_collapsed_dark_left_2x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = true,
            fontScale = 2.0f,
            state = sampleState(
                advancedExpanded = false,
                batteryExempt = true,
                leftHanded = true,
            ),
        )
    }

    @Test
    fun collapsedAdvanced_lightRightHand_1x() {
        renderAndCapture(
            snapshotName = "settings_collapsed_light_right_1x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = false,
            fontScale = 1.0f,
            state = sampleState(
                advancedExpanded = false,
                batteryExempt = true,
                themeMode = SoundShareThemeMode.LIGHT,
            ),
        )
    }

    @Test
    fun collapsedAdvanced_lightLeftHand_2x() {
        renderAndCapture(
            snapshotName = "settings_collapsed_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
            state = sampleState(
                advancedExpanded = false,
                batteryExempt = true,
                leftHanded = true,
                themeMode = SoundShareThemeMode.LIGHT,
            ),
        )
    }

    @Test
    fun batteryRestricted_darkRightHand_1x() {
        renderAndCapture(
            snapshotName = "settings_battery_restricted_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            state = sampleState(advancedExpanded = false, batteryExempt = false),
            scrollToTag = "battery_optimization_section",
        )
    }

    @Test
    fun batteryRestricted_lightLeftHand_2x() {
        renderAndCapture(
            snapshotName = "settings_battery_restricted_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
            state = sampleState(
                advancedExpanded = false,
                batteryExempt = false,
                leftHanded = true,
                themeMode = SoundShareThemeMode.LIGHT,
            ),
            scrollToTag = "battery_optimization_section",
        )
    }

    @Test
    fun expandedAdvanced_darkRightHand_1x() {
        renderAndCapture(
            snapshotName = "settings_advanced_expanded_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            state = sampleState(advancedExpanded = true, batteryExempt = true),
            scrollToTag = "advanced_header",
        )
    }

    @Test
    fun expandedAdvancedPortError_darkRightHand_1x() {
        renderAndCapture(
            snapshotName = "settings_advanced_port_error_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            state = sampleState(
                advancedExpanded = true,
                batteryExempt = true,
                customPortText = "5012",
                customPortError = PORT_ERROR_TEXT,
            ),
            scrollToTag = "custom_port_section",
        )
    }

    @Test
    fun expandedAdvancedPortError_lightLeftHand_2x() {
        renderAndCapture(
            snapshotName = "settings_advanced_port_error_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
            state = sampleState(
                advancedExpanded = true,
                batteryExempt = true,
                leftHanded = true,
                themeMode = SoundShareThemeMode.LIGHT,
                customPortText = "5003",
                customPortError = PORT_ERROR_TEXT,
            ),
            scrollToTag = "custom_port_section",
        )
    }

    @Test
    fun advancedSection_expandsOnClick() {
        var expanded = false
        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(),
                reducedMotion = true,
            ) {
                SettingsScreenContent(
                    state = sampleState(advancedExpanded = false, batteryExempt = true),
                    callbacks = SettingsCallbacks(
                        onToggleAdvanced = { expanded = !expanded },
                    ),
                    onBack = {},
                )
            }
        }
        composeRule.onNodeWithTag("advanced_header").performScrollTo().performClick()
        assert(expanded)
        composeRule.onNodeWithText("Fetch lyrics online").assertIsDisplayed()
    }

    private fun renderAndCapture(
        snapshotName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        state: SettingsScreenUiState,
        activeSession: SessionBarModel? = null,
        scrollToTag: String? = null,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale),
            ) {
                SoundShareTheme(
                    themeMode = themeMode,
                    ergonomics = SoundShareErgonomics(
                        isLeftHanded = leftHanded,
                        reachMode = state.settings.reachMode,
                    ),
                    reducedMotion = true,
                ) {
                    SettingsScreenContent(
                        state = state,
                        callbacks = SettingsCallbacks(),
                        onBack = {},
                        activeSession = activeSession,
                    )
                }
            }
        }

        if (scrollToTag != null) {
            composeRule.onNodeWithTag(scrollToTag).performScrollTo()
            composeRule.waitForIdle()
        }

        composeRule.onNode(isRoot()).captureRoboImage(
            filePath = "src/test/snapshots/$snapshotName",
        )
    }

    private fun sampleState(
        advancedExpanded: Boolean,
        batteryExempt: Boolean,
        leftHanded: Boolean = false,
        themeMode: SoundShareThemeMode = SoundShareThemeMode.DARK,
        customPortText: String = "5000",
        customPortError: String? = null,
    ): SettingsScreenUiState = SettingsScreenUiState(
        settings = SettingsUiState(
            clientName = "Living Room Phone",
            isLeftHanded = leftHanded,
            reachMode = true,
            themeMode = themeMode,
            hapticFeedback = true,
            keepScreenOn = false,
            batteryExempt = batteryExempt,
            batteryTip = "Settings → Apps → SoundShare → Battery → Unrestricted (or \"Don't optimise\").",
            onlineLyricsEnabled = false,
            bufferIndex = 0,
            bufferLabel = "Auto",
            autoPauseOnHeadset = true,
            perfModeIndex = 0,
            perfModeLabel = "Low latency",
            audioGainIndex = 0,
            audioGainLabel = "0 dB (Flat)",
            channelModeIndex = 0,
            channelModeLabel = "Stereo (L/R)",
            tcpNoDelay = true,
            socketMultiplier = 4,
            connTimeoutSeconds = 3,
            customPortText = customPortText,
            customPortError = customPortError,
            autoReconnect = true,
            wakeLockEnabled = true,
            deviceModel = "Google Pixel 8 (Android 14)",
            audioCapabilities = "Playback: up to 32-bit float / 192 kHz (if the device supports it). Capture: system audio via MediaProjection, may be limited to 48 kHz / 16-bit.",
            appVersionText = "Version 1.0 (build 1), Android SDK 34\nNative audio engine: available",
        ),
        defaultQualityPresetIndex = 2,
        advancedExpanded = advancedExpanded,
    )

    private companion object {
        const val PORT_ERROR_TEXT =
            "Use 1025–65535. Ports 5001–5007 and 5010–5015 are reserved by SoundShare (ping, chat, duplex, discovery, 5.1 surround, file share sync). Default: 5000."
    }
}
