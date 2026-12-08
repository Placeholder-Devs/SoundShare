package com.example.soundshare.ui.binaural.room3d

import com.example.soundshare.ui.binaural.AcousticBand
import com.example.soundshare.ui.binaural.AcousticObjectEstimate
import com.example.soundshare.ui.binaural.AtmosObjectState
import com.example.soundshare.ui.binaural.RoomCameraPreset
import com.example.soundshare.ui.binaural.RoomDimensions
import com.example.soundshare.ui.binaural.Speaker71
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

/**
 * Result of projecting a 3D world-space coordinate into 2D screen-space pixels.
 */
data class ProjectedPoint(
    val screenX: Float,
    val screenY: Float,
    val depth: Float,
    val scale: Float,
    val visible: Boolean,
)

/**
 * Orbit camera centered on `(0f, targetY, 0f)` in right-handed room coordinates.
 *
 * - `yawRad`: rotation around `+Y`; `0f` looks from `-Z` behind the listener toward `+Z` front screen.
 * - `pitchRad`: vertical elevation angle in radians; negative values elevate above [targetY] looking down.
 */
data class OrbitCamera(
    val yawRad: Float,
    val pitchRad: Float,
    val distance: Float,
    val fovDeg: Float = 52f,
    val targetY: Float = 0.9f,
) {
    companion object {
        const val MIN_PITCH_DEG = -82f
        const val MAX_PITCH_DEG = -5f

        private const val DEG_TO_RAD = (PI / 180.0).toFloat()
        private const val TWO_PI = (PI * 2.0).toFloat()
        private const val PI_F = PI.toFloat()

        /**
         * Clamps [pitchRad] strictly inside `[-82°, -5°]` in radians to prevent gimbal inversion.
         */
        fun clampPitchRad(pitchRad: Float): Float {
            val minRad = MIN_PITCH_DEG * DEG_TO_RAD
            val maxRad = MAX_PITCH_DEG * DEG_TO_RAD
            if (!pitchRad.isFinite()) return (minRad + maxRad) * 0.5f
            return pitchRad.coerceIn(minRad, maxRad)
        }

        /**
         * Creates an [OrbitCamera] positioned for [preset] scaled to [dims].
         */
        fun fromPreset(preset: RoomCameraPreset, dims: RoomDimensions): OrbitCamera {
            val span = maxOf(dims.widthM, dims.depthM).coerceAtLeast(1f)
            return OrbitCamera(
                yawRad = wrapAngleRad(preset.yawDeg * DEG_TO_RAD),
                pitchRad = clampPitchRad(preset.pitchDeg * DEG_TO_RAD),
                distance = (span * preset.distanceScale).coerceAtLeast(1f),
                fovDeg = 54f,
                targetY = dims.heightM * 0.34f,
            )
        }

        /**
         * Smoothly interpolates [current] toward [target] using shortest-arc yaw wrapping.
         */
        fun dampToward(current: OrbitCamera, target: OrbitCamera, factor: Float): OrbitCamera {
            val t = if (factor.isFinite()) factor.coerceIn(0f, 1f) else 0f
            val dYaw = wrapAngleRad(target.yawRad - current.yawRad)
            return OrbitCamera(
                yawRad = wrapAngleRad(current.yawRad + dYaw * t),
                pitchRad = clampPitchRad(current.pitchRad + (target.pitchRad - current.pitchRad) * t),
                distance = current.distance + (target.distance - current.distance) * t,
                fovDeg = current.fovDeg + (target.fovDeg - current.fovDeg) * t,
                targetY = current.targetY + (target.targetY - current.targetY) * t,
            )
        }

        private fun wrapAngleRad(angle: Float): Float {
            if (!angle.isFinite()) return 0f
            var wrapped = angle % TWO_PI
            if (wrapped > PI_F) wrapped -= TWO_PI
            if (wrapped < -PI_F) wrapped += TWO_PI
            return wrapped
        }
    }
}

/**
 * Camera-facing quad from [Room3DMath.buildBoxMesh], shaded and depth-sorted back-to-front.
 */
data class ShadedQuad(
    val p0: Vec3,
    val p1: Vec3,
    val p2: Vec3,
    val p3: Vec3,
    val centerDepth: Float,
    val intensity: Float,
    val isFrontFace: Boolean,
)

/**
 * Pure-Kotlin 3D perspective projection, ray-floor unprojection, speaker mesh generation,
 * and acoustic-object mapping for the 3D Spatial Room Visualizer.
 */
