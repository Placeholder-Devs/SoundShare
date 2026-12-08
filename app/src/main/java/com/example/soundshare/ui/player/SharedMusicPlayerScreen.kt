package com.example.soundshare.ui.player

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.party.ARTWORK_ERROR_SURFACE_COLOR
import com.example.soundshare.ui.party.AmbientBackdropColors
import com.example.soundshare.ui.party.AppleMusicPlayerScrubber
import com.example.soundshare.ui.party.GlassyAmbientBackdrop
import com.example.soundshare.ui.party.GlassmorphicLyricsViewport
import com.example.soundshare.ui.party.HostBorderlessTransport
import com.example.soundshare.ui.party.LyricsLockToggleButton
import com.example.soundshare.ui.party.PartyAlbumArtworkFrame
import com.example.soundshare.ui.party.ReceiverControlStrip
import com.example.soundshare.ui.party.TrackMetadataFormatter
import com.example.soundshare.ui.party.isArtworkErrored
import com.example.soundshare.ui.party.rememberAmbientBackdropColors
import com.example.soundshare.ui.shell.modeIcon
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.launch

/**
 * Single reusable full-screen Music Player page shared across Party / FileShare,
 * 5.1 Surround, and Stream (Direct Send / Receive / Two-way).
 *
 * Renders:
 * - Full-size 1:1 album artwork with solid `#D32F2F` error fallback
 * - Transparent lyrics overlay directly over the album thumbnail with subtle scrim, Lock/Unlock,
 *   auto-scroll + free manual scroll, box-free active lyric typography, light sweep, and letter shatter
 * - Clean track title, artist, and album metadata (zero raw format/codec/LRCLIB clutter)
 * - Role-aware Host (Play/Pause, Prev, Next, interactive scrubber, tap-to-seek lyrics) vs.
 *   Receiver (synced/channel badge, mute/volume, Re-sync, read-only progress bar, Leave) controls
 * - Shared-bounds morphing with [FloatingGlassMediaBar], swipe-down & Back collapse, and
 *   responsive Portrait / Landscape layouts
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SharedMusicPlayerScreen(
    player: GlobalMediaBarModel,
    onCollapse: () -> Unit,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onResync: () -> Unit,
    onLeaveSession: () -> Unit,
    modifier: Modifier = Modifier,
    onEnableOnlineLyrics: () -> Unit = {},
    onSaveTrack: (() -> Unit)? = null,
    hapticEnabled: Boolean = true,
    backdropColors: AmbientBackdropColors? = null,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
    onOpenActiveMode: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    onOpenFullScreenLyrics: (() -> Unit)? = null,
    onSwipeNext: () -> Unit = onNext,
    onSwipePrevious: () -> Unit = onPrev,
) {
    val hasLyricsContent = player.lyrics.visible ||
        player.lyrics.loading ||
        player.lyrics.optInRequired ||
        player.lyrics.isSynced ||
        player.lyrics.plainText.isNotBlank()
    val lyricsSupported = player.mode == ActiveMode.PARTY || hasLyricsContent

    var isFullScreenLyrics by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(lyricsSupported) {
        if (!lyricsSupported && isFullScreenLyrics) {
            isFullScreenLyrics = false
        }
    }

    BackHandler(onBack = onCollapse)
    BackHandler(enabled = isFullScreenLyrics) {
        isFullScreenLyrics = false
    }

    val colors = SoundShareThemeTokens.colors
    val ergonomics = SoundShareThemeTokens.ergonomics
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val hasArtError = isArtworkErrored(player.albumArt, player.isAlbumArtError)
    val isAmbientActive = player.isPlaying && player.albumArt != null && !hasArtError
    val resolvedBackdrop = backdropColors ?: rememberAmbientBackdropColors(
        trackKey = player.trackId,
        albumArt = player.albumArt,
        isActive = isAmbientActive,
        isAlbumArtError = hasArtError,
        defaultBaseColor = colors.bgCanvas,
    )

    val cleanedMeta = remember(player.title, player.artist, player.album, player.subtitle) {
        val rawArtist = TrackMetadataFormatter.sanitizeArtist(player.artist)
            .ifBlank { TrackMetadataFormatter.sanitizeTechnicalSubtitle(player.subtitle) }
        TrackMetadataFormatter.format(
            rawTitle = player.title,
            rawArtist = rawArtist,
            rawAlbum = player.album,
        )
    }
    val cleanAlbum = remember(player.album) { TrackMetadataFormatter.sanitizeAlbum(player.album) }
    val resolvedSubtitle = remember(cleanedMeta.artist, cleanAlbum, player.subtitle, player.isHost, player.isSynced) {
        val joined = listOfNotNull(
            cleanedMeta.artist.takeIf { it.isNotBlank() },
            cleanAlbum.takeIf { it.isNotBlank() && !it.equals(cleanedMeta.artist, ignoreCase = true) },
        ).joinToString(" · ")
        joined.ifBlank { TrackMetadataFormatter.sanitizeTechnicalSubtitle(player.subtitle) }
    }

    var showLyricsOverlay by rememberSaveable(player.trackId) {
        mutableStateOf(player.lyrics.visible)
    }
    LaunchedEffect(player.lyrics.visible) {
        if (player.lyrics.visible) {
            showLyricsOverlay = true
        }
    }
    var isAutoScrollLocked by rememberSaveable(player.trackId) { mutableStateOf(true) }

    val openFullScreenLyrics: () -> Unit = {
        if (hapticEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        isFullScreenLyrics = true
        onOpenFullScreenLyrics?.invoke()
    }

    // Swipe-down to collapse gesture state (works on header, artwork, and unconsumed scroll-top drags)
    val dragOffsetY = remember { Animatable(0f) }
    LaunchedEffect(isFullScreenLyrics) {
        if (isFullScreenLyrics && dragOffsetY.value != 0f) {
            dragOffsetY.snapTo(0f)
        }
    }
    val dismissThresholdPx = with(density) { 112.dp.toPx() }
    val settleOrCollapse: (Float) -> Unit = { velocityY ->
        scope.launch {
            if (dragOffsetY.value >= dismissThresholdPx || velocityY > 900f && dragOffsetY.value > 24f) {
                dragOffsetY.snapTo(0f)
                onCollapse()
            } else if (reducedMotion) {
                dragOffsetY.snapTo(0f)
            } else {
                dragOffsetY.animateTo(
                    0f,
                    spring(dampingRatio = 0.8f, stiffness = 420f),
                )
            }
        }
    }
    val collapseNestedScroll = remember(dismissThresholdPx, reducedMotion, isFullScreenLyrics) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (!isFullScreenLyrics && dragOffsetY.value > 0f && available.y < 0f) {
                    val consumedY = available.y.coerceAtLeast(-dragOffsetY.value)
                    scope.launch { dragOffsetY.snapTo((dragOffsetY.value + consumedY).coerceAtLeast(0f)) }
                    return androidx.compose.ui.geometry.Offset(0f, consumedY)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                if (!isFullScreenLyrics && source == NestedScrollSource.UserInput && available.y > 0f) {
                    val next = dragOffsetY.value + available.y
                    scope.launch { dragOffsetY.snapTo(next) }
                    return androidx.compose.ui.geometry.Offset(0f, available.y)
                }
                return androidx.compose.ui.geometry.Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!isFullScreenLyrics && dragOffsetY.value > 0f) {
                    settleOrCollapse(available.y)
                    return available
                }
                return Velocity.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                if (!isFullScreenLyrics && dragOffsetY.value > 0f) {
                    settleOrCollapse(available.y)
                }
                return Velocity.Zero
            }
        }
    }

    val containerSharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "shared_player_container"),
                animatedVisibilityScope = animatedVisibilityScope,
                resizeMode = SharedTransitionScope.ResizeMode.RemeasureToBounds,
            )
        }
    } else {
        Modifier
    }
    val artSharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "shared_player_artwork"),
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    } else {
        Modifier
    }
    val titleSharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "shared_player_title"),
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    } else {
        Modifier
    }
    val subtitleSharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "shared_player_subtitle"),
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    } else {
        Modifier
    }
    val controlsSharedMod = if (sharedTransitionScope != null && animatedVisibilityScope != null) {
        with(sharedTransitionScope) {
            Modifier.sharedBounds(
                sharedContentState = rememberSharedContentState(key = "shared_player_controls"),
                animatedVisibilityScope = animatedVisibilityScope,
            )
        }
    } else {
        Modifier
    }

    val artworkSwipeX = remember(player.trackId) { Animatable(0f) }
    val swipeTrackThresholdPx = with(density) { 64.dp.toPx() }
    val maxArtworkSwipePx = with(density) { 80.dp.toPx() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .then(containerSharedMod)
            .graphicsLayer {
                translationY = dragOffsetY.value
            }
            .then(
                if (!isFullScreenLyrics) {
                    Modifier
                        .nestedScroll(collapseNestedScroll)
                        .pointerInput(onCollapse, reducedMotion) {
                            detectVerticalDragGestures(
                                onDragEnd = { settleOrCollapse(0f) },
                                onDragCancel = {
                                    scope.launch {
                                        if (reducedMotion) dragOffsetY.snapTo(0f)
                                        else dragOffsetY.animateTo(0f)
                                    }
                                },
                            ) { change, dragAmount ->
                                val next = (dragOffsetY.value + dragAmount).coerceAtLeast(0f)
                                if (next > 0f || dragAmount > 0f) {
                                    change.consume()
                                    scope.launch { dragOffsetY.snapTo(next) }
                                }
                            }
                        }
                } else {
                    Modifier
                },
            )
            .testTag("shared_music_player_screen"),
    ) {
        GlassyAmbientBackdrop(
            backdropColors = resolvedBackdrop,
            baseColor = colors.bgCanvas,
            modifier = Modifier
                .fillMaxSize()
                .testTag("shared_player_ambient_backdrop"),
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp
            val portraitArtMaxWidth = (maxHeight * 0.44f).coerceIn(220.dp, 360.dp)
            val landscapeArtMaxWidth = (maxHeight * 0.78f).coerceIn(200.dp, 340.dp)

            val artworkWithOptionalLyrics: @Composable (Dp) -> Unit = { maxArtWidth ->
                val canSwipeTrack = player.isHost && (player.canNext || player.canPrev)
                val artworkSwipeMod = if (canSwipeTrack) {
                    Modifier
                        .graphicsLayer {
                            translationX = artworkSwipeX.value
                        }
                        .pointerInput(player.trackId, player.canNext, player.canPrev, reducedMotion) {
                            detectHorizontalDragGestures(
                                onDragEnd = {
                                    val dx = artworkSwipeX.value
                                    scope.launch {
                                        if (dx <= -swipeTrackThresholdPx && player.canNext) {
                                            if (hapticEnabled) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                            }
                                            onSwipeNext()
                                        } else if (dx >= swipeTrackThresholdPx && player.canPrev) {
                                            if (hapticEnabled) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                            }
                                            onSwipePrevious()
                                        }
                                        if (reducedMotion) {
                                            artworkSwipeX.snapTo(0f)
                                        } else {
                                            artworkSwipeX.animateTo(
                                                0f,
                                                spring(dampingRatio = 0.82f, stiffness = 420f),
                                            )
                                        }
                                    }
                                },
                                onDragCancel = {
                                    scope.launch {
                                        if (reducedMotion) artworkSwipeX.snapTo(0f)
                                        else artworkSwipeX.animateTo(0f)
                                    }
                                },
                            ) { change, dragAmount ->
                                val minBound = if (player.canNext) -maxArtworkSwipePx else 0f
                                val maxBound = if (player.canPrev) maxArtworkSwipePx else 0f
                                val next = (artworkSwipeX.value + dragAmount).coerceIn(minBound, maxBound)
                                if (next != artworkSwipeX.value) {
                                    change.consume()
                                    scope.launch { artworkSwipeX.snapTo(next) }
                                }
                            }
                        }
                } else {
                    Modifier
                }

                PartyAlbumArtworkFrame(
                    trackTitle = cleanedMeta.title,
                    albumArt = player.albumArt,
                    isAlbumArtError = hasArtError,
                    isPlaying = player.isPlaying,
                    maxFrameWidth = maxArtWidth,
                    artworkBoxModifier = artSharedMod.then(artworkSwipeMod),
                    overlayContent = if (showLyricsOverlay) {
                        {
                            TransparentThumbnailLyricsOverlay(
                                lyrics = player.lyrics,
                                isPlaying = player.isPlaying,
                                positionMs = player.positionMs,
                                durationMs = player.durationMs,
                                isAutoScrollLocked = isAutoScrollLocked,
                                onToggleLock = {
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    isAutoScrollLocked = !isAutoScrollLocked
                                },
                                onLockAndCenter = { isAutoScrollLocked = true },
                                onSeek = onSeek,
                                onEnableOnlineLyrics = onEnableOnlineLyrics,
                                onOpenFullScreen = openFullScreenLyrics,
                                onCloseOverlay = { showLyricsOverlay = false },
                                allowTapToSeek = player.isHost && player.canSeek,
                                hapticEnabled = hapticEnabled,
                            )
                        }
                    } else {
                        null
                    },
                )
            }

            val fallbackSub = when {
                player.mode != ActiveMode.PARTY -> when {
                    !player.isSynced && player.connectedCount == 0 -> when (player.mode) {
                        ActiveMode.DIRECT_DUPLEX -> stringResource(R.string.direct_waiting_peer_short)
                        ActiveMode.DIRECT_SEND -> stringResource(R.string.direct_waiting_listener_short)
                        ActiveMode.DIRECT_RECEIVE -> stringResource(R.string.direct_connecting_short)
                        ActiveMode.SURROUND -> stringResource(R.string.direct_waiting_speakers_short)
                        else -> stringResource(R.string.direct_now_playing_live)
                    }
                    !player.isHost -> stringResource(
                        if (player.isSynced) R.string.party_receiver_synced_badge else R.string.party_receiver_syncing_badge,
                    )
                    else -> stringResource(R.string.direct_now_playing_live)
                }
                !player.isHost -> stringResource(
                    if (player.isSynced) R.string.party_receiver_synced_badge else R.string.party_receiver_syncing_badge,
                )
                else -> stringResource(R.string.party_synced_playback)
            }
            val displaySubtitle = resolvedSubtitle.ifBlank { fallbackSub }
            val useDarkFullScreenFg = !resolvedBackdrop.isActive && colors.bgCanvas.luminance() > 0.5f

            val trackTitleAndActions: @Composable () -> Unit = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = cleanedMeta.title,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = colors.inkPeak,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = titleSharedMod,
                        )
                        Text(
                            text = displaySubtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = subtitleSharedMod,
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (lyricsSupported) {
                            PlayerOverlayTogglePill(
                                icon = Icons.Rounded.Lyrics,
                                label = stringResource(R.string.party_lyrics_button),
                                selected = showLyricsOverlay,
                                onClick = {
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    showLyricsOverlay = !showLyricsOverlay
                                },
                                modifier = Modifier.testTag("shared_player_lyrics_toggle"),
                            )
                        }
                        if (player.canSave && onSaveTrack != null) {
                            PlayerOverlayTogglePill(
                                icon = Icons.Rounded.Bookmark,
                                label = stringResource(R.string.party_save_button),
                                selected = false,
                                iconOnly = true,
                                onClick = onSaveTrack,
                                modifier = Modifier.testTag("shared_player_save_button"),
                            )
                        }
                    }
                }
            }

            val playbackControlsBlock: @Composable (Modifier) -> Unit = { blockMod ->
                Column(
                    modifier = blockMod.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val isLiveStream = player.isLiveStream ||
                        (player.mode != ActiveMode.PARTY && player.durationMs <= 0)
                    if (isLiveStream || player.durationMs > 0) {
                        AppleMusicPlayerScrubber(
                            positionMs = player.positionMs,
                            durationMs = player.durationMs,
                            interactive = player.isHost && player.canSeek,
                            onSeek = onSeek,
                            isLiveStream = isLiveStream,
                            isLiveActive = player.isPlaying,
                            liveElapsedText = player.elapsedText,
                        )
                    } else {
                        LiveElapsedProgressTrack(
                            elapsedText = player.elapsedText.ifBlank { "00:00" },
                            isPlaying = player.isPlaying,
                            isHost = player.isHost,
                        )
                    }

                    if (player.isHost) {
                        HostBorderlessTransport(
                            isPlaying = player.isPlaying,
                            onPlayPause = onPlayPause,
                            onPrev = onPrev,
                            onNext = onNext,
                            canPlayPause = player.canPlayPause,
                            canPrev = player.canPrev,
                            canNext = player.canNext,
                            hapticEnabled = hapticEnabled,
                        )
                    } else {
                        ReceiverControlStrip(
                            isSynced = player.isSynced,
                            isMuted = player.isMuted,
                            volume = player.localVolume,
                            channelBadge = player.channelBadge,
                            onToggleMute = onToggleMute,
                            onVolumeChange = onVolumeChange,
                            onResync = onResync,
                            onLeaveSession = onLeaveSession,
                            hapticEnabled = hapticEnabled,
                        )
                    }
                }
            }

            val bottomUtilityDockBlock: @Composable () -> Unit = {
                SharedPlayerBottomDock(
                    mode = player.mode,
                    connectedCount = player.connectedCount,
                    lyricsSupported = lyricsSupported,
                    onOpenFullScreenLyrics = openFullScreenLyrics,
                    onOpenActiveMode = onOpenActiveMode,
                    onOpenQueue = onOpenQueue,
                    hapticEnabled = hapticEnabled,
                )
            }

            Crossfade(
                targetState = isFullScreenLyrics,
                animationSpec = if (reducedMotion) snap() else tween(durationMillis = 200),
                label = "shared_player_fullscreen_lyrics",
            ) { fullScreenActive ->
                if (fullScreenActive) {
                    FullScreenLyricsView(
                        title = cleanedMeta.title,
                        subtitle = displaySubtitle,
                        albumArt = player.albumArt,
                        isAlbumArtError = hasArtError,
                        lyrics = player.lyrics,
                        isPlaying = player.isPlaying,
                        positionMs = player.positionMs,
                        durationMs = player.durationMs,
                        isAutoScrollLocked = isAutoScrollLocked,
                        useDarkForeground = useDarkFullScreenFg,
                        isLandscapeSplit = isLandscapeSplit,
                        isLeftHanded = ergonomics.isLeftHanded,
                        allowTapToSeek = player.isHost && player.canSeek,
                        wrapControlsInGlass = !colors.isDark && resolvedBackdrop.isActive,
                        hapticEnabled = hapticEnabled,
                        onToggleLock = {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            isAutoScrollLocked = !isAutoScrollLocked
                        },
                        onLockAndCenter = { isAutoScrollLocked = true },
                        onSeek = onSeek,
                        onEnableOnlineLyrics = onEnableOnlineLyrics,
                        onCloseFullScreen = {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            isFullScreenLyrics = false
                        },
                        transportContent = { playbackControlsBlock(Modifier) },
                    )
                } else if (isLandscapeSplit) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val artworkPane: @Composable (Modifier) -> Unit = { paneMod ->
                            Box(
                                modifier = paneMod.fillMaxHeight(),
                                contentAlignment = Alignment.Center,
                            ) {
                                artworkWithOptionalLyrics(landscapeArtMaxWidth)
                            }
                        }
                        val controlsPane: @Composable (Modifier) -> Unit = { paneMod ->
                            Column(
                                modifier = paneMod
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.SpaceBetween,
                            ) {
                                SharedPlayerTopBar(
                                    mode = player.mode,
                                    onCollapse = onCollapse,
                                    hapticEnabled = hapticEnabled,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                trackTitleAndActions()
                                Spacer(modifier = Modifier.height(12.dp))
                                playbackControlsBlock(controlsSharedMod)
                                Spacer(modifier = Modifier.height(10.dp))
                                bottomUtilityDockBlock()
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }

                        if (ergonomics.isLeftHanded) {
                            controlsPane(Modifier.weight(1f))
                            artworkPane(Modifier.weight(1f))
                        } else {
                            artworkPane(Modifier.weight(1f))
                            controlsPane(Modifier.weight(1f))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        SharedPlayerTopBar(
                            mode = player.mode,
                            onCollapse = onCollapse,
                            hapticEnabled = hapticEnabled,
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Spacer(modifier = Modifier.height(10.dp))

                            artworkWithOptionalLyrics(portraitArtMaxWidth)

                            Spacer(modifier = Modifier.height(16.dp))

                            trackTitleAndActions()

                            Spacer(modifier = Modifier.height(12.dp))

                            playbackControlsBlock(controlsSharedMod)

                            Spacer(modifier = Modifier.height(12.dp))

                            bottomUtilityDockBlock()

                            Spacer(modifier = Modifier.height(10.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun activeModeLabel(mode: ActiveMode): String = when (mode) {
    ActiveMode.PARTY -> stringResource(R.string.mode_party)
    ActiveMode.SURROUND -> stringResource(R.string.mode_surround)
    ActiveMode.BINAURAL -> stringResource(R.string.binaural_screen_title)
    ActiveMode.DIRECT_SEND -> stringResource(R.string.mode_direct_send)
    ActiveMode.DIRECT_RECEIVE -> stringResource(R.string.mode_direct_receive)
    ActiveMode.DIRECT_DUPLEX -> stringResource(R.string.mode_direct_duplex)
    ActiveMode.NONE -> ""
}

@Composable
private fun SharedPlayerTopBar(
    mode: ActiveMode,
    onCollapse: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val modeLabel = activeModeLabel(mode)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Subtle Apple Music–style drag handle pill
        Box(
            modifier = Modifier
                .width(38.dp)
                .height(4.dp)
                .clip(SoundShareCorners.pill)
                .background(colors.inkMuted.copy(alpha = 0.45f)),
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Surface(
                shape = CircleShape,
                color = colors.bgElevated.copy(alpha = 0.65f),
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onCollapse()
                    }
                    .testTag("shared_player_collapse_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.KeyboardArrowDown,
                        contentDescription = stringResource(R.string.shared_player_collapse),
                        tint = colors.inkPeak,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }

            if (modeLabel.isNotBlank()) {
                Text(
                    text = modeLabel,
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Spacer(modifier = Modifier.width(40.dp))
            }

            Spacer(modifier = Modifier.size(40.dp))
        }
    }
}

/**
 * Transparent lyrics layer rendered directly on top of the album artwork thumbnail.
 * Uses only a subtle protective dark scrim + text shadows so the cover art stays visible behind
 * the lyrics, with Lock/Unlock toggle, auto-scroll + free manual scroll, and letter shatter.
 */
