package com.example.soundshare.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.lerp
import com.example.soundshare.R
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
import com.example.soundshare.ui.theme.FigtreeFontFamily
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Stitch-styled inset segmented selector (#07090A track, 1dp #282F32 border, #1D2326 active pill).
 * Never mirrored for left-handed mode (ui_ux.md §4: Party Stereo/Left/Right never mirrors).
 */
@Composable
fun SegmentedOptionRow(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.pill,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEachIndexed { index, label ->
                val isSelected = index == selectedIndex
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(SoundShareCorners.pill)
                        .background(if (isSelected) colors.bgElevated else colors.bgRecessed)
                        .semantics { selected = isSelected }
                        .clickable(
                            enabled = enabled,
                            role = Role.Tab,
                            onClick = {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                onSelect(index)
                            },
                        )
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = when {
                            !enabled -> colors.inkMuted
                            isSelected -> colors.inkPeak
                            else -> colors.inkSecondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Stitch-styled transport cluster:
 * - #1D2326 Prev/Next circles with 1dp #282F32 border (48dp touch targets)
 * - Solid #CAC1BC Play/Pause circle with #0D1112 icon (56dp)
 * - Never mirrors prev <-> next in left-handed mode.
 */
@Composable
fun TransportCluster(
    isPlaying: Boolean,
    onPlayPause: () -> Unit,
    modifier: Modifier = Modifier,
    onPrev: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    enabled: Boolean = true,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onPrev != null) {
                Surface(
                    shape = CircleShape,
                    color = colors.bgElevated,
                    border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled, role = Role.Button) {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            }
                            onPrev()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = stringResource(R.string.transport_prev),
                            tint = if (enabled) colors.inkPrimary else colors.inkMuted,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            Surface(
                shape = CircleShape,
                color = if (enabled) colors.inkPrimary else colors.bgElevated,
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, role = Role.Button) {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        }
                        onPlayPause()
                    },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = stringResource(
                            if (isPlaying) R.string.transport_pause else R.string.transport_play,
                        ),
                        tint = if (enabled) colors.onPrimaryFill else colors.inkMuted,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            if (onNext != null) {
                Surface(
                    shape = CircleShape,
                    color = colors.bgElevated,
                    border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled, role = Role.Button) {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            }
                            onNext()
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = stringResource(R.string.transport_next),
                            tint = if (enabled) colors.inkPrimary else colors.inkMuted,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Stitch-styled 6dp recessed #07090A track + #CAC1BC progress fill + circular thumb
 * inside a 48dp accessible hit area (never mirrored).
 */
@Composable
fun PlaybackSeekBar(
    positionMs: Int,
    durationMs: Int,
    onSeek: (Int) -> Unit,
    elapsedText: String,
    durationText: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    showThumb: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val maxMs = durationMs.coerceAtLeast(1)
    val fraction = (positionMs.toFloat() / maxMs.toFloat()).coerceIn(0f, 1f)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(modifier = modifier.fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (enabled && showThumb) 36.dp else 14.dp)
                    .then(
                        if (enabled) {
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
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val trackH = 6.dp.toPx()
                    val trackY = (size.height - trackH) / 2f
                    val radius = CornerRadius(trackH / 2f, trackH / 2f)

                    drawRoundRect(
                        color = colors.bgRecessed,
                        topLeft = Offset(0f, trackY),
                        size = Size(size.width, trackH),
                        cornerRadius = radius,
                    )
                    val fillW = (size.width * fraction).coerceIn(0f, size.width)
                    if (fillW > 0f) {
                        drawRoundRect(
                            color = if (enabled || !showThumb) colors.inkPrimary else colors.inkMuted,
                            topLeft = Offset(0f, trackY),
                            size = Size(fillW, trackH),
                            cornerRadius = radius,
                        )
                    }
                    if (showThumb && enabled) {
                        val thumbR = 6.dp.toPx()
                        val cx = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
                        drawCircle(
                            color = colors.inkPeak,
                            radius = thumbR,
                            center = Offset(cx, size.height / 2f),
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = elapsedText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkSecondary,
                )
                Text(
                    text = durationText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

/**
 * Stitch-styled 5.1 Surround Room Map (#14191B surface, radial dashed geometry to Listener center,
 * opaque #14191B unassigned slots so radial lines sit cleanly behind tiles, FL always front-left).
 */
@Composable
fun SurroundRoomMap(
    slots: List<SurroundSlotUi>,
    onSlotClick: (SurroundSlotUi) -> Unit,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    headerAction: (@Composable () -> Unit)? = null,
    footerContent: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
) {
    val colors = SoundShareThemeTokens.colors
    val slotByRole = slots.associateBy { it.role }

    fun slot(role: SurroundRole): SurroundSlotUi =
        slotByRole[role] ?: SurroundSlotUi(role = role)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SurfaceSection(
            modifier = modifier,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SurroundSound,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.room_map_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                    )
                    if (headerAction != null) {
                        Text(
                            text = "· ${stringResource(R.string.room_map_front)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
                if (headerAction != null) {
                    headerAction()
                } else {
                    Text(
                        text = stringResource(R.string.room_map_front),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HairlineDivider()
            Spacer(modifier = Modifier.height(10.dp))

            Box(modifier = Modifier.fillMaxWidth()) {
                val flActive = slot(SurroundRole.FL).isActive
                val fcActive = slot(SurroundRole.FC).isActive
                val frActive = slot(SurroundRole.FR).isActive
                val lfeActive = slot(SurroundRole.LFE).isActive
                val slActive = slot(SurroundRole.SL).isActive
                val srActive = slot(SurroundRole.SR).isActive

                Canvas(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(vertical = 4.dp),
                ) {
                    val cx = size.width / 2f
                    // Listener circle is centered in the middle row (~46% height since bottom row has label below)
                    val cy = size.height * 0.46f
                    val leftX = size.width * 0.165f
                    val rightX = size.width * 0.835f
                    val topY = 26.dp.toPx()
                    val bottomY = size.height - 40.dp.toPx()
                    val dashActive = PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f)
                    val dashIdle = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)

                    drawCircle(
                        color = colors.border,
                        radius = 34.dp.toPx(),
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = colors.border.copy(alpha = 0.5f),
                        radius = 60.dp.toPx(),
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.dp.toPx()),
                    )

                    val targets = listOf(
                        Offset(leftX, topY) to flActive,
                        Offset(cx, topY) to fcActive,
                        Offset(rightX, topY) to frActive,
                        Offset(leftX, cy) to lfeActive,
                        Offset(leftX, bottomY) to slActive,
                        Offset(rightX, bottomY) to srActive,
                    )
                    targets.forEach { (pt, active) ->
                        drawLine(
                            color = if (active) colors.inkPrimary.copy(alpha = 0.45f) else colors.border.copy(alpha = 0.85f),
                            start = pt,
                            end = Offset(cx, cy),
                            strokeWidth = if (active) 1.25.dp.toPx() else 1.dp.toPx(),
                            pathEffect = if (active) dashActive else dashIdle,
                        )
                    }
                }

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        RoomMapNode(
                            slot = slot(SurroundRole.FL),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.FL)) },
                            modifier = Modifier.weight(1f),
                        )
                        RoomMapNode(
                            slot = slot(SurroundRole.FC),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.FC)) },
                            modifier = Modifier.weight(1f),
                        )
                        RoomMapNode(
                            slot = slot(SurroundRole.FR),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.FR)) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RoomMapNode(
                            slot = slot(SurroundRole.LFE),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.LFE)) },
                            modifier = Modifier.weight(1f),
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = colors.bgRecessed,
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.size(48.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Rounded.Headphones,
                                        contentDescription = null,
                                        tint = colors.inkPrimary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = stringResource(R.string.room_map_listener),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                            )
                        }
                        Spacer(modifier = Modifier.weight(1f))
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        RoomMapNode(
                            slot = slot(SurroundRole.SL),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.SL)) },
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        RoomMapNode(
                            slot = slot(SurroundRole.SR),
                            interactive = interactive,
                            onClick = { onSlotClick(slot(SurroundRole.SR)) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            if (footerContent != null) {
                Spacer(modifier = Modifier.height(12.dp))
                footerContent()
            }
        }
    }
}