object Room3DMath {
    private const val NEAR_PLANE_M = 0.2f
    private const val DEG_TO_RAD = (PI / 180.0).toFloat()
    private const val FLOOR_MARGIN_RATIO = 0.44f
    private const val MIN_ENERGY_DB = -96f
    private const val ENERGY_FLOOR_DB = -60f

    // Normalized upper-front-left key light direction vector (-X, +Y, +Z).
    private val KEY_LIGHT_DIR: Vec3 = normalizeVec(Vec3(-0.45f, 0.80f, 0.39f))

    private data class CameraBasis(
        val position: Vec3,
        val right: Vec3,
        val up: Vec3,
        val forward: Vec3,
    )

    private data class LocalBoxFace(
        val v0: Vec3,
        val v1: Vec3,
        val v2: Vec3,
        val v3: Vec3,
        val normal: Vec3,
        val isFrontFace: Boolean,
    )

    /**
     * Projects a 3D world-space [point] through [camera] onto a viewport of size
     * `[viewportWidth] x [viewportHeight]`.
     *
     * Returns `null` if the viewport is invalid, any coordinate is non-finite, or the point lies
     * behind the near clipping plane (`depth < 0.2f`).
     */
    fun project(
        point: Vec3,
        camera: OrbitCamera,
        viewportWidth: Float,
        viewportHeight: Float,
    ): ProjectedPoint? {
        if (!isValidViewport(viewportWidth, viewportHeight)) return null
        if (!point.isFinite() || !camera.isValid()) return null

        val basis = buildCameraBasis(camera)
        val dx = point.x - basis.position.x
        val dy = point.y - basis.position.y
        val dz = point.z - basis.position.z

        val camDepth = dx * basis.forward.x + dy * basis.forward.y + dz * basis.forward.z
        if (!camDepth.isFinite() || camDepth < NEAR_PLANE_M) return null

        val camX = dx * basis.right.x + dy * basis.right.y + dz * basis.right.z
        val camY = dx * basis.up.x + dy * basis.up.y + dz * basis.up.z

        val focalPx = computeFocalPx(camera.fovDeg, viewportWidth, viewportHeight) ?: return null
        val scale = focalPx / camDepth
        val screenX = viewportWidth * 0.5f + camX * scale
        val screenY = viewportHeight * 0.5f - camY * scale
        if (!screenX.isFinite() || !screenY.isFinite() || !scale.isFinite()) return null

        val visible = screenX in 0f..viewportWidth && screenY in 0f..viewportHeight
        return ProjectedPoint(
            screenX = screenX,
            screenY = screenY,
            depth = camDepth,
            scale = scale,
            visible = visible,
        )
    }

    /**
     * Intersects the camera ray through `([screenX], [screenY])` with the horizontal plane
     * `y = [floorY]` and maps the intersection `(worldX, worldZ)` into normalized `[-1f, 1f]`
     * room coordinates `(x, y)` where `x = +1` is Right and `y = +1` is Front.
     */
    fun unprojectFloorDrag(
        screenX: Float,
        screenY: Float,
        floorY: Float,
        camera: OrbitCamera,
        viewportWidth: Float,
        viewportHeight: Float,
        dims: RoomDimensions,
    ): Pair<Float, Float>? {
        if (!isValidViewport(viewportWidth, viewportHeight)) return null
        if (!screenX.isFinite() || !screenY.isFinite() || !floorY.isFinite()) return null
        if (!camera.isValid() || !dims.isValid()) return null

        val focalPx = computeFocalPx(camera.fovDeg, viewportWidth, viewportHeight) ?: return null
        val basis = buildCameraBasis(camera)

        val ndcX = (screenX - viewportWidth * 0.5f) / focalPx
        val ndcY = (viewportHeight * 0.5f - screenY) / focalPx

        val rayDirX = basis.forward.x + ndcX * basis.right.x + ndcY * basis.up.x
        val rayDirY = basis.forward.y + ndcX * basis.right.y + ndcY * basis.up.y
        val rayDirZ = basis.forward.z + ndcX * basis.right.z + ndcY * basis.up.z

        if (abs(rayDirY) < 1e-5f) return null
        val t = (floorY - basis.position.y) / rayDirY
        if (!t.isFinite() || t < NEAR_PLANE_M) return null

        val hitX = basis.position.x + t * rayDirX
        val hitZ = basis.position.z + t * rayDirZ

        val halfSpanX = FLOOR_MARGIN_RATIO * dims.widthM
        val halfSpanZ = FLOOR_MARGIN_RATIO * dims.depthM
        if (halfSpanX <= 0f || halfSpanZ <= 0f) return null

        val normX = (hitX / halfSpanX).coerceIn(-1f, 1f)
        val normY = (hitZ / halfSpanZ).coerceIn(-1f, 1f)
        return normX to normY
    }

