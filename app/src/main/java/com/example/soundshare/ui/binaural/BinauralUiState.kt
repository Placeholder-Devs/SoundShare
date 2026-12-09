package com.example.soundshare.ui.binaural

import android.graphics.Bitmap
import com.example.soundshare.ui.state.PartyLyricsUi

/**
 * Standard 7.1 surround channel layout matching `soundshare-core::dsp::binaural::Speaker71`
 * and OpenJOC `"7.1"` (`["FL","FR","FC","LFE","Lb","Rb","Ls","Rs"]`).
 */
enum class Speaker71(
    val channelIndex: Int,
    val azimuthDeg: Float,
    val label: String,
) {
    FL(0, -30f, "FL"),
    FR(1, 30f, "FR"),
    FC(2, 0f, "FC"),
    LFE(3, 0f, "LFE"),
    BL(4, -135f, "BL"),
    BR(5, 135f, "BR"),
    SL(6, -90f, "SL"),
    SR(7, 90f, "SR"),
    ;

    val maskBit: Int get() = 1 shl channelIndex

    companion object {
        val DIRECTIONAL: List<Speaker71> = listOf(FL, FR, FC, BL, BR, SL, SR)
        val HORIZONTAL_CLOCKWISE: List<Speaker71> = listOf(FC, FR, SR, BR, BL, SL, FL)

        fun fromIndex(index: Int): Speaker71? = entries.firstOrNull { it.channelIndex == index }
    }
}

enum class SpatialMode(val nativeCode: Int) {
    BYPASS(0),
    VIRTUAL_STEREO(1),
    UPMIX_71_BINAURAL(2),
    NATIVE_71_BINAURAL(3),
    ;

    companion object {
        fun fromNativeCode(code: Int): SpatialMode =
            entries.firstOrNull { it.nativeCode == code } ?: NATIVE_71_BINAURAL
    }
}

enum class Surround51Mapping(val nativeCode: Int) {
    DUAL_SPREAD(0),
    SIDE_ONLY(1),
    BACK_ONLY(2),
}

enum class HrirChannelLayout(val nativeCode: Int) {
    HESUVI_14CH(0),
    HESUVI_7CH_SYMMETRIC(1),
    STEREO_2CH(2),
    ;

    companion object {
        fun fromNativeCode(code: Int): HrirChannelLayout =
            entries.firstOrNull { it.nativeCode == code } ?: HESUVI_14CH
    }
}

enum class TestSourcePattern(val nativeCode: Int) {
    WALK_71(0),
    ORBIT_360(1),
    STEREO_CHORD(2),
    PING_ONLY(3),
    MOVING_OBJECT(4),
}

enum class ObjectTrajectory(val nativeCode: Int) {
    MANUAL_DRAG(0),
    ORBIT_360(1),
    FIGURE_8(2),
    FRONT_TO_BACK(3),
    DIAGONAL_SWEEP(4),
}

enum class DolbyDecodeStatus {
    NOT_DOLBY,
    DOLBY_OPENJOC_71,
    DOLBY_MULTICHANNEL_NATIVE,
    DOLBY_DOWNMIXED_TO_STEREO,
    DOLBY_CODEC_UNAVAILABLE,
}

enum class AtmosDecoderPreference(val nativeCode: Int) {
    PHONE_DOLBY(0),
    OPEN_JOC(1),
    ;

    companion object {
        fun fromNativeCode(code: Int): AtmosDecoderPreference =
            entries.firstOrNull { it.nativeCode == code } ?: PHONE_DOLBY
    }
}

enum class AcousticBand(
    val nativeCode: Int,
    val label: String,
    val minHz: Int,
    val maxHz: Int,
) {
    LOW_MID(0, "Bass", 80, 300),
    VOCAL_MID(1, "Vocals", 300, 2400),
    PRESENCE(2, "Instruments", 2400, 6500),
    AIR_FX(3, "Air / FX", 6500, 16000),
    TRANSIENT(4, "Transient", 300, 16000),
    ;

    companion object {
        fun fromNativeCode(code: Int): AcousticBand =
            entries.firstOrNull { it.nativeCode == code } ?: VOCAL_MID
    }
}

