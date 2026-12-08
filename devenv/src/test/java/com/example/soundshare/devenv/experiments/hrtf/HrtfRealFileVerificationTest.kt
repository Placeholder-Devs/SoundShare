package com.example.soundshare.devenv.experiments.hrtf

import com.example.soundshare.devenv.experiments.hrtf.dsp.Binaural71Engine
import com.example.soundshare.devenv.experiments.hrtf.dsp.HrirSelfCheck
import com.example.soundshare.devenv.experiments.hrtf.io.HrirPackParser
import com.example.soundshare.devenv.experiments.hrtf.io.WavReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * End-to-end 7.1 binaural verification directly against ALL THREE bundled real HRIR WAV datasets:
 * - `dev_hrir_dts_spacious_earbuds.wav` (14-ch)
 * - `dev_hrir_atmos.wav` (14-ch)
 * - `dev_hrir_oal_dflt.wav` (7-ch symmetric)
 *
 * Plus end-to-end [Binaural71Engine] multi-band moving-object tracking verification.
 */
class HrtfRealFileVerificationTest {

    private val blockSize = 256
    private val sampleRate = 48_000

    @Test
    fun allThreeBundledHrirPacksPassFull71VerificationBattery() {
        val dts = verifyBundledPack(
            rawFilename = "dev_hrir_dts_spacious_earbuds.wav",
            fallbackRootName = "DTSSoundUnbound-SpaciousEarbuds.wav",
            id = "bundled:dev_hrir_dts_spacious_earbuds",
            displayName = "DTS Sound Unbound — Spacious Earbuds",
            expectedLayout = HrirChannelLayout.HESUVI_14CH,
        )
        val atmos = verifyBundledPack(
            rawFilename = "dev_hrir_atmos.wav",
            fallbackRootName = "atmos.wav",
            id = "bundled:dev_hrir_atmos",
            displayName = "Dolby Atmos (14-ch)",
            expectedLayout = HrirChannelLayout.HESUVI_14CH,
        )
        val oal = verifyBundledPack(
            rawFilename = "dev_hrir_oal_dflt.wav",
            fallbackRootName = "oal_dflt.wav",
            id = "bundled:dev_hrir_oal_dflt",
            displayName = "OpenAL Soft Default (7-ch Symmetric)",
            expectedLayout = HrirChannelLayout.HESUVI_7CH_SYMMETRIC,
        )

        val rows = listOf(dts, atmos, oal)
        println("HRIR_3PACK_TABLE_START")
        for (r in rows) {
            println(
                String.format(
                    Locale.US,
                    "HRIR_BENCH | Name=%s | Layout=%s | Taps=%d (%.2f ms) | " +
                        "FL(L-R)=+%.2f | FR(R-L)=+%.2f | SL(L-R)=+%.2f | SR(R-L)=+%.2f | " +
                        "BL(L-R)=+%.2f | BR(R-L)=+%.2f | FC|L-R|=%.2f | " +
                        "SL_ITD(L=%d,R=%d) | SR_ITD(R=%d,L=%d) | Crossfeed=%.5f | " +
                        "FL!=BL=%.3f | LFE_2k=%.2f | Parity=%.2f | HotPeak=%.2f",
                    r.name,
                    r.layout.name,
                    r.taps,
                    r.durationMs,
                    r.flIldLR,
                    r.frIldRL,
                    r.slIldLR,
                    r.srIldRL,
                    r.blIldLR,
                    r.brIldRL,
                    r.fcDiffDb,
                    r.slLeftPeakIdx,
                    r.slRightPeakIdx,
                    r.srRightPeakIdx,
                    r.srLeftPeakIdx,
                    r.flRightCrossfeedRms,
                    r.flVsBlDiff,
                    r.lfe2kAttenuationDb,
                    r.loudnessDeltaDb,
                    r.hotPeakDbFs,
                ),
            )
        }
        println("HRIR_3PACK_TABLE_END")
    }

