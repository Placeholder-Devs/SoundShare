package com.example.soundshare.ui.party

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import androidx.test.core.app.ApplicationProvider
import com.example.soundshare.ui.settings.SettingsCallbacks
import com.example.soundshare.ui.settings.SettingsScreenContent
import com.example.soundshare.ui.settings.SettingsScreenUiState
import com.example.soundshare.ui.shell.NoOpShellBridge
import com.example.soundshare.ui.shell.ShellViewModel
import com.example.soundshare.ui.shell.SoundShareAppShell
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.theme.DarkSoundShareColors
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class AlbumAmbientPaletteTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val defaultDarkBase = DarkSoundShareColors.bgCanvas

    @Test
    fun nullAndEmptyArtwork_fallBackDeterministicallyToDefaultBase() = runBlocking {
        val extractor = AlbumAmbientPaletteExtractor()
        val nullResult = extractor.extract(
            trackKey = "track-null",
            bitmap = null,
            defaultBaseColor = defaultDarkBase,
        )
        assertFalse(nullResult.isActive)
        assertEquals(defaultDarkBase, nullResult.primary)
        assertEquals(defaultDarkBase, nullResult.secondary)
        assertEquals(defaultDarkBase, nullResult.tertiary)

        val transparentBitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        val transparentResult = extractor.extract(
            trackKey = "track-transparent",
            bitmap = transparentBitmap,
            defaultBaseColor = defaultDarkBase,
        )
        assertFalse(transparentResult.isActive)
        assertEquals(defaultDarkBase, transparentResult.primary)
    }

    @Test
    fun swatchPriority_prefersDarkVibrantThenDarkMutedThenMuted() {
        val multiBandBitmap = createThreeBandBitmap(
            topRgb = 0xFF7A1424.toInt(), // dark vibrant crimson
            midRgb = 0xFF223344.toInt(), // dark muted slate
            bottomRgb = 0xFF5A727A.toInt(), // muted teal-slate
        )
        val palette = Palette.from(multiBandBitmap)
            .clearFilters()
            .maximumColorCount(16)
            .generate()

        val expectedOrder = listOfNotNull(
            palette.darkVibrantSwatch?.rgb,
            palette.darkMutedSwatch?.rgb,
            palette.mutedSwatch?.rgb,
            palette.dominantSwatch?.rgb,
            palette.vibrantSwatch?.rgb,
            palette.lightMutedSwatch?.rgb,
        ).distinct()
        assertTrue("Expected at least 3 extracted swatches, got $expectedOrder", expectedOrder.size >= 3)

        val extractor = AlbumAmbientPaletteExtractor()
        val extracted = extractor.fromPalette(palette, defaultDarkBase)
        assertTrue(extracted.isActive)

        val expectedPrimary = PaletteGuardrails.blendWithScrim(
            PaletteGuardrails.clampSwatch(expectedOrder[0]),
            defaultDarkBase,
            0.80f,
        )
        val expectedSecondary = PaletteGuardrails.blendWithScrim(
            PaletteGuardrails.clampSwatch(
                expectedOrder[1],
                maxLightness = PaletteGuardrails.MAX_AMBIENT_LIGHTNESS - 0.02f,
            ),
            defaultDarkBase,
            0.76f,
        )
        val expectedTertiary = PaletteGuardrails.blendWithScrim(
            PaletteGuardrails.clampSwatch(
                expectedOrder[2],
                minLightness = PaletteGuardrails.MIN_DEEP_LIGHTNESS,
                maxLightness = PaletteGuardrails.MAX_DEEP_LIGHTNESS,
            ),
            defaultDarkBase,
            0.72f,
        )
        assertEquals(expectedPrimary, extracted.primary)
        assertEquals(expectedSecondary, extracted.secondary)
        assertEquals(expectedTertiary, extracted.tertiary)
    }

    @Test
    fun luminanceAndSaturationGuardrails_tameWhiteAndNeonCovers() = runBlocking {
        val extractor = AlbumAmbientPaletteExtractor()
        val pureWhite = createSolidBitmap(0xFFFFFFFF.toInt())
        val blindingNeon = createSplitBitmap(0xFF00FF88.toInt(), 0xFFFF00EE.toInt())

        val whiteBackdrop = extractor.extract("white-track", pureWhite, defaultDarkBase)
        val neonBackdrop = extractor.extract("neon-track", blindingNeon, defaultDarkBase)

        assertTrue(whiteBackdrop.isActive)
        assertTrue(neonBackdrop.isActive)

        listOf(
            whiteBackdrop.primary,
            whiteBackdrop.secondary,
            whiteBackdrop.tertiary,
            neonBackdrop.primary,
            neonBackdrop.secondary,
            neonBackdrop.tertiary,
        ).forEach { color ->
            val hsl = FloatArray(3)
            ColorUtils.colorToHSL(color.toArgb(), hsl)
            assertTrue("Expected clamped lightness <= 0.24f, was ${hsl[2]}", hsl[2] <= 0.24f)
            assertTrue("Expected clamped saturation <= 0.56f, was ${hsl[1]}", hsl[1] <= 0.56f)

            val contrastWithWhiteInk = ColorUtils.calculateContrast(0xFFFFFFFF.toInt(), color.toArgb())
            assertTrue(
                "Expected high readability contrast >= 8.5 against white foreground, was $contrastWithWhiteInk",
                contrastWithWhiteInk >= 8.5,
            )
        }
    }

    @Test
    fun cache_runsPaletteExtractionOncePerTrackAndArtworkKey() = runBlocking {
        var generateCount = 0
        val extractor = AlbumAmbientPaletteExtractor(
            paletteFactory = { bmp ->
                generateCount++
                Palette.from(bmp).maximumColorCount(16).generate()
            },
        )
        val artA = createSplitBitmap(0xFFA81D3A.toInt(), 0xFF1A4B6E.toInt())
        val artB = createSplitBitmap(0xFF165B4C.toInt(), 0xFF42367A.toInt())

        val first = extractor.extract("track-a", artA, defaultDarkBase)
        val second = extractor.extract("track-a", artA, defaultDarkBase)
        assertEquals(1, generateCount)
        assertEquals(first, second)

        extractor.extract("track-b", artB, defaultDarkBase)
        assertEquals(2, generateCount)

        // Updated artwork for an existing track key bypasses stale entry and extracts cleanly.
        val updatedForA = extractor.extract("track-a", artB, defaultDarkBase)
        assertEquals(3, generateCount)
        assertNotEquals(first, updatedForA)
    }

    @Test
    fun composeStateTransitions_idleToDynamicPlaybackToTrackChangeToReset() {
        var partyState by mutableStateOf(idleState())
        var activeArt by mutableStateOf<Bitmap?>(null)
        var capturedHostView: View? = null

        composeRule.setContent {
            capturedHostView = LocalView.current
            SoundShareTheme(
                themeMode = SoundShareThemeMode.DARK,
                reducedMotion = true,
            ) {
                PartyScreen(
                    state = partyState,
                    albumArt = activeArt,
                    hostName = "Studio Pixel",
                    onBack = {},
                )
            }
        }

        composeRule.waitForIdle()
        val idleTopPixel = sampleTopHeaderBackdropPixel(requireNotNull(capturedHostView))
        assertEquals(defaultDarkBase.toArgb(), idleTopPixel)

        // Track 1 starts playing with warm crimson/amber artwork.
        val warmArt = createSplitBitmap(0xFFC42038.toInt(), 0xFF9C5418.toInt())
        activeArt = warmArt
        partyState = playingState(trackId = "1", title = "Crimson Pulse", isPlaying = true)
        waitForBackdropSettlement()

        val warmTopPixel = sampleTopHeaderBackdropPixel(requireNotNull(capturedHostView))
        assertNotEquals(defaultDarkBase.toArgb(), warmTopPixel)
        assertTrue(
            "Warm art should raise red channel above green/blue in top-left wash",
            android.graphics.Color.red(warmTopPixel) > android.graphics.Color.blue(warmTopPixel),
        )

        // Track changes to cool cobalt/teal artwork.
        val coolArt = createSplitBitmap(0xFF1458A8.toInt(), 0xFF126E6A.toInt())
        activeArt = coolArt
        partyState = playingState(trackId = "2", title = "Cobalt Drift", isPlaying = true)
        waitForBackdropSettlement()

        val coolTopPixel = sampleTopHeaderBackdropPixel(requireNotNull(capturedHostView))
        assertNotEquals(warmTopPixel, coolTopPixel)
        assertTrue(
            "Cool art should raise blue channel above red in top-left wash",
            android.graphics.Color.blue(coolTopPixel) > android.graphics.Color.red(coolTopPixel),
        )

        // Stopping playback reverts cleanly back to exact default idle background.
        partyState = playingState(trackId = "2", title = "Cobalt Drift", isPlaying = false)
        waitForBackdropSettlement()
        assertEquals(defaultDarkBase.toArgb(), sampleTopHeaderBackdropPixel(requireNotNull(capturedHostView)))

        // Resuming with no artwork stays on default idle background.
        activeArt = null
        partyState = playingState(trackId = "2", title = "Cobalt Drift", isPlaying = true)
        waitForBackdropSettlement()
        assertEquals(defaultDarkBase.toArgb(), sampleTopHeaderBackdropPixel(requireNotNull(capturedHostView)))
    }

    @Test
    fun rootAppShell_hostsGlobalBackdropAndMediaBarAcrossHomeAndSettings() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("ambient_shell_test", Context.MODE_PRIVATE)
        prefs.edit()
            .clear()
            .putBoolean(ShellViewModel.KEY_UI_HANDEDNESS_PROMPTED, true)
            .putString(ShellViewModel.KEY_UI_THEME_MODE, ShellViewModel.THEME_DARK)
            .apply()
        val shellVm = ShellViewModel(
            prefs,
            NoOpShellBridge(
                initialSession = SessionBarModel(
                    ActiveMode.PARTY,
                    "Singularity",
                    "Added 1 song(s)...",
                    LedStatus.LIVE,
                    2,
                ),
            ),
        )

        val warmArt = createSplitBitmap(0xFFC42038.toInt(), 0xFF9C5418.toInt())
        val coolArt = createSplitBitmap(0xFF1458A8.toInt(), 0xFF126E6A.toInt())

        var mediaBar by mutableStateOf<GlobalMediaBarModel?>(
            GlobalMediaBarModel(
                trackId = "track-warm",
                title = "Crimson Pulse",
                subtitle = "Jon Hopkins",
                isPlaying = true,
                positionMs = 134_000,
                durationMs = 389_000,
                albumArt = warmArt,
                isAlbumArtError = false,
            ),
        )
        var capturedView: View? = null

        composeRule.setContent {
            capturedView = LocalView.current
            SoundShareAppShell(
                viewModel = shellVm,
                mediaBar = mediaBar,
                reducedMotion = true,
                settingsContent = { onBack, _ ->
                    SettingsScreenContent(
                        state = SettingsScreenUiState(),
                        callbacks = SettingsCallbacks(),
                        onBack = onBack,
                    )
                },
            )
        }

        waitForBackdropSettlement()
        // Home destination has warm dynamic backdrop + single unified frosted bottom media bar (no legacy SessionBar)
        composeRule.onNodeWithTag("root_ambient_backdrop").assertIsDisplayed()
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        composeRule.onAllNodesWithText("Added 1 song(s)...").assertCountEquals(0)
        composeRule.onNodeWithText("Crimson Pulse").assertIsDisplayed()
        composeRule.onNodeWithText("2:14 / 6:29").assertIsDisplayed()

        val homeWarmPixel = sampleTopHeaderBackdropPixel(requireNotNull(capturedView))
        assertTrue(
            "Home root backdrop should reflect warm artwork",
            android.graphics.Color.red(homeWarmPixel) > android.graphics.Color.blue(homeWarmPixel),
        )

        // Navigate to Settings and shift to cool track — Settings reflects cool dynamic backdrop & keeps bar
        composeRule.runOnIdle {
            shellVm.openSettings()
            mediaBar = mediaBar?.copy(
                trackId = "track-cool",
                title = "Cobalt Drift",
                albumArt = coolArt,
            )
        }
        waitForBackdropSettlement()
        composeRule.onNodeWithText("Cobalt Drift").assertIsDisplayed()
        val settingsCoolPixel = sampleTopHeaderBackdropPixel(requireNotNull(capturedView))
        assertTrue(
            "Settings root backdrop should reflect cool artwork",
            android.graphics.Color.blue(settingsCoolPixel) > android.graphics.Color.red(settingsCoolPixel),
        )

        // Pausing playback reverts global backdrop back to exact default obsidian #0D1112
        composeRule.runOnIdle { mediaBar = mediaBar?.copy(isPlaying = false) }
        waitForBackdropSettlement()
        assertEquals(defaultDarkBase.toArgb(), sampleTopHeaderBackdropPixel(requireNotNull(capturedView)))

        // Return to Home and tap the unified floating media bar -> expands SharedMusicPlayerScreen, then collapses back
        composeRule.runOnIdle { shellVm.onSystemBack() }
        composeRule.waitForIdle()
        composeRule.onNode(
            hasText("Cobalt Drift") and hasAnyAncestor(hasTestTag("floating_media_bar")),
        ).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("shared_music_player_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("shared_player_collapse_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("floating_media_bar").assertIsDisplayed()
        assertEquals(AppDestination.HOME, shellVm.activeDestination.value)
    }

    private fun waitForBackdropSettlement() {
        composeRule.waitForIdle()
        Thread.sleep(60)
        composeRule.waitForIdle()
    }

    private fun sampleTopHeaderBackdropPixel(hostView: View): Int {
        val width = hostView.width.coerceAtLeast(1)
        val height = hostView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        composeRule.runOnIdle {
            hostView.draw(canvas)
        }
        val sampleX = (width * 0.22f).toInt().coerceIn(0, width - 1)
        return bitmap.getPixel(sampleX, 2)
    }

    private fun idleState() = PartyUiState.Active(
        isHost = true,
        hostIp = "192.168.1.42",
        pairingCode = "482917",
        statusText = "Waiting for phones",
        clockLocked = true,
        peers = emptyList(),
        queue = emptyList(),
        currentTrackIndex = -1,
        isPlaying = false,
        positionMs = 0,
        durationMs = 0,
        channelMode = StereoChannelMode.STEREO,
    )

    private fun playingState(trackId: String, title: String, isPlaying: Boolean) = PartyUiState.Active(
        isHost = true,
        hostIp = "192.168.1.42",
        pairingCode = "482917",
        statusText = "2 phones connected",
        clockLocked = true,
        peers = emptyList(),
        queue = listOf(
            PartyTrackUi(
                id = trackId,
                title = title,
                artist = "Jon Hopkins",
                album = "Ambient Works",
                durationMs = 240_000,
                durationText = "4:00",
                formatDesc = "FLAC Lossless",
                ready = true,
                canSave = true,
            ),
        ),
        currentTrackIndex = 0,
        isPlaying = isPlaying,
        positionMs = 45_000,
        durationMs = 240_000,
        channelMode = StereoChannelMode.STEREO,
        lyrics = PartyLyricsUi(visible = false),
    )

    private fun createSolidBitmap(argb: Int): Bitmap {
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(argb)
        return bmp
    }

    private fun createSplitBitmap(leftArgb: Int, rightArgb: Int): Bitmap {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = leftArgb
        canvas.drawRect(0f, 0f, 48f, 96f, paint)
        paint.color = rightArgb
        canvas.drawRect(48f, 0f, 96f, 96f, paint)
        return bmp
    }

    private fun createThreeBandBitmap(topRgb: Int, midRgb: Int, bottomRgb: Int): Bitmap {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint()
        paint.color = topRgb
        canvas.drawRect(0f, 0f, 96f, 32f, paint)
        paint.color = midRgb
        canvas.drawRect(0f, 32f, 96f, 64f, paint)
        paint.color = bottomRgb
        canvas.drawRect(0f, 64f, 96f, 96f, paint)
        return bmp
    }
}
