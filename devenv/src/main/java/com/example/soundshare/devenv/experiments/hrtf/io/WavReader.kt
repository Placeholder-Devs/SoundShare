package com.example.soundshare.devenv.experiments.hrtf.io

import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.min

/**
 * Typed error raised when parsing or validating a RIFF/WAVE file fails.
 */
class WavParseException(
    message: String,
    val reason: Reason,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Reason {
        INVALID_HEADER,
        MISSING_FMT_CHUNK,
        MISSING_DATA_CHUNK,
        UNSUPPORTED_FORMAT,
        TOO_MANY_CHANNELS,
        DURATION_EXCEEDED,
        NON_FINITE_SAMPLE,
        CORRUPT_DATA,
    }
}

/**
 * Decoded planar audio extracted from a RIFF/WAVE container.
 */
data class WavData(
    val channels: Array<FloatArray>,
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val formatTag: Int,
    val effectiveFormatTag: Int,
    val validBitsPerSample: Int,
    val frameCount: Int,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WavData) return false
        return sampleRate == other.sampleRate &&
            channelCount == other.channelCount &&
            bitsPerSample == other.bitsPerSample &&
            formatTag == other.formatTag &&
            effectiveFormatTag == other.effectiveFormatTag &&
            validBitsPerSample == other.validBitsPerSample &&
            frameCount == other.frameCount &&
            channels.contentDeepEquals(other.channels)
    }

    override fun hashCode(): Int {
        var result = channels.contentDeepHashCode()
        result = 31 * result + sampleRate
        result = 31 * result + channelCount
        result = 31 * result + bitsPerSample
        result = 31 * result + formatTag
        result = 31 * result + effectiveFormatTag
        result = 31 * result + validBitsPerSample
        result = 31 * result + frameCount
        return result
    }
}

/**
 * Pure-Kotlin RIFF/WAVE reader supporting:
 * - `WAVE_FORMAT_PCM` (`0x0001`, 16/24/32-bit signed integer)
 * - `WAVE_FORMAT_IEEE_FLOAT` (`0x0003`, 32-bit float)
 * - `WAVE_FORMAT_EXTENSIBLE` (`0xFFFE`, resolving `SubFormat` GUID + `wValidBitsPerSample`)
 *
 * Non-audio chunks (`JUNK`, `LIST`, `fact`, `bext`, `PEAK`, etc.) and odd-size chunk pad bytes
 * are skipped cleanly.
 */
object WavReader {
    const val WAVE_FORMAT_PCM: Int = 0x0001
    const val WAVE_FORMAT_IEEE_FLOAT: Int = 0x0003
    const val WAVE_FORMAT_EXTENSIBLE: Int = 0xFFFE

    const val DEFAULT_MAX_DURATION_SECONDS: Double = 2.0
    const val DEFAULT_MAX_CHANNELS: Int = 32
    const val DEFAULT_MAX_BYTES: Int = 64 * 1024 * 1024

    private const val RIFF_HEADER_SIZE = 12
    private const val PCM_16_SCALE = 32768.0f
    private const val PCM_24_SCALE = 8388608.0f
    private const val PCM_32_SCALE = 2147483648.0

    private data class FmtHeader(
        val formatTag: Int,
        val effectiveFormatTag: Int,
        val channelCount: Int,
        val sampleRate: Int,
        val blockAlign: Int,
        val bitsPerSample: Int,
        val validBitsPerSample: Int,
    )

    fun read(
        input: InputStream,
        maxDurationSeconds: Double = DEFAULT_MAX_DURATION_SECONDS,
        maxChannels: Int = DEFAULT_MAX_CHANNELS,
        maxBytes: Int = DEFAULT_MAX_BYTES,
    ): WavData {
        val bytes = readBoundedBytes(input, maxBytes)
        return read(bytes, maxDurationSeconds, maxChannels)
    }

