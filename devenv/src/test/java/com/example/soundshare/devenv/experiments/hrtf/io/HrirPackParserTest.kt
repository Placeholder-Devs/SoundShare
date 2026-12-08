package com.example.soundshare.devenv.experiments.hrtf.io

import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class HrirPackParserTest {

    @Test
    fun mapsHeSuVi14ChRightSpeakersIpsilateralFirst() {
        // Construct a 14-ch HeSuVi WAV where every channel has a unique impulse sample index
        // AND right-side even channels (8, 10, 12) are ipsilateral (louder) -> FR-R, SR-R, BR-R.
        val frames = 128
        val channels = Array(14) { ch ->
            FloatArray(frames).also { arr ->
                // Put unique marker tap at index (ch + 1) * 2
                arr[(ch + 1) * 2] = if (ch in listOf(0, 2, 4, 6, 7, 8, 10, 12)) 0.8f else 0.2f
            }
        }
        val wavBytes = WavReaderTest.buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        val pack = HrirPackParser.parseWavBytes(
            bytes = wavBytes,
            id = "test_14",
            name = "Test 14ch",
            isBundled = false,
        )
        assertEquals(HrirChannelLayout.HESUVI_14CH, pack.layout)
        assertEquals(48_000, pack.sampleRate)

        // Channel 8 -> FR Right Ear (marker at index 18); Channel 9 -> FR Left Ear (marker at index 20)
        assertEquals(18, peakIndex(pack.rightEarFilters.getValue(Speaker71.FR)))
        assertEquals(20, peakIndex(pack.leftEarFilters.getValue(Speaker71.FR)))

        // Channel 10 -> SR Right Ear (index 22); Channel 11 -> SR Left Ear (index 24)
        assertEquals(22, peakIndex(pack.rightEarFilters.getValue(Speaker71.SR)))
        assertEquals(24, peakIndex(pack.leftEarFilters.getValue(Speaker71.SR)))

        // Channel 12 -> BR Right Ear (index 26); Channel 13 -> BR Left Ear (index 28)
        assertEquals(26, peakIndex(pack.rightEarFilters.getValue(Speaker71.BR)))
        assertEquals(28, peakIndex(pack.leftEarFilters.getValue(Speaker71.BR)))

        // Left speakers: 0->FL-L, 1->FL-R, 2->SL-L, 3->SL-R, 4->BL-L, 5->BL-R, 6->FC-L, 7->FC-R
        assertEquals(2, peakIndex(pack.leftEarFilters.getValue(Speaker71.FL)))
        assertEquals(4, peakIndex(pack.rightEarFilters.getValue(Speaker71.FL)))
        assertEquals(6, peakIndex(pack.leftEarFilters.getValue(Speaker71.SL)))
        assertEquals(8, peakIndex(pack.rightEarFilters.getValue(Speaker71.SL)))
        assertEquals(10, peakIndex(pack.leftEarFilters.getValue(Speaker71.BL)))
        assertEquals(12, peakIndex(pack.rightEarFilters.getValue(Speaker71.BL)))
        assertEquals(14, peakIndex(pack.leftEarFilters.getValue(Speaker71.FC)))
        assertEquals(16, peakIndex(pack.rightEarFilters.getValue(Speaker71.FC)))
    }

    @Test
    fun mapsHeSuVi14ChRightSpeakersLeftFirstInAutoMode() {
        val frames = 128
        val channels = Array(14) { ch ->
            FloatArray(frames).also { arr ->
                arr[(ch + 1) * 2] = if (ch in listOf(0, 2, 4, 6, 7, 9, 11, 13)) 0.8f else 0.2f
            }
        }
        val wavBytes = WavReaderTest.buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        val pack = HrirPackParser.parseWavBytes(
            bytes = wavBytes,
            id = "test_14_lf",
            name = "Test 14ch Left-First",
            isBundled = false,
        )
        assertEquals(HrirChannelLayout.HESUVI_14CH, pack.layout)
        // 8->FR-L (18), 9->FR-R (20), 10->SR-L (22), 11->SR-R (24), 12->BR-L (26), 13->BR-R (28)
        assertEquals(18, peakIndex(pack.leftEarFilters.getValue(Speaker71.FR)))
        assertEquals(20, peakIndex(pack.rightEarFilters.getValue(Speaker71.FR)))
        assertEquals(22, peakIndex(pack.leftEarFilters.getValue(Speaker71.SR)))
        assertEquals(24, peakIndex(pack.rightEarFilters.getValue(Speaker71.SR)))
        assertEquals(26, peakIndex(pack.leftEarFilters.getValue(Speaker71.BR)))
        assertEquals(28, peakIndex(pack.rightEarFilters.getValue(Speaker71.BR)))
        assertEquals(14, peakIndex(pack.leftEarFilters.getValue(Speaker71.FC)))
        assertEquals(16, peakIndex(pack.rightEarFilters.getValue(Speaker71.FC)))
    }

    @Test
    fun mapsHeSuVi14ChDual7SplitInAutoMode() {
        val frames = 128
        val channels = Array(14) { ch ->
            FloatArray(frames).also { arr ->
                arr[(ch + 1) * 2] = when (ch) {
                    0, 2, 4, 7, 9, 11 -> 0.9f
                    6, 13 -> 0.5f // FC-L (6) and FC-R (13) balanced, E7 > 1.5 * E6
                    else -> 0.2f
                }
            }
        }
        val wavBytes = WavReaderTest.buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        val pack = HrirPackParser.parseWavBytes(
            bytes = wavBytes,
            id = "test_14_split",
            name = "Test 14ch Split 7+7",
            isBundled = false,
        )
        assertEquals(HrirChannelLayout.HESUVI_14CH, pack.layout)
        // 6->FC-L (14), 13->FC-R (28), 7->FR-R (16), 8->FR-L (18), 9->SR-R (20), 10->SR-L (22), 11->BR-R (24), 12->BR-L (26)
        assertEquals(14, peakIndex(pack.leftEarFilters.getValue(Speaker71.FC)))
        assertEquals(28, peakIndex(pack.rightEarFilters.getValue(Speaker71.FC)))
        assertEquals(16, peakIndex(pack.rightEarFilters.getValue(Speaker71.FR)))
        assertEquals(18, peakIndex(pack.leftEarFilters.getValue(Speaker71.FR)))
        assertEquals(20, peakIndex(pack.rightEarFilters.getValue(Speaker71.SR)))
        assertEquals(22, peakIndex(pack.leftEarFilters.getValue(Speaker71.SR)))
        assertEquals(24, peakIndex(pack.rightEarFilters.getValue(Speaker71.BR)))
        assertEquals(26, peakIndex(pack.leftEarFilters.getValue(Speaker71.BR)))
    }

    @Test
    fun mapsHeSuVi7ChSymmetricMirroringRightSpeakers() {
        val frames = 96
        val channels = Array(7) { ch ->
            FloatArray(frames).also { arr ->
                arr[(ch + 1) * 3] = if (ch % 2 == 0) 0.8f else 0.3f
            }
        }
        val wavBytes = WavReaderTest.buildWav(
            sampleRate = 48_000,
            channels = channels,
            formatTag = WavReader.WAVE_FORMAT_PCM,
            bitsPerSample = 24,
        )

        val pack = HrirPackParser.parseWavBytes(wavBytes, "test_7", "Test 7ch", isBundled = false)
        assertEquals(HrirChannelLayout.HESUVI_7CH_SYMMETRIC, pack.layout)

        assertEquals(peakIndex(pack.leftEarFilters.getValue(Speaker71.FL)), peakIndex(pack.rightEarFilters.getValue(Speaker71.FR)))
        assertEquals(peakIndex(pack.rightEarFilters.getValue(Speaker71.FL)), peakIndex(pack.leftEarFilters.getValue(Speaker71.FR)))
        assertEquals(peakIndex(pack.leftEarFilters.getValue(Speaker71.SL)), peakIndex(pack.rightEarFilters.getValue(Speaker71.SR)))
        assertEquals(peakIndex(pack.leftEarFilters.getValue(Speaker71.BL)), peakIndex(pack.rightEarFilters.getValue(Speaker71.BR)))
        assertEquals(peakIndex(pack.leftEarFilters.getValue(Speaker71.FC)), peakIndex(pack.rightEarFilters.getValue(Speaker71.FC)))
    }

    @Test
    fun maps2ChStereoAndNormalizesLoudnessAndTrimsSilence() {
        val frames = 1024
        val ch0 = FloatArray(frames).apply { this[10] = 2.0f } // tail is silent after idx 10
        val ch1 = FloatArray(frames).apply { this[24] = 0.5f }
        val wavBytes = WavReaderTest.buildWav(
            sampleRate = 48_000,
            channels = arrayOf(ch0, ch1),
            formatTag = WavReader.WAVE_FORMAT_IEEE_FLOAT,
            bitsPerSample = 32,
        )

        val pack = HrirPackParser.parseWavBytes(wavBytes, "test_2", "Test 2ch", isBundled = false)
        assertEquals(HrirChannelLayout.STEREO_2CH, pack.layout)
        assertEquals(64, pack.impulseLength) // Clamped to min 64

        // Mean per-speaker binaural energy must be normalized to unity (1.0).
        val totalEnergy = Speaker71.DIRECTIONAL.sumOf { s ->
            energy(pack.leftEarFilters.getValue(s)) + energy(pack.rightEarFilters.getValue(s))
        }
        assertEquals(1.0, totalEnergy / Speaker71.DIRECTIONAL.size, 1e-4)
    }

    @Test
    fun resamples44100And96000To48000WithSincResampler() {
        val sr44 = 44_100
        val sine44 = FloatArray(441) { i -> sin(2.0 * PI * 1000.0 * i / sr44).toFloat() }
        val resampled48 = SincResampler.resample(sine44, srcRate = sr44, dstRate = 48_000)
        assertEquals(480, resampled48.size)
        // Skip edge transient and check 1 kHz sine matches analytical 48 kHz sine.
        for (i in 40 until 440) {
            val expected = sin(2.0 * PI * 1000.0 * i / 48_000.0).toFloat()
            assertTrue("Sample $i mismatch: got ${resampled48[i]} expected $expected", abs(resampled48[i] - expected) < 0.01f)
        }

        // Pack parser resamples 96 kHz WAVs to 48 kHz.
        val ch96 = Array(14) { FloatArray(256).apply { this[20] = 0.5f } }
        val wav96 = WavReaderTest.buildWav(96_000, ch96, WavReader.WAVE_FORMAT_IEEE_FLOAT, 32)
        val pack = HrirPackParser.parseWavBytes(wav96, "test_96k", "96k", isBundled = false)
        assertEquals(48_000, pack.sampleRate)
        assertEquals(96_000, pack.originalSampleRate)
        assertEquals(64, pack.impulseLength)
    }

    @Test
    fun syntheticFallbackGeneratorIsBalancedAndDirectional() {
        val pack = SyntheticHrirGenerator.generate()
        assertEquals(48_000, pack.sampleRate)
        assertEquals(HrirChannelLayout.HESUVI_14CH, pack.layout)

        for (s in Speaker71.DIRECTIONAL) {
            val l = pack.leftEarFilters.getValue(s)
            val r = pack.rightEarFilters.getValue(s)
            assertTrue(l.all { it.isFinite() } && r.all { it.isFinite() })
            assertTrue("Zero energy on $s", energy(l) > 0.0 && energy(r) > 0.0)
        }
        assertTrue(energy(pack.leftEarFilters.getValue(Speaker71.FL)) > energy(pack.rightEarFilters.getValue(Speaker71.FL)))
        assertTrue(energy(pack.rightEarFilters.getValue(Speaker71.FR)) > energy(pack.leftEarFilters.getValue(Speaker71.FR)))
        assertEquals(
            energy(pack.leftEarFilters.getValue(Speaker71.FC)),
            energy(pack.rightEarFilters.getValue(Speaker71.FC)),
            1e-6,
        )
    }

    @Test
    fun parsesRealBundledDtsSpaciousEarbudsWav() {
        val dtsFile = resolveBundledWav("dev_hrir_dts_spacious_earbuds.wav")
        assertTrue("Could not find dev_hrir_dts_spacious_earbuds.wav from CWD=${File(".").absolutePath}", dtsFile.isFile)

        val wav = WavReader.read(dtsFile.readBytes())
        assertEquals(48_000, wav.sampleRate)
        assertEquals(14, wav.channelCount)

        val pack = HrirPackParser.parse(
            wav = wav,
            id = "bundled:dev_hrir_dts_spacious_earbuds",
            name = "DTS Sound Unbound — Spacious Earbuds",
            isBundled = true,
        )
        assertBundledPackInvariants(pack, expectedLayout = HrirChannelLayout.HESUVI_14CH, maxLength = 8192)
    }

    @Test
    fun parsesRealBundledOalDflt7ChWav() {
        val oalFile = resolveBundledWav("dev_hrir_oal_dflt.wav")
        assertTrue("Could not find dev_hrir_oal_dflt.wav from CWD=${File(".").absolutePath}", oalFile.isFile)

        val wav = WavReader.read(oalFile.readBytes())
        assertEquals(48_000, wav.sampleRate)
        assertEquals(7, wav.channelCount)
        assertEquals(32, wav.bitsPerSample)
        assertEquals(WavReader.WAVE_FORMAT_PCM, wav.effectiveFormatTag)

        val pack = HrirPackParser.parse(
            wav = wav,
            id = "bundled:dev_hrir_oal_dflt",
            name = "OpenAL Soft Default (7-ch Symmetric)",
            isBundled = true,
        )
        assertBundledPackInvariants(pack, expectedLayout = HrirChannelLayout.HESUVI_7CH_SYMMETRIC, maxLength = 8192)
        // 7-ch symmetric mirrors FC identically onto both ears.
        assertEquals(
            energy(pack.leftEarFilters.getValue(Speaker71.FC)),
            energy(pack.rightEarFilters.getValue(Speaker71.FC)),
            1e-6,
        )
    }

    @Test
    fun parsesRealBundledAtmos14ChWav() {
        val atmosFile = resolveBundledWav("dev_hrir_atmos.wav")
        assertTrue("Could not find dev_hrir_atmos.wav from CWD=${File(".").absolutePath}", atmosFile.isFile)

        val wav = WavReader.read(atmosFile.readBytes())
        assertEquals(48_000, wav.sampleRate)
        assertEquals(14, wav.channelCount)
        assertEquals(32, wav.bitsPerSample)
        assertEquals(WavReader.WAVE_FORMAT_IEEE_FLOAT, wav.effectiveFormatTag)

        val pack = HrirPackParser.parse(
            wav = wav,
            id = "bundled:dev_hrir_atmos",
            name = "Dolby Atmos (14-ch)",
            isBundled = true,
        )
        assertBundledPackInvariants(pack, expectedLayout = HrirChannelLayout.HESUVI_14CH, maxLength = 8192)
    }

    private fun assertBundledPackInvariants(
        pack: com.example.soundshare.devenv.experiments.hrtf.HrirPack,
        expectedLayout: HrirChannelLayout,
        maxLength: Int,
    ) {
        assertEquals(expectedLayout, pack.layout)
        assertEquals(48_000, pack.sampleRate)
        assertEquals(48_000, pack.originalSampleRate)
        assertTrue("impulseLength=${pack.impulseLength}", pack.impulseLength in 64..maxLength)

        for (speaker in Speaker71.DIRECTIONAL) {
            val left = pack.leftEarFilters.getValue(speaker)
            val right = pack.rightEarFilters.getValue(speaker)
            assertEquals(pack.impulseLength, left.size)
            assertEquals(pack.impulseLength, right.size)
            assertTrue("Non-finite left filter on $speaker", left.all { it.isFinite() })
            assertTrue("Non-finite right filter on $speaker", right.all { it.isFinite() })
            assertTrue("Zero left energy on $speaker", energy(left) > 1e-4)
            assertTrue("Zero right energy on $speaker", energy(right) > 1e-4)
        }

        // Verify acoustic hemisphere orientation: L speakers favor L ear, R speakers favor R ear.
        assertTrue(energy(pack.leftEarFilters.getValue(Speaker71.FL)) > energy(pack.rightEarFilters.getValue(Speaker71.FL)))
        assertTrue(energy(pack.leftEarFilters.getValue(Speaker71.SL)) > energy(pack.rightEarFilters.getValue(Speaker71.SL)))
        assertTrue(energy(pack.leftEarFilters.getValue(Speaker71.BL)) > energy(pack.rightEarFilters.getValue(Speaker71.BL)))
        assertTrue(energy(pack.rightEarFilters.getValue(Speaker71.FR)) > energy(pack.leftEarFilters.getValue(Speaker71.FR)))
        assertTrue(energy(pack.rightEarFilters.getValue(Speaker71.SR)) > energy(pack.leftEarFilters.getValue(Speaker71.SR)))
        assertTrue(energy(pack.rightEarFilters.getValue(Speaker71.BR)) > energy(pack.leftEarFilters.getValue(Speaker71.BR)))

        // Center speaker must be balanced between left and right ears.
        val fcLeft = energy(pack.leftEarFilters.getValue(Speaker71.FC))
        val fcRight = energy(pack.rightEarFilters.getValue(Speaker71.FC))
        val fcRatio = fcLeft / fcRight
        assertTrue("Unbalanced FC energy ratio=$fcRatio (L=$fcLeft, R=$fcRight)", fcRatio in 0.85..1.18)
    }

    private fun resolveBundledWav(fileName: String): File {
        val candidates = listOf(
            File("devenv/src/main/res/raw/$fileName"),
            File("../devenv/src/main/res/raw/$fileName"),
        )
        return candidates.firstOrNull { it.isFile } ?: candidates.first()
    }

    private fun peakIndex(arr: FloatArray): Int {
        var bestIdx = 0
        var bestVal = -1f
        for (i in arr.indices) {
            val v = abs(arr[i])
            if (v > bestVal) {
                bestVal = v
                bestIdx = i
            }
        }
        return bestIdx
    }

    private fun energy(arr: FloatArray): Double {
        var sum = 0.0
        for (v in arr) {
            val d = v.toDouble()
            sum += d * d
        }
        return sum
    }
}
