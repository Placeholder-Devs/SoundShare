package com.example.soundshare.binaural

import com.example.soundshare.ui.binaural.AcousticBand
import com.example.soundshare.ui.binaural.AcousticObjectEstimate
import com.example.soundshare.ui.binaural.AcousticRoomSnapshot
import com.example.soundshare.ui.binaural.AtmosElementKind
import com.example.soundshare.ui.binaural.AtmosObjectState
import com.example.soundshare.ui.binaural.BinauralTelemetry
import com.example.soundshare.ui.binaural.DolbyDecodeStatus
import com.example.soundshare.ui.binaural.HrirChannelLayout
import com.example.soundshare.ui.binaural.HrirSelfCheckReport
import com.example.soundshare.ui.binaural.MediaTrackInfo
import com.example.soundshare.ui.binaural.ObjectTrackingSource
import com.example.soundshare.ui.binaural.RoomViewMode
import com.example.soundshare.ui.binaural.SpatialPoint
import com.example.soundshare.ui.binaural.Speaker71
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Pure-Kotlin binary protocol decoder for `NativeBinauralEngine.Callback` payloads.
 * All decoders perform strict bounds checking and never throw on empty, truncated, or malformed inputs.
 */
object BinauralTelemetryDecoder {

    const val MIN_SCALAR_COUNT: Int = 39
    const val OBJECT_RECORD_BYTES: Int = 24
    const val RECORD_TYPE_ATMOS: Int = 1
    const val RECORD_TYPE_ACOUSTIC: Int = 2

    /** Atmos record flag bits: bit 0 active, bit 1 bed element, bit 2 static object. */
    const val FLAG_BED: Int = 0x02
    const val FLAG_STATIC_OBJECT: Int = 0x04

    const val SELF_CHECK_PAYLOAD_BYTES: Int = 20

    data class DecodedTelemetry(
        val telemetry: BinauralTelemetry,
        val positionMs: Long,
        val durationMs: Long,
        val isPlaying: Boolean,
        val isPaused: Boolean,
    )

    data class DecodedEngineState(
        val isPlaying: Boolean,
        val isPaused: Boolean,
        val canMuteBed: Boolean,
        val isAtmosStream: Boolean,
        val muteBedActive: Boolean,
        val durationMs: Long,
        val status: String,
    )

    data class DecodedPackLoaded(
        val packId: String,
        val layout: HrirChannelLayout,
        val originalSampleRate: Int,
        val sampleRate: Int,
        val impulseLength: Int,
    )

    data class DecodedTrackInfo(
        val selectedTrackIndex: Int,
        val dolbyStatus: DolbyDecodeStatus,
        val channelCount: Int,
        val sampleRate: Int,
        val isDolbyAtmosJoc: Boolean,
        val canMuteBed: Boolean,
        val codecLabel: String,
        val decoderName: String?,
        val availableTracks: List<MediaTrackInfo>,
    )