    fun read(
        bytes: ByteArray,
        maxDurationSeconds: Double = DEFAULT_MAX_DURATION_SECONDS,
        maxChannels: Int = DEFAULT_MAX_CHANNELS,
    ): WavData {
        require(maxChannels > 0) { "maxChannels must be positive" }
        validateRiffHeader(bytes)

        var fmt: FmtHeader? = null
        var dataOffset = -1
        var dataSize = -1

        var offset = RIFF_HEADER_SIZE
        while (offset + 8 <= bytes.size) {
            val chunkId = readFourCc(bytes, offset)
            val chunkSizeLong = readU32LE(bytes, offset + 4)
            val payloadOffset = offset + 8

            if (chunkSizeLong < 0L || payloadOffset + chunkSizeLong > bytes.size.toLong()) {
                throw WavParseException(
                    "Truncated or invalid chunk '$chunkId' (size=$chunkSizeLong at offset=$offset)",
                    WavParseException.Reason.CORRUPT_DATA,
                )
            }
            val chunkSize = chunkSizeLong.toInt()

            when (chunkId) {
                "fmt " -> if (fmt == null) {
                    fmt = parseFmtChunk(bytes, payloadOffset, chunkSize, maxChannels)
                }
                "data" -> if (dataOffset < 0) {
                    dataOffset = payloadOffset
                    dataSize = chunkSize
                }
                else -> Unit // Skip JUNK, LIST, fact, bext, PEAK, PAD, etc.
            }

            val paddedSize = chunkSizeLong + (chunkSizeLong and 1L)
            val nextOffset = payloadOffset.toLong() + paddedSize
            offset = if (nextOffset > bytes.size.toLong()) bytes.size else nextOffset.toInt()
        }

        val header = fmt ?: throw WavParseException(
            "WAV file is missing required 'fmt ' chunk",
            WavParseException.Reason.MISSING_FMT_CHUNK,
        )
        if (dataOffset < 0 || dataSize <= 0) {
            val reason = if (dataOffset < 0) {
                WavParseException.Reason.MISSING_DATA_CHUNK
            } else {
                WavParseException.Reason.CORRUPT_DATA
            }
            throw WavParseException("WAV file has no audio data frames", reason)
        }

        if (dataSize % header.blockAlign != 0) {
            throw WavParseException(
                "WAV data size ($dataSize) is not aligned to blockAlign (${header.blockAlign})",
                WavParseException.Reason.CORRUPT_DATA,
            )
        }

        val frameCount = dataSize / header.blockAlign
        if (frameCount <= 0) {
            throw WavParseException("WAV file contains zero frames", WavParseException.Reason.CORRUPT_DATA)
        }

        val durationSeconds = frameCount.toDouble() / header.sampleRate.toDouble()
        if (maxDurationSeconds.isFinite() && durationSeconds > maxDurationSeconds) {
            throw WavParseException(
                "WAV duration (${"%.3f".format(durationSeconds)} s) exceeds limit (${"%.3f".format(maxDurationSeconds)} s)",
                WavParseException.Reason.DURATION_EXCEEDED,
            )
        }

        val channels = decodeSamples(bytes, dataOffset, frameCount, header)
        return WavData(
            channels = channels,
            sampleRate = header.sampleRate,
            channelCount = header.channelCount,
            bitsPerSample = header.bitsPerSample,
            formatTag = header.formatTag,
            effectiveFormatTag = header.effectiveFormatTag,
            validBitsPerSample = header.validBitsPerSample,
            frameCount = frameCount,
        )
    }