    /**
     * Builds the 6 faces of an axis-aligned box of [size] centered at [center], rotates it around
     * `+Y` by [yawRad], culls back-facing quads relative to [camera], shades them with an
     * upper-front-left directional key light (`0.65f..1.0f`), marks `isFrontFace = true` on the
     * local `+Z` baffle face, and sorts the surviving quads back-to-front by `centerDepth`.
     */
    fun buildBoxMesh(
        center: Vec3,
        size: Vec3,
        yawRad: Float,
        camera: OrbitCamera,
    ): List<ShadedQuad> {
        if (!center.isFinite() || !size.isFinite() || !yawRad.isFinite() || !camera.isValid()) {
            return emptyList()
        }

        val hx = abs(size.x) * 0.5f
        val hy = abs(size.y) * 0.5f
        val hz = abs(size.z) * 0.5f

        val localFaces = listOf(
            // Local +Z front baffle
            LocalBoxFace(
                v0 = Vec3(-hx, -hy, hz),
                v1 = Vec3(hx, -hy, hz),
                v2 = Vec3(hx, hy, hz),
                v3 = Vec3(-hx, hy, hz),
                normal = Vec3(0f, 0f, 1f),
                isFrontFace = true,
            ),
            // Local -Z back
            LocalBoxFace(
                v0 = Vec3(hx, -hy, -hz),
                v1 = Vec3(-hx, -hy, -hz),
                v2 = Vec3(-hx, hy, -hz),
                v3 = Vec3(hx, hy, -hz),
                normal = Vec3(0f, 0f, -1f),
                isFrontFace = false,
            ),
            // Local +X right
            LocalBoxFace(
                v0 = Vec3(hx, -hy, hz),
                v1 = Vec3(hx, -hy, -hz),
                v2 = Vec3(hx, hy, -hz),
                v3 = Vec3(hx, hy, hz),
                normal = Vec3(1f, 0f, 0f),
                isFrontFace = false,
            ),
            // Local -X left
            LocalBoxFace(
                v0 = Vec3(-hx, -hy, -hz),
                v1 = Vec3(-hx, -hy, hz),
                v2 = Vec3(-hx, hy, hz),
                v3 = Vec3(-hx, hy, -hz),
                normal = Vec3(-1f, 0f, 0f),
                isFrontFace = false,
            ),
            // Local +Y top
            LocalBoxFace(
                v0 = Vec3(-hx, hy, hz),
                v1 = Vec3(hx, hy, hz),
                v2 = Vec3(hx, hy, -hz),
                v3 = Vec3(-hx, hy, -hz),
                normal = Vec3(0f, 1f, 0f),
                isFrontFace = false,
            ),
            // Local -Y bottom
            LocalBoxFace(
                v0 = Vec3(-hx, -hy, -hz),
                v1 = Vec3(hx, -hy, -hz),
                v2 = Vec3(hx, -hy, hz),
                v3 = Vec3(-hx, -hy, hz),
                normal = Vec3(0f, -1f, 0f),
                isFrontFace = false,
            ),
        )

        val basis = buildCameraBasis(camera)
        val sinY = sin(yawRad)
        val cosY = cos(yawRad)

        val result = ArrayList<ShadedQuad>(6)
        for (face in localFaces) {
            val worldNormal = rotateY(face.normal, sinY, cosY)
            val p0 = translate(rotateY(face.v0, sinY, cosY), center)
            val p1 = translate(rotateY(face.v1, sinY, cosY), center)
            val p2 = translate(rotateY(face.v2, sinY, cosY), center)
            val p3 = translate(rotateY(face.v3, sinY, cosY), center)

            val faceCenterX = (p0.x + p1.x + p2.x + p3.x) * 0.25f
            val faceCenterY = (p0.y + p1.y + p2.y + p3.y) * 0.25f
            val faceCenterZ = (p0.z + p1.z + p2.z + p3.z) * 0.25f

            val toCamX = basis.position.x - faceCenterX
            val toCamY = basis.position.y - faceCenterY
            val toCamZ = basis.position.z - faceCenterZ

            val facingDot = worldNormal.x * toCamX + worldNormal.y * toCamY + worldNormal.z * toCamZ
            if (facingDot <= 0f) continue

            val relX = faceCenterX - basis.position.x
            val relY = faceCenterY - basis.position.y
            val relZ = faceCenterZ - basis.position.z
            val centerDepth = relX * basis.forward.x + relY * basis.forward.y + relZ * basis.forward.z

            val nDotL = (
                worldNormal.x * KEY_LIGHT_DIR.x +
                    worldNormal.y * KEY_LIGHT_DIR.y +
                    worldNormal.z * KEY_LIGHT_DIR.z
                ).coerceIn(-1f, 1f)
            val intensity = (0.65f + 0.35f * ((nDotL + 1f) * 0.5f)).coerceIn(0.65f, 1.0f)

            result.add(
                ShadedQuad(
                    p0 = p0,
                    p1 = p1,
                    p2 = p2,
                    p3 = p3,
                    centerDepth = centerDepth,
                    intensity = intensity,
                    isFrontFace = face.isFrontFace,
                ),
            )
        }

        result.sortByDescending { it.centerDepth }
        return result
    }

