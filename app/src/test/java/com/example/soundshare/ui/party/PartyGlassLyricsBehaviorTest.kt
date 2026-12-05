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
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import com.example.soundshare.ui.state.PartyLyricWordUi
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.StereoChannelMode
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

    @Test
    fun albumThumbnail_rendersAtFullSquareAspectRatio() {
        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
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

        val bounds = composeRule
            .onNodeWithContentDescription("Album artwork for Singularity")
            .getUnclippedBoundsInRoot()
        val widthDp = bounds.right.value - bounds.left.value
        val heightDp = bounds.bottom.value - bounds.top.value
        assertTrue("Thumbnail should expand to full width (>= 280dp), was $widthDp", widthDp >= 280f)
        assertTrue(
            "Thumbnail should preserve 1:1 aspect ratio ($widthDp x $heightDp)",
            abs(widthDp - heightDp) < 2f,
        )
    }

    @Test
    fun separatedPlayerAndLyricsPager_noRadioControls_lockAndTapToSeek() {
        var activeLine by mutableIntStateOf(0)
        var seekRequestedMs by mutableIntStateOf(-1)
        var nextClicks by mutableIntStateOf(0)
        var playPauseClicks by mutableIntStateOf(0)
        val lineStarts = (0 until 32).map { idx -> idx * 4_000L }

        composeRule.setContent {
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                ergonomics = SoundShareErgonomics(),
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
                            queue = listOf(sampleTrack),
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

        // Portrait starts on the Player card without overlapping lyrics on the thumbnail
        composeRule.onNodeWithTag("party_player_lyrics_pager").assertIsDisplayed()
        composeRule.onNodeWithTag("party_player_card").assertIsDisplayed()
        composeRule.onAllNodesWithTag("thumbnail_transparent_lyrics_overlay").assertCountEquals(0)

        // Zero radio buttons or radio-role controls in the Party UI
        composeRule.onAllNodes(
            SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton),
            useUnmergedTree = true,
        ).assertCountEquals(0)

        // Persistent frosted-glass bottom media bar shows time readout & controls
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

        // Switch cleanly to separated Lyrics card via Lyrics pill button
        composeRule.onNodeWithTag("party_open_lyrics_page_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_lyrics_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("lyrics_lock_toggle").assertIsDisplayed()
        composeRule.onNodeWithText("Locked").assertIsDisplayed()

        // Locked auto-scroll tracks deep line transitions
        composeRule.runOnIdle { activeLine = 18 }
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Synced verse line #18 holding rhythm").assertIsDisplayed()

        // While Locked, accidental swipe does not enter manual Sync mode
        composeRule.onNodeWithTag("lyrics_lazy_column").performTouchInput {
            swipeUp(startY = bottom, endY = top, durationMillis = 200)
        }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("Sync").assertCountEquals(0)

        // Unlock auto-scroll -> free scroll, tap-to-seek, and Sync re-centering
        composeRule.onNodeWithText("1 phone connected").performScrollTo()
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
        composeRule.onNodeWithText("Sync").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_lyrics_card").performScrollTo()
        composeRule.onNodeWithText("Locked").assertIsDisplayed()
    }

    @Test
    fun lyricsCardAndFullScreen_wordSweepAndLetterShatterRestoreOnUnlock() {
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
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
                FullScreenGlassLyricsContent(
                    track = sampleTrack,
                    subtitle = "Jon Hopkins · Singularity",
                    albumArt = sampleArtwork(),
                    lyrics = lyrics,
                    isPlaying = false,
                    positionMs = posMs,
                    durationMs = 10_000,
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = { seekMs = it },
                    onDismiss = {},
                )
            }
        }

        // At t=1500ms while Locked: "Past" shatters letter by letter, "Glowing" sweeps active.
        composeRule.waitForIdle()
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
    fun rawFilename_stripsExtensionAndTrackPrefixInPlayerAndMiniPlayer() {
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
                        queue = listOf(rawTrack),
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
        composeRule.onAllNodesWithText("01 -", substring = true, useUnmergedTree = true).assertCountEquals(0)
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("party_player_card")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
        composeRule.onNode(
            hasText("Singularity") and hasAnyAncestor(hasTestTag("floating_media_bar")),
            useUnmergedTree = true,
        ).assertIsDisplayed()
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
                        channelMode = StereoChannelMode.STEREO,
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

        // Host-only transport & interactive seek must never appear in Receiver mode.
        composeRule.onAllNodesWithTag("host_transport_controls").assertCountEquals(0)
        composeRule.onAllNodesWithTag("host_scrubber").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Next", useUnmergedTree = true).assertCountEquals(0)

        // Receiver controls & read-only progress track in the Player card.
        composeRule.onNodeWithTag("receiver_transport_controls").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_synced_badge").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_mute_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_volume_slider").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_resync_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_leave_button").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_progress_track").performScrollTo().assertIsDisplayed()

        // Receiver mini-player controls.
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_mute_button").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_resync_button").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_leave_button").assertIsDisplayed()
        composeRule.onNodeWithTag("media_bar_scrubber").assertIsDisplayed()

        // Progress tracks are non-interactive on Receiver.
        composeRule.onNodeWithTag("receiver_progress_track").performScrollTo().performClick()
        composeRule.onNodeWithTag("media_bar_scrubber").performClick()
        assertEquals(-1, seekRequestedMs)

        // Trigger Mute / Volume / Re-sync / Leave callbacks from Player card & mini-player.
        composeRule.onNodeWithTag("receiver_volume_slider")
            .performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(0.42f) }
        assertTrue("Expected volume callback >= 0f, was $volumeChanged", abs(volumeChanged - 0.42f) < 0.05f)
        composeRule.onNodeWithTag("receiver_mute_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("receiver_resync_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("receiver_leave_button").performScrollTo().performClick()
        composeRule.onNodeWithTag("media_bar_mute_button").performClick()
        composeRule.onNodeWithTag("media_bar_resync_button").performClick()
        composeRule.onNodeWithTag("media_bar_leave_button").performClick()
        assertEquals(2, muteClicks)
        assertEquals(2, resyncClicks)
        assertEquals(2, leaveClicks)
        assertEquals(0, nextClicks)

        // Switch to Lyrics card, unlock for free read-only scroll, and confirm tapping lines does not seek.
        composeRule.onNodeWithTag("party_open_lyrics_page_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("party_lyrics_card").performScrollTo().assertIsDisplayed()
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
    }

    @Test
    fun fullScreenLyrics_receiverMode_showsReceiverControlsAndReadOnlyLyrics() {
        var seekMs by mutableIntStateOf(-1)
        var muteClicks by mutableIntStateOf(0)
        var resyncClicks by mutableIntStateOf(0)
        var leaveClicks by mutableIntStateOf(0)
        val line0Words = listOf(PartyLyricWordUi("First", 0L, 1_500L))
        val line1Words = listOf(PartyLyricWordUi("Second", 1_500L, 3_000L))
        val lyrics = PartyLyricsUi(
            visible = true,
            isSynced = true,
            source = "lrclib.net",
            lines = listOf("First Line", "Second Line"),
            activeLineIndex = 0,
            activeLineText = "First Line",
            lineStartMs = listOf(0L, 1_500L),
            lineEndMs = listOf(1_500L, 3_000L),
            lineWords = listOf(line0Words, line1Words),
        )

        composeRule.setContent {
            SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
                FullScreenGlassLyricsContent(
                    track = sampleTrack,
                    subtitle = "Jon Hopkins · Singularity",
                    albumArt = sampleArtwork(),
                    lyrics = lyrics,
                    isPlaying = true,
                    positionMs = 500,
                    durationMs = 10_000,
                    onPlayPause = {},
                    onPrev = {},
                    onNext = {},
                    onSeek = { seekMs = it },
                    onDismiss = {},
                    isHost = false,
                    isSynced = true,
                    isMuted = false,
                    localVolume = 0.6f,
                    onToggleMute = { muteClicks++ },
                    onVolumeChange = {},
                    onResync = { resyncClicks++ },
                    onLeaveSession = { leaveClicks++ },
                )
            }
        }

        composeRule.waitForIdle()
        composeRule.onAllNodesWithTag("host_transport_controls").assertCountEquals(0)
        composeRule.onAllNodesWithTag("host_scrubber").assertCountEquals(0)
        composeRule.onAllNodesWithContentDescription("Next", useUnmergedTree = true).assertCountEquals(0)

        composeRule.onNodeWithTag("receiver_transport_controls").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_synced_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_progress_track").assertIsDisplayed()
        composeRule.onNodeWithTag("receiver_mute_button").performClick()
        composeRule.onNodeWithTag("receiver_resync_button").performClick()
        composeRule.onNodeWithTag("receiver_leave_button").performClick()
        assertEquals(1, muteClicks)
        assertEquals(1, resyncClicks)
        assertEquals(1, leaveClicks)

        composeRule.onNodeWithTag("lyrics_lock_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription("Second Line").performClick()
        assertEquals(-1, seekMs)
    }

    private fun sampleArtwork(): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { color = 0xFF282F32.toInt() }
        c.drawRect(0f, 0f, 256f, 256f, p)
        return bmp
    }
}
