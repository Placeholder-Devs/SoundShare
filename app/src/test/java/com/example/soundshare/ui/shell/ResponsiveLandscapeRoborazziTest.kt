package com.example.soundshare.ui.shell

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.home.HomeScreen
import com.example.soundshare.ui.party.FullScreenGlassLyricsContent
import com.example.soundshare.ui.party.PartyScreen
import com.example.soundshare.ui.player.SharedMusicPlayerScreen
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
import com.example.soundshare.ui.state.SurroundUiState
import com.example.soundshare.ui.surround.SurroundScreenActions
import com.example.soundshare.ui.surround.SurroundScreenContent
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
@Config(sdk = [34], qualifiers = "w844dp-h390dp-xxhdpi")
class ResponsiveLandscapeRoborazziTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun home_landscape_darkRight() {
        captureLandscape("landscape_home_dark_right.png", leftHanded = false) {
            HomeScreen(
                state = HomeUiState.Ready(
                    nearbyHosts = listOf(
                        NearbyHostItem(ActiveMode.PARTY, "Living Room", "192.168.1.42", isEncrypted = true),
                        NearbyHostItem(ActiveMode.SURROUND, "Theater 5.1", "192.168.1.88", isEncrypted = true),
                    ),
                    activeSession = SessionBarModel(
                        mode = ActiveMode.PARTY,
                        title = "Singularity",
                        statusLine = "2 phones connected · 2 synced",
                        ledStatus = LedStatus.LIVE,
                        connectedCount = 2,
                    ),
                ),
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
    }

    @Test
    fun partyPlayingOverlay_landscape_darkRight() {
        val track = PartyTrackUi(
            id = "1",
            title = "Singularity",
            artist = "Jon Hopkins",
            album = "Singularity",
            durationMs = 389_000,
            durationText = "6:29",
            formatDesc = "FLAC Lossless",
            ready = true,
            canSave = true,
        )
        captureLandscape("landscape_party_playing_overlay_dark_right.png", leftHanded = false) {
            PartyScreen(
                state = PartyUiState.Active(
                    isHost = true,
                    hostIp = "192.168.1.42",
                    pairingCode = "482917",
                    statusText = "2 phones connected · 2 synced",
                    clockLocked = true,
                    peers = listOf(
                        PhoneChipModel(1, "Pixel 8", LedStatus.LIVE),
                        PhoneChipModel(2, "Galaxy S24", LedStatus.LIVE),
                    ),
                    queue = listOf(track),
                    currentTrackIndex = 0,
                    isPlaying = true,
                    positionMs = 134_000,
                    durationMs = 389_000,
                    channelMode = StereoChannelMode.STEREO,
                    lyrics = PartyLyricsUi(
                        visible = true,
                        isSynced = true,
                        source = "lrclib.net",
                        lines = listOf(
                            "Instrumental intro",
                            "Sub-bass pulse builds",
                            "Main arpeggio enters",
                        ),
                        activeLineIndex = 1,
                        activeLineText = "Sub-bass pulse builds",
                    ),
                ),
                albumArt = sampleArt(),
                hostName = "Studio Pixel",
                undoTrack = null,
                onBack = {},
                onUpdateJoinIp = {},
                onUpdateJoinCode = {},
                onJoin = {},
                onCancelJoin = {},
                onScanForHost = {},
                onScanQrCode = {},
                onStopParty = {},
                onAddSongs = {},
                onPlayPause = {},
                onSeek = {},
                onPrev = {},
                onNext = {},
                onSelectTrack = {},
                onMoveTrack = { _, _ -> },
                onRemoveTrack = {},
                onUndoRemove = {},
                onCommitRemove = {},
                onSaveTrack = {},
                onSaveCurrentTrack = {},
                onSetChannelMode = {},
                onToggleLyrics = {},
                onEnableOnlineLyrics = {},
                onDismissBanner = {},
            )
        }
    }

    @Test
    fun partyFullScreenLyrics_landscape_darkRight() {
        val track = PartyTrackUi(
            id = "1",
            title = "Singularity",
            artist = "Jon Hopkins",
            album = "Singularity",
            durationMs = 389_000,
            durationText = "6:29",
            formatDesc = "FLAC Lossless",
            ready = true,
            canSave = true,
        )
        captureLandscape("landscape_party_fullscreen_lyrics_dark_right.png", leftHanded = false) {
            FullScreenGlassLyricsContent(
                track = track,
                subtitle = "Jon Hopkins · Singularity",
                albumArt = sampleArt(),
                lyrics = PartyLyricsUi(
                    visible = true,
                    isSynced = true,
                    source = "lrclib.net",
                    lines = listOf(
                        "Instrumental intro",
                        "Sub-bass pulse builds",
                        "Main arpeggio enters",
                        "Harmonic shimmer widens",
                    ),
                    activeLineIndex = 1,
                    activeLineText = "Sub-bass pulse builds",
                ),
                isPlaying = true,
                positionMs = 134_000,
                durationMs = 389_000,
                onPlayPause = {},
                onPrev = {},
                onNext = {},
                onSeek = {},
                onDismiss = {},
            )
        }
    }

    @Test
    fun sharedPlayer_landscape_darkRight() {
        captureLandscape("landscape_shared_player_dark_right.png", leftHanded = false) {
            SharedMusicPlayerScreen(
                player = GlobalMediaBarModel(
                    trackId = "1",
                    title = "Singularity",
                    subtitle = "Jon Hopkins · Singularity",
                    artist = "Jon Hopkins",
                    album = "Singularity",
                    isPlaying = true,
                    positionMs = 134_000,
                    durationMs = 389_000,
                    albumArt = sampleArt(),
                    isHost = true,
                    lyrics = PartyLyricsUi(
                        visible = true,
                        isSynced = true,
                        source = "lrclib.net",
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
            )
        }
    }

    @Test
    fun surroundHost_landscape_leftHanded() {
        captureLandscape("landscape_surround_host_left_handed.png", leftHanded = true) {
            SurroundScreenContent(
                uiState = SurroundUiState.HostActive(
                    phase = SurroundUi.PHASE_RUNNING,
                    engineState = SurroundProtocol.STATE_HOST_STREAMING,
                    hostIp = "192.168.1.42",
                    pairingCode = "739204",
                    isStreaming = true,
                    isCalibrating = false,
                    virtual51 = false,
                    trackName = "demo.flac",
                    formatBadge = "FLAC 24-bit",
                    elapsedText = "01:12",
                    slots = listOf(
                        SurroundSlotUi(SurroundRole.FL, "Pixel 8", isActive = true),
                        SurroundSlotUi(SurroundRole.FR, "S24", isActive = true),
                        SurroundSlotUi(SurroundRole.FC),
                        SurroundSlotUi(SurroundRole.LFE),
                        SurroundSlotUi(SurroundRole.SL),
                        SurroundSlotUi(SurroundRole.SR),
                    ),
                    roster = listOf(
                        PhoneChipModel(1, "Pixel 8", LedStatus.LIVE, "FL"),
                        PhoneChipModel(2, "S24", LedStatus.LIVE, "FR"),
                    ),
                    calibrationStatus = "",
                    calibrationResults = emptyList(),
                    calibrateEnabled = true,
                    calibrateDisabledReason = null,
                    telemetry = null,
                    banners = emptyList(),
                    clockFaultRetryAvailable = false,
                ),
                actions = SurroundScreenActions(),
            )
        }
    }

    private fun captureLandscape(
        fileName: String,
        leftHanded: Boolean,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(isLeftHanded = leftHanded, reachMode = true),
                reducedMotion = true,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(SoundShareThemeTokens.colors.bgCanvas),
                ) {
                    content()
                }
            }
        }
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
        composeRule.onNode(isRoot()).captureRoboImage("src/test/snapshots/$fileName")
    }

    private fun sampleArt(): Bitmap {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { color = 0xFF1D2326.toInt() }
        c.drawRect(0f, 0f, 128f, 128f, p)
        p.color = 0xFFCAC1BC.toInt()
        p.style = Paint.Style.STROKE
        p.strokeWidth = 4f
        c.drawCircle(64f, 64f, 42f, p)
        c.drawCircle(64f, 64f, 16f, p)
        return bmp
    }
}
