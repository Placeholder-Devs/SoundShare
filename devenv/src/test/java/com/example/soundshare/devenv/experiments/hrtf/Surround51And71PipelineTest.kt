package com.example.soundshare.devenv.experiments.hrtf

import android.media.AudioFormat
import com.example.soundshare.devenv.experiments.hrtf.dsp.Binaural71Engine
import com.example.soundshare.devenv.experiments.hrtf.io.HrirPackParser
import com.example.soundshare.devenv.experiments.hrtf.io.WavReader
import com.example.soundshare.devenv.experiments.hrtf.playback.ChannelLayoutMapper
import com.example.soundshare.devenv.experiments.hrtf.playback.MultichannelRingBuffer
import com.example.soundshare.devenv.experiments.hrtf.playback.StreamingChannelResampler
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
 * End-to-end JVM integration proof for the 5.1 (44.1 kHz) and 7.1 (48 kHz) song playback
 * pipeline: [ChannelLayoutMapper] -> [StreamingChannelResampler] -> [MultichannelRingBuffer] ->
 * [Binaural71Engine] driven by the real `dev_hrir_dts_spacious_earbuds.wav` HRIR dataset.
 */
class Surround51And71PipelineTest {

    private val blockSize = 256
    private val targetRate = 48_000

    @Test
    fun surround51At44100LocalizesLsLeftAndRsRightAcrossAllThreeMappings() {
        val pack = loadRealDtsPack()
        val engine = Binaural71Engine(sampleRate = targetRate, blockSize = blockSize).apply {
            setPack(pack)
        }
        val pink44 = generatePinkNoise(totalSamples = 16_000, amplitude = 0.25f)

        for (mapping in Surround51Mapping.entries) {
            engine.setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    lfeGainDb = -6f,
                    surround51Mapping = mapping,
                ),
            )

            // 5.1 channel index 4 = Ls, channel index 5 = Rs (with Android CHANNEL_OUT_5POINT1)
            val lsOut = runPipeline(
                engine = engine,
                sourceRate = 44_100,
                sourceChannels = 6,
                androidChannelMask = AudioFormat.CHANNEL_OUT_5POINT1,
                mapping = mapping,
                signalChannel = 4,
                monoSignal = pink44,
            )
            val rsOut = runPipeline(
                engine = engine,
                sourceRate = 44_100,
                sourceChannels = 6,
                androidChannelMask = AudioFormat.CHANNEL_OUT_5POINT1,
                mapping = mapping,
                signalChannel = 5,
                monoSignal = pink44,
            )

            val lsIldDb = dbDiff(lsOut.leftRms, lsOut.rightRms)
            val rsIldDb = dbDiff(rsOut.rightRms, rsOut.leftRms)

            assertTrue("5.1 [$mapping] Ls must localize Left (L-R=$lsIldDb dB)", lsOut.leftRms > lsOut.rightRms && lsIldDb > 1.0)
            assertTrue("5.1 [$mapping] Rs must localize Right (R-L=$rsIldDb dB)", rsOut.rightRms > rsOut.leftRms && rsIldDb > 1.0)
            assertTrue("5.1 [$mapping] Ls peak must stay <= -0.9 dBFS (${lsOut.peakDbFs})", lsOut.peakDbFs <= -0.9)
            assertTrue("5.1 [$mapping] Rs peak must stay <= -0.9 dBFS (${rsOut.peakDbFs})", rsOut.peakDbFs <= -0.9)