    fun decodeTelemetry(
        scalars: FloatArray?,
        packedObjects: ByteArray?,
        viewMode: RoomViewMode = RoomViewMode.MULTI_OBJECT,
    ): DecodedTelemetry {
        val safeScalars = scalars ?: FloatArray(0)

        val channelRmsDb = FloatArray(8) { idx ->
            finiteOr(safeScalars, 5 + idx, -96f)
        }
        val channelGainsLinear = FloatArray(8) { idx ->
            finiteOr(safeScalars, 13 + idx, 1f)
        }

        val trackedX = finiteOr(safeScalars, 21, 0f)
        val trackedY = finiteOr(safeScalars, 22, 0f)
        val trackedActive = finiteOr(safeScalars, 23, 0f) > 0.5f

        val lfePulse = finiteOr(safeScalars, 24, 0f).coerceIn(0f, 1f)
        val activeMask = finiteOr(safeScalars, 25, 0f).toInt()
        val movingMask = finiteOr(safeScalars, 26, 0f).toInt()
        val pingIdx = if (safeScalars.size > 27) {
            val raw = finiteOr(safeScalars, 27, -1f)
            if (raw < 0f) -1 else raw.toInt()
        } else {
            -1
        }
        val effectiveChannels = finiteOr(safeScalars, 28, 8f).toInt().coerceAtLeast(1)
        val outputLatencyMs = finiteOr(safeScalars, 29, 0f).coerceAtLeast(0f)
        val muteBedActive = finiteOr(safeScalars, 30, 0f) > 0.5f
        val trackingSourceCode = finiteOr(safeScalars, 31, ObjectTrackingSource.CHANNEL_ESTIMATE.nativeCode.toFloat()).toInt()
        val atmosTotalObjectCount = finiteOr(safeScalars, 32, 0f).toInt().coerceAtLeast(0)
        val activeBandCount = finiteOr(safeScalars, 33, 0f).toInt().coerceAtLeast(0)
        val positionMs = finiteOr(safeScalars, 34, 0f).toLong().coerceAtLeast(0L)
        val durationMs = finiteOr(safeScalars, 35, 0f).toLong().coerceAtLeast(0L)
        val isPlaying = finiteOr(safeScalars, 36, 0f) > 0.5f
        val isPaused = finiteOr(safeScalars, 37, 0f) > 0.5f
        val underrunCount = finiteOr(safeScalars, 38, 0f).toLong().coerceAtLeast(0L)

        val (atmosObjects, acousticObjects) = decodePackedObjects(packedObjects)

        val roomSnapshot = AcousticRoomSnapshot(
            viewMode = viewMode,
            trackingSource = ObjectTrackingSource.fromNativeCode(trackingSourceCode),
            objects = acousticObjects,
            atmosObjects = atmosObjects,
            atmosTotalObjectCount = if (atmosTotalObjectCount > 0) atmosTotalObjectCount else atmosObjects.size,
            lfePulseLevel = lfePulse,
            activeBandCount = if (activeBandCount > 0) activeBandCount else acousticObjects.count { it.active },
        )

        val telemetry = BinauralTelemetry(
            leftRmsDb = finiteOr(safeScalars, 0, -96f),
            rightRmsDb = finiteOr(safeScalars, 1, -96f),
            leftPeakDb = finiteOr(safeScalars, 2, -96f),
            rightPeakDb = finiteOr(safeScalars, 3, -96f),
            ildDb = finiteOr(safeScalars, 4, 0f),
            channelRmsDb = channelRmsDb,
            channelGainsLinear = channelGainsLinear,
            trackedObject = SpatialPoint(trackedX, trackedY, trackedActive),
            roomSnapshot = roomSnapshot,
            activeSpeakerMask = activeMask,
            movingObjectMask = movingMask,
            pingedSpeaker = if (pingIdx >= 0) Speaker71.fromIndex(pingIdx) else null,
            effectiveChannels = effectiveChannels,
            underrunCount = underrunCount,
            outputLatencyMs = outputLatencyMs,
            muteBedActive = muteBedActive,
        )

        return DecodedTelemetry(
            telemetry = telemetry,
            positionMs = positionMs,
            durationMs = durationMs,
            isPlaying = isPlaying,
            isPaused = isPaused,
        )
    }

