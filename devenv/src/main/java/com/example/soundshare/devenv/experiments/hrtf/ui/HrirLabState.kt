package com.example.soundshare.devenv.experiments.hrtf.ui

import androidx.compose.runtime.Immutable
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrirPresetInfo
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckReport
import com.example.soundshare.devenv.experiments.hrtf.LoadedSongInfo
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.PlaybackPosition
import com.example.soundshare.devenv.experiments.hrtf.RoomViewMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import com.example.soundshare.ui.state.InlineBannerModel

enum class SpeakerTapAction {
    PING,
    SOLO_MUTE,
}

@Immutable
data class HrirLabState(
    val presets: List<HrirPresetInfo> = emptyList(),
    val selectedPresetId: String? = null,
    val activePack: HrirPack? = null,
    val isLoadingPreset: Boolean = false,
    val isImportingWav: Boolean = false,
    val isPlaying: Boolean = false,
    val params: BinauralParams = BinauralParams(),
    val lastWetMode: SpatialMode = SpatialMode.NATIVE_71_BINAURAL,
    val sourcePattern: TestSourcePattern = TestSourcePattern.WALK_71,
    val objectTrajectory: ObjectTrajectory = ObjectTrajectory.ORBIT_360,
    val objectSpeed: Float = 1.0f,
    val objectToneIndex: Int = 0,
    val manualObjectPoint: SpatialPoint = SpatialPoint(0f, 0.85f, active = true),
    val roomViewMode: RoomViewMode = RoomViewMode.MULTI_OBJECT,
    val mixerExpanded: Boolean = true,
    val loadedAudioName: String? = null,
    val loadedAudioUri: String? = null,
    val loadedSong: LoadedSongInfo? = null,
    val playbackPosition: PlaybackPosition = PlaybackPosition(),
    val isLoadingSong: Boolean = false,
    val headphoneConnected: Boolean = true,
    val telemetry: BinauralTelemetry = BinauralTelemetry(),
    val selfCheckReport: HrirSelfCheckReport? = null,
    val banner: InlineBannerModel? = null,
    val pingedSpeaker: Speaker71? = null,
    val speakerTapAction: SpeakerTapAction = SpeakerTapAction.PING,
) {
    val isDryBypass: Boolean
        get() = params.mode == SpatialMode.BYPASS

    val hasSoloOrMute: Boolean
        get() = params.soloSpeaker != null || params.mutedSpeakers.isNotEmpty()

    val effectiveActiveSpeakerMask: Int
        get() = telemetry.activeSpeakerMask or (pingedSpeaker?.maskBit ?: 0)

    val is51SurroundActive: Boolean
        get() = loadedSong != null &&
            loadedSong.decodedChannelCount in 5..6 &&
            !loadedSong.wasDownmixedByDevice

    val isMovingObjectPatternActive: Boolean
        get() = loadedSong == null &&
            loadedAudioName == null &&
            sourcePattern == TestSourcePattern.MOVING_OBJECT

    val isInteractiveDragEnabled: Boolean
        get() = roomViewMode == RoomViewMode.MANUAL_DRAG ||
            (isMovingObjectPatternActive && objectTrajectory == ObjectTrajectory.MANUAL_DRAG)
}
