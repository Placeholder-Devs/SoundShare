package com.example.soundshare.devenv.experiments.hrtf.atmos

/**
 * Clean-room E-AC-3 syncframe, BSI, `auxdata`, and EMDF container scanner
 * following ETSI TS 102 366 Annex E / Annex H and TS 103 420 (OpenJOC parity).
 *
 * All operations are read-only on caller buffers and never throw on truncated or
 * malformed input.
 */
object Eac3EmdfScanner {

    const val EAC3_SYNCWORD: Int = 0x0B77
    const val EMDF_SYNCWORD: Int = 0x5838
    const val EMDF_PAYLOAD_ID_OAMD: Int = 11
    const val EMDF_PAYLOAD_ID_JOC: Int = 14
    const val MAX_SYNCFRAME_BYTES: Int = 4096

    enum class StreamType {
        INDEPENDENT,
        DEPENDENT,
        CONVERTED_INDEPENDENT,
        LEGACY_AC3,
    }

    data class SyncframeInfo(
        val offset: Int,
        val frameSize: Int,
        val streamType: StreamType,
        val substreamId: Int,
        val bitstreamId: Int,
        val sampleRate: Int,
        val audioBlocks: Int,
        val jocComplexityIndex: Int?,
        val bsiEndByteOffset: Int,
    )

    data class EmdfPayloadChunk(
        val id: Int,
        val data: ByteArray,
        val sampleOffset: Int?,
        val discardUnknown: Boolean,
    )

    data class EmdfContainerResult(
        val version: Int,
        val keyId: Int,
        val bytesConsumed: Int,
        val payloads: List<EmdfPayloadChunk>,
        val hasJocPayload: Boolean,
        val oamdPayloads: List<ByteArray>,
    )

    data class ScannedSyncframe(
        val header: SyncframeInfo,
        val emdf: EmdfContainerResult?,
    )

    data class ScanResult(
        val syncframeCount: Int,
        val hasJocPayload: Boolean,
        val jocComplexityIndex: Int?,
        val sampleRate: Int,
        val oamdPayloads: List<ByteArray>,
        val syncframes: List<ScannedSyncframe>,
    )

    private data class SyncframeHeader(
        val frameSize: Int,
        val streamType: StreamType,
        val substreamId: Int,
        val bitstreamId: Int,
        val sampleRate: Int,
        val audioBlocks: Int,
        val numBlocksCode: Int,
    )

    // TS 102 366 Table 4.13 (words per AC-3 syncframe)
    private val AC3_FRAME_SIZE_WORDS: Array<IntArray> = arrayOf(
        intArrayOf(64, 69, 96),
        intArrayOf(64, 70, 96),
        intArrayOf(80, 87, 120),
        intArrayOf(80, 88, 120),
        intArrayOf(96, 104, 144),
        intArrayOf(96, 105, 144),
        intArrayOf(112, 121, 168),
        intArrayOf(112, 122, 168),
        intArrayOf(128, 139, 192),
        intArrayOf(128, 140, 192),
        intArrayOf(160, 174, 240),
        intArrayOf(160, 175, 240),
        intArrayOf(192, 208, 288),
        intArrayOf(192, 209, 288),
        intArrayOf(224, 243, 336),
        intArrayOf(224, 244, 336),
        intArrayOf(256, 278, 384),
        intArrayOf(256, 279, 384),
        intArrayOf(320, 348, 480),
        intArrayOf(320, 349, 480),
        intArrayOf(384, 417, 576),
        intArrayOf(384, 418, 576),
        intArrayOf(448, 487, 672),
        intArrayOf(448, 488, 672),
        intArrayOf(512, 557, 768),
        intArrayOf(512, 558, 768),
        intArrayOf(640, 696, 960),
        intArrayOf(640, 697, 960),
        intArrayOf(768, 835, 1152),
        intArrayOf(768, 836, 1152),
        intArrayOf(896, 975, 1344),
        intArrayOf(896, 976, 1344),
        intArrayOf(1024, 1114, 1536),
        intArrayOf(1024, 1115, 1536),
        intArrayOf(1152, 1253, 1728),
        intArrayOf(1152, 1254, 1728),
        intArrayOf(1280, 1393, 1920),
        intArrayOf(1280, 1394, 1920),
    )