            println(
                String.format(
                    Locale.US,
                    "PIPELINE_51_%s (44.1->48kHz) | Ls(L-R)=+%.2f dB | Rs(R-L)=+%.2f dB | Peak=%.2f dBFS",
                    mapping.name,
                    lsIldDb,
                    rsIldDb,
                    maxOf(lsOut.peakDbFs, rsOut.peakDbFs),
                ),
            )
        }
    }

    @Test
    fun discrete71At44100And48000MatchesHemispheresLfeAndCleanSeekReset() {
        val pack = loadRealDtsPack()
        val engine = Binaural71Engine(sampleRate = targetRate, blockSize = blockSize).apply {
            setPack(pack)
            setParams(
                BinauralParams(
                    mode = SpatialMode.NATIVE_71_BINAURAL,
                    headroomDb = 0f,
                    lfeGainDb = 0f,
                ),
            )
        }

        // Test discrete 7.1 across both 48 kHz passthrough and 44.1 -> 48 kHz streaming resample
        for (srcRate in listOf(48_000, 44_100)) {
            val pink = generatePinkNoise(totalSamples = 16_000, amplitude = 0.25f)
            val fl = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 0, pink)
            val fr = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 1, pink)
            val fc = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 2, pink)
            val bl = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 4, pink)
            val br = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 5, pink)
            val sl = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 6, pink)
            val sr = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 7, pink)

            assertTrue("$srcRate Hz FL must skew Left", dbDiff(fl.leftRms, fl.rightRms) > 1.0)
            assertTrue("$srcRate Hz FR must skew Right", dbDiff(fr.rightRms, fr.leftRms) > 1.0)
            assertTrue("$srcRate Hz BL must skew Left", dbDiff(bl.leftRms, bl.rightRms) > 1.0)
            assertTrue("$srcRate Hz BR must skew Right", dbDiff(br.rightRms, br.leftRms) > 1.0)
            assertTrue("$srcRate Hz SL must skew Left", dbDiff(sl.leftRms, sl.rightRms) > 1.0)
            assertTrue("$srcRate Hz SR must skew Right", dbDiff(sr.rightRms, sr.leftRms) > 1.0)
            assertTrue("$srcRate Hz FC balanced <= 2.5 dB", abs(dbDiff(fc.leftRms, fc.rightRms)) <= 2.5)

            // LFE 60 Hz pass vs 2 kHz > 20 dB attenuation after 44.1 -> 48 kHz resampling
            val sine60 = generateSine(srcRate, 16_000, 60.0, 0.25f)
            val sine2k = generateSine(srcRate, 16_000, 2000.0, 0.25f)
            val lfe60 = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 3, sine60)
            val lfe2k = runPipeline(engine, srcRate, 8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD, 3, sine2k)
            assertEquals("LFE 60 Hz L==R", 0f, maxAbsDiff(lfe60.left, lfe60.right), 1e-5f)
            assertEquals("LFE 2 kHz L==R", 0f, maxAbsDiff(lfe2k.left, lfe2k.right), 1e-5f)
            val lfeAttenDb = dbDiff(rms(lfe60.left, start = 4096), rms(lfe2k.left, start = 4096))
            assertTrue("$srcRate Hz LFE 2kHz atten > 20 dB (actual=$lfeAttenDb)", lfeAttenDb > 20.0)
        }

        // Verify seek resetState() eliminates residual reverb/FDL tail completely
        val mapper = ChannelLayoutMapper(8, AudioFormat.CHANNEL_OUT_7POINT1_SURROUND, Surround51Mapping.DUAL_SPREAD)
        val resampler = StreamingChannelResampler(44_100, targetRate)
        val ring = MultichannelRingBuffer(capacity = 24_000)
        val interleaved = FloatArray(8)
        val mapped = FloatArray(8)
        val resampled = FloatArray(8)
        val hotPink = generatePinkNoise(2048, amplitude = 0.8f)

        for (sample in hotPink) {
            interleaved.fill(0f)
            interleaved[0] = sample
            mapper.mapFrame(interleaved, mapped)
            resampler.pushInputFrame(mapped)
            while (resampler.canProduceOutput()) {
                resampler.popOutputFrame(resampled)
                ring.writeFrame(resampled)
            }
        }

        val inputs = Array(8) { FloatArray(blockSize) }
        val outL = FloatArray(blockSize)
        val outR = FloatArray(blockSize)
        assertTrue(ring.availableRead() >= blockSize)
        ring.readBlock(inputs, blockSize)
        engine.processBlock(inputs, 8, outL, outR, blockSize)
        assertTrue("Active output should be non-zero before seek", rms(outL) > 1e-3)

        // Simulate seek: clear ring buffer, reset resampler, and call engine.resetState()
        ring.clear()
        resampler.reset()
        engine.resetState()
        for (ch in 0 until 8) inputs[ch].fill(0f)
        ring.readBlock(inputs, blockSize)
        engine.processBlock(inputs, 8, outL, outR, blockSize)
        for (i in 0 until blockSize) {
            assertEquals("Residual left tail after resetState() at $i", 0f, outL[i], 0f)
            assertEquals("Residual right tail after resetState() at $i", 0f, outR[i], 0f)
        }
    }

    private data class PipelineResult(
        val left: FloatArray,
        val right: FloatArray,
        val leftRms: Double,
        val rightRms: Double,
        val peakDbFs: Double,
    )

    private fun runPipeline(
        engine: Binaural71Engine,
        sourceRate: Int,
        sourceChannels: Int,
        androidChannelMask: Int,
        mapping: Surround51Mapping,
        signalChannel: Int,
        monoSignal: FloatArray,
    ): PipelineResult {
        engine.resetState()
        val mapper = ChannelLayoutMapper(sourceChannels, androidChannelMask, mapping)
        val resampler = StreamingChannelResampler(sourceRate, targetRate)
        val ring = MultichannelRingBuffer(capacity = 32_768)

        val interleaved = FloatArray(sourceChannels)
        val mapped = FloatArray(8)
        val resampled = FloatArray(8)

        for (i in monoSignal.indices) {
            interleaved.fill(0f)
            interleaved[signalChannel] = monoSignal[i]
            mapper.mapFrame(interleaved, mapped)
            resampler.pushInputFrame(mapped)
            while (resampler.canProduceOutput()) {
                resampler.popOutputFrame(resampled)
                assertTrue("Ring buffer full", ring.writeFrame(resampled))
            }
        }
        // Append trailing silence for tail flush
        interleaved.fill(0f)
        for (i in 0 until 2048) {
            mapper.mapFrame(interleaved, mapped)
            resampler.pushInputFrame(mapped)
            while (resampler.canProduceOutput()) {
                resampler.popOutputFrame(resampled)
                ring.writeFrame(resampled)
            }
        }

        val available = ring.availableRead()
        val blocks = available / blockSize
        val totalOut = blocks * blockSize
        val outL = FloatArray(totalOut)
        val outR = FloatArray(totalOut)
        val blockInputs = Array(8) { FloatArray(blockSize) }
        val blockL = FloatArray(blockSize)
        val blockR = FloatArray(blockSize)

        var maxAbs = 0f
        for (b in 0 until blocks) {
            ring.readBlock(blockInputs, blockSize)
            val telemetry = engine.processBlock(blockInputs, sourceChannels, blockL, blockR, blockSize)
            assertTrue(telemetry.peakDbFs.isFinite())
            val off = b * blockSize
            for (i in 0 until blockSize) {
                val l = blockL[i]
                val r = blockR[i]
                assertTrue("Non-finite L sample", l.isFinite())
                assertTrue("Non-finite R sample", r.isFinite())
                maxAbs = maxOf(maxAbs, abs(l), abs(r))
                outL[off + i] = l
                outR[off + i] = r
            }
        }
        val peakDbFs = 20.0 * log10(maxAbs.toDouble().coerceAtLeast(1e-9))
        return PipelineResult(outL, outR, rms(outL), rms(outR), peakDbFs)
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

    private fun generatePinkNoise(totalSamples: Int, amplitude: Float): FloatArray {
        val rng = Random(99)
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

    private fun generateSine(sampleRate: Int, totalSamples: Int, freqHz: Double, amplitude: Float): FloatArray =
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

    private fun maxAbsDiff(a: FloatArray, b: FloatArray): Float {
        var max = 0f
        for (i in a.indices) {
            val d = abs(a[i] - b[i])
            if (d > max) max = d
        }
        return max
    }
}
