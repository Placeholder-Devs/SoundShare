package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.AcousticBand
import com.example.soundshare.devenv.experiments.hrtf.AcousticObjectEstimate
import com.example.soundshare.devenv.experiments.hrtf.AcousticRoomSnapshot
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * Real-time zero-allocation multi-band 7.1 acoustic object tracker.
 *
 * Consumes the 7x4 directional speaker band energy matrix produced by [PartitionedConvolver]'s
 * forward FFTs (no extra FFTs are performed) and estimates simultaneous spatial objects across
 * [AcousticBand.LOW_MID], [AcousticBand.VOCAL_MID], [AcousticBand.PRESENCE],
 * [AcousticBand.AIR_FX], and [AcousticBand.TRANSIENT] (half-wave rectified spectral flux).
 *
 * Call [analyzeBlock] inside the 256-sample DSP loop (zero heap allocations) and call
 * [captureSnapshot] only at telemetry emission rate (~15 Hz).
 */
class MultiBandObjectTracker(
    private val sampleRate: Int = 48_000,
    private val blockSize: Int = PartitionedConvolver.DEFAULT_BLOCK_SIZE,
    private val smoothingTimeSec: Float = DEFAULT_SMOOTHING_TIME_SEC,
) {
    private val bandEnergy = FloatArray(TOTAL_BANDS)
    private val bandEnergyDb = FloatArray(TOTAL_BANDS) { MIN_DB }
    private val bandSpread = FloatArray(TOTAL_BANDS)
    private val smoothedX = FloatArray(TOTAL_BANDS)
    private val smoothedY = FloatArray(TOTAL_BANDS)
    private val bandVelocity = FloatArray(TOTAL_BANDS)
    private val bandActive = BooleanArray(TOTAL_BANDS)
    private val hasActiveHistory = BooleanArray(TOTAL_BANDS)

    // Pre-allocated state for TRANSIENT half-wave rectified spectral flux across bins 4..171
    private val prevSpeakerWideEnergy = FloatArray(DIRECTIONAL_COUNT)
    private val speakerWideEma = FloatArray(DIRECTIONAL_COUNT)
    private val heldTransientFlux = FloatArray(DIRECTIONAL_COUNT)
    private val scratchSpeakerEnergies = FloatArray(DIRECTIONAL_COUNT)

    private var lastLfeRmsDb: Float = MIN_DB
    private var diffuseBedRatio: Float = 0f

    /**
     * Updates all 5 acoustic band estimates from [bandEnergyMatrix] (`[speakerIdx * 4 + bandIdx]`,
     * raw `sum(|X[k]|^2)` from [PartitionedConvolver]) with zero heap allocations.
     */
    fun analyzeBlock(
        bandEnergyMatrix: FloatArray,
        lfeRmsDb: Float,
        surroundFocus: Boolean,
        frameCount: Int = blockSize,
        fftSize: Int = blockSize * 2,
    ) {
        require(bandEnergyMatrix.size >= DIRECTIONAL_COUNT * SPECTRAL_BAND_COUNT) {
            "bandEnergyMatrix size (${bandEnergyMatrix.size}) must be >= ${DIRECTIONAL_COUNT * SPECTRAL_BAND_COUNT}"
        }
        lastLfeRmsDb = lfeRmsDb.coerceAtLeast(MIN_DB)

        val norm = if (fftSize > 0 && frameCount > 0) {
            2f / (fftSize.toFloat() * frameCount.toFloat())
        } else {
            0f
        }

        // 1. Update the 4 spectral bands directly from the 7x4 forward-FFT matrix
        for (b in 0 until SPECTRAL_BAND_COUNT) {
            var rawTotal = 0f
            for (s in 0 until DIRECTIONAL_COUNT) {
                val e = bandEnergyMatrix[s * SPECTRAL_BAND_COUNT + b] * norm
                scratchSpeakerEnergies[s] = e
                rawTotal += e
            }
            updateBandFromSpeakerEnergies(
                bandIdx = b,
                speakerEnergies = scratchSpeakerEnergies,
                rawTotal = rawTotal,
                surroundFocus = surroundFocus,
                frameCount = frameCount,
                forceSnapOnSpike = false,
            )
        }

        // 2. Update TRANSIENT band via half-wave rectified spectral flux across bins 4..171
        val fluxDecay = decayFactor(frameCount, TRANSIENT_DECAY_TIME_SEC)
        val emaAlpha = smoothingAlpha(frameCount, FLUX_BASELINE_TIME_SEC)
        var rawFluxTotal = 0f
        var prevHeldTotal = 0f
        var heldTotal = 0f

        for (s in 0 until DIRECTIONAL_COUNT) {
            val base = s * SPECTRAL_BAND_COUNT
            val currWide = (bandEnergyMatrix[base + 1] +
                bandEnergyMatrix[base + 2] +
                bandEnergyMatrix[base + 3]) * norm

            val baseline = maxOf(prevSpeakerWideEnergy[s], speakerWideEma[s] * FLUX_EMA_MARGIN)
            val rawFlux = (currWide - baseline).coerceAtLeast(0f)

            prevSpeakerWideEnergy[s] = currWide
            speakerWideEma[s] += emaAlpha * (currWide - speakerWideEma[s])

            val prevHeld = heldTransientFlux[s]
            prevHeldTotal += prevHeld
            val decayed = prevHeld * fluxDecay
            val held = if (rawFlux >= decayed) rawFlux else decayed
            heldTransientFlux[s] = held
            scratchSpeakerEnergies[s] = held
            heldTotal += held
            rawFluxTotal += rawFlux
        }

        val forceTransientSnap = rawFluxTotal > ACTIVE_ENERGY_THRESHOLD &&
            rawFluxTotal > prevHeldTotal * 0.5f
        updateBandFromSpeakerEnergies(
            bandIdx = TRANSIENT_INDEX,
            speakerEnergies = scratchSpeakerEnergies,
            rawTotal = heldTotal,
            surroundFocus = surroundFocus,
            frameCount = frameCount,
            forceSnapOnSpike = forceTransientSnap,
        )

        updateDiffuseBedRatio()
    }

    /**
     * Decays tracked estimates smoothly when no convolver FFT data is produced (e.g., BYPASS mode).
     * Performs zero heap allocations.
     */
    fun analyzeSilence(lfeRmsDb: Float = MIN_DB, frameCount: Int = blockSize) {
        lastLfeRmsDb = lfeRmsDb.coerceAtLeast(MIN_DB)
        val decay = 1f - smoothingAlpha(frameCount, smoothingTimeSec)
        val fluxDecay = decayFactor(frameCount, TRANSIENT_DECAY_TIME_SEC)
        for (s in 0 until DIRECTIONAL_COUNT) {
            prevSpeakerWideEnergy[s] = 0f
            speakerWideEma[s] *= fluxDecay
            heldTransientFlux[s] *= fluxDecay
        }
        for (b in 0 until TOTAL_BANDS) {
            bandEnergy[b] = 0f
            bandEnergyDb[b] = MIN_DB
            bandSpread[b] = 0f
            smoothedX[b] *= decay
            smoothedY[b] *= decay
            bandVelocity[b] *= decay
            bandActive[b] = false
            hasActiveHistory[b] = false
        }
        diffuseBedRatio = 0f
    }

    /**
     * Materializes an immutable [AcousticRoomSnapshot] from the latest tracked state.
     * Intended for telemetry emission (~15 Hz) or verification tests, not the 256-sample DSP loop.
     */
    fun captureSnapshot(): AcousticRoomSnapshot {
        val entries = AcousticBand.entries
        val objects = ArrayList<AcousticObjectEstimate>(TOTAL_BANDS)
        for (b in 0 until TOTAL_BANDS) {
            val x = smoothedX[b]
            val y = smoothedY[b]
            val az = if (hypot(x, y) > 1e-4f) {
                Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
            } else {
                0f
            }
            objects.add(
                AcousticObjectEstimate(
                    band = entries[b],
                    x = x,
                    y = y,
                    azimuthDeg = az,
                    energyDb = bandEnergyDb[b],
                    spread = bandSpread[b],
                    velocity = bandVelocity[b],
                    active = bandActive[b],
                ),
            )
        }
        return AcousticRoomSnapshot(
            objects = objects,
            lfeEnergyDb = lastLfeRmsDb,
            diffuseBedRatio = diffuseBedRatio,
        )
    }

    fun reset() {
        bandEnergy.fill(0f)
        bandEnergyDb.fill(MIN_DB)
        bandSpread.fill(0f)
        smoothedX.fill(0f)
        smoothedY.fill(0f)
        bandVelocity.fill(0f)
        bandActive.fill(false)
        hasActiveHistory.fill(false)
        prevSpeakerWideEnergy.fill(0f)
        speakerWideEma.fill(0f)
        heldTransientFlux.fill(0f)
        scratchSpeakerEnergies.fill(0f)
        lastLfeRmsDb = MIN_DB
        diffuseBedRatio = 0f
    }

    private fun updateBandFromSpeakerEnergies(
        bandIdx: Int,
        speakerEnergies: FloatArray,
        rawTotal: Float,
        surroundFocus: Boolean,
        frameCount: Int,
        forceSnapOnSpike: Boolean,
    ) {
        bandEnergy[bandIdx] = rawTotal
        val db = if (rawTotal <= MIN_ENERGY) {
            MIN_DB
        } else {
            (10.0 * log10(rawTotal.toDouble())).toFloat().coerceAtLeast(MIN_DB)
        }
        bandEnergyDb[bandIdx] = db

        var weightedTotal = 0f
        var vx = 0f
        var vy = 0f
        for (s in 0 until DIRECTIONAL_COUNT) {
            val w = if (surroundFocus && IS_FRONT_SPEAKER[s]) SURROUND_FOCUS_FRONT_WEIGHT else 1f
            val e = speakerEnergies[s] * w
            weightedTotal += e
            vx += e * DIR_X[s]
            vy += e * DIR_Y[s]
        }

        val alpha = smoothingAlpha(frameCount, smoothingTimeSec)
        if (db > ACTIVE_DB_THRESHOLD && weightedTotal > 0f) {
            val rawX = (vx / weightedTotal).coerceIn(-1f, 1f)
            val rawY = (vy / weightedTotal).coerceIn(-1f, 1f)
            val r = hypot(rawX, rawY).coerceIn(0f, 1f)
            bandSpread[bandIdx] = (1f - r).coerceIn(0f, 1f)
            bandActive[bandIdx] = true

            if (!hasActiveHistory[bandIdx] || forceSnapOnSpike) {
                smoothedX[bandIdx] = rawX
                smoothedY[bandIdx] = rawY
                if (!hasActiveHistory[bandIdx]) {
                    bandVelocity[bandIdx] = 0f
                }
                hasActiveHistory[bandIdx] = true
            } else {
                val prevX = smoothedX[bandIdx]
                val prevY = smoothedY[bandIdx]
                val nextX = prevX + alpha * (rawX - prevX)
                val nextY = prevY + alpha * (rawY - prevY)
                smoothedX[bandIdx] = nextX
                smoothedY[bandIdx] = nextY

                val dt = if (frameCount > 0 && sampleRate > 0) {
                    frameCount.toFloat() / sampleRate.toFloat()
                } else {
                    0f
                }
                val instVel = if (dt > 0f) {
                    (hypot(nextX - prevX, nextY - prevY) / dt).coerceIn(0f, MAX_VELOCITY)
                } else {
                    0f
                }
                bandVelocity[bandIdx] += alpha * (instVel - bandVelocity[bandIdx])
            }
        } else {
            val decay = 1f - alpha
            smoothedX[bandIdx] *= decay
            smoothedY[bandIdx] *= decay
            bandVelocity[bandIdx] *= decay
            bandSpread[bandIdx] = 0f
            bandActive[bandIdx] = false
            hasActiveHistory[bandIdx] = false
        }
    }

    private fun updateDiffuseBedRatio() {
        var sumWeightedSpread = 0f
        var sumActiveEnergy = 0f
        for (b in 0 until SPECTRAL_BAND_COUNT) {
            if (bandActive[b]) {
                sumWeightedSpread += bandSpread[b] * bandEnergy[b]
                sumActiveEnergy += bandEnergy[b]
            }
        }
        diffuseBedRatio = if (sumActiveEnergy > 0f) {
            (sumWeightedSpread / sumActiveEnergy).coerceIn(0f, 1f)
        } else if (bandActive[TRANSIENT_INDEX]) {
            bandSpread[TRANSIENT_INDEX].coerceIn(0f, 1f)
        } else {
            0f
        }
    }

    private fun smoothingAlpha(frameCount: Int, tauSec: Float): Float {
        if (frameCount <= 0 || sampleRate <= 0 || tauSec <= 0f) return 1f
        val dt = frameCount.toDouble() / sampleRate.toDouble()
        return (1.0 - exp(-dt / tauSec.toDouble())).toFloat().coerceIn(0f, 1f)
    }

    private fun decayFactor(frameCount: Int, tauSec: Float): Float {
        if (frameCount <= 0 || sampleRate <= 0 || tauSec <= 0f) return 0f
        val dt = frameCount.toDouble() / sampleRate.toDouble()
        return exp(-dt / tauSec.toDouble()).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        const val MIN_DB = -96f
        const val ACTIVE_DB_THRESHOLD = -55f
        private const val DIRECTIONAL_COUNT = 7
        private const val SPECTRAL_BAND_COUNT = 4
        private const val TRANSIENT_INDEX = 4
        private const val TOTAL_BANDS = 5
        private const val DEFAULT_SMOOTHING_TIME_SEC = 0.045f
        private const val TRANSIENT_DECAY_TIME_SEC = 0.025f
        private const val FLUX_BASELINE_TIME_SEC = 0.030f
        private const val FLUX_EMA_MARGIN = 1.15f
        private const val SURROUND_FOCUS_FRONT_WEIGHT = 0.25f
        private const val MAX_VELOCITY = 20f

        private val MIN_ENERGY = 10.0.pow(MIN_DB / 10.0).toFloat()
        private val ACTIVE_ENERGY_THRESHOLD = 10.0.pow(ACTIVE_DB_THRESHOLD / 10.0).toFloat()

        private val DIR_X = FloatArray(DIRECTIONAL_COUNT) { idx ->
            val rad = Math.toRadians(Speaker71.DIRECTIONAL[idx].azimuthDeg.toDouble())
            sin(rad).toFloat()
        }

        private val DIR_Y = FloatArray(DIRECTIONAL_COUNT) { idx ->
            val rad = Math.toRadians(Speaker71.DIRECTIONAL[idx].azimuthDeg.toDouble())
            cos(rad).toFloat()
        }

        private val IS_FRONT_SPEAKER = BooleanArray(DIRECTIONAL_COUNT) { idx ->
            when (Speaker71.DIRECTIONAL[idx]) {
                Speaker71.FL, Speaker71.FR, Speaker71.FC -> true
                else -> false
            }
        }
    }
}
