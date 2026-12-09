package com.example.soundshare.binaural

import com.example.soundshare.ui.binaural.AcousticBand
import com.example.soundshare.ui.binaural.AtmosElementKind
import com.example.soundshare.ui.binaural.DolbyDecodeStatus
import com.example.soundshare.ui.binaural.HrirChannelLayout
import com.example.soundshare.ui.binaural.ObjectTrackingSource
import com.example.soundshare.ui.binaural.RoomViewMode
import com.example.soundshare.ui.binaural.Speaker71
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class BinauralTelemetryDecoderTest {

    @Test
    fun decodeTelemetry_unpacksScalarsAndAtmosObjects() {
        val scalars = FloatArray(39) { 0f }.apply {
            this[0] = -14.5f // leftRmsDb
            this[1] = -16.2f // rightRmsDb
            this[2] = -3.1f  // leftPeakDb
            this[3] = -4.0f  // rightPeakDb
            this[4] = 1.7f   // ildDb
            for (i in 0 until 8) {
                this[5 + i] = -20f - i
                this[13 + i] = 0.5f + i * 0.05f
            }
            this[21] = -0.35f // trackedX
            this[22] = 0.65f  // trackedY
            this[23] = 1f     // trackedActive
            this[24] = 0.72f  // lfePulseLevel
            this[25] = 0b1010_0101.toFloat() // activeSpeakerMask
            this[26] = 0b0000_0011.toFloat() // movingObjectMask
            this[27] = 6f     // pingedSpeakerIdx -> SL (6)
            this[28] = 8f     // effectiveChannels
            this[29] = 18.5f  // outputLatencyMs
            this[30] = 1f     // muteBedActive
            this[31] = ObjectTrackingSource.REAL_ATMOS_OAMD.nativeCode.toFloat()
            this[32] = 4f     // atmosTotalObjectCount
            this[33] = 0f     // activeBandCount
            this[34] = 42_500f // positionMs
            this[35] = 180_000f // durationMs
            this[36] = 1f     // isPlaying
            this[37] = 0f     // isPaused
            this[38] = 3f     // underrunCount
        }

        // Packed recordType == 1 (AtmosObjectState), count = 3
        val packed = ByteBuffer.allocate(2 + 3 * 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(1.toByte())
            put(3.toByte())
            // Object 0: active dynamic object
            putInt(11)
            putInt(0x01) // active=true, isBed=false
            putFloat(0.25f)
            putFloat(0.75f)
            putFloat(0.5f)
            putFloat(-1.5f)
            // Object 1: bed object
            putInt(2)
            putInt(0x03) // active=true, isBed=true
            putFloat(0.0f)
            putFloat(0.0f)
            putFloat(0.0f)
            putFloat(-6.0f)
            // Object 2: static object
            putInt(7)
            putInt(0x05) // active=true, static object
            putFloat(0.3f)
            putFloat(0.4f)
            putFloat(0.5f)
            putFloat(0.0f)
        }.array()

        val decoded = BinauralTelemetryDecoder.decodeTelemetry(
            scalars = scalars,
            packedObjects = packed,
            viewMode = RoomViewMode.SURROUND_FOCUS,
        )

        assertTrue(decoded.isPlaying)
        assertFalse(decoded.isPaused)
        assertEquals(42_500L, decoded.positionMs)
        assertEquals(180_000L, decoded.durationMs)

        val t = decoded.telemetry
        assertEquals(-14.5f, t.leftRmsDb, 1e-4f)
        assertEquals(-16.2f, t.rightRmsDb, 1e-4f)
        assertEquals(-3.1f, t.leftPeakDb, 1e-4f)
        assertEquals(-4.0f, t.rightPeakDb, 1e-4f)
        assertEquals(1.7f, t.ildDb, 1e-4f)
        assertEquals(-23f, t.channelRmsDb[3], 1e-4f)
        assertEquals(0.75f, t.channelGainsLinear[5], 1e-4f)
        assertEquals(-0.35f, t.trackedObject.x, 1e-4f)
        assertEquals(0.65f, t.trackedObject.y, 1e-4f)
        assertTrue(t.trackedObject.active)
        assertEquals(0b1010_0101, t.activeSpeakerMask)
        assertEquals(0b0000_0011, t.movingObjectMask)
        assertEquals(Speaker71.SL, t.pingedSpeaker)
        assertEquals(8, t.effectiveChannels)
        assertEquals(18.5f, t.outputLatencyMs, 1e-4f)
        assertTrue(t.muteBedActive)
        assertEquals(3L, t.underrunCount)

        val snap = t.roomSnapshot
        assertEquals(RoomViewMode.SURROUND_FOCUS, snap.viewMode)
        assertEquals(ObjectTrackingSource.REAL_ATMOS_OAMD, snap.trackingSource)
        assertEquals(4, snap.atmosTotalObjectCount)
        assertEquals(0.72f, snap.lfePulseLevel, 1e-4f)
        assertEquals(3, snap.atmosObjects.size)

        val obj0 = snap.atmosObjects[0]
        assertEquals(11, obj0.objectId)
        assertTrue(obj0.active)
        assertFalse(obj0.isBed)
        assertEquals(AtmosElementKind.DYNAMIC_OBJECT, obj0.kind)
        assertEquals(0.25f, obj0.x, 1e-4f)
        assertEquals(0.75f, obj0.y, 1e-4f)
        assertEquals(0.5f, obj0.z, 1e-4f)
        assertEquals(-1.5f, obj0.gainDb, 1e-4f)

        val obj1 = snap.atmosObjects[1]
        assertEquals(2, obj1.objectId)
        assertTrue(obj1.active)
        assertTrue(obj1.isBed)
        assertEquals(AtmosElementKind.BED, obj1.kind)

        val obj2 = snap.atmosObjects[2]
        assertEquals(AtmosElementKind.STATIC_OBJECT, obj2.kind)
        assertFalse(obj2.isBed)
    }

    @Test
    fun decodeTelemetry_unpacksAcousticSpectralObjects() {
        val scalars = FloatArray(39) { 0f }.apply {
            this[27] = -1f
            this[31] = ObjectTrackingSource.CHANNEL_ESTIMATE.nativeCode.toFloat()
            this[33] = 2f
        }

        val packed = ByteBuffer.allocate(2 + 2 * 24).order(ByteOrder.LITTLE_ENDIAN).apply {
            put(2.toByte()) // recordType == 2
            put(2.toByte())
            putInt(AcousticBand.VOCAL_MID.nativeCode)
            putInt(1)
            putFloat(-0.2f)
            putFloat(0.8f)
            putFloat(-12.3f)
            putFloat(0.91f)

            putInt(AcousticBand.AIR_FX.nativeCode)
            putInt(0)
            putFloat(0.9f)
            putFloat(-0.4f)
            putFloat(-65.0f)
            putFloat(0.15f)
        }.array()

        val decoded = BinauralTelemetryDecoder.decodeTelemetry(scalars, packed)
        val snap = decoded.telemetry.roomSnapshot

        assertNull(decoded.telemetry.pingedSpeaker)
        assertEquals(ObjectTrackingSource.CHANNEL_ESTIMATE, snap.trackingSource)
        assertEquals(2, snap.activeBandCount)
        assertEquals(2, snap.objects.size)

        assertEquals(AcousticBand.VOCAL_MID, snap.objects[0].band)
        assertTrue(snap.objects[0].active)
        assertEquals(-0.2f, snap.objects[0].x, 1e-4f)
        assertEquals(0.8f, snap.objects[0].y, 1e-4f)
        assertEquals(-12.3f, snap.objects[0].energyDb, 1e-4f)
        assertEquals(0.91f, snap.objects[0].confidence, 1e-4f)

        assertEquals(AcousticBand.AIR_FX, snap.objects[1].band)
        assertFalse(snap.objects[1].active)
    }

    @Test
    fun decodeSelfCheck_parsesPayloadAndTimestamp() {
        val payload = ByteBuffer.allocate(20).order(ByteOrder.LITTLE_ENDIAN).apply {
            putFloat(9.5f)
            putFloat(8.7f)
            putFloat(0.08f)
            putFloat(4.2f)
            putFloat(0.15f)
        }.array()

        val report = BinauralTelemetryDecoder.decodeSelfCheck(
            a = 1L,
            b = 1_700_000_000_000L,
            text = "HRIR verified",
            payload = payload,
        )

        assertTrue(report.passed)
        assertEquals(1_700_000_000_000L, report.checkedAtMs)
        assertEquals(9.5f, report.flLeftRightDb, 1e-4f)
        assertEquals(8.7f, report.frRightLeftDb, 1e-4f)
        assertEquals(0.08f, report.flRightCrossfeedRms, 1e-4f)
        assertEquals(4.2f, report.frontRearDifferenceDb, 1e-4f)
        assertEquals(0.15f, report.fcCenterBalanceDb, 1e-4f)
        assertEquals("HRIR verified", report.message)
    }

    @Test
    fun decodeTrackInfo_parsesBitfieldsAndTsvTracks() {
        val dolbyCode = DolbyDecodeStatus.DOLBY_OPENJOC_71.ordinal.toLong()
        val ch = 8L
        val sr = 48_000L
        val isAtmos = 1L
        val canMuteBed = 1L
        val b = dolbyCode or (ch shl 8) or (sr shl 16) or (isAtmos shl 40) or (canMuteBed shl 41)

        val tsv = (
            "0\taudio/eac3-joc\tDolby Atmos E-AC-3 JOC\t8\t48000\t1\t1\n" +
                "1\taudio/mp4a-latm\tAAC Stereo\t2\t44100\t0\t0\n"
            ).toByteArray(StandardCharsets.UTF_8)

        val decoded = BinauralTelemetryDecoder.decodeTrackInfo(
            a = 0L,
            b = b,
            text = "Dolby Atmos E-AC-3 JOC\nopenjoc-7.1",
            payload = tsv,
        )

        assertEquals(0, decoded.selectedTrackIndex)
        assertEquals(DolbyDecodeStatus.DOLBY_OPENJOC_71, decoded.dolbyStatus)
        assertEquals(8, decoded.channelCount)
        assertEquals(48_000, decoded.sampleRate)
        assertTrue(decoded.isDolbyAtmosJoc)
        assertTrue(decoded.canMuteBed)
        assertEquals("Dolby Atmos E-AC-3 JOC", decoded.codecLabel)
        assertEquals("openjoc-7.1", decoded.decoderName)

        assertEquals(2, decoded.availableTracks.size)
        assertEquals("audio/eac3-joc", decoded.availableTracks[0].mimeType)
        assertTrue(decoded.availableTracks[0].isDefault)
        assertTrue(decoded.availableTracks[0].isDolbyAtmosJoc)
        assertEquals(1, decoded.availableTracks[1].index)
        assertEquals(2, decoded.availableTracks[1].channelCount)
        assertFalse(decoded.availableTracks[1].isDolbyAtmosJoc)
    }

    @Test
    fun decodePackLoaded_parsesPackedLong() {
        val layoutCode = HrirChannelLayout.HESUVI_7CH_SYMMETRIC.nativeCode.toLong()
        val origRate = 44_100L
        val impulseLen = 512L
        val a = layoutCode or (origRate shl 8) or (impulseLen shl 24)

        val decoded = BinauralTelemetryDecoder.decodePackLoadedEvent(
            a = a,
            b = 48_000L,
            text = "bundled:hrir_oal_dflt",
        )

        assertEquals("bundled:hrir_oal_dflt", decoded.packId)
        assertEquals(HrirChannelLayout.HESUVI_7CH_SYMMETRIC, decoded.layout)
        assertEquals(44_100, decoded.originalSampleRate)
        assertEquals(48_000, decoded.sampleRate)
        assertEquals(512, decoded.impulseLength)
    }

    @Test
    fun decoders_handleEmptyTruncatedAndMalformedInputsSafely() {
        val emptyTelemetry = BinauralTelemetryDecoder.decodeTelemetry(
            scalars = FloatArray(0),
            packedObjects = ByteArray(0),
        )
        assertFalse(emptyTelemetry.isPlaying)
        assertEquals(0L, emptyTelemetry.positionMs)

        // NaN / Infinity scalars and truncated packed objects claiming 10 records with only 30 bytes
        val weirdScalars = FloatArray(5) { Float.NaN }
        val truncatedPacked = ByteArray(30).apply {
            this[0] = 1
            this[1] = 10
        }
        val safeTelemetry = BinauralTelemetryDecoder.decodeTelemetry(weirdScalars, truncatedPacked)
        assertEquals(-96f, safeTelemetry.telemetry.leftRmsDb, 1e-4f)
        assertEquals(1, safeTelemetry.telemetry.roomSnapshot.atmosObjects.size)

        val emptySelfCheck = BinauralTelemetryDecoder.decodeSelfCheck(0L, 0L, null, ByteArray(3))
        assertFalse(emptySelfCheck.passed)
        assertEquals("", emptySelfCheck.message)

        val malformedTrackInfo = BinauralTelemetryDecoder.decodeTrackInfo(
            a = -1L,
            b = 99L,
            text = null,
            payload = "bad_line\n1\taudio/flac".toByteArray(StandardCharsets.UTF_8),
        )
        assertEquals(DolbyDecodeStatus.NOT_DOLBY, malformedTrackInfo.dolbyStatus)
        assertEquals(1, malformedTrackInfo.availableTracks.size)
        assertEquals("audio/flac", malformedTrackInfo.availableTracks[0].mimeType)
    }
}
