package com.example.soundshare.ui.direct

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DirectChatMessage
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectQualityPreset
import com.example.soundshare.ui.state.DirectReceiveUiState
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens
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
class DirectRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    // ---- Send Idle ----
    @Test fun sendIdle_darkRight1x() = captureSendIdle(SoundShareThemeMode.DARK, false, 1.0f, "direct_send_idle_dark_right_1x.png")
    @Test fun sendIdle_darkRight2x() = captureSendIdle(SoundShareThemeMode.DARK, false, 2.0f, "direct_send_idle_dark_right_2x.png")
    @Test fun sendIdle_darkLeft1x() = captureSendIdle(SoundShareThemeMode.DARK, true, 1.0f, "direct_send_idle_dark_left_1x.png")
    @Test fun sendIdle_darkLeft2x() = captureSendIdle(SoundShareThemeMode.DARK, true, 2.0f, "direct_send_idle_dark_left_2x.png")
    @Test fun sendIdle_lightRight1x() = captureSendIdle(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_send_idle_light_right_1x.png")
    @Test fun sendIdle_lightRight2x() = captureSendIdle(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_send_idle_light_right_2x.png")
    @Test fun sendIdle_lightLeft1x() = captureSendIdle(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_send_idle_light_left_1x.png")
    @Test fun sendIdle_lightLeft2x() = captureSendIdle(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_send_idle_light_left_2x.png")

    // ---- Send ConsentError ----
    @Test fun sendConsentError_darkRight1x() = captureSendConsentError(SoundShareThemeMode.DARK, false, 1.0f, "direct_send_consent_error_dark_right_1x.png")
    @Test fun sendConsentError_darkRight2x() = captureSendConsentError(SoundShareThemeMode.DARK, false, 2.0f, "direct_send_consent_error_dark_right_2x.png")
    @Test fun sendConsentError_darkLeft1x() = captureSendConsentError(SoundShareThemeMode.DARK, true, 1.0f, "direct_send_consent_error_dark_left_1x.png")
    @Test fun sendConsentError_darkLeft2x() = captureSendConsentError(SoundShareThemeMode.DARK, true, 2.0f, "direct_send_consent_error_dark_left_2x.png")
    @Test fun sendConsentError_lightRight1x() = captureSendConsentError(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_send_consent_error_light_right_1x.png")
    @Test fun sendConsentError_lightRight2x() = captureSendConsentError(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_send_consent_error_light_right_2x.png")
    @Test fun sendConsentError_lightLeft1x() = captureSendConsentError(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_send_consent_error_light_left_1x.png")
    @Test fun sendConsentError_lightLeft2x() = captureSendConsentError(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_send_consent_error_light_left_2x.png")

    // ---- Send Live ----
    @Test fun sendLive_darkRight1x() = captureSendLive(SoundShareThemeMode.DARK, false, 1.0f, "direct_send_live_dark_right_1x.png")
    @Test fun sendLive_darkRight2x() = captureSendLive(SoundShareThemeMode.DARK, false, 2.0f, "direct_send_live_dark_right_2x.png")
    @Test fun sendLive_darkLeft1x() = captureSendLive(SoundShareThemeMode.DARK, true, 1.0f, "direct_send_live_dark_left_1x.png")
    @Test fun sendLive_darkLeft2x() = captureSendLive(SoundShareThemeMode.DARK, true, 2.0f, "direct_send_live_dark_left_2x.png")
    @Test fun sendLive_lightRight1x() = captureSendLive(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_send_live_light_right_1x.png")
    @Test fun sendLive_lightRight2x() = captureSendLive(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_send_live_light_right_2x.png")
    @Test fun sendLive_lightLeft1x() = captureSendLive(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_send_live_light_left_1x.png")
    @Test fun sendLive_lightLeft2x() = captureSendLive(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_send_live_light_left_2x.png")

    // ---- Receive Idle ----
    @Test fun receiveIdle_darkRight1x() = captureReceiveIdle(SoundShareThemeMode.DARK, false, 1.0f, "direct_receive_idle_dark_right_1x.png")
    @Test fun receiveIdle_darkRight2x() = captureReceiveIdle(SoundShareThemeMode.DARK, false, 2.0f, "direct_receive_idle_dark_right_2x.png")
    @Test fun receiveIdle_darkLeft1x() = captureReceiveIdle(SoundShareThemeMode.DARK, true, 1.0f, "direct_receive_idle_dark_left_1x.png")
    @Test fun receiveIdle_darkLeft2x() = captureReceiveIdle(SoundShareThemeMode.DARK, true, 2.0f, "direct_receive_idle_dark_left_2x.png")
    @Test fun receiveIdle_lightRight1x() = captureReceiveIdle(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_receive_idle_light_right_1x.png")
    @Test fun receiveIdle_lightRight2x() = captureReceiveIdle(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_receive_idle_light_right_2x.png")
    @Test fun receiveIdle_lightLeft1x() = captureReceiveIdle(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_receive_idle_light_left_1x.png")
    @Test fun receiveIdle_lightLeft2x() = captureReceiveIdle(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_receive_idle_light_left_2x.png")

    // ---- Receive Live ----
    @Test fun receiveLive_darkRight1x() = captureReceiveLive(SoundShareThemeMode.DARK, false, 1.0f, "direct_receive_live_dark_right_1x.png")
    @Test fun receiveLive_darkRight2x() = captureReceiveLive(SoundShareThemeMode.DARK, false, 2.0f, "direct_receive_live_dark_right_2x.png")
    @Test fun receiveLive_darkLeft1x() = captureReceiveLive(SoundShareThemeMode.DARK, true, 1.0f, "direct_receive_live_dark_left_1x.png")
    @Test fun receiveLive_darkLeft2x() = captureReceiveLive(SoundShareThemeMode.DARK, true, 2.0f, "direct_receive_live_dark_left_2x.png")
    @Test fun receiveLive_lightRight1x() = captureReceiveLive(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_receive_live_light_right_1x.png")
    @Test fun receiveLive_lightRight2x() = captureReceiveLive(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_receive_live_light_right_2x.png")
    @Test fun receiveLive_lightLeft1x() = captureReceiveLive(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_receive_live_light_left_1x.png")
    @Test fun receiveLive_lightLeft2x() = captureReceiveLive(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_receive_live_light_left_2x.png")

    // ---- Duplex Idle ----
    @Test fun duplexIdle_darkRight1x() = captureDuplexIdle(SoundShareThemeMode.DARK, false, 1.0f, "direct_duplex_idle_dark_right_1x.png")
    @Test fun duplexIdle_darkRight2x() = captureDuplexIdle(SoundShareThemeMode.DARK, false, 2.0f, "direct_duplex_idle_dark_right_2x.png")
    @Test fun duplexIdle_darkLeft1x() = captureDuplexIdle(SoundShareThemeMode.DARK, true, 1.0f, "direct_duplex_idle_dark_left_1x.png")
    @Test fun duplexIdle_darkLeft2x() = captureDuplexIdle(SoundShareThemeMode.DARK, true, 2.0f, "direct_duplex_idle_dark_left_2x.png")
    @Test fun duplexIdle_lightRight1x() = captureDuplexIdle(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_duplex_idle_light_right_1x.png")
    @Test fun duplexIdle_lightRight2x() = captureDuplexIdle(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_duplex_idle_light_right_2x.png")
    @Test fun duplexIdle_lightLeft1x() = captureDuplexIdle(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_duplex_idle_light_left_1x.png")
    @Test fun duplexIdle_lightLeft2x() = captureDuplexIdle(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_duplex_idle_light_left_2x.png")

    // ---- Duplex Live ----
    @Test fun duplexLive_darkRight1x() = captureDuplexLive(SoundShareThemeMode.DARK, false, 1.0f, "direct_duplex_live_dark_right_1x.png")
    @Test fun duplexLive_darkRight2x() = captureDuplexLive(SoundShareThemeMode.DARK, false, 2.0f, "direct_duplex_live_dark_right_2x.png")
    @Test fun duplexLive_darkLeft1x() = captureDuplexLive(SoundShareThemeMode.DARK, true, 1.0f, "direct_duplex_live_dark_left_1x.png")
    @Test fun duplexLive_darkLeft2x() = captureDuplexLive(SoundShareThemeMode.DARK, true, 2.0f, "direct_duplex_live_dark_left_2x.png")
    @Test fun duplexLive_lightRight1x() = captureDuplexLive(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_duplex_live_light_right_1x.png")
    @Test fun duplexLive_lightRight2x() = captureDuplexLive(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_duplex_live_light_right_2x.png")
    @Test fun duplexLive_lightLeft1x() = captureDuplexLive(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_duplex_live_light_left_1x.png")
    @Test fun duplexLive_lightLeft2x() = captureDuplexLive(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_duplex_live_light_left_2x.png")

    // ---- RoomChatSheet ----
    @Test fun roomChatSheet_darkRight1x() = captureRoomChatSheet(SoundShareThemeMode.DARK, false, 1.0f, "direct_room_chat_sheet_dark_right_1x.png")
    @Test fun roomChatSheet_darkRight2x() = captureRoomChatSheet(SoundShareThemeMode.DARK, false, 2.0f, "direct_room_chat_sheet_dark_right_2x.png")
    @Test fun roomChatSheet_darkLeft1x() = captureRoomChatSheet(SoundShareThemeMode.DARK, true, 1.0f, "direct_room_chat_sheet_dark_left_1x.png")
    @Test fun roomChatSheet_darkLeft2x() = captureRoomChatSheet(SoundShareThemeMode.DARK, true, 2.0f, "direct_room_chat_sheet_dark_left_2x.png")
    @Test fun roomChatSheet_lightRight1x() = captureRoomChatSheet(SoundShareThemeMode.LIGHT, false, 1.0f, "direct_room_chat_sheet_light_right_1x.png")
    @Test fun roomChatSheet_lightRight2x() = captureRoomChatSheet(SoundShareThemeMode.LIGHT, false, 2.0f, "direct_room_chat_sheet_light_right_2x.png")
    @Test fun roomChatSheet_lightLeft1x() = captureRoomChatSheet(SoundShareThemeMode.LIGHT, true, 1.0f, "direct_room_chat_sheet_light_left_1x.png")
    @Test fun roomChatSheet_lightLeft2x() = captureRoomChatSheet(SoundShareThemeMode.LIGHT, true, 2.0f, "direct_room_chat_sheet_light_left_2x.png")

    // ---- Capture Helpers ----

    private fun captureSendIdle(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectSendScreen(
                state = DirectSendUiState.Idle(
                    deviceIp = "192.168.1.42",
                    presets = testPresets,
                    selectedPresetIndex = 2,
                ),
                onBack = {},
                onSelectPreset = {},
                onStartCasting = {},
                onStopCasting = {},
                onTogglePlayPause = {},
                onRetryConsent = {},
                onDismissConsentError = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureSendConsentError(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectSendScreen(
                state = DirectSendUiState.Idle(
                    deviceIp = "192.168.1.42",
                    presets = testPresets,
                    selectedPresetIndex = 2,
                    consentError = InlineBannerModel(
                        message = "Casting needs permission to capture audio",
                        detail = "Screen capture permission denied",
                        tone = BannerTone.ERROR,
                        actionLabel = "Try again",
                        dismissible = true,
                    ),
                ),
                onBack = {},
                onSelectPreset = {},
                onStartCasting = {},
                onStopCasting = {},
                onTogglePlayPause = {},
                onRetryConsent = {},
                onDismissConsentError = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureSendLive(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectSendScreen(
                state = DirectSendUiState.Live(
                    deviceIp = "192.168.1.42",
                    presetLabel = "Balanced · 48 kHz Stereo 16-bit",
                    connectionStatus = "Casting live",
                    receiverCount = 2,
                    nowPlaying = DirectNowPlaying(
                        title = "Blurred",
                        subtitle = "Kiasmos · Blurred EP",
                        elapsedText = "01:42",
                        isLive = true,
                        isPaused = false,
                        hasAlbumArt = true,
                    ),
                    telemetry = TelemetrySummary(
                        headline = "48.0 kHz · 912 kbps · 9 ms",
                        metrics = listOf(
                            TelemetryMetric("Bitrate", "912 kbps"),
                            TelemetryMetric("Total sent", "34.2 MB"),
                            TelemetryMetric("Duration", "03:12"),
                            TelemetryMetric("Sample rate", "48.0 kHz"),
                            TelemetryMetric("Format", "PCM 16-bit"),
                            TelemetryMetric("Latency", "9 ms", LedStatus.WARNING),
                        ),
                        warningHighlight = true,
                    ),
                    chatMessages = testChatMessages,
                    unreadChatCount = 2,
                    banners = listOf(
                        InlineBannerModel(
                            message = "96 kHz capture not supported on this phone — streaming 48 kHz / 16-bit",
                            tone = BannerTone.WARNING,
                            dismissible = true,
                        ),
                    ),
                ),
                onBack = {},
                onSelectPreset = {},
                onStartCasting = {},
                onStopCasting = {},
                onTogglePlayPause = {},
                onRetryConsent = {},
                onDismissConsentError = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureReceiveIdle(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectReceiveScreen(
                state = DirectReceiveUiState.Idle(
                    hostIpInput = "192.168.1.42",
                    recentIps = listOf("192.168.1.42", "192.168.1.105"),
                    isScanning = false,
                ),
                onBack = {},
                onHostIpChange = {},
                onScan = {},
                onConnect = {},
                onLeave = {},
                onTogglePlayPause = {},
                onSkipPrev = {},
                onSkipNext = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureReceiveLive(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectReceiveScreen(
                state = DirectReceiveUiState.Live(
                    hostIp = "192.168.1.42",
                    connectionStatus = "Connected to host",
                    isConnected = true,
                    nowPlaying = DirectNowPlaying(
                        title = "Kiara",
                        subtitle = "Bonobo · Black Sands",
                        elapsedText = "01:18",
                        isLive = true,
                        isPaused = false,
                        hasAlbumArt = true,
                    ),
                    telemetry = TelemetrySummary(
                        headline = "44.1 kHz · 924 kbps · 12 ms",
                        metrics = listOf(
                            TelemetryMetric("Bitrate", "924 kbps"),
                            TelemetryMetric("Received", "18.4 MB"),
                            TelemetryMetric("Duration", "02:45"),
                            TelemetryMetric("Sample rate", "44.1 kHz"),
                            TelemetryMetric("Format", "PCM 16-bit"),
                            TelemetryMetric("Latency", "12 ms", LedStatus.WARNING),
                        ),
                        warningHighlight = true,
                    ),
                    chatMessages = testChatMessages,
                    unreadChatCount = 1,
                ),
                onBack = {},
                onHostIpChange = {},
                onScan = {},
                onConnect = {},
                onLeave = {},
                onTogglePlayPause = {},
                onSkipPrev = {},
                onSkipNext = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureDuplexIdle(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectDuplexScreen(
                state = DirectDuplexUiState.Idle(
                    deviceIp = "192.168.1.42",
                    hostIpInput = "192.168.1.88",
                    recentIps = listOf("192.168.1.88", "192.168.1.51"),
                    isScanning = false,
                ),
                onBack = {},
                onHostIpChange = {},
                onScan = {},
                onHost = {},
                onJoin = {},
                onLeave = {},
                onTogglePlayPause = {},
                onSkipPrev = {},
                onSkipNext = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureDuplexLive(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            DirectDuplexScreen(
                state = DirectDuplexUiState.Live(
                    isHost = true,
                    peerIp = "192.168.1.88",
                    connectionStatus = "Connected — Two-way",
                    isConnected = true,
                    nowPlaying = DirectNowPlaying(
                        title = "Midnight City",
                        subtitle = "M83 · Hurry Up, We're Dreaming",
                        elapsedText = "02:09",
                        isLive = true,
                        isPaused = false,
                        hasAlbumArt = true,
                    ),
                    telemetry = TelemetrySummary(
                        headline = "48.0 kHz · 1536 kbps · 8 ms",
                        metrics = listOf(
                            TelemetryMetric("Send rate", "1536 kbps"),
                            TelemetryMetric("Receive rate", "1536 kbps"),
                            TelemetryMetric("Duration", "04:15"),
                            TelemetryMetric("Sample rate", "48.0 kHz"),
                            TelemetryMetric("Ping", "8 ms", LedStatus.LIVE),
                            TelemetryMetric("Channels", "Stereo"),
                        ),
                    ),
                    chatMessages = testChatMessages,
                    unreadChatCount = 3,
                ),
                onBack = {},
                onHostIpChange = {},
                onScan = {},
                onHost = {},
                onJoin = {},
                onLeave = {},
                onTogglePlayPause = {},
                onSkipPrev = {},
                onSkipNext = {},
                onSendChatMessage = {},
                hapticEnabled = false,
            )
        }

    private fun captureRoomChatSheet(mode: SoundShareThemeMode, left: Boolean, scale: Float, file: String) =
        captureSnapshot(mode, left, scale, file) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(SoundShareThemeTokens.colors.scrim),
                contentAlignment = Alignment.BottomCenter,
            ) {
                RoomChatSheetContent(
                    messages = testChatMessages,
                    listenerCount = 2,
                    onSendMessage = {},
                    onDismiss = {},
                    hapticEnabled = false,
                )
            }
        }

    private fun captureSnapshot(
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        fileName: String,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(baseDensity.density, fontScale = fontScale),
            ) {
                SoundShareTheme(
                    themeMode = themeMode,
                    ergonomics = SoundShareErgonomics(isLeftHanded = leftHanded, reachMode = true),
                    reducedMotion = true,
                ) {
                    content()
                }
            }
        }
        composeRule.onNode(isRoot()).captureRoboImage(
            filePath = "src/test/snapshots/$fileName",
        )
    }

    private companion object {
        val testPresets = listOf(
            DirectQualityPreset(0, "Ultra Low", "44.1 kHz · Mono · 16-bit"),
            DirectQualityPreset(1, "Low Latency", "44.1 kHz · Stereo · 16-bit"),
            DirectQualityPreset(2, "Balanced", "48 kHz · Stereo · 16-bit"),
            DirectQualityPreset(3, "High Quality", "48 kHz · Stereo · 24-bit"),
            DirectQualityPreset(4, "Maximum", "48 kHz · Stereo · 24-bit (large buffer)"),
            DirectQualityPreset(5, "Hi-Res", "96 kHz · Stereo · 24-bit"),
            DirectQualityPreset(6, "Hi-Res Ultra", "192 kHz · Stereo · 24-bit"),
        )

        val testChatMessages = listOf(
            DirectChatMessage(1L, "192.168.1.88", "Living room speaker is synced.", "23:40", isSelf = false, isSystem = false),
            DirectChatMessage(2L, "You", "Streaming Balanced 48 kHz.", "23:41", isSelf = true, isSystem = false),
            DirectChatMessage(3L, "", "192.168.1.92 joined", "23:42", isSelf = false, isSystem = true),
        )
    }
}
