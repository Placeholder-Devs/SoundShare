package com.example.soundshare.ui.party

import android.graphics.Bitmap
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ExitToApp
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens

val ARTWORK_ERROR_SURFACE_COLOR = Color(0xFFD32F2F)

/**
 * Elevated glass container with crisp 1dp translucent specular border, soft ambient drop shadow,
 * and subtle tinted glass fill for clear visual separation over dark and vivid ambient palettes.
 */
@Composable
fun ElevatedGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = SoundShareCorners.surface,
    contentPadding: PaddingValues = PaddingValues(14.dp),
    ambientAccent: Color? = LocalRootAmbientPalette.current?.takeIf { it.isActive }?.primary,
    shadowElevation: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val isLight = !colors.isDark
    val resolvedTint = ambientAccent ?: colors.bgElevated
    val shadowColor = if (ambientAccent != null && !isLight) {
        ambientAccent.copy(alpha = 0.55f)
    } else {
        Color.Black.copy(alpha = if (isLight) 0.16f else 0.58f)
    }
    val topFill = if (isLight) {
        colors.bgSurface.copy(alpha = 0.90f)
    } else {
        colors.bgSurface.copy(alpha = 0.80f)
    }
    val bottomFill = if (isLight) {
        colors.bgElevated.copy(alpha = 0.86f)
    } else {
        colors.bgCanvas.copy(alpha = 0.88f)
    }
    val tintVeilAlpha = if (ambientAccent != null) (if (isLight) 0.05f else 0.12f) else 0f
    val borderBrush = Brush.linearGradient(
        colors = if (isLight) {
            listOf(
                Color.White.copy(alpha = 0.72f),
                colors.border.copy(alpha = 0.60f),
            )
        } else {
            listOf(
                Color.White.copy(alpha = 0.28f),
                Color.White.copy(alpha = 0.08f),
            )
        },
    )

    Box(
        modifier = modifier
            .shadow(
                elevation = shadowElevation,
                shape = shape,
                clip = false,
                ambientColor = shadowColor,
                spotColor = Color.Black.copy(alpha = if (isLight) 0.18f else 0.68f),
            )
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topFill, bottomFill)))
            .then(
                if (tintVeilAlpha > 0f) {
                    Modifier.background(resolvedTint.copy(alpha = tintVeilAlpha))
                } else {
                    Modifier
                },
            )
            .border(width = 1.dp, brush = borderBrush, shape = shape),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Prominent 1:1 square album artwork frame with Apple Music–inspired subtle spring scale
 * animation between playing and paused states.
 * Artwork decode errors render deterministically as a solid `#D32F2F` red surface.
 */
