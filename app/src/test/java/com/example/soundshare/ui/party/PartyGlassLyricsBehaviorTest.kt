package com.example.soundshare.ui.party

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.direct.DirectDuplexScreen
import com.example.soundshare.ui.direct.DirectSendScreen
import com.example.soundshare.ui.home.HomeScreen
import com.example.soundshare.ui.player.SharedMusicPlayerScreen
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyLyricWordUi
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
import com.example.soundshare.ui.state.SurroundUiState
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.surround.SurroundScreenActions
import com.example.soundshare.ui.surround.SurroundScreenContent
import com.example.soundshare.ui.theme.DarkSoundShareColors
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class PartyGlassLyricsBehaviorTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val manyLyrics = (0 until 32).map { idx -> "Synced verse line #$idx holding rhythm" }

    private val sampleTrack = PartyTrackUi(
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

    private val nextRawTrack = PartyTrackUi(
        id = "2",
        title = "02. Blurred.flac",
        artist = "Kiasmos",
        album = "Blurred EP",
        durationMs = 304_000,
        durationText = "5:04",
        formatDesc = "FLAC Lossless",
        ready = true,
        canSave = true,
    )

    @Test
    fun albumThumbnail_rendersAtFullSquareAspectRatio_inSharedPlayer() {
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                PartyScreen(
                    state = PartyUiState.Active(
                        isHost = true,
                        hostIp = "192.168.1.42",
                        pairingCode = "482917",
                        statusText = "1 phone connected",
                        clockLocked = true,
                        peers = emptyList(),
                        queue = listOf(sampleTrack),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        positionMs = 12_000,
                        durationMs = 389_000,
                        channelMode = StereoChannelMode.STEREO,
                        lyrics = PartyLyricsUi(visible = false),
                    ),
                    albumArt = sampleArtwork(),
                    hostName = "Studio Pixel",
                    undoTrack = null,
                    onBack = {},
                )
            }
        }

        // Expand shared player from bottom mini-player
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_music_player_screen").assertIsDisplayed()

        val bounds = composeRule
            .onNodeWithContentDescription("Album artwork for Singularity")
            .getUnclippedBoundsInRoot()
        val widthDp = bounds.right.value - bounds.left.value
        val heightDp = bounds.bottom.value - bounds.top.value
        assertTrue("Thumbnail should expand cleanly (>= 220dp), was $widthDp", widthDp >= 220f)
        assertTrue(
            "Thumbnail should preserve 1:1 aspect ratio ($widthDp x $heightDp)",
            abs(widthDp - heightDp) < 2f,
        )
    }

    @Test
    fun sharedPlayer_expandCollapse_transparentThumbnailLyrics_lockAndTapToSeek() {
        var activeLine by mutableIntStateOf(0)
        var seekRequestedMs by mutableIntStateOf(-1)
        var nextClicks by mutableIntStateOf(0)
        var playPauseClicks by mutableIntStateOf(0)
        val lineStarts = (0 until 32).map { idx -> idx * 4_000L }

        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(),
                reducedMotion = true,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    PartyScreen(
                        state = PartyUiState.Active(
                            isHost = true,
                            hostIp = "192.168.1.42",
                            pairingCode = "482917",
                            statusText = "1 phone connected",
                            clockLocked = true,
                            peers = emptyList(),
                            queue = listOf(sampleTrack, nextRawTrack),
                            currentTrackIndex = 0,
                            isPlaying = true,
                            positionMs = 45_000,
                            durationMs = 389_000,
                            channelMode = StereoChannelMode.STEREO,
                            lyrics = PartyLyricsUi(
                                visible = true,
                                optInRequired = false,
                                isSynced = true,
                                source = "lrclib.net",
                                lines = manyLyrics,
                                activeLineIndex = activeLine,
                                activeLineText = manyLyrics[activeLine],
                                lineStartMs = lineStarts,
                            ),
                        ),
                        albumArt = sampleArtwork(),
                        hostName = "Studio Pixel",
                        undoTrack = null,
                        onBack = {},
                        onPlayPause = { playPauseClicks++ },
                        onNext = { nextClicks++ },
                        onSeek = { seekRequestedMs = it },
                        modifier = Modifier.testTag("party_root"),
                    )
                }
            }
        }

        // Mode screen stays clean without duplicated player or lyrics cards
        composeRule.onAllNodesWithTag("party_player_lyrics_pager").assertCountEquals(0)
        composeRule.onAllNodesWithTag("party_player_card").assertCountEquals(0)
        composeRule.onAllNodesWithTag("party_lyrics_card").assertCountEquals(0)
        composeRule.onNodeWithText("· Next: Blurred").assertIsDisplayed()

        // Persistent frosted-glass bottom mini-player shows time readout & controls
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_time", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNode(
            hasContentDescription("Pause") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.onNode(
            hasContentDescription("Next") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        assertEquals(1, playPauseClicks)
        assertEquals(1, nextClicks)

        // Tap mini-player to morph/expand into SharedMusicPlayerScreen
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_music_player_screen").assertIsDisplayed()

        // Zero radio buttons & zero technical format/LRCLIB clutter
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
            useUnmergedTree = true,
        ).assertCountEquals(0)
        composeRule.onAllNodesWithText("FLAC Lossless", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("lrclib.net", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("LRCLIB", substring = true, useUnmergedTree = true).assertCountEquals(0)

        // Transparent lyrics overlay renders directly on top of the album thumbnail
        composeRule.onNodeWithTag("thumbnail_transparent_lyrics_overlay").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Album artwork for Singularity").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_lock_toggle").assertIsDisplayed()
        composeRule.onNodeWithText("Locked").assertIsDisplayed()

        // Active lyric line is box-free and tracks deep line transitions while locked
        composeRule.runOnIdle { activeLine = 18 }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("lyric_line_active", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Synced verse line #18 holding rhythm").assertIsDisplayed()

        // While Locked, accidental swipe does not enter manual Sync mode
        composeRule.onNodeWithTag("lyrics_lazy_column").performTouchInput {
            swipeUp(startY = bottom, endY = top, durationMillis = 200)
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Sync").assertCountEquals(0)

        // Unlock auto-scroll -> free scroll, tap-to-seek, and Sync re-centering
        composeRule.onNodeWithTag("lyrics_lock_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unlocked").assertIsDisplayed()
        composeRule.onNodeWithText("Sync").assertIsDisplayed()

        // Tapping a visible synced line seeks directly to its exact timestamp
        composeRule.onNodeWithContentDescription("Synced verse line #18 holding rhythm")
            .performScrollTo()
            .performClick()
        assertEquals(18 * 4_000, seekRequestedMs)

        // Tapping Sync re-locks auto-scroll back to active line
        composeRule.onNodeWithText("Sync").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Locked").assertIsDisplayed()

        // Swipe down collapses SharedMusicPlayerScreen back to floating_media_bar
        composeRule.onNodeWithTag("shared_music_player_screen").performTouchInput {
            swipeDown(startY = 80f, endY = 620f, durationMillis = 220)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        composeRule.onAllNodesWithTag("shared_music_player_screen").assertCountEquals(0)
    }

    @Test
    fun sharedPlayer_wordSweepAndLetterShatterRestoreOnUnlock() {
        var posMs by mutableIntStateOf(1_500)
        var seekMs by mutableIntStateOf(-1)
        val line0Words = listOf(
            PartyLyricWordUi("Past", 0L, 1_000L),
            PartyLyricWordUi("Glowing", 1_000L, 2_000L),
            PartyLyricWordUi("Upcoming", 2_000L, 3_000L),
        )
        val line1Words = listOf(
            PartyLyricWordUi("Second", 3_000L, 4_000L),
            PartyLyricWordUi("Line", 4_000L, 5_000L),
        )
        val lyrics = PartyLyricsUi(
            visible = true,
            isSynced = true,
            source = "lrclib.net",
            lines = listOf("Past Glowing Upcoming", "Second Line"),
            activeLineIndex = 0,
            activeLineText = "Past Glowing Upcoming",
            lineStartMs = listOf(0L, 3_000L),
            lineEndMs = listOf(3_000L, 5_000L),
            lineWords = listOf(line0Words, line1Words),
        )

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                SharedMusicPlayerScreen(
                    player = GlobalMediaBarModel(
                        trackId = "1",
                        title = "Singularity",
                        subtitle = "Jon Hopkins",
                        artist = "Jon Hopkins",
                        album = "Singularity",
                        isPlaying = false,
                        positionMs = posMs,
                        durationMs = 10_000,
                        albumArt = sampleArtwork(),
                        isHost = true,
                        lyrics = lyrics,
                    ),
                    onCollapse = {},
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = { seekMs = it },
                    onToggleMute = {},
                    onVolumeChange = {},
                    onResync = {},
                    onLeaveSession = {},
                )
            }
        }

        // At t=1500ms while Locked: "Past" shatters letter by letter, "Glowing" sweeps active.
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("thumbnail_transparent_lyrics_overlay").assertIsDisplayed()
        composeRule.onAllNodesWithText("lrclib.net", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithTag("lyric_word_dissolved", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodesWithTag("lyric_word_active", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNodeWithText("Glowing").assertIsDisplayed()
        composeRule.onNodeWithText("Upcoming").assertIsDisplayed()

        // Advance to t=2500ms: "Glowing" transitions into shattered past word, "Upcoming" becomes active.
        composeRule.runOnIdle { posMs = 2_500 }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("lyric_word_dissolved", useUnmergedTree = true).assertCountEquals(2)
        composeRule.onAllNodesWithTag("lyric_word_active", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onNodeWithText("Upcoming").assertIsDisplayed()

        // Unlock restores full readable words immediately & allows tap-to-seek on any line
        composeRule.onNodeWithTag("lyrics_lock_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("lyric_word_dissolved", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Past").assertIsDisplayed()
        composeRule.onNodeWithText("Glowing").assertIsDisplayed()
        composeRule.onNodeWithText("Sync").assertIsDisplayed()

        composeRule.onNodeWithContentDescription("Second Line").performClick()
        assertEquals(3_000, seekMs)
    }

    @Test
    fun artworkError_rendersSolidRedSurfaceAndRevertsBackdropToDefaultNeutral() {
        var hostView: View? = null
        composeRule.setContent {
            hostView = LocalView.current
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                PartyScreen(
                    state = PartyUiState.Active(
                        isHost = true,
                        hostIp = "192.168.1.42",
                        pairingCode = "482917",
                        statusText = "2 phones connected",
                        clockLocked = true,
                        peers = emptyList(),
                        queue = listOf(sampleTrack),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        positionMs = 42_000,
                        durationMs = 389_000,
                        channelMode = StereoChannelMode.STEREO,
                        isAlbumArtError = true,
                    ),
                    albumArt = null,
                    albumArtError = true,
                    hostName = "Studio Pixel",
                    onBack = {},
                )
            }
        }

        // Expand SharedMusicPlayerScreen from mini-player
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("album_art_error_surface").assertIsDisplayed()

        // Sample pixel inside album_art_error_surface must be solid #D32F2F,
        // while backdrop stays default #0D1112 (no red tint bleed into app backdrop).
        val errorBounds = composeRule.onNodeWithTag("album_art_error_surface").getUnclippedBoundsInRoot()
        val view = requireNotNull(hostView)
        val density = view.resources.displayMetrics.density
        val bitmap = Bitmap.createBitmap(view.width.coerceAtLeast(1), view.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        composeRule.runOnIdle { view.draw(Canvas(bitmap)) }

        val errPxX = (((errorBounds.left.value + 16f) * density).toInt()).coerceIn(0, bitmap.width - 1)
        val errPxY = (((errorBounds.top.value + 16f) * density).toInt()).coerceIn(0, bitmap.height - 1)
        assertEquals(ARTWORK_ERROR_SURFACE_COLOR.toArgb(), bitmap.getPixel(errPxX, errPxY))

        val backdropTopPx = bitmap.getPixel((bitmap.width * 0.22f).toInt().coerceIn(0, bitmap.width - 1), 2)
        assertEquals(DarkSoundShareColors.bgCanvas.toArgb(), backdropTopPx)
    }

    @Test
    fun rawFilename_stripsExtensionTrackPrefixAndTechnicalLabelsEverywhere() {
        val rawTrack = PartyTrackUi(
            id = "raw-1",
            title = "01 - Singularity.m4a",
            artist = "Jon Hopkins",
            album = "Singularity",
            durationMs = 389_000,
            durationText = "6:29",
            formatDesc = "FLAC Lossless",
            ready = true,
            canSave = true,
        )

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                PartyScreen(
                    state = PartyUiState.Active(
                        isHost = true,
                        hostIp = "192.168.1.42",
                        pairingCode = "482917",
                        statusText = "1 phone connected",
                        clockLocked = true,
                        peers = emptyList(),
                        queue = listOf(rawTrack, nextRawTrack),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        positionMs = 45_000,
                        durationMs = 389_000,
                        channelMode = StereoChannelMode.STEREO,
                        lyrics = PartyLyricsUi(visible = false),
                    ),
                    albumArt = sampleArtwork(),
                    hostName = "Studio Pixel",
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithText(".m4a", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(".flac", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("01 -", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("FLAC Lossless", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNodeWithText("· Next: Blurred").assertIsDisplayed()

        // Expand shared player and verify no technical labels appear there either
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("shared_music_player_screen")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onAllNodesWithText("FLAC Lossless", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun receiverMode_showsReceiverControlsWithoutHostNextOrSeek_andLyricsAreReadOnly() {
        var seekRequestedMs by mutableIntStateOf(-1)
        var nextClicks by mutableIntStateOf(0)
        var muteClicks by mutableIntStateOf(0)
        var resyncClicks by mutableIntStateOf(0)
        var leaveClicks by mutableIntStateOf(0)
        var volumeChanged = -1f
        val lineStarts = (0 until 32).map { idx -> idx * 4_000L }

        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(),
                reducedMotion = true,
            ) {
                PartyScreen(
                    state = PartyUiState.Active(
                        isHost = false,
                        hostIp = "192.168.1.42",
                        pairingCode = "",
                        statusText = "Connected to Living Room",
                        clockLocked = true,
                        peers = emptyList(),
                        queue = listOf(sampleTrack),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        positionMs = 45_000,
                        durationMs = 389_000,
                        channelMode = StereoChannelMode.LEFT,
                        isMuted = false,
                        localVolume = 0.7f,
                        lyrics = PartyLyricsUi(
                            visible = true,
                            optInRequired = false,
                            isSynced = true,
                            source = "lrclib.net",
                            lines = manyLyrics,
                            activeLineIndex = 2,
                            activeLineText = manyLyrics[2],
                            lineStartMs = lineStarts,
                        ),
                    ),
                    albumArt = sampleArtwork(),
                    hostName = "Living Room",
                    onBack = {},
                    onStopParty = { leaveClicks++ },
                    onNext = { nextClicks++ },
                    onSeek = { seekRequestedMs = it },
                    onToggleMute = { muteClicks++ },
                    onSetVolume = { volumeChanged = it },
                    onResync = { resyncClicks++ },
                )
            }
        }

        composeRule.waitForIdle()

        // Receiver mini-player controls (no destructive Leave/Stop button).
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_resync_button").assertIsDisplayed()
        composeRule.onAllNodesWithTag("media_bar_leave_button").assertCountEquals(0)
        composeRule.onAllNodesWithTag("media_bar_stop_button").assertCountEquals(0)
        composeRule.onNodeWithTag("media_bar_scrubber").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_scrubber").performClick()
        assertEquals(-1, seekRequestedMs)

        composeRule.onNodeWithTag("media_bar_mute_button").performClick()
        composeRule.onNodeWithTag("media_bar_resync_button").performClick()

        // Expand SharedMusicPlayerScreen from mini-player
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()

        // Host-only transport & interactive seek must never appear in Receiver mode.
        composeRule.onAllNodesWithTag("host_transport_controls").assertCountEquals(0)
        composeRule.onAllNodesWithTag("host_scrubber").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Next", useUnmergedTree = true).assertCountEquals(0)

        // Receiver controls & read-only progress track in the Shared Player.
        composeRule.onNodeWithTag("receiver_transport_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_synced_badge").assertIsDisplayed()
        composeRule.onNodeWithText("Receiver · Synced · Left").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_volume_slider").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_resync_button").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_leave_button").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_progress_track").assertIsDisplayed()

        composeRule.onNodeWithTag("receiver_progress_track").performClick()
        assertEquals(-1, seekRequestedMs)

        // Verify Receiver lyrics are read-only before leaving session
        composeRule.onNodeWithTag("lyrics_lock_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Unlocked").assertIsDisplayed()
        composeRule.onNodeWithText("Sync").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_lazy_column").performTouchInput {
            swipeUp(startY = bottom, endY = top, durationMillis = 200)
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Synced verse line #18 holding rhythm")
            .performScrollTo()
            .performClick()
        assertEquals(-1, seekRequestedMs)

        // Trigger Mute / Volume / Re-sync / Leave callbacks from Shared Player
        composeRule.onNodeWithTag("receiver_volume_slider")
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.42f) }
        assertTrue("Expected volume callback >= 0f, was $volumeChanged", abs(volumeChanged - 0.42f) < 0.05f)
        composeRule.onNodeWithTag("receiver_mute_button").performClick()
        composeRule.onNodeWithTag("receiver_resync_button").performClick()
        composeRule.onNodeWithTag("receiver_leave_button").performClick()
        composeRule.waitForIdle()
        assertEquals(2, muteClicks)
        assertEquals(2, resyncClicks)
        assertEquals(1, leaveClicks)
        assertEquals(0, nextClicks)
        composeRule.onAllNodesWithTag("shared_music_player_screen").assertCountEquals(0)
    }

    @Test
    fun sharedPlayer_supportsStreamAndSurroundModesWithoutTechnicalLabels() {
        var activePlayer by mutableStateOf(
            GlobalMediaBarModel(
                trackId = "stream-1",
                title = "03 - Midnight City.mp3",
                subtitle = "M83 · 48.0 kHz · Stereo · 16-bit",
                isPlaying = true,
                positionMs = 0,
                durationMs = 0,
                albumArt = sampleArtwork(),
                isHost = true,
                mode = ActiveMode.DIRECT_SEND,
                elapsedText = "01:42",
                canPlayPause = true,
                canPrev = false,
                canNext = false,
                canSeek = false,
            ),
        )

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                SharedMusicPlayerScreen(
                    player = activePlayer,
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

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Midnight City").assertIsDisplayed()
        composeRule.onNodeWithText("M83").assertIsDisplayed()
        composeRule.onAllNodesWithText(".mp3", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("48.0 kHz", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("16-bit", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithTag("host_transport_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_indicator").assertIsDisplayed()

        // Switch to 5.1 Surround Receiver mode with channel badge "SL"
        composeRule.runOnIdle {
            activePlayer = GlobalMediaBarModel(
                trackId = "surround-1",
                title = "Time (5.1).flac",
                subtitle = "Surround Left",
                isPlaying = true,
                positionMs = 0,
                durationMs = 0,
                isHost = false,
                isSynced = true,
                mode = ActiveMode.SURROUND,
                artist = "Surround Left",
                channelBadge = "SL",
                isLiveStream = true,
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Time (5.1)").assertIsDisplayed()
        composeRule.onAllNodesWithText(".flac", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Receiver · Synced · SL").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_transport_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_progress_track").assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_indicator").assertIsDisplayed()
        composeRule.onAllNodesWithText("00:00", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun sharedPlayer_bottomDockAndFullScreenLyrics_workEndToEnd() {
        var openActiveClicks = 0
        var openQueueClicks = 0
        var seekMs = -1
        val lineStarts = listOf(0L, 4_000L, 8_000L)

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                SharedMusicPlayerScreen(
                    player = GlobalMediaBarModel(
                        trackId = "1",
                        title = "Singularity",
                        subtitle = "Jon Hopkins",
                        artist = "Jon Hopkins",
                        album = "Singularity",
                        isPlaying = true,
                        positionMs = 2_000,
                        durationMs = 389_000,
                        albumArt = sampleArtwork(),
                        isHost = true,
                        mode = ActiveMode.PARTY,
                        connectedCount = 2,
                        hasQueue = true,
                        lyrics = PartyLyricsUi(
                            visible = true,
                            isSynced = true,
                            lines = listOf("First verse", "Second verse", "Third verse"),
                            activeLineIndex = 0,
                            activeLineText = "First verse",
                            lineStartMs = lineStarts,
                        ),
                    ),
                    onCollapse = {},
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = { seekMs = it },
                    onToggleMute = {},
                    onVolumeChange = {},
                    onResync = {},
                    onLeaveSession = {},
                    onOpenActiveMode = { openActiveClicks++ },
                    onOpenQueue = { openQueueClicks++ },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_player_bottom_dock").assertIsDisplayed()
        composeRule.onNodeWithTag("shared_player_dock_active_mode").performClick()
        composeRule.onNodeWithTag("shared_player_dock_queue").performClick()
        assertEquals(1, openActiveClicks)
        assertEquals(1, openQueueClicks)

        // Open Full-Screen Lyrics via thumbnail expand icon
        composeRule.onNodeWithTag("thumbnail_lyrics_fullscreen").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_player_fullscreen_lyrics").assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_lock_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Second verse").performClick()
        assertEquals(4_000, seekMs)

        // Close Full-Screen Lyrics back to main SharedMusicPlayerScreen
        composeRule.onNodeWithTag("fullscreen_lyrics_close").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("shared_player_fullscreen_lyrics").assertCountEquals(0)
        composeRule.onNodeWithTag("shared_player_bottom_dock").assertIsDisplayed()
    }

    @Test
    fun miniPlayer_longArtistKeepsTimeVisible_andSupportsSwipeUpAndSkipGestures() {
        var openClicks = 0
        var swipeNextClicks = 0
        var swipePrevClicks = 0

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                FloatingGlassMediaBar(
                    media = GlobalMediaBarModel(
                        trackId = "long-1",
                        title = "Singularity",
                        subtitle = "Extremely Long Artist Collaboration Name Featuring Many Guests",
                        artist = "Extremely Long Artist Collaboration Name Featuring Many Guests",
                        isPlaying = true,
                        positionMs = 110_000,
                        durationMs = 260_000,
                        albumArt = sampleArtwork(),
                        isHost = true,
                        hasNext = true,
                        canPrev = true,
                        canNext = true,
                    ),
                    onPlayPause = {},
                    onNext = {},
                    onSeek = {},
                    onOpenPlayer = { openClicks++ },
                    onSwipeNext = { swipeNextClicks++ },
                    onSwipePrevious = { swipePrevClicks++ },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("media_bar_time", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("1:50 / 4:20", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithTag("media_bar_stop_button").assertCountEquals(0)

        composeRule.onNodeWithTag("floating_media_bar").performTouchInput {
            swipeLeft(startX = right * 0.7f, endX = left * 0.2f + 10f, durationMillis = 120)
        }
        composeRule.onNodeWithTag("floating_media_bar").performTouchInput {
            swipeRight(startX = left + 40f, endX = right * 0.8f, durationMillis = 120)
        }
        composeRule.onNodeWithTag("floating_media_bar").performTouchInput {
            swipeUp(startY = bottom - 20f, endY = top - 140f, durationMillis = 120)
        }
        composeRule.waitForIdle()
        assertEquals(1, swipeNextClicks)
        assertEquals(1, swipePrevClicks)
        assertEquals(1, openClicks)
    }

    @Test
    fun partyScreen_inviteCardConnectedDevicesUpNext_andStopConfirmationDialog() {
        var stopCalls = 0
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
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
                        queue = listOf(sampleTrack, nextRawTrack),
                        currentTrackIndex = 0,
                        isPlaying = true,
                        positionMs = 45_000,
                        durationMs = 389_000,
                        channelMode = StereoChannelMode.STEREO,
                    ),
                    albumArt = sampleArtwork(),
                    hostName = "Studio Pixel",
                    onStopParty = { stopCalls++ },
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_invite_card").assertIsDisplayed()
        composeRule.onNodeWithTag("party_connected_devices_card").assertIsDisplayed()
        composeRule.onNodeWithText("Pixel 8").assertIsDisplayed()
        composeRule.onNodeWithTag("party_up_next_card").assertIsDisplayed()
        composeRule.onNodeWithText("Blurred").assertIsDisplayed()

        // Holding Stop party triggers confirmation dialog when receivers are connected
        composeRule.onNodeWithText("Stop party").performTouchInput {
            down(center)
            advanceEventTime(1350L)
            up()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_stop_confirm_dialog").assertIsDisplayed()
        assertEquals(0, stopCalls)

        composeRule.onNodeWithText("Keep playing").performClick()
        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("party_stop_confirm_dialog").assertCountEquals(0)
        assertEquals(0, stopCalls)
    }

    @Test
    fun partyScreen_emptyHost_showsZeroJoinedAndNoGiantQr() {
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                PartyScreen(
                    state = PartyUiState.Active(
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
                    ),
                    hostName = "Studio Pixel",
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Party").assertIsDisplayed()
        composeRule.onNodeWithText("0 joined").assertIsDisplayed()
        composeRule.onNodeWithTag("party_invite_card").assertIsDisplayed()
        composeRule.onNodeWithText("No listeners yet", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("party_this_phone_output_card").assertIsDisplayed()
        composeRule.onNodeWithText("Queue · Empty", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("No songs in queue yet", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Waiting for phones to join", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText(
            "Others on the same Wi-Fi can scan this code or enter the pairing code.",
            useUnmergedTree = true,
        ).assertCountEquals(0)
    }

    @Test
    fun liveStream_miniPlayerAndScrubber_hideZeroTimerAndShowLiveBadge() {
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                Box(modifier = Modifier.fillMaxSize()) {
                    FloatingGlassMediaBar(
                        media = GlobalMediaBarModel(
                            trackId = "live-1",
                            title = "Blurred",
                            subtitle = "Kiasmos",
                            artist = "Kiasmos",
                            isPlaying = true,
                            positionMs = 0,
                            durationMs = 240_000,
                            isHost = true,
                            mode = ActiveMode.DIRECT_SEND,
                            elapsedText = "00:00",
                            canPlayPause = true,
                            canSeek = false,
                            isLiveStream = true,
                        ),
                        onPlayPause = {},
                        onNext = {},
                        onSeek = {},
                    )
                    AppleMusicPlayerScrubber(
                        positionMs = 0,
                        durationMs = 240_000,
                        interactive = true,
                        onSeek = {},
                        isLiveStream = true,
                        isLiveActive = true,
                        liveElapsedText = "00:00",
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("media_bar_live_badge", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_live_bar", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_bar", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("scrubber_live_indicator", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("00:00", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("-4:00", useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun directScreens_hideTechnicalStringsAndShowHostStopVsPeerLeave() {
        var isDuplexHost by mutableStateOf(true)
        var showSend by mutableStateOf(true)
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                if (showSend) {
                    DirectSendScreen(
                        state = DirectSendUiState.Live(
                            deviceIp = "192.168.1.42",
                            presetLabel = "192.0 kHz Hi-Res · PCM 24-bit Stereo (9.2 Mbps raw) [Hi-Res]",
                            connectionStatus = "Waiting for listeners…",
                            receiverCount = 0,
                            nowPlaying = DirectNowPlaying(
                                title = "Hi-Res Stream",
                                subtitle = "192.0 kHz · Stereo · 24-bit Hi-Res PCM",
                                elapsedText = "00:00",
                                isLive = true,
                                isPaused = false,
                            ),
                            telemetry = TelemetrySummary(
                                headline = "0 kbps · --",
                                metrics = listOf(
                                    TelemetryMetric("Format", "192.0 kHz Hi-Res · PCM 24-bit Stereo"),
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
                    )
                } else {
                    DirectDuplexScreen(
                        state = DirectDuplexUiState.Live(
                            isHost = isDuplexHost,
                            peerIp = "192.168.1.42",
                            connectionStatus = if (isDuplexHost) {
                                "Waiting for other phone on port 5003…"
                            } else {
                                "Connected — Full Duplex"
                            },
                            isConnected = !isDuplexHost,
                            nowPlaying = DirectNowPlaying(
                                title = "Full Duplex Stream",
                                subtitle = "48.0 kHz · Stereo · 16-bit",
                                elapsedText = "00:00",
                                isLive = true,
                                isPaused = false,
                            ),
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
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("direct_send_invite_card").assertIsDisplayed()
        composeRule.onNodeWithText("Waiting for a listener", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("192.0 kHz Hi-Res", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Hi-Res Stream", useUnmergedTree = true).assertCountEquals(0)

        composeRule.runOnIdle { showSend = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("direct_duplex_invite_card").assertIsDisplayed()
        composeRule.onNodeWithText("Listening on (this phone)", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Stop", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("port 5003", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Full Duplex Stream", useUnmergedTree = true).assertCountEquals(0)

        composeRule.runOnIdle { isDuplexHost = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Leave", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Other phone’s IP", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("Full Duplex", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun surroundHost_calibrateInRoomMapHeader_virtual51Switch_andCollapsedDetails() {
        var isPlayingWithSpeakers by mutableStateOf(false)
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                SurroundScreenContent(
                    uiState = SurroundUiState.HostActive(
                        phase = SurroundUi.PHASE_RUNNING,
                        engineState = if (isPlayingWithSpeakers) {
                            SurroundProtocol.STATE_HOST_STREAMING
                        } else {
                            SurroundProtocol.STATE_HOST_LISTENING
                        },
                        hostIp = "192.168.1.42",
                        pairingCode = "739204",
                        isStreaming = isPlayingWithSpeakers,
                        isCalibrating = false,
                        virtual51 = false,
                        trackName = if (isPlayingWithSpeakers) "Time.flac" else "",
                        formatBadge = if (isPlayingWithSpeakers) "FLAC" else "",
                        elapsedText = if (isPlayingWithSpeakers) "01:12" else "",
                        slots = listOf(
                            SurroundSlotUi(SurroundRole.FL, if (isPlayingWithSpeakers) "Pixel 8" else null, isActive = isPlayingWithSpeakers),
                            SurroundSlotUi(SurroundRole.FC),
                            SurroundSlotUi(SurroundRole.FR),
                            SurroundSlotUi(SurroundRole.LFE),
                            SurroundSlotUi(SurroundRole.SL),
                            SurroundSlotUi(SurroundRole.SR),
                        ),
                        roster = if (isPlayingWithSpeakers) {
                            listOf(PhoneChipModel(1, "Pixel 8", LedStatus.LIVE, "FL", canRemove = true))
                        } else {
                            emptyList()
                        },
                        calibrationStatus = "",
                        calibrationResults = emptyList(),
                        calibrateEnabled = isPlayingWithSpeakers,
                        calibrateDisabledReason = if (isPlayingWithSpeakers) null else "Play audio and wait for speakers.",
                        telemetry = null,
                        banners = emptyList(),
                        clockFaultRetryAvailable = false,
                    ),
                    actions = SurroundScreenActions(),
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("surround_invite_card").assertIsDisplayed()
        composeRule.onNodeWithTag("surround_room_calibrate").performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Details").performScrollTo().assertIsDisplayed()
        composeRule.onAllNodesWithText("±0.1%", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Details").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("±0.1%", substring = true, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.runOnIdle { isPlayingWithSpeakers = true }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("surround_room_calibrate").performScrollTo().assertIsEnabled()
        composeRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch),
            useUnmergedTree = true,
        ).assertIsDisplayed()
    }

    @Test
    fun liveStream_miniPlayer_showsWaitingStatusWithoutSyncedPlaybackOrDuplicateLive() {
        var connectedCount by mutableIntStateOf(0)
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                Box(modifier = Modifier.fillMaxSize()) {
                    FloatingGlassMediaBar(
                        media = GlobalMediaBarModel(
                            trackId = "duplex-live",
                            title = "Two-way audio",
                            subtitle = "",
                            artist = if (connectedCount > 0) "Live" else "",
                            isPlaying = true,
                            positionMs = 0,
                            durationMs = 0,
                            isHost = true,
                            mode = ActiveMode.DIRECT_DUPLEX,
                            elapsedText = "",
                            canPlayPause = true,
                            canSeek = false,
                            connectedCount = connectedCount,
                            isSynced = connectedCount > 0,
                            isLiveStream = true,
                        ),
                        onPlayPause = {},
                        onNext = {},
                        onSeek = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithText("Two-way audio", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Waiting for peer", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onAllNodesWithText("Synced playback", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onAllNodesWithText("Full Duplex Stream", useUnmergedTree = true).assertCountEquals(0)

        composeRule.runOnIdle { connectedCount = 1 }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("LIVE", useUnmergedTree = true).assertCountEquals(1)
        composeRule.onAllNodesWithText("LIVE", ignoreCase = true, useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun homeScreen_disablesUnavailableQrScanner_andAutoClearsSnackbar() {
        var dismissed = false
        var scannerNotice by mutableStateOf<String?>("QR scanner temporarily unavailable")
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                HomeScreen(
                    state = HomeUiState.Ready(isScanning = false, nearbyHosts = emptyList()),
                    onRefresh = {},
                    onNearbyHostClick = {},
                    onHostClick = {},
                    onScanQrClick = {},
                    onEnterCodeClick = {},
                    onSettingsClick = {},
                    onOpenActiveSession = {},
                    onStopActiveSession = {},
                    scanQrAvailable = false,
                    scannerNotice = scannerNotice,
                    onDismissScannerNotice = {
                        dismissed = true
                        scannerNotice = null
                    },
                    hapticEnabled = false,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_scan_qr_button").assertIsNotEnabled()
        composeRule.onNodeWithText("No nearby hosts", useUnmergedTree = true).assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(5_000L)
        composeRule.waitForIdle()
        assertTrue(dismissed)
    }

    @Test
    fun homeScreen_showsSingleSessionBarWhenDocked_andTopPillOnlyWhenSessionBarSuppressed() {
        val session = SessionBarModel(
            mode = ActiveMode.PARTY,
            title = "Party",
            statusLine = "Hosting · Waiting for phones to join",
            ledStatus = LedStatus.CONNECTING,
            connectedCount = 0,
        )
        var dockedSession by mutableStateOf<SessionBarModel?>(session)
        var bannerSession by mutableStateOf<SessionBarModel?>(session)

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                HomeScreen(
                    state = HomeUiState.Ready(
                        isScanning = false,
                        nearbyHosts = emptyList(),
                        activeSession = dockedSession,
                    ),
                    onRefresh = {},
                    onNearbyHostClick = {},
                    onHostClick = {},
                    onScanQrClick = {},
                    onEnterCodeClick = {},
                    onSettingsClick = {},
                    onOpenActiveSession = {},
                    onStopActiveSession = {},
                    activeSessionBanner = bannerSession,
                    hapticEnabled = false,
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("home_active_session_pill", useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNodeWithText("Hosting · Waiting for phones to join", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Stop", useUnmergedTree = true).assertIsDisplayed()

        composeRule.runOnIdle { dockedSession = null }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("home_active_session_pill", useUnmergedTree = true).assertIsDisplayed()
    }

    private fun sampleArtwork(): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { color = 0xFF282F32.toInt() }
        c.drawRect(0f, 0f, 256f, 256f, p)
        return bmp
    }
}