    private val BLOCKS_BY_CODE = intArrayOf(1, 2, 3, 6)
    private val FULL_BAND_CHANNELS_BY_ACMOD = intArrayOf(2, 1, 2, 3, 3, 4, 4, 5)
    private val PROTECTION_BYTES_BY_CODE = intArrayOf(0, 1, 4, 16)

    /**
     * Scans all E-AC-3 / AC-3 syncframes inside `[offset, offset + length)` and extracts
     * EMDF containers carrying OAMD (ID 11) and/or JOC (ID 14) payloads.
     */
    fun scanSample(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): ScanResult {
        if (offset < 0 || length <= 0 || offset.toLong() + length.toLong() > data.size.toLong()) {
            return ScanResult(
                syncframeCount = 0,
                hasJocPayload = false,
                jocComplexityIndex = null,
                sampleRate = 0,
                oamdPayloads = emptyList(),
                syncframes = emptyList(),
            )
        }

        val end = offset + length
        var pos = offset
        var syncframeCount = 0
        var hasJocPayload = false
        var detectedComplexity: Int? = null
        var detectedSampleRate = 0
        val allOamd = ArrayList<ByteArray>()
        val scannedFrames = ArrayList<ScannedSyncframe>()

        while (pos + 8 <= end) {
            val syncHi = data[pos].toInt() and 0xFF
            val syncLo = data[pos + 1].toInt() and 0xFF
            if ((syncHi shl 8) or syncLo != EAC3_SYNCWORD) {
                pos++
                continue
            }

            val info = parseSyncframeBsi(data, pos, end - pos)
            if (info == null) {
                pos += 2
                continue
            }
            if (pos + info.frameSize > end) {
                break
            }

            syncframeCount++
            if (detectedSampleRate == 0) {
                detectedSampleRate = info.sampleRate
            }
            if (info.jocComplexityIndex != null) {
                detectedComplexity = info.jocComplexityIndex
            }

            var emdf = extractAuxEmdf(data, pos, info.frameSize)
            if (emdf == null && info.streamType != StreamType.LEGACY_AC3) {
                // Fallback for encoders placing an EMDF container inside skipfld bytes
                emdf = scanFallbackEmdfInFrame(data, pos, info)
            }
            if (emdf != null) {
                if (emdf.hasJocPayload) {
                    hasJocPayload = true
                }
                if (emdf.oamdPayloads.isNotEmpty()) {
                    allOamd.addAll(emdf.oamdPayloads)
                }
            }
            scannedFrames.add(ScannedSyncframe(info, emdf))
            pos += info.frameSize
        }

        return ScanResult(
            syncframeCount = syncframeCount,
            hasJocPayload = hasJocPayload,
            jocComplexityIndex = detectedComplexity,
            sampleRate = detectedSampleRate,
            oamdPayloads = allOamd,
            syncframes = scannedFrames,
        )
    }

