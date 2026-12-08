package com.example.soundshare.ui.binaural.room3d

import com.example.soundshare.ui.binaural.AcousticBand
import com.example.soundshare.ui.binaural.HrirPresetInfo
import com.example.soundshare.ui.binaural.RoomDimensions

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

/**
 * Standard room dimension presets complementing [RoomDimensions] from `BinauralUiState.kt`.
 */
object RoomDimensionPresets {
    val ANECHOIC = RoomDimensions(widthM = 4.5f, depthM = 5.0f, heightM = 2.8f)
    val STUDIO = RoomDimensions(widthM = 8.0f, depthM = 9.0f, heightM = 3.2f)
    val SPACIOUS = RoomDimensions(widthM = 12.0f, depthM = 14.0f, heightM = 3.8f)

    fun forPreset(preset: HrirPresetInfo?): RoomDimensions {
        if (preset == null) return STUDIO
        val tailMs = if (preset.sampleRate > 0) {
            preset.impulseLength * 1000f / preset.sampleRate.toFloat()
        } else {
            50f
        }
        return when {
            preset.id.contains("oal", ignoreCase = true) || tailMs < 15f -> ANECHOIC
            preset.id.contains("dts", ignoreCase = true) ||
                preset.id.contains("spacious", ignoreCase = true) -> SPACIOUS
            preset.id.contains("atmos", ignoreCase = true) || tailMs <= 120f -> STUDIO
            else -> SPACIOUS
        }
    }
}

data class Room3DObjectPoint(
    val band: AcousticBand,
    val position: Vec3,
    val radiusM: Float,
    val energyDb: Float,
    val spread: Float,
    val active: Boolean,
)
