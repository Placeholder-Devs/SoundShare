package com.example.soundshare.devenv.experiments.hrtf.playback

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.net.Uri
import com.example.soundshare.devenv.experiments.hrtf.BackendAudioStream
import com.example.soundshare.devenv.experiments.hrtf.DolbyDecodeStatus
import com.example.soundshare.devenv.experiments.hrtf.MediaTrackInfo
import com.example.soundshare.devenv.experiments.hrtf.MultichannelDecoderBackend
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping

/**
 * Pure-Kotlin snapshot of an Android `MediaCodecInfo` entry for unit-testable decoder ranking.
 */
data class DecoderCandidate(
    val name: String,
    val supportedTypes: List<String>,
    val maxInputChannelCount: Int = 2,
    val isHardwareAccelerated: Boolean = false,
    val isSoftwareOnly: Boolean = false,
    val isVendor: Boolean = false,
)

/**
 * Dolby & multichannel `MediaCodec` track ranking, decoder probing, and selection configuration.
 *
 * Track selection prefers multichannel surround tracks (`>= 6` channels) over stereo, and ranks
 * Dolby formats in priority order:
 * `audio/eac3-joc` > `audio/eac3` > `audio/ac4` > `audio/ac3` > multichannel AAC/FLAC/Opus/ALAC.
 */
object DolbyMediaCodecConfig {

    const val MIME_EAC3_JOC = "audio/eac3-joc"
    const val MIME_EAC3 = "audio/eac3"
    const val MIME_AC4 = "audio/ac4"
    const val MIME_AC3 = "audio/ac3"

    private val DOLBY_MIMES = setOf(
        MIME_EAC3_JOC,
        MIME_EAC3,
        MIME_AC4,
        MIME_AC3,
    )

    private val DOLBY_VENDOR_PREFIXES = listOf(
        "c2.dolby.",
        "omx.dolby.",
    )

    private val SOC_VENDOR_PREFIXES = listOf(
        "c2.qti.",
        "c2.sec.",
        "c2.mtk.",
        "c2.exynos.",
    )

    private val MULTICHANNEL_PCM_CAPABLE_MIMES = setOf(
        "audio/mp4a-latm",
        "audio/flac",
        "audio/opus",
        "audio/alac",
    )

    fun isDolbyMime(mimeType: String): Boolean =
        mimeType.lowercase() in DOLBY_MIMES

    /**
     * Returns priority score for [mimeType] (higher integer = higher priority).
     */
    fun rankMimeType(mimeType: String): Int = when (mimeType.lowercase()) {
        MIME_EAC3_JOC -> 100
        MIME_EAC3 -> 90
        MIME_AC4 -> 80
        MIME_AC3 -> 70
        "audio/true-hd", "audio/vnd.dts.hd", "audio/vnd.dts", "audio/dts" -> 60
        in MULTICHANNEL_PCM_CAPABLE_MIMES -> 50
        "audio/raw", "audio/vorbis" -> 30
        "audio/mpeg" -> 20
        else -> if (mimeType.lowercase().startsWith("audio/")) 10 else 0
    }

    /**
     * Selects the highest-priority audio track from [tracks].
     * Prefers multichannel tracks (`>= 6` ch) first, then [rankMimeType] (`audio/eac3-joc` >
     * `audio/eac3` > `audio/ac4` > `audio/ac3` > multichannel AAC/FLAC/Opus/ALAC), then highest
     * [MediaTrackInfo.inputChannelCount].
     */
    fun selectBestAudioTrack(tracks: List<MediaTrackInfo>): MediaTrackInfo? {
        if (tracks.isEmpty()) return null
        return tracks.sortedWith(TRACK_COMPARATOR).firstOrNull()
    }

    /**
     * Ranks [infos] supporting [mimeType] from most to least preferred.
     *
     * For Dolby MIMEs, prefers hardware/vendor Dolby decoders (`c2.dolby.*`, `omx.dolby.*`,
     * `c2.qti.*`, `c2.sec.*`, `c2.mtk.*`, `c2.exynos.*`) with `maxInputChannelCount >= 6`,
     * keeping software/fallback codecs in the returned list.
     * For non-Dolby MIMEs (e.g. `audio/mp4a-latm`), prefers multichannel-capable software decoders
     * (`c2.android.*` / `omx.google.*`) to avoid OEM stereo downmixes while keeping vendor codecs
     * as fallback candidates.
     */
    fun rankDecodersForMime(
        mimeType: String,
        infos: List<DecoderCandidate>,
    ): List<DecoderCandidate> {
        val matching = infos.filter { info ->
            info.supportedTypes.any { it.equals(mimeType, ignoreCase = true) }
        }
        if (matching.isEmpty()) return emptyList()

        val dolby = isDolbyMime(mimeType)
        return matching.sortedWith { a, b ->
            val aMulti = if (a.maxInputChannelCount >= 6) 1 else 0
            val bMulti = if (b.maxInputChannelCount >= 6) 1 else 0
            if (aMulti != bMulti) return@sortedWith bMulti.compareTo(aMulti)

            val aTier = decoderPreferenceTier(a, dolby)
            val bTier = decoderPreferenceTier(b, dolby)
            if (aTier != bTier) return@sortedWith bTier.compareTo(aTier)

            if (a.maxInputChannelCount != b.maxInputChannelCount) {
                return@sortedWith b.maxInputChannelCount.compareTo(a.maxInputChannelCount)
            }

            if (dolby && a.isHardwareAccelerated != b.isHardwareAccelerated) {
                return@sortedWith b.isHardwareAccelerated.compareTo(a.isHardwareAccelerated)
            }

            a.name.compareTo(b.name, ignoreCase = true)
        }
    }

