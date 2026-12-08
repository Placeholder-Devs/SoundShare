package com.example.soundshare.devenv.experiments.hrtf.io

import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin

/**
 * Deterministic built-in fallback [HrirPack] modeled with Woodworth spherical-head ITD,
 * frequency-dependent head-shadowing on the contralateral ear, and front/side/rear pinna cues
 * at 48,000 Hz.
 */
object SyntheticHrirGenerator {
    const val PRESET_ID: String = "builtin:synthetic"
    const val PRESET_NAME: String = "Synthetic Spherical Head (Fallback)"
    const val SAMPLE_RATE: Int = 48_000
    const val IMPULSE_LENGTH: Int = 128

    private const val HEAD_RADIUS_M = 0.0875
    private const val SPEED_OF_SOUND_MS = 343.0
    private const val MAX_ILD_DB = 8.5
    private const val BASE_ONSET_SAMPLE = 8

    fun generate(
        id: String = PRESET_ID,
        name: String = PRESET_NAME,
    ): HrirPack {
        val leftFilters = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)
        val rightFilters = LinkedHashMap<Speaker71, FloatArray>(Speaker71.DIRECTIONAL.size)

        for (speaker in Speaker71.DIRECTIONAL) {
            val (l, r) = buildSpeakerPair(speaker.azimuthDeg)
            leftFilters[speaker] = l
            rightFilters[speaker] = r
        }

        HrirPackParser.normalizeLoudnessInPlace(leftFilters, rightFilters)

        return HrirPack(
            id = id,
            name = name,
            sampleRate = SAMPLE_RATE,
            originalSampleRate = SAMPLE_RATE,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = IMPULSE_LENGTH,
            isBundled = true,
            leftEarFilters = leftFilters,
            rightEarFilters = rightFilters,
        )
    }

    private fun buildSpeakerPair(azimuthDeg: Float): Pair<FloatArray, FloatArray> {
        val azRad = azimuthDeg * PI / 180.0
        val lateral = sin(azRad).coerceIn(-1.0, 1.0)
        val absLateral = abs(lateral)
        val frontBackCos = kotlin.math.cos(azRad) // +1 = front, 0 = side, -1 = rear

        // Woodworth ITD in samples at 48 kHz (up to ~32 samples at ±90°).
        val itdSeconds = HEAD_RADIUS_M / SPEED_OF_SOUND_MS * (asin(absLateral) + absLateral)
        val itdSamples = itdSeconds * SAMPLE_RATE.toDouble()
        val contraAttenuation = 10.0.pow(-(MAX_ILD_DB * absLateral) / 20.0).toFloat()

        // Ipsilateral ear: direct arrival + front/back pinna reflection cues so FL != BL.
        val ipsi = FloatArray(IMPULSE_LENGTH)
        ipsi[BASE_ONSET_SAMPLE] = 1.0f
        when {
            frontBackCos > 0.2 -> {
                // Front pinna bounce (+0.125 ms) + mild early chest bounce (+0.35 ms)
                ipsi[BASE_ONSET_SAMPLE + 6] += 0.22f
                ipsi[BASE_ONSET_SAMPLE + 17] += 0.08f
            }
            frontBackCos < -0.2 -> {
                // Rear pinna shadowing + concha notch (~2 kHz cancellation reflection)
                ipsi[BASE_ONSET_SAMPLE] = 0.78f
                ipsi[BASE_ONSET_SAMPLE + 5] -= 0.34f
                ipsi[BASE_ONSET_SAMPLE + 11] += 0.24f
                ipsi[BASE_ONSET_SAMPLE + 20] -= 0.10f
                applyLowPassInPlace(ipsi, coeff = 0.32f)
            }
            else -> {
                // Side (±90°): crisp arrival with subtle pinna notch
                ipsi[BASE_ONSET_SAMPLE + 4] -= 0.16f
                ipsi[BASE_ONSET_SAMPLE + 10] += 0.12f
                applyLowPassInPlace(ipsi, coeff = 0.14f)
            }
        }

        // Contralateral ear: delayed by Woodworth ITD, attenuated by head shadow, and low-passed.
        val contra = FloatArray(IMPULSE_LENGTH)
        val delayedPos = BASE_ONSET_SAMPLE.toDouble() + itdSamples
        addFractionalTap(contra, delayedPos, contraAttenuation)
        if (frontBackCos < -0.2) {
            addFractionalTap(contra, delayedPos + 7.0, -0.25f * contraAttenuation)
        } else {
            addFractionalTap(contra, delayedPos + 8.0, 0.12f * contraAttenuation)
        }
        val shadowCoeff = (0.18 + 0.42 * absLateral).toFloat()
        applyLowPassInPlace(contra, coeff = shadowCoeff)

        return when {
            abs(azimuthDeg) < 1e-3f -> ipsi to ipsi.copyOf() // Center is strictly balanced L == R.
            lateral < 0.0 -> ipsi to contra                  // Left-side speaker: Left ear is ipsilateral.
            else -> contra to ipsi                           // Right-side speaker: Right ear is ipsilateral.
        }
    }

    private fun addFractionalTap(buffer: FloatArray, position: Double, amplitude: Float) {
        val idx0 = floor(position).toInt()
        val frac = (position - idx0).toFloat()
        if (idx0 in buffer.indices) {
            buffer[idx0] += amplitude * (1f - frac)
        }
        if (idx0 + 1 in buffer.indices) {
            buffer[idx0 + 1] += amplitude * frac
        }
    }

    private fun applyLowPassInPlace(buffer: FloatArray, coeff: Float) {
        var state = 0f
        val oneMinus = 1f - coeff
        for (i in buffer.indices) {
            state = oneMinus * buffer[i] + coeff * state
            buffer[i] = state
        }
    }
}