enum class RoomViewMode {
    MULTI_OBJECT,
    SURROUND_FOCUS,
    SINGLE_CENTROID,
    MANUAL_DRAG,
}

enum class ObjectTrackingSource(val nativeCode: Int) {
    REAL_ATMOS_OAMD(0),
    MANUAL_SYNTHETIC(1),
    CHANNEL_ESTIMATE(2),
    ;

    companion object {
        fun fromNativeCode(code: Int): ObjectTrackingSource =
            entries.firstOrNull { it.nativeCode == code } ?: CHANNEL_ESTIMATE
    }
}

enum class MixerQuickPreset {
    FLAT,
    SURROUNDS_PLUS_6,
    FRONTS,
    REARS,
}

data class SpatialPoint(
    val x: Float = 0f,
    val y: Float = 0f,
    val active: Boolean = false,
)

/**
 * Dolby category of one delivered Dolby Atmos element (Dolby Atmos Renderer guide, "Spatial
 * coding"). Consumer streams (DD+JOC) carry 12-16 elements: every bed channel except the LFE is
 * converted to an object with a fixed position at a canonical speaker coordinate, and those are
 * combined with the moving objects.
 */
enum class AtmosElementKind {
    /** Bed channel (channel-based content) converted to a static element at a speaker position. */
    BED,

    /** Object holding one position for the whole track, away from the bed speaker positions. */
    STATIC_OBJECT,

    /** Object with panning automation (moves through the room). */
    DYNAMIC_OBJECT,
}

/**
 * Canonical Dolby Atmos OAMD 3D object state (ETSI TS 103 420):
 * - [x]: `0f` (Left wall) .. `1f` (Right wall), center `0.5f`
 * - [y]: `0f` (Front screen wall) .. `1f` (Back wall), listener center `0.5f`
 * - [z]: `-1f` (Below) .. `0f` (Ear level) .. `+1f` (Ceiling)
 */
data class AtmosObjectState(
    val objectId: Int,
    val x: Float,
    val y: Float,
    val z: Float,
    val size: Float = 0f,
    val gainDb: Float = 0f,
    val kind: AtmosElementKind = AtmosElementKind.DYNAMIC_OBJECT,
    val active: Boolean = true,
) {
    val isBed: Boolean get() = kind == AtmosElementKind.BED

    /**
     * A moving object parked at the room origin. DD+JOC parks unused moving elements at
     * `(0, 0, 0)`; drawn hollow, like the Dolby Renderer's transparent "no signal" objects.
     */
    val isIdle: Boolean
        get() = kind == AtmosElementKind.DYNAMIC_OBJECT &&
            x < IDLE_ORIGIN_EPSILON && y < IDLE_ORIGIN_EPSILON && z < IDLE_ORIGIN_EPSILON

    private companion object {
        const val IDLE_ORIGIN_EPSILON = 0.005f
    }
}

data class AcousticObjectEstimate(
    val band: AcousticBand,
    val x: Float,
    val y: Float,
    val energyDb: Float = -96f,
    val confidence: Float = 0f,
    val active: Boolean = false,
)

data class AcousticRoomSnapshot(
    val viewMode: RoomViewMode = RoomViewMode.MULTI_OBJECT,
    val trackingSource: ObjectTrackingSource = ObjectTrackingSource.CHANNEL_ESTIMATE,
    val objects: List<AcousticObjectEstimate> = emptyList(),
    val atmosObjects: List<AtmosObjectState> = emptyList(),
    val atmosTotalObjectCount: Int = 0,
    val lfePulseLevel: Float = 0f,
    val activeBandCount: Int = 0,
)

data class ChannelMixerState(
    val gainsDb: Map<Speaker71, Float> = Speaker71.entries.associateWith { 0f },
    val muted: Set<Speaker71> = emptySet(),
    val solo: Speaker71? = null,
) {
    fun gainDbFor(speaker: Speaker71): Float =
        (gainsDb[speaker] ?: 0f).coerceIn(MIN_GAIN_DB, MAX_GAIN_DB)

    companion object {
        const val MIN_GAIN_DB = -24f
        const val MAX_GAIN_DB = 12f
    }
}

