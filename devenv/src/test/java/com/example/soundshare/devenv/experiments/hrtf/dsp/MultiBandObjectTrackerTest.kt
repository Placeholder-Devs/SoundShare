package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.AcousticBand
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random

class MultiBandObjectTrackerTest {

    @Test
    fun tracksSimultaneousVocalAtCenterAndAirFxAtSideLeftInBinaural71Engine() {
        val sampleRate = 48_000
        val blockSize = 256
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize)
        engine.setPack(createIdentity71Pack())
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f))

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        var sampleCursor = 0
        repeat(16) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            val fcBuf = inputs[Speaker71.FC.channelIndex]
            val slBuf = inputs[Speaker71.SL.channelIndex]
            for (i in 0 until blockSize) {
                val n = sampleCursor + i
                fcBuf[i] = 0.45f * sin(2.0 * PI * 1000.0 * n / sampleRate).toFloat()
                slBuf[i] = 0.45f * sin(2.0 * PI * 8000.0 * n / sampleRate).toFloat()
            }
            sampleCursor += blockSize
            engine.processBlock(inputs, 8, outL, outR, blockSize)
        }

        val snapshot = engine.captureRoomSnapshot()
        val vocal = snapshot.objects.first { it.band == AcousticBand.VOCAL_MID }
        val airFx = snapshot.objects.first { it.band == AcousticBand.AIR_FX }

        assertTrue("VOCAL_MID should be active", vocal.active)
        assertTrue("VOCAL_MID azimuth (${vocal.azimuthDeg}) should lock near FC (|az| < 15)", abs(vocal.azimuthDeg) < 15f)
        assertTrue("VOCAL_MID spread (${vocal.spread}) should be tight (< 0.25)", vocal.spread < 0.25f)

        assertTrue("AIR_FX should be active", airFx.active)
        assertTrue(
            "AIR_FX azimuth (${airFx.azimuthDeg}) should lock near SL (-90 ± 20)",
            abs(airFx.azimuthDeg - (-90f)) <= 20f,
        )
        assertTrue("AIR_FX spread (${airFx.spread}) should be tight (< 0.25)", airFx.spread < 0.25f)
    }

    @Test
    fun classifiesEqualUncorrelated7SpeakerNoiseAsDiffuseBed() {
        val sampleRate = 48_000
        val blockSize = 256
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize)
        engine.setPack(createIdentity71Pack())
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f))

        val rng = Random(2026)
        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        repeat(24) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            for (sp in Speaker71.DIRECTIONAL) {
                val buf = inputs[sp.channelIndex]
                for (i in 0 until blockSize) {
                    buf[i] = (rng.nextFloat() * 2f - 1f) * 0.35f
                }
            }
            engine.processBlock(inputs, 8, outL, outR, blockSize)
        }

        val snapshot = engine.captureRoomSnapshot()
        val activeSpectral = snapshot.objects.filter {
            it.band != AcousticBand.TRANSIENT && it.active
        }
        assertTrue("Expected active spectral bands for 7-speaker white noise", activeSpectral.size >= 3)
        for (obj in activeSpectral) {
            assertTrue(
                "Expected diffuse spread > 0.7f for ${obj.band}, got ${obj.spread}",
                obj.spread > 0.7f,
            )
        }
        assertTrue(
            "Expected diffuseBedRatio > 0.7f, got ${snapshot.diffuseBedRatio}",
            snapshot.diffuseBedRatio > 0.7f,
        )
    }

    @Test
    fun transientDetectsBackRightImpulseOverSteadyFrontBed() {
        val sampleRate = 48_000
        val blockSize = 256
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize)
        engine.setPack(createIdentity71Pack())
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f))

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)
        var sampleCursor = 0

        // Run steady FL + FR bed long enough for turn-on transient to decay
        repeat(35) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            val flBuf = inputs[Speaker71.FL.channelIndex]
            val frBuf = inputs[Speaker71.FR.channelIndex]
            for (i in 0 until blockSize) {
                val n = sampleCursor + i
                val s = 0.25f * sin(2.0 * PI * 440.0 * n / sampleRate).toFloat()
                flBuf[i] = s
                frBuf[i] = s
            }
            sampleCursor += blockSize
            engine.processBlock(inputs, 8, outL, outR, blockSize)
        }

        // Inject sudden localized burst on BR
        for (ch in 0 until 8) inputs[ch].fill(0f)
        val flBuf = inputs[Speaker71.FL.channelIndex]
        val frBuf = inputs[Speaker71.FR.channelIndex]
        val brBuf = inputs[Speaker71.BR.channelIndex]
        for (i in 0 until blockSize) {
            val n = sampleCursor + i
            val bed = 0.25f * sin(2.0 * PI * 440.0 * n / sampleRate).toFloat()
            flBuf[i] = bed
            frBuf[i] = bed
            brBuf[i] = 0.65f * sin(2.0 * PI * 3200.0 * n / sampleRate).toFloat()
        }
        engine.processBlock(inputs, 8, outL, outR, blockSize)

        val snapshot = engine.captureRoomSnapshot()
        val transientObj = snapshot.objects.first { it.band == AcousticBand.TRANSIENT }
        assertTrue("TRANSIENT should be active on BR burst", transientObj.active)
        assertTrue("TRANSIENT x (${transientObj.x}) should be > 0 (right)", transientObj.x > 0f)
        assertTrue("TRANSIENT y (${transientObj.y}) should be < 0 (back)", transientObj.y < 0f)
    }

    @Test
    fun surroundFocusEmphasizesSideSurroundOverCenterAndResetClearsState() {
        val sampleRate = 48_000
        val blockSize = 256
        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize)
        engine.setPack(createIdentity71Pack())

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        fun runMixedBlocks(surroundFocus: Boolean): Float {
            engine.resetState()
            engine.setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    surroundFocus = surroundFocus,
                ),
            )
            var cursor = 0
            repeat(15) {
                for (ch in 0 until 8) inputs[ch].fill(0f)
                val fcBuf = inputs[Speaker71.FC.channelIndex]
                val slBuf = inputs[Speaker71.SL.channelIndex]
                for (i in 0 until blockSize) {
                    val n = cursor + i
                    val tone = sin(2.0 * PI * 1000.0 * n / sampleRate).toFloat()
                    fcBuf[i] = 0.50f * tone
                    slBuf[i] = 0.35f * tone
                }
                cursor += blockSize
                engine.processBlock(inputs, 8, outL, outR, blockSize)
            }
            return engine.captureRoomSnapshot().objects.first { it.band == AcousticBand.VOCAL_MID }.x
        }

        val normalX = runMixedBlocks(surroundFocus = false)
        val focusedX = runMixedBlocks(surroundFocus = true)
        assertTrue(
            "surroundFocus should pull vocal centroid toward SL (focusedX=$focusedX < normalX=$normalX)",
            focusedX < normalX - 0.25f,
        )

        engine.resetState()
        val resetSnap = engine.captureRoomSnapshot()
        assertEquals(0f, resetSnap.diffuseBedRatio, 0f)
        assertEquals(-96f, resetSnap.lfeEnergyDb, 0f)
        for (obj in resetSnap.objects) {
            assertFalse("${obj.band} should be inactive after resetState()", obj.active)
            assertEquals(-96f, obj.energyDb, 0f)
        }
    }

    @Test
    fun convolverBandEnergyMatrixTapMatchesCopyMethod() {
        val convolver = PartitionedConvolver(blockSize = 256)
        convolver.loadPack(createIdentity71Pack())

        val inputs = Array(8) { FloatArray(256) }
        for (i in 0 until 256) {
            inputs[Speaker71.FC.channelIndex][i] = 0.5f * sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat()
        }
        val outL = FloatArray(256)
        val outR = FloatArray(256)
        convolver.processBlock(inputs, outL, outR, 256)

        val copied = FloatArray(28)
        convolver.copyBandEnergiesInto(copied)
        for (i in copied.indices) {
            assertEquals(convolver.bandEnergyMatrix[i], copied[i], 0f)
        }

        val fcIdx = Speaker71.DIRECTIONAL.indexOf(Speaker71.FC)
        val fcVocalEnergy = copied[fcIdx * PartitionedConvolver.BAND_COUNT + 1]
        val fcAirEnergy = copied[fcIdx * PartitionedConvolver.BAND_COUNT + 3]
        assertTrue("1 kHz tone at FC should concentrate energy in VOCAL_MID ($fcVocalEnergy vs $fcAirEnergy)", fcVocalEnergy > fcAirEnergy * 100f)
    }

    private fun createIdentity71Pack(): HrirPack {
        val left = Speaker71.DIRECTIONAL.associateWith { FloatArray(64).apply { this[0] = 1f } }
        val right = Speaker71.DIRECTIONAL.associateWith { FloatArray(64).apply { this[0] = 1f } }
        return HrirPack(
            id = "test-identity-71",
            name = "Identity 7.1",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 64,
            isBundled = true,
            leftEarFilters = left,
            rightEarFilters = right,
        )
    }
}