    /**
     * Maps a tracked 2D [AcousticObjectEstimate] into a 3D [Room3DObjectPoint] within [dims].
     *
     * Horizontal coordinates map `[-1, 1]` across `±0.44f * widthM` (`X`) and `±0.44f * depthM` (`Z`).
     * Perceptual height `Y` is band-stratified and strictly clamped inside `[0.25f, dims.heightM * 0.90f]`.
     */
    fun mapAcousticObjectToRoom3D(
        obj: AcousticObjectEstimate,
        dims: RoomDimensions,
    ): Room3DObjectPoint {
        val safeW = if (dims.widthM.isFinite() && dims.widthM > 0f) dims.widthM else RoomDimensionPresets.STUDIO.widthM
        val safeD = if (dims.depthM.isFinite() && dims.depthM > 0f) dims.depthM else RoomDimensionPresets.STUDIO.depthM
        val safeH = if (dims.heightM.isFinite() && dims.heightM > 0.3f) dims.heightM else RoomDimensionPresets.STUDIO.heightM

        val normX = if (obj.x.isFinite()) obj.x.coerceIn(-1f, 1f) else 0f
        val normY = if (obj.y.isFinite()) obj.y.coerceIn(-1f, 1f) else 0f
        val safeEnergyDb = if (obj.energyDb.isFinite()) obj.energyDb.coerceIn(MIN_ENERGY_DB, 0f) else MIN_ENERGY_DB
        val safeConfidence = if (obj.confidence.isFinite()) obj.confidence.coerceIn(0f, 1f) else 0f
        val derivedSpread = ((1f - safeConfidence) * 0.45f + 0.15f).coerceIn(0f, 1f)

        val worldX = normX * FLOOR_MARGIN_RATIO * safeW
        val worldZ = normY * FLOOR_MARGIN_RATIO * safeD

        val energyNorm = ((safeEnergyDb - ENERGY_FLOOR_DB) / (0f - ENERGY_FLOOR_DB)).coerceIn(0f, 1f)
        val maxRoomY = maxOf(0.25f, safeH * 0.90f)

        val rawY = when (obj.band) {
            AcousticBand.LOW_MID -> lerp(0.30f, 0.65f, energyNorm)
            AcousticBand.VOCAL_MID -> lerp(1.10f, 1.35f, energyNorm)
            AcousticBand.PRESENCE -> lerp(1.30f, 1.85f, energyNorm)
            AcousticBand.AIR_FX -> lerp(1.85f, maxOf(1.85f, safeH * 0.85f), energyNorm)
            AcousticBand.TRANSIENT -> lerp(1.20f, maxOf(1.20f, safeH * 0.82f), energyNorm)
        }
        val worldY = rawY.coerceIn(0.25f, maxRoomY)

        val roomScale = (minOf(safeW, safeD) / 8.0f).coerceIn(0.65f, 1.45f)
        val radiusM = (0.16f + 0.18f * energyNorm + 0.14f * derivedSpread) * roomScale

        return Room3DObjectPoint(
            band = obj.band,
            position = Vec3(x = worldX, y = worldY, z = worldZ),
            radiusM = radiusM,
            energyDb = safeEnergyDb,
            spread = derivedSpread,
            active = obj.active,
        )
    }

