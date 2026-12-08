package com.example.soundshare.devenv.experiments.hrtf.atmos

import com.example.soundshare.devenv.experiments.hrtf.AtmosOamdFrame
import com.example.soundshare.devenv.experiments.hrtf.AtmosObjectState
import com.example.soundshare.devenv.experiments.hrtf.Speaker71

/**
 * Stateful ETSI TS 103 420 Dolby Atmos OAMD (`object_audio_metadata_payload`) parser
 * matching the OpenJOC (`openjoc-oamd`) bitstream layout and coordinate math.
 *
 * Thread safety: [detectedJoc] is `@Volatile`; [parseSample] and [reset] are
 * designed to be driven sequentially by the extractor/playback thread or guarded
 * by the caller. Never throws on malformed or truncated inputs.
 */
class AtmosOamdParser {

    @Volatile
    var detectedJoc: Boolean = false

    private var objectStates: Array<PersistentObjectState> = emptyArray()

    fun reset() {
        detectedJoc = false
        objectStates = emptyArray()
    }

    /**
     * Scans one raw `MediaExtractor` E-AC-3 sample buffer of [length] bytes at
     * [presentationTimeUs] and decodes any embedded OAMD metadata frames.
     *
     * Never mutates [bytes] and never throws on truncated/corrupt input.
     */
    fun parseSample(
        bytes: ByteArray,
        length: Int,
        presentationTimeUs: Long,
    ): List<AtmosOamdFrame> {
        if (length <= 0 || length > bytes.size) return emptyList()
        val scan = Eac3EmdfScanner.scanSample(bytes, offset = 0, length = length)
        if (scan.hasJocPayload || scan.jocComplexityIndex != null) {
            detectedJoc = true
        }
        if (scan.oamdPayloads.isEmpty()) {
            return emptyList()
        }
        val sampleRate = if (scan.sampleRate > 0) scan.sampleRate else DEFAULT_SAMPLE_RATE
        val out = ArrayList<AtmosOamdFrame>(scan.oamdPayloads.size)
        for (payload in scan.oamdPayloads) {
            out.addAll(parseOamdPayload(payload, presentationTimeUs, sampleRate))
        }
        return out
    }

    /**
     * Decodes a standalone OAMD payload (EMDF payload ID 11) into one or more
     * [AtmosOamdFrame] entries (one per metadata update block).
     */
    fun parseOamdPayload(
        payload: ByteArray,
        presentationTimeUs: Long = 0L,
        sampleRate: Int = DEFAULT_SAMPLE_RATE,
    ): List<AtmosOamdFrame> {
        if (payload.isEmpty()) return emptyList()
        val reader = BitReader(payload)

        // Clause 5.5.2 & 5.5.3: OAMD content prefix
        var syntaxVersion = reader.readBits(2)
        if (syntaxVersion == 3) {
            syntaxVersion += reader.readBits(3)
        }
        var objectCountBits = reader.readBits(5)
        if (objectCountBits == 31) {
            objectCountBits += reader.readBits(7)
        }
        if (reader.hasOverflowed || objectCountBits < 0) return emptyList()
        val objectCount = objectCountBits + 1

        val assignment = parseProgramAssignment(reader, objectCount) ?: return emptyList()
        val altObjDataPresent = reader.readFlag()
        var elementCount = reader.readBits(4)
        if (elementCount == 15) {
            elementCount += reader.readBits(5)
        }
        if (reader.hasOverflowed || elementCount < 0) return emptyList()

        ensureStateCapacity(objectCount, assignment.anchors)

        var decodedBlocks: List<MutableBlockResult>? = null

        // Clause 5.5.4: oa_element_md windows
        for (elemIdx in 0 until elementCount) {
            val elementId = reader.readBits(4)
            val sizeMinusOne = reader.readVariableBits(4, maxGroups = 4, allowContinuationAtLimit = true)
            if (reader.hasOverflowed || elementId < 0 || sizeMinusOne < 0) return emptyList()
            val sizeBytes = sizeMinusOne + 1
            val elementReader = reader.sliceBits(sizeBytes * 8) ?: return emptyList()

            val altDataId = if (altObjDataPresent) elementReader.readBits(4) else 0
            if (elementReader.hasOverflowed) return emptyList()
            if (elementId == 1 && altObjDataPresent && altDataId != 0) {
                return emptyList()
            }
            @Suppress("UNUSED_VARIABLE")
            val discardUnknown = elementReader.readFlag()
            if (elementReader.hasOverflowed) return emptyList()

            when (elementId) {
                1 -> {
                    val blocks = parseObjectElement(
                        reader = elementReader,
                        anchors = assignment.anchors,
                        bedChannelMask = assignment.bedChannelMask,
                        basePtsUs = presentationTimeUs,
                        sampleRate = sampleRate,
                    ) ?: return emptyList()
                    decodedBlocks = blocks
                }
                5 -> {
                    val currentBlocks = decodedBlocks
                    if (currentBlocks != null) {
                        applyExtendedObjectElement(
                            reader = elementReader,
                            anchors = assignment.anchors,
                            blocks = currentBlocks,
                        )
                    }
                }
                else -> {
                    // Bounded window (e.g., trim element ID 2 or unknown elements): skipped cleanly
                }
            }
        }

        val finalBlocks = decodedBlocks ?: return emptyList()
        return finalBlocks.map { block ->
            AtmosOamdFrame(
                presentationTimeUs = block.ptsUs,
                rampDurationSamples = block.rampDuration,
                objectCount = objectCount,
                bedChannelMask = assignment.bedChannelMask,
                objects = block.objects.toList(),
            )
        }
    }

