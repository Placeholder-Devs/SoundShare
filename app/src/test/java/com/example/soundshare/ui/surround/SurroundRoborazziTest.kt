package com.example.soundshare.ui.surround

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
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
import com.example.soundshare.ui.theme.SoundShareCorners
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
class SurroundRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun surround_unavailable_darkRight_1x() {
        captureScreen(
            fileName = "surround_unavailable_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            SurroundScreenContent(
                uiState = SurroundUiState.Unavailable(SurroundProtocol.NOT_AVAILABLE_MESSAGE),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_idleSpeaker_darkRight_1x() {
        captureScreen(
            fileName = "surround_idle_speaker_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            SurroundScreenContent(
                uiState = SurroundUiState.Idle(
                    isHostSelected = false,
                    phase = SurroundUi.PHASE_IDLE,
                    hostName = "Pixel 8",
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_idleHost_lightLeft_2x() {
        captureScreen(
            fileName = "surround_idle_host_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            SurroundScreenContent(
                uiState = SurroundUiState.Idle(
                    isHostSelected = true,
                    phase = SurroundUi.PHASE_IDLE,
                    hostName = "Living Room Pixel",
                    codecMode = SurroundCodecMode.FLAC_24,
                    bassManagement = true,
                    virtual51 = true,
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_hostListening_darkRight_1x() {
        captureScreen(
            fileName = "surround_host_listening_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            SurroundScreenContent(
                uiState = SurroundUiState.HostActive(
                    phase = SurroundUi.PHASE_RUNNING,
                    engineState = SurroundProtocol.STATE_HOST_LISTENING,
                    hostIp = "192.168.1.42",
                    pairingCode = "739204",
                    isStreaming = false,
                    isCalibrating = false,
                    virtual51 = false,
                    trackName = "",
                    formatBadge = "",
                    elapsedText = "",
                    slots = listOf(
                        SurroundSlotUi(SurroundRole.FL),
                        SurroundSlotUi(SurroundRole.FR),
                        SurroundSlotUi(SurroundRole.FC),
                        SurroundSlotUi(SurroundRole.LFE),
                        SurroundSlotUi(SurroundRole.SL),
                        SurroundSlotUi(SurroundRole.SR),
                    ),
                    roster = emptyList(),
                    calibrationStatus = "",
                    calibrationResults = emptyList(),
                    calibrateEnabled = false,
                    calibrateDisabledReason = SurroundUi.hostCalibrationRefusal(
                        SurroundProtocol.ERR_INVALID_STATE,
                        false,
                        false,
                        false,
                    ),
                    telemetry = TelemetrySummary(
                        headline = "Speakers: 0 · Worst RTT: 0.0 ms · 0 lost",
                        metrics = listOf(
                            TelemetryMetric("Speakers", "0"),
                            TelemetryMetric("Epoch", "0"),
                        ),
                    ),
                    banners = listOf(
                        InlineBannerModel(
                            message = SurroundProtocol.CLOCK_FAULT_MESSAGE,
                            tone = BannerTone.ERROR,
                            actionLabel = SurroundViewModel.HOST_RETRY_ACTION_TOKEN,
                        ),
                    ),
                    clockFaultRetryAvailable = true,
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_hostStreamingBanners_darkRight_1x() {
        captureScreen(
            fileName = "surround_host_streaming_banners_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            SurroundScreenContent(
                uiState = hostStreamingWithBannersState(),
                actions = SurroundScreenActions(),
                telemetryInitiallyExpanded = true,
            )
        }
    }

    @Test
    fun surround_hostStreamingBanners_lightLeft_2x() {
        captureScreen(
            fileName = "surround_host_streaming_banners_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            SurroundScreenContent(
                uiState = hostStreamingWithBannersState(),
                actions = SurroundScreenActions(),
                telemetryInitiallyExpanded = false,
            )
        }
    }

    @Test
    fun surround_hostCalibrating_darkRight_1x() {
        captureScreen(
            fileName = "surround_host_calibrating_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            hasIndeterminateProgress = true,
        ) {
            SurroundScreenContent(
                uiState = previewHostStreamingState().copy(
                    engineState = SurroundProtocol.STATE_HOST_CALIBRATING,
                    isCalibrating = true,
                    calibrateEnabled = false,
                    calibrateDisabledReason = SurroundUi.hostCalibrationRefusal(
                        SurroundProtocol.ERR_INVALID_STATE,
                        true,
                        true,
                        true,
                    ),
                    slots = listOf(
                        SurroundSlotUi(SurroundRole.FL, "Pixel 8", isActive = true, isPulsingChirp = true),
                        SurroundSlotUi(SurroundRole.FC),
                        SurroundSlotUi(SurroundRole.FR, "Galaxy S24", isActive = true),
                        SurroundSlotUi(SurroundRole.LFE),
                        SurroundSlotUi(SurroundRole.SL, "iPad Air", isActive = true),
                        SurroundSlotUi(SurroundRole.SR),
                    ),
                    calibrationStatus = "Calibrating 3 speakers…",
                    calibrationResults = listOf(
                        "FL: +2.40 ms applied",
                    ),
                    banners = emptyList(),
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_hostSpeakerSheet_darkRight_1x() {
        captureScreen(
            fileName = "surround_host_speaker_sheet_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            val colors = SoundShareThemeTokens.colors
            Box(modifier = Modifier.fillMaxSize()) {
                SurroundScreenContent(
                    uiState = previewHostStreamingState(),
                    actions = SurroundScreenActions(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim),
                )
                Surface(
                    shape = SoundShareCorners.sheet,
                    color = colors.bgSurface,
                    contentColor = colors.inkPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                ) {
                    HostSpeakerSheetContent(
                        speaker = HostSpeakerSheetModel(
                            peerId = 1,
                            name = "Pixel 8",
                            role = SurroundRole.FL,
                            lastCalibrationNote = "FL: +2.40 ms applied",
                        ),
                        onCalibrateWithSpeaker = {},
                        onKickSpeaker = {},
                        onDismiss = {},
                    )
                }
            }
        }
    }

    @Test
    fun surround_peerUnauthScanning_darkRight_1x() {
        captureScreen(
            fileName = "surround_peer_unauth_scanning_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
            hasIndeterminateProgress = true,
        ) {
            SurroundScreenContent(
                uiState = SurroundUiState.PeerActive(
                    phase = SurroundUi.PHASE_RUNNING,
                    engineState = SurroundProtocol.STATE_DISCOVERING,
                    isAuthenticated = false,
                    isStreaming = false,
                    isCalibrating = false,
                    hostIpInput = "192.168.1.42",
                    codeInput = "7392",
                    discoveredHosts = listOf(
                        DiscoveredSurroundHost("Living Room", "192.168.1.42", pairing = true),
                    ),
                    isScanning = true,
                    scanTimedOut = false,
                    currentRole = SurroundRole.STANDBY,
                    roleOffsetUs = 0,
                    nudgeUs = 0,
                    deviceLatencyMs = 0,
                    slots = emptyList(),
                    diagnosisBanner = null,
                    silentHintBanner = null,
                    calibrationBanner = null,
                    errorBanner = null,
                    nudgeError = null,
                    telemetry = null,
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_peerActive_darkRight_1x() {
        captureScreen(
            fileName = "surround_peer_active_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            SurroundScreenContent(
                uiState = previewPeerAuthenticatedState(),
                deviceLatencyInput = "12",
                actions = SurroundScreenActions(),
                telemetryInitiallyExpanded = true,
            )
        }
    }

    @Test
    fun surround_peerActive_lightLeft_2x() {
        captureScreen(
            fileName = "surround_peer_active_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            SurroundScreenContent(
                uiState = previewPeerAuthenticatedState().copy(
                    nudgeError = SurroundProtocol.OFFSET_LIMIT_MESSAGE,
                ),
                deviceLatencyInput = "12",
                actions = SurroundScreenActions(),
            )
        }
    }

    @Test
    fun surround_peerPositionSheet_darkRight_1x() {
        captureScreen(
            fileName = "surround_peer_position_sheet_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            val colors = SoundShareThemeTokens.colors
            val peerState = previewPeerAuthenticatedState()
            Box(modifier = Modifier.fillMaxSize()) {
                SurroundScreenContent(
                    uiState = peerState,
                    deviceLatencyInput = "12",
                    actions = SurroundScreenActions(),
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim),
                )
                Surface(
                    shape = SoundShareCorners.sheet,
                    color = colors.bgSurface,
                    contentColor = colors.inkPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomCenter),
                ) {
                    ChoosePositionSheetContent(
                        currentRole = peerState.currentRole,
                        slots = peerState.slots,
                        enabled = true,
                        onSelectRole = {},
                        onDismiss = {},
                    )
                }
            }
        }
    }

    private fun hostStreamingWithBannersState(): SurroundUiState.HostActive =
        previewHostStreamingState().copy(
            banners = listOf(
                InlineBannerModel(
                    message = SurroundUi.silentRoleBannerText(true, false, intArrayOf(0, 1, 4)),
                    tone = BannerTone.WARNING,
                    actionLabel = SurroundViewModel.HOST_VIRTUAL51_TURN_ON_TOKEN,
                ),
                InlineBannerModel(
                    message = SurroundUi.hostDeliveryWarning(true, 5_000L, 3, 0L),
                    detail = "UDP 5011 · 0 packets",
                    tone = BannerTone.ERROR,
                ),
            ),
            slots = listOf(
                SurroundSlotUi(SurroundRole.FL, "Pixel 8", isActive = true, isStalled = true),
                SurroundSlotUi(SurroundRole.FC),
                SurroundSlotUi(SurroundRole.FR, "Galaxy S24", isActive = true, isStalled = true),
                SurroundSlotUi(SurroundRole.LFE),
                SurroundSlotUi(SurroundRole.SL, "iPad Air", isActive = true, isStalled = true),
                SurroundSlotUi(SurroundRole.SR),
            ),
            roster = listOf(
                PhoneChipModel(1, "Pixel 8", LedStatus.ERROR, "FL — Front left", canRemove = true),
                PhoneChipModel(2, "Galaxy S24", LedStatus.ERROR, "FR — Front right", canRemove = true),
                PhoneChipModel(3, "iPad Air", LedStatus.ERROR, "SL — Surround left", canRemove = true),
            ),
        )

    private fun captureScreen(
        fileName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        hasIndeterminateProgress: Boolean = false,
        content: @Composable () -> Unit,
    ) {
        if (hasIndeterminateProgress) {
            composeRule.mainClock.autoAdvance = false
        }
        try {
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
            if (hasIndeterminateProgress) {
                composeRule.mainClock.advanceTimeBy(120L)
            }
            composeRule.onNode(isRoot()).captureRoboImage(
                filePath = "src/test/snapshots/$fileName",
            )
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
    }
}