    fun decodePackedObjects(
        packedObjects: ByteArray?,
    ): Pair<List<AtmosObjectState>, List<AcousticObjectEstimate>> {
        if (packedObjects == null || packedObjects.size < 2) {
            return emptyList<AtmosObjectState>() to emptyList()
        }

        val atmosList = ArrayList<AtmosObjectState>()
        val acousticList = ArrayList<AcousticObjectEstimate>()

        val buf = ByteBuffer.wrap(packedObjects).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 0
        while (offset + 2 <= packedObjects.size) {
            val recordType = packedObjects[offset].toInt() and 0xFF
            val declaredCount = packedObjects[offset + 1].toInt() and 0xFF
            offset += 2

            val available = (packedObjects.size - offset) / OBJECT_RECORD_BYTES
            val count = minOf(declaredCount, available)
            if (count <= 0) {
                break
            }

            when (recordType) {
                RECORD_TYPE_ATMOS -> {
                    for (i in 0 until count) {
                        val base = offset + i * OBJECT_RECORD_BYTES
                        val objectId = buf.getInt(base)
                        val flags = buf.getInt(base + 4)
                        val x = sanitizeFloat(buf.getFloat(base + 8), 0.5f)
                        val y = sanitizeFloat(buf.getFloat(base + 12), 0.5f)
                        val z = sanitizeFloat(buf.getFloat(base + 16), 0f)
                        val gainDb = sanitizeFloat(buf.getFloat(base + 20), 0f)
                        atmosList.add(
                            AtmosObjectState(
                                objectId = objectId,
                                x = x,
                                y = y,
                                z = z,
                                size = 0f,
                                gainDb = gainDb,
                                kind = when {
                                    (flags and FLAG_BED) != 0 -> AtmosElementKind.BED
                                    (flags and FLAG_STATIC_OBJECT) != 0 -> AtmosElementKind.STATIC_OBJECT
                                    else -> AtmosElementKind.DYNAMIC_OBJECT
                                },
                                active = (flags and 0x01) != 0,
                            ),
                        )
                    }
                }
                RECORD_TYPE_ACOUSTIC -> {
                    for (i in 0 until count) {
                        val base = offset + i * OBJECT_RECORD_BYTES
                        val bandCode = buf.getInt(base)
                        val flags = buf.getInt(base + 4)
                        val x = sanitizeFloat(buf.getFloat(base + 8), 0f)
                        val y = sanitizeFloat(buf.getFloat(base + 12), 0f)
                        val energyDb = sanitizeFloat(buf.getFloat(base + 16), -96f)
                        val confidence = sanitizeFloat(buf.getFloat(base + 20), 0f)
                        acousticList.add(
                            AcousticObjectEstimate(
                                band = AcousticBand.fromNativeCode(bandCode),
                                x = x,
                                y = y,
                                energyDb = energyDb,
                                confidence = confidence,
                                active = (flags and 0x01) != 0,
                            ),
                        )
                    }
                }
                else -> {
                    // Unknown record type; skip remaining bytes safely.
                    break
                }
            }

            offset += count * OBJECT_RECORD_BYTES
            if (count < declaredCount) {
                break
            }
        }

        return atmosList to acousticList
    }

    fun decodeStateEvent(a: Long, b: Long, text: String?): DecodedEngineState {
        return DecodedEngineState(
            isPlaying = (a and 0x01L) != 0L,
            isPaused = (a and 0x02L) != 0L,
            canMuteBed = (a and 0x04L) != 0L,
            isAtmosStream = (a and 0x08L) != 0L,
            muteBedActive = (a and 0x10L) != 0L,
            durationMs = b.coerceAtLeast(0L),
            status = text.orEmpty(),
        )
    }

    fun decodePackLoadedEvent(a: Long, b: Long, text: String?): DecodedPackLoaded {
        val layoutCode = (a and 0xFFL).toInt()
        val origRate = ((a ushr 8) and 0xFFFFL).toInt()
        val impulseLen = ((a ushr 24) and 0xFFFFL).toInt()
        return DecodedPackLoaded(
            packId = text.orEmpty(),
            layout = HrirChannelLayout.fromNativeCode(layoutCode),
            originalSampleRate = origRate,
            sampleRate = b.toInt().coerceAtLeast(0),
            impulseLength = impulseLen,
        )
    }