@Composable
private fun TransparentThumbnailLyricsOverlay(
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    isAutoScrollLocked: Boolean,
    onToggleLock: () -> Unit,
    onLockAndCenter: () -> Unit,
    onSeek: (Int) -> Unit,
    onEnableOnlineLyrics: () -> Unit,
    onOpenFullScreen: () -> Unit,
    onCloseOverlay: () -> Unit,
    allowTapToSeek: Boolean,
    hapticEnabled: Boolean,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.42f),
                    0.5f to Color.Black.copy(alpha = 0.30f),
                    1f to Color.Black.copy(alpha = 0.44f),
                ),
            )
            .padding(12.dp)
            .testTag("thumbnail_transparent_lyrics_overlay"),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.party_lyrics_button),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.88f),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LyricsLockToggleButton(
                        locked = isAutoScrollLocked,
                        useDarkForeground = false,
                        onClick = onToggleLock,
                        modifier = Modifier.testTag("lyrics_lock_toggle"),
                    )
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.36f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onOpenFullScreen)
                            .testTag("thumbnail_lyrics_fullscreen"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.OpenInFull,
                                contentDescription = stringResource(R.string.shared_player_fullscreen_lyrics),
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    Surface(
                        shape = CircleShape,
                        color = Color.Black.copy(alpha = 0.36f),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.24f)),
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable(role = Role.Button, onClick = onCloseOverlay)
                            .testTag("thumbnail_lyrics_close"),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.party_lyrics_overlay_close),
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(6.dp))

            if (lyrics.optInRequired) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    InlineBanner(
                        banner = InlineBannerModel(
                            message = stringResource(R.string.party_lyrics_opt_in_title),
                            detail = stringResource(R.string.party_lyrics_opt_in_detail),
                            tone = BannerTone.INFO,
                            actionLabel = stringResource(R.string.party_lyrics_opt_in_action),
                        ),
                        onAction = onEnableOnlineLyrics,
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                ) {
                    GlassmorphicLyricsViewport(
                        lyrics = lyrics,
                        isFullscreen = false,
                        useDarkForeground = false,
                        isAutoScrollLocked = isAutoScrollLocked,
                        onLockAndCenter = onLockAndCenter,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        isPlaying = isPlaying,
                        onSeekToLineMs = onSeek,
                        hapticEnabled = hapticEnabled,
                        allowTapToSeek = allowTapToSeek,
                        overlayOverArtwork = true,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveElapsedProgressTrack(
    elapsedText: String,
    isPlaying: Boolean,
    isHost: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(if (isHost) "host_scrubber" else "receiver_progress_track"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(SoundShareCorners.pill)
                .background(colors.bgRecessed),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(if (isPlaying) 1f else 0.35f)
                    .fillMaxHeight()
                    .clip(SoundShareCorners.pill)
                    .background(if (isPlaying) colors.inkPeak else colors.inkMuted),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = elapsedText,
                style = SoundShareThemeTokens.tabular.statSm,
                color = colors.inkSecondary,
            )
            Surface(
                shape = SoundShareCorners.pill,
                color = if (isPlaying) colors.ledSuccess.copy(alpha = 0.14f) else colors.toneHighlight,
            ) {
                Text(
                    text = stringResource(R.string.shared_player_live_badge),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = if (isPlaying) colors.ledSuccess else colors.inkSecondary,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun PlayerOverlayTogglePill(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
) {
    val colors = SoundShareThemeTokens.colors
    Surface(
        shape = SoundShareCorners.pill,
        color = if (selected) colors.inkPrimary else colors.bgElevated.copy(alpha = 0.78f),
        border = BorderStroke(
            1.dp,
            if (selected) colors.inkPrimary else colors.border,
        ),
        modifier = modifier
            .heightIn(min = 42.dp)
            .clip(SoundShareCorners.pill)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (iconOnly) 11.dp else 12.dp,
                vertical = 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = if (iconOnly) label else null,
                tint = if (selected) colors.onPrimaryFill else colors.inkPeak,
                modifier = Modifier.size(16.dp),
            )
            if (!iconOnly) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = if (selected) colors.onPrimaryFill else colors.inkPeak,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun SharedPlayerBottomDock(
    mode: ActiveMode,
    connectedCount: Int,
    lyricsSupported: Boolean,
    onOpenFullScreenLyrics: () -> Unit,
    onOpenActiveMode: (() -> Unit)?,
    onOpenQueue: (() -> Unit)?,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val showLyrics = lyricsSupported
    val showActiveMode = onOpenActiveMode != null
    val showQueue = onOpenQueue != null
    val visibleCount = (if (showLyrics) 1 else 0) +
        (if (showActiveMode) 1 else 0) +
        (if (showQueue) 1 else 0)
    if (visibleCount == 0) return

    val modeName = activeModeLabel(mode)
    val activeModeText = if (modeName.isNotBlank()) {
        stringResource(R.string.shared_player_open_active_mode_fmt, modeName)
    } else {
        stringResource(R.string.shared_player_active_session_shortcut)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag("shared_player_bottom_dock"),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val pillModifier: Modifier = if (visibleCount > 1) {
            Modifier.weight(1f)
        } else {
            Modifier.widthIn(min = 148.dp)
        }

        if (showLyrics) {
            BottomDockActionPill(
                icon = Icons.Rounded.Lyrics,
                label = stringResource(R.string.shared_player_fullscreen_lyrics),
                onClick = onOpenFullScreenLyrics,
                hapticEnabled = hapticEnabled,
                modifier = pillModifier.testTag("shared_player_dock_lyrics"),
            )
        }

        if (onOpenActiveMode != null) {
            BottomDockActionPill(
                icon = modeIcon(mode),
                label = activeModeText,
                // Party counts every phone in the party, this one included, so the host and
                // its guests show the same number.
                badgeCount = if (mode == ActiveMode.PARTY && connectedCount > 0) {
                    connectedCount + 1
                } else {
                    connectedCount
                },
                onClick = onOpenActiveMode,
                hapticEnabled = hapticEnabled,
                modifier = pillModifier.testTag("shared_player_dock_active_mode"),
            )
        }

        if (onOpenQueue != null) {
            BottomDockActionPill(
                icon = Icons.AutoMirrored.Rounded.QueueMusic,
                label = stringResource(R.string.shared_player_queue_button),
                onClick = onOpenQueue,
                hapticEnabled = hapticEnabled,
                modifier = pillModifier.testTag("shared_player_dock_queue"),
            )
        }
    }
}

@Composable
private fun BottomDockActionPill(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
    badgeCount: Int = 0,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.surface,
        color = colors.bgElevated.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier
            .heightIn(min = 52.dp)
            .clip(SoundShareCorners.surface)
            .clickable(role = Role.Button) {
                if (hapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                onClick()
            },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.inkPeak,
                    modifier = Modifier.size(18.dp),
                )
                if (badgeCount > 0) {
                    Text(
                        text = badgeCount.toString(),
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.inkPeak,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FullScreenLyricsView(
    title: String,
    subtitle: String,
    albumArt: Bitmap?,
    isAlbumArtError: Boolean,
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    isAutoScrollLocked: Boolean,
    useDarkForeground: Boolean,
    isLandscapeSplit: Boolean,
    isLeftHanded: Boolean,
    allowTapToSeek: Boolean,
    wrapControlsInGlass: Boolean,
    hapticEnabled: Boolean,
    onToggleLock: () -> Unit,
    onLockAndCenter: () -> Unit,
    onSeek: (Int) -> Unit,
    onEnableOnlineLyrics: () -> Unit,
    onCloseFullScreen: () -> Unit,
    transportContent: @Composable () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val fgPeak = if (useDarkForeground) colors.inkPeak else Color.White
    val fgMuted = if (useDarkForeground) colors.inkSecondary else Color.White.copy(alpha = 0.72f)
    val pillBg = if (useDarkForeground) colors.bgElevated.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.14f)
    val pillBorder = if (useDarkForeground) colors.border else Color.White.copy(alpha = 0.22f)

    val lyricsViewportContent: @Composable (Modifier) -> Unit = { boxMod ->
        Box(modifier = boxMod) {
            if (lyrics.optInRequired) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    InlineBanner(
                        banner = InlineBannerModel(
                            message = stringResource(R.string.party_lyrics_opt_in_title),
                            detail = stringResource(R.string.party_lyrics_opt_in_detail),
                            tone = BannerTone.INFO,
                            actionLabel = stringResource(R.string.party_lyrics_opt_in_action),
                        ),
                        onAction = onEnableOnlineLyrics,
                    )
                }
            } else {
                GlassmorphicLyricsViewport(
                    lyrics = lyrics,
                    isFullscreen = true,
                    useDarkForeground = useDarkForeground,
                    isAutoScrollLocked = isAutoScrollLocked,
                    onLockAndCenter = onLockAndCenter,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    isPlaying = isPlaying,
                    onSeekToLineMs = onSeek,
                    hapticEnabled = hapticEnabled,
                    allowTapToSeek = allowTapToSeek,
                )
            }
        }
    }

    val closeFullScreenButton: @Composable () -> Unit = {
        Surface(
            shape = CircleShape,
            color = pillBg,
            border = BorderStroke(1.dp, pillBorder),
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onCloseFullScreen)
                .testTag("fullscreen_lyrics_close"),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.CloseFullscreen,
                    contentDescription = stringResource(R.string.shared_player_exit_fullscreen_lyrics),
                    tint = fgPeak,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }

    val wrappedTransport: @Composable (Modifier) -> Unit = { transportMod ->
        if (wrapControlsInGlass) {
            Surface(
                shape = SoundShareCorners.surface,
                color = colors.bgElevated.copy(alpha = 0.88f),
                border = BorderStroke(1.dp, colors.border),
                modifier = transportMod.fillMaxWidth(),
            ) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    transportContent()
                }
            }
        } else {
            Box(modifier = transportMod.fillMaxWidth()) {
                transportContent()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("shared_player_fullscreen_lyrics"),
    ) {
        if (isLandscapeSplit) {
            Row(modifier = Modifier.fillMaxSize()) {
                val infoAndControlsPane: @Composable (Modifier) -> Unit = { paneMod ->
                    Column(
                        modifier = paneMod
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = stringResource(R.string.party_lyrics_button),
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = fgMuted,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    LyricsLockToggleButton(
                                        locked = isAutoScrollLocked,
                                        useDarkForeground = useDarkForeground,
                                        onClick = onToggleLock,
                                        modifier = Modifier.testTag("lyrics_lock_toggle"),
                                    )
                                    closeFullScreenButton()
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                FullScreenHeaderArtBadge(
                                    size = 56.dp,
                                    albumArt = albumArt,
                                    isAlbumArtError = isAlbumArtError,
                                    borderColor = pillBorder,
                                    tintMuted = fgMuted,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = title,
                                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                        color = fgPeak,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = fgMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(14.dp))
                        wrappedTransport(Modifier)
                    }
                }

                if (isLeftHanded) {
                    infoAndControlsPane(
                        Modifier
                            .weight(0.85f)
                            .fillMaxHeight(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                            .background(pillBorder),
                    )
                    lyricsViewportContent(
                        Modifier
                            .weight(1.15f)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp),
                    )
                } else {
                    lyricsViewportContent(
                        Modifier
                            .weight(1.15f)
                            .fillMaxHeight()
                            .padding(vertical = 8.dp),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.dp)
                            .background(pillBorder),
                    )
                    infoAndControlsPane(
                        Modifier
                            .weight(0.85f)
                            .fillMaxHeight(),
                    )
                }
            }
        } else {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FullScreenHeaderArtBadge(
                        size = 44.dp,
                        albumArt = albumArt,
                        isAlbumArtError = isAlbumArtError,
                        borderColor = pillBorder,
                        tintMuted = fgMuted,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = fgPeak,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = fgMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    LyricsLockToggleButton(
                        locked = isAutoScrollLocked,
                        useDarkForeground = useDarkForeground,
                        onClick = onToggleLock,
                        modifier = Modifier.testTag("lyrics_lock_toggle"),
                    )
                    closeFullScreenButton()
                }

                lyricsViewportContent(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                )

                wrappedTransport(
                    Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        }
    }
}

@Composable
private fun FullScreenHeaderArtBadge(
    size: Dp,
    albumArt: Bitmap?,
    isAlbumArtError: Boolean,
    borderColor: Color,
    tintMuted: Color,
) {
    val bgColor = if (isAlbumArtError) ARTWORK_ERROR_SURFACE_COLOR else Color.Black.copy(alpha = 0.28f)
    val rimColor = if (isAlbumArtError) Color.White.copy(alpha = 0.30f) else borderColor
    Box(
        modifier = Modifier
            .size(size)
            .clip(SoundShareCorners.inset)
            .background(bgColor)
            .border(1.dp, rimColor, SoundShareCorners.inset),
        contentAlignment = Alignment.Center,
    ) {
        when {
            isAlbumArtError -> Icon(
                imageVector = Icons.Rounded.BrokenImage,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(size * 0.45f),
            )

            albumArt != null -> Image(
                bitmap = remember(albumArt) { albumArt.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )

            else -> Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = tintMuted,
                modifier = Modifier.size(size * 0.45f),
            )
        }
    }
}