    private fun parseProgramAssignment(
        reader: BitReader,
        objectCount: Int,
    ): ProgramAssignment? {
        val anchors = ArrayList<ObjectAnchor>(objectCount)
        var bedMask = 0

        val dynamicOnly = reader.readFlag()
        if (reader.hasOverflowed) return null

        if (dynamicOnly) {
            val lfePresent = reader.readFlag()
            if (reader.hasOverflowed) return null
            if (lfePresent) {
                if (objectCount < 2) return null
                anchors.add(ObjectAnchor.Bed(SpeakerLabel.RC_LFE))
                bedMask = bedMask or SpeakerLabel.RC_LFE.maskBit
            }
            while (anchors.size < objectCount) {
                anchors.add(ObjectAnchor.Dynamic)
            }
        } else {
            val flags = reader.readBits(4)
            if (reader.hasOverflowed || flags < 0) return null
            val hasBed = (flags and 0b1000) != 0
            val hasIsf = (flags and 0b0100) != 0
            val hasDynamic = (flags and 0b0010) != 0
            val hasReserved = (flags and 0b0001) != 0

            if (hasBed) {
                @Suppress("UNUSED_VARIABLE")
                val bedChannelDistribute = reader.readFlag()
                val bedCount = if (reader.readFlag()) reader.readBits(3) + 2 else 1
                if (reader.hasOverflowed || bedCount <= 0) return null
                for (b in 0 until bedCount) {
                    val lfeOnly = reader.readFlag()
                    if (reader.hasOverflowed) return null
                    if (lfeOnly) {
                        anchors.add(ObjectAnchor.Bed(SpeakerLabel.RC_LFE))
                        bedMask = bedMask or SpeakerLabel.RC_LFE.maskBit
                    } else if (reader.readFlag()) {
                        val stdMask = reader.readBits(10)
                        if (reader.hasOverflowed || stdMask < 0) return null
                        for ((bitIdx, labels) in STANDARD_BED_TABLE.withIndex()) {
                            if ((stdMask and (1 shl bitIdx)) != 0) {
                                for (lbl in labels) {
                                    anchors.add(ObjectAnchor.Bed(lbl))
                                    bedMask = bedMask or lbl.maskBit
                                }
                            }
                        }
                    } else {
                        val nonStdMask = reader.readBits(17)
                        if (reader.hasOverflowed || nonStdMask < 0) return null
                        for ((bitIdx, lbl) in NONSTANDARD_BED_TABLE.withIndex()) {
                            if ((nonStdMask and (1 shl bitIdx)) != 0) {
                                anchors.add(ObjectAnchor.Bed(lbl))
                                bedMask = bedMask or lbl.maskBit
                            }
                        }
                    }
                }
            }

            if (hasIsf) {
                val isfIndex = reader.readBits(3)
                if (reader.hasOverflowed || isfIndex < 0 || isfIndex > 5) return null
                val isfCoords = isfAnchorCoords(isfIndex)
                for (coord in isfCoords) {
                    anchors.add(ObjectAnchor.Isf(coord.x, coord.y, coord.z))
                }
            }

            if (hasDynamic) {
                var dynBits = reader.readBits(5)
                if (dynBits == 31) {
                    dynBits += reader.readBits(7)
                }
                if (reader.hasOverflowed || dynBits < 0) return null
                val dynCount = dynBits + 1
                repeat(dynCount) {
                    anchors.add(ObjectAnchor.Dynamic)
                }
            }

            if (hasReserved) {
                val reservedBytes = reader.readBits(4) + 1
                if (reader.hasOverflowed || reservedBytes <= 0) return null
                if (!reader.skipBits(reservedBytes * 8)) return null
            }

            if (anchors.size != objectCount) return null
        }

        return ProgramAssignment(anchors = anchors, bedChannelMask = bedMask)
    }

