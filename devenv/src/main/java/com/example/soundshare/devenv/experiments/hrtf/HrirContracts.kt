package com.example.soundshare.devenv.experiments.hrtf

/**
 * Standard 7.1 surround channel layout and azimuth angles (degrees; 0 = front, +right, -left).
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

enum class SpatialMode {
    BYPASS,
    VIRTUAL_STEREO,
    UPMIX_71_BINAURAL,
    NATIVE_71_BINAURAL,
}

enum class HrirChannelLayout {
    HESUVI_14CH,
    HESUVI_7CH_SYMMETRIC,
    STEREO_2CH,
}

enum class TestSourcePattern {
    WALK_71,
    ORBIT_360,
    STEREO_CHORD,
    PING_ONLY,
    MOVING_OBJECT,
}

enum class ObjectTrajectory {
    MANUAL_DRAG,
    ORBIT_360,
    FIGURE_8,
    FRONT_TO_BACK,
    DIAGONAL_SWEEP,
}

data class SpatialPoint(
    val x: Float = 0f,
    val y: Float = 0f,
    val active: Boolean = false,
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

enum class DolbyDecodeStatus {
    NOT_DOLBY,
    DOLBY_MULTICHANNEL_NATIVE,
    DOLBY_DOWNMIXED_TO_STEREO,
    DOLBY_CODEC_UNAVAILABLE,
}

enum class AcousticBand(
    val label: String,
    val minHz: Int,
    val maxHz: Int,
) {
    LOW_MID("Bass", 80, 300),
    VOCAL_MID("Vocals", 300, 2400),
    PRESENCE("Instruments", 2400, 6500),
    AIR_FX("Air / FX", 6500, 16000),
    TRANSIENT("Transient", 300, 16000),
}

enum class RoomViewMode {
    MULTI_OBJECT,
    SURROUND_FOCUS,
    SINGLE_CENTROID,
    MANUAL_DRAG,
}

enum class ObjectTrackingSource {
    REAL_ATMOS_OAMD,
    MANUAL_SYNTHETIC,
    CHANNEL_ESTIMATE,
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
    val isBed: Boolean = false,
    val active: Boolean = true,
)

data class AtmosOamdFrame(
    val presentationTimeUs: Long,
    val rampDurationSamples: Int,
    val objectCount: Int,
    val bedChannelMask: Int,
    val objects: List<AtmosObjectState>,
)

data class AcousticObjectEstimate(
    val band: AcousticBand,
    val x: Float,
    val y: Float,
    val azimuthDeg: Float,
    val energyDb: Float,
    val spread: Float,
    val velocity: Float,
    val active: Boolean,
)

data class AcousticRoomSnapshot(
    val objects: List<AcousticObjectEstimate> = emptyList(),
    val lfeEnergyDb: Float = -96f,
    val diffuseBedRatio: Float = 0f,
    val trackingSource: ObjectTrackingSource = ObjectTrackingSource.CHANNEL_ESTIMATE,
    val atmosObjects: List<AtmosObjectState> = emptyList(),
    val atmosBedCount: Int = 0,
    val atmosDynamicObjectCount: Int = 0,
)

enum class Surround51Mapping {
    /** Constant-power -3 dB (0.70710677f) split of 5.1 Ls -> SL + BL and Rs -> SR + BR. */
    DUAL_SPREAD,
    /** Maps 5.1 Ls/Rs -> SL/SR. */
    SIDE_ONLY,
    /** Maps 5.1 Ls/Rs -> BL/BR. */
    BACK_ONLY,
}

data class MediaTrackInfo(
    val trackIndex: Int,
    val mimeType: String,
    val codecLabel: String,
    val inputChannelCount: Int,
    val inputSampleRate: Int,
    val language: String?,
)

data class LoadedSongInfo(
    val uriString: String,
    val displayName: String,
    val title: String?,
    val artist: String?,
    val containerExt: String,
    val durationMs: Long,
    val availableTracks: List<MediaTrackInfo>,
    val selectedTrackIndex: Int,
    val decodedChannelCount: Int,
    val decodedSampleRate: Int,
    val wasDownmixedByDevice: Boolean,
    val decoderName: String? = null,
    val isDolbyAtmosJoc: Boolean = false,
    val dolbyStatus: DolbyDecodeStatus = DolbyDecodeStatus.NOT_DOLBY,
)

data class PlaybackPosition(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isPaused: Boolean = false,
    val isLooping: Boolean = true,
)

