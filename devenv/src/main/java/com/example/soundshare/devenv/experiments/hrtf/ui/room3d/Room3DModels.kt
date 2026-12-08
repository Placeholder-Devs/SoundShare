package com.example.soundshare.devenv.experiments.hrtf.ui.room3d

import com.example.soundshare.devenv.experiments.hrtf.AcousticBand
import com.example.soundshare.devenv.experiments.hrtf.HrirPack

/**
 * Right-handed 3D listening-room coordinate in meters:
 * - `x`: Left (`-`) / Right (`+`)
 * - `y`: Floor (`0`) / Ceiling (`+`)
 * - `z`: Rear (`-`) / Front (`+`)
 */
data class Vec3(
    val x: Float = 0f,
    val y: Float = 0f,
    val z: Float = 0f,
)

enum class RoomSizeOverride(val label: String, val scaleFactor: Float) {
    AUTO("Auto", 1.0f),
    COMPACT("Compact", 0.72f),
    STUDIO("Studio", 1.0f),
    HALL("Spacious", 1.35f),
}

data class RoomDimensions(
    val widthM: Float,
    val depthM: Float,
    val heightM: Float,
) {
    companion object {
        val ANECHOIC = RoomDimensions(widthM = 4.5f, depthM = 5.0f, heightM = 2.8f)
        val STUDIO = RoomDimensions(widthM = 8.0f, depthM = 9.0f, heightM = 3.2f)
        val SPACIOUS = RoomDimensions(widthM = 12.0f, depthM = 14.0f, heightM = 3.8f)

        /**
         * Derives perceived virtual room dimensions from the active [HrirPack]'s impulse tail
         * duration (plus optional [override] sizing).
         */
        fun forPack(
            pack: HrirPack?,
            override: RoomSizeOverride = RoomSizeOverride.AUTO,
        ): RoomDimensions {
            val base = when {
                pack == null -> STUDIO
                override != RoomSizeOverride.AUTO -> when (override) {
                    RoomSizeOverride.COMPACT -> ANECHOIC
                    RoomSizeOverride.STUDIO -> STUDIO
                    RoomSizeOverride.HALL -> SPACIOUS
                    RoomSizeOverride.AUTO -> STUDIO
                }
                else -> {
                    val tailMs = if (pack.sampleRate > 0) {
                        pack.impulseLength * 1000f / pack.sampleRate.toFloat()
                    } else {
                        50f
                    }
                    when {
                        pack.id.contains("oal_dflt", ignoreCase = true) || tailMs < 15f -> ANECHOIC
                        pack.id.contains("dts", ignoreCase = true) ||
                            pack.id.contains("spacious", ignoreCase = true) -> SPACIOUS
                        pack.id.contains("atmos", ignoreCase = true) || tailMs <= 120f -> STUDIO
                        else -> SPACIOUS
                    }
                }
            }
            return base
        }
    }
}

enum class RoomCameraPreset(
    val label: String,
    val yawDeg: Float,
    val pitchDeg: Float,
    val distanceScale: Float,
) {
    PERSPECTIVE_ISO("Iso", yawDeg = 35f, pitchDeg = -25f, distanceScale = 0.86f),
    BEHIND_LISTENER("Listener", yawDeg = 0f, pitchDeg = -18f, distanceScale = 0.80f),
    TOP_DOWN("Top", yawDeg = 0f, pitchDeg = -78f, distanceScale = 1.00f),
    FRONT_STAGE("Stage", yawDeg = 180f, pitchDeg = -22f, distanceScale = 0.88f),
}

data class Room3DHudOptions(
    val showChannelActivity: Boolean = true,
    val showChannelLevels: Boolean = false,
    val showSpeakerLabels: Boolean = false,
    val showRoomDimensions: Boolean = false,
    val showTrails: Boolean = true,
    val showFloorGuides: Boolean = true,
    val showFrontScreen: Boolean = true,
    val showHeightStems: Boolean = false,
    val showObjectIds: Boolean = false,
    val showBedVsObjects: Boolean = true,
)

data class Room3DObjectPoint(
    val band: AcousticBand,
    val position: Vec3,
    val radiusM: Float,
    val energyDb: Float,
    val spread: Float,
    val active: Boolean,
)