    private fun parseObjectElement(
        reader: BitReader,
        anchors: List<ObjectAnchor>,
        bedChannelMask: Int,
        basePtsUs: Long,
        sampleRate: Int,
    ): List<MutableBlockResult>? {
        // Clauses 5.5.6 and 5.5.7: timing
        val sampleOffsetCode = reader.readBits(2)
        val sampleOffset = when (sampleOffsetCode) {
            0 -> 0
            1 -> {
                val idx = reader.readBits(2)
                if (reader.hasOverflowed || idx < 0) return null
                SAMPLE_OFFSETS[idx]
            }
            2 -> {
                val v = reader.readBits(5)
                if (reader.hasOverflowed || v < 0) return null
                v
            }
            else -> return null
        }
        val blockCount = reader.readBits(3) + 1
        if (reader.hasOverflowed || blockCount <= 0) return null

        val blockTimings = ArrayList<BlockTiming>(blockCount)
        for (b in 0 until blockCount) {
            val factor = reader.readBits(6)
            val rampCode = reader.readBits(2)
            if (reader.hasOverflowed || factor < 0 || rampCode < 0) return null
            val rampDuration = when (rampCode) {
                0 -> 0
                1 -> 512
                2 -> 1536
                3 -> {
                    if (reader.readFlag()) {
                        val rIdx = reader.readBits(4)
                        if (reader.hasOverflowed || rIdx < 0) return null
                        RAMP_DURATIONS[rIdx]
                    } else {
                        val rVal = reader.readBits(11)
                        if (reader.hasOverflowed || rVal < 0) return null
                        rVal
                    }
                }
                else -> return null
            }
            blockTimings.add(
                BlockTiming(
                    startSample = sampleOffset + 32 * factor,
                    rampDuration = rampDuration,
                ),
            )
        }

        val reservedAbsent = reader.readFlag()
        if (!reservedAbsent) {
            val reserved = reader.readBits(5)
            if (reader.hasOverflowed || reserved != 0) return null
        }
        if (reader.hasOverflowed) return null

        val rate = if (sampleRate > 0) sampleRate.toLong() else DEFAULT_SAMPLE_RATE.toLong()
        val blocks = List(blockCount) { b ->
            val t = blockTimings[b]
            val ptsUs = basePtsUs + (t.startSample.toLong() * 1_000_000L) / rate
            MutableBlockResult(
                ptsUs = ptsUs,
                rampDuration = t.rampDuration,
                bedChannelMask = bedChannelMask,
                objects = ArrayList(anchors.size),
                codings = ArrayList(anchors.size),
            )
        }

        // Clause 5.5.5: object-major loop over objects, then blocks
        for (objIdx in anchors.indices) {
            val anchor = anchors[objIdx]
            val isBed = anchor !is ObjectAnchor.Dynamic
            val state = objectStates[objIdx]

            for (blkIdx in 0 until blockCount) {
                val active = !reader.readFlag()
                if (reader.hasOverflowed) return null

                val basicStatus = when {
                    !active -> 0
                    blkIdx == 0 -> 1
                    else -> reader.readBits(2)
                }
                if (reader.hasOverflowed || basicStatus < 0) return null

                val priorGainInBlock = if (objIdx > 0) {
                    blocks[blkIdx].objects[objIdx - 1].gainDb
                } else {
                    0f
                }

                val newGainDb = parseBasicInfo(
                    reader = reader,
                    status = basicStatus,
                    priorObjectGainInBlock = priorGainInBlock,
                    previousGainDb = state.gainDb,
                    active = active,
                ) ?: return null

                val renderStatus = when {
                    !active || isBed -> 0
                    blkIdx == 0 -> 1
                    else -> reader.readBits(2)
                }
                if (reader.hasOverflowed || renderStatus < 0) return null

                val coding = parseRenderInfo(
                    reader = reader,
                    status = renderStatus,
                    blockIndex = blkIdx,
                    anchor = anchor,
                    state = state,
                ) ?: return null

                if (active) {
                    state.gainDb = newGainDb
                    state.hasPriorState = true
                }

                // Additional table data flag is always present per object per block
                if (reader.readFlag()) {
                    val extraBytes = reader.readBits(4) + 1
                    if (reader.hasOverflowed || !reader.skipBits(extraBytes * 8)) return null
                }
                if (reader.hasOverflowed) return null

                val objState = AtmosObjectState(
                    objectId = objIdx,
                    x = state.x.coerceIn(0f, 1f),
                    y = state.y.coerceIn(0f, 1f),
                    z = state.z.coerceIn(-1f, 1f),
                    size = state.size.coerceIn(0f, 1f),
                    gainDb = if (active) newGainDb else MUTED_GAIN_DB,
                    isBed = isBed,
                    active = active,
                )
                blocks[blkIdx].objects.add(objState)
                blocks[blkIdx].codings.add(coding)
            }
        }

        return blocks
    }