    fun decodeSelfCheck(
        a: Long,
        b: Long,
        text: String?,
        payload: ByteArray?,
    ): HrirSelfCheckReport {
        var flLr = 0f
        var frRl = 0f
        var crossfeed = 0f
        var frontRear = 0f
        var fcBal = 0f

        if (payload != null && payload.size >= 4) {
            val buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
            if (payload.size >= 4) flLr = sanitizeFloat(buf.getFloat(0), 0f)
            if (payload.size >= 8) frRl = sanitizeFloat(buf.getFloat(4), 0f)
            if (payload.size >= 12) crossfeed = sanitizeFloat(buf.getFloat(8), 0f)
            if (payload.size >= 16) frontRear = sanitizeFloat(buf.getFloat(12), 0f)
            if (payload.size >= SELF_CHECK_PAYLOAD_BYTES) fcBal = sanitizeFloat(buf.getFloat(16), 0f)
        }

        return HrirSelfCheckReport(
            passed = a != 0L,
            checkedAtMs = b,
            flLeftRightDb = flLr,
            frRightLeftDb = frRl,
            flRightCrossfeedRms = crossfeed,
            frontRearDifferenceDb = frontRear,
            fcCenterBalanceDb = fcBal,
            message = text.orEmpty(),
        )
    }

    fun decodeTrackInfo(
        a: Long,
        b: Long,
        text: String?,
        payload: ByteArray?,
    ): DecodedTrackInfo {
        val dolbyCode = (b and 0xFFL).toInt()
        val dolbyStatus = DolbyDecodeStatus.entries.getOrNull(dolbyCode) ?: DolbyDecodeStatus.NOT_DOLBY
        val channelCount = ((b ushr 8) and 0xFFL).toInt()
        val sampleRate = ((b ushr 16) and 0xFFFFFFL).toInt()
        val isAtmos = ((b ushr 40) and 1L) != 0L
        val canMuteBed = ((b ushr 41) and 1L) != 0L

        val lines = text.orEmpty().split('\n', limit = 2)
        val codecLabel = lines.getOrNull(0)?.trim().orEmpty()
        val decoderName = lines.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

        val tracks = decodeTrackTsv(payload)

        return DecodedTrackInfo(
            selectedTrackIndex = a.toInt(),
            dolbyStatus = dolbyStatus,
            channelCount = channelCount,
            sampleRate = sampleRate,
            isDolbyAtmosJoc = isAtmos,
            canMuteBed = canMuteBed,
            codecLabel = codecLabel,
            decoderName = decoderName,
            availableTracks = tracks,
        )
    }

    private fun decodeTrackTsv(payload: ByteArray?): List<MediaTrackInfo> {
        if (payload == null || payload.isEmpty()) return emptyList()
        val raw = String(payload, StandardCharsets.UTF_8)
        if (raw.isBlank()) return emptyList()

        val result = ArrayList<MediaTrackInfo>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val cols = trimmed.split('\t')
            val idx = cols.getOrNull(0)?.trim()?.toIntOrNull() ?: continue
            val mime = cols.getOrNull(1)?.trim().orEmpty()
            val codec = cols.getOrNull(2)?.trim().orEmpty()
            val ch = cols.getOrNull(3)?.trim()?.toIntOrNull() ?: 0
            val sr = cols.getOrNull(4)?.trim()?.toIntOrNull() ?: 0
            val isDefault = parseBoolToken(cols.getOrNull(5))
            val isAtmos = parseBoolToken(cols.getOrNull(6))
            result.add(
                MediaTrackInfo(
                    index = idx,
                    mimeType = mime,
                    codecLabel = codec,
                    channelCount = ch,
                    sampleRate = sr,
                    isDefault = isDefault,
                    isDolbyAtmosJoc = isAtmos,
                ),
            )
        }
        return result
    }

    private fun parseBoolToken(token: String?): Boolean {
        val norm = token?.trim() ?: return false
        return norm == "1" || norm.equals("true", ignoreCase = true)
    }

    private fun finiteOr(arr: FloatArray, index: Int, default: Float): Float {
        if (index < 0 || index >= arr.size) return default
        val v = arr[index]
        return if (v.isFinite()) v else default
    }

    private fun sanitizeFloat(value: Float, default: Float): Float =
        if (value.isFinite()) value else default
}
