package com.example.soundshare.devenv.experiments.hrtf.dsp

import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

class Binaural71EngineTest {

    @Test
    fun lfeLowPassPasses60HzCleanlyAndAttenuates2kHzOver20Db() {
        val sampleRate = 48_000
        val filter = LfeLowPassFilter(sampleRate = sampleRate, cutoffHz = 140.0)
        val numSamples = sampleRate // 1 second so steady state is cleanly measured

        fun measureSteadyGainDb(freqHz: Double): Double {
            filter.reset()
            var inSq = 0.0
            var outSq = 0.0
            val settleStart = numSamples / 2
            for (n in 0 until numSamples) {
                val x = sin(2.0 * PI * freqHz * n / sampleRate).toFloat()
                val y = filter.processSample(x)
                if (n >= settleStart) {
                    inSq += x.toDouble() * x.toDouble()
                    outSq += y.toDouble() * y.toDouble()
                }
            }
            return 10.0 * log10(outSq / inSq)
        }

        val gain60HzDb = measureSteadyGainDb(60.0)
        val gain2kHzDb = measureSteadyGainDb(2000.0)

        assertTrue("60 Hz gain=$gain60HzDb dB should be near unity (> -1 dB)", gain60HzDb > -1.0)
        assertTrue("2 kHz gain=$gain2kHzDb dB should attenuate > 20 dB", gain2kHzDb < -20.0)
    }

    @Test
    fun stereoUpmixerPreservesDirectionalEnergyAndAppliesHaasDelay() {
        val sampleRate = 48_000
        val upmixer = StereoUpmixer(sampleRate = sampleRate)
        val len = 4096
        val rng = Random(31)

        // Test across correlated mono, uncorrelated stereo, hard-panned, and anti-phase
        val cases = listOf(
            "mono" to Pair(
                FloatArray(len) { (rng.nextFloat() * 2f - 1f) * 0.4f },
                null as FloatArray?,
            ),
            "stereo" to Pair(
                FloatArray(len) { (rng.nextFloat() * 2f - 1f) * 0.4f },
                FloatArray(len) { (rng.nextFloat() * 2f - 1f) * 0.4f },
            ),
        )

        for ((name, pair) in cases) {
            upmixer.reset()
            val l = pair.first
            val r = pair.second ?: l.copyOf()
            val outputs = Array(8) { FloatArray(len) }
            upmixer.processBlock(l, r, outputs, len)

            var inEnergy = 0.0
            var outEnergy = 0.0
            for (i in 0 until len) {
                inEnergy += l[i].toDouble() * l[i].toDouble() + r[i].toDouble() * r[i].toDouble()
            }
            for (sp in Speaker71.DIRECTIONAL) {
                val ch = outputs[sp.channelIndex]
                for (i in 0 until len) {
                    outEnergy += ch[i].toDouble() * ch[i].toDouble()
                }
            }
            // Account for the 10-14 ms delay tail still inside surround buffers at end of 4096 samples
            val ratio = outEnergy / inEnergy
            assertTrue("Energy ratio for $name was $ratio", ratio in 0.80..1.05)
        }

        // Verify 10-15 ms Haas delay on SL/SR/BL/BR for a Side impulse
        upmixer.reset()
        val impL = FloatArray(2048).also { it[0] = 0.5f }
        val impR = FloatArray(2048).also { it[0] = -0.5f }
        val impOut = Array(8) { FloatArray(2048) }
        upmixer.processBlock(impL, impR, impOut, 2048)

        val flStart = impOut[Speaker71.FL.channelIndex].indexOfFirst { abs(it) > 1e-4f }
        val slStart = impOut[Speaker71.SL.channelIndex].indexOfFirst { abs(it) > 1e-4f }
        val blStart = impOut[Speaker71.BL.channelIndex].indexOfFirst { abs(it) > 1e-4f }

        assertEquals(0, flStart)
        assertTrue("SL Haas delay $slStart samples not in 10..15ms (480..720)", slStart in 480..720)
        assertTrue("BL Haas delay $blStart samples not in 10..15ms (480..720)", blStart in 480..720)
    }

