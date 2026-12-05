package com.example.soundshare.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.HoldToStopButton
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PairingCodeStrip
import com.example.soundshare.ui.components.PhoneChipRow
import com.example.soundshare.ui.components.PlaybackSeekBar
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SessionBar
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.SurroundRoomMap
import com.example.soundshare.ui.components.TransportCluster
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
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
@Config(sdk = [34], qualifiers = "w390dp-h1800dp-xxhdpi")
class SharedComponentsRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun foundationComponents_darkRightHand_1x() {
        captureGallery(
            fileName = "foundation_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun foundationComponents_lightLeftHand_2x() {
        captureGallery(
            fileName = "foundation_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun roomMapAndSessionBar_darkRightHand() {
        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(isLeftHanded = false, reachMode = true),
                reducedMotion = true,
            ) {
                val colors = SoundShareThemeTokens.colors
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(colors.bgCanvas)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SurfaceSection {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LedIndicatorDot(status = LedStatus.LIVE)
                            Text(
                                text = "Playing · 5.1 Surround",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                        }
                        HairlineDivider()
                        PairingCodeStrip(
                            code6 = "739204",
                            hostIp = "192.168.1.42",
                            modeSlug = "surround",
                            hostName = "Studio Host",
                            onRotateCode = {},
                        )
                    }

                    SurroundRoomMap(
                        slots = listOf(
                            SurroundSlotUi(SurroundRole.FL, "Pixel 8", isActive = true),
                            SurroundSlotUi(SurroundRole.FC, null, isActive = false),
                            SurroundSlotUi(SurroundRole.FR, "Galaxy S24", isActive = true),
                            SurroundSlotUi(SurroundRole.LFE, null, isActive = false),
                            SurroundSlotUi(SurroundRole.SL, "iPad Air", isActive = true),
                            SurroundSlotUi(SurroundRole.SR, null, isActive = false),
                        ),
                        onSlotClick = {},
                    )

                    PrimaryActionButton(
                        label = "Calibrate Room",
                        icon = Icons.Rounded.Mic,
                        onClick = {},
                    )

                    CollapsibleTelemetryStrip(
                        telemetry = TelemetrySummary(
                            headline = "Speakers: 3 · Worst RTT: 1.8 ms · 0 lost",
                            metrics = listOf(
                                TelemetryMetric("Speakers", "3"),
                                TelemetryMetric("Packet loss", "0%", LedStatus.LIVE),
                            ),
                        ),
                    )

                    SessionBar(
                        session = SessionBarModel(
                            mode = ActiveMode.SURROUND,
                            title = "5.1 Surround",
                            statusLine = "Hosting · 3 speakers active",
                            ledStatus = LedStatus.LIVE,
                            connectedCount = 3,
                        ),
                        modeIcon = Icons.Rounded.SurroundSound,
                        onOpenSession = {},
                        onStopSession = {},
                    )
                }
            }
        }
        composeRule.onRootCapture("room_map_and_session_bar_dark.png")
    }

    private fun captureGallery(
        fileName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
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
                    FoundationGallery()
                }
            }
        }
        composeRule.onRootCapture(fileName)
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onRootCapture(name: String) {
        onNode(androidx.compose.ui.test.isRoot()).captureRoboImage(
            filePath = "src/test/snapshots/$name",
        )
    }
}

@Composable
private fun FoundationGallery() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SoundShareThemeTokens.colors.bgCanvas)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SurfaceSection {
            PairingCodeStrip(
                code6 = "739204",
                hostIp = "192.168.1.42",
                modeSlug = "surround",
                hostName = "Studio Host",
                onRotateCode = {},
            )
        }

        SixDigitCodeInput(value = "4829", onValueChange = {})

        PhoneChipRow(
            phones = listOf(
                PhoneChipModel(1, "Pixel 8", LedStatus.LIVE, "FL", canRemove = true),
                PhoneChipModel(2, "Galaxy S24", LedStatus.WARNING, "Standby", canRemove = false),
            ),
            onRemovePhone = {},
        )

        SegmentedOptionRow(
            options = listOf("Stereo", "Left", "Right"),
            selectedIndex = 0,
            onSelect = {},
        )

        TransportCluster(
            isPlaying = true,
            onPlayPause = {},
            onPrev = {},
            onNext = {},
        )

        PlaybackSeekBar(
            positionMs = 134_000,
            durationMs = 389_000,
            onSeek = {},
            elapsedText = "02:14",
            durationText = "06:29",
        )

        CollapsibleTelemetryStrip(
            telemetry = TelemetrySummary(
                headline = "FLAC 16-bit · 924 kbps · 12 ms",
                metrics = listOf(
                    TelemetryMetric("Bitrate", "924 kbps"),
                    TelemetryMetric("Latency", "12 ms", LedStatus.WARNING),
                    TelemetryMetric("Sample rate", "48.0 kHz"),
                    TelemetryMetric("Packet loss", "0%", LedStatus.LIVE),
                ),
                warningHighlight = true,
            ),
            initiallyExpanded = true,
        )

        InlineBanner(
            banner = InlineBannerModel(
                message = "Stereo track playing — Centre, Subwoofer, and Surround roles are silent unless Virtual 5.1 is on.",
                tone = BannerTone.WARNING,
                actionLabel = "Turn on",
            ),
            onAction = {},
        )

        PrimaryActionButton(
            label = "Calibrate Room",
            icon = Icons.Rounded.Mic,
            onClick = {},
        )

        MirroredActionRow(
            secondaryContent = {
                HoldToStopButton(
                    label = "Stop",
                    connectedCount = 2,
                    onStopConfirmed = {},
                    modifier = Modifier.weight(1f),
                )
            },
            primaryContent = {
                PrimaryActionButton(
                    label = "Calibrate",
                    onClick = {},
                    enabled = false,
                    disabledReason = "Pick a lossless track first.",
                    modifier = Modifier.weight(1f),
                )
            },
        )

        SecondaryActionButton(
            label = "Choose music",
            onClick = {},
            modifier = Modifier.fillMaxWidth(),
        )

        DiscoveryStateView(
            isScanning = false,
            errorText = null,
            onRetry = {},
        )
    }
}
