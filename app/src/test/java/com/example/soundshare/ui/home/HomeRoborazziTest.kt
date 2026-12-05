package com.example.soundshare.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.example.soundshare.ui.shell.EnterCodeSheetContent
import com.example.soundshare.ui.shell.HandednessPromptCard
import com.example.soundshare.ui.shell.HostModeSheetContent
import com.example.soundshare.ui.shell.ModeConflictCard
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.ModeConflictDialogModel
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.SessionBarModel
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
class HomeRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleNearbyHosts = listOf(
        NearbyHostItem(
            mode = ActiveMode.PARTY,
            name = "Living Room Party",
            ip = "192.168.1.42",
            isEncrypted = true,
        ),
        NearbyHostItem(
            mode = ActiveMode.SURROUND,
            name = "Studio 5.1",
            ip = "192.168.1.18",
            isEncrypted = true,
            pairingOpen = true,
        ),
        NearbyHostItem(
            mode = ActiveMode.DIRECT_SEND,
            name = "Pixel 8 Stream",
            ip = "192.168.1.77",
            isEncrypted = false,
        ),
    )

    private val sampleSession = SessionBarModel(
        mode = ActiveMode.SURROUND,
        title = "5.1 Surround",
        statusLine = "Hosting · 3 speakers active",
        ledStatus = LedStatus.LIVE,
        connectedCount = 3,
    )

    @Test
    fun homeIdleEmpty_darkRight_1x() {
        captureHome(
            fileName = "home_idle_empty_dark_right_1x.png",
            state = HomeUiState.Ready(),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun homeIdleEmpty_lightLeft_2x() {
        captureHome(
            fileName = "home_idle_empty_light_left_2x.png",
            state = HomeUiState.Ready(),
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun homeIdleScanning_darkRight_1x() {
        captureHome(
            fileName = "home_idle_scanning_dark_right_1x.png",
            state = HomeUiState.Ready(isScanning = true),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun homeIdleNearbyPopulated_darkRight_1x() {
        captureHome(
            fileName = "home_idle_nearby_dark_right_1x.png",
            state = HomeUiState.Ready(nearbyHosts = sampleNearbyHosts),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun homeIdleNearbyPopulated_lightLeft_2x() {
        captureHome(
            fileName = "home_idle_nearby_light_left_2x.png",
            state = HomeUiState.Ready(nearbyHosts = sampleNearbyHosts),
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun homeWithDockedSessionBar_darkRight_1x() {
        captureHome(
            fileName = "home_session_bar_dark_right_1x.png",
            state = HomeUiState.Ready(
                nearbyHosts = sampleNearbyHosts,
                activeSession = sampleSession,
            ),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun homeWithDockedSessionBar_lightLeft_2x() {
        captureHome(
            fileName = "home_session_bar_light_left_2x.png",
            state = HomeUiState.Ready(
                nearbyHosts = sampleNearbyHosts,
                activeSession = sampleSession,
            ),
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun hostModeBottomSheet_darkRight_1x() {
        captureSheetOverlay(
            fileName = "home_host_sheet_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            HostModeSheetContent(
                onStartParty = {},
                onStartSurround = {},
                onStartDirectSend = {},
                onStartDirectDuplex = {},
            )
        }
    }

    @Test
    fun hostModeBottomSheet_lightLeft_2x() {
        captureSheetOverlay(
            fileName = "home_host_sheet_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            HostModeSheetContent(
                onStartParty = {},
                onStartSurround = {},
                onStartDirectSend = {},
                onStartDirectDuplex = {},
            )
        }
    }

    @Test
    fun enterCodeSheet_darkRight_1x() {
        captureSheetOverlay(
            fileName = "home_enter_code_sheet_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            EnterCodeSheetContent(
                initialMode = ActiveMode.PARTY,
                initialIp = "192.168.1.42",
                onJoinParty = { _, _ -> },
                onJoinSurround = { _, _ -> },
                onJoinDirectReceive = {},
                onJoinDirectDuplex = {},
            )
        }
    }

    @Test
    fun modeConflictDialog_darkRight_1x() {
        captureDialogOverlay(
            fileName = "home_mode_conflict_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            ModeConflictCard(
                model = ModeConflictDialogModel(
                    activeMode = ActiveMode.PARTY,
                    requestedMode = ActiveMode.SURROUND,
                    isStopping = false,
                ),
                onConfirmStopAndStart = {},
                onCancel = {},
            )
        }
    }

    @Test
    fun modeConflictDialog_lightLeft_2x() {
        captureDialogOverlay(
            fileName = "home_mode_conflict_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            ModeConflictCard(
                model = ModeConflictDialogModel(
                    activeMode = ActiveMode.PARTY,
                    requestedMode = ActiveMode.SURROUND,
                    isStopping = false,
                ),
                onConfirmStopAndStart = {},
                onCancel = {},
            )
        }
    }

    @Test
    fun handednessPromptDialog_darkRight_1x() {
        captureDialogOverlay(
            fileName = "home_handedness_prompt_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        ) {
            HandednessPromptCard(
                onChooseRight = {},
                onChooseLeft = {},
                onSkip = {},
            )
        }
    }

    @Test
    fun handednessPromptDialog_lightLeft_2x() {
        captureDialogOverlay(
            fileName = "home_handedness_prompt_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        ) {
            HandednessPromptCard(
                onChooseRight = {},
                onChooseLeft = {},
                onSkip = {},
            )
        }
    }

    private fun captureHome(
        fileName: String,
        state: HomeUiState.Ready,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
    ) {
        setThemedContent(themeMode, leftHanded, fontScale) {
            HomeScreen(
                state = state,
                onRefresh = {},
                onNearbyHostClick = {},
                onHostClick = {},
                onScanQrClick = {},
                onEnterCodeClick = {},
                onSettingsClick = {},
                onOpenActiveSession = {},
                onStopActiveSession = {},
            )
        }
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    private fun captureSheetOverlay(
        fileName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        sheetBody: @Composable () -> Unit,
    ) {
        setThemedContent(themeMode, leftHanded, fontScale) {
            val colors = SoundShareThemeTokens.colors
            Box(modifier = Modifier.fillMaxSize()) {
                HomeScreen(
                    state = HomeUiState.Ready(nearbyHosts = sampleNearbyHosts),
                    onRefresh = {},
                    onNearbyHostClick = {},
                    onHostClick = {},
                    onScanQrClick = {},
                    onEnterCodeClick = {},
                    onSettingsClick = {},
                    onOpenActiveSession = {},
                    onStopActiveSession = {},
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim)
                        .clickable(enabled = false, onClick = {}),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Surface(
                        shape = SoundShareCorners.sheet,
                        color = colors.bgSurface,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 4.dp)
                                    .size(width = 32.dp, height = 4.dp)
                                    .background(colors.border, SoundShareCorners.pill),
                            )
                            sheetBody()
                        }
                    }
                }
            }
        }
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    private fun captureDialogOverlay(
        fileName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        dialogCard: @Composable () -> Unit,
    ) {
        setThemedContent(themeMode, leftHanded, fontScale) {
            val colors = SoundShareThemeTokens.colors
            Box(modifier = Modifier.fillMaxSize()) {
                HomeScreen(
                    state = HomeUiState.Ready(),
                    onRefresh = {},
                    onNearbyHostClick = {},
                    onHostClick = {},
                    onScanQrClick = {},
                    onEnterCodeClick = {},
                    onSettingsClick = {},
                    onOpenActiveSession = {},
                    onStopActiveSession = {},
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim)
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    dialogCard()
                }
            }
        }
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    private fun setThemedContent(
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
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
                    content = content,
                )
            }
        }
    }
}
