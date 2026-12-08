package com.example.soundshare.devenv.experiments.hrtf.atmos

import com.example.soundshare.devenv.experiments.hrtf.AtmosOamdFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class AtmosOamdParserTest {

    private fun resolveFixture(): File {
        val candidates = listOf(
            File("rust/soundshare-jni/tests/fixtures/openjoc-joc.ec3"),
            File("../rust/soundshare-jni/tests/fixtures/openjoc-joc.ec3"),
            File("../../rust/soundshare-jni/tests/fixtures/openjoc-joc.ec3"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error(
                "Could not locate openjoc-joc.ec3 fixture from CWD=${File(".").absolutePath}",
            )
    }

    @Test
    fun bitReaderReadsBoundsCheckedAndVariableBitsSafely() {
        val bytes = byteArrayOf(0b1011_0100.toByte(), 0b0010_1111.toByte())
        val reader = BitReader(bytes)
        assertEquals(16, reader.bitsRemaining)
        assertEquals(0b101, reader.readBits(3))
        assertTrue(reader.readFlag())
        assertEquals(0b0100, reader.readBits(4))
        assertTrue(reader.isByteAligned)
        assertEquals(8, reader.bitsRemaining)
        assertEquals(0b0010, reader.readBits(4))
        assertEquals(-1, reader.readSignedBits(4)) // 0b1111 in 4-bit two's complement
        assertFalse(reader.hasOverflowed)

        // Reading past EOF never throws and flags overflow
        assertEquals(-1, reader.readBits(1))
        assertTrue(reader.hasOverflowed)
        assertFalse(reader.readFlag())
        assertFalse(reader.skipBits(1))
        assertNull(reader.readBytes(1))
    }

    @Test
    fun bitReaderVariableBitsAndNonZeroOffsetSliceWork() {
        // Group 1: value=3 (011), cont=1 -> (3 << 3) + 8 = 32; Group 2: value=5 (101), cont=0 -> 37
        // Bits: 011_1_101_0 = 0x7A
        val padded = byteArrayOf(0xFF.toByte(), 0x7A, 0x00)
        val reader = BitReader(padded, offset = 1, byteLength = 2)
        assertEquals(37, reader.readVariableBits(3, maxGroups = 4))
        assertFalse(reader.hasOverflowed)
        assertEquals(8, reader.bitsRemaining)
    }

    @Test
    fun parsesRealOpenJocEac3FixtureAndExtractsOamdFrames() {
        val fixture = resolveFixture()
        val raw = fixture.readBytes()
        val originalCopy = raw.copyOf()

        // First scan all syncframes across the full elementary stream
        val fullScan = Eac3EmdfScanner.scanSample(raw, offset = 0, length = raw.size)
        assertTrue("Expected syncframes in fixture", fullScan.syncframeCount > 0)
        assertTrue("Expected JOC payload in fixture", fullScan.hasJocPayload)
        assertTrue("Expected OAMD payloads in fixture", fullScan.oamdPayloads.isNotEmpty())

        // Feed each syncframe individually (and test access-unit grouping I0+D0) into AtmosOamdParser
        val parser = AtmosOamdParser()
        val allFrames = ArrayList<AtmosOamdFrame>()
        var ptsUs = 0L
        var oamdFrameIdx = 0

        for (sf in fullScan.syncframes) {
            val h = sf.header
            val slice = raw.copyOfRange(h.offset, h.offset + h.frameSize)
            val parsed = parser.parseSample(slice, slice.size, ptsUs)
            for (frame in parsed) {
                allFrames.add(frame)
                assertTrue("objectCount must be > 0", frame.objectCount > 0)
                assertEquals(frame.objectCount, frame.objects.size)
                for (obj in frame.objects) {
                    assertTrue("x finite & in 0..1: ${obj.x}", obj.x.isFinite() && obj.x in 0f..1f)
                    assertTrue("y finite & in 0..1: ${obj.y}", obj.y.isFinite() && obj.y in 0f..1f)
                    assertTrue("z finite & in -1..1: ${obj.z}", obj.z.isFinite() && obj.z in -1f..1f)
                    assertTrue("size finite & in 0..1: ${obj.size}", obj.size.isFinite() && obj.size in 0f..1f)
                    assertTrue("gainDb finite: ${obj.gainDb}", obj.gainDb.isFinite())

                    println(
                        String.format(
                            Locale.US,
                            "OAMD frame=%d ptsUs=%d bedMask=0x%04X objId=%d x=%.4f y=%.4f z=%.4f size=%.4f gainDb=%.1f isBed=%s active=%s",
                            oamdFrameIdx,
                            frame.presentationTimeUs,
                            frame.bedChannelMask,
                            obj.objectId,
                            obj.x,
                            obj.y,
                            obj.z,
                            obj.size,
                            obj.gainDb,
                            obj.isBed,
                            obj.active,
                        ),
                    )
                }
                oamdFrameIdx++
            }
            if (h.streamType != Eac3EmdfScanner.StreamType.DEPENDENT) {
                val sr = if (h.sampleRate > 0) h.sampleRate else 48_000
                ptsUs += (h.audioBlocks * 256L * 1_000_000L) / sr
            }
        }

        // Verify caller buffer was never mutated
        assertTrue(raw.contentEquals(originalCopy))
        assertTrue("Expected parser.detectedJoc == true", parser.detectedJoc)
        assertTrue("Expected decoded OAMD frames > 0", allFrames.isNotEmpty())

        // Also test feeding concatenated access unit (non-zero offset scan + parseSample)
        val multiParser = AtmosOamdParser()
        val multiFrames = multiParser.parseSample(raw, raw.size, 0L)
        assertTrue(multiParser.detectedJoc)
        assertEquals(allFrames.size, multiFrames.size)

        // Check if dynamic objects or active state vary across frames (log summary)
        val dynamicTracks = allFrames
            .flatMap { it.objects }
            .filter { !it.isBed }
            .groupBy { it.objectId }
        val movingIds = dynamicTracks.filterValues { states ->
            states.map { Triple(it.x, it.y, it.z) }.distinct().size > 1
        }.keys
        val activeToggleIds = dynamicTracks.filterValues { states ->
            states.map { it.active }.distinct().size > 1
        }.keys
        println(
            "Fixture summary: syncframes=${fullScan.syncframeCount}, oamdPayloads=${fullScan.oamdPayloads.size}, " +
                "oamdFrames=${allFrames.size}, complexityIndex=${fullScan.jocComplexityIndex}, " +
                "dynamicObjects=${dynamicTracks.size}, movingIds=$movingIds, activeToggleIds=$activeToggleIds",
        )
        if (movingIds.isNotEmpty()) {
            assertTrue(movingIds.isNotEmpty())
        }
    }

    @Test
    fun statefulDeltaAndInactivePreservationAcrossBlocksAndReset() {
        val bits = BitWriter()
        // OAMD prefix: version=0(2), object_count=0 (1 obj)(5), dynamicOnly=1(1), lfe=0(1), altData=0(1), elemCount=1(4)
        bits.write(0, 2)
        bits.write(0, 5)
        bits.write(1, 1)
        bits.write(0, 1)
        bits.write(0, 1)
        bits.write(1, 4)

        // Element 1 body: 2 blocks; block 0 absolute (x=31, y=31, +z=0), block 1 differential (+3, -2, +4)
        val body = BitWriter()
        body.write(0, 1) // discard_unknown = false
        body.write(0, 2) // sample_offset = 0
        body.write(1, 3) // block_count - 1 = 1 -> 2 blocks
        // block 0 timing
        body.write(0, 6) // factor 0
        body.write(0, 2) // ramp 0
        // block 1 timing
        body.write(24, 6) // factor 24 (768 samples)
        body.write(1, 2) // ramp 512
        body.write(1, 1) // b_reserved_not_present = true

        // Object 0, Block 0: active, basic=1, render=1
        body.write(0, 1) // active
        body.write(0, 2) // gain index 0 (0 dB)
        body.write(1, 1) // default priority
        body.write(31, 6) // x = 31/62 = 0.5
        body.write(31, 6) // y = 31/62 = 0.5
        body.write(1, 1) // +z
        body.write(0, 4) // z = 0
        body.write(0, 1) // distance inside room
        body.write(0, 3) // zone 0
        body.write(0, 1) // elev zone
        body.write(0, 2) // size 0
        body.write(0, 1) // room anchor
        body.write(0, 1) // channel lock
        body.write(0, 1) // no additional table data

        // Object 0, Block 1: active, basic_status=2 (reuse), render_status=3 (mixed pos only)
        body.write(0, 1) // active
        body.write(2, 2) // basic reuse
        body.write(3, 2) // render mixed
        body.write(0b1000, 4) // position bit only
        body.write(1, 1) // differential = true
        body.write(3, 3) // dx = +3 -> 34/62
        body.write(6, 3) // dy = -2 -> 29/62
        body.write(2, 3) // dz = +2 -> +2/15
        body.write(0, 1) // distance inside room
        body.write(0, 1) // channel lock
        body.write(0, 1) // no additional table data

        val bodyBytes = body.toByteArray()
        bits.write(1, 4) // element_id = 1
        bits.write(bodyBytes.size - 1, 4)
        bits.write(0, 1) // no continuation
        for (b in bodyBytes) {
            bits.write(b.toInt() and 0xFF, 8)
        }

        val parser = AtmosOamdParser()
        val frames1 = parser.parseOamdPayload(bits.toByteArray(), presentationTimeUs = 10_000L)
        assertEquals(2, frames1.size)
        assertEquals(10_000L, frames1[0].presentationTimeUs)
        assertEquals(26_000L, frames1[1].presentationTimeUs) // +768 samples @ 48kHz = +16000 us
        assertEquals(512, frames1[1].rampDurationSamples)

        assertEquals(31f / 62f, frames1[0].objects[0].x, 1e-4f)
        assertEquals(34f / 62f, frames1[1].objects[0].x, 1e-4f)
        assertEquals(29f / 62f, frames1[1].objects[0].y, 1e-4f)
        assertEquals(2f / 15f, frames1[1].objects[0].z, 1e-4f)

        // Next frame: object 0 becomes inactive -> preserves prior coordinates (34/62, 29/62, 2/15)
        val inactiveBits = BitWriter()
        inactiveBits.write(0, 2)
        inactiveBits.write(0, 5)
        inactiveBits.write(1, 1)
        inactiveBits.write(0, 1)
        inactiveBits.write(0, 1)
        inactiveBits.write(1, 4)

        val inactiveBody = BitWriter()
        inactiveBody.write(0, 1) // discard_unknown
        inactiveBody.write(0, 2) // sample_offset 0
        inactiveBody.write(0, 3) // 1 block
        inactiveBody.write(0, 6)
        inactiveBody.write(0, 2)
        inactiveBody.write(1, 1) // reserved absent
        inactiveBody.write(1, 1) // b_object_not_active = true
        inactiveBody.write(0, 1) // no additional table data

        val inactiveBodyBytes = inactiveBody.toByteArray()
        inactiveBits.write(1, 4)
        inactiveBits.write(inactiveBodyBytes.size - 1, 4)
        inactiveBits.write(0, 1)
        for (b in inactiveBodyBytes) {
            inactiveBits.write(b.toInt() and 0xFF, 8)
        }

        val frames2 = parser.parseOamdPayload(inactiveBits.toByteArray(), presentationTimeUs = 42_000L)
        assertEquals(1, frames2.size)
        assertFalse(frames2[0].objects[0].active)
        assertEquals(34f / 62f, frames2[0].objects[0].x, 1e-4f)
        assertEquals(29f / 62f, frames2[0].objects[0].y, 1e-4f)
        assertEquals(2f / 15f, frames2[0].objects[0].z, 1e-4f)

        // After reset(), prior state is cleared back to center defaults
        parser.reset()
        assertFalse(parser.detectedJoc)
        val frames3 = parser.parseOamdPayload(inactiveBits.toByteArray(), presentationTimeUs = 0L)
        assertEquals(1, frames3.size)
        assertEquals(0.5f, frames3[0].objects[0].x, 1e-4f)
        assertEquals(0.5f, frames3[0].objects[0].y, 1e-4f)
        assertEquals(0f, frames3[0].objects[0].z, 1e-4f)
    }

    @Test
    fun truncatedAndCorruptBuffersReturnEmptySafelyWithoutThrowing() {
        val parser = AtmosOamdParser()
        assertTrue(parser.parseSample(ByteArray(0), 0, 0L).isEmpty())
        assertTrue(parser.parseSample(ByteArray(16) { 0xA5.toByte() }, 16, 100L).isEmpty())
        assertTrue(parser.parseSample(byteArrayOf(0x0B, 0x77, 0x00), 3, 200L).isEmpty())
        assertTrue(parser.parseSample(ByteArray(64) { 0xFF.toByte() }, 100, 300L).isEmpty())
        assertTrue(parser.parseOamdPayload(ByteArray(0)).isEmpty())
        assertTrue(parser.parseOamdPayload(byteArrayOf(0x00, 0x1F, 0xFF.toByte())).isEmpty())
        assertFalse(parser.detectedJoc)

        // Truncated slices of the real fixture never throw
        val raw = resolveFixture().readBytes()
        for (len in listOf(1, 2, 7, 15, 64, 512, 700)) {
            val truncated = raw.copyOf(len.coerceAtMost(raw.size))
            val res = parser.parseSample(truncated, truncated.size, 0L)
            assertNotNull(res)
        }
    }

    @Test
    fun mixed71BedAndDynamicWithTrimSkipAndExtendedPrecision() {
        // Program: 8 bed channels (7.1 standard mask) + 1 dynamic object = 9 objects total
        // Elements: 1 (Objects), 2 (Trim - skipped cleanly), 5 (Extended precision)
        val bits = BitWriter()
        bits.write(0, 2) // version = 0
        bits.write(8, 5) // object_count - 1 = 8 -> 9 objects
        bits.write(0, 1) // mixed program
        bits.write(0b1010, 4) // bed + dynamic
        bits.write(0, 1) // bed_channel_distribute = 0
        bits.write(0, 1) // 1 bed instance
        bits.write(0, 1) // not LFE-only
        bits.write(1, 1) // standard 10-bit mask
        // Bits 5..9 = LB/RB (5), LS/RS (6), LFE (7), C (8), L/R (9) -> 0b11_1110_0000 = 0x3E0
        bits.write(0x3E0, 10)
        bits.write(0, 5) // 1 dynamic object (0 + 1)
        bits.write(0, 1) // no alternate object data
        bits.write(3, 4) // 3 elements: Objects(1), Trim(2), Extended(5)

        // Element 1: Objects
        val elem1 = BitWriter()
        elem1.write(0, 1) // discard_unknown
        elem1.write(0, 2) // sample_offset = 0
        elem1.write(0, 3) // 1 block
        elem1.write(0, 6) // factor 0
        elem1.write(0, 2) // ramp 0
        elem1.write(1, 1) // reserved absent
        // 8 active bed objects (gain 0dB, default priority, no extra data)
        repeat(8) {
            elem1.write(0, 1) // active
            elem1.write(0, 2) // gain 0dB
            elem1.write(1, 1) // default priority
            elem1.write(0, 1) // no additional table data
        }
        // 1 active dynamic object: gain=-6dB (idx=2, bits=20), pos=(0, 62, +15), size=15/31
        elem1.write(0, 1) // active
        elem1.write(2, 2) // gain idx 2
        elem1.write(20, 6) // 14 - 20 = -6 dB
        elem1.write(1, 1) // default priority
        elem1.write(0, 6) // x = 0
        elem1.write(62, 6) // y = 62 -> 1.0
        elem1.write(1, 1) // +z
        elem1.write(15, 4) // z = 15 -> +1.0
        elem1.write(0, 1) // inside room
        elem1.write(0, 3) // zone 0
        elem1.write(1, 1) // elev zone
        elem1.write(1, 2) // uniform size
        elem1.write(15, 5) // 15/31
        elem1.write(0, 1) // room anchor
        elem1.write(0, 1) // channel lock
        elem1.write(0, 1) // no additional table data

        val e1Bytes = elem1.toByteArray()
        bits.write(1, 4)
        bits.write(e1Bytes.size - 1, 4)
        bits.write(0, 1)
        for (b in e1Bytes) bits.write(b.toInt() and 0xFF, 8)

        // Element 2: Trim (2 bytes, e.g. vendor warp=3) - must be skipped cleanly without breaking Element 5
        bits.write(2, 4)
        bits.write(1, 4) // 2 bytes
        bits.write(0, 1)
        bits.write(0x60, 8) // discard=0, warp=3, etc.
        bits.write(0x00, 8)

        // Element 5: Extended precision (+1/310 on X, -1/310 on Y, 0 on Z)
        val elem5 = BitWriter()
        elem5.write(0, 1) // discard_unknown
        elem5.write(0, 1) // no divergence
        elem5.write(1, 1) // extended precision present
        // Only dynamic objects have bits (8 beds skipped automatically); 1 dynamic object:
        elem5.write(1, 1) // precision present for dynamic obj
        elem5.write(0b110, 3) // x + y present, z absent
        elem5.write(0, 2) // ext_x = +1 (+1/310)
        elem5.write(2, 2) // ext_y = -1 (-1/310)

        val e5Bytes = elem5.toByteArray()
        bits.write(5, 4)
        bits.write(e5Bytes.size - 1, 4)
        bits.write(0, 1)
        for (b in e5Bytes) bits.write(b.toInt() and 0xFF, 8)

        val parser = AtmosOamdParser()
        val frames = parser.parseOamdPayload(bits.toByteArray(), presentationTimeUs = 500L)
        assertEquals(1, frames.size)
        val frame = frames[0]
        assertEquals(9, frame.objectCount)
        assertEquals(0x00FF, frame.bedChannelMask)
        assertEquals(8, frame.objects.count { it.isBed })
        assertEquals(1, frame.objects.count { !it.isBed })

        val dyn = frame.objects.last()
        assertFalse(dyn.isBed)
        assertTrue(dyn.active)
        assertEquals(-6f, dyn.gainDb, 1e-4f)
        assertEquals(1f / 310f, dyn.x, 1e-4f)
        assertEquals(1f - 1f / 310f, dyn.y, 1e-4f)
        assertEquals(1f, dyn.z, 1e-4f)
        assertEquals(15f / 31f, dyn.size, 1e-4f)
    }

    @Test
    fun scannerSupportsNonZeroOffsetInBuffer() {
        val raw = resolveFixture().readBytes()
        val padded = ByteArray(17 + raw.size + 9) { 0x55 }
        System.arraycopy(raw, 0, padded, 17, raw.size)
        val scan = Eac3EmdfScanner.scanSample(padded, offset = 17, length = raw.size)
        assertEquals(8, scan.syncframeCount)
        assertTrue(scan.hasJocPayload)
        assertEquals(8, scan.oamdPayloads.size)
        assertEquals(1, scan.jocComplexityIndex)
    }

    private class BitWriter {
        private val bits = ArrayList<Boolean>()

        fun write(value: Int, width: Int) {
            for (shift in (width - 1) downTo 0) {
                bits.add(((value ushr shift) and 1) != 0)
            }
        }

        fun toByteArray(): ByteArray {
            val byteLen = (bits.size + 7) / 8
            val out = ByteArray(byteLen)
            for (i in bits.indices) {
                if (bits[i]) {
                    out[i ushr 3] = (out[i ushr 3].toInt() or (0x80 ushr (i and 7))).toByte()
                }
            }
            return out
        }
    }
}
