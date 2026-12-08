package com.example.soundshare.devenv.experiments.hrtf.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.example.soundshare.devenv.experiments.hrtf.AtmosOamdFrame
import com.example.soundshare.devenv.experiments.hrtf.DolbyDecodeStatus
import com.example.soundshare.devenv.experiments.hrtf.LoadedSongInfo
import com.example.soundshare.devenv.experiments.hrtf.MediaTrackInfo
import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import com.example.soundshare.devenv.experiments.hrtf.atmos.AtmosOamdParser
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max

/**
 * Thrown when the device lacks a `MediaCodec` decoder capable of decoding the selected audio
 * track MIME type (e.g. `audio/eac3-joc`, `audio/eac3`, `audio/ac3`, `audio/ac4`).
 */
class UnsupportedCodecException(
    val mimeType: String,
    val codecLabel: String,
    message: String,
    cause: Throwable? = null,
    val dolbyStatus: DolbyDecodeStatus = if (DolbyMediaCodecConfig.isDolbyMime(mimeType)) {
        DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE
    } else {
        DolbyDecodeStatus.NOT_DOLBY
    },
) : Exception(message, cause) {
    val isDolbyCodecUnavailable: Boolean
        get() = dolbyStatus == DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE

    companion object {
        val DOLBY_CODEC_UNAVAILABLE: DolbyDecodeStatus = DolbyDecodeStatus.DOLBY_CODEC_UNAVAILABLE

        fun buildMissingDecoderMessage(mimeType: String, codecLabel: String): String =
            if (DolbyMediaCodecConfig.isDolbyMime(mimeType)) {
                "This device has no Dolby MediaCodec decoder for $codecLabel ($mimeType). " +
                    "The openjoc_dec Rust JNI bridge can decode this stream on main when Android MediaCodec lacks Dolby support; " +
                    "in devenv, try converting to 5.1/7.1 AAC (.m4a/.mp4) or FLAC/WAV."
            } else {
                "This device has no decoder for $codecLabel ($mimeType). " +
                    "Try converting to 5.1/7.1 AAC (.m4a/.mp4) or FLAC/WAV."
            }
    }
}

/**
 * [MultichannelAudioSource] backed by Android [MediaExtractor] + [MediaCodec] for local
 * `.m4a`, `.mp4`, `.flac`, `.mka`, `.aac`, `.opus`, `.mp3`, `.eac3`, etc.
 *
 * Features:
 * - Scans all `audio` MIME tracks and auto-selects the highest-channel-count track (`7.1 > 5.1 > stereo`)
 *   unless `requestedTrackIndex` is provided.
 * - Requests multichannel output (`max-output-channel-count = 8`) and neutral AAC DRC.
 * - Probes `INFO_OUTPUT_FORMAT_CHANGED` and automatically retries an alternate decoder from
 *   `MediaCodecList(ALL_CODECS)` (preferring `c2.android.*` software decoders) if a 6+/8-ch track
 *   is silently downmixed to stereo by the default decoder.
 * - Decodes & resamples on a dedicated background thread into a lock-free [MultichannelRingBuffer]
 *   so [readBlock] on the real-time audio thread is allocation-free and non-blocking.
 * - Supports seek, looping, dynamic [Surround51Mapping], and accurate [positionMs] / [durationMs].
 */