    private fun parseBasicInfo(
        reader: BitReader,
        status: Int,
        priorObjectGainInBlock: Float,
        previousGainDb: Float,
        active: Boolean,
    ): Float? {
        return when (status) {
            0 -> if (active) MUTED_GAIN_DB else previousGainDb
            2 -> previousGainDb
            1, 3 -> {
                val mask = if (status == 1) 0b11 else reader.readBits(2)
                if (reader.hasOverflowed || mask < 0) return null
                val gainDb = if ((mask and 0b10) != 0) {
                    val idx = reader.readBits(2)
                    if (reader.hasOverflowed || idx < 0) return null
                    when (idx) {
                        0 -> 0f
                        1 -> MUTED_GAIN_DB
                        2 -> {
                            val bits = reader.readBits(6)
                            if (reader.hasOverflowed || bits < 0) return null
                            if (bits <= 14) (15 - bits).toFloat() else (14 - bits).toFloat()
                        }
                        3 -> priorObjectGainInBlock
                        else -> return null
                    }
                } else {
                    previousGainDb
                }
                if ((mask and 0b01) != 0) {
                    val defaultPriority = reader.readFlag()
                    if (!defaultPriority) {
                        reader.skipBits(5)
                    }
                    if (reader.hasOverflowed) return null
                }
                gainDb
            }
            else -> null
        }
    }

