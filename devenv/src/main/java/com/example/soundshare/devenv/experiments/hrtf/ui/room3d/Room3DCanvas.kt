package com.example.soundshare.devenv.experiments.hrtf.ui.room3d

import android.os.SystemClock
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp as lerpFloat
import com.example.soundshare.devenv.experiments.hrtf.AcousticBand
import com.example.soundshare.devenv.experiments.hrtf.AcousticObjectEstimate
import com.example.soundshare.devenv.experiments.hrtf.AcousticRoomSnapshot
import com.example.soundshare.devenv.experiments.hrtf.AtmosObjectState
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrackingSource
import com.example.soundshare.devenv.experiments.hrtf.RoomViewMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.ui.theme.FigtreeFontFamily
import com.example.soundshare.ui.theme.SoundShareColors
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Interactive 3D perspective listening-room canvas rendered purely with Jetpack Compose [Canvas]
 * and [TextMeasurer]. Displays room wireframe & metric rulers, floor acoustic grid, front
 * stage screen, central two-seat listening couch, 8 perspective 7.1 speakers with live activity,
 * LFE floor sub-pulse, and depth-sorted 3D floating acoustic object spheres with height stems
 * and motion trails.
 */
@Composable
fun Room3DCanvas(
    dims: RoomDimensions,
    cameraPreset: RoomCameraPreset,
    cameraResetToken: Int,
    hudOptions: Room3DHudOptions,
    roomViewMode: RoomViewMode,
    channelRmsDb: FloatArray,
    mutedSpeakers: Set<Speaker71>,
    soloSpeaker: Speaker71?,
    activeSpeakerMask: Int,
    roomSnapshot: AcousticRoomSnapshot,
    trackedObject: SpatialPoint,
    manualObjectPoint: SpatialPoint,
    isPlaying: Boolean,
    isInteractiveDragEnabled: Boolean,
    dragObjectMode: Boolean,
    onManualObjectPositionChange: (Float, Float) -> Unit,
    onSpeakerTap: ((Speaker71) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val tabularStyle = SoundShareThemeTokens.tabular.statSm
    val textMeasurer = rememberTextMeasurer()
    val view = LocalView.current

    val latestDims by rememberUpdatedState(dims)
    val latestCameraPreset by rememberUpdatedState(cameraPreset)
    val latestIsInteractiveDrag by rememberUpdatedState(isInteractiveDragEnabled)
    val latestDragObjectMode by rememberUpdatedState(dragObjectMode)
    val latestOnManualChange by rememberUpdatedState(onManualObjectPositionChange)
    val latestOnSpeakerTap by rememberUpdatedState(onSpeakerTap)

    var targetCamera by remember {
        mutableStateOf(OrbitCamera.fromPreset(cameraPreset, dims))
    }
    var currentCamera by remember { mutableStateOf(targetCamera) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }

    // Update target camera when preset, reset token, or room dimensions change.
    LaunchedEffect(cameraPreset, cameraResetToken, dims) {
        val next = OrbitCamera.fromPreset(cameraPreset, dims)
        targetCamera = next
        if (reducedMotion) {
            currentCamera = next
        }
    }

    // Smoothly damp camera toward targetCamera without spinning when settled.
    LaunchedEffect(targetCamera, reducedMotion) {
        if (reducedMotion) {
            currentCamera = targetCamera
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (!camerasClose(currentCamera, targetCamera)) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = frameNanos
                val factor = (1f - exp(-CAMERA_DAMP_SPEED * dt)).coerceIn(0.08f, 0.45f)
                currentCamera = OrbitCamera.dampToward(currentCamera, targetCamera, factor)
            }
        }
        currentCamera = targetCamera
    }

    // Timestamped per-object motion trail buffers (14 samples max, 650 ms decay, anti-cobweb guards).
    val bandTrails = remember {
        AcousticBand.entries.associateWith { TrailBuffer() }
    }
    val singleTrail = remember { TrailBuffer() }
    val atmosTrails = remember { HashMap<Int, TrailBuffer>() }
    var trailNowMs by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var trailRevision by remember { mutableIntStateOf(0) }

    val activeAtmosObjects = remember(roomSnapshot.atmosObjects) {
        roomSnapshot.atmosObjects.filter { !it.isBed && it.active }
    }
    val isRealAtmosActive = roomSnapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        activeAtmosObjects.isNotEmpty() &&
        !isInteractiveDragEnabled &&
        roomViewMode != RoomViewMode.MANUAL_DRAG

    val activeBandObjects = remember(roomSnapshot.objects) {
        roomSnapshot.objects.filter { it.active }
    }

    val useSingleObjectMode = !isRealAtmosActive && (
        isInteractiveDragEnabled ||
            roomViewMode == RoomViewMode.MANUAL_DRAG ||
            roomViewMode == RoomViewMode.SINGLE_CENTROID
        )

    val resolvedObjects = remember(
        dims,
        roomViewMode,
        isInteractiveDragEnabled,
        activeBandObjects,
        trackedObject,
        manualObjectPoint,
    ) {
        resolveRenderObjects(
            dims = dims,
            roomViewMode = roomViewMode,
            isInteractiveDragEnabled = isInteractiveDragEnabled,
            activeBandObjects = activeBandObjects,
            trackedObject = trackedObject,
            manualObjectPoint = manualObjectPoint,
        )
    }

    val maxTrailJumpM = dims.widthM * MAX_TRAIL_JUMP_WIDTH_RATIO

    LaunchedEffect(
        isRealAtmosActive,
        activeAtmosObjects,
        dims,
        hudOptions.showTrails,
        roomSnapshot.trackingSource,
    ) {
        if (!isRealAtmosActive || !hudOptions.showTrails) {
            atmosTrails.clear()
            trailRevision++
            return@LaunchedEffect
        }
        val now = SystemClock.uptimeMillis()
        trailNowMs = now
        val activeIds = activeAtmosObjects.mapTo(HashSet()) { it.objectId }
        val staleIds = atmosTrails.keys.filter { it !in activeIds }
        staleIds.forEach { atmosTrails.remove(it) }
        activeAtmosObjects.forEach { obj ->
            val worldPos = Room3DMath.mapAtmosOamdToRoom3D(obj, dims)
            val buffer = atmosTrails.getOrPut(obj.objectId) { TrailBuffer() }
            buffer.append(
                x = worldPos.x,
                y = worldPos.y,
                z = worldPos.z,
                timestampMs = now,
                maxJumpDistance = maxTrailJumpM,
            )
        }
        trailRevision++
    }

    LaunchedEffect(resolvedObjects, dims, hudOptions.showTrails, useSingleObjectMode, isRealAtmosActive) {
        if (!hudOptions.showTrails || isRealAtmosActive) {
            bandTrails.values.forEach { it.clear() }
            singleTrail.clear()
            trailRevision++
            return@LaunchedEffect
        }
        val now = SystemClock.uptimeMillis()
        trailNowMs = now
        if (useSingleObjectMode) {
            bandTrails.values.forEach { it.clear() }
            val single = resolvedObjects.firstOrNull()
            if (single == null) {
                singleTrail.clear()
            } else {
                val p = single.point.position
                singleTrail.append(p.x, p.y, p.z, timestampMs = now, maxJumpDistance = maxTrailJumpM)
            }
        } else {
            singleTrail.clear()
            AcousticBand.entries.forEach { band ->
                val match = resolvedObjects.firstOrNull { !it.isManualOrCentroid && it.point.band == band }
                val buffer = bandTrails.getValue(band)
                if (match == null) {
                    buffer.clear()
                } else {
                    val p = match.point.position
                    buffer.append(p.x, p.y, p.z, timestampMs = now, maxJumpDistance = maxTrailJumpM)
                }
            }
        }
        trailRevision++
    }

    // Smoothly expire old trail points over 650 ms so comet tails dissolve naturally when objects stop.
    LaunchedEffect(hudOptions.showTrails, trailRevision) {
        if (!hudOptions.showTrails) return@LaunchedEffect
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

    // Subtle 15-30 Hz shimmer phase for front screen speckles and LFE pulse when playing.
    var ambientPhase by remember { mutableStateOf(0f) }
    LaunchedEffect(isPlaying, reducedMotion) {
        if (!isPlaying || reducedMotion) return@LaunchedEffect
        var lastNanos = 0L
        while (true) {
            withFrameNanos { frameNanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                lastNanos = frameNanos
                ambientPhase = (ambientPhase + dt * 2.2f) % TWO_PI
            }
        }
    }

    val speakerPositions = remember(dims) { Room3DMath.speaker3DPositions(dims) }
    val speakerSizes = remember(dims) { Room3DMath.speakerBoxSizes(dims) }
    val speakerYaws = remember {
        Speaker71.entries.associateWith { Room3DMath.speakerYawRad(it) }
    }
    val couchParts = remember { buildCouchParts() }

    val speakerScreenCenters = remember { mutableMapOf<Speaker71, Pair<Offset, Float>>() }
    val reusablePath = remember { Path() }

    val rulerTextStyle = remember(tabularStyle) {
        tabularStyle.copy(
            fontFamily = FigtreeFontFamily,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val speakerLabelStyle = remember(tabularStyle) {
        tabularStyle.copy(
            fontFamily = FigtreeFontFamily,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
    val objectIdLabelStyle = remember(tabularStyle) {
        tabularStyle.copy(
            fontFamily = FigtreeFontFamily,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }

    val widthRulerLayout = remember(dims.widthM, rulerTextStyle) {
        textMeasurer.measure("${formatMetric(dims.widthM)} m", style = rulerTextStyle)
    }
    val depthRulerLayout = remember(dims.depthM, rulerTextStyle) {
        textMeasurer.measure("${formatMetric(dims.depthM)} m", style = rulerTextStyle)
    }
    val heightRulerLayout = remember(dims.heightM, rulerTextStyle) {
        textMeasurer.measure("${formatMetric(dims.heightM)} m", style = rulerTextStyle)
    }
    val speakerNameLayouts = remember(speakerLabelStyle) {
        Speaker71.entries.associateWith { speaker ->
            textMeasurer.measure(speaker.label, style = speakerLabelStyle)
        }
    }

    val latestCurrentCamera by rememberUpdatedState(currentCamera)

    val gestureModifier = Modifier
        // Outer pointerInput handles 1-finger drag (orbit or object) and 2-finger pinch zoom.
        // Only consumes once touchSlop is crossed or >= 2 pointers are down so taps pass through.
        .pointerInput(Unit) {
            val touchSlop = viewConfiguration.touchSlop
            awaitEachGesture {
                val firstDown = awaitFirstDown(requireUnconsumed = false)
                var pastSlop = false
                var cumulativeDrag = Offset.Zero
                var prevSinglePos = firstDown.position

                while (true) {
                    val event = awaitPointerEvent()
                    val activePointers = event.changes.filter { it.pressed }
                    if (activePointers.isEmpty()) break

                    if (activePointers.size >= 2) {
                        pastSlop = true
                        val zoom = event.calculateZoom()
                        val pan = event.calculatePan()
                        val diag = hypot(latestDims.widthM, latestDims.depthM)
                        val minDist = (diag * 0.34f).coerceAtLeast(2.2f)
                        val maxDist = (diag * 2.25f).coerceAtLeast(14f)

                        val cam = latestCurrentCamera
                        val nextDist = if (zoom.isFinite() && zoom > 0.01f) {
                            (cam.distance / zoom).coerceIn(minDist, maxDist)
                        } else {
                            cam.distance
                        }
                        val nextYaw = cam.yawRad + pan.x * ORBIT_SENSITIVITY * 0.35f
                        val nextPitch = OrbitCamera.clampPitchRad(cam.pitchRad - pan.y * ORBIT_SENSITIVITY * 0.35f)
                        val updated = cam.copy(
                            yawRad = nextYaw,
                            pitchRad = nextPitch,
                            distance = nextDist,
                        )
                        targetCamera = updated
                        currentCamera = updated
                        event.changes.forEach { if (it.positionChanged()) it.consume() }
                    } else {
                        val change = activePointers.first()
                        val delta = change.position - prevSinglePos
                        prevSinglePos = change.position
                        if (!pastSlop) {
                            cumulativeDrag += change.position - firstDown.position
                            if (cumulativeDrag.getDistance() > touchSlop) {
                                pastSlop = true
                            }
                        }
                        if (pastSlop && delta != Offset.Zero) {
                            val w = viewportSize.width.toFloat()
                            val h = viewportSize.height.toFloat()
                            if (latestIsInteractiveDrag && latestDragObjectMode && w > 0f && h > 0f) {
                                Room3DMath.unprojectFloorDrag(
                                    screenX = change.position.x,
                                    screenY = change.position.y,
                                    floorY = OBJECT_DRAG_FLOOR_Y,
                                    camera = latestCurrentCamera,
                                    viewportWidth = w,
                                    viewportHeight = h,
                                    dims = latestDims,
                                )?.let { (nx, ny) ->
                                    latestOnManualChange(nx, ny)
                                }
                            } else {
                                val cam = latestCurrentCamera
                                val updated = cam.copy(
                                    yawRad = cam.yawRad + delta.x * ORBIT_SENSITIVITY,
                                    pitchRad = OrbitCamera.clampPitchRad(cam.pitchRad - delta.y * ORBIT_SENSITIVITY),
                                )
                                targetCamera = updated
                                currentCamera = updated
                            }
                            change.consume()
                        }
                    }
                }
            }
        }
        // Inner pointerInput handles single-tap (speaker hit-test or manual object placement) and double-tap reset.
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { tapPos ->
                    val hitRadiusPx = 30.dp.toPx()
                    val hitSpeaker = speakerScreenCenters.entries
                        .mapNotNull { (speaker, info) ->
                            val dist = (info.first - tapPos).getDistance()
                            if (dist <= hitRadiusPx) Triple(speaker, dist, info.second) else null
                        }
                        .minWithOrNull(compareBy<Triple<Speaker71, Float, Float>> { it.third }.thenBy { it.second })
                        ?.first

                    if (hitSpeaker != null && latestOnSpeakerTap != null) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        latestOnSpeakerTap?.invoke(hitSpeaker)
                        return@detectTapGestures
                    }

                    val w = viewportSize.width.toFloat()
                    val h = viewportSize.height.toFloat()
                    if (latestIsInteractiveDrag && latestDragObjectMode && w > 0f && h > 0f) {
                        Room3DMath.unprojectFloorDrag(
                            screenX = tapPos.x,
                            screenY = tapPos.y,
                            floorY = OBJECT_DRAG_FLOOR_Y,
                            camera = latestCurrentCamera,
                            viewportWidth = w,
                            viewportHeight = h,
                            dims = latestDims,
                        )?.let { (nx, ny) ->
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            latestOnManualChange(nx, ny)
                        }
                    }
                },
                onDoubleTap = {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    val resetCam = OrbitCamera.fromPreset(latestCameraPreset, latestDims)
                    targetCamera = resetCam
                    if (reducedMotion) {
                        currentCamera = resetCam
                    }
                },
            )
        }

    Canvas(
        modifier = modifier.then(gestureModifier),
    ) {
        viewportSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val vw = size.width
        val vh = size.height
        if (vw <= 1f || vh <= 1f) return@Canvas

        val cam = currentCamera
        val subdueBedSpeakers = isRealAtmosActive && !hudOptions.showBedVsObjects
        val showSpeakerActivity = hudOptions.showChannelActivity && !subdueBedSpeakers

        // 1. Studio backdrop gradient from theme tokens only.
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(colors.bgCanvas, colors.bgRecessed),
                center = Offset(vw * 0.5f, vh * 0.46f),
                radius = maxOf(vw, vh) * 0.78f,
            ),
        )

        // 2. Floor grid, listener forward indicator, room bounding box & metric rulers.
        if (hudOptions.showFloorGuides) {
            drawFloorGridAndListenerGuides(
                dims = dims,
                camera = cam,
                vw = vw,
                vh = vh,
                colors = colors,
            )
        }
        drawRoomWireframeAndRulers(
            dims = dims,
            camera = cam,
            vw = vw,
            vh = vh,
            colors = colors,
            showRoomDimensions = hudOptions.showRoomDimensions,
            widthLabel = widthRulerLayout,
            depthLabel = depthRulerLayout,
            heightLabel = heightRulerLayout,
        )

        // 3. Front acoustic screen (behind FC) with stage energy speckles.
        if (hudOptions.showFrontScreen) {
            drawFrontAcousticScreen(
                dims = dims,
                camera = cam,
                vw = vw,
                vh = vh,
                colors = colors,
                channelRmsDb = channelRmsDb,
                mutedSpeakers = mutedSpeakers,
                soloSpeaker = soloSpeaker,
                subdueActivity = subdueBedSpeakers,
                isPlaying = isPlaying,
                ambientPhase = ambientPhase,
                path = reusablePath,
            )
        }

        // 4. LFE floor sub-pulse ring around LFE cabinet base.
        val lfePos = speakerPositions.getValue(Speaker71.LFE)
        val lfeMuted = subdueBedSpeakers ||
            Speaker71.LFE in mutedSpeakers ||
            (soloSpeaker != null && soloSpeaker != Speaker71.LFE)
        val lfeChanDb = if (lfeMuted) -96f else channelRmsDb.getOrElse(Speaker71.LFE.channelIndex) { -96f }
        val lfeCombinedDb = if (subdueBedSpeakers) -96f else maxOf(roomSnapshot.lfeEnergyDb, lfeChanDb)
        val lfeNorm = if (lfeMuted) 0f else ((lfeCombinedDb + 60f) / 54f).coerceIn(0f, 1f)
        if (lfeNorm > 0.04f) {
            drawLfeFloorSubPulse(
                lfeCenter = Vec3(lfePos.x, 0.018f, lfePos.z),
                lfeNorm = lfeNorm,
                ambientPhase = ambientPhase,
                camera = cam,
                vw = vw,
                vh = vh,
                colors = colors,
                path = reusablePath,
            )
        }

        // 5. Elevated speaker support stands (floor anchor -> cabinet bottom) for grounding.
        drawSpeakerStands(
            speakerPositions = speakerPositions,
            speakerSizes = speakerSizes,
            camera = cam,
            vw = vw,
            vh = vh,
            colors = colors,
        )

        // 7. Build unified back-to-front depth-sorted primitive list: couch + 8 speakers + floating objects.
        val primitives = ArrayList<ScenePrimitive>(96)

        // 7a. Central listening couch quads with crisp tonal contrast.
        val couchBaseShade = lerp(colors.bgRecessed, colors.toneBase, 0.78f)
        val couchLitShade = lerp(colors.toneRaised, colors.inkPrimary, 0.38f)
        val couchStroke = colors.border.copy(alpha = 0.72f)
        couchParts.forEach { part ->
            val quads = Room3DMath.buildBoxMesh(
                center = part.center,
                size = part.size,
                yawRad = 0f,
                camera = cam,
            )
            quads.forEach { quad ->
                val t = normalizeLightIntensity(quad.intensity)
                val fill = lerp(couchBaseShade, couchLitShade, t)
                primitives.add(
                    ScenePrimitive.Quad(
                        depth = quad.centerDepth,
                        quad = quad,
                        fillColor = fill,
                        strokeColor = couchStroke,
                        frontGlowColor = null,
                    ),
                )
            }
        }

        // 7b. 8 Speaker box quads + update tap hit-test map.
        speakerScreenCenters.clear()
        val speakerProjections = ArrayList<SpeakerOverlayInfo>(8)
        Speaker71.entries.forEach { speaker ->
            val pos = speakerPositions.getValue(speaker)
            val boxSize = speakerSizes.getValue(speaker)
            val yaw = speakerYaws.getValue(speaker)

            val isExplicitlyMuted = !subdueBedSpeakers && speaker in mutedSpeakers
            val isEffectivelyMuted = subdueBedSpeakers ||
                isExplicitlyMuted ||
                (soloSpeaker != null && soloSpeaker != speaker)
            val isSolo = !subdueBedSpeakers && soloSpeaker == speaker
            val rmsDb = if (subdueBedSpeakers) -96f else channelRmsDb.getOrElse(speaker.channelIndex) { -96f }
            val rmsLevel = if (isEffectivelyMuted) 0f else ((rmsDb + 60f) / 60f).coerceIn(0f, 1f)
            val isFiring = !subdueBedSpeakers &&
                ((activeSpeakerMask and speaker.maskBit) != 0 || rmsDb > -52f) &&
                !isEffectivelyMuted

            val centerProj = Room3DMath.project(pos, cam, vw, vh)
            val baseProj = Room3DMath.project(
                Vec3(pos.x, (pos.y - boxSize.y * 0.5f).coerceAtLeast(0.02f), pos.z),
                cam,
                vw,
                vh,
            )
            if (centerProj != null) {
                speakerScreenCenters[speaker] = Offset(centerProj.screenX, centerProj.screenY) to centerProj.depth
            }
            if (baseProj != null && baseProj.visible) {
                speakerProjections.add(
                    SpeakerOverlayInfo(
                        speaker = speaker,
                        anchor = Offset(baseProj.screenX, baseProj.screenY),
                        depth = baseProj.depth,
                        rmsDb = rmsDb,
                        isFiring = isFiring,
                        isSolo = isSolo,
                        isExplicitlyMuted = isExplicitlyMuted,
                        isEffectivelyMuted = isEffectivelyMuted,
                        isSubdued = subdueBedSpeakers,
                    ),
                )
            }

            val darkFace = if (isEffectivelyMuted) {
                colors.bgRecessed
            } else {
                lerp(colors.bgSurface, colors.toneRaised, 0.6f)
            }
            val litFace = when {
                subdueBedSpeakers -> colors.bgSurface
                isEffectivelyMuted -> colors.toneBase
                else -> lerp(colors.toneHighlight, colors.inkPrimary, 0.30f)
            }
            val boxStroke = when {
                subdueBedSpeakers -> colors.border.copy(alpha = 0.28f)
                isExplicitlyMuted -> colors.ledError.copy(alpha = 0.65f)
                isSolo -> colors.ledWarning.copy(alpha = 0.90f)
                isFiring && showSpeakerActivity -> colors.ledSuccess.copy(alpha = 0.85f)
                isEffectivelyMuted -> colors.border.copy(alpha = 0.38f)
                else -> colors.border.copy(alpha = 0.72f)
            }

            val quads = Room3DMath.buildBoxMesh(
                center = pos,
                size = boxSize,
                yawRad = yaw,
                camera = cam,
            )
            quads.forEach { quad ->
                val t = normalizeLightIntensity(quad.intensity)
                var fill = lerp(darkFace, litFace, t)
                var frontGlow: Color? = null
                if (quad.isFrontFace && showSpeakerActivity) {
                    when {
                        isExplicitlyMuted -> {
                            fill = lerp(fill, colors.ledError, 0.16f)
                        }
                        isSolo -> {
                            val pulse = 0.32f + 0.54f * rmsLevel
                            fill = lerp(fill, colors.ledWarning, pulse)
                            frontGlow = colors.ledWarning.copy(alpha = (0.42f + 0.54f * rmsLevel).coerceIn(0f, 1f))
                        }
                        isFiring -> {
                            val glowMix = (0.28f + 0.64f * rmsLevel).coerceIn(0.28f, 0.92f)
                            fill = lerp(fill, colors.ledSuccess, glowMix)
                            frontGlow = colors.ledSuccess.copy(alpha = (0.40f + 0.56f * rmsLevel).coerceIn(0f, 1f))
                        }
                        else -> {
                            frontGlow = colors.inkMuted.copy(alpha = 0.22f)
                        }
                    }
                }
                primitives.add(
                    ScenePrimitive.Quad(
                        depth = quad.centerDepth,
                        quad = quad,
                        fillColor = fill,
                        strokeColor = boxStroke,
                        frontGlowColor = frontGlow,
                    ),
                )
            }
        }

        // 7c. Floating 3D audio object spheres (+ depth-sorted comet tails + optional height stems).
        val maxTrailPointsToDraw = if (reducedMotion) REDUCED_MOTION_TRAIL_SAMPLES else TrailBuffer.DEFAULT_MAX_CAPACITY
        val frameNowMs = trailNowMs
        val atmosIdBadges = ArrayList<AtmosIdBadgeInfo>(activeAtmosObjects.size)
        if (isRealAtmosActive) {
            activeAtmosObjects.forEach { obj ->
                val worldPos = Room3DMath.mapAtmosOamdToRoom3D(obj, dims)
                val proj = Room3DMath.project(worldPos, cam, vw, vh) ?: return@forEach
                val floorProj = if (hudOptions.showHeightStems) {
                    Room3DMath.project(Vec3(worldPos.x, 0f, worldPos.z), cam, vw, vh)
                } else {
                    null
                }
                val safeSize = if (obj.size.isFinite()) obj.size.coerceIn(0f, 1f) else 0f
                val radiusM = (0.14f + 0.31f * safeSize) * roomScaleFor(dims)
                val gainNorm = atmosGainNorm(obj.gainDb)
                val objAlpha = atmosObjectAlpha(obj.gainDb)
                val rawRadiusPx = radiusM * proj.scale
                val screenR = rawRadiusPx.coerceIn(6.dp.toPx(), 48.dp.toPx())
                val baseColor = atmosObjectColor(obj.objectId, colors)
                val trailPoints = if (hudOptions.showTrails) {
                    atmosTrails[obj.objectId]?.activeVec3Trail(
                        nowMs = frameNowMs,
                        maxCount = maxTrailPointsToDraw,
                    ).orEmpty()
                } else {
                    emptyList()
                }

                primitives.add(
                    ScenePrimitive.Sphere(
                        depth = proj.depth,
                        worldPosition = worldPos,
                        projected = proj,
                        screenRadius = screenR,
                        floorProjected = floorProj,
                        floorRingY = 0f,
                        baseColor = baseColor,
                        alpha = objAlpha,
                        energyNorm = gainNorm,
                        showInteractiveRing = false,
                        isTransient = false,
                        trailPoints = trailPoints,
                    ),
                )

                if (hudOptions.showObjectIds && proj.visible) {
                    atmosIdBadges.add(
                        AtmosIdBadgeInfo(
                            objectId = obj.objectId,
                            center = Offset(proj.screenX, proj.screenY),
                            sphereRadiusPx = screenR,
                            depth = proj.depth,
                            accentColor = baseColor,
                            alpha = objAlpha,
                        ),
                    )
                }
            }
        } else {
            resolvedObjects.forEach { item ->
                val obj = item.point
                val proj = Room3DMath.project(obj.position, cam, vw, vh) ?: return@forEach
                val floorProj = if (hudOptions.showHeightStems) {
                    Room3DMath.project(Vec3(obj.position.x, 0.02f, obj.position.z), cam, vw, vh)
                } else {
                    null
                }
                val energyNorm = ((obj.energyDb + 54f) / 48f).coerceIn(0f, 1f)
                val energyScale = 0.82f + 0.42f * energyNorm
                val rawRadiusPx = obj.radiusM * proj.scale * energyScale * item.scaleMultiplier
                val screenR = rawRadiusPx.coerceIn(6.dp.toPx(), 46.dp.toPx())
                val baseColor = when {
                    item.isManualOrCentroid && (isInteractiveDragEnabled || roomViewMode == RoomViewMode.MANUAL_DRAG) ->
                        colors.ledSuccess
                    item.isManualOrCentroid ->
                        colors.inkPeak
                    else ->
                        bandColorFor(obj.band, colors)
                }
                val trailPoints = if (hudOptions.showTrails) {
                    val buf = if (useSingleObjectMode) singleTrail else bandTrails[obj.band]
                    buf?.activeVec3Trail(
                        nowMs = frameNowMs,
                        maxCount = maxTrailPointsToDraw,
                    ).orEmpty()
                } else {
                    emptyList()
                }
                primitives.add(
                    ScenePrimitive.Sphere(
                        depth = proj.depth,
                        worldPosition = obj.position,
                        projected = proj,
                        screenRadius = screenR,
                        floorProjected = floorProj,
                        floorRingY = 0.02f,
                        baseColor = baseColor,
                        alpha = item.alpha,
                        energyNorm = energyNorm,
                        showInteractiveRing = item.isManualOrCentroid && isInteractiveDragEnabled,
                        isTransient = !item.isManualOrCentroid && obj.band == AcousticBand.TRANSIENT,
                        trailPoints = trailPoints,
                    ),
                )
            }
        }

        // Painter's algorithm back-to-front sort (largest depth first, smallest depth last).
        primitives.sortByDescending { it.depth }

        primitives.forEach { primitive ->
            when (primitive) {
                is ScenePrimitive.Quad -> drawShadedQuad(
                    quad = primitive.quad,
                    fillColor = primitive.fillColor,
                    strokeColor = primitive.strokeColor,
                    frontGlowColor = primitive.frontGlowColor,
                    camera = cam,
                    vw = vw,
                    vh = vh,
                    path = reusablePath,
                )
                is ScenePrimitive.Sphere -> drawFloatingSphere(
                    sphere = primitive,
                    showHeightStem = hudOptions.showHeightStems,
                    camera = cam,
                    vw = vw,
                    vh = vh,
                    colors = colors,
                    path = reusablePath,
                )
            }
        }

        // 8. Optional minimalist unboxed speaker micro-labels (off by default for uncluttered room).
        if (hudOptions.showSpeakerLabels) {
            speakerProjections.sortByDescending { it.depth }
            speakerProjections.forEach { info ->
                drawSpeakerOverlayLabel(
                    info = info,
                    nameLayout = speakerNameLayouts.getValue(info.speaker),
                    colors = colors,
                )
            }
        }

        // 8b. Optional subtle unboxed #<id> tags beside moving Atmos objects (off by default).
        if (isRealAtmosActive && hudOptions.showObjectIds && atmosIdBadges.isNotEmpty()) {
            atmosIdBadges.sortByDescending { it.depth }
            atmosIdBadges.forEach { badge ->
                drawAtmosObjectIdBadge(
                    badge = badge,
                    textMeasurer = textMeasurer,
                    labelStyle = objectIdLabelStyle,
                )
            }
        }
    }
}

private data class RenderObjectItem(
    val point: Room3DObjectPoint,
    val alpha: Float,
    val scaleMultiplier: Float,
    val isManualOrCentroid: Boolean,
)

private data class BoxPart(
    val center: Vec3,
    val size: Vec3,
)

private data class SpeakerOverlayInfo(
    val speaker: Speaker71,
    val anchor: Offset,
    val depth: Float,
    val rmsDb: Float,
    val isFiring: Boolean,
    val isSolo: Boolean,
    val isExplicitlyMuted: Boolean,
    val isEffectivelyMuted: Boolean,
    val isSubdued: Boolean = false,
)

private data class AtmosIdBadgeInfo(
    val objectId: Int,
    val center: Offset,
    val sphereRadiusPx: Float,
    val depth: Float,
    val accentColor: Color,
    val alpha: Float,
)

private sealed interface ScenePrimitive {
    val depth: Float

    data class Quad(
        override val depth: Float,
        val quad: ShadedQuad,
        val fillColor: Color,
        val strokeColor: Color,
        val frontGlowColor: Color?,
    ) : ScenePrimitive

    data class Sphere(
        override val depth: Float,
        val worldPosition: Vec3,
        val projected: ProjectedPoint,
        val screenRadius: Float,
        val floorProjected: ProjectedPoint?,
        val floorRingY: Float,
        val baseColor: Color,
        val alpha: Float,
        val energyNorm: Float,
        val showInteractiveRing: Boolean,
        val isTransient: Boolean,
        val trailPoints: List<Vec3> = emptyList(),
    ) : ScenePrimitive
}

private fun resolveRenderObjects(
    dims: RoomDimensions,
    roomViewMode: RoomViewMode,
    isInteractiveDragEnabled: Boolean,
    activeBandObjects: List<AcousticObjectEstimate>,
    trackedObject: SpatialPoint,
    manualObjectPoint: SpatialPoint,
): List<RenderObjectItem> {
    val safeHeight = dims.heightM.coerceAtLeast(1.6f)
    val stageY = minOf(1.25f, safeHeight * 0.72f)

    if (isInteractiveDragEnabled || roomViewMode == RoomViewMode.MANUAL_DRAG) {
        val pt = manualObjectPoint.takeIf { it.active } ?: trackedObject
        if (!pt.active && !isInteractiveDragEnabled) return emptyList()
        val worldPos = mapSpatialPointToRoom3D(pt, dims, stageY)
        return listOf(
            RenderObjectItem(
                point = Room3DObjectPoint(
                    band = AcousticBand.VOCAL_MID,
                    position = worldPos,
                    radiusM = 0.26f * roomScaleFor(dims),
                    energyDb = -14f,
                    spread = 0.25f,
                    active = true,
                ),
                alpha = 1f,
                scaleMultiplier = 1f,
                isManualOrCentroid = true,
            ),
        )
    }

    if (roomViewMode == RoomViewMode.SINGLE_CENTROID) {
        if (!trackedObject.active) return emptyList()
        val worldPos = mapSpatialPointToRoom3D(trackedObject, dims, stageY)
        return listOf(
            RenderObjectItem(
                point = Room3DObjectPoint(
                    band = AcousticBand.VOCAL_MID,
                    position = worldPos,
                    radiusM = 0.25f * roomScaleFor(dims),
                    energyDb = -16f,
                    spread = 0.3f,
                    active = true,
                ),
                alpha = 1f,
                scaleMultiplier = 1f,
                isManualOrCentroid = true,
            ),
        )
    }

    // MULTI_OBJECT or SURROUND_FOCUS
    if (activeBandObjects.isEmpty()) {
        if (!trackedObject.active) return emptyList()
        val worldPos = mapSpatialPointToRoom3D(trackedObject, dims, stageY)
        return listOf(
            RenderObjectItem(
                point = Room3DObjectPoint(
                    band = AcousticBand.VOCAL_MID,
                    position = worldPos,
                    radiusM = 0.24f * roomScaleFor(dims),
                    energyDb = -18f,
                    spread = 0.3f,
                    active = true,
                ),
                alpha = 1f,
                scaleMultiplier = 1f,
                isManualOrCentroid = true,
            ),
        )
    }

    val surroundFocus = roomViewMode == RoomViewMode.SURROUND_FOCUS
    return activeBandObjects.map { obj ->
        val mapped = Room3DMath.mapAcousticObjectToRoom3D(obj, dims)
        val isSideOrRear = abs(obj.azimuthDeg) >= 55f || obj.y <= 0.15f
        val alpha = if (surroundFocus && !isSideOrRear) 0.42f else 1f
        val scaleMult = when {
            surroundFocus && isSideOrRear -> 1.18f
            surroundFocus -> 0.85f
            else -> 1f
        }
        RenderObjectItem(
            point = mapped,
            alpha = alpha,
            scaleMultiplier = scaleMult,
            isManualOrCentroid = false,
        )
    }
}

private fun mapSpatialPointToRoom3D(
    point: SpatialPoint,
    dims: RoomDimensions,
    heightY: Float,
): Vec3 {
    val nx = if (point.x.isFinite()) point.x.coerceIn(-1f, 1f) else 0f
    val ny = if (point.y.isFinite()) point.y.coerceIn(-1f, 1f) else 0f
    return Vec3(
        x = nx * 0.44f * dims.widthM,
        y = heightY.coerceIn(0.25f, dims.heightM * 0.90f),
        z = ny * 0.44f * dims.depthM,
    )
}

private fun roomScaleFor(dims: RoomDimensions): Float =
    (minOf(dims.widthM, dims.depthM) / 8.0f).coerceIn(0.65f, 1.45f)

private fun buildCouchParts(): List<BoxPart> = listOf(
    // Main two-seat cushion centered at listener origin (0, 0, 0) facing +Z
    BoxPart(center = Vec3(0f, 0.22f, 0.04f), size = Vec3(1.48f, 0.24f, 0.72f)),
    // Backrest positioned behind listener (-Z) so forward +Z orientation is obvious
    BoxPart(center = Vec3(0f, 0.50f, -0.27f), size = Vec3(1.48f, 0.54f, 0.16f)),
    // Left armrest
    BoxPart(center = Vec3(-0.79f, 0.34f, -0.01f), size = Vec3(0.14f, 0.40f, 0.76f)),
    // Right armrest
    BoxPart(center = Vec3(0.79f, 0.34f, -0.01f), size = Vec3(0.14f, 0.40f, 0.76f)),
)

private fun DrawScope.drawFloorGridAndListenerGuides(
    dims: RoomDimensions,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
) {
    val halfW = dims.widthM * 0.5f
    val halfD = dims.depthM * 0.5f
    val gridColor = colors.border.copy(alpha = 0.13f)
    val axisGuideColor = colors.inkMuted.copy(alpha = 0.18f)
    val lineWidth = 0.85.dp.toPx()

    // 1-meter floor grid lines along Z and X.
    val maxXStep = halfW.toInt()
    for (ix in -maxXStep..maxXStep) {
        val x = ix.toFloat()
        val color = if (ix == 0) axisGuideColor else gridColor
        drawSegment3D(
            a = Vec3(x, 0f, -halfD),
            b = Vec3(x, 0f, halfD),
            camera = camera,
            vw = vw,
            vh = vh,
            color = color,
            strokeWidth = lineWidth,
        )
    }

    val maxZStep = halfD.toInt()
    for (iz in -maxZStep..maxZStep) {
        val z = iz.toFloat()
        val color = if (iz == 0) axisGuideColor else gridColor
        drawSegment3D(
            a = Vec3(-halfW, 0f, z),
            b = Vec3(halfW, 0f, z),
            camera = camera,
            vw = vw,
            vh = vh,
            color = color,
            strokeWidth = lineWidth,
        )
    }

    // Subtle listener forward orientation chevron on the floor in front of the couch (+Z).
    val chevronColor = colors.inkSecondary.copy(alpha = 0.45f)
    val arrowTipZ = minOf(1.15f, halfD * 0.42f)
    val arrowBaseZ = arrowTipZ - 0.34f
    drawSegment3D(Vec3(0f, 0.01f, 0.48f), Vec3(0f, 0.01f, arrowTipZ), camera, vw, vh, chevronColor, 1.4.dp.toPx())
    drawSegment3D(Vec3(-0.18f, 0.01f, arrowBaseZ), Vec3(0f, 0.01f, arrowTipZ), camera, vw, vh, chevronColor, 1.4.dp.toPx())
    drawSegment3D(Vec3(0.18f, 0.01f, arrowBaseZ), Vec3(0f, 0.01f, arrowTipZ), camera, vw, vh, chevronColor, 1.4.dp.toPx())
}

private fun DrawScope.drawRoomWireframeAndRulers(
    dims: RoomDimensions,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
    showRoomDimensions: Boolean,
    widthLabel: TextLayoutResult,
    depthLabel: TextLayoutResult,
    heightLabel: TextLayoutResult,
) {
    val halfW = dims.widthM * 0.5f
    val halfD = dims.depthM * 0.5f
    val h = dims.heightM

    val floorBorder = colors.border.copy(alpha = 0.42f)
    val ceilingBorder = colors.border.copy(alpha = 0.16f)
    val postBorder = colors.border.copy(alpha = 0.22f)
    val floorStroke = 1.1.dp.toPx()
    val ceilingStroke = 0.85.dp.toPx()

    // Floor corners
    val fl = Vec3(-halfW, 0f, halfD)
    val fr = Vec3(halfW, 0f, halfD)
    val br = Vec3(halfW, 0f, -halfD)
    val bl = Vec3(-halfW, 0f, -halfD)

    // Ceiling corners
    val cfl = Vec3(-halfW, h, halfD)
    val cfr = Vec3(halfW, h, halfD)
    val cbr = Vec3(halfW, h, -halfD)
    val cbl = Vec3(-halfW, h, -halfD)

    // Floor rectangle
    drawSegment3D(fl, fr, camera, vw, vh, floorBorder, floorStroke)
    drawSegment3D(fr, br, camera, vw, vh, floorBorder, floorStroke)
    drawSegment3D(br, bl, camera, vw, vh, floorBorder, floorStroke)
    drawSegment3D(bl, fl, camera, vw, vh, floorBorder, floorStroke)

    // Ceiling rectangle
    drawSegment3D(cfl, cfr, camera, vw, vh, ceilingBorder, ceilingStroke)
    drawSegment3D(cfr, cbr, camera, vw, vh, ceilingBorder, ceilingStroke)
    drawSegment3D(cbr, cbl, camera, vw, vh, ceilingBorder, ceilingStroke)
    drawSegment3D(cbl, cfl, camera, vw, vh, ceilingBorder, ceilingStroke)

    // Vertical corner posts
    drawSegment3D(fl, cfl, camera, vw, vh, postBorder, ceilingStroke)
    drawSegment3D(fr, cfr, camera, vw, vh, postBorder, ceilingStroke)
    drawSegment3D(br, cbr, camera, vw, vh, postBorder, ceilingStroke)
    drawSegment3D(bl, cbl, camera, vw, vh, postBorder, ceilingStroke)

    // Crisp rear-left corner architectural X/Y/Z axis lines.
    val rulerColor = colors.inkMuted.copy(alpha = 0.36f)
    val rulerStroke = 1.25.dp.toPx()
    drawSegment3D(bl, br, camera, vw, vh, rulerColor, rulerStroke)
    drawSegment3D(bl, fl, camera, vw, vh, rulerColor, rulerStroke)
    drawSegment3D(bl, cbl, camera, vw, vh, rulerColor, rulerStroke)

    // Optional metric dimension labels at ruler midpoints (hidden by default).
    if (showRoomDimensions) {
        drawWorldBadgeText(
            worldPoint = Vec3(0f, 0.08f, -halfD - 0.12f),
            layout = widthLabel,
            camera = camera,
            vw = vw,
            vh = vh,
            colors = colors,
        )
        drawWorldBadgeText(
            worldPoint = Vec3(-halfW - 0.14f, 0.08f, 0f),
            layout = depthLabel,
            camera = camera,
            vw = vw,
            vh = vh,
            colors = colors,
        )
        drawWorldBadgeText(
            worldPoint = Vec3(-halfW - 0.14f, h * 0.5f, -halfD - 0.10f),
            layout = heightLabel,
            camera = camera,
            vw = vw,
            vh = vh,
            colors = colors,
        )
    }
}

private fun DrawScope.drawFrontAcousticScreen(
    dims: RoomDimensions,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
    channelRmsDb: FloatArray,
    mutedSpeakers: Set<Speaker71>,
    soloSpeaker: Speaker71?,
    subdueActivity: Boolean,
    isPlaying: Boolean,
    ambientPhase: Float,
    path: Path,
) {
    val screenHalfW = dims.widthM * 0.28f
    val screenBottomY = dims.heightM * 0.22f
    val screenTopY = dims.heightM * 0.68f
    val screenZ = dims.depthM * 0.485f

    val tl = Vec3(-screenHalfW, screenTopY, screenZ)
    val tr = Vec3(screenHalfW, screenTopY, screenZ)
    val br = Vec3(screenHalfW, screenBottomY, screenZ)
    val bl = Vec3(-screenHalfW, screenBottomY, screenZ)

    val p0 = Room3DMath.project(tl, camera, vw, vh) ?: return
    val p1 = Room3DMath.project(tr, camera, vw, vh) ?: return
    val p2 = Room3DMath.project(br, camera, vw, vh) ?: return
    val p3 = Room3DMath.project(bl, camera, vw, vh) ?: return

    fun frontEnergy(speaker: Speaker71): Float {
        if (subdueActivity) return 0f
        val muted = speaker in mutedSpeakers || (soloSpeaker != null && soloSpeaker != speaker)
        if (muted) return 0f
        val db = channelRmsDb.getOrElse(speaker.channelIndex) { -96f }
        return ((db + 60f) / 56f).coerceIn(0f, 1f)
    }

    val flLevel = frontEnergy(Speaker71.FL)
    val fcLevel = frontEnergy(Speaker71.FC)
    val frLevel = frontEnergy(Speaker71.FR)
    val frontAvg = (flLevel + fcLevel + frLevel) / 3f

    path.reset()
    path.moveTo(p0.screenX, p0.screenY)
    path.lineTo(p1.screenX, p1.screenY)
    path.lineTo(p2.screenX, p2.screenY)
    path.lineTo(p3.screenX, p3.screenY)
    path.close()

    val screenFill = lerp(
        colors.bgSurface,
        colors.toneHighlight,
        (0.25f + 0.55f * frontAvg).coerceIn(0f, 1f),
    ).copy(alpha = 0.42f + 0.18f * frontAvg)

    drawPath(path = path, color = screenFill, style = Fill)
    drawPath(
        path = path,
        color = lerp(colors.border, colors.ledSuccess, frontAvg * 0.45f).copy(alpha = 0.68f),
        style = Stroke(width = 1.25.dp.toPx(), join = StrokeJoin.Round),
    )

    // Subtle front-stage acoustic energy speckles mapped in 3D across the screen plane.
    val cols = 9
    val rows = 4
    for (r in 0 until rows) {
        val vNorm = (r + 0.5f) / rows
        val worldY = screenBottomY + (screenTopY - screenBottomY) * vNorm
        for (c in 0 until cols) {
            val uNorm = (c + 0.5f) / cols
            val worldX = -screenHalfW + (2f * screenHalfW) * uNorm
            val zoneLevel = when {
                uNorm < 0.36f -> flLevel
                uNorm > 0.64f -> frLevel
                else -> fcLevel
            }
            val wave = if (isPlaying) {
                0.5f + 0.5f * sin(ambientPhase + c * 0.75f + r * 1.1f)
            } else {
                0.35f
            }
            val dotAlpha = (0.06f + zoneLevel * (0.28f + 0.36f * wave)).coerceIn(0.04f, 0.72f)
            val dotProj = Room3DMath.project(Vec3(worldX, worldY, screenZ - 0.01f), camera, vw, vh) ?: continue
            val dotColor = lerp(colors.inkMuted, colors.ledSuccess, zoneLevel)
            val dotRadius = ((0.025f + 0.032f * zoneLevel) * dotProj.scale).coerceIn(1.2.dp.toPx(), 4.dp.toPx())
            drawCircle(
                color = dotColor.copy(alpha = dotAlpha),
                radius = dotRadius,
                center = Offset(dotProj.screenX, dotProj.screenY),
            )
        }
    }
}

private fun DrawScope.drawLfeFloorSubPulse(
    lfeCenter: Vec3,
    lfeNorm: Float,
    ambientPhase: Float,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
    path: Path,
) {
    val pulseFactor = 0.88f + 0.14f * sin(ambientPhase * 1.6f)
    val outerRadiusM = (0.45f + 0.95f * lfeNorm) * pulseFactor
    val innerRadiusM = outerRadiusM * 0.58f

    val outerColor = lerp(colors.inkSecondary, colors.ledWarning, lfeNorm).copy(alpha = 0.22f + 0.35f * lfeNorm)
    val innerColor = colors.ledWarning.copy(alpha = 0.28f + 0.42f * lfeNorm)

    drawProjectedFloorRing(
        center = lfeCenter,
        radiusM = outerRadiusM,
        camera = camera,
        vw = vw,
        vh = vh,
        color = outerColor,
        strokeWidth = 2.dp.toPx(),
        path = path,
    )
    drawProjectedFloorRing(
        center = lfeCenter,
        radiusM = innerRadiusM,
        camera = camera,
        vw = vw,
        vh = vh,
        color = innerColor,
        strokeWidth = 1.4.dp.toPx(),
        path = path,
    )
}

private fun DrawScope.drawSpeakerStands(
    speakerPositions: Map<Speaker71, Vec3>,
    speakerSizes: Map<Speaker71, Vec3>,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
) {
    val standColor = colors.border.copy(alpha = 0.45f)
    val standWidth = 1.6.dp.toPx()
    Speaker71.entries.forEach { speaker ->
        val pos = speakerPositions.getValue(speaker)
        val size = speakerSizes.getValue(speaker)
        val bottomY = pos.y - size.y * 0.5f
        if (bottomY > 0.08f) {
            drawSegment3D(
                a = Vec3(pos.x, 0f, pos.z),
                b = Vec3(pos.x, bottomY, pos.z),
                camera = camera,
                vw = vw,
                vh = vh,
                color = standColor,
                strokeWidth = standWidth,
            )
            // Small floor foot pad
            drawSegment3D(
                a = Vec3(pos.x - 0.10f, 0.01f, pos.z),
                b = Vec3(pos.x + 0.10f, 0.01f, pos.z),
                camera = camera,
                vw = vw,
                vh = vh,
                color = standColor,
                strokeWidth = standWidth,
            )
        }
    }
}

private fun DrawScope.drawCometTail3D(
    points: List<Vec3>,
    sphereScreenRadiusPx: Float,
    tailColor: Color,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
) {
    if (points.size < 2) return
    val count = points.size
    val segCount = (count - 1).coerceAtLeast(1)
    val baseAlpha = tailColor.alpha.coerceIn(0f, 1f)
    val tipWidthPx = 0.5.dp.toPx()
    val headWidthPx = (sphereScreenRadiusPx * 0.55f).coerceIn(2.dp.toPx(), 7.dp.toPx())

    for (i in 0 until segCount) {
        val pA = Room3DMath.project(points[i], camera, vw, vh) ?: continue
        val pB = Room3DMath.project(points[i + 1], camera, vw, vh) ?: continue
        val t = (i + 1).toFloat() / segCount.toFloat() // 0 -> 1 from tail tip to orb head
        val quadFade = t * t
        val widthPx = lerpFloat(tipWidthPx, headWidthPx, t)

        // Subtle luminous outer glow pass
        val glowAlpha = 0.12f * quadFade * baseAlpha
        if (glowAlpha > 0.004f) {
            drawLine(
                color = tailColor.copy(alpha = glowAlpha),
                start = Offset(pA.screenX, pA.screenY),
                end = Offset(pB.screenX, pB.screenY),
                strokeWidth = widthPx * 1.8f,
                cap = StrokeCap.Round,
            )
        }

        // Core tapered comet stroke
        val coreAlpha = (0.48f * quadFade * baseAlpha).coerceIn(0f, 0.48f)
        if (coreAlpha > 0.006f) {
            drawLine(
                color = tailColor.copy(alpha = coreAlpha),
                start = Offset(pA.screenX, pA.screenY),
                end = Offset(pB.screenX, pB.screenY),
                strokeWidth = widthPx,
                cap = StrokeCap.Round,
            )
        }
    }
}

private fun DrawScope.drawShadedQuad(
    quad: ShadedQuad,
    fillColor: Color,
    strokeColor: Color,
    frontGlowColor: Color?,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    path: Path,
) {
    val p0 = Room3DMath.project(quad.p0, camera, vw, vh) ?: return
    val p1 = Room3DMath.project(quad.p1, camera, vw, vh) ?: return
    val p2 = Room3DMath.project(quad.p2, camera, vw, vh) ?: return
    val p3 = Room3DMath.project(quad.p3, camera, vw, vh) ?: return

    path.reset()
    path.moveTo(p0.screenX, p0.screenY)
    path.lineTo(p1.screenX, p1.screenY)
    path.lineTo(p2.screenX, p2.screenY)
    path.lineTo(p3.screenX, p3.screenY)
    path.close()

    drawPath(path = path, color = fillColor, style = Fill)
    drawPath(
        path = path,
        color = strokeColor,
        style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Round),
    )

    // Visual emissive speaker baffle driver dot + soft radial glow halo (replaces numeric dB boxes).
    if (frontGlowColor != null && quad.isFrontFace) {
        val cx = (p0.screenX + p1.screenX + p2.screenX + p3.screenX) * 0.25f
        val cy = (p0.screenY + p1.screenY + p2.screenY + p3.screenY) * 0.25f
        val edgeW = hypot(p1.screenX - p0.screenX, p1.screenY - p0.screenY)
        val edgeH = hypot(p3.screenX - p0.screenX, p3.screenY - p0.screenY)
        val driverR = (minOf(edgeW, edgeH) * 0.23f).coerceIn(2.dp.toPx(), 10.dp.toPx())
        if (frontGlowColor.alpha > 0.38f) {
            val haloR = driverR * 3.1f
            drawCircle(
                brush = Brush.radialGradient(
                    colorStops = arrayOf(
                        0.0f to frontGlowColor.copy(alpha = frontGlowColor.alpha * 0.42f),
                        0.55f to frontGlowColor.copy(alpha = frontGlowColor.alpha * 0.14f),
                        1.0f to Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = haloR,
                ),
                radius = haloR,
                center = Offset(cx, cy),
            )
        }
        drawCircle(
            color = frontGlowColor,
            radius = driverR,
            center = Offset(cx, cy),
        )
    }
}

private fun DrawScope.drawFloatingSphere(
    sphere: ScenePrimitive.Sphere,
    showHeightStem: Boolean,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
    path: Path,
) {
    val cx = sphere.projected.screenX
    val cy = sphere.projected.screenY
    val r = sphere.screenRadius
    val alpha = sphere.alpha
    val bodyColor = sphere.baseColor

    // 1. Tapered depth-sorted comet tail drawn directly behind the sphere.
    if (sphere.trailPoints.size >= 2) {
        drawCometTail3D(
            points = sphere.trailPoints,
            sphereScreenRadiusPx = r,
            tailColor = bodyColor.copy(alpha = alpha),
            camera = camera,
            vw = vw,
            vh = vh,
        )
    }

    // 2. Ultra-subtle vertical drop-stem + faint floor anchor ring (disabled by default).
    if (showHeightStem && sphere.floorProjected != null) {
        val fx = sphere.floorProjected.screenX
        val fy = sphere.floorProjected.screenY
        drawProjectedFloorRing(
            center = Vec3(sphere.worldPosition.x, sphere.floorRingY, sphere.worldPosition.z),
            radiusM = 0.18f,
            camera = camera,
            vw = vw,
            vh = vh,
            color = bodyColor.copy(alpha = 0.18f * alpha),
            strokeWidth = 0.9.dp.toPx(),
            path = path,
        )
        drawLine(
            color = bodyColor.copy(alpha = 0.14f * alpha),
            start = Offset(cx, cy + r * 0.85f),
            end = Offset(fx, fy),
            strokeWidth = 1.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }

    // 2. Soft outer radial bloom around active object sphere.
    val bloomRadius = r * (1.85f + 0.35f * sphere.energyNorm)
    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to bodyColor.copy(alpha = 0.22f * alpha * (0.65f + 0.35f * sphere.energyNorm)),
                0.55f to bodyColor.copy(alpha = 0.08f * alpha),
                1.0f to Color.Transparent,
            ),
            center = Offset(cx, cy),
            radius = bloomRadius,
        ),
        radius = bloomRadius,
        center = Offset(cx, cy),
    )
    if (sphere.showInteractiveRing) {
        drawCircle(
            color = bodyColor.copy(alpha = 0.42f * alpha),
            radius = r * 1.24f,
            center = Offset(cx, cy),
            style = Stroke(width = 1.1.dp.toPx()),
        )
    }

    // 3. 3D shaded sphere core via off-center radialGradient (inkPeak specular -> body -> shaded rim).
    val specCenter = Offset(cx - r * 0.34f, cy - r * 0.34f)
    val specularColor = lerp(bodyColor, colors.inkPeak, 0.88f).copy(alpha = alpha)
    val midColor = bodyColor.copy(alpha = alpha)
    val rimShade = lerp(bodyColor, colors.bgRecessed, 0.52f).copy(alpha = alpha)
    val deepRim = lerp(bodyColor, colors.bgRecessed, 0.76f).copy(alpha = alpha * 0.95f)

    drawCircle(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to specularColor,
                0.42f to midColor,
                0.84f to rimShade,
                1.0f to deepRim,
            ),
            center = specCenter,
            radius = r * 1.22f,
        ),
        radius = r,
        center = Offset(cx, cy),
    )

    drawCircle(
        color = colors.inkPeak.copy(alpha = 0.22f * alpha),
        radius = r,
        center = Offset(cx, cy),
        style = Stroke(width = 0.85.dp.toPx()),
    )
}

