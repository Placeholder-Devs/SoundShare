package com.example.soundshare.devenv.experiments.hrtf.playback

import com.example.soundshare.devenv.experiments.hrtf.DolbyDecodeStatus
import com.example.soundshare.devenv.experiments.hrtf.MediaTrackInfo
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DolbyTrackSelectorTest {

    private fun track(
        index: Int,
        mime: String,
        channels: Int,
        sampleRate: Int = 48_000,
    ) = MediaTrackInfo(
        trackIndex = index,
        mimeType = mime,
        codecLabel = MediaCodecPcmDecoder.codecLabelForMime(mime),
        inputChannelCount = channels,
        inputSampleRate = sampleRate,
        language = "eng",
    )

    @Test
    fun selectBestAudioTrack_prefersDolbyAtmosJocMultichannelOverStereoAacInMultiTrackMp4() {
        val manifest = listOf(
            track(0, "audio/mp4a-latm", channels = 2),
            track(1, "audio/eac3-joc", channels = 6),
        )
        val best = DolbyMediaCodecConfig.selectBestAudioTrack(manifest)
        assertEquals(1, best?.trackIndex)
        assertEquals("audio/eac3-joc", best?.mimeType)
    }

    @Test
    fun selectBestAudioTrack_ordersDolbyAndMultichannelMimesByPriority() {
        val allMultichannel = listOf(
            track(0, "audio/mp4a-latm", channels = 8),
            track(1, "audio/ac3", channels = 6),
            track(2, "audio/ac4", channels = 6),
            track(3, "audio/eac3", channels = 6),
            track(4, "audio/eac3-joc", channels = 6),
        )
        assertEquals("audio/eac3-joc", DolbyMediaCodecConfig.selectBestAudioTrack(allMultichannel)?.mimeType)

        val withoutJoc = allMultichannel.filter { it.mimeType != "audio/eac3-joc" }
        assertEquals("audio/eac3", DolbyMediaCodecConfig.selectBestAudioTrack(withoutJoc)?.mimeType)

        val withoutEac3 = withoutJoc.filter { it.mimeType != "audio/eac3" }
        assertEquals("audio/ac4", DolbyMediaCodecConfig.selectBestAudioTrack(withoutEac3)?.mimeType)

        val withoutAc4 = withoutEac3.filter { it.mimeType != "audio/ac4" }
        assertEquals("audio/ac3", DolbyMediaCodecConfig.selectBestAudioTrack(withoutAc4)?.mimeType)

        val aacOnly = listOf(
            track(0, "audio/mp4a-latm", channels = 6),
            track(1, "audio/mp4a-latm", channels = 8),
        )
        assertEquals(1, DolbyMediaCodecConfig.selectBestAudioTrack(aacOnly)?.trackIndex)

        assertNull(DolbyMediaCodecConfig.selectBestAudioTrack(emptyList()))
    }

    @Test
    fun selectBestAudioTrack_prefersMultichannelAacOverStereoDolby() {
        val manifest = listOf(
            track(0, "audio/eac3", channels = 2),
            track(1, "audio/mp4a-latm", channels = 6),
        )
        val best = DolbyMediaCodecConfig.selectBestAudioTrack(manifest)
        assertEquals(1, best?.trackIndex)
        assertEquals("audio/mp4a-latm", best?.mimeType)
    }

    @Test
    fun rankMimeType_followsStrictPriorityOrder() {
        val joc = DolbyMediaCodecConfig.rankMimeType("audio/eac3-joc")
        val eac3 = DolbyMediaCodecConfig.rankMimeType("audio/eac3")
        val ac4 = DolbyMediaCodecConfig.rankMimeType("audio/ac4")
        val ac3 = DolbyMediaCodecConfig.rankMimeType("audio/ac3")
        val aac = DolbyMediaCodecConfig.rankMimeType("audio/mp4a-latm")
        val flac = DolbyMediaCodecConfig.rankMimeType("audio/flac")
        val opus = DolbyMediaCodecConfig.rankMimeType("audio/opus")
        val alac = DolbyMediaCodecConfig.rankMimeType("audio/alac")

        assertTrue(joc > eac3)
        assertTrue(eac3 > ac4)
        assertTrue(ac4 > ac3)
        assertTrue(ac3 > aac)
        assertEquals(aac, flac)
        assertEquals(aac, opus)
        assertEquals(aac, alac)
    }

    @Test
    fun rankDecodersForMime_prefersMultichannelDolbyVendorDecodersOverStereoAndSoftware() {
        val candidates = listOf(
            DecoderCandidate(
                name = "c2.android.eac3.decoder",
                supportedTypes = listOf("audio/eac3", "audio/eac3-joc"),
                maxInputChannelCount = 6,
                isSoftwareOnly = true,
            ),
            DecoderCandidate(
                name = "omx.dolby.eac3_joc.stereo",
                supportedTypes = listOf("audio/eac3-joc"),
                maxInputChannelCount = 2,
                isVendor = true,
            ),
            DecoderCandidate(
                name = "c2.qti.eac3.decoder",
                supportedTypes = listOf("audio/eac3", "audio/eac3-joc"),
                maxInputChannelCount = 8,
                isHardwareAccelerated = true,
                isVendor = true,
            ),
            DecoderCandidate(
                name = "c2.dolby.eac3_joc.decoder",
                supportedTypes = listOf("audio/eac3-joc", "audio/eac3"),
                maxInputChannelCount = 8,
                isHardwareAccelerated = true,
                isVendor = true,
            ),
            DecoderCandidate(
                name = "c2.android.aac.decoder",
                supportedTypes = listOf("audio/mp4a-latm"),
                maxInputChannelCount = 8,
                isSoftwareOnly = true,
            ),
        )

        val rankedJoc = DolbyMediaCodecConfig.rankDecodersForMime("audio/eac3-joc", candidates)
        assertEquals(4, rankedJoc.size)
        assertEquals("c2.dolby.eac3_joc.decoder", rankedJoc[0].name)
        assertEquals("c2.qti.eac3.decoder", rankedJoc[1].name)
        assertEquals("c2.android.eac3.decoder", rankedJoc[2].name)
        assertEquals("omx.dolby.eac3_joc.stereo", rankedJoc[3].name)
    }

    @Test
    fun rankDecodersForMime_keepsSoftwareFirstForNonDolbyMultichannelAndPreservesVendorAlternates() {
        val aacCandidates = listOf(
            DecoderCandidate(
                name = "c2.qti.aac.decoder",
                supportedTypes = listOf("audio/mp4a-latm"),
                maxInputChannelCount = 8,
                isHardwareAccelerated = true,
                isVendor = true,
            ),
            DecoderCandidate(
                name = "omx.google.aac.decoder",
                supportedTypes = listOf("audio/mp4a-latm"),
                maxInputChannelCount = 8,
                isSoftwareOnly = true,
            ),
            DecoderCandidate(
                name = "c2.android.aac.decoder",
                supportedTypes = listOf("audio/mp4a-latm"),
                maxInputChannelCount = 8,
                isSoftwareOnly = true,
            ),
        )

        val rankedAac = DolbyMediaCodecConfig.rankDecodersForMime("audio/mp4a-latm", aacCandidates)
        assertEquals(
            listOf("c2.android.aac.decoder", "omx.google.aac.decoder", "c2.qti.aac.decoder"),
            rankedAac.map { it.name },
        )
    }

    @Test
    fun probeMimeFromCandidates_andUnsupportedCodecException_reportDolbyStatusAccurately() {
        assertEquals(
            DolbyDecodeStatus.NOT_DOLBY,
            DolbyMediaCodecConfig.probeMimeFromCandidates("audio/mp4a-latm", emptyList()),
        )
        assertEquals(
            DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE,
            DolbyMediaCodecConfig.probeMimeFromCandidates("audio/eac3-joc", emptyList()),
        )
        assertEquals(
            DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO,
            DolbyMediaCodecConfig.probeMimeFromCandidates(
                "audio/eac3",
                listOf(DecoderCandidate("c2.stereo.eac3", listOf("audio/eac3"), maxInputChannelCount = 2)),
            ),
        )
        assertEquals(
            DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE,
            DolbyMediaCodecConfig.probeMimeFromCandidates(
                "audio/eac3-joc",
                listOf(DecoderCandidate("c2.dolby.joc", listOf("audio/eac3-joc"), maxInputChannelCount = 8)),
            ),
        )

        val ex = UnsupportedCodecException(
            mimeType = "audio/eac3-joc",
            codecLabel = "Dolby Atmos (E-AC-3 JOC)",
            message = UnsupportedCodecException.buildMissingDecoderMessage(
                "audio/eac3-joc",
                "Dolby Atmos (E-AC-3 JOC)",
            ),
        )
        assertEquals(DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE, UnsupportedCodecException.DOLBY_CODEC_UNAVAILABLE)
        assertEquals(DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE, ex.dolbyStatus)
        assertTrue(ex.isDolbyCodecUnavailable)
        assertTrue(ex.message?.contains("openjoc_dec") == true)

        val aacEx = UnsupportedCodecException(
            mimeType = "audio/mp4a-latm",
            codecLabel = "AAC",
            message = UnsupportedCodecException.buildMissingDecoderMessage("audio/mp4a-latm", "AAC"),
        )
        assertEquals(DolbyDecodeStatus.NOT_DOLBY, aacEx.dolbyStatus)
        assertFalse(aacEx.isDolbyCodecUnavailable)
    }

    @Test
    fun dolbyChannelMasks_routeCleanlyThroughChannelLayoutMapper() {
        val out = FloatArray(8)

        // Dolby 7.1 (CHANNEL_OUT_7POINT1_SURROUND)
        val input71 = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f)
        ChannelLayoutMapper(
            sourceChannels = 8,
            androidChannelMask = ChannelLayoutMapper.CHANNEL_OUT_7POINT1_SURROUND,
        ).mapFrame(input71, out)
        for (i in 0 until 8) {
            assertEquals(input71[i], out[i], 1e-6f)
        }

        // Dolby 5.1 back (CHANNEL_OUT_5POINT1) & 5.1 side (CHANNEL_OUT_5POINT1_SIDE) with DUAL_SPREAD
        val input51 = floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f, 0.8f, -0.6f)
        for (mask in intArrayOf(
            ChannelLayoutMapper.CHANNEL_OUT_5POINT1,
            ChannelLayoutMapper.CHANNEL_OUT_5POINT1_SIDE,
        )) {
            val mapper = ChannelLayoutMapper(
                sourceChannels = 6,
                androidChannelMask = mask,
                initialSurround51Mapping = Surround51Mapping.DUAL_SPREAD,
            )
            mapper.mapFrame(input51, out)
            assertEquals(0.8f * ChannelLayoutMapper.SURROUND_SPLIT_GAIN, out[Speaker71.SL.channelIndex], 1e-6f)
            assertEquals(0.8f * ChannelLayoutMapper.SURROUND_SPLIT_GAIN, out[Speaker71.BL.channelIndex], 1e-6f)
            assertEquals(-0.6f * ChannelLayoutMapper.SURROUND_SPLIT_GAIN, out[Speaker71.SR.channelIndex], 1e-6f)
            assertEquals(-0.6f * ChannelLayoutMapper.SURROUND_SPLIT_GAIN, out[Speaker71.BR.channelIndex], 1e-6f)
        }
    }
}