    private fun parseRenderInfo(
        reader: BitReader,
        status: Int,
        blockIndex: Int,
        anchor: ObjectAnchor,
        state: PersistentObjectState,
    ): PositionCoding? {
        when (status) {
            0 -> {
                // Bed/ISF keep canonical room position; inactive dynamic objects retain prior coordinates
                if (anchor is ObjectAnchor.Bed) {
                    state.x = anchor.label.x
                    state.y = anchor.label.y
                    state.z = anchor.label.z
                    state.size = 0f
                } else if (anchor is ObjectAnchor.Isf) {
                    state.x = anchor.x
                    state.y = anchor.y
                    state.z = anchor.z
                    state.size = 0f
                }
                return PositionCoding.Absolute(state.xBits, state.yBits, state.zSigned)
            }
            2 -> {
                return PositionCoding.Absolute(state.xBits, state.yBits, state.zSigned)
            }
            1, 3 -> {
                val mask = if (status == 1) 0b1111 else reader.readBits(4)
                if (reader.hasOverflowed || mask < 0) return null

                var coding: PositionCoding = PositionCoding.Absolute(state.xBits, state.yBits, state.zSigned)

                if ((mask and 0b1000) != 0) {
                    val differential = (blockIndex != 0) && reader.readFlag()
                    if (reader.hasOverflowed) return null
                    if (differential) {
                        val prevX = state.xBits
                        val prevY = state.yBits
                        val prevZ = state.zSigned
                        val dx = reader.readSignedBits(3)
                        val dy = reader.readSignedBits(3)
                        val dz = reader.readSignedBits(3)
                        if (reader.hasOverflowed) return null

                        state.x = (prevX / 62f + dx / 62f).coerceIn(0f, 1f)
                        state.y = (prevY / 62f + dy / 62f).coerceIn(0f, 1f)
                        state.z = (prevZ / 15f + dz / 15f).coerceIn(-1f, 1f)
                        state.xBits = (prevX + dx).coerceIn(0, 62)
                        state.yBits = (prevY + dy).coerceIn(0, 62)
                        state.zSigned = (prevZ + dz).coerceIn(-15, 15)
                        coding = PositionCoding.Differential(prevX, prevY, prevZ, dx, dy, dz)
                    } else {
                        val xBits = reader.readBits(6)
                        val yBits = reader.readBits(6)
                        val zPositive = reader.readFlag()
                        val zMag = reader.readBits(4)
                        if (reader.hasOverflowed || xBits < 0 || yBits < 0 || zMag < 0) return null
                        val zSigned = if (zPositive) zMag else -zMag

                        state.xBits = xBits.coerceIn(0, 62)
                        state.yBits = yBits.coerceIn(0, 62)
                        state.zSigned = zSigned.coerceIn(-15, 15)
                        state.x = (xBits / 62f).coerceIn(0f, 1f)
                        state.y = (yBits / 62f).coerceIn(0f, 1f)
                        state.z = (zSigned / 15f).coerceIn(-1f, 1f)
                        coding = PositionCoding.Absolute(state.xBits, state.yBits, state.zSigned)
                    }

                    // Distance fields (clauses 5.6.1.1.15 - 5.6.1.1.17)
                    if (reader.readFlag()) {
                        if (!reader.readFlag()) {
                            reader.skipBits(4)
                        }
                        if (reader.hasOverflowed) return null
                    }
                }

                if ((mask and 0b0100) != 0) {
                    val zoneIdx = reader.readBits(3)
                    reader.readFlag() // elevation zone
                    if (reader.hasOverflowed || zoneIdx > 5) return null
                }

                if ((mask and 0b0010) != 0) {
                    val sizeIdx = reader.readBits(2)
                    if (reader.hasOverflowed || sizeIdx < 0) return null
                    state.size = when (sizeIdx) {
                        0 -> 0f
                        1 -> {
                            val u = reader.readBits(5)
                            if (reader.hasOverflowed || u < 0) return null
                            (u / 31f).coerceIn(0f, 1f)
                        }
                        2 -> {
                            val w = reader.readBits(5)
                            val d = reader.readBits(5)
                            val h = reader.readBits(5)
                            if (reader.hasOverflowed || w < 0 || d < 0 || h < 0) return null
                            ((w + d + h) / (3f * 31f)).coerceIn(0f, 1f)
                        }
                        else -> return null
                    }
                }

                if ((mask and 0b0001) != 0) {
                    val screenAnchor = reader.readFlag()
                    if (screenAnchor) {
                        reader.skipBits(5) // screen_factor(3) + depth_factor(2)
                    }
                    if (reader.hasOverflowed) return null
                }

                reader.readFlag() // channel_lock
                if (reader.hasOverflowed) return null
                return coding
            }
            else -> return null
        }
    }

    private fun applyExtendedObjectElement(
        reader: BitReader,
        anchors: List<ObjectAnchor>,
        blocks: List<MutableBlockResult>,
    ) {
        val blockCount = blocks.size
        // Divergence block (clause 5.5.14)
        if (reader.readFlag()) {
            for (objIdx in anchors.indices) {
                val isBed = anchors[objIdx] !is ObjectAnchor.Dynamic
                for (blkIdx in 0 until blockCount) {
                    val obj = blocks[blkIdx].objects[objIdx]
                    if (obj.active && !isBed && reader.readFlag()) {
                        when (reader.readBits(2)) {
                            0 -> reader.skipBits(2)
                            1 -> {}
                            2 -> reader.skipBits(6)
                            else -> return
                        }
                        if (reader.hasOverflowed) return
                    }
                }
            }
        }
        // Extended precision block (clause 5.5.15)
        if (reader.readFlag()) {
            for (objIdx in anchors.indices) {
                val isBed = anchors[objIdx] !is ObjectAnchor.Dynamic
                for (blkIdx in 0 until blockCount) {
                    val obj = blocks[blkIdx].objects[objIdx]
                    if (obj.active && !isBed && reader.readFlag()) {
                        val presence = reader.readBits(3)
                        if (reader.hasOverflowed || presence < 0) return
                        val extX = if ((presence and 0b100) != 0) decodeExtendedOffset(reader.readBits(2)) else 0
                        val extY = if ((presence and 0b010) != 0) decodeExtendedOffset(reader.readBits(2)) else 0
                        val extZ = if ((presence and 0b001) != 0) decodeExtendedOffset(reader.readBits(2)) else 0
                        if (reader.hasOverflowed) return

                        val coding = blocks[blkIdx].codings[objIdx]
                        val (newX, newY, newZ) = when (coding) {
                            is PositionCoding.Absolute -> Triple(
                                (coding.x / 62f + extX / 310f).coerceIn(0f, 1f),
                                (coding.y / 62f + extY / 310f).coerceIn(0f, 1f),
                                (coding.z / 15f + extZ / 75f).coerceIn(-1f, 1f),
                            )
                            is PositionCoding.Differential -> Triple(
                                (coding.prevX / 62f + coding.dx / 62f + extX / 310f).coerceIn(0f, 1f),
                                (coding.prevY / 62f + coding.dy / 62f + extY / 310f).coerceIn(0f, 1f),
                                (coding.prevZ / 15f + coding.dz / 15f + extZ / 75f).coerceIn(-1f, 1f),
                            )
                        }
                        blocks[blkIdx].objects[objIdx] = obj.copy(x = newX, y = newY, z = newZ)
                        if (blkIdx == blockCount - 1) {
                            objectStates[objIdx].x = newX
                            objectStates[objIdx].y = newY
                            objectStates[objIdx].z = newZ
                        }
                    }
                }
            }
        }
    }