    /**
     * Parses one EMDF container starting at `[offset, offset + length)` with syncword `0x5838`.
     * Returns `null` if invalid, truncated, or containing non-zero container padding.
     */
    fun parseEmdfContainer(
        data: ByteArray,
        offset: Int = 0,
        length: Int = data.size - offset,
    ): EmdfContainerResult? {
        if (offset < 0 || length < 4 || offset.toLong() + length.toLong() > data.size.toLong()) {
            return null
        }
        val syncword = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
        if (syncword != EMDF_SYNCWORD) return null

        val declaredBytes =
            ((data[offset + 2].toInt() and 0xFF) shl 8) or (data[offset + 3].toInt() and 0xFF)
        val totalBytes = 4 + declaredBytes
        if (totalBytes > length) return null

        val reader = BitReader(data, offset + 4, declaredBytes)
        val versionBase = reader.readBits(2)
        val version = readExtendedValue(reader, versionBase, 3, 2)
        if (reader.hasOverflowed || version != 0) return null

        val keyBase = reader.readBits(3)
        val keyId = readExtendedValue(reader, keyBase, 7, 3)
        if (reader.hasOverflowed || keyId < 0) return null

        val payloads = ArrayList<EmdfPayloadChunk>()
        val oamdPayloads = ArrayList<ByteArray>()
        var hasJocPayload = false

        while (true) {
            val idBase = reader.readBits(5)
            val id = readExtendedValue(reader, idBase, 31, 5)
            if (reader.hasOverflowed || id < 0) return null
            if (id == 0) break

            val hasSampleOffset = reader.readFlag()
            val sampleOffset = if (hasSampleOffset) {
                val v = reader.readBits(11)
                val reserved = reader.readFlag()
                if (reader.hasOverflowed || reserved) return null
                v
            } else {
                null
            }
            if (reader.readFlag()) { // duratione
                val dur = reader.readVariableBits(11, maxGroups = 2)
                if (reader.hasOverflowed || dur < 0) return null
            }
            if (reader.readFlag()) { // groupide
                val gid = reader.readVariableBits(2, maxGroups = 31)
                if (reader.hasOverflowed || gid < 0) return null
            }
            if (reader.readFlag()) { // codecdatae
                val codecData = reader.readBits(8)
                if (reader.hasOverflowed || codecData != 0) return null
            }
            val discardUnknown = reader.readFlag()
            if (reader.hasOverflowed) return null
            if (!discardUnknown) {
                var aligned = false
                if (!hasSampleOffset) {
                    aligned = reader.readFlag()
                    if (aligned) {
                        reader.readFlag() // create_duplicate
                        reader.readFlag() // remove_duplicate
                    }
                }
                if (hasSampleOffset || aligned) {
                    reader.skipBits(7) // priority(5) + proc_allowed(2)
                }
                if (reader.hasOverflowed) return null
            }

            val payloadSize = reader.readVariableBits(8, maxGroups = 2)
            if (reader.hasOverflowed || payloadSize < 0) return null
            val payloadBytes = reader.readBytes(payloadSize) ?: return null

            if (id == EMDF_PAYLOAD_ID_OAMD) {
                oamdPayloads.add(payloadBytes)
            } else if (id == EMDF_PAYLOAD_ID_JOC) {
                hasJocPayload = true
            }
            payloads.add(
                EmdfPayloadChunk(
                    id = id,
                    data = payloadBytes,
                    sampleOffset = sampleOffset,
                    discardUnknown = discardUnknown,
                ),
            )
        }

        // Parse emdf_protection (TS 102 366 Table H.2.5)
        val primaryCode = reader.readBits(2)
        val secondaryCode = reader.readBits(2)
        if (reader.hasOverflowed || primaryCode <= 0 || secondaryCode < 0) return null
        val protectionBits =
            (PROTECTION_BYTES_BY_CODE[primaryCode] + PROTECTION_BYTES_BY_CODE[secondaryCode]) * 8
        if (!reader.skipBits(protectionBits)) return null

        val paddingBits = reader.bitsRemaining
        if (paddingBits > 7) return null
        while (reader.bitsRemaining > 0) {
            if (reader.readFlag()) return null
        }

        return EmdfContainerResult(
            version = version,
            keyId = keyId,
            bytesConsumed = totalBytes,
            payloads = payloads,
            hasJocPayload = hasJocPayload,
            oamdPayloads = oamdPayloads,
        )
    }

    /**
     * Extracts TS 102 366 E.1.2.5 auxiliary user data backward from the end of an E-AC-3
     * syncframe and parses it as an EMDF container if it begins with `0x5838`.
     */
    internal fun extractAuxEmdf(
        data: ByteArray,
        frameOffset: Int,
        frameSize: Int,
    ): EmdfContainerResult? {
        if (frameSize < 8 || frameOffset < 0 || frameOffset + frameSize > data.size) return null
        val frameBits = frameSize * 8
        val auxdataePosition = frameBits - 18
        if (auxdataePosition < 32) return null
        if (!bitAt(data, frameOffset, auxdataePosition)) return null

        val lengthPosition = auxdataePosition - 14
        val declaredBits = bitsAt(data, frameOffset, lengthPosition, 14)
        if (declaredBits < 32 || declaredBits > lengthPosition || declaredBits % 8 != 0) {
            return null
        }

        val startBit = lengthPosition - declaredBits
        val byteLen = declaredBits / 8
        val reader = BitReader(data, frameOffset, frameSize)
        if (!reader.skipBits(startBit)) return null
        val auxBytes = reader.readBytes(byteLen) ?: return null
        return parseEmdfContainer(auxBytes, 0, auxBytes.size)
    }