    /**
     * Maps a canonical Dolby Atmos OAMD 3D object ([AtmosObjectState], ETSI TS 103 420)
     * into right-handed 3D listening-room coordinates inside [dims].
     *
     * - `obj.x` (`0f..1f`) -> Left Wall (`-widthM/2`) .. Right Wall (`+widthM/2`)
     * - `obj.y` (`0f..1f`) -> Front Screen Wall (`+depthM/2`) .. Back Wall (`-depthM/2`)
     * - `obj.z` (`-1f..+1f`) -> Floor (`0.15m`) through ear level (`earLevelY`) up to ceiling
     *   (`dims.heightM - 0.15m`), clamped inside `[0.15f, dims.heightM]`.
     */
    fun mapAtmosOamdToRoom3D(
        obj: AtmosObjectState,
        dims: RoomDimensions,
    ): Vec3 {
        val safeW = if (dims.widthM.isFinite() && dims.widthM > 0f) dims.widthM else RoomDimensionPresets.STUDIO.widthM
        val safeD = if (dims.depthM.isFinite() && dims.depthM > 0f) dims.depthM else RoomDimensionPresets.STUDIO.depthM
        val safeH = if (dims.heightM.isFinite() && dims.heightM > 0.3f) dims.heightM else RoomDimensionPresets.STUDIO.heightM

        val normX = if (obj.x.isFinite()) obj.x.coerceIn(0f, 1f) else 0.5f
        val normY = if (obj.y.isFinite()) obj.y.coerceIn(0f, 1f) else 0.5f
        val normZ = if (obj.z.isFinite()) obj.z.coerceIn(-1f, 1f) else 0f

        val worldX = (normX - 0.5f) * safeW
        val worldZ = (0.5f - normY) * safeD

        val earMax = maxOf(0.3f, safeH * 0.45f)
        val earLevelY = 1.15f.coerceIn(0.3f, earMax)
        val ceilingY = maxOf(earLevelY, safeH - 0.15f)
        val floorY = 0.15f
        val rawY = if (normZ >= 0f) {
            lerp(earLevelY, ceilingY, normZ)
        } else {
            lerp(earLevelY, floorY, -normZ)
        }
        val worldY = rawY.coerceIn(0.15f, maxOf(0.15f, safeH))

        return Vec3(x = worldX, y = worldY, z = worldZ)
    }

    /**
     * Returns realistic 3D listening-room speaker center coordinates for all 8 channels of [Speaker71].
     */
    fun speaker3DPositions(dims: RoomDimensions): Map<Speaker71, Vec3> {
        val sizes = speakerBoxSizes(dims)
        val earY = minOf(1.15f, dims.heightM * 0.38f)
        val centerY = minOf(0.42f, dims.heightM * 0.18f)

        return mapOf(
            Speaker71.FL to Vec3(-dims.widthM * 0.34f, sizes.getValue(Speaker71.FL).y * 0.5f, dims.depthM * 0.38f),
            Speaker71.FR to Vec3(dims.widthM * 0.34f, sizes.getValue(Speaker71.FR).y * 0.5f, dims.depthM * 0.38f),
            Speaker71.FC to Vec3(0f, centerY, dims.depthM * 0.41f),
            Speaker71.LFE to Vec3(dims.widthM * 0.21f, sizes.getValue(Speaker71.LFE).y * 0.5f, dims.depthM * 0.39f),
            Speaker71.SL to Vec3(-dims.widthM * 0.42f, earY, 0f),
            Speaker71.SR to Vec3(dims.widthM * 0.42f, earY, 0f),
            Speaker71.BL to Vec3(-dims.widthM * 0.31f, earY + 0.08f, -dims.depthM * 0.37f),
            Speaker71.BR to Vec3(dims.widthM * 0.31f, earY + 0.08f, -dims.depthM * 0.37f),
        )
    }