    fun findCandidateDecoders(mimeType: String): List<DecoderCandidate> {
        val allInfos = runCatching {
            MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        }.getOrDefault(emptyArray())

        val candidates = allInfos.mapNotNull { info ->
            if (info.isEncoder) return@mapNotNull null
            val matchingType = info.supportedTypes.firstOrNull { it.equals(mimeType, ignoreCase = true) }
                ?: return@mapNotNull null
            toDecoderCandidate(info, matchingType)
        }
        return rankDecodersForMime(mimeType, candidates)
    }

    fun probeMimeFromCandidates(
        mimeType: String,
        candidates: List<DecoderCandidate>,
    ): DolbyDecodeStatus {
        if (!isDolbyMime(mimeType)) return DolbyDecodeStatus.NOT_DOLBY
        if (candidates.isEmpty()) return DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE
        return if (candidates.any { it.maxInputChannelCount >= 6 }) {
            DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE
        } else {
            DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO
        }
    }

    fun probeMime(mimeType: String): DolbyDecodeStatus {
        if (!isDolbyMime(mimeType)) return DolbyDecodeStatus.NOT_DOLBY
        var candidates = findCandidateDecoders(mimeType)
        if (candidates.isEmpty() && mimeType.equals(MIME_EAC3_JOC, ignoreCase = true)) {
            candidates = findCandidateDecoders(MIME_EAC3)
        }
        return probeMimeFromCandidates(mimeType, candidates)
    }

    fun supportsMime(mimeType: String): Boolean {
        if (findCandidateDecoders(mimeType).isNotEmpty()) return true
        return mimeType.equals(MIME_EAC3_JOC, ignoreCase = true) &&
            findCandidateDecoders(MIME_EAC3).isNotEmpty()
    }

    private fun toDecoderCandidate(info: MediaCodecInfo, matchedMime: String): DecoderCandidate {
        val maxCh = runCatching {
            info.getCapabilitiesForType(matchedMime)?.audioCapabilities?.maxInputChannelCount
        }.getOrNull()?.coerceAtLeast(1) ?: 2
        val isHw = runCatching { info.isHardwareAccelerated }.getOrDefault(false)
        val isSw = runCatching { info.isSoftwareOnly }.getOrDefault(false)
        val isVendor = runCatching { info.isVendor }.getOrDefault(false)
        return DecoderCandidate(
            name = info.name,
            supportedTypes = info.supportedTypes.toList(),
            maxInputChannelCount = maxCh,
            isHardwareAccelerated = isHw,
            isSoftwareOnly = isSw,
            isVendor = isVendor,
        )
    }

    private fun decoderPreferenceTier(candidate: DecoderCandidate, isDolby: Boolean): Int {
        val lower = candidate.name.lowercase()
        val isDolbyVendor = DOLBY_VENDOR_PREFIXES.any { lower.startsWith(it) }
        val isSocVendor = SOC_VENDOR_PREFIXES.any { lower.startsWith(it) }
        val isAndroidSw = lower.startsWith("c2.android.")
        val isGoogleSw = lower.startsWith("omx.google.")

        return if (isDolby) {
            when {
                isDolbyVendor -> 4
                isSocVendor -> 3
                (candidate.isVendor || candidate.isHardwareAccelerated) && !isAndroidSw && !isGoogleSw -> 2
                isAndroidSw -> 1
                else -> 0
            }
        } else {
            when {
                isAndroidSw -> 3
                isGoogleSw -> 2
                candidate.isSoftwareOnly -> 1
                else -> 0
            }
        }
    }

    private fun channelTier(channelCount: Int): Int = when {
        channelCount >= 6 -> 2
        channelCount in 3..5 -> 1
        else -> 0
    }

    private val TRACK_COMPARATOR = Comparator<MediaTrackInfo> { a, b ->
        val tierDiff = channelTier(b.inputChannelCount).compareTo(channelTier(a.inputChannelCount))
        if (tierDiff != 0) return@Comparator tierDiff

        val mimeDiff = rankMimeType(b.mimeType).compareTo(rankMimeType(a.mimeType))
        if (mimeDiff != 0) return@Comparator mimeDiff

        val chDiff = b.inputChannelCount.compareTo(a.inputChannelCount)
        if (chDiff != 0) return@Comparator chDiff

        val srDiff = b.inputSampleRate.compareTo(a.inputSampleRate)
        if (srDiff != 0) return@Comparator srDiff

        a.trackIndex.compareTo(b.trackIndex)
    }
}

/**
 * [MultichannelDecoderBackend] backed by Android `MediaExtractor` + `MediaCodec` and
 * [LocalAudioSourceFactory].
 */
class AndroidMediaCodecBackend(
    private val context: Context,
) : MultichannelDecoderBackend {

    override val backendName: String = "Android MediaCodec"

    override fun supportsMime(mimeType: String): Boolean =
        DolbyMediaCodecConfig.supportsMime(mimeType)

    override fun probeMime(mimeType: String): DolbyDecodeStatus =
        DolbyMediaCodecConfig.probeMime(mimeType)

    override fun open(
        uriString: String,
        displayName: String,
        requestedTrackIndex: Int?,
        initialMapping: Surround51Mapping,
    ): Result<BackendAudioStream> = LocalAudioSourceFactory.openSong(
        context = context,
        uri = Uri.parse(uriString),
        displayName = displayName,
        trackIndex = requestedTrackIndex,
        surround51Mapping = initialMapping,
    ).map { opened ->
        BackendAudioStream(
            source = opened.source,
            songInfo = opened.songInfo,
        )
    }
}