    private fun scanFallbackEmdfInFrame(
        data: ByteArray,
        frameOffset: Int,
        info: SyncframeInfo,
    ): EmdfContainerResult? {
        val searchStart = (frameOffset + info.bsiEndByteOffset).coerceAtLeast(frameOffset + 6)
        val searchEnd = frameOffset + info.frameSize - 4
        if (searchStart >= searchEnd) return null
        for (i in searchStart until searchEnd) {
            if (data[i] == 0x58.toByte() && data[i + 1] == 0x38.toByte()) {
                val parsed = parseEmdfContainer(data, i, (frameOffset + info.frameSize) - i)
                if (parsed != null && (parsed.hasJocPayload || parsed.oamdPayloads.isNotEmpty())) {
                    return parsed
                }
            }
        }
        return null
    }

    private fun parseSyncframeBsi(
        data: ByteArray,
        frameOffset: Int,
        availableBytes: Int,
    ): SyncframeInfo? {
        if (availableBytes < 8) return null
        val bsid = (data[frameOffset + 5].toInt() ushr 3) and 0x1F
        val reader = BitReader(data, frameOffset, availableBytes)
        return if (bsid <= 8) {
            parseAc3Bsi(reader, frameOffset, availableBytes)
        } else if (bsid == 16) {
            parseEac3Bsi(reader, frameOffset, availableBytes)
        } else {
            null
        }
    }

    private fun parseAc3Bsi(
        reader: BitReader,
        frameOffset: Int,
        availableBytes: Int,
    ): SyncframeInfo? {
        val syncword = reader.readBits(16)
        if (syncword != EAC3_SYNCWORD) return null
        reader.skipBits(16) // crc1
        val fscod = reader.readBits(2)
        val frmsizecod = reader.readBits(6)
        val bsid = reader.readBits(5)
        if (reader.hasOverflowed || fscod > 2 || frmsizecod >= AC3_FRAME_SIZE_WORDS.size) {
            return null
        }
        val sampleRate = when (fscod) {
            0 -> 48_000
            1 -> 44_100
            2 -> 32_000
            else -> return null
        }
        val frameSize = AC3_FRAME_SIZE_WORDS[frmsizecod][fscod] * 2
        if (frameSize > availableBytes) {
            return SyncframeInfo(
                offset = frameOffset,
                frameSize = frameSize,
                streamType = StreamType.LEGACY_AC3,
                substreamId = 0,
                bitstreamId = bsid,
                sampleRate = sampleRate,
                audioBlocks = 6,
                jocComplexityIndex = null,
                bsiEndByteOffset = (reader.bitPosition + 7) / 8,
            )
        }

        reader.skipBits(3) // bsmod
        val acmod = reader.readBits(3)
        if ((acmod and 1) != 0 && acmod != 1) reader.skipBits(2)
        if ((acmod and 4) != 0) reader.skipBits(2)
        if (acmod == 2) reader.skipBits(2)
        reader.skipBits(1) // lfeon
        reader.skipBits(5) // dialnorm
        if (reader.readFlag()) reader.skipBits(8) // compr
        if (reader.readFlag()) reader.skipBits(8) // langcod
        if (reader.readFlag()) reader.skipBits(7) // audprodie
        if (acmod == 0) {
            reader.skipBits(5)
            if (reader.readFlag()) reader.skipBits(8)
            if (reader.readFlag()) reader.skipBits(8)
            if (reader.readFlag()) reader.skipBits(7)
        }
        reader.skipBits(2) // copyrightb + origbs
        if (bsid == 6) {
            if (reader.readFlag()) reader.skipBits(14) // xbsi1e
            if (reader.readFlag()) reader.skipBits(14) // xbsi2e
        } else {
            if (reader.readFlag()) reader.skipBits(14) // timecod1e
            if (reader.readFlag()) reader.skipBits(14) // timecod2e
        }
        val addbsi = readAddbsi(reader)
        if (reader.hasOverflowed) return null
        return SyncframeInfo(
            offset = frameOffset,
            frameSize = frameSize,
            streamType = StreamType.LEGACY_AC3,
            substreamId = 0,
            bitstreamId = bsid,
            sampleRate = sampleRate,
            audioBlocks = 6,
            jocComplexityIndex = parseJocComplexityFromAddbsi(addbsi),
            bsiEndByteOffset = (reader.bitPosition + 7) / 8,
        )
    }