@Composable
fun PartyAlbumArtworkFrame(
    trackTitle: String,
    formatDesc: String,
    albumArt: Bitmap?,
    isAlbumArtError: Boolean,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    maxFrameWidth: Dp = 440.dp,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val hasError = isArtworkErrored(albumArt, isAlbumArtError)
    val artScale by animateFloatAsState(
        targetValue = if (isPlaying) 1.0f else 0.92f,
        animationSpec = if (reducedMotion) {
            snap()
        } else {
            spring(dampingRatio = 0.72f, stiffness = 260f)
        },
        label = "album_art_play_scale",
    )
    val artworkShape = RoundedCornerShape(16.dp)

    BoxWithConstraints(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        val frameSize = maxWidth.coerceAtMost(maxFrameWidth)
        Box(
            modifier = Modifier
                .width(frameSize)
                .aspectRatio(1f)
                .graphicsLayer {
                    scaleX = artScale
                    scaleY = artScale
                }
                .shadow(
                    elevation = if (isPlaying) 16.dp else 4.dp,
                    shape = artworkShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = 0.55f),
                    spotColor = Color.Black.copy(alpha = 0.65f),
                )
                .clip(artworkShape)
                .background(if (hasError) ARTWORK_ERROR_SURFACE_COLOR else colors.bgRecessed)
                .border(
                    width = spacing.hairline,
                    color = if (hasError) Color.White.copy(alpha = 0.26f) else colors.border,
                    shape = artworkShape,
                )
                .then(
                    if (hasError) {
                        val errDesc = stringResource(R.string.party_cd_album_art_error, trackTitle)
                        Modifier
                            .testTag("album_art_error_surface")
                            .semantics { contentDescription = errDesc }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                hasError -> {
                    Icon(
                        imageVector = Icons.Rounded.BrokenImage,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(48.dp),
                    )
                }

                albumArt != null -> {
                    val artBitmap = remember(albumArt) { albumArt.asImageBitmap() }
                    if (albumArt.width != albumArt.height) {
                        Image(
                            bitmap = artBitmap,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        Modifier.blur(26.dp, BlurredEdgeTreatment.Rectangle)
                                    } else {
                                        Modifier
                                    },
                                ),
                        )
                    }
                    Image(
                        bitmap = artBitmap,
                        contentDescription = stringResource(R.string.party_cd_album_art, trackTitle),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                else -> {
                    Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = stringResource(R.string.party_cd_album_art, trackTitle),
                        tint = colors.inkMuted,
                        modifier = Modifier.size(64.dp),
                    )
                }
            }

            if (formatDesc.isNotBlank()) {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.bgCanvas.copy(alpha = 0.78f),
                    border = BorderStroke(spacing.hairline, colors.border),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.GraphicEq,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = formatDesc,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkPeak,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Slim rounded scrubber displaying tabular elapsed time on the left and remaining countdown
 * (`-m:ss`) on the right. Supports scrubbing for Host and read-only display for Receiver.
 */
@Composable
fun AppleMusicPlayerScrubber(
    positionMs: Int,
    durationMs: Int,
    interactive: Boolean,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val maxMs = durationMs.coerceAtLeast(1)
    val fraction = (positionMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
    val elapsedText = FsProtocol.formatDuration(positionMs)
    val remainingText = TrackMetadataFormatter.formatRemainingDuration(positionMs, durationMs)
    val canScrub = interactive && durationMs > 0

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier = modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (canScrub) 24.dp else 12.dp)
                    .testTag(if (interactive) "host_scrubber" else "receiver_progress_track")
                    .then(
                        if (canScrub) {
                            Modifier
                                .pointerInput(maxMs) {
                                    detectTapGestures { offset ->
                                        val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        onSeek((f * maxMs).toInt())
                                    }
                                }
                                .pointerInput(maxMs) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        val f = (change.position.x / size.width.coerceAtLeast(1))
                                            .coerceIn(0f, 1f)
                                        onSeek((f * maxMs).toInt())
                                    }
                                }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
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
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .clip(SoundShareCorners.pill)
                            .background(colors.inkPeak),
                    )
                }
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
                Text(
                    text = remainingText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

/**
 * Crisp borderless Apple Music–style Host transport icons (Skip Previous, Play/Pause, Skip Next).
 */
@Composable
fun HostBorderlessTransport(
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier
                .fillMaxWidth()
                .testTag("host_transport_controls"),
            horizontalArrangement = Arrangement.spacedBy(32.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onPrev()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = stringResource(R.string.transport_prev),
                    tint = if (enabled) colors.inkPeak else colors.inkMuted,
                    modifier = Modifier.size(30.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onPlayPause()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(
                        if (isPlaying) R.string.transport_pause else R.string.transport_play,
                    ),
                    tint = if (enabled) colors.inkPeak else colors.inkMuted,
                    modifier = Modifier.size(38.dp),
                )
            }

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onNext()
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = stringResource(R.string.transport_next),
                    tint = if (enabled) colors.inkPeak else colors.inkMuted,
                    modifier = Modifier.size(30.dp),
                )
            }
        }
    }
}

/**
 * Dedicated Receiver control strip displaying clock-sync status, local Mute/Volume control,
 * Re-sync button, and Leave Session button without exposing host-only Next/Seek actions.
 */
