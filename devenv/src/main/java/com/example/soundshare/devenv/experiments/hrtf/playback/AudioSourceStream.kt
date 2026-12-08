package com.example.soundshare.devenv.experiments.hrtf.playback

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.example.soundshare.devenv.experiments.hrtf.DolbyDecodeStatus
import com.example.soundshare.devenv.experiments.hrtf.LoadedSongInfo
import com.example.soundshare.devenv.experiments.hrtf.MediaTrackInfo
import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * Streaming `.wav` [MultichannelAudioSource] that decodes 2.0 / 5.1 / 7.1 PCM (16/24/32-bit)
 * and IEEE float (32/64-bit) audio, resamples to 48,000 Hz, seeks, loops cleanly on EOF, and
 * supports live [triggerSpeakerPing] overlay without heap allocations in [readBlock].
 */
class AudioSourceStream(
    override val displayName: String,
    private val openStream: () -> InputStream,
) : MultichannelAudioSource {

    override val sampleRate: Int = TARGET_SAMPLE_RATE

    val sourceSampleRate: Int
    val sourceChannelCount: Int
    val bitsPerSample: Int
    val channelMap: IntArray

    private val blockAlign: Int
    private val encoding: WavEncoding
    private val dataOffsetBytes: Long
    private val dataSizeBytes: Long
    private val totalSourceFrames: Long

    private var activeStream: InputStream
    private var dataBytesRemaining: Long
    private var sourceFramesConsumed: Long = 0L

    private val layoutMapper: ChannelLayoutMapper
    private val resampler: StreamingChannelResampler
    private val pingOverlay = SpeakerPingOverlay(0x57415650L)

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

    private var ended: Boolean = false

    override val channelCount: Int
        get() = if (pingOverlay.isActive) NUM_71_CHANNELS else sourceChannelCount

    // Pre-allocated streaming & scratch buffers (zero allocations in readBlock)
    private val chunkBuffer: ByteArray
    private var chunkReadPos = 0
    private var chunkValidBytes = 0
    private val rawSampleScratch: FloatArray
    private val frameScratch = FloatArray(NUM_71_CHANNELS)
    private val pingSpeakerScratch = arrayOfNulls<Speaker71>(1)

    @Volatile
    private var closed = false

    init {
        val stream = BufferedInputStream(openStream(), STREAM_BUFFER_BYTES)
        var parsed: ParsedWavHeader? = null
        try {
            parsed = parseHeader(stream)
        } catch (t: Throwable) {
            runCatching { stream.close() }
            throw t
        }

        activeStream = stream
        sourceSampleRate = parsed.sampleRate
        sourceChannelCount = parsed.channels
        bitsPerSample = parsed.bitsPerSample
        blockAlign = parsed.blockAlign
        encoding = parsed.encoding
        dataOffsetBytes = parsed.dataOffsetBytes
        dataSizeBytes = parsed.dataSizeBytes
        dataBytesRemaining = parsed.dataSizeBytes
        totalSourceFrames = (dataSizeBytes / blockAlign.toLong()).coerceAtLeast(1L)
        durationMs = (totalSourceFrames * 1000L) / sourceSampleRate.toLong()

        val androidMask = ChannelLayoutMapper.waveMaskToAndroidMask(parsed.channelMask)
        layoutMapper = ChannelLayoutMapper(
            sourceChannels = sourceChannelCount,
            androidChannelMask = androidMask,
            initialSurround51Mapping = Surround51Mapping.BACK_ONLY,
        )
        channelMap = layoutMapper.rawChannelMap
        resampler = StreamingChannelResampler(sourceSampleRate, TARGET_SAMPLE_RATE, NUM_71_CHANNELS)
        rawSampleScratch = FloatArray(sourceChannelCount)

        val bufFrames = 256
        chunkBuffer = ByteArray(maxOf(4096, blockAlign * bufFrames))
    }

    override fun triggerSpeakerPing(speaker: Speaker71) {
        pingOverlay.trigger(speaker)
    }

    override fun setSurround51Mapping(mapping: Surround51Mapping) {
        layoutMapper.setSurround51Mapping(mapping)
    }

    @Synchronized
    override fun setLooping(loop: Boolean) {
        looping = loop
        if (loop && ended && !closed) {
            ended = false
            if (dataBytesRemaining <= 0L) {
                reopenAtOffset(0L, 0L)
            }
        }
    }

    @Synchronized
    override fun seekToMs(positionMs: Long) {
        if (closed) return
        val clampedMs = positionMs.coerceIn(0L, durationMs.coerceAtLeast(0L))
        val targetFrame = ((clampedMs * sourceSampleRate.toLong()) / 1000L)
            .coerceIn(0L, totalSourceFrames)
        val byteOffset = (targetFrame * blockAlign.toLong()).coerceIn(0L, dataSizeBytes)
        resampler.reset()
        ended = false
        reopenAtOffset(byteOffset, targetFrame)
        _positionMs = ((targetFrame * 1000L) / sourceSampleRate.toLong()).coerceIn(0L, durationMs)
    }

    override fun getActiveChannelMask(): Int = _activeSpeakerMask

    @Synchronized
    override fun reset() {
        if (closed) return
        pingOverlay.reset()
        resampler.reset()
        ended = false
        _activeSpeakerMask = 0
        reopenAtOffset(0L, 0L)
        _positionMs = 0L
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        runCatching { activeStream.close() }
        pingOverlay.reset()
        _activeSpeakerMask = 0
    }

    @Synchronized
    override fun readBlock(outputs: Array<FloatArray>, frameCount: Int): Int {
        require(outputs.size >= NUM_71_CHANNELS) { "outputs must have 8 channels" }
        if (frameCount <= 0) return 0

        if (closed) {
            for (ch in 0 until NUM_71_CHANNELS) outputs[ch].fill(0f, 0, frameCount)
            _activeSpeakerMask = 0
            return 0
        }

        for (i in 0 until frameCount) {
            while (!resampler.canProduceOutput()) {
                if (!readNextSourceFrame(frameScratch)) {
                    frameScratch.fill(0f)
                }
                resampler.pushInputFrame(frameScratch)
            }
            resampler.popOutputFrame(outputs, i)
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

    private fun readNextSourceFrame(dest: FloatArray): Boolean {
        dest.fill(0f)
        if (ended) {
            return false
        }
        if (!ensureBytesAvailable(blockAlign)) {
            return false
        }
        val bytesPerSample = bitsPerSample / 8
        for (srcCh in 0 until sourceChannelCount) {
            val offset = chunkReadPos + srcCh * bytesPerSample
            rawSampleScratch[srcCh] = decodeSample(chunkBuffer, offset, encoding, bitsPerSample)
        }
        layoutMapper.mapFrame(rawSampleScratch, dest)
        chunkReadPos += blockAlign
        sourceFramesConsumed++
        _positionMs = ((sourceFramesConsumed * 1000L) / sourceSampleRate.toLong())
            .coerceIn(0L, durationMs)
        return true
    }

    private fun ensureBytesAvailable(needed: Int): Boolean {
        while (chunkValidBytes - chunkReadPos < needed) {
            val remainingInBuf = chunkValidBytes - chunkReadPos
            if (remainingInBuf > 0) {
                System.arraycopy(chunkBuffer, chunkReadPos, chunkBuffer, 0, remainingInBuf)
            }
            chunkReadPos = 0
            chunkValidBytes = remainingInBuf

            if (dataBytesRemaining <= 0L) {
                if (!handleEof()) return false
            }

            val maxRead = minOf(
                (chunkBuffer.size - chunkValidBytes).toLong(),
                dataBytesRemaining,
            ).toInt()
            if (maxRead <= 0) {
                if (!handleEof()) return false
                continue
            }

            val bytesRead = activeStream.read(chunkBuffer, chunkValidBytes, maxRead)
            if (bytesRead < 0) {
                if (!handleEof()) return false
                continue
            }
            chunkValidBytes += bytesRead
            dataBytesRemaining -= bytesRead.toLong()
        }
        return true
    }

    private fun handleEof(): Boolean {
        if (!looping) {
            ended = true
            _positionMs = durationMs
            return false
        }
        return reopenAtOffset(0L, 0L)
    }

    private fun reopenAtOffset(dataRelativeByteOffset: Long, frameIndex: Long): Boolean {
        runCatching { activeStream.close() }
        return try {
            val clampedByteOffset = dataRelativeByteOffset.coerceIn(0L, dataSizeBytes)
            val nextStream = BufferedInputStream(openStream(), STREAM_BUFFER_BYTES)
            skipFully(nextStream, dataOffsetBytes + clampedByteOffset)
            activeStream = nextStream
            dataBytesRemaining = dataSizeBytes - clampedByteOffset
            sourceFramesConsumed = frameIndex
            chunkReadPos = 0
            chunkValidBytes = 0
            true
        } catch (_: Throwable) {
            false
        }
    }

    private enum class WavEncoding {
        PCM,
        IEEE_FLOAT,
    }

    private data class ParsedWavHeader(
        val encoding: WavEncoding,
        val channels: Int,
        val sampleRate: Int,
        val bitsPerSample: Int,
        val blockAlign: Int,
        val channelMask: Int,
        val dataOffsetBytes: Long,
        val dataSizeBytes: Long,
    )

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val WAVE_FORMAT_PCM = 1
        private const val WAVE_FORMAT_IEEE_FLOAT = 3
        private const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE

        fun fromBytes(bytes: ByteArray, displayName: String = "memory.wav"): AudioSourceStream =
            AudioSourceStream(displayName) { ByteArrayInputStream(bytes) }

        fun fromFile(file: File, displayName: String = file.name): AudioSourceStream =
            AudioSourceStream(displayName) { FileInputStream(file) }

        fun fromUri(context: Context, uri: Uri, displayName: String): AudioSourceStream {
            val appContext = context.applicationContext
            return AudioSourceStream(displayName) {
                appContext.contentResolver.openInputStream(uri)
                    ?: throw IOException("Unable to open input stream for $displayName")
            }
        }

        private fun parseHeader(stream: InputStream): ParsedWavHeader {
            val riffHeader = ByteArray(12)
            readFully(stream, riffHeader, 12)
            if (!matchesAscii(riffHeader, 0, "RIFF") || !matchesAscii(riffHeader, 8, "WAVE")) {
                throw IllegalArgumentException("Not a valid RIFF/WAVE file")
            }
            var offset = 12L

            var encoding: WavEncoding? = null
            var channels = 0
            var sampleRate = 0
            var bitsPerSample = 0
            var blockAlign = 0
            var channelMask = 0

            val chunkHeader = ByteArray(8)
            while (true) {
                val read = readExactOrEof(stream, chunkHeader, 8)
                if (read == 0) {
                    throw IllegalArgumentException("WAV missing data chunk")
                }
                offset += 8L
                val chunkSize = readUInt32LE(chunkHeader, 4)

                when {
                    matchesAscii(chunkHeader, 0, "fmt ") -> {
                        if (chunkSize < 16L || chunkSize > 1024L * 1024L) {
                            throw IllegalArgumentException("Invalid fmt chunk size: $chunkSize")
                        }
                        val fmtBytes = ByteArray(chunkSize.toInt())
                        readFully(stream, fmtBytes, fmtBytes.size)
                        offset += chunkSize

                        val formatTag = readUInt16LE(fmtBytes, 0)
                        channels = readUInt16LE(fmtBytes, 2)
                        sampleRate = readUInt32LE(fmtBytes, 4).toInt()
                        blockAlign = readUInt16LE(fmtBytes, 12)
                        bitsPerSample = readUInt16LE(fmtBytes, 14)

                        encoding = when (formatTag) {
                            WAVE_FORMAT_PCM -> WavEncoding.PCM
                            WAVE_FORMAT_IEEE_FLOAT -> WavEncoding.IEEE_FLOAT
                            WAVE_FORMAT_EXTENSIBLE -> {
                                if (fmtBytes.size < 40) {
                                    throw IllegalArgumentException("Truncated WAVE_FORMAT_EXTENSIBLE fmt chunk")
                                }
                                channelMask = readUInt32LE(fmtBytes, 20).toInt()
                                val subFormatTag = readUInt32LE(fmtBytes, 24).toInt()
                                when (subFormatTag) {
                                    WAVE_FORMAT_PCM -> WavEncoding.PCM
                                    WAVE_FORMAT_IEEE_FLOAT -> WavEncoding.IEEE_FLOAT
                                    else -> throw IllegalArgumentException(
                                        "Unsupported WAVE_FORMAT_EXTENSIBLE subformat: 0x${subFormatTag.toString(16)}",
                                    )
                                }
                            }
                            else -> throw IllegalArgumentException("Unsupported WAV format tag: $formatTag")
                        }

                        if ((chunkSize and 1L) != 0L) {
                            skipFully(stream, 1L)
                            offset += 1L
                        }
                    }

                    matchesAscii(chunkHeader, 0, "data") -> {
                        val resolvedEncoding = encoding
                            ?: throw IllegalArgumentException("WAV data chunk appeared before fmt chunk")
                        validateFormat(resolvedEncoding, channels, sampleRate, bitsPerSample, blockAlign)
                        if (chunkSize < blockAlign) {
                            throw IllegalArgumentException("WAV data chunk is empty")
                        }
                        return ParsedWavHeader(
                            encoding = resolvedEncoding,
                            channels = channels,
                            sampleRate = sampleRate,
                            bitsPerSample = bitsPerSample,
                            blockAlign = blockAlign,
                            channelMask = channelMask,
                            dataOffsetBytes = offset,
                            dataSizeBytes = chunkSize,
                        )
                    }

                    else -> {
                        // Skip non-audio chunks (JUNK, LIST, fact, bext, PEAK, etc.) + RIFF pad byte
                        val skipLen = chunkSize + (chunkSize and 1L)
                        skipFully(stream, skipLen)
                        offset += skipLen
                    }
                }
            }
        }

        private fun validateFormat(
            encoding: WavEncoding,
            channels: Int,
            sampleRate: Int,
            bitsPerSample: Int,
            blockAlign: Int,
        ) {
            if (channels !in 1..32) {
                throw IllegalArgumentException("Unsupported WAV channel count: $channels")
            }
            if (sampleRate !in 8_000..384_000) {
                throw IllegalArgumentException("Unsupported WAV sample rate: $sampleRate")
            }
            val validBits = when (encoding) {
                WavEncoding.PCM -> bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32
                WavEncoding.IEEE_FLOAT -> bitsPerSample == 32 || bitsPerSample == 64
            }
            if (!validBits) {
                throw IllegalArgumentException("Unsupported $encoding bit depth: $bitsPerSample")
            }
            val expectedMinAlign = channels * (bitsPerSample / 8)
            if (blockAlign < expectedMinAlign) {
                throw IllegalArgumentException("Invalid WAV blockAlign=$blockAlign for ${channels}ch ${bitsPerSample}bit")
            }
        }

        private fun decodeSample(
            buf: ByteArray,
            offset: Int,
            encoding: WavEncoding,
            bitsPerSample: Int,
        ): Float = when (encoding) {
            WavEncoding.PCM -> when (bitsPerSample) {
                16 -> {
                    val v = (buf[offset].toInt() and 0xFF) or (buf[offset + 1].toInt() shl 8)
                    v.toFloat() / 32768f
                }
                24 -> {
                    val b0 = buf[offset].toInt() and 0xFF
                    val b1 = (buf[offset + 1].toInt() and 0xFF) shl 8
                    val b2 = buf[offset + 2].toInt() shl 16
                    (b0 or b1 or b2).toFloat() / 8388608f
                }
                32 -> {
                    val v = (buf[offset].toInt() and 0xFF) or
                        ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                        ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                        (buf[offset + 3].toInt() shl 24)
                    (v.toDouble() / 2147483648.0).toFloat()
                }
                else -> 0f
            }
            WavEncoding.IEEE_FLOAT -> when (bitsPerSample) {
                32 -> {
                    val bits = (buf[offset].toInt() and 0xFF) or
                        ((buf[offset + 1].toInt() and 0xFF) shl 8) or
                        ((buf[offset + 2].toInt() and 0xFF) shl 16) or
                        ((buf[offset + 3].toInt() and 0xFF) shl 24)
                    Float.fromBits(bits)
                }
                64 -> {
                    var bits = 0L
                    for (b in 0 until 8) {
                        bits = bits or ((buf[offset + b].toLong() and 0xFFL) shl (8 * b))
                    }
                    Double.fromBits(bits).toFloat()
                }
                else -> 0f
            }
        }

        private fun matchesAscii(buf: ByteArray, offset: Int, tag: String): Boolean {
            if (offset + tag.length > buf.size) return false
            for (i in tag.indices) {
                if (buf[offset + i].toInt().toChar() != tag[i]) return false
            }
            return true
        }

        private fun readUInt16LE(buf: ByteArray, offset: Int): Int =
            (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

        private fun readUInt32LE(buf: ByteArray, offset: Int): Long =
            (buf[offset].toLong() and 0xFFL) or
                ((buf[offset + 1].toLong() and 0xFFL) shl 8) or
                ((buf[offset + 2].toLong() and 0xFFL) shl 16) or
                ((buf[offset + 3].toLong() and 0xFFL) shl 24)

        private fun readFully(stream: InputStream, dest: ByteArray, length: Int) {
            var total = 0
            while (total < length) {
                val n = stream.read(dest, total, length - total)
                if (n < 0) throw EOFException("Unexpected end of WAV stream")
                total += n
            }
        }

        private fun readExactOrEof(stream: InputStream, dest: ByteArray, length: Int): Int {
            var total = 0
            while (total < length) {
                val n = stream.read(dest, total, length - total)
                if (n < 0) {
                    if (total == 0) return 0
                    throw EOFException("Unexpected end of WAV chunk header")
                }
                total += n
            }
            return total
        }

        private fun skipFully(stream: InputStream, count: Long) {
            var remaining = count
            val scratch = ByteArray(1024)
            while (remaining > 0L) {
                val skipped = stream.skip(remaining)
                if (skipped > 0L) {
                    remaining -= skipped
                } else {
                    val toRead = minOf(remaining, scratch.size.toLong()).toInt()
                    val n = stream.read(scratch, 0, toRead)
                    if (n < 0) throw EOFException("Unexpected end of WAV stream while skipping")
                    remaining -= n.toLong()
                }
            }
        }
    }
}

data class OpenedSongSource(
    val source: MultichannelAudioSource,
    val songInfo: LoadedSongInfo,
)

/**
 * Factory opening local audio files into a [MultichannelAudioSource] or [OpenedSongSource]:
 * streams `.wav` directly via [AudioSourceStream] and uses [MediaCodecPcmDecoder]
 * for `.m4a`, `.mp4`, `.flac`, `.mka`, `.mp3`, `.aac`, `.eac3`, etc.
 */
object LocalAudioSourceFactory {
    private val WAV_MIME_TYPES = setOf(
        "audio/wav",
        "audio/x-wav",
        "audio/wave",
        "audio/vnd.wave",
    )

    fun open(
        context: Context,
        uri: Uri,
        displayName: String,
    ): Result<MultichannelAudioSource> = openSong(
        context = context,
        uri = uri,
        displayName = displayName,
    ).map { it.source }

    fun openSong(
        context: Context,
        uri: Uri,
        displayName: String,
        trackIndex: Int? = null,
        surround51Mapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD,
    ): Result<OpenedSongSource> = runCatching {
        val appContext = context.applicationContext ?: context
        if (isWavSource(appContext, uri, displayName)) {
            val wav = AudioSourceStream.fromUri(appContext, uri, displayName)
            wav.setSurround51Mapping(surround51Mapping)
            val metadata = extractBasicMetadata(appContext, uri)
            val ext = displayName.substringAfterLast('.', "").lowercase()
                .takeIf { it.isNotBlank() } ?: "wav"
            val track = MediaTrackInfo(
                trackIndex = 0,
                mimeType = "audio/raw",
                codecLabel = "PCM WAV",
                inputChannelCount = wav.sourceChannelCount,
                inputSampleRate = wav.sourceSampleRate,
                language = null,
            )
            OpenedSongSource(
                source = wav,
                songInfo = LoadedSongInfo(
                    uriString = uri.toString(),
                    displayName = displayName,
                    title = metadata.first,
                    artist = metadata.second,
                    containerExt = ext,
                    durationMs = wav.durationMs,
                    availableTracks = listOf(track),
                    selectedTrackIndex = 0,
                    decodedChannelCount = wav.sourceChannelCount,
                    decodedSampleRate = wav.sourceSampleRate,
                    wasDownmixedByDevice = false,
                    decoderName = "PCM WAV",
                    isDolbyAtmosJoc = false,
                    dolbyStatus = DolbyDecodeStatus.NOT_DOLBY,
                ),
            )
        } else {
            val decoder = MediaCodecPcmDecoder(
                context = appContext,
                uri = uri,
                displayName = displayName,
                requestedTrackIndex = trackIndex,
                initialSurround51Mapping = surround51Mapping,
            )
            OpenedSongSource(
                source = decoder,
                songInfo = decoder.songInfo,
            )
        }
    }

    private fun extractBasicMetadata(context: Context, uri: Uri): Pair<String?, String?> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.trim()?.takeIf { it.isNotEmpty() }
            val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.trim()?.takeIf { it.isNotEmpty() }
            title to artist
        } catch (_: Throwable) {
            null to null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun isWavSource(context: Context, uri: Uri, displayName: String): Boolean {
        val header = ByteArray(12)
        val hasRiffHeader = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                var read = 0
                while (read < 12) {
                    val n = input.read(header, read, 12 - read)
                    if (n < 0) break
                    read += n
                }
                read == 12 &&
                    header[0] == 'R'.code.toByte() &&
                    header[1] == 'I'.code.toByte() &&
                    header[2] == 'F'.code.toByte() &&
                    header[3] == 'F'.code.toByte() &&
                    header[8] == 'W'.code.toByte() &&
                    header[9] == 'A'.code.toByte() &&
                    header[10] == 'V'.code.toByte() &&
                    header[11] == 'E'.code.toByte()
            } ?: false
        }.getOrDefault(false)

        if (hasRiffHeader) return true
        val lower = displayName.lowercase()
        if (lower.endsWith(".wav") || lower.endsWith(".wave")) return true
        val mime = runCatching { context.contentResolver.getType(uri)?.lowercase() }.getOrNull()
        return mime in WAV_MIME_TYPES
    }
}
