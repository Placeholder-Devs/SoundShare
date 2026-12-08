package com.example.soundshare.devenv.experiments.hrtf

import com.example.soundshare.devenv.experiments.hrtf.dsp.Binaural71Engine
import com.example.soundshare.devenv.experiments.hrtf.io.HrirPackParser
import com.example.soundshare.devenv.experiments.hrtf.io.WavReader
import com.example.soundshare.devenv.experiments.hrtf.playback.MovingObjectTestSource
import com.example.soundshare.devenv.experiments.hrtf.playback.MovingObjectTone
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * End-to-end verification of:
 * 1. [MovingObjectTestSource] (`ORBIT_360`) -> [Binaural71Engine] -> `SpatialCentroidTracker`
 *    with the real `dev_hrir_dts_spacious_earbuds.wav` HRIR dataset.
 * 2. Per-channel mute and gain trim (`-24..+12 dB`) inside [Binaural71Engine] during 7.1 playback.
 */
class MovingObjectAndMixerVerificationTest {

    private val blockSize = 256
    private val sampleRate = 48_000

    @Test
    fun movingObjectOrbitRotatesThroughAllFourQuadrantsAndTracksHemispheres() {
        val pack = loadRealDtsPack()
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize).apply {
            setPack(pack)
            setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    lfeGainDb = -6f,
                ),
            )
        }

        val orbitSource = MovingObjectTestSource(
            initialTrajectory = ObjectTrajectory.ORBIT_360,
            initialTone = MovingObjectTone.PINK_PULSE,
            initialSpeed = 1.0f,
            basePeriodSeconds = 2.0f,
        )

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        val totalBlocks = (2.0f * sampleRate / blockSize).toInt() + 8
        var seenFL = false
        var seenFR = false
        var seenBR = false
        var seenBL = false

        var leftSideSamples = 0
        var leftSideDominantBlocks = 0
        var rightSideSamples = 0
        var rightSideDominantBlocks = 0
        var maxPeakDbFs = -120f

        for (b in 0 until totalBlocks) {
            val mask = orbitSource.readBlock(inputs, blockSize)
            val objPos = orbitSource.currentObjectPosition
            val telemetry = engine.processBlock(
                inputs = inputs,
                inputChannels = 8,
                outLeft = outL,
                outRight = outR,
                frameCount = blockSize,
                activeSpeakerMask = mask,
            )

            for (i in 0 until blockSize) {
                assertTrue("Non-finite L sample", outL[i].isFinite())
                assertTrue("Non-finite R sample", outR[i].isFinite())
            }
            if (telemetry.peakDbFs > maxPeakDbFs) {
                maxPeakDbFs = telemetry.peakDbFs
            }

            if (telemetry.trackedObject.active) {
                val tx = telemetry.trackedObject.x
                val ty = telemetry.trackedObject.y
                if (tx < -0.15f && ty > 0.15f) seenFL = true
                if (tx > 0.15f && ty > 0.15f) seenFR = true
                if (tx > 0.15f && ty < -0.15f) seenBR = true
                if (tx < -0.15f && ty < -0.15f) seenBL = true
            }

            // Evaluate ILD on clear lateral regions (avoiding exact front/back zero-crossing)
            if (objPos.x < -0.55f && telemetry.leftRmsDb > -50f) {
                leftSideSamples++
                if (telemetry.leftRmsDb > telemetry.rightRmsDb) leftSideDominantBlocks++
            } else if (objPos.x > 0.55f && telemetry.rightRmsDb > -50f) {
                rightSideSamples++
                if (telemetry.rightRmsDb > telemetry.leftRmsDb) rightSideDominantBlocks++
            }
        }

        assertTrue("Centroid must rotate through front-left quadrant", seenFL)
        assertTrue("Centroid must rotate through front-right quadrant", seenFR)
        assertTrue("Centroid must rotate through back-right quadrant", seenBR)
        assertTrue("Centroid must rotate through back-left quadrant", seenBL)
        assertTrue("Must observe left-half blocks ($leftSideSamples)", leftSideSamples >= 10)
        assertTrue("Must observe right-half blocks ($rightSideSamples)", rightSideSamples >= 10)
        assertTrue(
            "Left ear must dominate on left half ($leftSideDominantBlocks/$leftSideSamples)",
            leftSideDominantBlocks >= (leftSideSamples * 0.9).toInt(),
        )
        assertTrue(
            "Right ear must dominate on right half ($rightSideDominantBlocks/$rightSideSamples)",
            rightSideDominantBlocks >= (rightSideSamples * 0.9).toInt(),
        )
        assertTrue("Peak output must stay <= -0.9 dBFS (got $maxPeakDbFs)", maxPeakDbFs <= -0.9f)

        println(
            String.format(
                Locale.US,
                "MOVING_OBJ_PROOF | Quadrants=[FL=%s,FR=%s,BR=%s,BL=%s] | " +
                    "LeftDom=%d/%d | RightDom=%d/%d | MaxPeak=%.2f dBFS",
                seenFL,
                seenFR,
                seenBR,
                seenBL,
                leftSideDominantBlocks,
                leftSideSamples,
                rightSideDominantBlocks,
                rightSideSamples,
                maxPeakDbFs,
            ),
        )
    }

    @Test
    fun perChannelMuteAndSrBoostWorkDuringFull71Signal() {
        val pack = loadRealDtsPack()
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize).apply {
            setPack(pack)
        }
        val pink71 = Array(8) { ch ->
            generatePinkNoise(totalSamples = 12_288, amplitude = 0.08f, seed = 100L + ch)
        }

        // 1. Baseline flat 7.1
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
                mutedSpeakers = emptySet(),
                channelGainsDb = emptyMap(),
            ),
        )
        val flat = render71(engine, pink71)
        val flatIldDb = dbDiff(flat.leftRms, flat.rightRms)

        // 2. Mute SL + BL: check SL/BL meters collapse to -96 dBFS and Left ear RMS drops
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
                mutedSpeakers = setOf(Speaker71.SL, Speaker71.BL),
                channelGainsDb = emptyMap(),
            ),
        )
        val mutedLeftSurrounds = render71(engine, pink71)
        assertTrue(
            "Muted SL meter should be <= -90 dBFS (got ${mutedLeftSurrounds.lastChannelRmsDb[Speaker71.SL.channelIndex]})",
            mutedLeftSurrounds.lastChannelRmsDb[Speaker71.SL.channelIndex] <= -90f,
        )
        assertTrue(
            "Muted BL meter should be <= -90 dBFS (got ${mutedLeftSurrounds.lastChannelRmsDb[Speaker71.BL.channelIndex]})",
            mutedLeftSurrounds.lastChannelRmsDb[Speaker71.BL.channelIndex] <= -90f,
        )
        assertTrue(
            "Muting SL+BL must reduce Left Ear RMS (flat=${flat.leftRms}, muted=${mutedLeftSurrounds.leftRms})",
            mutedLeftSurrounds.leftRms < flat.leftRms * 0.92,
        )

        // Check isolated left-surround collapse when driving only SL+BL and muting SL+BL
        val surroundsOnly = Array(8) { ch ->
            if (ch == Speaker71.SL.channelIndex || ch == Speaker71.BL.channelIndex) pink71[ch] else FloatArray(pink71[0].size)
        }
        val slBlUnmuted = render71(
            engine.apply {
                setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f))
            },
            surroundsOnly,
        )
        val slBlMuted = render71(
            engine.apply {
                setParams(
                    BinauralParams(
                        mode = SpatialMode.NATIVE_71_BINAURAL,
                        headroomDb = 0f,
                        mutedSpeakers = setOf(Speaker71.SL, Speaker71.BL),
                    ),
                )
            },
            surroundsOnly,
        )
        val surroundDropDb = dbDiff(slBlUnmuted.leftRms, slBlMuted.leftRms)
        assertTrue("Muting SL+BL must collapse left-surround output by > 60 dB (actual=$surroundDropDb dB)", surroundDropDb > 60.0)

        // 3. Boost SR by +6 dB on full 7.1 signal -> SR meter rises ~6 dB and ILD shifts right
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
                mutedSpeakers = emptySet(),
                channelGainsDb = mapOf(Speaker71.SR to 6f),
            ),
        )
        val boostedSr = render71(engine, pink71)
        val srMeterDelta = boostedSr.lastChannelRmsDb[Speaker71.SR.channelIndex] -
            flat.lastChannelRmsDb[Speaker71.SR.channelIndex]
        val boostedIldDb = dbDiff(boostedSr.leftRms, boostedSr.rightRms)
        val ildRightShiftDb = flatIldDb - boostedIldDb

        assertTrue("SR +6 dB should raise SR meter by ~6 dB (got $srMeterDelta dB)", abs(srMeterDelta - 6.0f) <= 0.7f)
        assertTrue("SR +6 dB must raise Right Ear RMS", boostedSr.rightRms > flat.rightRms * 1.05)
        assertTrue("SR +6 dB must shift ILD toward Right ear (shift=$ildRightShiftDb dB)", ildRightShiftDb > 0.5)

        println(
            String.format(
                Locale.US,
                "MIXER_PROOF | SL+BL_mute_drop=%.2f dB | Flat_ILD=%.2f dB | SR+6_ILD=%.2f dB | RightShift=+%.2f dB | SR_meter_delta=+%.2f dB",
                surroundDropDb,
                flatIldDb,
                boostedIldDb,
                ildRightShiftDb,
                srMeterDelta,
            ),
        )
    }

    private data class Render71Result(
        val leftRms: Double,
        val rightRms: Double,
        val lastChannelRmsDb: FloatArray,
    )

    private fun render71(engine: Binaural71Engine, channels: Array<FloatArray>): Render71Result {
        engine.resetState()
        val totalSamples = channels[0].size
        val blocks = totalSamples / blockSize
        val blockInputs = Array(8) { FloatArray(blockSize) }
        val blockL = FloatArray(blockSize)
        val blockR = FloatArray(blockSize)
        val outL = FloatArray(blocks * blockSize)
        val outR = FloatArray(blocks * blockSize)
        var lastMeters = FloatArray(8) { -96f }

        for (b in 0 until blocks) {
            val off = b * blockSize
            for (ch in 0 until 8) {
                channels[ch].copyInto(blockInputs[ch], 0, off, off + blockSize)
            }
            val tel = engine.processBlock(blockInputs, 8, blockL, blockR, blockSize, 0xFF)
            blockL.copyInto(outL, off)
            blockR.copyInto(outR, off)
            lastMeters = tel.channelRmsDb.copyOf()
        }
        // Measure steady-state RMS after initial 15 ms smoother settle (skip first 4 blocks = ~21 ms)
        val steadyStart = minOf(4 * blockSize, outL.size / 2)
        return Render71Result(
            leftRms = rms(outL, steadyStart),
            rightRms = rms(outR, steadyStart),
            lastChannelRmsDb = lastMeters,
        )
    }

    private fun loadRealDtsPack(): HrirPack {
        val candidates = listOf(
            File("devenv/src/main/res/raw/dev_hrir_dts_spacious_earbuds.wav"),
            File("../devenv/src/main/res/raw/dev_hrir_dts_spacious_earbuds.wav"),
            File("devenv/DTSSoundUnbound-SpaciousEarbuds.wav"),
            File("../devenv/DTSSoundUnbound-SpaciousEarbuds.wav"),
        )
        val wavFile = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate dev_hrir_dts_spacious_earbuds.wav")
        val wav = WavReader.read(wavFile.readBytes())
        return HrirPackParser.parse(
            wav = wav,
            id = "bundled:dev_hrir_dts_spacious_earbuds",
            name = "DTS Sound Unbound — Spacious Earbuds",
            isBundled = true,
        )
    }

    private fun generatePinkNoise(totalSamples: Int, amplitude: Float, seed: Long): FloatArray {
        val rng = Random(seed)
        val out = FloatArray(totalSamples)
        var b0 = 0.0
        var b1 = 0.0
        var b2 = 0.0
        var b3 = 0.0
        var b4 = 0.0
        var b5 = 0.0
        var b6 = 0.0
        var hpPrevX = 0.0
        var hpPrevY = 0.0
        val hpAlpha = 0.984
        for (i in 0 until totalSamples) {
            val white = rng.nextDouble() * 2.0 - 1.0
            b0 = 0.99886 * b0 + white * 0.0555179
            b1 = 0.99332 * b1 + white * 0.0750759
            b2 = 0.96900 * b2 + white * 0.1538520
            b3 = 0.86650 * b3 + white * 0.3104856
            b4 = 0.55000 * b4 + white * 0.5329522
            b5 = -0.7616 * b5 - white * 0.0168980
            val pink = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362) * 0.12
            b6 = white * 0.115926
            val hp = (pink - hpPrevX) + hpAlpha * hpPrevY
            hpPrevX = pink
            hpPrevY = hp
            out[i] = hp.toFloat().coerceIn(-1f, 1f) * amplitude
        }
        return out
    }

    private fun rms(data: FloatArray, start: Int = 0): Double {
        if (start >= data.size) return 0.0
        var sum = 0.0
        for (i in start until data.size) {
            val v = data[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / (data.size - start))
    }

    private fun dbDiff(a: Double, b: Double): Double =
        20.0 * log10(a.coerceAtLeast(1e-12) / b.coerceAtLeast(1e-12))
}