    @Test
    fun multiBandTrackerSeparatesFrontVocalsAndMovingRearSurroundFxInsideEngine() {
        val wavFile = resolveWavFile("dev_hrir_atmos.wav", "atmos.wav")
        val pack = HrirPackParser.parse(
            wav = WavReader.read(wavFile.readBytes()),
            id = "bundled:dev_hrir_atmos",
            name = "Dolby Atmos (14-ch)",
            isBundled = true,
        )

        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize).apply {
            setPack(pack)
            setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = -3f,
                    lfeGainDb = -6f,
                ),
            )
        }

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)

        var sampleCursor = 0L
        val phaseBlocks = 24 // ~128 ms per half (BL -> BR)

        // Phase 1: Simultaneous 1 kHz vocal at FC + 8 kHz surround FX at BL
        for (b in 0 until phaseBlocks) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            for (i in 0 until blockSize) {
                val t = (sampleCursor + i).toDouble() / sampleRate.toDouble()
                inputs[Speaker71.FC.channelIndex][i] = (0.25 * sin(2.0 * PI * 1000.0 * t)).toFloat()
                inputs[Speaker71.BL.channelIndex][i] = (0.25 * sin(2.0 * PI * 8000.0 * t)).toFloat()
            }
            sampleCursor += blockSize
            engine.processBlock(
                inputs = inputs,
                inputChannels = 8,
                outLeft = outL,
                outRight = outR,
                frameCount = blockSize,
                activeSpeakerMask = Speaker71.FC.maskBit or Speaker71.BL.maskBit,
            )
        }

        val snapLeft = engine.captureRoomSnapshot()
        val vocalLeft = snapLeft.objects.first { it.band == AcousticBand.VOCAL_MID }
        val fxLeft = snapLeft.objects.first { it.band == AcousticBand.AIR_FX }
        assertTrue("VOCAL_MID must be active during FC+BL mix", vocalLeft.active)
        assertTrue("AIR_FX must be active during FC+BL mix", fxLeft.active)
        assertTrue("VOCAL_MID must stay locked on FC (|az|=${abs(vocalLeft.azimuthDeg)})", abs(vocalLeft.azimuthDeg) < 15f)
        assertTrue("AIR_FX must localize rear-left at BL (x=${fxLeft.x}, y=${fxLeft.y})", fxLeft.x < -0.4f && fxLeft.y < -0.4f)

        // Phase 2: Move the 8 kHz surround FX across to BR while FC vocals stay centered
        for (b in 0 until phaseBlocks) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            for (i in 0 until blockSize) {
                val t = (sampleCursor + i).toDouble() / sampleRate.toDouble()
                inputs[Speaker71.FC.channelIndex][i] = (0.25 * sin(2.0 * PI * 1000.0 * t)).toFloat()
                inputs[Speaker71.BR.channelIndex][i] = (0.25 * sin(2.0 * PI * 8000.0 * t)).toFloat()
            }
            sampleCursor += blockSize
            engine.processBlock(
                inputs = inputs,
                inputChannels = 8,
                outLeft = outL,
                outRight = outR,
                frameCount = blockSize,
                activeSpeakerMask = Speaker71.FC.maskBit or Speaker71.BR.maskBit,
            )
        }

        val snapRight = engine.captureRoomSnapshot()
        val vocalRight = snapRight.objects.first { it.band == AcousticBand.VOCAL_MID }
        val fxRight = snapRight.objects.first { it.band == AcousticBand.AIR_FX }
        assertTrue("VOCAL_MID must remain locked on FC (|az|=${abs(vocalRight.azimuthDeg)})", abs(vocalRight.azimuthDeg) < 15f)
        assertTrue("AIR_FX must move to rear-right BR (x=${fxRight.x}, y=${fxRight.y})", fxRight.x > 0.4f && fxRight.y < -0.4f)
    }

    private data class PackVerificationMetrics(
        val name: String,
        val layout: HrirChannelLayout,
        val taps: Int,
        val durationMs: Double,
        val flIldLR: Double,
        val frIldRL: Double,
        val slIldLR: Double,
        val srIldRL: Double,
        val blIldLR: Double,
        val brIldRL: Double,
        val fcDiffDb: Double,
        val slLeftPeakIdx: Int,
        val slRightPeakIdx: Int,
        val srRightPeakIdx: Int,
        val srLeftPeakIdx: Int,
        val flRightCrossfeedRms: Double,
        val flVsBlDiff: Double,
        val lfe2kAttenuationDb: Double,
        val loudnessDeltaDb: Double,
        val hotPeakDbFs: Double,
    )

    private fun verifyBundledPack(
        rawFilename: String,
        fallbackRootName: String,
        id: String,
        displayName: String,
        expectedLayout: HrirChannelLayout,
    ): PackVerificationMetrics {
        val wavFile = resolveWavFile(rawFilename, fallbackRootName)
        val wav = WavReader.read(wavFile.readBytes())
        val pack = HrirPackParser.parse(
            wav = wav,
            id = id,
            name = displayName,
            isBundled = true,
        )

        // 1. Container & filter integrity on all 14 directional filters
        assertEquals("$displayName layout", expectedLayout, pack.layout)
        assertEquals("$displayName sampleRate", 48_000, pack.sampleRate)
        assertTrue("$displayName impulseLength=${pack.impulseLength}", pack.impulseLength in 64..8192)
        for (speaker in Speaker71.DIRECTIONAL) {
            val l = pack.leftEarFilters.getValue(speaker)
            val r = pack.rightEarFilters.getValue(speaker)
            assertEquals(pack.impulseLength, l.size)
            assertEquals(pack.impulseLength, r.size)
            assertTrue("$displayName ${speaker.label} L non-finite", l.all { it.isFinite() })
            assertTrue("$displayName ${speaker.label} R non-finite", r.all { it.isFinite() })
            assertTrue("$displayName ${speaker.label} L RMS must be > 0", rms(l) > 1e-4)
            assertTrue("$displayName ${speaker.label} R RMS must be > 0", rms(r) > 1e-4)
        }

        // Fast diagnostic self-check
        val selfCheck = HrirSelfCheck().run(pack)
        assertTrue("$displayName HrirSelfCheck failed: ${selfCheck.summary} | $selfCheck", selfCheck.passed)

        val engine = Binaural71Engine(sampleRate = sampleRate, blockSize = blockSize).apply {
            setPack(pack)
            setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    lfeGainDb = 0f,
                ),
            )
        }

        val pink = generatePinkNoise(totalSamples = 24_000, amplitude = 0.25f)

        // 2. Hemisphere localization & right-side ear order (ILD proof)
        val fl = renderSingleSpeaker(engine, Speaker71.FL, pink)
        val sl = renderSingleSpeaker(engine, Speaker71.SL, pink)
        val fr = renderSingleSpeaker(engine, Speaker71.FR, pink)
        val sr = renderSingleSpeaker(engine, Speaker71.SR, pink)
        val bl = renderSingleSpeaker(engine, Speaker71.BL, pink)
        val br = renderSingleSpeaker(engine, Speaker71.BR, pink)
        val fc = renderSingleSpeaker(engine, Speaker71.FC, pink)

        val flIldLR = dbDiff(fl.leftRms, fl.rightRms)
        val slIldLR = dbDiff(sl.leftRms, sl.rightRms)
        val frIldRL = dbDiff(fr.rightRms, fr.leftRms)
        val srIldRL = dbDiff(sr.rightRms, sr.leftRms)
        val blIldLR = dbDiff(bl.leftRms, bl.rightRms)
        val brIldRL = dbDiff(br.rightRms, br.leftRms)
        val fcDiffDb = abs(dbDiff(fc.leftRms, fc.rightRms))

        assertTrue("$displayName FL must skew Left (L-R=$flIldLR dB)", fl.leftRms > fl.rightRms && flIldLR > 1.0)
        assertTrue("$displayName SL must skew Left (L-R=$slIldLR dB)", sl.leftRms > sl.rightRms && slIldLR > 1.0)
        assertTrue("$displayName BL must skew Left (L-R=$blIldLR dB)", bl.leftRms > bl.rightRms && blIldLR > 1.0)
        assertTrue("$displayName FR must skew Right (R-L=$frIldRL dB)", fr.rightRms > fr.leftRms && frIldRL > 1.0)
        assertTrue("$displayName SR must skew Right (R-L=$srIldRL dB)", sr.rightRms > sr.leftRms && srIldRL > 1.0)
        assertTrue("$displayName BR must skew Right (R-L=$brIldRL dB)", br.rightRms > br.leftRms && brIldRL > 1.0)
        assertTrue("$displayName FC must stay balanced (|L-R|=$fcDiffDb dB)", fcDiffDb <= 2.5)

        // 3. ITD proof on SL & SR unit impulses
        val impulse = FloatArray(blockSize * 16).apply { this[0] = 0.5f }
        val slImp = renderSingleSpeaker(engine, Speaker71.SL, impulse)
        val srImp = renderSingleSpeaker(engine, Speaker71.SR, impulse)
        val slLeftPeakIdx = absPeakIndex(slImp.left)
        val slRightPeakIdx = absPeakIndex(slImp.right)
        val srLeftPeakIdx = absPeakIndex(srImp.left)
        val srRightPeakIdx = absPeakIndex(srImp.right)
        assertTrue(
            "$displayName SL ipsilateral L peak ($slLeftPeakIdx) must arrive <= contralateral R peak ($slRightPeakIdx)",
            slLeftPeakIdx <= slRightPeakIdx,
        )
        assertTrue(
            "$displayName SR ipsilateral R peak ($srRightPeakIdx) must arrive <= contralateral L peak ($srLeftPeakIdx)",
            srRightPeakIdx <= srLeftPeakIdx,
        )

        // 4. True binaural crossfeed on FL -> Right ear
        assertTrue("$displayName FL must produce non-zero Right ear crossfeed (rms=${fl.rightRms})", fl.rightRms > 1e-3)

        // 5. Front vs. Rear differentiation (FL vs BL)
        val flVsBlNormalizedDiff = normalizedDifference(fl.left, bl.left) + normalizedDifference(fl.right, bl.right)
        assertTrue(
            "$displayName FL vs BL must produce measurably different outputs (diff=$flVsBlNormalizedDiff)",
            flVsBlNormalizedDiff > 0.2,
        )

        // 6. LFE bypass & LR4 140 Hz low-pass rolloff
        val lfe60 = renderSingleSpeaker(engine, Speaker71.LFE, generateSine(24_000, 60.0, 0.25f))
        val lfe2k = renderSingleSpeaker(engine, Speaker71.LFE, generateSine(24_000, 2000.0, 0.25f))
        assertTrue("$displayName LFE 60 Hz L==R", maxAbsDiff(lfe60.left, lfe60.right) < 1e-5f)
        assertTrue("$displayName LFE 2 kHz L==R", maxAbsDiff(lfe2k.left, lfe2k.right) < 1e-5f)
        val lfe60SteadyRms = rms(lfe60.left, start = 4096)
        val lfe2kSteadyRms = rms(lfe2k.left, start = 4096)
        val lfe2kAttenuationDb = dbDiff(lfe60SteadyRms, lfe2kSteadyRms)
        assertTrue("$displayName LFE 60 Hz must pass cleanly", lfe60SteadyRms > 0.1)
        assertTrue("$displayName LFE 2 kHz must attenuate > 20 dB (actual=$lfe2kAttenuationDb dB)", lfe2kAttenuationDb > 20.0)

        // 7. Loudness parity vs BYPASS within +/- 3 dB
        val stereoSignal = generatePinkNoise(24_000, amplitude = 0.15f)
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f, lfeGainDb = -6f))
        val wetStereo = renderStereoFlFr(engine, stereoSignal)
        engine.setParams(BinauralParams(mode = SpatialMode.BYPASS, headroomDb = 0f, lfeGainDb = -6f))
        val dryStereo = renderStereoFlFr(engine, stereoSignal)
        val wetCombinedRms = sqrt(0.5 * (wetStereo.leftRms * wetStereo.leftRms + wetStereo.rightRms * wetStereo.rightRms))
        val dryCombinedRms = sqrt(0.5 * (dryStereo.leftRms * dryStereo.leftRms + dryStereo.rightRms * dryStereo.rightRms))
        val loudnessDeltaDb = abs(dbDiff(wetCombinedRms, dryCombinedRms))
        assertTrue(
            "$displayName Wet/Dry loudness parity must be within +-3 dB (delta=$loudnessDeltaDb dB)",
            loudnessDeltaDb <= 3.0,
        )

        // 8. Limiter ceiling <= -0.9 dBFS even on hot multi-speaker full-scale burst
        engine.setParams(BinauralParams(mode = SpatialMode.NATIVE_71_BINAURAL, headroomDb = 0f, lfeGainDb = 0f))
        val hotBurst = generatePinkNoise(8_192, amplitude = 1.0f)
        val hotOut = renderAllDirectionalHot(engine, hotBurst)
        val maxPeakLinear = maxOf(absMax(hotOut.left), absMax(hotOut.right))
        val maxPeakDbFs = 20.0 * log10(maxPeakLinear.toDouble().coerceAtLeast(1e-9))
        assertTrue("$displayName Peak output must never exceed -0.9 dBFS (got $maxPeakDbFs dBFS)", maxPeakDbFs <= -0.9)

        return PackVerificationMetrics(
            name = displayName,
            layout = pack.layout,
            taps = pack.impulseLength,
            durationMs = pack.impulseLength * 1000.0 / pack.sampleRate.toDouble(),
            flIldLR = flIldLR,
            frIldRL = frIldRL,
            slIldLR = slIldLR,
            srIldRL = srIldRL,
            blIldLR = blIldLR,
            brIldRL = brIldRL,
            fcDiffDb = fcDiffDb,
            slLeftPeakIdx = slLeftPeakIdx,
            slRightPeakIdx = slRightPeakIdx,
            srRightPeakIdx = srRightPeakIdx,
            srLeftPeakIdx = srLeftPeakIdx,
            flRightCrossfeedRms = fl.rightRms,
            flVsBlDiff = flVsBlNormalizedDiff,
            lfe2kAttenuationDb = lfe2kAttenuationDb,
            loudnessDeltaDb = loudnessDeltaDb,
            hotPeakDbFs = maxPeakDbFs,
        )
    }

    private data class RenderedEars(
        val left: FloatArray,
        val right: FloatArray,
        val leftRms: Double,
        val rightRms: Double,
    )

    private fun renderSingleSpeaker(
        engine: Binaural71Engine,
        speaker: Speaker71,
        signal: FloatArray,
    ): RenderedEars {
        engine.reset()
        val tailSamples = blockSize * 8
        val total = ((signal.size + tailSamples + blockSize - 1) / blockSize) * blockSize
        val outL = FloatArray(total)
        val outR = FloatArray(total)
        val inputs = Array(8) { FloatArray(blockSize) }
        val blockL = FloatArray(blockSize)
        val blockR = FloatArray(blockSize)

        var off = 0
        while (off < total) {
            val ch = inputs[speaker.channelIndex]
            ch.fill(0f)
            if (off < signal.size) {
                val n = minOf(blockSize, signal.size - off)
                signal.copyInto(ch, 0, off, off + n)
            }
            engine.processBlock(inputs, 8, blockL, blockR, blockSize, speaker.maskBit)
            blockL.copyInto(outL, off)
            blockR.copyInto(outR, off)
            off += blockSize
        }
        return RenderedEars(outL, outR, rms(outL), rms(outR))
    }

    private fun renderStereoFlFr(engine: Binaural71Engine, signal: FloatArray): RenderedEars {
        engine.reset()
        val total = ((signal.size + blockSize - 1) / blockSize) * blockSize
        val outL = FloatArray(total)
        val outR = FloatArray(total)
        val inputs = Array(8) { FloatArray(blockSize) }
        val blockL = FloatArray(blockSize)
        val blockR = FloatArray(blockSize)

        var off = 0
        while (off < total) {
            inputs[Speaker71.FL.channelIndex].fill(0f)
            inputs[Speaker71.FR.channelIndex].fill(0f)
            if (off < signal.size) {
                val n = minOf(blockSize, signal.size - off)
                signal.copyInto(inputs[Speaker71.FL.channelIndex], 0, off, off + n)
                signal.copyInto(inputs[Speaker71.FR.channelIndex], 0, off, off + n)
            }
            engine.processBlock(
                inputs,
                2,
                blockL,
                blockR,
                blockSize,
                Speaker71.FL.maskBit or Speaker71.FR.maskBit,
            )
            blockL.copyInto(outL, off)
            blockR.copyInto(outR, off)
            off += blockSize
        }
        return RenderedEars(outL, outR, rms(outL), rms(outR))
    }

    private fun renderAllDirectionalHot(engine: Binaural71Engine, signal: FloatArray): RenderedEars {
        engine.reset()
        val total = ((signal.size + blockSize - 1) / blockSize) * blockSize
        val outL = FloatArray(total)
        val outR = FloatArray(total)
        val inputs = Array(8) { FloatArray(blockSize) }
        val blockL = FloatArray(blockSize)
        val blockR = FloatArray(blockSize)

        var off = 0
        while (off < total) {
            for (ch in 0 until 8) inputs[ch].fill(0f)
            if (off < signal.size) {
                val n = minOf(blockSize, signal.size - off)
                for (speaker in Speaker71.DIRECTIONAL) {
                    signal.copyInto(inputs[speaker.channelIndex], 0, off, off + n)
                }
            }
            engine.processBlock(inputs, 8, blockL, blockR, blockSize, 0xFF)
            blockL.copyInto(outL, off)
            blockR.copyInto(outR, off)
            off += blockSize
        }
        return RenderedEars(outL, outR, rms(outL), rms(outR))
    }

    private fun resolveWavFile(rawFilename: String, fallbackRootName: String): File {
        val candidates = listOf(
            File("devenv/src/main/res/raw/$rawFilename"),
            File("../devenv/src/main/res/raw/$rawFilename"),
            File("devenv/$fallbackRootName"),
            File("../devenv/$fallbackRootName"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $rawFilename from ${File(".").absolutePath}")
    }

    private fun generatePinkNoise(totalSamples: Int, amplitude: Float): FloatArray {
        val rng = Random(42)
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

    private fun generateSine(totalSamples: Int, freqHz: Double, amplitude: Float): FloatArray =
        FloatArray(totalSamples) { i ->
            (sin(2.0 * PI * freqHz * i / sampleRate.toDouble()) * amplitude).toFloat()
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

    private fun absPeakIndex(data: FloatArray): Int {
        var bestIdx = 0
        var bestVal = -1f
        for (i in data.indices) {
            val v = abs(data[i])
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun normalizedDifference(a: FloatArray, b: FloatArray): Double {
        var diffSq = 0.0
        var normSq = 0.0
        for (i in a.indices) {
            val d = (a[i] - b[i]).toDouble()
            diffSq += d * d
            normSq += (a[i] * a[i] + b[i] * b[i]).toDouble()
        }
        return sqrt(diffSq / normSq.coerceAtLeast(1e-12))
    }

    private fun maxAbsDiff(a: FloatArray, b: FloatArray): Float {
        var max = 0f
        for (i in a.indices) {
            val d = abs(a[i] - b[i])
            if (d > max) max = d
        }
        return max
    }

    private fun absMax(a: FloatArray): Float {
        var m = 0f
        for (v in a) {
            val av = abs(v)
            if (av > m) m = av
        }
        return m
    }
}