private fun DrawScope.drawSpeakerOverlayLabel(
    info: SpeakerOverlayInfo,
    nameLayout: TextLayoutResult,
    colors: SoundShareColors,
) {
    // Minimalist unboxed micro-label at subtle low opacity (no bordered boxes or dB readouts).
    val labelTextColor = when {
        info.isSubdued -> colors.inkMuted.copy(alpha = 0.25f)
        info.isExplicitlyMuted -> colors.ledError.copy(alpha = 0.55f)
        info.isSolo -> colors.ledWarning.copy(alpha = 0.65f)
        info.isEffectivelyMuted -> colors.inkMuted.copy(alpha = 0.32f)
        else -> colors.inkSecondary.copy(alpha = 0.45f)
    }
    val topLeft = Offset(
        x = (info.anchor.x - nameLayout.size.width * 0.5f).coerceIn(4f, size.width - nameLayout.size.width - 4f),
        y = (info.anchor.y + 4.dp.toPx()).coerceIn(4f, size.height - nameLayout.size.height - 4f),
    )
    drawText(
        textLayoutResult = nameLayout,
        color = labelTextColor,
        topLeft = topLeft,
    )
}

private fun DrawScope.drawWorldBadgeText(
    worldPoint: Vec3,
    layout: TextLayoutResult,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    colors: SoundShareColors,
) {
    val proj = Room3DMath.project(worldPoint, camera, vw, vh) ?: return
    if (!proj.visible) return
    val topLeft = Offset(
        x = (proj.screenX - layout.size.width * 0.5f).coerceIn(2f, vw - layout.size.width - 2f),
        y = (proj.screenY - layout.size.height * 0.5f).coerceIn(2f, vh - layout.size.height - 2f),
    )
    drawText(
        textLayoutResult = layout,
        color = colors.inkSecondary.copy(alpha = 0.50f),
        topLeft = topLeft,
    )
}