    private fun decodeExtendedOffset(code: Int): Int = when (code) {
        0 -> 1
        1 -> 2
        2 -> -1
        3 -> -2
        else -> 0
    }

    private fun ensureStateCapacity(objectCount: Int, anchors: List<ObjectAnchor>) {
        if (objectStates.size == objectCount) return
        val next = Array(objectCount) { idx ->
            val existing = objectStates.getOrNull(idx)
            if (existing != null) {
                existing
            } else {
                when (val a = anchors.getOrNull(idx)) {
                    is ObjectAnchor.Bed -> PersistentObjectState(
                        x = a.label.x,
                        y = a.label.y,
                        z = a.label.z,
                    )
                    is ObjectAnchor.Isf -> PersistentObjectState(
                        x = a.x,
                        y = a.y,
                        z = a.z,
                    )
                    else -> PersistentObjectState()
                }
            }
        }
        objectStates = next
    }

    private data class PersistentObjectState(
        var xBits: Int = 31,
        var yBits: Int = 31,
        var zSigned: Int = 0,
        var x: Float = 0.5f,
        var y: Float = 0.5f,
        var z: Float = 0f,
        var size: Float = 0f,
        var gainDb: Float = 0f,
        var hasPriorState: Boolean = false,
    )

    private sealed interface ObjectAnchor {
        data class Bed(val label: SpeakerLabel) : ObjectAnchor
        data class Isf(val x: Float, val y: Float, val z: Float) : ObjectAnchor
        data object Dynamic : ObjectAnchor
    }

    private sealed interface PositionCoding {
        data class Absolute(val x: Int, val y: Int, val z: Int) : PositionCoding
        data class Differential(
            val prevX: Int,
            val prevY: Int,
            val prevZ: Int,
            val dx: Int,
            val dy: Int,
            val dz: Int,
        ) : PositionCoding
    }

    private data class ProgramAssignment(
        val anchors: List<ObjectAnchor>,
        val bedChannelMask: Int,
    )

    private data class BlockTiming(
        val startSample: Int,
        val rampDuration: Int,
    )

    private data class MutableBlockResult(
        val ptsUs: Long,
        val rampDuration: Int,
        val bedChannelMask: Int,
        val objects: ArrayList<AtmosObjectState>,
        val codings: ArrayList<PositionCoding>,
    )