    private fun parseEac3Bsi(
        reader: BitReader,
        frameOffset: Int,
        availableBytes: Int,
    ): SyncframeInfo? {
        val syncword = reader.readBits(16)
        if (syncword != EAC3_SYNCWORD) return null
        val strmtyp = reader.readBits(2)
        val streamType = when (strmtyp) {
            0 -> StreamType.INDEPENDENT
            1 -> StreamType.DEPENDENT
            2 -> StreamType.CONVERTED_INDEPENDENT
            else -> return null
        }
        val substreamId = reader.readBits(3)
        val frmsiz = reader.readBits(11)
        val frameSize = (frmsiz + 1) * 2
        val fscod = reader.readBits(2)
        val numBlocksCode: Int
        val sampleRate: Int
        if (fscod == 3) {
            val fscod2 = reader.readBits(2)
            sampleRate = when (fscod2) {
                0 -> 24_000
                1 -> 22_050
                2 -> 16_000
                else -> return null
            }
            numBlocksCode = 3
        } else {
            sampleRate = when (fscod) {
                0 -> 48_000
                1 -> 44_100
                2 -> 32_000
                else -> return null
            }
            numBlocksCode = reader.readBits(2)
        }
        if (reader.hasOverflowed || frameSize > MAX_SYNCFRAME_BYTES) return null
        val audioBlocks = BLOCKS_BY_CODE[numBlocksCode]

        if (frameSize > availableBytes) {
            return SyncframeInfo(
                offset = frameOffset,
                frameSize = frameSize,
                streamType = streamType,
                substreamId = substreamId,
                bitstreamId = 16,
                sampleRate = sampleRate,
                audioBlocks = audioBlocks,
                jocComplexityIndex = null,
                bsiEndByteOffset = (reader.bitPosition + 7) / 8,
            )
        }

        val acmod = reader.readBits(3)
        val lfeon = reader.readFlag()
        val bsid = reader.readBits(5)
        if (reader.hasOverflowed || bsid != 16 || acmod < 0 || acmod >= FULL_BAND_CHANNELS_BY_ACMOD.size) {
            return null
        }
        reader.skipBits(5) // dialnorm
        if (reader.readFlag()) reader.skipBits(8) // compr
        if (acmod == 0) {
            reader.skipBits(5) // dialnorm2
            if (reader.readFlag()) reader.skipBits(8) // compr2
        }
        if (streamType == StreamType.DEPENDENT && reader.readFlag()) {
            reader.skipBits(16) // chanmap
        }
        if (reader.readFlag()) { // mixmdate
            skipMixingMetadata(reader, streamType, acmod, lfeon, numBlocksCode, audioBlocks)
        }
        if (reader.readFlag()) { // infomdate
            skipInformationalMetadata(reader, acmod)
        }
        if (streamType == StreamType.INDEPENDENT && numBlocksCode != 3) {
            reader.skipBits(1) // convsync
        }
        if (streamType == StreamType.CONVERTED_INDEPENDENT) {
            val blkid = (numBlocksCode == 3) || reader.readFlag()
            if (blkid) reader.skipBits(6)
        }
        val addbsi = readAddbsi(reader)
        if (reader.hasOverflowed) return null

        return SyncframeInfo(
            offset = frameOffset,
            frameSize = frameSize,
            streamType = streamType,
            substreamId = substreamId,
            bitstreamId = bsid,
            sampleRate = sampleRate,
            audioBlocks = audioBlocks,
            jocComplexityIndex = parseJocComplexityFromAddbsi(addbsi),
            bsiEndByteOffset = (reader.bitPosition + 7) / 8,
        )
    }