    private fun readBoundedBytes(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            total += read
            if (total > maxBytes) {
                throw WavParseException(
                    "WAV input exceeds maximum byte budget ($maxBytes bytes)",
                    WavParseException.Reason.DURATION_EXCEEDED,
                )
            }
            out.write(buffer, 0, read)
        }
        return out.toByteArray()
    }

    private fun validateRiffHeader(bytes: ByteArray) {
        if (bytes.size < RIFF_HEADER_SIZE) {
            throw WavParseException(
                "Input too small (${bytes.size} bytes) to be a valid RIFF/WAVE file",
                WavParseException.Reason.INVALID_HEADER,
            )
        }
        val riff = readFourCc(bytes, 0)
        val wave = readFourCc(bytes, 8)
        if (riff != "RIFF" || wave != "WAVE") {
            throw WavParseException(
                "Invalid container header ('$riff'/'$wave'); expected 'RIFF'/'WAVE'",
                WavParseException.Reason.INVALID_HEADER,
            )
        }
    }

    private fun parseFmtChunk(
        bytes: ByteArray,
        offset: Int,
        size: Int,
        maxChannels: Int,
    ): FmtHeader {
        if (size < 16) {
            throw WavParseException(
                "'fmt ' chunk too small ($size bytes, minimum 16)",
                WavParseException.Reason.CORRUPT_DATA,
            )
        }

        val formatTag = readU16LE(bytes, offset)
        val channelCount = readU16LE(bytes, offset + 2)
        val sampleRateLong = readU32LE(bytes, offset + 4)
        val blockAlign = readU16LE(bytes, offset + 12)
        val bitsPerSample = readU16LE(bytes, offset + 14)

        if (channelCount <= 0) {
            throw WavParseException("Invalid channel count: $channelCount", WavParseException.Reason.CORRUPT_DATA)
        }
        if (channelCount > maxChannels) {
            throw WavParseException(
                "Channel count ($channelCount) exceeds limit ($maxChannels)",
                WavParseException.Reason.TOO_MANY_CHANNELS,
            )
        }
        if (sampleRateLong <= 0L || sampleRateLong > Int.MAX_VALUE) {
            throw WavParseException("Invalid sample rate: $sampleRateLong", WavParseException.Reason.CORRUPT_DATA)
        }
        val sampleRate = sampleRateLong.toInt()

        val effectiveFormatTag: Int
        val validBitsPerSample: Int

        if (formatTag == WAVE_FORMAT_EXTENSIBLE) {
            if (size < 40) {
                throw WavParseException(
                    "WAVE_FORMAT_EXTENSIBLE requires at least 40-byte 'fmt ' chunk (found $size)",
                    WavParseException.Reason.CORRUPT_DATA,
                )
            }
            val cbSize = readU16LE(bytes, offset + 16)
            if (cbSize < 22) {
                throw WavParseException(
                    "WAVE_FORMAT_EXTENSIBLE requires cbSize >= 22 (found $cbSize)",
                    WavParseException.Reason.CORRUPT_DATA,
                )
            }
            val rawValidBits = readU16LE(bytes, offset + 18)
            validBitsPerSample = if (rawValidBits == 0) bitsPerSample else rawValidBits
            if (validBitsPerSample !in 1..bitsPerSample) {
                throw WavParseException(
                    "Invalid wValidBitsPerSample=$validBitsPerSample for container bitsPerSample=$bitsPerSample",
                    WavParseException.Reason.UNSUPPORTED_FORMAT,
                )
            }
            val subFormatCode = readU32LE(bytes, offset + 24)
            effectiveFormatTag = when (subFormatCode) {
                WAVE_FORMAT_PCM.toLong() -> WAVE_FORMAT_PCM
                WAVE_FORMAT_IEEE_FLOAT.toLong() -> WAVE_FORMAT_IEEE_FLOAT
                else -> throw WavParseException(
                    "Unsupported WAVE_FORMAT_EXTENSIBLE SubFormat tag: 0x${subFormatCode.toString(16)}",
                    WavParseException.Reason.UNSUPPORTED_FORMAT,
                )
            }
        } else {
            effectiveFormatTag = formatTag
            validBitsPerSample = bitsPerSample
        }

        val supported = when (effectiveFormatTag) {
            WAVE_FORMAT_PCM -> bitsPerSample == 16 || bitsPerSample == 24 || bitsPerSample == 32
            WAVE_FORMAT_IEEE_FLOAT -> bitsPerSample == 32
            else -> false
        }
        if (!supported) {
            throw WavParseException(
                "Unsupported WAV format (tag=0x${formatTag.toString(16)}, effective=0x${effectiveFormatTag.toString(16)}, bits=$bitsPerSample)",
                WavParseException.Reason.UNSUPPORTED_FORMAT,
            )
        }

        val minBlockAlign = channelCount * (bitsPerSample / 8)
        if (blockAlign < minBlockAlign) {
            throw WavParseException(
                "Invalid blockAlign=$blockAlign (expected >= $minBlockAlign)",
                WavParseException.Reason.CORRUPT_DATA,
            )
        }

        return FmtHeader(
            formatTag = formatTag,
            effectiveFormatTag = effectiveFormatTag,
            channelCount = channelCount,
            sampleRate = sampleRate,
            blockAlign = blockAlign,
            bitsPerSample = bitsPerSample,
            validBitsPerSample = validBitsPerSample,
        )
    }

    private fun decodeSamples(
        bytes: ByteArray,
        dataOffset: Int,
        frameCount: Int,
        header: FmtHeader,
    ): Array<FloatArray> {
        val channels = Array(header.channelCount) { FloatArray(frameCount) }
        val bytesPerSample = header.bitsPerSample / 8
        val extraFramePadding = header.blockAlign - header.channelCount * bytesPerSample
        var pos = dataOffset

        for (frame in 0 until frameCount) {
            for (ch in 0 until header.channelCount) {
                val sample = when (header.effectiveFormatTag) {
                    WAVE_FORMAT_PCM -> when (header.bitsPerSample) {
                        16 -> readS16LE(bytes, pos).toFloat() / PCM_16_SCALE
                        24 -> readS24LE(bytes, pos).toFloat() / PCM_24_SCALE
                        32 -> (readS32LE(bytes, pos).toDouble() / PCM_32_SCALE).toFloat()
                        else -> error("Unreachable PCM bit depth ${header.bitsPerSample}")
                    }
                    WAVE_FORMAT_IEEE_FLOAT -> Float.fromBits(readS32LE(bytes, pos))
                    else -> error("Unreachable format ${header.effectiveFormatTag}")
                }
                if (!sample.isFinite()) {
                    throw WavParseException(
                        "Non-finite audio sample at frame=$frame, channel=$ch",
                        WavParseException.Reason.NON_FINITE_SAMPLE,
                    )
                }
                channels[ch][frame] = sample
                pos += bytesPerSample
            }
            pos += extraFramePadding
        }
        return channels
    }

    private fun readFourCc(bytes: ByteArray, offset: Int): String =
        String(bytes, offset, 4, Charsets.US_ASCII)

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readS16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            (bytes[offset + 1].toInt() shl 8)

    private fun readS24LE(bytes: ByteArray, offset: Int): Int {
        val raw = (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)
        return (raw shl 8) shr 8
    }

    private fun readS32LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            (bytes[offset + 3].toInt() shl 24)
}