    private enum class SpeakerLabel(
        val maskBit: Int,
        val x: Float,
        val y: Float,
        val z: Float,
    ) {
        RC_L(Speaker71.FL.maskBit, 0f, 0f, 0f),
        RC_R(Speaker71.FR.maskBit, 1f, 0f, 0f),
        RC_C(Speaker71.FC.maskBit, 0.5f, 0f, 0f),
        RC_LFE(Speaker71.LFE.maskBit, 0.5f, 0f, 0f),
        RC_LS(Speaker71.SL.maskBit, 0f, 0.5f, 0f),
        RC_RS(Speaker71.SR.maskBit, 1f, 0.5f, 0f),
        RC_LB(Speaker71.BL.maskBit, 0f, 1f, 0f),
        RC_RB(Speaker71.BR.maskBit, 1f, 1f, 0f),
        RC_TFL(1 shl 8, 0f, 0f, 1f),
        RC_TFR(1 shl 9, 1f, 0f, 1f),
        RC_TSL(1 shl 10, 0f, 0.5f, 1f),
        RC_TSR(1 shl 11, 1f, 0.5f, 1f),
        RC_TBL(1 shl 12, 0f, 1f, 1f),
        RC_TBR(1 shl 13, 1f, 1f, 1f),
        RC_LW(1 shl 14, 0f, 0.25f, 0f),
        RC_RW(1 shl 15, 1f, 0.25f, 0f),
        RC_LFE2(1 shl 16, 0.5f, 0f, 0f),
    }

    private data class IsfCoord(val x: Float, val y: Float, val z: Float)

    private fun isfAnchorCoords(index: Int): List<IsfCoord> {
        val counts = when (index) {
            0 -> intArrayOf(3, 1, 0, 0)
            1 -> intArrayOf(5, 3, 0, 0)
            2 -> intArrayOf(7, 3, 0, 0)
            3 -> intArrayOf(9, 5, 0, 0)
            4 -> intArrayOf(7, 5, 3, 0)
            5 -> intArrayOf(15, 9, 5, 1)
            else -> return emptyList()
        }
        val zByRing = floatArrayOf(0f, 1f, -1f, 1f)
        val out = ArrayList<IsfCoord>()
        for (ringIdx in counts.indices) {
            val count = counts[ringIdx]
            val z = zByRing[ringIdx]
            if (ringIdx == 3 && count == 1) {
                out.add(IsfCoord(0.5f, 0.5f, 1f))
                continue
            }
            for (i in 0 until count) {
                val frac = if (count <= 1) 0.5f else i.toFloat() / (count - 1).toFloat()
                out.add(IsfCoord(frac, 0.25f, z))
            }
        }
        return out
    }

    companion object {
        private const val DEFAULT_SAMPLE_RATE = 48_000
        private const val MUTED_GAIN_DB = -96f

        private val SAMPLE_OFFSETS = intArrayOf(8, 16, 18, 24)
        private val RAMP_DURATIONS = intArrayOf(
            32, 64, 128, 256, 320, 480, 1000, 1001,
            1024, 1600, 1601, 1602, 1920, 2000, 2002, 2048,
        )

        // TS 103 420 Table 12 (Standard bed assignment, ascending bit order 0..9)
        private val STANDARD_BED_TABLE: Array<Array<SpeakerLabel>> = arrayOf(
            arrayOf(SpeakerLabel.RC_LFE2),
            arrayOf(SpeakerLabel.RC_LW, SpeakerLabel.RC_RW),
            arrayOf(SpeakerLabel.RC_TBL, SpeakerLabel.RC_TBR),
            arrayOf(SpeakerLabel.RC_TSL, SpeakerLabel.RC_TSR),
            arrayOf(SpeakerLabel.RC_TFL, SpeakerLabel.RC_TFR),
            arrayOf(SpeakerLabel.RC_LB, SpeakerLabel.RC_RB),
            arrayOf(SpeakerLabel.RC_LS, SpeakerLabel.RC_RS),
            arrayOf(SpeakerLabel.RC_LFE),
            arrayOf(SpeakerLabel.RC_C),
            arrayOf(SpeakerLabel.RC_L, SpeakerLabel.RC_R),
        )

        // TS 103 420 Table 13 (Non-standard bed assignment, ascending bit order 0..16)
        private val NONSTANDARD_BED_TABLE: Array<SpeakerLabel> = arrayOf(
            SpeakerLabel.RC_LFE2,
            SpeakerLabel.RC_RW,
            SpeakerLabel.RC_LW,
            SpeakerLabel.RC_TBR,
            SpeakerLabel.RC_TBL,
            SpeakerLabel.RC_TSR,
            SpeakerLabel.RC_TSL,
            SpeakerLabel.RC_TFR,
            SpeakerLabel.RC_TFL,
            SpeakerLabel.RC_RB,
            SpeakerLabel.RC_LB,
            SpeakerLabel.RC_RS,
            SpeakerLabel.RC_LS,
            SpeakerLabel.RC_LFE,
            SpeakerLabel.RC_C,
            SpeakerLabel.RC_R,
            SpeakerLabel.RC_L,
        )
    }
}