@Composable
fun ReceiverControlStrip(
    isSynced: Boolean,
    isMuted: Boolean,
    volume: Float,
    onToggleMute: () -> Unit,
    onVolumeChange: (Float) -> Unit,
    onResync: () -> Unit,
    onLeaveSession: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag("receiver_transport_controls"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .testTag("receiver_synced_badge"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LedIndicatorDot(status = if (isSynced) LedStatus.LIVE else LedStatus.CONNECTING)
                    Text(
                        text = stringResource(
                            if (isSynced) R.string.party_receiver_synced_badge else R.string.party_receiver_syncing_badge,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(modifier = Modifier.weight(1f))

            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onResync()
                    }
                    .testTag("receiver_resync_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sync,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.party_receiver_resync),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.inkPeak,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgElevated,
                border = BorderStroke(1.dp, colors.ledError.copy(alpha = 0.45f)),
                modifier = Modifier
                    .heightIn(min = 38.dp)
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onLeaveSession()
                    }
                    .testTag("receiver_leave_button"),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                        contentDescription = null,
                        tint = colors.ledError,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.party_leave_session),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.ledError,
                        maxLines = 1,
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Surface(
                shape = CircleShape,
                color = if (isMuted) colors.inkPrimary else colors.bgElevated,
                border = BorderStroke(1.dp, if (isMuted) colors.inkPrimary else colors.border),
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onToggleMute()
                    }
                    .testTag("receiver_mute_button"),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isMuted) {
                            Icons.AutoMirrored.Rounded.VolumeOff
                        } else {
                            Icons.AutoMirrored.Rounded.VolumeUp
                        },
                        contentDescription = stringResource(
                            if (isMuted) R.string.party_receiver_unmute else R.string.party_receiver_mute,
                        ),
                        tint = if (isMuted) colors.onPrimaryFill else colors.inkPeak,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            val sliderValue = if (isMuted) 0f else volume.coerceIn(0f, 1f)
            val volCd = stringResource(R.string.party_receiver_volume_label)
            Slider(
                value = sliderValue,
                onValueChange = onVolumeChange,
                colors = SliderDefaults.colors(
                    thumbColor = colors.inkPeak,
                    activeTrackColor = colors.inkPrimary,
                    inactiveTrackColor = colors.bgRecessed,
                ),
                modifier = Modifier
                    .weight(1f)
                    .testTag("receiver_volume_slider")
                    .semantics { contentDescription = volCd },
            )
        }
    }
}

/**
 * Compact, persistent Apple Music–inspired frosted-glass pill mini-player featuring rounded
 * square album art, cleaned single-line title + muted artist subtitle, minimal high-contrast
 * Host or Receiver controls, and a hairline live progress bar.
 */
