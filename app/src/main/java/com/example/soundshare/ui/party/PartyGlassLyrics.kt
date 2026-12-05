package com.example.soundshare.ui.party

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.soundshare.R
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.PartyLyricWordUi
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Separated elevated frosted-glass Lyrics Card (never layered on top of album artwork).
 * Includes:
 * - Prominent Lock / Unlock control (pins auto-scroll & blocks accidental touch scroll when locked;
 *   enables free scroll + tap-to-seek + Sync re-centering when unlocked)
 * - Soft top/bottom DstIn alpha-fade masks
 * - Moving light-text sweep and letter-by-letter shatter on passed lyrics
 */
@Composable
fun PartyLyricsGlassCard(
    track: PartyTrackUi,
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    onSeek: (Int) -> Unit,
    onEnableOnlineLyrics: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenFullScreenLyrics: (() -> Unit)? = null,
    onShowPlayerCard: (() -> Unit)? = null,
    hapticEnabled: Boolean = true,
    isHost: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val useDarkForeground = !colors.isDark
    val fgPeak = colors.inkPeak
    val fgMuted = colors.inkSecondary
    val pillBg = if (useDarkForeground) colors.bgElevated else Color.White.copy(alpha = 0.10f)
    val pillBorder = if (useDarkForeground) colors.border else Color.White.copy(alpha = 0.22f)
    val view = LocalView.current
    val formattedMeta = remember(track.title, track.artist, track.album) {
        TrackMetadataFormatter.format(
            rawTitle = track.title,
            rawArtist = track.artist,
            rawAlbum = track.album,
        )
    }

    var isAutoScrollLocked by rememberSaveable(track.id) { mutableStateOf(true) }

    ElevatedGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("party_lyrics_card"),
        contentPadding = PaddingValues(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = SoundShareCorners.pill,
                color = pillBg,
                border = BorderStroke(1.dp, pillBorder),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Lyrics,
                        contentDescription = null,
                        tint = fgPeak,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = if (lyrics.source.isNotBlank()) {
                            stringResource(R.string.party_lyrics_source_fmt, lyrics.source)
                        } else {
                            stringResource(R.string.party_lyrics_button)
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = fgMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (onShowPlayerCard != null) {
                    GlassIconPill(
                        icon = Icons.Rounded.MusicNote,
                        contentDescription = stringResource(R.string.party_player_label),
                        tint = fgPeak,
                        backgroundColor = pillBg,
                        borderColor = pillBorder,
                        onClick = onShowPlayerCard,
                    )
                }

                LyricsLockToggleButton(
                    locked = isAutoScrollLocked,
                    useDarkForeground = useDarkForeground,
                    onClick = {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        isAutoScrollLocked = !isAutoScrollLocked
                    },
                    modifier = Modifier.testTag("lyrics_lock_toggle"),
                )

                if (onOpenFullScreenLyrics != null) {
                    GlassIconPill(
                        icon = Icons.Rounded.OpenInFull,
                        contentDescription = stringResource(R.string.party_lyrics_fullscreen_open),
                        tint = fgPeak,
                        backgroundColor = pillBg,
                        borderColor = pillBorder,
                        onClick = onOpenFullScreenLyrics,
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = formattedMeta.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (formattedMeta.artist.isNotBlank()) {
                    Text(
                        text = formattedMeta.artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = fgMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (lyrics.optInRequired) {
                InlineBanner(
                    banner = InlineBannerModel(
                        message = stringResource(R.string.party_lyrics_opt_in_title),
                        detail = stringResource(R.string.party_lyrics_opt_in_detail),
                        tone = BannerTone.INFO,
                        actionLabel = stringResource(R.string.party_lyrics_opt_in_action),
                    ),
                    onAction = onEnableOnlineLyrics,
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 310.dp),
                ) {
                    GlassmorphicLyricsViewport(
                        lyrics = lyrics,
                        isFullscreen = false,
                        useDarkForeground = useDarkForeground,
                        isAutoScrollLocked = isAutoScrollLocked,
                        onLockAndCenter = { isAutoScrollLocked = true },
                        positionMs = positionMs,
                        durationMs = durationMs,
                        isPlaying = isPlaying,
                        onSeekToLineMs = onSeek,
                        hapticEnabled = hapticEnabled,
                        allowTapToSeek = isHost,
                    )
                }
            }
        }
    }
}

/**
 * Full-screen responsive glassmorphic lyrics modal supporting Portrait and Landscape orientations,
 * Lock/Unlock control, tap-to-seek, DstIn edge-fade masks, moving light sweep, and letter-by-letter shatter.
 */
@Composable
fun FullScreenGlassLyricsDialog(
    track: PartyTrackUi,
    subtitle: String,
    albumArt: Bitmap?,
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    onDismiss: () -> Unit,
    isAlbumArtError: Boolean = false,
    hapticEnabled: Boolean = true,
    isHost: Boolean = true,
    isSynced: Boolean = true,
    isMuted: Boolean = false,
    localVolume: Float = 1f,
    onToggleMute: () -> Unit = {},
    onVolumeChange: (Float) -> Unit = {},
    onResync: () -> Unit = {},
    onLeaveSession: () -> Unit = {},
    backdropColors: AmbientBackdropColors? = null,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(onBack = onDismiss)
        FullScreenGlassLyricsContent(
            track = track,
            subtitle = subtitle,
            albumArt = albumArt,
            lyrics = lyrics,
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            onPlayPause = onPlayPause,
            onPrev = onPrev,
            onNext = onNext,
            onSeek = onSeek,
            onDismiss = onDismiss,
            isAlbumArtError = isAlbumArtError,
            hapticEnabled = hapticEnabled,
            isHost = isHost,
            isSynced = isSynced,
            isMuted = isMuted,
            localVolume = localVolume,
            onToggleMute = onToggleMute,
            onVolumeChange = onVolumeChange,
            onResync = onResync,
            onLeaveSession = onLeaveSession,
            backdropColors = backdropColors,
        )
    }
}

@Composable
fun FullScreenGlassLyricsContent(
    track: PartyTrackUi,
    subtitle: String,
    albumArt: Bitmap?,
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isAlbumArtError: Boolean = false,
    hapticEnabled: Boolean = true,
    isHost: Boolean = true,
    isSynced: Boolean = true,
    isMuted: Boolean = false,
    localVolume: Float = 1f,
    onToggleMute: () -> Unit = {},
    onVolumeChange: (Float) -> Unit = {},
    onResync: () -> Unit = {},
    onLeaveSession: () -> Unit = {},
    backdropColors: AmbientBackdropColors? = null,
) {
    val ergonomics = SoundShareThemeTokens.ergonomics
    val themeColors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val formattedMeta = remember(track.title, track.artist, track.album) {
        TrackMetadataFormatter.format(
            rawTitle = track.title,
            rawArtist = track.artist,
            rawAlbum = track.album,
        )
    }
    val resolvedSubtitle = formatTrackSubtitle(
        formattedArtist = formattedMeta.artist,
        rawAlbum = track.album,
        fallbackSubtitle = subtitle,
        defaultSubtitle = stringResource(R.string.party_synced_playback),
    )
    val hasArtError = isArtworkErrored(albumArt, isAlbumArtError)
    val hasActiveArtworkBackdrop = isPlaying && albumArt != null && !hasArtError
    val baseColor = if (hasActiveArtworkBackdrop) Color(0xFF0D1112) else themeColors.bgCanvas
    val resolvedBackdrop = backdropColors ?: rememberAmbientBackdropColors(
        trackKey = track.id,
        albumArt = albumArt,
        isActive = hasActiveArtworkBackdrop,
        isAlbumArtError = hasArtError,
        defaultBaseColor = baseColor,
    )

    var isAutoScrollLocked by rememberSaveable(track.id) { mutableStateOf(true) }

    FrostedGlassSurface(
        backdropColors = resolvedBackdrop,
        baseColor = baseColor,
        shape = RoundedCornerShape(0.dp),
        showRimBorder = false,
        modifier = modifier
            .fillMaxSize()
            .background(baseColor),
    ) { useDarkForeground ->
        val fgPeak = if (useDarkForeground) SoundShareThemeTokens.colors.inkPeak else Color.White
        val fgMuted = if (useDarkForeground) {
            SoundShareThemeTokens.colors.inkSecondary
        } else {
            Color.White.copy(alpha = 0.72f)
        }
        val pillBg = if (useDarkForeground) {
            SoundShareThemeTokens.colors.bgElevated.copy(alpha = 0.85f)
        } else {
            Color.White.copy(alpha = 0.14f)
        }
        val pillBorder = if (useDarkForeground) {
            SoundShareThemeTokens.colors.border
        } else {
            Color.White.copy(alpha = 0.22f)
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp

            if (isLandscapeSplit) {
                Row(modifier = Modifier.fillMaxSize()) {
                    val infoAndControlsPane: @Composable (Modifier) -> Unit = { paneMod ->
                        Column(
                            modifier = paneMod
                                .verticalScroll(rememberScrollState())
                                .padding(20.dp),
                            verticalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (lyrics.source.isNotBlank()) {
                                        stringResource(R.string.party_lyrics_source_fmt, lyrics.source)
                                    } else {
                                        stringResource(R.string.party_lyrics_button)
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = fgMuted,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    LyricsLockToggleButton(
                                        locked = isAutoScrollLocked,
                                        useDarkForeground = useDarkForeground,
                                        onClick = {
                                            if (hapticEnabled) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            }
                                            isAutoScrollLocked = !isAutoScrollLocked
                                        },
                                        modifier = Modifier.testTag("lyrics_lock_toggle"),
                                    )
                                    GlassIconPill(
                                        icon = Icons.Rounded.CloseFullscreen,
                                        contentDescription = stringResource(R.string.party_lyrics_fullscreen_close),
                                        tint = fgPeak,
                                        backgroundColor = pillBg,
                                        borderColor = pillBorder,
                                        onClick = onDismiss,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                CompactTrackArtworkBadge(
                                    size = 64.dp,
                                    albumArt = albumArt,
                                    isAlbumArtError = hasArtError,
                                    borderColor = pillBorder,
                                    tintMuted = fgMuted,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = formattedMeta.title,
                                        style = MaterialTheme.typography.titleLarge,
                                        color = fgPeak,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = resolvedSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = fgMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            FullScreenTransportWell(
                                isHost = isHost,
                                isPlaying = isPlaying,
                                positionMs = positionMs,
                                durationMs = durationMs,
                                isSynced = isSynced,
                                isMuted = isMuted,
                                localVolume = localVolume,
                                onPlayPause = onPlayPause,
                                onPrev = onPrev,
                                onNext = onNext,
                                onSeek = onSeek,
                                onToggleMute = onToggleMute,
                                onVolumeChange = onVolumeChange,
                                onResync = onResync,
                                onLeaveSession = onLeaveSession,
                                hapticEnabled = hapticEnabled,
                            )
                        }
                    }

                    val lyricsPane: @Composable (Modifier) -> Unit = { paneMod ->
                        Box(modifier = paneMod.padding(vertical = 8.dp)) {
                            GlassmorphicLyricsViewport(
                                lyrics = lyrics,
                                isFullscreen = true,
                                useDarkForeground = useDarkForeground,
                                isAutoScrollLocked = isAutoScrollLocked,
                                onLockAndCenter = { isAutoScrollLocked = true },
                                positionMs = positionMs,
                                durationMs = durationMs,
                                isPlaying = isPlaying,
                                onSeekToLineMs = onSeek,
                                hapticEnabled = hapticEnabled,
                                allowTapToSeek = isHost,
                            )
                        }
                    }

                    if (ergonomics.isLeftHanded) {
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
                        lyricsPane(
                            Modifier
                                .weight(1.15f)
                                .fillMaxHeight(),
                        )
                    } else {
                        lyricsPane(
                            Modifier
                                .weight(1.15f)
                                .fillMaxHeight(),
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
                    // Portrait header
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CompactTrackArtworkBadge(
                            size = 44.dp,
                            albumArt = albumArt,
                            isAlbumArtError = hasArtError,
                            borderColor = pillBorder,
                            tintMuted = fgMuted,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = formattedMeta.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = fgPeak,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val subLine = if (lyrics.source.isNotBlank()) {
                                "$resolvedSubtitle · ${lyrics.source}"
                            } else {
                                resolvedSubtitle
                            }
                            Text(
                                text = subLine,
                                style = MaterialTheme.typography.bodySmall,
                                color = fgMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        LyricsLockToggleButton(
                            locked = isAutoScrollLocked,
                            useDarkForeground = useDarkForeground,
                            onClick = {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                isAutoScrollLocked = !isAutoScrollLocked
                            },
                            modifier = Modifier.testTag("lyrics_lock_toggle"),
                        )
                        GlassIconPill(
                            icon = Icons.Rounded.CloseFullscreen,
                            contentDescription = stringResource(R.string.party_lyrics_fullscreen_close),
                            tint = fgPeak,
                            backgroundColor = pillBg,
                            borderColor = pillBorder,
                            onClick = onDismiss,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                        GlassmorphicLyricsViewport(
                            lyrics = lyrics,
                            isFullscreen = true,
                            useDarkForeground = useDarkForeground,
                            isAutoScrollLocked = isAutoScrollLocked,
                            onLockAndCenter = { isAutoScrollLocked = true },
                            positionMs = positionMs,
                            durationMs = durationMs,
                            isPlaying = isPlaying,
                            onSeekToLineMs = onSeek,
                            hapticEnabled = hapticEnabled,
                            allowTapToSeek = isHost,
                        )
                    }

                    FullScreenTransportWell(
                        isHost = isHost,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        isSynced = isSynced,
                        isMuted = isMuted,
                        localVolume = localVolume,
                        onPlayPause = onPlayPause,
                        onPrev = onPrev,
                        onNext = onNext,
                        onSeek = onSeek,
                        onToggleMute = onToggleMute,
                        onVolumeChange = onVolumeChange,
                        onResync = onResync,
                        onLeaveSession = onLeaveSession,
                        hapticEnabled = hapticEnabled,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactTrackArtworkBadge(
    size: androidx.compose.ui.unit.Dp,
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

private fun formatTrackSubtitle(
    formattedArtist: String,
    rawAlbum: String,
    fallbackSubtitle: String,
    defaultSubtitle: String,
): String {
    val cleanAlbum = rawAlbum.trim()
    val cleanFallback = fallbackSubtitle
        .trim()
        .takeUnless { it.equals("Unknown Artist", ignoreCase = true) }
        .orEmpty()
    return when {
        formattedArtist.isNotBlank() && cleanAlbum.isNotBlank() -> "$formattedArtist · $cleanAlbum"
        formattedArtist.isNotBlank() -> formattedArtist
        cleanAlbum.isNotBlank() -> cleanAlbum
        cleanFallback.isNotBlank() -> cleanFallback
        else -> defaultSubtitle
    }
}

@Composable
private fun FullScreenTransportWell(
    isHost: Boolean,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    isSynced: Boolean,
    isMuted: Boolean,
    localVolume: Float,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onResync: () -> Unit,
    onLeaveSession: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    ElevatedGlassCard(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.surface,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AppleMusicPlayerScrubber(
                positionMs = positionMs,
                durationMs = durationMs,
                interactive = isHost,
                onSeek = onSeek,
            )
            if (isHost) {
                HostBorderlessTransport(
                    isPlaying = isPlaying,
                    onPlayPause = onPlayPause,
                    onPrev = onPrev,
                    onNext = onNext,
                    hapticEnabled = hapticEnabled,
                )
            } else {
                ReceiverControlStrip(
                    isSynced = isSynced,
                    isMuted = isMuted,
                    volume = localVolume,
                    onToggleMute = onToggleMute,
                    onVolumeChange = onVolumeChange,
                    onResync = onResync,
                    onLeaveSession = onLeaveSession,
                    hapticEnabled = hapticEnabled,
                )
            }
        }
    }
}

/**
 * Lightweight glassy ambient gradient container used for full-screen lyrics mode.
 */
@Composable
private fun FrostedGlassSurface(
    backdropColors: AmbientBackdropColors,
    baseColor: Color,
    shape: RoundedCornerShape,
    modifier: Modifier = Modifier,
    showRimBorder: Boolean = true,
    content: @Composable BoxScope.(useDarkForeground: Boolean) -> Unit,
) {
    val useDarkForeground = !backdropColors.isActive && baseColor.luminance() > 0.5f

    Box(
        modifier = modifier
            .clip(shape)
            .then(
                if (showRimBorder) {
                    Modifier.border(
                        width = 1.dp,
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color.White.copy(alpha = if (useDarkForeground) 0.45f else 0.24f),
                                Color.White.copy(alpha = if (useDarkForeground) 0.12f else 0.06f),
                            ),
                        ),
                        shape = shape,
                    )
                } else {
                    Modifier
                },
            ),
    ) {
        GlassyAmbientBackdrop(
            backdropColors = backdropColors,
            baseColor = baseColor,
            modifier = Modifier
                .fillMaxSize()
                .testTag("fullscreen_ambient_backdrop"),
        )

        content(useDarkForeground)
    }
}

/**
 * Prominent Lock / Unlock toggle pill for the lyrics header strip.
 */
@Composable
fun LyricsLockToggleButton(
    locked: Boolean,
    useDarkForeground: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val iconTint = when {
        locked && useDarkForeground -> colors.onPrimaryFill
        locked -> colors.onPrimaryFill
        useDarkForeground -> colors.inkPeak
        else -> Color.White
    }
    val containerColor = when {
        locked -> colors.inkPrimary
        useDarkForeground -> colors.bgElevated
        else -> Color.White.copy(alpha = 0.14f)
    }
    val borderColor = when {
        locked -> colors.inkPrimary
        useDarkForeground -> colors.border
        else -> Color.White.copy(alpha = 0.26f)
    }
    val cd = stringResource(if (locked) R.string.party_lyrics_unlock else R.string.party_lyrics_lock)

    Surface(
        shape = SoundShareCorners.pill,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = modifier
            .heightIn(min = 34.dp)
            .clip(SoundShareCorners.pill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = cd },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (locked) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(15.dp),
            )
            Text(
                text = stringResource(
                    if (locked) R.string.party_lyrics_locked_badge else R.string.party_lyrics_unlocked_badge,
                ),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = iconTint,
                maxLines = 1,
            )
        }
    }
}

/**
 * Scrollable synced/plain lyrics viewport shared by the Lyrics Card and Full-Screen modal:
 * - Soft top & bottom DstIn alpha-fade masks
 * - Strict active-line pin & scroll block when [isAutoScrollLocked] is true
 * - Free manual scroll, tap-to-seek on any synced line, and Sync re-centering when unlocked
 * - Moving light-text sweep and letter-by-letter shatter on past words
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlassmorphicLyricsViewport(
    lyrics: PartyLyricsUi,
    isFullscreen: Boolean,
    useDarkForeground: Boolean,
    isAutoScrollLocked: Boolean,
    onLockAndCenter: () -> Unit,
    positionMs: Int,
    durationMs: Int,
    isPlaying: Boolean,
    onSeekToLineMs: (Int) -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
    allowTapToSeek: Boolean = true,
) {
    val listState = rememberLazyListState()
    val plainScrollState = rememberScrollState()
    val view = LocalView.current
    var viewportHeightPx by remember { mutableIntStateOf(0) }
    var isManualBrowsing by remember { mutableStateOf(false) }
    var manualEpoch by remember { mutableIntStateOf(0) }

    // High-refresh micro-clock interpolation between 200ms engine ticks, bounded to 280ms per tick.
    var smoothPosMs by remember { mutableLongStateOf(positionMs.toLong()) }
    LaunchedEffect(positionMs, isPlaying) {
        val anchorPos = positionMs.toLong()
        smoothPosMs = anchorPos
        if (!isPlaying) return@LaunchedEffect
        var startFrame = -1L
        var elapsed = 0L
        while (elapsed < 280L) {
            withFrameMillis { now ->
                if (startFrame < 0L) startFrame = now
                elapsed = (now - startFrame).coerceAtLeast(0L)
                smoothPosMs = anchorPos + elapsed.coerceAtMost(280L)
            }
        }
    }

    val fgActive = if (useDarkForeground) SoundShareThemeTokens.colors.inkPeak else Color.White
    val fgInactive = if (useDarkForeground) {
        SoundShareThemeTokens.colors.inkSecondary
    } else {
        Color.White.copy(alpha = 0.62f)
    }
    val activePillBg = if (useDarkForeground) {
        SoundShareThemeTokens.colors.inkPeak.copy(alpha = 0.11f)
    } else {
        Color.White.copy(alpha = 0.14f)
    }
    val activePillBorder = if (useDarkForeground) {
        SoundShareThemeTokens.colors.border
    } else {
        Color.White.copy(alpha = 0.24f)
    }

    LaunchedEffect(isAutoScrollLocked) {
        if (isAutoScrollLocked) {
            isManualBrowsing = false
        }
    }

    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    if (!isAutoScrollLocked) {
                        isManualBrowsing = true
                        manualEpoch++
                    }
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    manualEpoch++
                }
            }
        }
    }

    LaunchedEffect(manualEpoch, isManualBrowsing, isAutoScrollLocked) {
        if (isManualBrowsing && !isAutoScrollLocked && !listState.isScrollInProgress) {
            delay(4_000L)
            isManualBrowsing = false
        }
    }

    val activeIdx = lyrics.activeLineIndex
    val syntheticAnchorMs = remember(activeIdx, lyrics.lines) { positionMs.toLong() }
    LaunchedEffect(activeIdx, isAutoScrollLocked, isManualBrowsing, viewportHeightPx, lyrics.lines.size, lyrics.isSynced) {
        if (!lyrics.isSynced || lyrics.lines.isEmpty()) return@LaunchedEffect
        if (!isAutoScrollLocked && isManualBrowsing) return@LaunchedEffect
        if (!isAutoScrollLocked) return@LaunchedEffect

        val target = if (activeIdx in lyrics.lines.indices) activeIdx else 0
        val visibleInfo = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
        if (visibleInfo != null && viewportHeightPx > 0) {
            val desiredTop = (viewportHeightPx - visibleInfo.size) / 2
            val delta = (visibleInfo.offset - desiredTop).toFloat()
            if (abs(delta) > 4f) {
                listState.animateScrollBy(delta)
            }
        } else {
            listState.animateScrollToItem(index = target, scrollOffset = 0)
        }
    }

    // Soft vertical top/bottom DstIn alpha-fade mask so lyrics melt smoothly into the ambient backdrop.
    val edgeFadeModifier = Modifier
        .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
        .drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.06f to Color.Black,
                    0.92f to Color.Black,
                    1f to Color.Transparent,
                ),
                blendMode = BlendMode.DstIn,
            )
        }

    Box(modifier = modifier.fillMaxSize()) {
        when {
            lyrics.loading -> {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = fgActive,
                    )
                    Text(
                        text = stringResource(R.string.party_lyrics_loading),
                        style = MaterialTheme.typography.bodyMedium,
                        color = fgActive,
                    )
                }
            }

            lyrics.isSynced && lyrics.lines.isNotEmpty() -> {
                val verticalPad = if (isFullscreen) 48.dp else 18.dp
                LazyColumn(
                    state = listState,
                    userScrollEnabled = !isAutoScrollLocked,
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("lyrics_lazy_column")
                        .then(edgeFadeModifier)
                        .onSizeChanged { size -> viewportHeightPx = size.height },
                    contentPadding = PaddingValues(
                        start = if (isFullscreen) 20.dp else 8.dp,
                        end = if (isFullscreen) 20.dp else 8.dp,
                        top = verticalPad,
                        bottom = verticalPad,
                    ),
                    verticalArrangement = Arrangement.spacedBy(if (isFullscreen) 12.dp else 8.dp),
                ) {
                    itemsIndexed(
                        items = lyrics.lines,
                        key = { idx, _ -> idx },
                    ) { idx, line ->
                        val isActive = idx == lyrics.activeLineIndex
                        val isPastLine = lyrics.activeLineIndex >= 0 && idx < lyrics.activeLineIndex
                        val words = remember(lyrics, idx, syntheticAnchorMs) {
                            PartyLyricTimings.resolveWordsForLine(
                                lyrics = lyrics,
                                lineIndex = idx,
                                fallbackPositionMs = syntheticAnchorMs,
                            )
                        }
                        val lineTimestampMs = remember(lyrics, idx, durationMs) {
                            resolveLineTimestampMs(lyrics = lyrics, lineIndex = idx, durationMs = durationMs)
                        }
                        val linePillBg by animateColorAsState(
                            targetValue = if (isActive) {
                                activePillBg.copy(alpha = activePillBg.alpha * 0.78f)
                            } else {
                                Color.Transparent
                            },
                            label = "lyric_line_pill_bg",
                        )
                        val lineClickable = !isAutoScrollLocked && allowTapToSeek

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(linePillBg)
                                .then(
                                    if (isActive) {
                                        Modifier.border(1.dp, activePillBorder, RoundedCornerShape(14.dp))
                                    } else {
                                        Modifier
                                    },
                                )
                                .then(
                                    if (lineClickable) {
                                        Modifier.clickable(role = Role.Button) {
                                            if (hapticEnabled) {
                                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            }
                                            onSeekToLineMs(lineTimestampMs)
                                        }
                                    } else {
                                        Modifier
                                    },
                                )
                                .semantics { contentDescription = line }
                                .padding(
                                    horizontal = if (isFullscreen) 14.dp else 12.dp,
                                    vertical = if (isFullscreen) 10.dp else 8.dp,
                                ),
                        ) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(
                                    if (isFullscreen) 8.dp else 6.dp,
                                    Alignment.Start,
                                ),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                words.forEachIndexed { wordIdx, word ->
                                    AnimatedShatterLyricWord(
                                        word = word,
                                        lineIndex = idx,
                                        wordIndex = wordIdx,
                                        isActiveLine = isActive,
                                        isPastLine = isPastLine,
                                        smoothPosMs = smoothPosMs,
                                        allowShatter = isAutoScrollLocked && !isManualBrowsing,
                                        isFullscreen = isFullscreen,
                                        useDarkForeground = useDarkForeground,
                                        fgActive = fgActive,
                                        fgInactive = fgInactive,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            lyrics.plainText.isNotBlank() -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(edgeFadeModifier)
                        .verticalScroll(plainScrollState)
                        .padding(
                            horizontal = if (isFullscreen) 24.dp else 12.dp,
                            vertical = if (isFullscreen) 28.dp else 22.dp,
                        ),
                ) {
                    Text(
                        text = lyrics.plainText,
                        style = if (isFullscreen) {
                            MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        } else {
                            MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
                        },
                        textAlign = TextAlign.Start,
                        color = fgActive,
                    )
                }
            }

            else -> {
                Text(
                    text = stringResource(R.string.party_lyrics_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = fgInactive,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(20.dp),
                )
            }
        }

        if ((!isAutoScrollLocked || isManualBrowsing) &&
            lyrics.isSynced &&
            lyrics.activeLineIndex in lyrics.lines.indices
        ) {
            Surface(
                shape = SoundShareCorners.pill,
                color = activePillBg.copy(alpha = (activePillBg.alpha + 0.16f).coerceAtMost(0.92f)),
                border = BorderStroke(1.dp, activePillBorder),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(10.dp)
                    .heightIn(min = 36.dp)
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        isManualBrowsing = false
                        onLockAndCenter()
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = null,
                        tint = fgActive,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.party_lyrics_sync_button),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = fgActive,
                    )
                }
            }
        }
    }
}

private fun resolveLineTimestampMs(
    lyrics: PartyLyricsUi,
    lineIndex: Int,
    durationMs: Int,
): Int {
    val explicit = lyrics.lineStartMs.getOrNull(lineIndex)
    if (explicit != null && explicit >= 0L) {
        return explicit.toInt()
    }
    val wordStart = lyrics.lineWords.getOrNull(lineIndex)?.firstOrNull()?.startMs
    if (wordStart != null && wordStart >= 0L) {
        return wordStart.toInt()
    }
    val totalLines = lyrics.lines.size.coerceAtLeast(1)
    val safeDuration = durationMs.coerceAtLeast(1)
    return ((safeDuration.toLong() * lineIndex) / totalLines).toInt()
}

/**
 * Renders one lyric word with:
 * - Moving illuminated horizontal light-text sweep (`Brush.horizontalGradient`) during playback.
 * - Letter-by-letter shatter fracture (randomized outward scatter, rotation, scale-down, fade-out
 *   via `graphicsLayer`, or clean opacity fade under `reducedMotion`) after playback sweeps past it.
 * - Full crisp restoration whenever unlocked / manually browsing or seeking back before [word.endMs].
 */
@Composable
private fun AnimatedShatterLyricWord(
    word: PartyLyricWordUi,
    lineIndex: Int,
    wordIndex: Int,
    isActiveLine: Boolean,
    isPastLine: Boolean,
    smoothPosMs: Long,
    allowShatter: Boolean,
    isFullscreen: Boolean,
    useDarkForeground: Boolean,
    fgActive: Color,
    fgInactive: Color,
) {
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val spanMs = (word.endMs - word.startMs).coerceAtLeast(1L)
    val isWordPast = isPastLine || (isActiveLine && smoothPosMs >= word.endMs)
    val isWordActive = isActiveLine && smoothPosMs in word.startMs until word.endMs

    val shouldShatter = allowShatter && isWordPast
    val shatterProgress by animateFloatAsState(
        targetValue = if (shouldShatter) 1f else 0f,
        animationSpec = tween(
            durationMillis = if (reducedMotion) 180 else 520,
            easing = FastOutSlowInEasing,
        ),
        label = "letter_shatter",
    )

    val activeScale by animateFloatAsState(
        targetValue = if (isWordActive && !reducedMotion) 1.06f else 1f,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 160),
        label = "word_active_scale",
    )

    var measuredWidthPx by remember(word.text) { mutableFloatStateOf(0f) }

    val baseStyle = when {
        isFullscreen && isActiveLine ->
            MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold)
        isFullscreen ->
            MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
        isActiveLine ->
            MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        else ->
            MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    }.copy(textAlign = TextAlign.Start)

    val stateTag = when {
        shouldShatter -> "lyric_word_dissolved"
        isWordActive -> "lyric_word_active"
        else -> "lyric_word_visible"
    }

    Box(
        modifier = Modifier
            .testTag(stateTag)
            .graphicsLayer {
                scaleX = activeScale
                scaleY = activeScale
            },
    ) {
        if (shatterProgress <= 0.01f) {
            val sweepProgress = if (isWordActive) {
                ((smoothPosMs - word.startMs).toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)
            } else {
                0f
            }
            val sweepStyle = if (isWordActive && measuredWidthPx > 2f) {
                val center = (measuredWidthPx * sweepProgress).coerceIn(1f, measuredWidthPx - 1f)
                val halfBeam = (measuredWidthPx * 0.28f).coerceAtLeast(14f)
                val beamStart = ((center - halfBeam) / measuredWidthPx).coerceIn(0f, 0.96f)
                val beamPeak = (center / measuredWidthPx).coerceIn(beamStart, 0.99f)
                val beamEnd = ((center + halfBeam) / measuredWidthPx).coerceIn(beamPeak, 1f)
                val sweptColor = if (useDarkForeground) fgActive else Color(0xFFEAE5E1)
                val beamColor = if (useDarkForeground) Color.Black else Color.White

                baseStyle.copy(
                    brush = Brush.horizontalGradient(
                        colorStops = arrayOf(
                            0f to sweptColor,
                            beamStart to sweptColor,
                            beamPeak to beamColor,
                            beamEnd to fgInactive,
                            1f to fgInactive,
                        ),
                        startX = 0f,
                        endX = measuredWidthPx,
                    ),
                    shadow = Shadow(
                        color = beamColor.copy(alpha = 0.62f),
                        offset = Offset.Zero,
                        blurRadius = 12f,
                    ),
                )
            } else {
                baseStyle
            }

            Text(
                text = word.text,
                style = sweepStyle,
                color = when {
                    isWordActive && measuredWidthPx > 2f -> Color.Unspecified
                    isWordPast -> fgActive.copy(alpha = 0.86f)
                    else -> fgInactive
                },
                onTextLayout = { layout ->
                    measuredWidthPx = layout.size.width.toFloat()
                },
            )
        } else if (reducedMotion) {
            // Reduced-motion clean opacity fade fallback without scatter/rotation.
            Text(
                text = word.text,
                style = baseStyle,
                color = fgActive,
                modifier = Modifier.graphicsLayer {
                    alpha = (1f - shatterProgress).coerceIn(0f, 1f)
                },
            )
        } else {
            // Preserve FlowRow word slot while individual characters shatter outward cleanly.
            Text(
                text = word.text,
                style = baseStyle,
                modifier = Modifier.alpha(0f),
            )
            if (shatterProgress < 0.99f) {
                Row {
                    word.text.forEachIndexed { charIdx, ch ->
                        val rawHash = (charIdx * 131 + wordIndex * 53 + lineIndex * 29 + ch.code * 17)
                        val positiveHash = rawHash and 0x7FFF
                        val angleRad = ((positiveHash % 360) * Math.PI / 180.0).toFloat()
                        val distanceFactor = 0.65f + ((positiveHash ushr 4) % 45) / 100f
                        val rotSign = if ((charIdx + wordIndex + positiveHash) % 2 == 0) 1f else -1f
                        val rotMag = 20f + (positiveHash % 24).toFloat()
                        val stagger = ((charIdx % 4) * 0.055f).coerceAtMost(0.22f)

                        Text(
                            text = ch.toString(),
                            style = baseStyle,
                            color = fgActive,
                            modifier = Modifier.graphicsLayer {
                                val t = ((shatterProgress - stagger) / (1f - stagger)).coerceIn(0f, 1f)
                                val eased = t * t
                                val maxTravel = 24.dp.toPx() * distanceFactor
                                translationX = cos(angleRad) * maxTravel * t
                                translationY = (sin(angleRad) * maxTravel - 8.dp.toPx()) * t
                                rotationZ = rotSign * rotMag * t
                                val s = (1f - 0.65f * eased).coerceAtLeast(0.25f)
                                scaleX = s
                                scaleY = s
                                alpha = (1f - eased).coerceIn(0f, 1f)
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassIconPill(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    tint: Color,
    backgroundColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
) {
    Surface(
        shape = SoundShareCorners.pill,
        color = backgroundColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .size(34.dp)
            .clip(SoundShareCorners.pill)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}