data class BinauralParams(
    val mode: SpatialMode = SpatialMode.NATIVE_71_BINAURAL,
    val bypass: Boolean = false,
    val muteBedChannels: Boolean = false,
    val surround51Mapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD,
    val headroomDb: Float = -3f,
    val lfeGainDb: Float = 0f,
    /** Low-shelf (100 Hz) bass boost on the binaural output, `0..12` dB. */
    val bassBoostDb: Float = 0f,
    val mixer: ChannelMixerState = ChannelMixerState(),
)

data class HrirPresetInfo(
    val id: String,
    val name: String,
    val sampleRate: Int,
    val originalSampleRate: Int,
    val layout: HrirChannelLayout,
    val impulseLength: Int,
    val isBundled: Boolean,
)

data class HrirSelfCheckReport(
    val passed: Boolean,
    val checkedAtMs: Long,
    val flLeftRightDb: Float,
    val frRightLeftDb: Float,
    val flRightCrossfeedRms: Float,
    val frontRearDifferenceDb: Float,
    val fcCenterBalanceDb: Float,
    val message: String,
)

data class MediaTrackInfo(
    val index: Int,
    val mimeType: String,
    val codecLabel: String,
    val channelCount: Int,
    val sampleRate: Int,
    val isDefault: Boolean = false,
    val isDolbyAtmosJoc: Boolean = false,
)

data class LoadedSongInfo(
    val uriString: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val displayName: String,
    val containerExt: String,
    val codecLabel: String,
    val sampleRate: Int,
    val channelCount: Int,
    val durationMs: Long,
    val trackIndex: Int,
    val availableTracks: List<MediaTrackInfo> = emptyList(),
    val dolbyStatus: DolbyDecodeStatus = DolbyDecodeStatus.NOT_DOLBY,
    val isDolbyAtmosJoc: Boolean = false,
    val canMuteBed: Boolean = false,
    val decoderName: String? = null,
)

enum class RoomCameraPreset(
    val label: String,
    val yawDeg: Float,
    val pitchDeg: Float,
    val distanceScale: Float,
) {
    THEATER_REAR("Theater", yawDeg = -18f, pitchDeg = -34f, distanceScale = 1.48f),
    TOP_DOWN("Top", yawDeg = 0f, pitchDeg = -80f, distanceScale = 1.38f),
    SIDE_STAGE("Side", yawDeg = -72f, pitchDeg = -22f, distanceScale = 1.56f),
    FRONT_HERO("Hero", yawDeg = 22f, pitchDeg = -28f, distanceScale = 1.42f),
}

data class RoomDimensions(
    val widthM: Float = 4.0f,
    val depthM: Float = 5.0f,
    val heightM: Float = 2.6f,
)

data class Room3DHudOptions(
    val showSpeakerOverlays: Boolean = false,
    val showTrails: Boolean = true,
    val showHeightStems: Boolean = false,
    val dragObjectMode: Boolean = false,
)