@Composable
fun FloatingGlassMediaBar(
    media: GlobalMediaBarModel,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    modifier: Modifier = Modifier,
    onOpenPlayer: (() -> Unit)? = null,
    onToggleMute: (() -> Unit)? = null,
    onResync: (() -> Unit)? = null,
    onEndSession: (() -> Unit)? = null,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val hasError = isArtworkErrored(media.albumArt, media.isAlbumArtError)
    val cleaned = remember(media.title, media.subtitle) {
        TrackMetadataFormatter.format(rawTitle = media.title, rawArtist = media.subtitle)
    }
    val maxMs = media.durationMs.coerceAtLeast(1)
    val fraction = (media.positionMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)
    val elapsedText = FsProtocol.formatDuration(media.positionMs)
    val durationText = FsProtocol.formatDuration(media.durationMs)
    val seekEnabled = media.isHost && media.durationMs > 0

    ElevatedGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("floating_media_bar"),
        shape = RoundedCornerShape(22.dp),
        contentPadding = PaddingValues(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 0.dp),
        shadowElevation = 16.dp,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (onOpenPlayer != null) {
                        Modifier.clickable(role = Role.Button) {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            onOpenPlayer()
                        }
                    } else {
                        Modifier
                    },
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Rounded square album artwork
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (hasError) ARTWORK_ERROR_SURFACE_COLOR else colors.bgRecessed)
                    .border(
                        width = 1.dp,
                        color = if (hasError) Color.White.copy(alpha = 0.25f) else colors.border,
                        shape = RoundedCornerShape(10.dp),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    hasError -> Icon(
                        imageVector = Icons.Rounded.BrokenImage,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )

                    media.albumArt != null -> Image(
                        bitmap = remember(media.albumArt) { media.albumArt.asImageBitmap() },
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )

                    else -> Icon(
                        imageVector = Icons.Rounded.MusicNote,
                        contentDescription = null,
                        tint = colors.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cleaned.title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val subtitleText = when {
                        cleaned.artist.isNotBlank() -> cleaned.artist
                        !media.isHost -> stringResource(
                            if (media.isSynced) R.string.party_receiver_synced_badge else R.string.party_receiver_syncing_badge,
                        )
                        else -> stringResource(R.string.party_synced_playback)
                    }
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Text(
                        text = "$elapsedText / $durationText",
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkMuted,
                        maxLines = 1,
                        modifier = Modifier.testTag("media_bar_time"),
                    )
                }
            }

            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (media.isHost) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .clickable(role = Role.Button) {
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    }
                                    onPlayPause()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (media.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = stringResource(
                                    if (media.isPlaying) R.string.transport_pause else R.string.transport_play,
                                ),
                                tint = colors.inkPeak,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .clickable(enabled = media.hasNext, role = Role.Button) {
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    }
                                    onNext()
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = stringResource(R.string.transport_next),
                                tint = if (media.hasNext) colors.inkPeak else colors.inkMuted,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        if (onEndSession != null) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        if (hapticEnabled) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        }
                                        onEndSession()
                                    }
                                    .testTag("media_bar_stop_button"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = stringResource(R.string.party_stop_session_short),
                                    tint = colors.ledError,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .clickable(enabled = onToggleMute != null, role = Role.Button) {
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                    onToggleMute?.invoke()
                                }
                                .testTag("media_bar_mute_button"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (media.isMuted) {
                                    Icons.AutoMirrored.Rounded.VolumeOff
                                } else {
                                    Icons.AutoMirrored.Rounded.VolumeUp
                                },
                                contentDescription = stringResource(
                                    if (media.isMuted) R.string.party_receiver_unmute else R.string.party_receiver_mute,
                                ),
                                tint = colors.inkPeak,
                                modifier = Modifier.size(20.dp),
                            )
                        }

                        if (onResync != null) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        if (hapticEnabled) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        }
                                        onResync()
                                    }
                                    .testTag("media_bar_resync_button"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Sync,
                                    contentDescription = stringResource(R.string.party_receiver_resync),
                                    tint = colors.inkPeak,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        if (onEndSession != null) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .clickable(role = Role.Button) {
                                        if (hapticEnabled) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        }
                                        onEndSession()
                                    }
                                    .testTag("media_bar_leave_button"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ExitToApp,
                                    contentDescription = stringResource(R.string.party_leave_session),
                                    tint = colors.ledError,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Hairline progress bar pinned cleanly at the bottom edge of the floating pill
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 2.dp)
                    .height(8.dp)
                    .testTag("media_bar_scrubber")
                    .then(
                        if (seekEnabled) {
                            Modifier
                                .pointerInput(maxMs) {
                                    detectTapGestures { offset ->
                                        val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                        onSeek((f * maxMs).toInt())
                                    }
                                }
                                .pointerInput(maxMs) {
                                    detectDragGestures { change, _ ->
                                        change.consume()
                                        val f = (change.position.x / size.width.coerceAtLeast(1))
                                            .coerceIn(0f, 1f)
                                        onSeek((f * maxMs).toInt())
                                    }
                                }
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.5.dp)
                        .clip(SoundShareCorners.pill)
                        .background(colors.bgRecessed),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .clip(SoundShareCorners.pill)
                            .background(colors.inkPeak),
                    )
                }
            }
        }
    }
}