    private fun skipMixingMetadata(
        reader: BitReader,
        streamType: StreamType,
        acmod: Int,
        lfeon: Boolean,
        numBlocksCode: Int,
        audioBlocks: Int,
    ) {
        if (acmod > 2) reader.skipBits(2) // dmixmod
        if ((acmod and 1) != 0 && acmod > 2) reader.skipBits(6)
        if ((acmod and 4) != 0) reader.skipBits(6)
        if (lfeon && reader.readFlag()) reader.skipBits(5)
        if (streamType != StreamType.INDEPENDENT) return

        if (reader.readFlag()) reader.skipBits(6) // pgmscl
        if (acmod == 0 && reader.readFlag()) reader.skipBits(6) // pgmscl2
        if (reader.readFlag()) reader.skipBits(6) // extpgmscl
        when (reader.readBits(2)) {
            0 -> {}
            1 -> reader.skipBits(5)
            2 -> reader.skipBits(12)
            3 -> {
                val lengthCode = reader.readBits(5)
                if (lengthCode >= 0) {
                    val regionBits = (lengthCode + 2) * 8 - 5
                    reader.skipBits(regionBits)
                }
            }
        }
        if (acmod < 2) {
            if (reader.readFlag()) reader.skipBits(14)
            if (acmod == 0 && reader.readFlag()) reader.skipBits(14)
        }
        if (reader.readFlag()) { // frmmixcfginfoe
            if (numBlocksCode == 0) {
                reader.skipBits(5)
            } else {
                for (i in 0 until audioBlocks) {
                    if (reader.readFlag()) reader.skipBits(5)
                }
            }
        }
    }

    private fun skipInformationalMetadata(reader: BitReader, acmod: Int) {
        reader.skipBits(5) // bsmod(3) + copyrightb(1) + origbs(1)
        if (acmod == 2) reader.skipBits(4)
        if (acmod >= 6) reader.skipBits(2)
        if (reader.readFlag()) reader.skipBits(8) // audprodie
        if (acmod == 0 && reader.readFlag()) reader.skipBits(8) // audprodi2e
        reader.skipBits(1) // adconvtyp
    }

    private fun readAddbsi(reader: BitReader): ByteArray? {
        if (!reader.readFlag()) return null
        val lenMinusOne = reader.readBits(6)
        if (reader.hasOverflowed || lenMinusOne < 0) return null
        return reader.readBytes(lenMinusOne + 1)
    }

    private fun parseJocComplexityFromAddbsi(addbsi: ByteArray?): Int? {
        if (addbsi == null || addbsi.size != 2) return null
        val b0 = addbsi[0].toInt() and 0xFF
        val b1 = addbsi[1].toInt() and 0xFF
        if ((b0 ushr 1) != 0 || (b0 and 1) == 0 || b1 > 16) return null
        return b1
    }

    private fun readExtendedValue(
        reader: BitReader,
        base: Int,
        escape: Int,
        width: Int,
    ): Int {
        if (reader.hasOverflowed || base < 0) return -1
        if (base != escape) return base
        val extra = reader.readVariableBits(width, maxGroups = 31)
        if (reader.hasOverflowed || extra < 0) return -1
        val sum = base.toLong() + extra.toLong()
        return if (sum > Int.MAX_VALUE) -1 else sum.toInt()
    }

    private fun bitAt(data: ByteArray, byteOffset: Int, bitPosition: Int): Boolean {
        val b = data[byteOffset + (bitPosition ushr 3)].toInt() and 0xFF
        return (b and (1 shl (7 - (bitPosition and 7)))) != 0
    }

    private fun bitsAt(data: ByteArray, byteOffset: Int, bitPosition: Int, width: Int): Int {
        var acc = 0
        for (i in 0 until width) {
            acc = (acc shl 1) or if (bitAt(data, byteOffset, bitPosition + i)) 1 else 0
        }
        return acc
    }
}