    /**
     * Returns physical speaker cabinet dimensions in meters `(width, height, depth)` per [Speaker71].
     */
    fun speakerBoxSizes(dims: RoomDimensions): Map<Speaker71, Vec3> {
        val scale = (minOf(dims.widthM, dims.depthM) / 8.0f).coerceIn(0.75f, 1.30f)
        val tower = Vec3(0.32f * scale, 1.15f * scale, 0.36f * scale)
        val centerBar = Vec3(0.76f * scale, 0.24f * scale, 0.28f * scale)
        val subwoofer = Vec3(0.46f * scale, 0.46f * scale, 0.46f * scale)
        val monitor = Vec3(0.24f * scale, 0.36f * scale, 0.26f * scale)

        return mapOf(
            Speaker71.FL to tower,
            Speaker71.FR to tower,
            Speaker71.FC to centerBar,
            Speaker71.LFE to subwoofer,
            Speaker71.SL to monitor,
            Speaker71.SR to monitor,
            Speaker71.BL to monitor,
            Speaker71.BR to monitor,
        )
    }

    /**
     * Returns the Y-axis rotation in radians that aims [speaker]'s local `+Z` front baffle toward `(0, 0, 0)`.
     */
    fun speakerYawRad(speaker: Speaker71): Float {
        var deg = speaker.azimuthDeg + 180f
        while (deg > 180f) deg -= 360f
        while (deg < -180f) deg += 360f
        return deg * DEG_TO_RAD
    }

    private fun buildCameraBasis(camera: OrbitCamera): CameraBasis {
        val clampedPitch = OrbitCamera.clampPitchRad(camera.pitchRad)
        val cosPitch = cos(clampedPitch)
        val sinPitch = sin(clampedPitch)
        val cosYaw = cos(camera.yawRad)
        val sinYaw = sin(camera.yawRad)

        val horiz = cosPitch * camera.distance
        val posX = -sinYaw * horiz
        val posY = camera.targetY - sinPitch * camera.distance
        val posZ = -cosYaw * horiz

        // Unit vector pointing from camera position toward (0, camera.targetY, 0).
        val forward = Vec3(
            x = sinYaw * cosPitch,
            y = sinPitch,
            z = cosYaw * cosPitch,
        )

        // worldUp x forward normalized; non-degenerate because pitch is clamped within [-82°, -5°].
        val right = Vec3(
            x = cosYaw,
            y = 0f,
            z = -sinYaw,
        )

        // forward x right gives camera-space +Y (screen up).
        val up = Vec3(
            x = forward.y * right.z - forward.z * right.y,
            y = forward.z * right.x - forward.x * right.z,
            z = forward.x * right.y - forward.y * right.x,
        )

        return CameraBasis(
            position = Vec3(posX, posY, posZ),
            right = right,
            up = up,
            forward = forward,
        )
    }

    private fun computeFocalPx(fovDeg: Float, viewportWidth: Float, viewportHeight: Float): Float? {
        if (!fovDeg.isFinite() || fovDeg <= 1f || fovDeg >= 175f) return null
        val halfFovRad = fovDeg * 0.5f * DEG_TO_RAD
        val halfTan = tan(halfFovRad)
        if (!halfTan.isFinite() || halfTan <= 1e-5f) return null
        return (minOf(viewportWidth, viewportHeight) * 0.5f) / halfTan
    }

    private fun isValidViewport(width: Float, height: Float): Boolean =
        width.isFinite() && height.isFinite() && width > 0f && height > 0f

    private fun Vec3.isFinite(): Boolean =
        x.isFinite() && y.isFinite() && z.isFinite()

    private fun OrbitCamera.isValid(): Boolean =
        yawRad.isFinite() && pitchRad.isFinite() && distance.isFinite() &&
            distance > 0f && fovDeg.isFinite() && targetY.isFinite()

    private fun RoomDimensions.isValid(): Boolean =
        widthM.isFinite() && depthM.isFinite() && heightM.isFinite() &&
            widthM > 0f && depthM > 0f && heightM > 0f

    private fun rotateY(v: Vec3, sinY: Float, cosY: Float): Vec3 =
        Vec3(
            x = v.x * cosY + v.z * sinY,
            y = v.y,
            z = -v.x * sinY + v.z * cosY,
        )

    private fun translate(v: Vec3, offset: Vec3): Vec3 =
        Vec3(x = v.x + offset.x, y = v.y + offset.y, z = v.z + offset.z)

    private fun normalizeVec(v: Vec3): Vec3 {
        val len = hypot(hypot(v.x, v.y), v.z)
        return if (len > 1e-6f) Vec3(v.x / len, v.y / len, v.z / len) else Vec3(0f, 1f, 0f)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
