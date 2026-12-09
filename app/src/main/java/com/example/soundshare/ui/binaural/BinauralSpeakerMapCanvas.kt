package com.example.soundshare.ui.binaural

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import com.example.soundshare.R
import com.example.soundshare.ui.binaural.room3d.TrailBuffer
import com.example.soundshare.ui.binaural.room3d.Vec3
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.theme.FigtreeFontFamily
import com.example.soundshare.ui.theme.SoundShareColors
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Clean 2D Spatial Room card displaying 7.1 speaker nodes (without numeric degrees or dB text),
 * listener orientation, glowing tapered comet tails on moving sound objects (both Dolby Atmos OAMD
 * dynamic objects and multi-band spatial estimates), an "Open 3D Room" pill button in the header,
 * and a single subtle status pill below.
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun BinauralSpeakerMapCanvas(
    state: BinauralUiState,
    onOpen3DRoom: () -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
    onSpeakerLongPress: (Speaker71) -> Unit,
    onObjectPositionChange: (Float, Float) -> Unit,
    onResetSoloMute: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenSettings: () -> Unit = {},
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val view = LocalView.current
    val latestOnPositionChange by rememberUpdatedState(onObjectPositionChange)

    val telemetry = state.telemetry
    val roomSnapshot = telemetry.roomSnapshot
    val mutedSpeakers = state.params.mixer.muted
    val soloSpeaker = state.params.mixer.solo
    val muteBedActive = state.muteBedChannels || telemetry.muteBedActive

    val isInteractiveDragEnabled = !state.isFileSourceActive &&
        state.activePattern == TestSourcePattern.MOVING_OBJECT &&
        state.movingObjectTrajectory == ObjectTrajectory.MANUAL_DRAG
    val dragSurfaceActive = isInteractiveDragEnabled || state.roomViewMode == RoomViewMode.MANUAL_DRAG

    // Bed elements stay visible until Mute Bed is on; objects always are. Bed draws first.
    val activeAtmosObjects = remember(roomSnapshot.atmosObjects, muteBedActive) {
        roomSnapshot.atmosObjects.visibleAtmosElements(muteBedActive).sortedBy { it.kind != AtmosElementKind.BED }
    }
    val atmosCounts = remember(roomSnapshot.atmosObjects) { roomSnapshot.atmosObjects.atmosElementCounts() }
    val isRealAtmosActive = roomSnapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        activeAtmosObjects.isNotEmpty() &&
        !dragSurfaceActive

    val activeBandObjects = remember(roomSnapshot.objects) {
        roomSnapshot.objects.filter { it.active }
    }
    val useMultiBandMode = !isRealAtmosActive && (
        state.roomViewMode == RoomViewMode.MULTI_OBJECT ||
            state.roomViewMode == RoomViewMode.SURROUND_FOCUS
        )

    val singleDisplayedObject: SpatialPoint? = if (isRealAtmosActive) {
        null
    } else {
        when (state.roomViewMode) {
            RoomViewMode.MANUAL_DRAG ->
                state.manualObjectPoint.takeIf { it.active } ?: telemetry.trackedObject.takeIf { it.active }
            RoomViewMode.SINGLE_CENTROID ->
                telemetry.trackedObject.takeIf { it.active }
            RoomViewMode.MULTI_OBJECT,
            RoomViewMode.SURROUND_FOCUS,
            -> when {
                dragSurfaceActive ->
                    state.manualObjectPoint.takeIf { it.active } ?: telemetry.trackedObject.takeIf { it.active }
                activeBandObjects.isEmpty() && telemetry.trackedObject.active -> telemetry.trackedObject
                else -> null
            }
        }
    }

    val bandTrails = remember {
        AcousticBand.entries.associateWith {
            TrailBuffer(
                maxCapacity = MAX_TRAIL_POINTS,
                maxAgeMs = TRAIL_MAX_AGE_MS,
                minStepDistance = 0.015f,
                minRenderPathLength = 0.08f,
            )
        }
    }
    val atmosTrails = remember { HashMap<Int, TrailBuffer>() }
    val singleTrail = remember {
        TrailBuffer(
            maxCapacity = MAX_TRAIL_POINTS,
            maxAgeMs = TRAIL_MAX_AGE_MS,
            minStepDistance = 0.015f,
            minRenderPathLength = 0.08f,
        )
    }
    var trailNowMs by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var trailRevision by remember { mutableIntStateOf(0) }

    LaunchedEffect(state.roomViewMode, dragSurfaceActive, isRealAtmosActive) {
        singleTrail.clear()
        if (!useMultiBandMode) {
            bandTrails.values.forEach { it.clear() }
        }
        if (!isRealAtmosActive) {
            atmosTrails.clear()
        }
        trailRevision++
    }

    LaunchedEffect(isRealAtmosActive, activeAtmosObjects) {
        if (!isRealAtmosActive) {
            atmosTrails.clear()
            trailRevision++
            return@LaunchedEffect
        }
        val now = SystemClock.uptimeMillis()
        trailNowMs = now
        // Only moving objects leave trails; bed and static elements hold their position.
        val movingObjects = activeAtmosObjects.filter { it.glyph() == AtmosGlyph.OBJECT }
        val activeIds = movingObjects.mapTo(HashSet()) { it.objectId }
        val staleIds = atmosTrails.keys.filter { it !in activeIds }
        staleIds.forEach { atmosTrails.remove(it) }
        movingObjects.forEach { obj ->
            val (nx, ny) = clampToUnitCircle((obj.x - 0.5f) * 2f, (0.5f - obj.y) * 2f)
            val buf = atmosTrails.getOrPut(obj.objectId) {
                TrailBuffer(
                    maxCapacity = MAX_TRAIL_POINTS,
                    maxAgeMs = TRAIL_MAX_AGE_MS,
                    minStepDistance = 0.015f,
                    minRenderPathLength = 0.08f,
                )
            }
            buf.append(
                x = nx,
                y = ny,
                z = 0f,
                timestampMs = now,
                maxJumpDistance = MAX_TRAIL_JUMP_NORM,
            )
        }
        trailRevision++
    }

    LaunchedEffect(roomSnapshot.objects, state.roomViewMode, useMultiBandMode) {
        if (!useMultiBandMode) {
            bandTrails.values.forEach { it.clear() }
            trailRevision++
            return@LaunchedEffect
        }
        val now = SystemClock.uptimeMillis()
        trailNowMs = now
        AcousticBand.entries.forEach { band ->
            val obj = activeBandObjects.firstOrNull { it.band == band }
            val trailBuf = bandTrails.getValue(band)
            if (obj == null) {
                trailBuf.clear()
            } else {
                val (nx, ny) = clampToUnitCircle(obj.x, obj.y)
                trailBuf.append(
                    x = nx,
                    y = ny,
                    z = 0f,
                    timestampMs = now,
                    maxJumpDistance = MAX_TRAIL_JUMP_NORM,
                )
            }
        }
        trailRevision++
    }

    LaunchedEffect(
        singleDisplayedObject?.x,
        singleDisplayedObject?.y,
        singleDisplayedObject?.active,
        state.roomViewMode,
    ) {
        val now = SystemClock.uptimeMillis()
        trailNowMs = now
        if (singleDisplayedObject == null || !singleDisplayedObject.active) {
            singleTrail.clear()
        } else {
            val (nx, ny) = clampToUnitCircle(singleDisplayedObject.x, singleDisplayedObject.y)
            singleTrail.append(
                x = nx,
                y = ny,
                z = 0f,
                timestampMs = now,
                maxJumpDistance = MAX_TRAIL_JUMP_NORM,
            )
        }
        trailRevision++
    }

    LaunchedEffect(trailRevision) {
        val hasPoints = singleTrail.size > 0 ||
            bandTrails.values.any { it.size > 0 } ||
            atmosTrails.values.any { it.size > 0 }
        if (!hasPoints) return@LaunchedEffect
        while (true) {
            withFrameNanos {
                val now = SystemClock.uptimeMillis()
                trailNowMs = now
                singleTrail.prune(now)
                bandTrails.values.forEach { it.prune(now) }
                atmosTrails.values.forEach { it.prune(now) }
            }
            val stillHasPoints = singleTrail.size > 0 ||
                bandTrails.values.any { it.size > 0 } ||
                atmosTrails.values.any { it.size > 0 }
            if (!stillHasPoints) break
        }
    }

    val hasActiveTransient = useMultiBandMode && activeBandObjects.any { it.band == AcousticBand.TRANSIENT }
    val transientPulsePhase = if (hasActiveTransient && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "binaural_transient_pulse")
        val phase by transition.animateFloat(
            initialValue = 0.85f,
            targetValue = 1.25f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 420),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "binaural_transient_scale",
        )
        phase
    } else {
        1f
    }

    fun isExplicitlyMuted(speaker: Speaker71): Boolean = speaker in mutedSpeakers
    fun isEffectivelyMuted(speaker: Speaker71): Boolean =
        muteBedActive || speaker in mutedSpeakers || (soloSpeaker != null && soloSpeaker != speaker)

    fun rmsDbFor(speaker: Speaker71): Float =
        if (muteBedActive) -96f else telemetry.channelRmsDb.getOrElse(speaker.channelIndex) { -96f }

    fun rmsLevelFor(speaker: Speaker71): Float {
        if (isEffectivelyMuted(speaker)) return 0f
        return ((rmsDbFor(speaker) + 60f) / 60f).coerceIn(0f, 1f)
    }

    fun isFiring(speaker: Speaker71): Boolean {
        if (muteBedActive) return false
        val inMask = (telemetry.activeSpeakerMask and speaker.maskBit) != 0
        val hasEnergy = rmsDbFor(speaker) > -52f
        val isPing = telemetry.pingedSpeaker == speaker
        return (inMask || hasEnergy || isPing) && !isEffectivelyMuted(speaker)
    }

    val frontAxisLabel = stringResource(R.string.binaural_room_front)
    val rearAxisLabel = stringResource(R.string.binaural_room_rear)
    val axisLabelStyle = MaterialTheme.typography.labelSmall.copy(
        fontSize = 10.sp,
        lineHeight = 12.sp,
        fontWeight = FontWeight.Medium,
    )

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        SurfaceSection(
            modifier = modifier,
            contentPadding = PaddingValues(16.dp),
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
                        text = stringResource(R.string.binaural_room_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.toneHighlight,
                    border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.ledSuccess.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Button) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onOpen3DRoom()
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ViewInAr,
                            contentDescription = null,
                            tint = colors.ledSuccess,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = stringResource(R.string.binaural_open_3d_room),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkPeak,
                            maxLines = 1,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HairlineDivider()
            Spacer(modifier = Modifier.height(12.dp))

            val objectCd = stringResource(R.string.binaural_room_object_cd)
            val hasAnyObjectRendered = isRealAtmosActive ||
                singleDisplayedObject != null ||
                (useMultiBandMode && activeBandObjects.isNotEmpty())

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (hasAnyObjectRendered) {
                            Modifier.semantics { contentDescription = objectCd }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                val flActive = isFiring(Speaker71.FL)
                val fcActive = isFiring(Speaker71.FC)
                val frActive = isFiring(Speaker71.FR)
                val slActive = isFiring(Speaker71.SL)
                val srActive = isFiring(Speaker71.SR)
                val blActive = isFiring(Speaker71.BL)
                val lfeActive = isFiring(Speaker71.LFE)
                val brActive = isFiring(Speaker71.BR)

                val lfeLevel = if (isEffectivelyMuted(Speaker71.LFE)) {
                    0f
                } else {
                    roomSnapshot.lfePulseLevel.coerceIn(0f, 1f)
                }

                val topPaddingPx = with(density) { 42.dp.toPx() }
                val bottomPaddingPx = with(density) { 42.dp.toPx() }

                val dragModifier = if (dragSurfaceActive) {
                    Modifier
                        .pointerInput(dragSurfaceActive) {
                            detectTapGestures { offset ->
                                val (nx, ny) = mapOffsetToNormalized(
                                    offset = offset,
                                    width = size.width.toFloat(),
                                    height = size.height.toFloat(),
                                    topPx = topPaddingPx,
                                    bottomPx = size.height.toFloat() - bottomPaddingPx,
                                )
                                latestOnPositionChange(nx, ny)
                            }
                        }
                        .pointerInput(dragSurfaceActive) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    val (nx, ny) = mapOffsetToNormalized(
                                        offset = offset,
                                        width = size.width.toFloat(),
                                        height = size.height.toFloat(),
                                        topPx = topPaddingPx,
                                        bottomPx = size.height.toFloat() - bottomPaddingPx,
                                    )
                                    latestOnPositionChange(nx, ny)
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    val (nx, ny) = mapOffsetToNormalized(
                                        offset = change.position,
                                        width = size.width.toFloat(),
                                        height = size.height.toFloat(),
                                        topPx = topPaddingPx,
                                        bottomPx = size.height.toFloat() - bottomPaddingPx,
                                    )
                                    latestOnPositionChange(nx, ny)
                                },
                            )
                        }
                } else {
                    Modifier
                }

                // Background concentric rings, crosshairs, radial lines, LFE pulse, and single RMS arc
                Canvas(
                    modifier = Modifier
                        .matchParentSize()
                        .padding(vertical = 4.dp)
                        .then(dragModifier),
                ) {
                    val cx = size.width / 2f
                    val cy = size.height * 0.50f
                    val leftX = size.width * 0.165f
                    val rightX = size.width * 0.835f
                    val topY = 42.dp.toPx()
                    val bottomY = size.height - 42.dp.toPx()
                    val roomRadius = computeRoomRadius(cx, cy, leftX, topY, bottomY)
                    val dashActive = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    val dashIdle = PathEffect.dashPathEffect(floatArrayOf(6f, 8f), 0f)
                    val dashCrosshair = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f)

                    if (lfeLevel > 0.04f) {
                        val pulseRadiusOffset = if (reducedMotion) {
                            3.dp.toPx()
                        } else {
                            (3f + 5.5f * lfeLevel).dp.toPx()
                        }
                        drawCircle(
                            color = colors.ledWarning.copy(alpha = 0.09f + 0.34f * lfeLevel),
                            radius = roomRadius + pulseRadiusOffset,
                            center = Offset(cx, cy),
                            style = Stroke(width = (1.5f + 2.5f * lfeLevel).dp.toPx()),
                        )
                    }

                    drawCircle(
                        color = colors.border.copy(alpha = 0.72f),
                        radius = roomRadius * 0.33f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = colors.border.copy(alpha = 0.50f),
                        radius = roomRadius * 0.66f,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = if (dragSurfaceActive) {
                            colors.ledWarning.copy(alpha = 0.55f)
                        } else {
                            colors.border.copy(alpha = 0.45f)
                        },
                        radius = roomRadius,
                        center = Offset(cx, cy),
                        style = Stroke(
                            width = if (dragSurfaceActive) 1.5.dp.toPx() else 1.dp.toPx(),
                            pathEffect = dashIdle,
                        ),
                    )

                    drawLine(
                        color = colors.border.copy(alpha = 0.48f),
                        start = Offset(cx - roomRadius, cy),
                        end = Offset(cx + roomRadius, cy),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashCrosshair,
                    )
                    drawLine(
                        color = colors.border.copy(alpha = 0.48f),
                        start = Offset(cx, cy - roomRadius),
                        end = Offset(cx, cy + roomRadius),
                        strokeWidth = 1.dp.toPx(),
                        pathEffect = dashCrosshair,
                    )

                    val noseTipY = cy - 29.dp.toPx()
                    val nosePath = Path().apply {
                        moveTo(cx, noseTipY - 5.dp.toPx())
                        lineTo(cx + 4.dp.toPx(), noseTipY + 1.dp.toPx())
                        lineTo(cx - 4.dp.toPx(), noseTipY + 1.dp.toPx())
                        close()
                    }
                    drawPath(
                        path = nosePath,
                        color = colors.inkPrimary.copy(alpha = 0.65f),
                    )

                    drawAxisLabel(
                        textMeasurer = textMeasurer,
                        label = frontAxisLabel,
                        center = Offset(cx, 5.dp.toPx()),
                        style = axisLabelStyle,
                        textColor = colors.inkMuted.copy(alpha = 0.72f),
                    )
                    drawAxisLabel(
                        textMeasurer = textMeasurer,
                        label = rearAxisLabel,
                        center = Offset(cx, size.height - 5.dp.toPx()),
                        style = axisLabelStyle,
                        textColor = colors.inkMuted.copy(alpha = 0.72f),
                    )

                    val radials = listOf(
                        SpeakerRadial(Speaker71.FL, Offset(leftX, topY), flActive),
                        SpeakerRadial(Speaker71.FC, Offset(cx, topY), fcActive),
                        SpeakerRadial(Speaker71.FR, Offset(rightX, topY), frActive),
                        SpeakerRadial(Speaker71.SL, Offset(leftX, cy), slActive),
                        SpeakerRadial(Speaker71.SR, Offset(rightX, cy), srActive),
                        SpeakerRadial(Speaker71.BL, Offset(leftX, bottomY), blActive),
                        SpeakerRadial(Speaker71.LFE, Offset(cx, bottomY), lfeActive),
                        SpeakerRadial(Speaker71.BR, Offset(rightX, bottomY), brActive),
                    )

                    radials.forEach { item ->
                        val muted = isEffectivelyMuted(item.speaker)
                        val level = rmsLevelFor(item.speaker)
                        val db = rmsDbFor(item.speaker)
                        val lineColor = when {
                            item.active -> colors.ledSuccess.copy(alpha = (0.55f + 0.45f * level).coerceAtMost(1f))
                            muted -> colors.border.copy(alpha = 0.25f)
                            else -> colors.border.copy(alpha = 0.85f)
                        }
                        drawLine(
                            color = lineColor,
                            start = item.position,
                            end = Offset(cx, cy),
                            strokeWidth = if (item.active) (1.25f + 1.25f * level).dp.toPx() else 1.dp.toPx(),
                            pathEffect = if (item.active) dashActive else dashIdle,
                        )
                        if (!muted && level > 0.05f) {
                            val ringColor = if (db > -6f) colors.ledWarning else colors.ledSuccess
                            val ringRadius = 31.dp.toPx()
                            drawArc(
                                color = ringColor.copy(alpha = (0.45f + 0.50f * level).coerceAtMost(1f)),
                                startAngle = -90f,
                                sweepAngle = 360f * level,
                                useCenter = false,
                                topLeft = Offset(item.position.x - ringRadius, item.position.y - ringRadius),
                                size = Size(ringRadius * 2f, ringRadius * 2f),
                                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                            )
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 18.dp, bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Speaker71Node(
                            speaker = Speaker71.FL,
                            isFiring = flActive,
                            isSolo = soloSpeaker == Speaker71.FL,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.FL),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.FL),
                            isPinged = telemetry.pingedSpeaker == Speaker71.FL,
                            rmsLevel = rmsLevelFor(Speaker71.FL),
                            onTap = { onSpeakerTap(Speaker71.FL) },
                            onLongPress = { onSpeakerLongPress(Speaker71.FL) },
                            modifier = Modifier.weight(1f),
                        )
                        Speaker71Node(
                            speaker = Speaker71.FC,
                            isFiring = fcActive,
                            isSolo = soloSpeaker == Speaker71.FC,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.FC),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.FC),
                            isPinged = telemetry.pingedSpeaker == Speaker71.FC,
                            rmsLevel = rmsLevelFor(Speaker71.FC),
                            onTap = { onSpeakerTap(Speaker71.FC) },
                            onLongPress = { onSpeakerLongPress(Speaker71.FC) },
                            modifier = Modifier.weight(1f),
                        )
                        Speaker71Node(
                            speaker = Speaker71.FR,
                            isFiring = frActive,
                            isSolo = soloSpeaker == Speaker71.FR,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.FR),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.FR),
                            isPinged = telemetry.pingedSpeaker == Speaker71.FR,
                            rmsLevel = rmsLevelFor(Speaker71.FR),
                            onTap = { onSpeakerTap(Speaker71.FR) },
                            onLongPress = { onSpeakerLongPress(Speaker71.FR) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Speaker71Node(
                            speaker = Speaker71.SL,
                            isFiring = slActive,
                            isSolo = soloSpeaker == Speaker71.SL,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.SL),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.SL),
                            isPinged = telemetry.pingedSpeaker == Speaker71.SL,
                            rmsLevel = rmsLevelFor(Speaker71.SL),
                            onTap = { onSpeakerTap(Speaker71.SL) },
                            onLongPress = { onSpeakerLongPress(Speaker71.SL) },
                            modifier = Modifier.weight(1f),
                        )
                        Box(
                            modifier = Modifier.weight(1f),
                            contentAlignment = Alignment.Center,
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
                                        contentDescription = stringResource(R.string.binaural_room_listener),
                                        tint = colors.inkPrimary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        }
                        Speaker71Node(
                            speaker = Speaker71.SR,
                            isFiring = srActive,
                            isSolo = soloSpeaker == Speaker71.SR,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.SR),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.SR),
                            isPinged = telemetry.pingedSpeaker == Speaker71.SR,
                            rmsLevel = rmsLevelFor(Speaker71.SR),
                            onTap = { onSpeakerTap(Speaker71.SR) },
                            onLongPress = { onSpeakerLongPress(Speaker71.SR) },
                            modifier = Modifier.weight(1f),
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Speaker71Node(
                            speaker = Speaker71.BL,
                            isFiring = blActive,
                            isSolo = soloSpeaker == Speaker71.BL,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.BL),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.BL),
                            isPinged = telemetry.pingedSpeaker == Speaker71.BL,
                            rmsLevel = rmsLevelFor(Speaker71.BL),
                            onTap = { onSpeakerTap(Speaker71.BL) },
                            onLongPress = { onSpeakerLongPress(Speaker71.BL) },
                            modifier = Modifier.weight(1f),
                        )
                        Speaker71Node(
                            speaker = Speaker71.LFE,
                            isFiring = lfeActive,
                            isSolo = soloSpeaker == Speaker71.LFE,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.LFE),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.LFE),
                            isPinged = telemetry.pingedSpeaker == Speaker71.LFE,
                            rmsLevel = rmsLevelFor(Speaker71.LFE),
                            onTap = { onSpeakerTap(Speaker71.LFE) },
                            onLongPress = { onSpeakerLongPress(Speaker71.LFE) },
                            modifier = Modifier.weight(1f),
                        )
                        Speaker71Node(
                            speaker = Speaker71.BR,
                            isFiring = brActive,
                            isSolo = soloSpeaker == Speaker71.BR,
                            isExplicitlyMuted = isExplicitlyMuted(Speaker71.BR),
                            isEffectivelyMuted = isEffectivelyMuted(Speaker71.BR),
                            isPinged = telemetry.pingedSpeaker == Speaker71.BR,
                            rmsLevel = rmsLevelFor(Speaker71.BR),
                            onTap = { onSpeakerTap(Speaker71.BR) },
                            onLongPress = { onSpeakerLongPress(Speaker71.BR) },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }

                // Moving objects & glowing tapered comet tails overlay
                if (hasAnyObjectRendered) {
                    Canvas(
                        modifier = Modifier
                            .matchParentSize()
                            .padding(vertical = 4.dp),
                    ) {
                        val cx = size.width / 2f
                        val cy = size.height * 0.50f
                        val leftX = size.width * 0.165f
                        val topY = 42.dp.toPx()
                        val bottomY = size.height - 42.dp.toPx()
                        val roomRadius = computeRoomRadius(cx, cy, leftX, topY, bottomY)
                        val trailMaxCount = if (reducedMotion) REDUCED_MOTION_TRAIL_POINTS else MAX_TRAIL_POINTS
                        val nowMs = trailNowMs

                        if (isRealAtmosActive) {
                            activeAtmosObjects.forEach { obj ->
                                val glyph = obj.glyph()
                                val trailPts = if (glyph == AtmosGlyph.OBJECT) {
                                    atmosTrails[obj.objectId]?.activeVec3Trail(
                                        nowMs = nowMs,
                                        maxCount = trailMaxCount,
                                    ).orEmpty()
                                } else {
                                    emptyList()
                                }
                                val objColor = atmosElementColor(obj.kind, colors)
                                val gainNorm = ((obj.gainDb.coerceIn(-60f, 0f) + 60f) / 60f).coerceIn(0f, 1f)
                                val alpha = (0.45f + 0.55f * gainNorm).coerceIn(0.45f, 1f)

                                if (trailPts.size >= 2) {
                                    drawTrail(
                                        trail = trailPts,
                                        cx = cx,
                                        cy = cy,
                                        roomRadius = roomRadius,
                                        color = objColor.copy(alpha = alpha),
                                        headWidthPx = 4.5.dp.toPx(),
                                    )
                                }

                                val (nx, ny) = clampToUnitCircle((obj.x - 0.5f) * 2f, (0.5f - obj.y) * 2f)
                                val center = Offset(cx + nx * roomRadius, cy - ny * roomRadius)
                                val r = (5f + 3f * obj.size.coerceIn(0f, 1f)).dp.toPx()
                                val ringStroke = Stroke(width = 1.4.dp.toPx())
                                when (glyph) {
                                    AtmosGlyph.OBJECT -> {
                                        drawCircle(
                                            color = objColor.copy(alpha = 0.22f * alpha),
                                            radius = r * 2.1f,
                                            center = center,
                                        )
                                        drawCircle(color = objColor.copy(alpha = alpha), radius = r, center = center)
                                        drawCircle(
                                            color = colors.inkPeak.copy(alpha = 0.85f * alpha),
                                            radius = r * 0.38f,
                                            center = center,
                                        )
                                    }
                                    AtmosGlyph.STATIC_OBJECT -> {
                                        drawCircle(color = objColor.copy(alpha = alpha), radius = r * 0.72f, center = center)
                                        drawCircle(
                                            color = objColor.copy(alpha = alpha),
                                            radius = r * 1.3f,
                                            center = center,
                                            style = ringStroke,
                                        )
                                    }
                                    AtmosGlyph.IDLE_OBJECT -> drawCircle(
                                        color = objColor.copy(alpha = 0.6f * alpha),
                                        radius = r,
                                        center = center,
                                        style = ringStroke,
                                    )
                                    AtmosGlyph.BED -> {
                                        drawCircle(color = objColor.copy(alpha = 0.12f), radius = r * 0.9f, center = center)
                                        drawCircle(
                                            color = objColor.copy(alpha = 0.55f),
                                            radius = r * 0.9f,
                                            center = center,
                                            style = ringStroke,
                                        )
                                    }
                                }
                            }
                        } else if (useMultiBandMode && activeBandObjects.isNotEmpty() && !dragSurfaceActive) {
                            val orderedObjects = activeBandObjects.sortedBy { bandDrawOrder(it.band) }
                            orderedObjects.forEach { obj ->
                                val trailPts = bandTrails[obj.band]?.activeVec3Trail(
                                    nowMs = nowMs,
                                    maxCount = trailMaxCount,
                                ).orEmpty()
                                val surroundBoost = state.roomViewMode == RoomViewMode.SURROUND_FOCUS
                                val isSideOrRear = isSurroundOrRearObject(obj)
                                val focusAlpha = if (surroundBoost && !isSideOrRear) 0.42f else 1f
                                val focusScale = when {
                                    surroundBoost && isSideOrRear -> 1.22f
                                    surroundBoost -> 0.84f
                                    else -> 1f
                                }
                                val bandColor = bandColorFor(obj.band, colors)

                                if (trailPts.size >= 2) {
                                    drawTrail(
                                        trail = trailPts,
                                        cx = cx,
                                        cy = cy,
                                        roomRadius = roomRadius,
                                        color = bandColor.copy(alpha = focusAlpha),
                                        headWidthPx = (4.0f * focusScale).dp.toPx(),
                                    )
                                }

                                val (clampedX, clampedY) = clampToUnitCircle(obj.x, obj.y)
                                val center = Offset(
                                    x = cx + clampedX * roomRadius,
                                    y = cy - clampedY * roomRadius,
                                )
                                drawAcousticBandMarker(
                                    obj = obj,
                                    center = center,
                                    colors = colors,
                                    focusScale = focusScale,
                                    focusAlpha = focusAlpha,
                                    transientPulsePhase = transientPulsePhase,
                                )
                            }
                        } else if (singleDisplayedObject != null) {
                            val dotColor = if (dragSurfaceActive) colors.ledWarning else colors.ledSuccess
                            val singlePts = singleTrail.activeVec3Trail(
                                nowMs = nowMs,
                                maxCount = trailMaxCount,
                            )
                            if (singlePts.size >= 2) {
                                drawTrail(
                                    trail = singlePts,
                                    cx = cx,
                                    cy = cy,
                                    roomRadius = roomRadius,
                                    color = dotColor,
                                    headWidthPx = 4.5.dp.toPx(),
                                )
                            }
                            val (clampedX, clampedY) = clampToUnitCircle(
                                singleDisplayedObject.x,
                                singleDisplayedObject.y,
                            )
                            val objOffset = Offset(
                                x = cx + clampedX * roomRadius,
                                y = cy - clampedY * roomRadius,
                            )
                            drawCircle(
                                color = dotColor.copy(alpha = 0.20f),
                                radius = 12.dp.toPx(),
                                center = objOffset,
                            )
                            drawCircle(
                                color = dotColor.copy(alpha = 0.65f),
                                radius = 11.dp.toPx(),
                                center = objOffset,
                                style = Stroke(width = 1.5.dp.toPx()),
                            )
                            drawCircle(
                                color = dotColor,
                                radius = 5.dp.toPx(),
                                center = objOffset,
                            )
                            drawCircle(
                                color = colors.inkPeak,
                                radius = 2.dp.toPx(),
                                center = objOffset,
                            )
                        }
                    }
                }
            }

            // Subtle status pills below (plus Reset M/S only when muted/soloed)
            val hasSoloOrMute = mutedSpeakers.isNotEmpty() || soloSpeaker != null
            val decoderLabel = state.activeDecoderLabel
            val showPrimaryStatusPill = isRealAtmosActive || state.isAtmosStream || isInteractiveDragEnabled || hasSoloOrMute
            val showStatusRow = showPrimaryStatusPill || decoderLabel != null
            if (showStatusRow) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FlowRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (showPrimaryStatusPill) {
                            val atmosElementCount = roomSnapshot.atmosObjects.size.takeIf { it > 0 }
                                ?: roomSnapshot.atmosTotalObjectCount
                            val isAtmosPill = isRealAtmosActive || (state.isAtmosStream && atmosElementCount > 0)
                            val isMovingObj = !isAtmosPill && isInteractiveDragEnabled

                            val pillDotColor = when {
                                isAtmosPill -> colors.ledSuccess
                                isMovingObj -> colors.ledWarning
                                else -> colors.inkMuted
                            }
                            val pillBorderColor = when {
                                isAtmosPill -> colors.ledSuccess.copy(alpha = 0.65f)
                                isMovingObj -> colors.ledWarning.copy(alpha = 0.55f)
                                else -> colors.border
                            }
                            val pillLabel = when {
                                isAtmosPill -> stringResource(
                                    R.string.binaural_status_atmos_oamd,
                                    atmosCounts.objects + atmosCounts.staticObjects,
                                    atmosCounts.bed,
                                )
                                isMovingObj -> stringResource(R.string.binaural_status_moving_object)
                                else -> stringResource(R.string.binaural_status_spatial_est)
                            }
                            val atmosCd = stringResource(R.string.binaural_status_atmos_cd)

                            Surface(
                                shape = SoundShareCorners.pill,
                                color = if (isAtmosPill) colors.toneHighlight else colors.bgRecessed,
                                border = BorderStroke(SoundShareThemeTokens.spacing.hairline, pillBorderColor),
                                modifier = if (isAtmosPill) {
                                    Modifier
                                        .clip(SoundShareCorners.pill)
                                        .semantics { contentDescription = atmosCd }
                                        .clickable(role = Role.Button) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                            onOpenSettings()
                                        }
                                } else {
                                    Modifier
                                },
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(pillDotColor),
                                    )
                                    Text(
                                        text = pillLabel,
                                        style = MaterialTheme.typography.labelMedium.copy(
                                            fontWeight = if (isAtmosPill) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                        color = if (isAtmosPill) colors.inkPeak else colors.inkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }

                        if (decoderLabel != null) {
                            val decoderCd = stringResource(R.string.binaural_status_decoder_cd, decoderLabel)
                            Surface(
                                shape = SoundShareCorners.pill,
                                color = colors.bgRecessed,
                                border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                                modifier = Modifier
                                    .clip(SoundShareCorners.pill)
                                    .semantics { contentDescription = decoderCd }
                                    .clickable(role = Role.Button) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                        onOpenSettings()
                                    },
                            ) {
                                Text(
                                    text = stringResource(R.string.binaural_status_decoder_fmt, decoderLabel),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                )
                            }
                        }
                    }

                    if (hasSoloOrMute) {
                        Surface(
                            shape = SoundShareCorners.pill,
                            color = colors.bgRecessed,
                            border = BorderStroke(
                                SoundShareThemeTokens.spacing.hairline,
                                colors.ledWarning.copy(alpha = 0.6f),
                            ),
                            modifier = Modifier
                                .heightIn(min = 30.dp)
                                .clip(SoundShareCorners.pill)
                                .clickable(role = Role.Button, onClick = onResetSoloMute),
                        ) {
                            Box(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.binaural_reset_solo_mute),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.ledWarning,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawAxisLabel(
    textMeasurer: TextMeasurer,
    label: String,
    center: Offset,
    style: TextStyle,
    textColor: Color,
) {
    val result = textMeasurer.measure(text = label, style = style)
    val w = result.size.width.toFloat()
    val h = result.size.height.toFloat()
    val topLeft = Offset(
        x = (center.x - w / 2f).coerceIn(2f, (size.width - w - 2f).coerceAtLeast(2f)),
        y = (center.y - h / 2f).coerceIn(0f, (size.height - h).coerceAtLeast(0f)),
    )
    drawText(
        textLayoutResult = result,
        color = textColor,
        topLeft = topLeft,
    )
}

private fun DrawScope.drawTrail(
    trail: List<Vec3>,
    cx: Float,
    cy: Float,
    roomRadius: Float,
    color: Color,
    headWidthPx: Float,
) {
    if (trail.size < 2) return
    val segCount = (trail.size - 1).coerceAtLeast(1)
    val tipWidthPx = 0.5.dp.toPx()
    val baseAlpha = color.alpha.coerceIn(0f, 1f)
    for (i in 0 until segCount) {
        val prev = trail[i]
        val curr = trail[i + 1]
        val t = (i + 1).toFloat() / segCount.toFloat()
        val quadFade = t * t
        val widthPx = lerpFloat(tipWidthPx, headWidthPx, t)
        val p0 = Offset(
            x = cx + prev.x.coerceIn(-1f, 1f) * roomRadius,
            y = cy - prev.y.coerceIn(-1f, 1f) * roomRadius,
        )
        val p1 = Offset(
            x = cx + curr.x.coerceIn(-1f, 1f) * roomRadius,
            y = cy - curr.y.coerceIn(-1f, 1f) * roomRadius,
        )
        val glowAlpha = 0.12f * quadFade * baseAlpha
        if (glowAlpha > 0.004f) {
            drawLine(
                color = color.copy(alpha = glowAlpha),
                start = p0,
                end = p1,
                strokeWidth = widthPx * 1.9f,
                cap = StrokeCap.Round,
            )
        }
        val coreAlpha = (0.48f * quadFade * baseAlpha).coerceIn(0f, 0.48f)
        if (coreAlpha > 0.006f) {
            drawLine(
                color = color.copy(alpha = coreAlpha),
                start = p0,
                end = p1,
                strokeWidth = widthPx,
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun DrawScope.drawAcousticBandMarker(
    obj: AcousticObjectEstimate,
    center: Offset,
    colors: SoundShareColors,
    focusScale: Float,
    focusAlpha: Float,
    transientPulsePhase: Float,
) {
    val confidenceNorm = obj.confidence.coerceIn(0f, 1f)
    val spreadNorm = ((1f - confidenceNorm) * 0.45f + 0.15f).coerceIn(0f, 1f)
    val energyNorm = ((obj.energyDb + 54f) / 48f).coerceIn(0f, 1f)
    val haloRadius = ((7.5f + 16f * spreadNorm) * focusScale).dp.toPx()

    when (obj.band) {
        AcousticBand.LOW_MID -> {
            val baseColor = colors.inkSecondary
            val softRadius = haloRadius * 1.45f
            drawCircle(
                color = baseColor.copy(alpha = (0.14f + 0.14f * energyNorm) * focusAlpha),
                radius = softRadius,
                center = center,
            )
            drawCircle(
                color = baseColor.copy(alpha = 0.48f * focusAlpha),
                radius = (7.5f * focusScale).dp.toPx(),
                center = center,
                style = Stroke(width = 1.25.dp.toPx()),
            )
            drawCircle(
                color = baseColor.copy(alpha = 0.78f * focusAlpha),
                radius = (3f * focusScale).dp.toPx(),
                center = center,
            )
        }
        AcousticBand.VOCAL_MID -> {
            val baseColor = colors.inkPeak
            drawCircle(
                color = baseColor.copy(alpha = (0.12f + 0.12f * energyNorm) * focusAlpha),
                radius = haloRadius,
                center = center,
            )
            val coreR = (5.5f * focusScale).dp.toPx()
            drawCircle(
                color = baseColor.copy(alpha = focusAlpha),
                radius = coreR,
                center = center,
                style = Fill,
            )
            drawCircle(
                color = colors.bgCanvas.copy(alpha = 0.75f * focusAlpha),
                radius = coreR + 0.8.dp.toPx(),
                center = center,
                style = Stroke(width = 1.2.dp.toPx()),
            )
        }
        AcousticBand.PRESENCE -> {
            val baseColor = colors.inkPrimary
            drawCircle(
                color = baseColor.copy(alpha = (0.12f + 0.10f * energyNorm) * focusAlpha),
                radius = haloRadius,
                center = center,
            )
            val r = (6.2f * focusScale).dp.toPx()
            val diamond = Path().apply {
                moveTo(center.x, center.y - r)
                lineTo(center.x + r, center.y)
                lineTo(center.x, center.y + r)
                lineTo(center.x - r, center.y)
                close()
            }
            drawPath(
                path = diamond,
                color = baseColor.copy(alpha = focusAlpha),
                style = Fill,
            )
            drawPath(
                path = diamond,
                color = colors.inkPeak.copy(alpha = 0.65f * focusAlpha),
                style = Stroke(width = 1.dp.toPx()),
            )
        }
        AcousticBand.AIR_FX -> {
            val baseColor = colors.ledSuccess
            drawCircle(
                color = baseColor.copy(alpha = (0.12f + 0.10f * energyNorm) * focusAlpha),
                radius = haloRadius,
                center = center,
            )
            drawCircle(
                color = baseColor.copy(alpha = 0.90f * focusAlpha),
                radius = (7.5f * focusScale).dp.toPx(),
                center = center,
                style = Stroke(width = 1.6.dp.toPx()),
            )
            drawCircle(
                color = baseColor.copy(alpha = focusAlpha),
                radius = (3.8f * focusScale).dp.toPx(),
                center = center,
                style = Stroke(width = 1.4.dp.toPx()),
            )
        }
        AcousticBand.TRANSIENT -> {
            val baseColor = colors.ledWarning
            val burst = transientPulsePhase * (0.92f + 0.25f * energyNorm) * focusScale
            drawCircle(
                color = baseColor.copy(alpha = 0.18f * focusAlpha),
                radius = haloRadius * burst,
                center = center,
            )
            val arm = 8.dp.toPx() * burst
            val diag = arm * 0.62f
            val strokeW = 1.6.dp.toPx()
            drawLine(
                color = baseColor.copy(alpha = focusAlpha),
                start = Offset(center.x - arm, center.y),
                end = Offset(center.x + arm, center.y),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = baseColor.copy(alpha = focusAlpha),
                start = Offset(center.x, center.y - arm),
                end = Offset(center.x, center.y + arm),
                strokeWidth = strokeW,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = baseColor.copy(alpha = 0.72f * focusAlpha),
                start = Offset(center.x - diag, center.y - diag),
                end = Offset(center.x + diag, center.y + diag),
                strokeWidth = 1.1.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawLine(
                color = baseColor.copy(alpha = 0.72f * focusAlpha),
                start = Offset(center.x - diag, center.y + diag),
                end = Offset(center.x + diag, center.y - diag),
                strokeWidth = 1.1.dp.toPx(),
                cap = StrokeCap.Round,
            )
            drawCircle(
                color = colors.inkPeak.copy(alpha = focusAlpha),
                radius = (2.4f * focusScale).dp.toPx(),
                center = center,
            )
        }
    }
}

private fun bandColorFor(band: AcousticBand, colors: SoundShareColors): Color = when (band) {
    AcousticBand.VOCAL_MID -> colors.inkPeak
    AcousticBand.PRESENCE -> colors.inkPrimary
    AcousticBand.AIR_FX -> colors.ledSuccess
    AcousticBand.TRANSIENT -> colors.ledWarning
    AcousticBand.LOW_MID -> colors.inkSecondary
}

private fun bandDrawOrder(band: AcousticBand): Int = when (band) {
    AcousticBand.LOW_MID -> 0
    AcousticBand.PRESENCE -> 1
    AcousticBand.VOCAL_MID -> 2
    AcousticBand.AIR_FX -> 3
    AcousticBand.TRANSIENT -> 4
}

private fun isSurroundOrRearObject(obj: AcousticObjectEstimate): Boolean {
    val azimuthDeg = (atan2(obj.x.toDouble(), obj.y.toDouble()) * 180.0 / PI).toFloat()
    return abs(azimuthDeg) >= 55f || obj.y <= 0.15f
}

private fun clampToUnitCircle(x: Float, y: Float): Pair<Float, Float> {
    val mag = hypot(x, y)
    return if (mag > 1f) {
        (x / mag).coerceIn(-1f, 1f) to (y / mag).coerceIn(-1f, 1f)
    } else {
        x.coerceIn(-1f, 1f) to y.coerceIn(-1f, 1f)
    }
}

private data class SpeakerRadial(
    val speaker: Speaker71,
    val position: Offset,
    val active: Boolean,
)

private fun computeRoomRadius(
    cx: Float,
    cy: Float,
    leftX: Float,
    topY: Float,
    bottomY: Float,
): Float = minOf(cx - leftX, cy - topY, bottomY - cy).coerceAtLeast(1f)

private fun mapOffsetToNormalized(
    offset: Offset,
    width: Float,
    height: Float,
    topPx: Float,
    bottomPx: Float,
): Pair<Float, Float> {
    val cx = width / 2f
    val cy = height * 0.50f
    val leftX = width * 0.165f
    val roomRadius = computeRoomRadius(cx, cy, leftX, topPx, bottomPx)
    val rawX = (offset.x - cx) / roomRadius
    val rawY = -(offset.y - cy) / roomRadius
    return clampToUnitCircle(rawX, rawY)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Speaker71Node(
    speaker: Speaker71,
    isFiring: Boolean,
    isSolo: Boolean,
    isExplicitlyMuted: Boolean,
    isEffectivelyMuted: Boolean,
    isPinged: Boolean,
    rmsLevel: Float,
    onTap: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val view = LocalView.current
    val animMs = if (reducedMotion) 0 else SoundShareMotion.CHIRP_PULSE_MS

    val bgColor by animateColorAsState(
        targetValue = when {
            isPinged && !isEffectivelyMuted -> lerp(colors.toneHighlight, colors.ledSuccess, 0.22f)
            isFiring -> lerp(colors.toneRaised, colors.toneHighlight, (0.45f + 0.55f * rmsLevel).coerceIn(0f, 1f))
            isEffectivelyMuted -> colors.bgRecessed
            else -> colors.toneRaised
        },
        animationSpec = tween(durationMillis = animMs),
        label = "binaural_speaker_bg",
    )

    val borderWidth by animateDpAsState(
        targetValue = if (isPinged || isFiring || isSolo) 2.dp else 1.dp,
        animationSpec = tween(durationMillis = animMs),
        label = "binaural_speaker_border_w",
    )

    val borderColor = when {
        isExplicitlyMuted -> colors.ledError.copy(alpha = 0.55f)
        isSolo -> colors.ledWarning
        isFiring -> colors.ledSuccess
        isEffectivelyMuted -> colors.border.copy(alpha = 0.35f)
        else -> colors.border
    }

    val iconTint = when {
        isExplicitlyMuted -> colors.ledError
        isSolo -> colors.ledWarning
        isFiring -> colors.ledSuccess
        isEffectivelyMuted -> colors.inkMuted
        else -> colors.inkPrimary
    }

    val cd = stringResource(R.string.binaural_room_speaker_cd, speaker.label)

    Box(
        modifier = modifier.graphicsLayer {
            alpha = if (isEffectivelyMuted && !isExplicitlyMuted) 0.55f else 1f
        },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = CircleShape,
            color = bgColor,
            border = BorderStroke(borderWidth, borderColor),
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .combinedClickable(
                    role = Role.Button,
                    onClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onTap()
                    },
                    onLongClick = {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        onLongPress()
                    },
                )
                .semantics { contentDescription = cd },
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (isFiring || isSolo) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (isSolo) colors.ledWarning else colors.ledSuccess),
                    )
                }
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = if (isExplicitlyMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.Rounded.Speaker,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = speaker.label,
                        fontFamily = FigtreeFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        color = if (isEffectivelyMuted) colors.inkMuted else colors.inkPeak,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

private const val MAX_TRAIL_POINTS = 10
private const val REDUCED_MOTION_TRAIL_POINTS = 4
private const val TRAIL_MAX_AGE_MS = 500L
private const val MAX_TRAIL_JUMP_NORM = 0.55f