data class BinauralTelemetry(
    val leftRmsDb: Float = -96f,
    val rightRmsDb: Float = -96f,
    val leftPeakDb: Float = -96f,
    val rightPeakDb: Float = -96f,
    val ildDb: Float = 0f,
    val channelRmsDb: FloatArray = FloatArray(8) { -96f },
    val channelGainsLinear: FloatArray = FloatArray(8) { 1f },
    val trackedObject: SpatialPoint = SpatialPoint(),
    val roomSnapshot: AcousticRoomSnapshot = AcousticRoomSnapshot(),
    val activeSpeakerMask: Int = 0,
    val movingObjectMask: Int = 0,
    val pingedSpeaker: Speaker71? = null,
    val effectiveChannels: Int = 8,
    val underrunCount: Long = 0L,
    val outputLatencyMs: Float = 0f,
    val muteBedActive: Boolean = false,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BinauralTelemetry) return false
        return leftRmsDb == other.leftRmsDb &&
            rightRmsDb == other.rightRmsDb &&
            leftPeakDb == other.leftPeakDb &&
            rightPeakDb == other.rightPeakDb &&
            ildDb == other.ildDb &&
            channelRmsDb.contentEquals(other.channelRmsDb) &&
            channelGainsLinear.contentEquals(other.channelGainsLinear) &&
            trackedObject == other.trackedObject &&
            roomSnapshot == other.roomSnapshot &&
            activeSpeakerMask == other.activeSpeakerMask &&
            movingObjectMask == other.movingObjectMask &&
            pingedSpeaker == other.pingedSpeaker &&
            effectiveChannels == other.effectiveChannels &&
            underrunCount == other.underrunCount &&
            outputLatencyMs == other.outputLatencyMs &&
            muteBedActive == other.muteBedActive
    }

    override fun hashCode(): Int {
        var result = leftRmsDb.hashCode()
        result = 31 * result + rightRmsDb.hashCode()
        result = 31 * result + leftPeakDb.hashCode()
        result = 31 * result + rightPeakDb.hashCode()
        result = 31 * result + ildDb.hashCode()
        result = 31 * result + channelRmsDb.contentHashCode()
        result = 31 * result + channelGainsLinear.contentHashCode()
        result = 31 * result + trackedObject.hashCode()
        result = 31 * result + roomSnapshot.hashCode()
        result = 31 * result + activeSpeakerMask
        result = 31 * result + movingObjectMask
        result = 31 * result + (pingedSpeaker?.hashCode() ?: 0)
        result = 31 * result + effectiveChannels
        result = 31 * result + underrunCount.hashCode()
        result = 31 * result + outputLatencyMs.hashCode()
        result = 31 * result + muteBedActive.hashCode()
        return result
    }
}

/**
 * Metadata, artwork, and synced lyrics exposed to SoundShare's global `FloatingGlassMediaBar`
 * and expandable `SharedMusicPlayerScreen`.
 */
data class BinauralSharedMediaState(
    val trackId: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val subtitle: String = "",
    val albumArt: Bitmap? = null,
    val isAlbumArtError: Boolean = false,
    val lyrics: PartyLyricsUi = PartyLyricsUi(),
)

/**
 * Frozen UI state contract for SoundShare Spatial 7.1 / Atmos (`BinauralScreen`,
 * `BinauralSettingsSheet`, `Room3DFullscreenOverlay`, and `MainActivityComposeHost`).
 */
data class BinauralUiState(
    val isNativeEngineAvailable: Boolean = false,
    val headphoneConnected: Boolean = true,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val isLooping: Boolean = true,
    val isLoadingSong: Boolean = false,
    val isLoadingPack: Boolean = false,
    val activePattern: TestSourcePattern = TestSourcePattern.WALK_71,
    val loadedSong: LoadedSongInfo? = null,
    val isFileSourceActive: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val presets: List<HrirPresetInfo> = emptyList(),
    val selectedPresetId: String? = null,
    val activePresetName: String = "",
    val params: BinauralParams = BinauralParams(),
    val canMuteBed: Boolean = false,
    val muteBedChannels: Boolean = false,
    val isAtmosStream: Boolean = false,
    val selfCheckReport: HrirSelfCheckReport? = null,
    val telemetry: BinauralTelemetry = BinauralTelemetry(),
    val sharedMedia: BinauralSharedMediaState = BinauralSharedMediaState(),
    val movingObjectTrajectory: ObjectTrajectory = ObjectTrajectory.ORBIT_360,
    val movingObjectSpeed: Float = 0.5f,
    val movingObjectToneIndex: Int = 0,
    val manualObjectPoint: SpatialPoint = SpatialPoint(0f, -0.7f, active = true),
    val roomViewMode: RoomViewMode = RoomViewMode.MULTI_OBJECT,
    val is3DRoomOpen: Boolean = false,
    val isSettingsOpen: Boolean = false,
    val room3DCameraPreset: RoomCameraPreset = RoomCameraPreset.THEATER_REAR,
    val room3DCameraResetToken: Int = 0,
    val room3DHudOptions: Room3DHudOptions = Room3DHudOptions(),
    val roomDimensions: RoomDimensions = RoomDimensions(),
    val isTapToSoloMuteMode: Boolean = false,
    val errorMessage: String? = null,
    val atmosDecoderPreference: AtmosDecoderPreference = AtmosDecoderPreference.PHONE_DOLBY,
) {
    val activeDecoderLabel: String?
        get() = loadedSong?.decoderName?.takeIf { it.isNotBlank() }
}
