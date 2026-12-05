package com.example.soundshare.ui.party

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.player.SharedMusicPlayerScreen
import com.example.soundshare.ui.settings.SettingsCallbacks
import com.example.soundshare.ui.settings.SettingsScreenContent
import com.example.soundshare.ui.settings.SettingsScreenUiState
import com.example.soundshare.ui.shell.NoOpShellBridge
import com.example.soundshare.ui.shell.ShellViewModel
import com.example.soundshare.ui.shell.SoundShareAppShell
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyTransferUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.StereoChannelMode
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
class PartyRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun joinForm_idle_darkRight1x() {
        capturePartyScreen(
            fileName = "party_join_idle_dark_right_1x.png",
            state = PartyUiState.JoinForm(hostIp = "192.168.1.42", code6 = "4829"),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun joinForm_error_lightLeft2x() {
        capturePartyScreen(
            fileName = "party_join_error_light_left_2x.png",
            state = PartyUiState.JoinForm(
                hostIp = "192.168.1.42",
                code6 = "482917",
                errorBanner = InlineBannerModel(
                    message = FsProtocol.errorText(-8),
                    tone = BannerTone.ERROR,
                    dismissible = true,
                ),
            ),
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun joinForm_connecting_darkLeft1x() {
        capturePartyScreen(
            fileName = "party_join_connecting_dark_left_1x.png",
            state = PartyUiState.JoinForm(
                hostIp = "192.168.1.42",
                code6 = "482917",
                isConnecting = false,
                isAuthenticating = true,
            ),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = true,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_emptyQueueWithQr_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_empty_dark_right_1x.png",
            state = sampleActiveEmptyState(),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_emptyQueueWithQr_lightLeft2x() {
        capturePartyScreen(
            fileName = "party_active_empty_light_left_2x.png",
            state = sampleActiveEmptyState(),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun active_playingWithLyrics_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_playing_dark_right_1x.png",
            state = sampleActivePlayingState(lyricsOptIn = false),
            albumArt = createSampleAlbumArt(),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_playingWithLyrics_lightLeft2x() {
        capturePartyScreen(
            fileName = "party_active_playing_light_left_2x.png",
            state = sampleActivePlayingState(lyricsOptIn = false),
            albumArt = null,
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun active_lyricsOptIn_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_lyrics_optin_dark_right_1x.png",
            state = sampleActivePlayingState(lyricsOptIn = true),
            albumArt = createSampleAlbumArt(),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_peerView_darkRight1x() {
        composeRule.setContent {
            TestHost(themeMode = SoundShareThemeMode.DARK, leftHanded = false, fontScale = 1.0f) {
                PartyScreen(
                    state = samplePeerActiveState(),
                    albumArt = createSampleAlbumArt(),
                    hostName = "Living Room",
                )
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithContentDescription("Next", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithTag("host_transport_controls").assertCountEquals(0)
        composeRule.onAllNodesWithTag("host_scrubber").assertCountEquals(0)
        composeRule.onNodeWithTag("media_bar_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_resync_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("media_bar_leave_button").assertCountEquals(0)
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_music_player_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_transport_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_progress_track").assertIsDisplayed()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/party_active_peer_dark_right_1x.png")
    }

    @Test
    fun active_peerView_lightLeft2x() {
        capturePartyScreen(
            fileName = "party_active_peer_light_left_2x.png",
            state = samplePeerActiveState(),
            hostName = "Living Room",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun queueSheet_darkRight1x() {
        captureQueueSheet(
            fileName = "party_queue_sheet_dark_right_1x.png",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun queueSheet_lightLeft2x() {
        captureQueueSheet(
            fileName = "party_queue_sheet_light_left_2x.png",
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun ended_error_darkRight1x() {
        capturePartyScreen(
            fileName = "party_ended_error_dark_right_1x.png",
            state = PartyUiState.Ended(
                message = FsProtocol.errorText(-5),
                isError = true,
            ),
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun ended_done_lightLeft2x() {
        capturePartyScreen(
            fileName = "party_ended_done_light_left_2x.png",
            state = PartyUiState.Ended(
                message = "The host ended this party session.",
                isError = false,
            ),
            themeMode = SoundShareThemeMode.LIGHT,
            leftHanded = true,
            fontScale = 2.0f,
        )
    }

    @Test
    fun active_idleDefault_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_idle_default_dark_right_1x.png",
            state = sampleActivePlayingState(lyricsOptIn = false).copy(isPlaying = false),
            albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_playingWarmBackdrop_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_playing_warm_backdrop_dark_right_1x.png",
            state = sampleActivePlayingState(lyricsOptIn = false),
            albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_playingCoolBackdrop_darkRight1x() {
        capturePartyScreen(
            fileName = "party_active_playing_cool_backdrop_dark_right_1x.png",
            state = sampleActivePlayingState(lyricsOptIn = false).copy(currentTrackIndex = 1),
            albumArt = createVividArtwork(0xFF1458A8.toInt(), 0xFF126E6A.toInt()),
            hostName = "Studio Pixel",
            themeMode = SoundShareThemeMode.DARK,
            leftHanded = false,
            fontScale = 1.0f,
        )
    }

    @Test
    fun active_lyricsCardPage_darkRight1x() {
        composeRule.setContent {
            TestHost(themeMode = SoundShareThemeMode.DARK, leftHanded = false, fontScale = 1.0f) {
                PartyScreen(
                    state = sampleActivePlayingState(lyricsOptIn = false),
                    albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
                    hostName = "Studio Pixel",
                )
            }
        }
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_music_player_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("thumbnail_transparent_lyrics_overlay").assertIsDisplayed()
        composeRule.onNodeWithTag("lyric_line_active", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("FLAC Lossless", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("lrclib.net", substring = true, useUnmergedTree = true).assertCountEquals(0)
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/party_active_lyrics_card_dark_right_1x.png")
    }

    @Test
    fun active_artworkError_solidRed_darkRight1x() {
        composeRule.setContent {
            TestHost(themeMode = SoundShareThemeMode.DARK, leftHanded = false, fontScale = 1.0f) {
                PartyScreen(
                    state = sampleActivePlayingState(lyricsOptIn = false).copy(
                        isAlbumArtError = true,
                        lyrics = PartyLyricsUi(visible = false),
                    ),
                    albumArt = null,
                    albumArtError = true,
                    hostName = "Studio Pixel",
                )
            }
        }
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("album_art_error_surface").assertIsDisplayed()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/party_active_artwork_error_dark_right_1x.png")
    }

    @Test
    fun sharedPlayer_cleanArtworkNoOverlay_darkRight1x() {
        composeRule.setContent {
            TestHost(themeMode = SoundShareThemeMode.DARK, leftHanded = false, fontScale = 1.0f) {
                SharedMusicPlayerScreen(
                    player = GlobalMediaBarModel(
                        trackId = "1",
                        title = "01 - Singularity.m4a",
                        subtitle = "Jon Hopkins",
                        artist = "Jon Hopkins",
                        album = "Singularity",
                        isPlaying = true,
                        positionMs = 134_000,
                        durationMs = 389_000,
                        albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
                        isHost = true,
                        canSave = true,
                        lyrics = PartyLyricsUi(visible = false),
                    ),
                    onCollapse = {},
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = {},
                    onToggleMute = {},
                    onVolumeChange = {},
                    onResync = {},
                    onLeaveSession = {},
                    onSaveTrack = {},
                )
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/shared_player_host_dark_right_1x.png")
    }

    @Test
    fun sharedPlayer_fullScreenLyrics_darkRight1x() {
        composeRule.setContent {
            TestHost(themeMode = SoundShareThemeMode.DARK, leftHanded = false, fontScale = 1.0f) {
                SharedMusicPlayerScreen(
                    player = GlobalMediaBarModel(
                        trackId = "1",
                        title = "Singularity",
                        subtitle = "Jon Hopkins",
                        artist = "Jon Hopkins",
                        album = "Singularity",
                        isPlaying = true,
                        positionMs = 134_000,
                        durationMs = 389_000,
                        albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
                        isHost = true,
                        hasQueue = true,
                        lyrics = PartyLyricsUi(
                            visible = true,
                            isSynced = true,
                            lines = listOf(
                                "Instrumental intro",
                                "Sub-bass pulse builds",
                                "Main arpeggio enters",
                                "Harmonic shimmer widens",
                            ),
                            activeLineIndex = 1,
                            activeLineText = "Sub-bass pulse builds",
                        ),
                    ),
                    onCollapse = {},
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = {},
                    onToggleMute = {},
                    onVolumeChange = {},
                    onResync = {},
                    onLeaveSession = {},
                    onOpenActiveMode = {},
                    onOpenQueue = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thumbnail_lyrics_fullscreen").performClick()
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_player_fullscreen_lyrics").assertIsDisplayed()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/shared_player_fullscreen_lyrics_dark_right_1x.png")
    }

    @Test
    fun appShell_homeWithGlobalMediaAndBackdrop_darkRight1x() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("roborazzi_shell_home", Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putBoolean(ShellViewModel.KEY_UI_HANDEDNESS_PROMPTED, true)
            .putString(ShellViewModel.KEY_UI_THEME_MODE, ShellViewModel.THEME_DARK)
            .apply()
        val shellVm = ShellViewModel(
            prefs,
            NoOpShellBridge(
                SessionBarModel(
                    mode = ActiveMode.PARTY,
                    title = "01 - Singularity.m4a",
                    statusLine = "Added 1 song(s)...",
                    ledStatus = LedStatus.LIVE,
                    connectedCount = 2,
                ),
            ),
        )
        composeRule.setContent {
            SoundShareAppShell(
                viewModel = shellVm,
                reducedMotion = true,
                mediaBar = GlobalMediaBarModel(
                    trackId = "1",
                    title = "01 - Singularity.m4a",
                    subtitle = "Jon Hopkins",
                    isPlaying = true,
                    positionMs = 134_000,
                    durationMs = 389_000,
                    albumArt = createVividArtwork(0xFFC42038.toInt(), 0xFF9C5418.toInt()),
                ),
            )
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Added 1 song(s)...").assertCountEquals(0)
        composeRule.onNodeWithText("Singularity").assertIsDisplayed()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/shell_home_global_backdrop_dark_right_1x.png")
    }

    @Test
    fun appShell_settingsWithGlobalMediaAndBackdrop_darkRight1x() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("roborazzi_shell_settings", Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putBoolean(ShellViewModel.KEY_UI_HANDEDNESS_PROMPTED, true)
            .putString(ShellViewModel.KEY_UI_THEME_MODE, ShellViewModel.THEME_DARK)
            .apply()
        val shellVm = ShellViewModel(prefs, NoOpShellBridge())
        shellVm.openSettings()
        composeRule.setContent {
            SoundShareAppShell(
                viewModel = shellVm,
                reducedMotion = true,
                mediaBar = GlobalMediaBarModel(
                    trackId = "2",
                    title = "Blurred",
                    subtitle = "Kiasmos",
                    isPlaying = true,
                    positionMs = 82_000,
                    durationMs = 304_000,
                    albumArt = createVividArtwork(0xFF1458A8.toInt(), 0xFF126E6A.toInt()),
                ),
                settingsContent = { onBack, _ ->
                    SettingsScreenContent(
                        state = SettingsScreenUiState(),
                        callbacks = SettingsCallbacks(),
                        onBack = onBack,
                    )
                },
            )
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/shell_settings_global_backdrop_dark_right_1x.png")
    }

    private fun capturePartyScreen(
        fileName: String,
        state: PartyUiState,
        albumArt: Bitmap? = null,
        albumArtError: Boolean = false,
        hostName: String = "",
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
    ) {
        composeRule.setContent {
            TestHost(themeMode = themeMode, leftHanded = leftHanded, fontScale = fontScale) {
                PartyScreen(
                    state = state,
                    albumArt = albumArt,
                    albumArtError = albumArtError,
                    hostName = hostName,
                )
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    private fun captureQueueSheet(
        fileName: String,
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
    ) {
        composeRule.setContent {
            TestHost(themeMode = themeMode, leftHanded = leftHanded, fontScale = fontScale) {
                val colors = SoundShareThemeTokens.colors
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.scrim),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    PartyQueueSheetContent(
                        queue = sampleQueue(),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        undoTrack = null,
                        onClose = {},
                        onAddSongs = {},
                        onSelectTrack = {},
                        onMoveTrack = { _, _ -> },
                        onRemoveTrack = {},
                        onUndoRemove = {},
                        onUndoTimeout = {},
                        onSaveTrack = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    @Composable
    private fun TestHost(
        themeMode: SoundShareThemeMode,
        leftHanded: Boolean,
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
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

    private fun sampleActiveEmptyState() = PartyUiState.Active(
        isHost = true,
        hostIp = "192.168.1.42",
        pairingCode = "482917",
        statusText = "Waiting for phones to join",
        clockLocked = true,
        peers = emptyList(),
        queue = emptyList(),
        currentTrackIndex = -1,
        isPlaying = false,
        positionMs = 0,
        durationMs = 0,
        channelMode = StereoChannelMode.STEREO,
        telemetry = PartyTelemetryMapper.fromNativeStatus(
            longArrayOf(1, 0, 0, 0, 1, 0, 0, 0, 0, 1, 0, -1),
        ),
    )

    private fun sampleActivePlayingState(lyricsOptIn: Boolean) = PartyUiState.Active(
        isHost = true,
        hostIp = "192.168.1.42",
        pairingCode = "482917",
        statusText = "2 phones connected · 2 synced",
        clockLocked = true,
        peers = listOf(
            PhoneChipModel(1, "Pixel 8", LedStatus.LIVE),
            PhoneChipModel(2, "Galaxy S24", LedStatus.LIVE),
        ),
        queue = sampleQueue(),
        currentTrackIndex = 0,
        isPlaying = true,
        positionMs = 134_000,
        durationMs = 389_000,
        channelMode = StereoChannelMode.STEREO,
        lyrics = if (lyricsOptIn) {
            PartyLyricsUi(
                visible = true,
                optInRequired = true,
            )
        } else {
            PartyLyricsUi(
                visible = true,
                optInRequired = false,
                isSynced = true,
                source = "lrclib.net",
                lines = listOf(
                    "Instrumental intro",
                    "Sub-bass pulse builds",
                    "Main arpeggio enters",
                ),
                activeLineIndex = 1,
                activeLineText = "Sub-bass pulse builds",
            )
        },
        telemetry = TelemetrySummary(
            headline = "Clock locked · RTT 1.4 ms · 0 underruns",
            metrics = listOf(
                TelemetryMetric("Round-trip (RTT)", "1.4 ms"),
                TelemetryMetric("Clock uncertainty", "42 µs", LedStatus.LIVE),
                TelemetryMetric("PLL drift", "+0.34 ppm"),
                TelemetryMetric("Underruns", "0", LedStatus.LIVE),
                TelemetryMetric("Clock lock", "Locked", LedStatus.LIVE),
                TelemetryMetric("PLL lock", "Locked", LedStatus.LIVE),
            ),
        ),
    )

    private fun samplePeerActiveState() = PartyUiState.Active(
        isHost = false,
        hostIp = "192.168.1.42",
        pairingCode = "",
        statusText = "Connected to Living Room · 3 phones",
        clockLocked = false,
        peers = listOf(
            PhoneChipModel(1, "Living Room", LedStatus.LIVE),
            PhoneChipModel(2, "Kitchen", LedStatus.WARNING),
        ),
        queue = sampleQueue(),
        currentTrackIndex = 0,
        isPlaying = true,
        positionMs = 82_000,
        durationMs = 389_000,
        channelMode = StereoChannelMode.LEFT,
        isMuted = false,
        localVolume = 0.75f,
        localTransfer = PartyTransferUi(
            trackId = "3",
            trackName = "Kiara",
            percent = 64,
            complete = false,
        ),
        telemetry = PartyTelemetryMapper.fromNativeStatus(
            longArrayOf(4, 1, 82_000, 2, 0, 3_200, 380, -125, 0, 1, 3, 0),
        ),
    )

    private fun sampleQueue() = listOf(
        PartyTrackUi(
            id = "1",
            title = "01 - Singularity.m4a",
            artist = "Jon Hopkins",
            album = "Singularity",
            durationMs = 389_000,
            durationText = "6:29",
            formatDesc = "FLAC Lossless",
            ready = true,
            canSave = true,
        ),
        PartyTrackUi(
            id = "2",
            title = "02. Blurred.flac",
            artist = "Kiasmos",
            album = "Blurred EP",
            durationMs = 304_000,
            durationText = "5:04",
            formatDesc = "FLAC Lossless",
            ready = true,
            canSave = true,
        ),
        PartyTrackUi(
            id = "3",
            title = "Bonobo - Kiara.mp3",
            artist = "Unknown Artist",
            album = "",
            durationMs = 230_000,
            durationText = "3:50",
            formatDesc = "MP3 Audio",
            ready = false,
            canSave = false,
        ),
    )

    private fun createSampleAlbumArt(): Bitmap {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = 0xFF1D2326.toInt()
        canvas.drawRect(0f, 0f, 128f, 128f, paint)
        paint.color = 0xFFCAC1BC.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        canvas.drawCircle(64f, 64f, 40f, paint)
        canvas.drawCircle(64f, 64f, 14f, paint)
        return bmp
    }

    private fun createVividArtwork(leftArgb: Int, rightArgb: Int): Bitmap {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = leftArgb
        canvas.drawRect(0f, 0f, 64f, 128f, paint)
        paint.color = rightArgb
        canvas.drawRect(64f, 0f, 128f, 128f, paint)
        paint.color = 0xFFEAE3DD.toInt()
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        canvas.drawCircle(64f, 64f, 32f, paint)
        return bmp
    }
}