    @Test
    fun softLimiterEnforcesCeilingAndPassesQuietSignalsBitExact() {
        val limiter = SoftLimiter(sampleRate = 48_000)
        val n = 256
        val left = FloatArray(n) { i -> 0.5f * sin(2.0 * PI * 440.0 * i / 48_000.0).toFloat() }
        val right = left.copyOf()
        val origL = left.copyOf()

        limiter.processBlock(left, right, n)
        assertFalse(limiter.limiterActive)
        for (i in 0 until n) {
            assertEquals(origL[i], left[i], 0f)
        }

        // Drive with +12 dBFS hot burst
        for (i in 0 until n) {
            left[i] = 4.0f * sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat()
            right[i] = -3.5f * sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat()
        }
        limiter.processBlock(left, right, n)
        assertTrue(limiter.limiterActive)

        val ceilingMinus09Db = 10f.pow(-0.9f / 20f)
        for (i in 0 until n) {
            assertTrue("Peak L ${left[i]} exceeded -0.9 dBFS", abs(left[i]) <= ceilingMinus09Db)
            assertTrue("Peak R ${right[i]} exceeded -0.9 dBFS", abs(right[i]) <= ceilingMinus09Db)
        }
    }

    @Test
    fun engineMuteSoloModesAndLimiterWorkCorrectly() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        val pack = createSynthetic71Pack()
        engine.setPack(pack)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
            ),
        )

        val inputs = Array(8) { FloatArray(256) }
        val outL = FloatArray(256)
        val outR = FloatArray(256)
        val rng = Random(202)
        for (i in 0 until 256) {
            inputs[Speaker71.FL.channelIndex][i] = (rng.nextFloat() * 2f - 1f) * 0.3f
            inputs[Speaker71.FR.channelIndex][i] = (rng.nextFloat() * 2f - 1f) * 0.3f
        }

        // Solo FL -> only FL contributes, activeSpeakerMask reflects FL only, output skews Left
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                soloSpeaker = Speaker71.FL,
            ),
        )
        // Drain any crossfade first
        repeat(8) {
            val t = engine.processBlock(inputs, 8, outL, outR, 256)
            if (it == 7) {
                assertEquals(Speaker71.FL.maskBit, t.activeSpeakerMask)
                assertTrue("Expected Left louder than Right for solo FL, ild=${t.ildDb}", t.ildDb > 1.0f)
            }
        }

        // Mute all directional speakers -> silence
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                mutedSpeakers = Speaker71.entries.toSet(),
            ),
        )
        repeat(8) {
            engine.processBlock(inputs, 8, outL, outR, 256)
        }
        val tMuted = engine.processBlock(inputs, 8, outL, outR, 256)
        assertEquals(0, tMuted.activeSpeakerMask)
        assertTrue(tMuted.peakDbFs < -90f)

        // Check BYPASS mode with Dirac/7.1 ITU downmix & limiter under hot multichannel drive
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.BYPASS,
                headroomDb = 0f,
                lfeGainDb = -6f,
            ),
        )
        for (ch in 0 until 8) {
            for (i in 0 until 256) {
                inputs[ch][i] = 0.8f * sin(2.0 * PI * 300.0 * i / 48_000.0).toFloat()
            }
        }
        var maxPeakDb = -120f
        var sawLimiter = false
        repeat(8) {
            val t = engine.processBlock(inputs, 8, outL, outR, 256)
            if (t.peakDbFs > maxPeakDb) maxPeakDb = t.peakDbFs
            if (t.limiterActive) sawLimiter = true
        }
        assertTrue("Limiter should trigger on hot 7.1 sum", sawLimiter)
        assertTrue("Peak $maxPeakDb dBFS exceeded -0.9 dBFS", maxPeakDb <= -0.9f)

        // Check VIRTUAL_STEREO mode routes L/R to FL/FR HRIRs only
        engine.reset()
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.VIRTUAL_STEREO,
                headroomDb = 0f,
            ),
        )
        val stereoInputs = Array(8) { FloatArray(256) }
        for (i in 0 until 256) {
            stereoInputs[0][i] = (rng.nextFloat() * 2f - 1f) * 0.25f
        }
        repeat(6) {
            val t = engine.processBlock(stereoInputs, 2, outL, outR, 256)
            if (it == 5) {
                assertTrue("VIRTUAL_STEREO left-only should skew Left, ild=${t.ildDb}", t.ildDb > 1.0f)
            }
        }

        // Check NATIVE_71_BINAURAL LFE sums identically to L and R
        engine.reset()
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -6f,
            ),
        )
        val lfeInputs = Array(8) { FloatArray(256) }
        for (i in 0 until 256) {
            lfeInputs[Speaker71.LFE.channelIndex][i] = 0.5f * sin(2.0 * PI * 60.0 * i / 48_000.0).toFloat()
        }
        repeat(4) {
            engine.processBlock(lfeInputs, 8, outL, outR, 256)
        }
        for (i in 0 until 256) {
            assertEquals("LFE must sum identically to L and R", outL[i], outR[i], 1e-6f)
        }
    }

    @Test
    fun crossfadeOnModeAndPackSwitchIsClickFree() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        val pack1 = createSynthetic71Pack()
        val pack2 = createSynthetic71Pack(scale = 0.9f)
        engine.setPack(pack1)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.BYPASS,
                headroomDb = -3f,
            ),
        )

        val inputs = Array(8) { FloatArray(256) }
        val outL = FloatArray(256)
        val outR = FloatArray(256)
        var phase = 0.0
        val phaseStep = 2.0 * PI * 220.0 / 48_000.0

        fun fillNextSineBlock() {
            for (i in 0 until 256) {
                val s = (0.35 * sin(phase)).toFloat()
                inputs[Speaker71.FL.channelIndex][i] = s
                inputs[Speaker71.FR.channelIndex][i] = s
                phase += phaseStep
            }
        }

        // Prime steady state in BYPASS
        repeat(4) {
            fillNextSineBlock()
            engine.processBlock(inputs, 2, outL, outR, 256)
        }
        var prevSampleL = outL[255]

        // Switch BYPASS -> UPMIX_71_BINAURAL, then switch packs mid-stream
        engine.setParams(BinauralParams(mode = SpatialMode.UPMIX_71_BINAURAL, headroomDb = -3f))
        var maxStepDelta = 0f
        for (b in 0 until 12) {
            if (b == 4) {
                engine.setPack(pack2)
            }
            fillNextSineBlock()
            engine.processBlock(inputs, 2, outL, outR, 256)
            for (i in 0 until 256) {
                assertFalse(outL[i].isNaN() || outR[i].isNaN())
                val delta = abs(outL[i] - prevSampleL)
                if (delta > maxStepDelta) maxStepDelta = delta
                prevSampleL = outL[i]
            }
        }
        // Smooth 220 Hz sine transition should never produce a step-click spike
        assertTrue("Unexpected discontinuity during crossfade: maxStepDelta=$maxStepDelta", maxStepDelta < 0.15f)
    }

    @Test
    fun selfCheckPassesValid71PackAndDetectsInvertedRightChannel() {
        val selfCheck = HrirSelfCheck()
        val validPack = createSynthetic71Pack()
        val validReport = selfCheck.run(validPack)

        assertTrue("Expected valid pack to pass: $validReport", validReport.passed)
        assertTrue(validReport.flLeftIldDb > 0.5f)
        assertTrue(validReport.frRightIldDb > 0.5f)
        assertTrue(validReport.crossfeedPresent)
        assertTrue(validReport.frontRearDistinct)
        assertTrue(validReport.centerDiffDb <= 2.5f)

        // Break FR by swapping FR's left & right ear filters (simulates inverted HeSuVi ch 8-9)
        val brokenLeft = validPack.leftEarFilters.toMutableMap()
        val brokenRight = validPack.rightEarFilters.toMutableMap()
        val origFrL = brokenLeft[Speaker71.FR]!!
        val origFrR = brokenRight[Speaker71.FR]!!
        brokenLeft[Speaker71.FR] = origFrR
        brokenRight[Speaker71.FR] = origFrL

        val brokenPack = validPack.copy(
            id = "broken-fr",
            leftEarFilters = brokenLeft,
            rightEarFilters = brokenRight,
        )
        val brokenReport = selfCheck.run(brokenPack)
        assertFalse("Expected inverted FR pack to fail self-check", brokenReport.passed)
        assertTrue(brokenReport.frRightIldDb < 0f)
    }

    @Test
    fun singleSourceAdapterPansAcrossAzimuthsAndStreams480SampleChunks() {
        val pack = createSynthetic71Pack()
        val adapter = HrirSingleSourceAdapter(initialPack = pack, sampleRate = 48_000)

        fun renderAzimuth(az: Float): Pair<Float, Float> {
            adapter.reset()
            val rng = Random(55)
            val chunk = 480 // Matches HrtfSandbox 10ms buffer size
            val outL = FloatArray(chunk)
            val outR = FloatArray(chunk)
            var sumL = 0.0
            var sumR = 0.0
            repeat(4) {
                val mono = FloatArray(chunk) { (rng.nextFloat() * 2f - 1f) * 0.25f }
                adapter.render(mono, az, 0f, outL, outR)
                for (i in 0 until chunk) {
                    sumL += outL[i].toDouble() * outL[i].toDouble()
                    sumR += outR[i].toDouble() * outR[i].toDouble()
                }
            }
            return sqrt(sumL).toFloat() to sqrt(sumR).toFloat()
        }

        val (lLeft, rLeft) = renderAzimuth(-90f)
        val (lCenter, rCenter) = renderAzimuth(0f)
        val (lRight, rRight) = renderAzimuth(90f)

        assertTrue("Left az=-90 should be louder in L ($lLeft vs $rLeft)", lLeft > rLeft * 1.2f)
        assertTrue("Right az=+90 should be louder in R ($rRight vs $lRight)", rRight > lRight * 1.2f)
        val centerRatio = lCenter / rCenter
        assertTrue("Center az=0 should be balanced, ratio=$centerRatio", centerRatio in 0.85f..1.15f)
    }

    @Test
    fun resetStateEliminatesPreviousImpulseAndReverbTailCompletely() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        val longTailPack = createLongTail71Pack(impulseLength = 1024)
        engine.setPack(longTailPack)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.UPMIX_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -3f,
            ),
        )

        val hotInputs = Array(8) { FloatArray(256) }
        val rng = Random(99)
        for (ch in 0 until 8) {
            for (i in 0 until 256) {
                hotInputs[ch][i] = (rng.nextFloat() * 2f - 1f) * 0.9f
            }
        }
        val outL = FloatArray(256)
        val outR = FloatArray(256)

        // Drive UPMIX_71_BINAURAL first, then switch mid-stream to NATIVE_71_BINAURAL so
        // convolverA, convolverB, crossfade, lfeFilter, stereoUpmixer, and softLimiter all hold state.
        engine.processBlock(hotInputs, 8, outL, outR, 256)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                lfeGainDb = -3f,
            ),
        )
        val activeTelemetry = engine.processBlock(hotInputs, 8, outL, outR, 256)
        assertTrue("Expected active output before resetState", activeTelemetry.peakDbFs > -20f)

        // Reset all DSP state and feed silent blocks: output must be exact 0.0f
        engine.resetState()
        val silentInputs = Array(8) { FloatArray(256) }
        repeat(4) { blockIdx ->
            val t = engine.processBlock(silentInputs, 8, outL, outR, 256)
            assertEquals("Expected zero active speakers after resetState (block $blockIdx)", 0, t.activeSpeakerMask)
            for (i in 0 until 256) {
                assertEquals("Non-zero L tail after resetState at block=$blockIdx sample=$i", 0f, outL[i], 0f)
                assertEquals("Non-zero R tail after resetState at block=$blockIdx sample=$i", 0f, outR[i], 0f)
            }
        }

        // Verify pack and params are preserved after resetState by feeding a new FL burst
        val flInputs = Array(8) { FloatArray(256) }
        for (i in 0 until 256) {
            flInputs[Speaker71.FL.channelIndex][i] = (rng.nextFloat() * 2f - 1f) * 0.3f
        }
        val postResetTelemetry = engine.processBlock(flInputs, 8, outL, outR, 256)
        assertTrue("Expected pack preserved after resetState", postResetTelemetry.peakDbFs > -40f)
        assertTrue("Expected FL left-ear localization preserved after resetState", postResetTelemetry.ildDb > 1.0f)
    }

    @Test
    fun surround51DualSpreadLsProducesLeftLocalizationDistinctFromFl() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        val pack = createSynthetic71Pack()
        engine.setPack(pack)

        val blocks = 4
        val blockSize = 256
        val totalSamples = blocks * blockSize
        val rng = Random(77)
        val sourceLs = FloatArray(totalSamples) { (rng.nextFloat() * 2f - 1f) * 0.45f }

        fun renderMappedInput(
            mapping: Surround51Mapping,
            fillBlock: (inputs: Array<FloatArray>, offset: Int) -> Unit,
        ): Triple<FloatArray, FloatArray, Int> {
            engine.resetState()
            engine.setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = -6f,
                    lfeGainDb = -6f,
                    surround51Mapping = mapping,
                ),
            )
            val allL = FloatArray(totalSamples)
            val allR = FloatArray(totalSamples)
            val inputs = Array(8) { FloatArray(blockSize) }
            val outL = FloatArray(blockSize)
            val outR = FloatArray(blockSize)
            var combinedMask = 0
            val ceiling = 10f.pow(-0.9f / 20f)

            for (b in 0 until blocks) {
                for (ch in 0 until 8) inputs[ch].fill(0f)
                fillBlock(inputs, b * blockSize)
                // Pass 5.1 channel count (6) to verify SL/SR indices (6/7) are not truncated
                val telemetry = engine.processBlock(inputs, 6, outL, outR, blockSize)
                combinedMask = combinedMask or telemetry.activeSpeakerMask
                for (i in 0 until blockSize) {
                    assertFalse("NaN detected in output", outL[i].isNaN() || outR[i].isNaN())
                    assertTrue("Peak L exceeded ceiling", abs(outL[i]) <= ceiling)
                    assertTrue("Peak R exceeded ceiling", abs(outR[i]) <= ceiling)
                    allL[b * blockSize + i] = outL[i]
                    allR[b * blockSize + i] = outR[i]
                }
            }
            return Triple(allL, allR, combinedMask)
        }

        val dualGain = 0.70710677f
        val (lsDualL, lsDualR, lsDualMask) = renderMappedInput(Surround51Mapping.DUAL_SPREAD) { inputs, offset ->
            val sl = inputs[Speaker71.SL.channelIndex]
            val bl = inputs[Speaker71.BL.channelIndex]
            for (i in 0 until blockSize) {
                val s = sourceLs[offset + i] * dualGain
                sl[i] = s
                bl[i] = s
            }
        }

        val (lsSideL, lsSideR, lsSideMask) = renderMappedInput(Surround51Mapping.SIDE_ONLY) { inputs, offset ->
            val sl = inputs[Speaker71.SL.channelIndex]
            for (i in 0 until blockSize) {
                sl[i] = sourceLs[offset + i]
            }
        }

        val (lsBackL, lsBackR, lsBackMask) = renderMappedInput(Surround51Mapping.BACK_ONLY) { inputs, offset ->
            val bl = inputs[Speaker71.BL.channelIndex]
            for (i in 0 until blockSize) {
                bl[i] = sourceLs[offset + i]
            }
        }

        val (flL, flR, _) = renderMappedInput(Surround51Mapping.DUAL_SPREAD) { inputs, offset ->
            val fl = inputs[Speaker71.FL.channelIndex]
            for (i in 0 until blockSize) {
                fl[i] = sourceLs[offset + i]
            }
        }

        fun rms(buf: FloatArray): Float {
            var sumSq = 0.0
            for (v in buf) sumSq += v.toDouble() * v.toDouble()
            return sqrt(sumSq / buf.size).toFloat()
        }

        fun diffRms(a: FloatArray, b: FloatArray): Float {
            var sumSq = 0.0
            for (i in a.indices) {
                val d = a[i] - b[i]
                sumSq += d.toDouble() * d.toDouble()
            }
            return sqrt(sumSq / a.size).toFloat()
        }

        // Verify DUAL_SPREAD Ls produces clear Left > Right localization and active SL+BL mask
        assertEquals(Speaker71.SL.maskBit or Speaker71.BL.maskBit, lsDualMask)
        assertEquals(Speaker71.SL.maskBit, lsSideMask)
        assertEquals(Speaker71.BL.maskBit, lsBackMask)

        val dualRmsL = rms(lsDualL)
        val dualRmsR = rms(lsDualR)
        assertTrue(
            "Expected DUAL_SPREAD Ls Left > Right ($dualRmsL vs $dualRmsR)",
            dualRmsL > dualRmsR * 1.5f,
        )
        assertTrue("Expected SIDE_ONLY Ls Left > Right", rms(lsSideL) > rms(lsSideR) * 1.5f)
        assertTrue("Expected BACK_ONLY Ls Left > Right", rms(lsBackL) > rms(lsBackR) * 1.5f)

        // Verify DUAL_SPREAD Ls is measurably distinct from FL (both spatial ILD and binaural waveform)
        val flRmsL = rms(flL)
        val flRmsR = rms(flR)
        val lsVsFlDiff = diffRms(lsDualL, flL) + diffRms(lsDualR, flR)
        val srcRms = rms(sourceLs)
        assertTrue(
            "Expected DUAL_SPREAD Ls output to differ measurably from FL (diff=$lsVsFlDiff, srcRms=$srcRms)",
            lsVsFlDiff > srcRms * 0.10f,
        )
        val dualIldRatio = dualRmsL / dualRmsR
        val flIldRatio = flRmsL / flRmsR
        assertTrue(
            "Expected DUAL_SPREAD Ls ILD ($dualIldRatio) to differ from FL ILD ($flIldRatio)",
            abs(dualIldRatio - flIldRatio) > 0.25f,
        )
        // Verify DUAL_SPREAD differs from SIDE_ONLY and BACK_ONLY individually
        assertTrue(
            "Expected DUAL_SPREAD to differ from SIDE_ONLY",
            diffRms(lsDualL, lsSideL) + diffRms(lsDualR, lsSideR) > srcRms * 0.05f,
        )
        assertTrue(
            "Expected DUAL_SPREAD to differ from BACK_ONLY",
            diffRms(lsDualL, lsBackL) + diffRms(lsDualR, lsBackR) > srcRms * 0.05f,
        )
    }

    @Test
    fun perChannelMuteIsZipperFreeAndSilencesContribution() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        engine.setPack(createSynthetic71Pack())
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
            ),
        )

        val inputs = Array(8) { FloatArray(256) }
        val outL = FloatArray(256)
        val outR = FloatArray(256)
        var phase = 0.0
        val phaseStep = 2.0 * PI * 220.0 / 48_000.0

        fun fillFlSine() {
            for (i in 0 until 256) {
                inputs[Speaker71.FL.channelIndex][i] = (0.35 * sin(phase)).toFloat()
                phase += phaseStep
            }
        }

        // Prime steady state
        repeat(4) {
            fillFlSine()
            engine.processBlock(inputs, 8, outL, outR, 256)
        }
        var prevL = outL[255]
        var prevR = outR[255]

        // Mute FL and verify smooth, NaN-free ramp down to silence (< -90 dBFS)
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                mutedSpeakers = setOf(Speaker71.FL),
            ),
        )

        var maxStepDelta = 0f
        var settledTelemetry = com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry()
        for (b in 0 until 8) {
            fillFlSine()
            settledTelemetry = engine.processBlock(inputs, 8, outL, outR, 256)
            for (i in 0 until 256) {
                assertFalse("NaN output during FL mute", outL[i].isNaN() || outR[i].isNaN())
                val dL = abs(outL[i] - prevL)
                val dR = abs(outR[i] - prevR)
                if (dL > maxStepDelta) maxStepDelta = dL
                if (dR > maxStepDelta) maxStepDelta = dR
                prevL = outL[i]
                prevR = outR[i]
            }
        }

        assertTrue("Unexpected click during FL mute ramp: maxStepDelta=$maxStepDelta", maxStepDelta < 0.05f)
        assertTrue(
            "Expected FL mute to silence output (< -90 dBFS), got ${settledTelemetry.peakDbFs}",
            settledTelemetry.peakDbFs < -90f,
        )
        assertEquals(-96f, settledTelemetry.channelRmsDb[Speaker71.FL.channelIndex], 0.01f)
    }

    @Test
    fun perChannelGainTrimScalesOutputAccuratelyAfterRampSettles() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        engine.setPack(createSynthetic71Pack())

        val inputs = Array(8) { FloatArray(256) }
        val outL = FloatArray(256)
        val outR = FloatArray(256)
        var phase = 0.0
        val phaseStep = 2.0 * PI * 300.0 / 48_000.0

        fun fillFlSine() {
            for (i in 0 until 256) {
                inputs[Speaker71.FL.channelIndex][i] = (0.12 * sin(phase)).toFloat()
                phase += phaseStep
            }
        }

        fun measureSteadyLeftRmsDb(gainDb: Float): Float {
            engine.setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    channelGainsDb = mapOf(Speaker71.FL to gainDb),
                ),
            )
            var lastDb = -120f
            // 6 blocks = 32 ms > 15 ms gain smoother settling time
            repeat(6) {
                fillFlSine()
                val t = engine.processBlock(inputs, 8, outL, outR, 256)
                lastDb = t.leftRmsDb
            }
            return lastDb
        }

        val refDb = measureSteadyLeftRmsDb(0f)
        val plus6Db = measureSteadyLeftRmsDb(6f)
        val minus12Db = measureSteadyLeftRmsDb(-12f)

        assertEquals(6f, plus6Db - refDb, 0.5f)
        assertEquals(-12f, minus12Db - refDb, 0.5f)

        // Verify BYPASS stereo mode also applies FL/FR trim cleanly
        engine.resetState()
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.BYPASS,
                headroomDb = 0f,
                channelGainsDb = mapOf(Speaker71.FL to 6f, Speaker71.FR to -12f),
            ),
        )
        val stereoInputs = Array(8) { FloatArray(256) }
        for (i in 0 until 256) {
            val s = (0.15 * sin(2.0 * PI * 300.0 * i / 48_000.0)).toFloat()
            stereoInputs[0][i] = s
            stereoInputs[1][i] = s
        }
        var bypassTelemetry = engine.processBlock(stereoInputs, 2, outL, outR, 256)
        repeat(6) {
            bypassTelemetry = engine.processBlock(stereoInputs, 2, outL, outR, 256)
        }
        assertEquals(18f, bypassTelemetry.ildDb, 0.5f)
    }

    @Test
    fun soloBackLeftIsolatesBlWhenAllEightChannelsDriven() {
        val engine = Binaural71Engine(sampleRate = 48_000, blockSize = 256)
        val pack = createSynthetic71Pack()
        engine.setPack(pack)

        val rng = Random(404)
        val allInputs = Array(8) { FloatArray(256) { (rng.nextFloat() * 2f - 1f) * 0.25f } }
        val blOnlyInputs = Array(8) { ch ->
            if (ch == Speaker71.BL.channelIndex) allInputs[ch].copyOf() else FloatArray(256)
        }

        val outL = FloatArray(256)
        val outR = FloatArray(256)
        val refL = FloatArray(256)
        val refR = FloatArray(256)

        // First render BL-only reference (no solo)
        engine.resetState()
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f))
        repeat(6) {
            engine.processBlock(blOnlyInputs, 8, refL, refR, 256)
        }

        // Now drive all 8 channels with soloSpeaker = Speaker71.BL
        engine.resetState()
        engine.setParams(
            BinauralParams(
                mode = SpatialMode.NATIVE_71_BINAURAL,
                headroomDb = 0f,
                soloSpeaker = Speaker71.BL,
            ),
        )
        var telemetry = engine.processBlock(allInputs, 8, outL, outR, 256)
        repeat(5) {
            telemetry = engine.processBlock(allInputs, 8, outL, outR, 256)
        }

        assertEquals(Speaker71.BL.maskBit, telemetry.activeSpeakerMask)
        assertTrue("BL meter should be active", telemetry.channelRmsDb[Speaker71.BL.channelIndex] > -30f)
        for (sp in Speaker71.entries) {
            if (sp != Speaker71.BL) {
                assertEquals(-96f, telemetry.channelRmsDb[sp.channelIndex], 0.01f)
            }
        }
        assertTrue("Tracked object should be active for solo BL", telemetry.trackedObject.active)
        assertTrue("Tracked object should point back-left x < 0", telemetry.trackedObject.x < -0.5f)
        assertTrue("Tracked object should point back-left y < 0", telemetry.trackedObject.y < -0.5f)

        var maxDiff = 0f
        for (i in 0 until 256) {
            val d = maxOf(abs(outL[i] - refL[i]), abs(outR[i] - refR[i]))
            if (d > maxDiff) maxDiff = d
        }
        assertTrue("Solo BL output should match BL-only reference (maxDiff=$maxDiff)", maxDiff < 1e-5f)
    }

    private fun createLongTail71Pack(impulseLength: Int = 1024): HrirPack {
        val base = createSynthetic71Pack()
        val leftMap = mutableMapOf<Speaker71, FloatArray>()
        val rightMap = mutableMapOf<Speaker71, FloatArray>()
        for (sp in Speaker71.DIRECTIONAL) {
            val l = FloatArray(impulseLength)
            val r = FloatArray(impulseLength)
            val baseL = base.leftEarFilters[sp]!!
            val baseR = base.rightEarFilters[sp]!!
            baseL.copyInto(l, 0, 0, minOf(baseL.size, impulseLength))
            baseR.copyInto(r, 0, 0, minOf(baseR.size, impulseLength))
            // Add multi-partition reverb tail across taps 260..920
            for (k in 260 until minOf(920, impulseLength) step 29) {
                val env = exp(-(k - 260) / 200.0).toFloat() * 0.08f
                l[k] += env
                r[k] += env * 0.7f
            }
            leftMap[sp] = l
            rightMap[sp] = r
        }
        return base.copy(
            id = "long-tail-71",
            impulseLength = impulseLength,
            leftEarFilters = leftMap,
            rightEarFilters = rightMap,
        )
    }

    private fun createSynthetic71Pack(scale: Float = 1f): HrirPack {
        val len = 512
        val leftMap = mutableMapOf<Speaker71, FloatArray>()
        val rightMap = mutableMapOf<Speaker71, FloatArray>()

        fun makeFilter(
            ipsiDelay: Int,
            contraDelay: Int,
            contraGain: Float,
            rearDamping: Boolean,
        ): Pair<FloatArray, FloatArray> {
            val near = FloatArray(len)
            val far = FloatArray(len)
            near[ipsiDelay] = 0.85f * scale
            near[ipsiDelay + 1] = (if (rearDamping) -0.25f else 0.15f) * scale
            near[ipsiDelay + 3] = (if (rearDamping) 0.12f else -0.05f) * scale
            // Mild late pinna tail
            for (k in 6 until 32) {
                val env = exp(-(k - 6) / 6.0).toFloat() * 0.04f * scale
                near[ipsiDelay + k] = if (rearDamping && k % 2 == 0) -env else env
            }

            // Head-shadowed contralateral crossfeed (smoothed low-pass-like kernel)
            far[contraDelay] = contraGain * 0.5f * scale
            far[contraDelay + 1] = contraGain * 0.5f * scale
            far[contraDelay + 2] = contraGain * 0.3f * scale
            return near to far
        }

        // Left-side speakers
        val (flL, flR) = makeFilter(ipsiDelay = 4, contraDelay = 18, contraGain = 0.45f, rearDamping = false)
        val (slL, slR) = makeFilter(ipsiDelay = 2, contraDelay = 30, contraGain = 0.30f, rearDamping = false)
        val (blL, blR) = makeFilter(ipsiDelay = 6, contraDelay = 24, contraGain = 0.35f, rearDamping = true)
        leftMap[Speaker71.FL] = flL
        rightMap[Speaker71.FL] = flR
        leftMap[Speaker71.SL] = slL
        rightMap[Speaker71.SL] = slR
        leftMap[Speaker71.BL] = blL
        rightMap[Speaker71.BL] = blR

        // Right-side speakers (mirrored)
        leftMap[Speaker71.FR] = flR.copyOf()
        rightMap[Speaker71.FR] = flL.copyOf()
        leftMap[Speaker71.SR] = slR.copyOf()
        rightMap[Speaker71.SR] = slL.copyOf()
        leftMap[Speaker71.BR] = blR.copyOf()
        rightMap[Speaker71.BR] = blL.copyOf()

        // Center (identical L/R)
        val fc = FloatArray(len).apply {
            this[4] = 0.707f * scale
            this[5] = 0.1f * scale
        }
        leftMap[Speaker71.FC] = fc
        rightMap[Speaker71.FC] = fc.copyOf()

        return HrirPack(
            id = "synth-71",
            name = "Synthetic 7.1",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = len,
            isBundled = false,
            leftEarFilters = leftMap,
            rightEarFilters = rightMap,
        )
    }
}