@Composable
private fun RoomMapNode(
    slot: SurroundSlotUi,
    interactive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion

    val bgColor by animateColorAsState(
        targetValue = when {
            slot.isPulsingChirp -> lerp(colors.toneHighlight, colors.inkPrimary, 0.24f)
            slot.isActive -> colors.toneHighlight
            else -> colors.toneRaised
        },
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else SoundShareMotion.CHIRP_PULSE_MS),
        label = "slot_bg",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (slot.isPulsingChirp || slot.isSelf) 2.dp else 1.dp,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else SoundShareMotion.CHIRP_PULSE_MS),
        label = "slot_border",
    )
    val borderColor = when {
        slot.isStalled -> colors.ledError
        slot.isPulsingChirp || slot.isSelf || slot.isActive -> colors.inkPrimary
        else -> colors.border
    }

    val cd = if (slot.isActive && !slot.deviceName.isNullOrBlank()) {
        stringResource(R.string.room_map_active_slot, slot.role.code, slot.deviceName)
    } else {
        stringResource(R.string.room_map_assign_slot, slot.role.code)
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .clip(SoundShareCorners.speakerTile)
                .clickable(
                    enabled = interactive,
                    role = Role.Button,
                    onClick = onClick,
                )
                .semantics { contentDescription = cd }
                .padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier.size(52.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (slot.isActive) {
                    Surface(
                        shape = SoundShareCorners.speakerTile,
                        color = bgColor,
                        border = BorderStroke(borderWidth, borderColor),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier.align(Alignment.Center),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Speaker,
                                    contentDescription = null,
                                    tint = colors.inkPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = slot.role.code,
                                    fontFamily = FigtreeFontFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                    lineHeight = 12.sp,
                                    color = colors.inkPeak,
                                )
                            }
                        }
                    }
                } else {
                    // Opaque tonal fill keeps radial dashed lines cleanly behind unassigned slots
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(SoundShareCorners.speakerTile)
                            .background(colors.toneBase),
                        contentAlignment = Alignment.Center,
                    ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val corner = 16.dp.toPx()
                        drawRoundRect(
                            color = borderColor,
                            cornerRadius = CornerRadius(corner, corner),
                            style = Stroke(
                                width = 1.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                            ),
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = null,
                            tint = colors.inkMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = slot.role.code,
                            fontFamily = FigtreeFontFamily,
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.sp,
                            lineHeight = 12.sp,
                            color = colors.inkMuted,
                        )
                    }
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = slot.deviceName?.takeIf { it.isNotBlank() } ?: "—",
            style = MaterialTheme.typography.labelMedium,
            color = if (slot.isActive) colors.inkPeak else colors.inkMuted.copy(alpha = 0f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        }
    }
}