data class HrirPack(
    val id: String,
    val name: String,
    val sampleRate: Int,
    val originalSampleRate: Int,
    val layout: HrirChannelLayout,
    val impulseLength: Int,
    val isBundled: Boolean,
    val leftEarFilters: Map<Speaker71, FloatArray>,
    val rightEarFilters: Map<Speaker71, FloatArray>,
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

data class BinauralParams(
    val mode: SpatialMode = SpatialMode.NATIVE_71_BINAURAL,
    val headroomDb: Float = -6f,
    val lfeGainDb: Float = -6f,
    val mutedSpeakers: Set<Speaker71> = emptySet(),
    val soloSpeaker: Speaker71? = null,
    val surround51Mapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD,
    val channelGainsDb: Map<Speaker71, Float> = emptyMap(),
    val surroundFocus: Boolean = false,
)

data class BinauralTelemetry(
    val blockComputeMicros: Long = 0L,
    val blockBudgetMicros: Long = 5333L,
    val peakDbFs: Float = -120f,
    val leftRmsDb: Float = -120f,
    val rightRmsDb: Float = -120f,
    val ildDb: Float = 0f,
    val limiterActive: Boolean = false,
    val activeSpeakerMask: Int = 0,
    val channelRmsDb: FloatArray = FloatArray(8) { -96f },
    val trackedObject: SpatialPoint = SpatialPoint(0f, 0f, active = false),
    val roomSnapshot: AcousticRoomSnapshot = AcousticRoomSnapshot(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BinauralTelemetry) return false
        return blockComputeMicros == other.blockComputeMicros &&
            blockBudgetMicros == other.blockBudgetMicros &&
            peakDbFs == other.peakDbFs &&
            leftRmsDb == other.leftRmsDb &&
            rightRmsDb == other.rightRmsDb &&
            ildDb == other.ildDb &&
            limiterActive == other.limiterActive &&
            activeSpeakerMask == other.activeSpeakerMask &&
            channelRmsDb.contentEquals(other.channelRmsDb) &&
            trackedObject == other.trackedObject &&
            roomSnapshot == other.roomSnapshot
    }

    override fun hashCode(): Int {
        var result = blockComputeMicros.hashCode()
        result = 31 * result + blockBudgetMicros.hashCode()
        result = 31 * result + peakDbFs.hashCode()
        result = 31 * result + leftRmsDb.hashCode()
        result = 31 * result + rightRmsDb.hashCode()
        result = 31 * result + ildDb.hashCode()
        result = 31 * result + limiterActive.hashCode()
        result = 31 * result + activeSpeakerMask
        result = 31 * result + channelRmsDb.contentHashCode()
        result = 31 * result + trackedObject.hashCode()
        result = 31 * result + roomSnapshot.hashCode()
        return result
    }
}

data class HrirSelfCheckReport(
    val passed: Boolean,
    val flLeftIldDb: Float,
    val frRightIldDb: Float,
    val centerDiffDb: Float,
    val crossfeedPresent: Boolean,
    val frontRearDistinct: Boolean,
    val summary: String,
)

/**
 * Real-time 7.1-to-binaural DSP processor contract.
 * Implementations must avoid heap allocations inside [processBlock].
 */
interface BinauralProcessor {
    val sampleRate: Int
    val blockSize: Int

    fun setPack(pack: HrirPack)

    fun setParams(params: BinauralParams)

    /**
     * Processes one block of planar audio from [inputs] (8 channels indexed by [Speaker71.channelIndex])
     * into [outLeft] and [outRight].
     */
    fun processBlock(
        inputs: Array<FloatArray>,
        inputChannels: Int,
        outLeft: FloatArray,
        outRight: FloatArray,
        frameCount: Int = blockSize,
        activeSpeakerMask: Int = 0,
    ): BinauralTelemetry

    fun reset()

    /** Clears FDL / overlap-add tails cleanly on song seek or track switch without reallocation. */
    fun resetState() = reset()

    /** Captures a multi-band room object snapshot at telemetry emission rate (~15 Hz). */
    fun captureRoomSnapshot(): AcousticRoomSnapshot = AcousticRoomSnapshot()
}

fun interface HrirSelfCheckRunner {
    fun run(pack: HrirPack): HrirSelfCheckReport
}

/**
 * Repository managing bundled and user-imported HRIR WAV presets.
 */
interface HrirRepository {
    fun defaultPresetId(): String

    suspend fun listPresets(): List<HrirPresetInfo>

    suspend fun loadPack(id: String): Result<HrirPack>

    suspend fun importWav(uriString: String, displayName: String? = null): Result<HrirPack>

    suspend fun deletePreset(id: String): Boolean
}

/**
 * Streaming multichannel audio source (synthetic test patterns or decoded local files).
 * Outputs 8 planar channels indexed by [Speaker71.channelIndex].
 */
interface MultichannelAudioSource {
    val sampleRate: Int
    val channelCount: Int
    val displayName: String
    val activeSpeakerMask: Int

    val durationMs: Long
        get() = 0L

    val positionMs: Long
        get() = 0L

    /**
     * Fills [outputs] (`outputs[0..7]`, each length >= [frameCount]) and returns the
     * bitmask of active [Speaker71] channels for this block.
     */
    fun readBlock(outputs: Array<FloatArray>, frameCount: Int): Int

    /** Triggers an immediate verification burst strictly on [speaker]. */
    fun triggerSpeakerPing(speaker: Speaker71)

    fun seekToMs(positionMs: Long) {}

    fun setLooping(loop: Boolean) {}

    fun getActiveChannelMask(): Int = activeSpeakerMask

    fun setSurround51Mapping(mapping: Surround51Mapping) {}

    val hasAtmosOamdData: Boolean
        get() = false

    fun sampleAtmosOamdAtUs(presentationTimeUs: Long): AtmosOamdFrame? = null

    fun reset()

    fun close() {}
}

data class BackendAudioStream(
    val source: MultichannelAudioSource,
    val songInfo: LoadedSongInfo,
)

/**
 * Pluggable multichannel/object-audio decoder backend seam (e.g. Android `MediaCodec` today
 * or a Rust `openjoc_dec.rs` JNI backend on `main`).
 */
interface MultichannelDecoderBackend {
    val backendName: String

    fun supportsMime(mimeType: String): Boolean

    fun probeMime(mimeType: String): DolbyDecodeStatus

    fun open(
        uriString: String,
        displayName: String,
        requestedTrackIndex: Int? = null,
        initialMapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD,
    ): Result<BackendAudioStream>
}