class MediaCodecPcmDecoder(
    context: Context,
    uri: Uri,
    override val displayName: String,
    requestedTrackIndex: Int? = null,
    initialSurround51Mapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD,
) : MultichannelAudioSource {

    override val sampleRate: Int = TARGET_SAMPLE_RATE

    private val baseSongInfo: LoadedSongInfo

    val songInfo: LoadedSongInfo
        get() = if (oamdParser.detectedJoc && !baseSongInfo.isDolbyAtmosJoc) {
            baseSongInfo.copy(isDolbyAtmosJoc = true)
        } else {
            baseSongInfo
        }

    @Volatile
    private var sourceChannelCount: Int

    @Volatile
    private var _activeSpeakerMask: Int = 0

    override val activeSpeakerMask: Int
        get() = _activeSpeakerMask

    override val durationMs: Long

    @Volatile
    private var _positionMs: Long = 0L

    override val positionMs: Long
        get() = _positionMs

    @Volatile
    private var looping: Boolean = true

    private val pingOverlay = SpeakerPingOverlay(0x4D434443L)

    override val channelCount: Int
        get() = if (pingOverlay.isActive) NUM_71_CHANNELS else sourceChannelCount

    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    private val audioTrackIndex: Int

    @Volatile
    private var decodedSampleRate: Int

    @Volatile
    private var decodedChannels: Int

    @Volatile
    private var pcmEncoding: Int = AudioFormat.ENCODING_PCM_16BIT

    @Volatile
    private var layoutMapper: ChannelLayoutMapper

    @Volatile
    private var currentSurround51Mapping: Surround51Mapping = initialSurround51Mapping

    private val ringBuffer = MultichannelRingBuffer(
        capacity = MultichannelRingBuffer.DEFAULT_CAPACITY,
        channels = NUM_71_CHANNELS,
    )
    private val resampler: StreamingChannelResampler

    private val closed = AtomicBoolean(false)
    private val resetRequested = AtomicBoolean(false)
    private val hasPrimed = AtomicBoolean(false)
    private val pendingSeekUs = AtomicLong(-1L)
    private val anchorPosMs = AtomicLong(0L)
    private val framesConsumedSinceAnchor = AtomicLong(0L)

    @Volatile
    private var awaitingPostSeekPts = false

    @Volatile
    private var playbackEnded = false

    private val wakeLock = Object()
    private val pingSpeakerScratch = arrayOfNulls<Speaker71>(1)

    private val oamdParser = AtmosOamdParser()
    private val oamdTimeline = AtmosObjectTimeline()
    private var oamdSampleScratch = ByteArray(INITIAL_OAMD_SCRATCH_BYTES)
    private val isEac3OrJocTrack: Boolean

    private val decoderThread: Thread

    init {
        val appContext = context.applicationContext ?: context
        var configuredCodec: MediaCodec? = null
        try {
            extractor.setDataSource(appContext, uri, null)

            val audioTracks = mutableListOf<MediaTrackInfo>()
            val trackFormats = mutableMapOf<Int, MediaFormat>()
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) {
                    val ch = fmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2).coerceAtLeast(1)
                    val sr = fmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, TARGET_SAMPLE_RATE)
                    val lang = if (fmt.containsKey(MediaFormat.KEY_LANGUAGE)) {
                        fmt.getString(MediaFormat.KEY_LANGUAGE)
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
                    } else {
                        null
                    }
                    audioTracks.add(
                        MediaTrackInfo(
                            trackIndex = i,
                            mimeType = mime,
                            codecLabel = codecLabelForMime(mime),
                            inputChannelCount = ch,
                            inputSampleRate = sr,
                            language = lang,
                        ),
                    )
                    trackFormats[i] = fmt
                }
            }

            if (audioTracks.isEmpty()) {
                throw IllegalArgumentException("No audio track found in $displayName")
            }

            val selectedTrack = if (requestedTrackIndex != null) {
                audioTracks.firstOrNull { it.trackIndex == requestedTrackIndex }
                    ?: throw IllegalArgumentException(
                        "Audio track #$requestedTrackIndex not found in $displayName",
                    )
            } else {
                DolbyMediaCodecConfig.selectBestAudioTrack(audioTracks) ?: audioTracks.first()
            }

            audioTrackIndex = selectedTrack.trackIndex
            val rawTrackFormat = trackFormats.getValue(audioTrackIndex)
            val mime = selectedTrack.mimeType

            extractor.selectTrack(audioTrackIndex)
            decodedSampleRate = selectedTrack.inputSampleRate
            decodedChannels = selectedTrack.inputChannelCount
            sourceChannelCount = decodedChannels

            val initialMask = rawTrackFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_MASK, 0)
            layoutMapper = ChannelLayoutMapper(
                sourceChannels = decodedChannels,
                androidChannelMask = initialMask,
                initialSurround51Mapping = currentSurround51Mapping,
            )

            val metadata = extractMetadataSafely(
                context = appContext,
                uri = uri,
                displayName = displayName,
                fallbackDurationUs = rawTrackFormat.getLongOrDefault(MediaFormat.KEY_DURATION, 0L),
                mime = mime,
            )
            durationMs = metadata.durationMs
            isEac3OrJocTrack = isEac3OrAtmosTrack(
                mime = mime,
                displayName = displayName,
                containerExt = metadata.containerExt,
            )

            var decodeMime = mime
            var decodeFormat = rawTrackFormat
            var decoders = DolbyMediaCodecConfig.findCandidateDecoders(decodeMime)
            if (decoders.isEmpty() && mime.equals(DolbyMediaCodecConfig.MIME_EAC3_JOC, ignoreCase = true)) {
                val eac3Candidates = DolbyMediaCodecConfig.findCandidateDecoders(DolbyMediaCodecConfig.MIME_EAC3)
                if (eac3Candidates.isNotEmpty()) {
                    decodeMime = DolbyMediaCodecConfig.MIME_EAC3
                    decodeFormat = MediaFormat(rawTrackFormat).apply {
                        setString(MediaFormat.KEY_MIME, DolbyMediaCodecConfig.MIME_EAC3)
                    }
                    decoders = eac3Candidates
                }
            }

            val firstCodec = openFirstWorkingDecoder(
                decodeMime = decodeMime,
                codecLabel = selectedTrack.codecLabel,
                trackFormat = decodeFormat,
                candidates = decoders,
                fallbackOriginalMime = mime,
            )
            configuredCodec = firstCodec

            var activeCodec = firstCodec
            var finalProbe = probeCodecOutputFormat(activeCodec)
            applyProbedFormat(finalProbe)

            // If a multichannel (>=6ch) track was silently downmixed to stereo by the default decoder,
            // retry with alternate multichannel-capable decoders from our ranked candidate list.
            if (selectedTrack.inputChannelCount >= 6 && decodedChannels <= 2) {
                val firstCodecName = runCatching { activeCodec.name }.getOrNull()
                val alternates = decoders.filter { it.name != firstCodecName }.take(3)
                var upgradedToMultichannel = false
                for (alternate in alternates) {
                    val altCodec = runCatching {
                        runCatching { activeCodec.stop() }
                        runCatching { activeCodec.release() }
                        configuredCodec = null
                        oamdTimeline.clear()
                        oamdParser.reset()
                        extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                        createAndConfigureDecoder(
                            mime = decodeMime,
                            codecLabel = selectedTrack.codecLabel,
                            trackFormat = decodeFormat,
                            explicitCodecName = alternate.name,
                        )
                    }.getOrNull()

                    if (altCodec != null) {
                        configuredCodec = altCodec
                        activeCodec = altCodec
                        ringBuffer.clear()
                        finalProbe = probeCodecOutputFormat(activeCodec)
                        applyProbedFormat(finalProbe)
                        if (decodedChannels > 2) {
                            upgradedToMultichannel = true
                            break
                        }
                    }
                }

                if (!upgradedToMultichannel && alternates.isNotEmpty()) {
                    // Reopen primary ranked decoder cleanly from frame 0
                    runCatching { activeCodec.stop() }
                    runCatching { activeCodec.release() }
                    configuredCodec = null
                    oamdTimeline.clear()
                    oamdParser.reset()
                    extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    val fallbackCodec = createAndConfigureDecoder(
                        mime = decodeMime,
                        codecLabel = selectedTrack.codecLabel,
                        trackFormat = decodeFormat,
                        explicitCodecName = firstCodecName,
                    )
                    configuredCodec = fallbackCodec
                    activeCodec = fallbackCodec
                    ringBuffer.clear()
                    finalProbe = probeCodecOutputFormat(activeCodec)
                    applyProbedFormat(finalProbe)
                }
            }

            codec = activeCodec
            resampler = StreamingChannelResampler(
                sourceSampleRate = decodedSampleRate,
                targetSampleRate = TARGET_SAMPLE_RATE,
                channels = NUM_71_CHANNELS,
            )

            // Decode any initial buffered probe frames using final resampler + mapper
            finalProbe.pendingFirstBuffer?.let { bytes ->
                pushProbeBufferIfPresent(bytes, finalProbe.pendingFirstBufferSize)
            }

            val selectedDecoderName = runCatching { activeCodec.name }.getOrNull()
            val isAtmosJoc = mime.equals(DolbyMediaCodecConfig.MIME_EAC3_JOC, ignoreCase = true) ||
                oamdParser.detectedJoc
            val dolbyStatus = when {
                !DolbyMediaCodecConfig.isDolbyMime(mime) -> DolbyDecodeStatus.NOT_DOLBY
                decodedChannels >= 6 -> DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE
                selectedTrack.inputChannelCount >= 6 && decodedChannels <= 2 ->
                    DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO
                decodedChannels <= 2 -> DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO
                else -> DolbyDecodeStatus.DOLBY_MULTICHANNEL_NATIVE
            }
            val downmixed = selectedTrack.inputChannelCount >= 6 && decodedChannels <= 2
            baseSongInfo = LoadedSongInfo(
                uriString = uri.toString(),
                displayName = displayName,
                title = metadata.title,
                artist = metadata.artist,
                containerExt = metadata.containerExt,
                durationMs = durationMs,
                availableTracks = audioTracks,
                selectedTrackIndex = audioTrackIndex,
                decodedChannelCount = decodedChannels,
                decodedSampleRate = decodedSampleRate,
                wasDownmixedByDevice = downmixed,
                decoderName = selectedDecoderName,
                isDolbyAtmosJoc = isAtmosJoc,
                dolbyStatus = dolbyStatus,
            )
        } catch (t: Throwable) {
            runCatching { configuredCodec?.stop() }
            runCatching { configuredCodec?.release() }
            runCatching { extractor.release() }
            throw t
        }

        decoderThread = Thread(::decodeLoop, "hrtf-mediacodec").apply {
            isDaemon = true
            start()
        }
    }

    override fun triggerSpeakerPing(speaker: Speaker71) {
        pingOverlay.trigger(speaker)
    }

    override fun setSurround51Mapping(mapping: Surround51Mapping) {
        currentSurround51Mapping = mapping
        layoutMapper.setSurround51Mapping(mapping)
    }

    override fun setLooping(loop: Boolean) {
        looping = loop
        if (loop && playbackEnded && !closed.get()) {
            seekToMs(0L)
        }
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    override fun seekToMs(positionMs: Long) {
        if (closed.get()) return
        val clamped = if (durationMs > 0L) positionMs.coerceIn(0L, durationMs) else positionMs.coerceAtLeast(0L)
        _positionMs = clamped
        anchorPosMs.set(clamped)
        framesConsumedSinceAnchor.set(0L)
        hasPrimed.set(false)
        playbackEnded = false
        oamdTimeline.clear()
        oamdParser.reset()
        pendingSeekUs.set(clamped * 1000L)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    override fun getActiveChannelMask(): Int = _activeSpeakerMask

    override val hasAtmosOamdData: Boolean
        get() = oamdTimeline.hasOamdData

    override fun sampleAtmosOamdAtUs(presentationTimeUs: Long): AtmosOamdFrame? =
        if (oamdTimeline.hasOamdData) oamdTimeline.sampleFrameAt(presentationTimeUs) else null

    override fun reset() {
        if (closed.get()) return
        pingOverlay.reset()
        _activeSpeakerMask = 0
        _positionMs = 0L
        anchorPosMs.set(0L)
        framesConsumedSinceAnchor.set(0L)
        hasPrimed.set(false)
        playbackEnded = false
        oamdTimeline.clear()
        oamdParser.reset()
        resetRequested.set(true)
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(wakeLock) {
            wakeLock.notifyAll()
        }
        decoderThread.interrupt()
        runCatching { decoderThread.join(1000) }
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
        oamdTimeline.clear()
        oamdParser.reset()
        pingOverlay.reset()
        _activeSpeakerMask = 0
    }

    override fun readBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        require(outputs.size >= NUM_71_CHANNELS) { "outputs must have 8 channels" }
        if (frameCount <= 0) return 0

        val isSeekOrResetPending = resetRequested.get() || pendingSeekUs.get() >= 0L
        if (closed.get() || isSeekOrResetPending) {
            for (ch in 0 until NUM_71_CHANNELS) {
                outputs[ch].fill(0f, 0, frameCount)
            }
        } else {
            if (!hasPrimed.get()) {
                val deadlineNanos = System.nanoTime() + INITIAL_PRIME_TIMEOUT_NANOS
                while (!closed.get() &&
                    !resetRequested.get() &&
                    pendingSeekUs.get() < 0L &&
                    !playbackEnded &&
                    ringBuffer.availableRead() < minOf(frameCount, 256) &&
                    System.nanoTime() < deadlineNanos
                ) {
                    Thread.sleep(1)
                }
                hasPrimed.set(true)
            }

            if (resetRequested.get() || pendingSeekUs.get() >= 0L) {
                for (ch in 0 until NUM_71_CHANNELS) {
                    outputs[ch].fill(0f, 0, frameCount)
                }
            } else {
                val copied = ringBuffer.readBlock(outputs, frameCount)
                if (copied > 0) {
                    val totalConsumed = framesConsumedSinceAnchor.addAndGet(copied.toLong())
                    val rawPos = anchorPosMs.get() + (totalConsumed * 1000L) / TARGET_SAMPLE_RATE.toLong()
                    _positionMs = if (durationMs > 0L) {
                        if (looping) rawPos % durationMs else rawPos.coerceIn(0L, durationMs)
                    } else {
                        rawPos.coerceAtLeast(0L)
                    }
                } else if (playbackEnded && !looping && durationMs > 0L) {
                    _positionMs = durationMs
                }
            }
        }

        val mask = applyPingAndComputeSpeakerMask(
            outputs = outputs,
            frameCount = frameCount,
            pingOverlay = pingOverlay,
            pingSpeakerScratch = pingSpeakerScratch,
        )
        _activeSpeakerMask = mask
        return mask
    }

    private fun pushProbeBufferIfPresent(bytes: ByteArray, size: Int) {
        if (size <= 0) return
        val buf = ByteBuffer.wrap(bytes, 0, size).order(ByteOrder.LITTLE_ENDIAN)
        val frameScratch = FloatArray(NUM_71_CHANNELS)
        val outFrameScratch = FloatArray(NUM_71_CHANNELS)
        pushPcmBuffer(buf, size, resampler, frameScratch, outFrameScratch)
    }

    private fun applyProbedFormat(probe: ProbeResult) {
        if (probe.formatChanged) {
            decodedSampleRate = probe.sampleRate
            decodedChannels = probe.channels
            sourceChannelCount = probe.channels
            pcmEncoding = probe.pcmEncoding
            layoutMapper = ChannelLayoutMapper(
                sourceChannels = probe.channels,
                androidChannelMask = probe.channelMask,
                initialSurround51Mapping = currentSurround51Mapping,
            )
        }
    }

    private fun probeCodecOutputFormat(targetCodec: MediaCodec): ProbeResult {
        val info = MediaCodec.BufferInfo()
        val deadlineNanos = System.nanoTime() + PROBE_TIMEOUT_NANOS
        var inputEos = false
        var formatChanged = false
        var sampleRate = decodedSampleRate
        var channels = decodedChannels
        var encoding = pcmEncoding
        var channelMask = 0

        while (System.nanoTime() < deadlineNanos) {
            if (!inputEos) {
                val inIdx = targetCodec.dequeueInputBuffer(PROBE_DEQUEUE_TIMEOUT_US)
                if (inIdx >= 0) {
                    val inBuf = targetCodec.getInputBuffer(inIdx)
                    if (inBuf != null) {
                        inBuf.clear()
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        if (sampleSize < 0) {
                            targetCodec.queueInputBuffer(
                                inIdx,
                                0,
                                0,
                                0L,
                                MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                            )
                            inputEos = true
                        } else {
                            val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                            if (sampleSize > 0) {
                                tapAtmosOamdSample(inBuf, sampleSize, ptsUs)
                            }
                            targetCodec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                            extractor.advance()
                        }
                    }
                }
            }

            val outIdx = targetCodec.dequeueOutputBuffer(info, PROBE_DEQUEUE_TIMEOUT_US)
            when {
                outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val newFmt = targetCodec.outputFormat
                    sampleRate = newFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                    channels = newFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                        .coerceAtLeast(1)
                    encoding = newFmt.getIntegerOrDefault(
                        MediaFormat.KEY_PCM_ENCODING,
                        AudioFormat.ENCODING_PCM_16BIT,
                    )
                    channelMask = newFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_MASK, 0)
                    formatChanged = true
                    return ProbeResult(
                        formatChanged = true,
                        sampleRate = sampleRate,
                        channels = channels,
                        pcmEncoding = encoding,
                        channelMask = channelMask,
                    )
                }

                outIdx >= 0 -> {
                    // Some devices emit an output buffer before or without INFO_OUTPUT_FORMAT_CHANGED
                    val outFmt = runCatching { targetCodec.outputFormat }.getOrNull()
                    if (outFmt != null) {
                        sampleRate = outFmt.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        channels = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channels)
                            .coerceAtLeast(1)
                        encoding = outFmt.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        channelMask = outFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_MASK, 0)
                        formatChanged = true
                    }
                    var copyBytes: ByteArray? = null
                    var copySize = 0
                    val outBuf = targetCodec.getOutputBuffer(outIdx)
                    if (outBuf != null && info.size > 0) {
                        outBuf.position(info.offset)
                        outBuf.limit(info.offset + info.size)
                        copyBytes = ByteArray(info.size)
                        outBuf.get(copyBytes)
                        copySize = info.size
                    }
                    targetCodec.releaseOutputBuffer(outIdx, false)
                    return ProbeResult(
                        formatChanged = formatChanged,
                        sampleRate = sampleRate,
                        channels = channels,
                        pcmEncoding = encoding,
                        channelMask = channelMask,
                        pendingFirstBuffer = copyBytes,
                        pendingFirstBufferSize = copySize,
                    )
                }
            }
        }

        return ProbeResult(
            formatChanged = false,
            sampleRate = sampleRate,
            channels = channels,
            pcmEncoding = encoding,
            channelMask = channelMask,
        )
    }

    private fun decodeLoop() {
        val bufferInfo = MediaCodec.BufferInfo()
        val frameScratch = FloatArray(NUM_71_CHANNELS)
        val outFrameScratch = FloatArray(NUM_71_CHANNELS)
        var inputEos = false

        try {
            while (!closed.get()) {
                val requestedSeekUs = pendingSeekUs.getAndSet(-1L)
                if (requestedSeekUs >= 0L) {
                    runCatching { codec.flush() }
                    runCatching { extractor.seekTo(requestedSeekUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
                    oamdTimeline.clear()
                    oamdParser.reset()
                    resampler.reset()
                    ringBuffer.clear()
                    inputEos = false
                    playbackEnded = false
                    awaitingPostSeekPts = true
                    framesConsumedSinceAnchor.set(0L)
                    anchorPosMs.set(requestedSeekUs / 1000L)
                    continue
                }

                if (resetRequested.getAndSet(false)) {
                    runCatching { codec.flush() }
                    runCatching { extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC) }
                    oamdTimeline.clear()
                    oamdParser.reset()
                    resampler.reset()
                    ringBuffer.clear()
                    inputEos = false
                    playbackEnded = false
                    awaitingPostSeekPts = false
                    framesConsumedSinceAnchor.set(0L)
                    anchorPosMs.set(0L)
                    continue
                }

                if (playbackEnded && !looping) {
                    synchronized(wakeLock) {
                        if (!closed.get() &&
                            pendingSeekUs.get() < 0L &&
                            !resetRequested.get() &&
                            playbackEnded &&
                            !looping
                        ) {
                            wakeLock.wait(25)
                        }
                    }
                    continue
                }

                // Avoid spinning when ring buffer is nearly full
                if (ringBuffer.availableWrite() < 512) {
                    synchronized(wakeLock) {
                        if (!closed.get() &&
                            pendingSeekUs.get() < 0L &&
                            !resetRequested.get() &&
                            ringBuffer.availableWrite() < 512
                        ) {
                            wakeLock.wait(3)
                        }
                    }
                    continue
                }

                if (!inputEos) {
                    val inIdx = codec.dequeueInputBuffer(DEQUEUE_TIMEOUT_US)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            inBuf.clear()
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputEos = true
                            } else {
                                val ptsUs = extractor.sampleTime.coerceAtLeast(0L)
                                if (sampleSize > 0) {
                                    tapAtmosOamdSample(inBuf, sampleSize, ptsUs)
                                }
                                codec.queueInputBuffer(inIdx, 0, sampleSize, ptsUs, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, DEQUEUE_TIMEOUT_US)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFmt = codec.outputFormat
                        decodedSampleRate = newFmt.getIntegerOrDefault(
                            MediaFormat.KEY_SAMPLE_RATE,
                            decodedSampleRate,
                        )
                        decodedChannels = newFmt.getIntegerOrDefault(
                            MediaFormat.KEY_CHANNEL_COUNT,
                            decodedChannels,
                        ).coerceAtLeast(1)
                        sourceChannelCount = decodedChannels
                        pcmEncoding = newFmt.getIntegerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                        val mask = newFmt.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_MASK, 0)
                        layoutMapper = ChannelLayoutMapper(
                            sourceChannels = decodedChannels,
                            androidChannelMask = mask,
                            initialSurround51Mapping = currentSurround51Mapping,
                        )
                        resampler.reconfigure(decodedSampleRate)
                    }

                    outIdx >= 0 -> {
                        if (awaitingPostSeekPts && bufferInfo.size > 0) {
                            val actualPtsMs = (bufferInfo.presentationTimeUs / 1000L).coerceAtLeast(0L)
                            anchorPosMs.set(actualPtsMs)
                            framesConsumedSinceAnchor.set(0L)
                            _positionMs = actualPtsMs
                            awaitingPostSeekPts = false
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            pushPcmBuffer(
                                buffer = outBuf,
                                byteSize = bufferInfo.size,
                                resampler = resampler,
                                frameScratch = frameScratch,
                                outFrameScratch = outFrameScratch,
                            )
                        }
                        codec.releaseOutputBuffer(outIdx, false)

                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            if (looping) {
                                codec.flush()
                                oamdParser.reset()
                                extractor.seekTo(0L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                                inputEos = false
                            } else {
                                playbackEnded = true
                            }
                        }
                    }
                }
            }
        } catch (_: InterruptedException) {
            // Normal shutdown
        } catch (_: IllegalStateException) {
            // Codec released during shutdown
        }
    }

    private fun pushPcmBuffer(
        buffer: ByteBuffer,
        byteSize: Int,
        resampler: StreamingChannelResampler,
        frameScratch: FloatArray,
        outFrameScratch: FloatArray,
    ) {
        val mapper = layoutMapper
        val encoding = pcmEncoding
        val bytesPerSample = ChannelLayoutMapper.bytesPerSample(encoding)
        val frameBytes = bytesPerSample * mapper.sourceChannels
        if (frameBytes <= 0) return
        val totalFrames = byteSize / frameBytes

        for (f in 0 until totalFrames) {
            if (closed.get() || resetRequested.get() || pendingSeekUs.get() >= 0L) return
            mapper.decodeAndMapFrame(buffer, encoding, frameScratch)
            resampler.pushInputFrame(frameScratch)
            while (resampler.canProduceOutput()) {
                if (closed.get() || resetRequested.get() || pendingSeekUs.get() >= 0L) return
                while (ringBuffer.availableWrite() <= 0) {
                    if (closed.get() || resetRequested.get() || pendingSeekUs.get() >= 0L) return
                    synchronized(wakeLock) {
                        if (!closed.get() &&
                            !resetRequested.get() &&
                            pendingSeekUs.get() < 0L &&
                            ringBuffer.availableWrite() <= 0
                        ) {
                            wakeLock.wait(2)
                        }
                    }
                }
                resampler.popOutputFrame(outFrameScratch)
                ringBuffer.writeFrame(outFrameScratch)
            }
        }
    }

    private fun tapAtmosOamdSample(
        inBuf: ByteBuffer,
        sampleSize: Int,
        presentationTimeUs: Long,
    ) {
        if (!isEac3OrJocTrack || sampleSize <= 0) return
        if (oamdSampleScratch.size < sampleSize) {
            oamdSampleScratch = ByteArray(sampleSize)
        }
        val dup = inBuf.duplicate()
        val readable = minOf(sampleSize, dup.capacity())
        if (readable <= 0) return
        dup.clear()
        dup.limit(readable)
        dup.get(oamdSampleScratch, 0, readable)

        val frames = try {
            oamdParser.parseSample(oamdSampleScratch, readable, presentationTimeUs)
        } catch (_: Throwable) {
            emptyList()
        }
        if (frames.isNotEmpty()) {
            oamdTimeline.pushFrames(frames)
        }
    }

    private data class ProbeResult(
        val formatChanged: Boolean,
        val sampleRate: Int,
        val channels: Int,
        val pcmEncoding: Int,
        val channelMask: Int,
        val pendingFirstBuffer: ByteArray? = null,
        val pendingFirstBufferSize: Int = 0,
    )

    private data class ExtractedSongMetadata(
        val title: String?,
        val artist: String?,
        val durationMs: Long,
        val containerExt: String,
    )

    companion object {
        private const val DEQUEUE_TIMEOUT_US = 5_000L
        private const val PROBE_DEQUEUE_TIMEOUT_US = 10_000L
        private const val PROBE_TIMEOUT_NANOS = 450_000_000L // 450 ms
        private const val INITIAL_PRIME_TIMEOUT_NANOS = 60_000_000L // 60 ms
        private const val INITIAL_OAMD_SCRATCH_BYTES = 16_384

        private fun isEac3OrAtmosTrack(
            mime: String,
            displayName: String,
            containerExt: String,
        ): Boolean =
            mime.equals(DolbyMediaCodecConfig.MIME_EAC3_JOC, ignoreCase = true) ||
                mime.equals(DolbyMediaCodecConfig.MIME_EAC3, ignoreCase = true) ||
                containerExt.equals("ec3", ignoreCase = true) ||
                displayName.endsWith(".ec3", ignoreCase = true)

        private const val KEY_MAX_OUTPUT_CHANNEL_COUNT = "max-output-channel-count"
        private const val KEY_AAC_DRC_EFFECT_TYPE = "aac-drc-effect-type"
        private const val KEY_AAC_DRC_BOOST_LEVEL = "aac-drc-boost-level"
        private const val KEY_AAC_DRC_CUT_LEVEL = "aac-drc-cut-level"

        fun codecLabelForMime(mimeType: String): String = when (mimeType.lowercase()) {
            "audio/mp4a-latm" -> "AAC"
            "audio/eac3-joc" -> "Dolby Atmos (E-AC-3 JOC)"
            "audio/eac3" -> "E-AC-3"
            "audio/ac3" -> "AC-3"
            "audio/ac4" -> "AC-4"
            "audio/flac" -> "FLAC"
            "audio/opus" -> "Opus"
            "audio/alac" -> "ALAC"
            "audio/mpeg" -> "MP3"
            "audio/vorbis" -> "Vorbis"
            "audio/raw" -> "PCM"
            "audio/true-hd" -> "TrueHD"
            "audio/dts", "audio/vnd.dts", "audio/vnd.dts.hd" -> "DTS"
            else -> mimeType.removePrefix("audio/").uppercase()
        }

        private fun openFirstWorkingDecoder(
            decodeMime: String,
            codecLabel: String,
            trackFormat: MediaFormat,
            candidates: List<DecoderCandidate>,
            fallbackOriginalMime: String,
        ): MediaCodec {
            if (candidates.isEmpty()) {
                return createAndConfigureDecoder(
                    mime = decodeMime,
                    codecLabel = codecLabel,
                    trackFormat = trackFormat,
                    explicitCodecName = null,
                    reportMime = fallbackOriginalMime,
                )
            }

            var lastError: Throwable? = null
            for (candidate in candidates) {
                try {
                    return createAndConfigureDecoder(
                        mime = decodeMime,
                        codecLabel = codecLabel,
                        trackFormat = trackFormat,
                        explicitCodecName = candidate.name,
                        reportMime = fallbackOriginalMime,
                    )
                } catch (t: Throwable) {
                    lastError = t
                }
            }

            return try {
                createAndConfigureDecoder(
                    mime = decodeMime,
                    codecLabel = codecLabel,
                    trackFormat = trackFormat,
                    explicitCodecName = null,
                    reportMime = fallbackOriginalMime,
                )
            } catch (t: Throwable) {
                throw UnsupportedCodecException(
                    mimeType = fallbackOriginalMime,
                    codecLabel = codecLabel,
                    message = UnsupportedCodecException.buildMissingDecoderMessage(
                        mimeType = fallbackOriginalMime,
                        codecLabel = codecLabel,
                    ),
                    cause = lastError ?: t,
                )
            }
        }

        private fun createAndConfigureDecoder(
            mime: String,
            codecLabel: String,
            trackFormat: MediaFormat,
            explicitCodecName: String?,
            reportMime: String = mime,
        ): MediaCodec {
            val candidates = DolbyMediaCodecConfig.findCandidateDecoders(mime)
            val codec = try {
                if (explicitCodecName != null) {
                    MediaCodec.createByCodecName(explicitCodecName)
                } else {
                    MediaCodec.createDecoderByType(mime)
                }
            } catch (t: Throwable) {
                if (candidates.isEmpty()) {
                    throw UnsupportedCodecException(
                        mimeType = reportMime,
                        codecLabel = codecLabel,
                        message = UnsupportedCodecException.buildMissingDecoderMessage(
                            mimeType = reportMime,
                            codecLabel = codecLabel,
                        ),
                        cause = t,
                    )
                }
                throw t
            }

            try {
                // Attempt full multichannel + neutral DRC configuration first
                val configured = tryConfigureWithOptionalKeys(codec, trackFormat, mime)
                if (!configured) {
                    codec.configure(trackFormat, null, null, 0)
                }
                codec.start()
                return codec
            } catch (t: Throwable) {
                runCatching { codec.release() }
                if (candidates.isEmpty()) {
                    throw UnsupportedCodecException(
                        mimeType = reportMime,
                        codecLabel = codecLabel,
                        message = UnsupportedCodecException.buildMissingDecoderMessage(
                            mimeType = reportMime,
                            codecLabel = codecLabel,
                        ),
                        cause = t,
                    )
                }
                throw t
            }
        }

        private fun tryConfigureWithOptionalKeys(
            codec: MediaCodec,
            baseFormat: MediaFormat,
            mime: String,
        ): Boolean {
            return try {
                val copy = MediaFormat(baseFormat)
                copy.setInteger(KEY_MAX_OUTPUT_CHANNEL_COUNT, NUM_71_CHANNELS)
                val lowerMime = mime.lowercase()
                if (lowerMime.contains("mp4a") ||
                    lowerMime.contains("aac") ||
                    DolbyMediaCodecConfig.isDolbyMime(lowerMime)
                ) {
                    copy.setInteger(KEY_AAC_DRC_EFFECT_TYPE, 0)
                    copy.setInteger(KEY_AAC_DRC_BOOST_LEVEL, 0)
                    copy.setInteger(KEY_AAC_DRC_CUT_LEVEL, 0)
                }
                codec.configure(copy, null, null, 0)
                true
            } catch (_: Throwable) {
                try {
                    val fallback = MediaFormat(baseFormat)
                    fallback.setInteger(KEY_MAX_OUTPUT_CHANNEL_COUNT, NUM_71_CHANNELS)
                    codec.configure(fallback, null, null, 0)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }

        private fun extractMetadataSafely(
            context: Context,
            uri: Uri,
            displayName: String,
            fallbackDurationUs: Long,
            mime: String,
        ): ExtractedSongMetadata {
            var title: String? = null
            var artist: String? = null
            var retrieverDurationMs = 0L

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, uri)
                title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    ?.trim()?.takeIf { it.isNotEmpty() }
                artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                    ?.trim()?.takeIf { it.isNotEmpty() }
                retrieverDurationMs = retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
                    ?.coerceAtLeast(0L)
                    ?: 0L
            } catch (_: Throwable) {
                // Metadata is optional; fall back to format duration and displayName
            } finally {
                runCatching { retriever.release() }
            }

            val formatDurationMs = (fallbackDurationUs / 1000L).coerceAtLeast(0L)
            val resolvedDurationMs = max(retrieverDurationMs, formatDurationMs)

            val extFromName = displayName.substringAfterLast('.', "").lowercase()
                .takeIf { it.isNotBlank() && it != displayName.lowercase() }
            val extFromMime = when (mime.lowercase()) {
                "audio/mp4a-latm" -> "m4a"
                "audio/flac" -> "flac"
                "audio/opus" -> "opus"
                "audio/mpeg" -> "mp3"
                "audio/eac3", "audio/eac3-joc", "audio/ac3", "audio/ac4" -> "mp4"
                else -> "audio"
            }
            return ExtractedSongMetadata(
                title = title,
                artist = artist,
                durationMs = resolvedDurationMs,
                containerExt = extFromName ?: extFromMime,
            )
        }

        private fun MediaFormat.getIntegerOrDefault(key: String, defaultValue: Int): Int =
            if (containsKey(key)) getInteger(key) else defaultValue

        private fun MediaFormat.getLongOrDefault(key: String, defaultValue: Long): Long =
            if (containsKey(key)) getLong(key) else defaultValue
    }
}