private fun DrawScope.drawSegment3D(
    a: Vec3,
    b: Vec3,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    color: Color,
    strokeWidth: Float,
) {
    val pA = Room3DMath.project(a, camera, vw, vh) ?: return
    val pB = Room3DMath.project(b, camera, vw, vh) ?: return
    drawLine(
        color = color,
        start = Offset(pA.screenX, pA.screenY),
        end = Offset(pB.screenX, pB.screenY),
        strokeWidth = strokeWidth,
        cap = StrokeCap.Round,
    )
}

private fun DrawScope.drawProjectedFloorRing(
    center: Vec3,
    radiusM: Float,
    camera: OrbitCamera,
    vw: Float,
    vh: Float,
    color: Color,
    strokeWidth: Float,
    path: Path,
) {
    val segments = 24
    path.reset()
    var started = false
    for (i in 0..segments) {
        val angle = (i.toFloat() / segments) * TWO_PI
        val pt = Vec3(
            x = center.x + cos(angle) * radiusM,
            y = center.y,
            z = center.z + sin(angle) * radiusM,
        )
        val proj = Room3DMath.project(pt, camera, vw, vh) ?: continue
        if (!started) {
            path.moveTo(proj.screenX, proj.screenY)
            started = true
        } else {
            path.lineTo(proj.screenX, proj.screenY)
        }
    }
    if (started) {
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

private fun DrawScope.drawAtmosObjectIdBadge(
    badge: AtmosIdBadgeInfo,
    textMeasurer: TextMeasurer,
    labelStyle: TextStyle,
) {
    val layout = textMeasurer.measure("${badge.objectId}", style = labelStyle)
    val gap = 4.dp.toPx()
    val preferredX = badge.center.x + badge.sphereRadiusPx + gap
    val fallbackX = badge.center.x - badge.sphereRadiusPx - gap - layout.size.width
    val rawX = if (preferredX + layout.size.width <= size.width - 4f) preferredX else fallbackX
    val topLeft = Offset(
        x = rawX.coerceIn(4f, (size.width - layout.size.width - 4f).coerceAtLeast(4f)),
        y = (badge.center.y - layout.size.height * 0.5f).coerceIn(4f, (size.height - layout.size.height - 4f).coerceAtLeast(4f)),
    )
    drawText(
        textLayoutResult = layout,
        color = badge.accentColor.copy(alpha = 0.70f * badge.alpha),
        topLeft = topLeft,
    )
}

private fun atmosGainNorm(gainDb: Float): Float {
    val safeDb = if (gainDb.isFinite()) gainDb.coerceIn(-60f, 0f) else -60f
    return ((safeDb + 60f) / 60f).coerceIn(0f, 1f)
}

private fun atmosObjectAlpha(gainDb: Float): Float =
    (0.38f + 0.62f * atmosGainNorm(gainDb)).coerceIn(0.38f, 1f)

private fun atmosObjectColor(objectId: Int, colors: SoundShareColors): Color {
    val paletteIndex = ((objectId % 6) + 6) % 6
    return when (paletteIndex) {
        0 -> colors.ledSuccess
        1 -> colors.ledWarning
        2 -> colors.inkPeak
        3 -> lerp(colors.ledSuccess, colors.inkPeak, 0.45f)
        4 -> lerp(colors.ledWarning, colors.inkPeak, 0.45f)
        else -> lerp(colors.ledSuccess, colors.ledWarning, 0.50f)
    }
}

private fun bandColorFor(band: AcousticBand, colors: SoundShareColors): Color = when (band) {
    AcousticBand.VOCAL_MID -> colors.inkPeak
    AcousticBand.PRESENCE -> colors.inkPrimary
    AcousticBand.AIR_FX -> colors.ledSuccess
    AcousticBand.TRANSIENT -> colors.ledWarning
    AcousticBand.LOW_MID -> colors.inkSecondary
}

private fun normalizeLightIntensity(intensity: Float): Float =
    ((intensity - 0.65f) / 0.35f).coerceIn(0f, 1f)

private fun camerasClose(a: OrbitCamera, b: OrbitCamera): Boolean =
    abs(a.yawRad - b.yawRad) < 0.001f &&
        abs(a.pitchRad - b.pitchRad) < 0.001f &&
        abs(a.distance - b.distance) < 0.005f &&
        abs(a.targetY - b.targetY) < 0.002f

private fun formatMetric(meters: Float): String {
    val rounded = (meters * 10f).roundToInt() / 10f
    return if (rounded % 1f == 0f) {
        "${rounded.toInt()}.0"
    } else {
        rounded.toString()
    }
}

private const val TWO_PI = (PI * 2.0).toFloat()
private const val CAMERA_DAMP_SPEED = 11f
private const val ORBIT_SENSITIVITY = 0.0072f
private const val OBJECT_DRAG_FLOOR_Y = 1.2f
private const val REDUCED_MOTION_TRAIL_SAMPLES = 4
private const val MAX_TRAIL_JUMP_WIDTH_RATIO = 0.30f
