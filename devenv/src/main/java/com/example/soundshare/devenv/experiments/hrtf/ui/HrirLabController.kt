package com.example.soundshare.devenv.experiments.hrtf.ui

import android.content.Context
import com.example.soundshare.devenv.experiments.hrtf.BinauralParams
import com.example.soundshare.devenv.experiments.hrtf.BinauralProcessor
import com.example.soundshare.devenv.experiments.hrtf.BinauralTelemetry
import com.example.soundshare.devenv.experiments.hrtf.ChannelMixerState
import com.example.soundshare.devenv.experiments.hrtf.HrirChannelLayout
import com.example.soundshare.devenv.experiments.hrtf.HrirPack
import com.example.soundshare.devenv.experiments.hrtf.HrirPresetInfo
import com.example.soundshare.devenv.experiments.hrtf.HrirRepository
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckReport
import com.example.soundshare.devenv.experiments.hrtf.HrirSelfCheckRunner
import com.example.soundshare.devenv.experiments.hrtf.LoadedSongInfo
import com.example.soundshare.devenv.experiments.hrtf.MultichannelAudioSource
import com.example.soundshare.devenv.experiments.hrtf.MultichannelDecoderBackend
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.PlaybackPosition
import com.example.soundshare.devenv.experiments.hrtf.RoomViewMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialMode
import com.example.soundshare.devenv.experiments.hrtf.SpatialPoint
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.Surround51Mapping
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import com.example.soundshare.devenv.experiments.hrtf.dsp.Binaural71Engine
import com.example.soundshare.devenv.experiments.hrtf.dsp.HrirSelfCheck
import com.example.soundshare.devenv.experiments.hrtf.io.HrirPresetRepository
import com.example.soundshare.devenv.experiments.hrtf.playback.AndroidMediaCodecBackend
import com.example.soundshare.devenv.experiments.hrtf.playback.HrirAudioPlayer
import com.example.soundshare.devenv.experiments.hrtf.playback.MovingObjectTestSource
import com.example.soundshare.devenv.experiments.hrtf.playback.MovingObjectTone
import com.example.soundshare.devenv.experiments.hrtf.playback.Synthetic71TestSource
import com.example.soundshare.devenv.experiments.hrtf.playback.UnsupportedCodecException
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MixerPreset {
    FLAT,
    SURROUNDS_PLUS_6,
    FRONTS_ONLY,
    REARS_ONLY,
    UNMUTE_ALL,
}

/**
 * Audio playback bridge connecting [HrirLabController] to the real-time audio player.
 * Phase 2 wires the concrete `HrirAudioPlayer` implementation against this interface.
 */
interface HrirPlaybackHost {
    val telemetry: StateFlow<BinauralTelemetry>
    val isPlaying: StateFlow<Boolean>
    val playbackPosition: StateFlow<PlaybackPosition>

    fun start()
    fun stop()
    fun pause()
    fun resume()
    fun seekToMs(positionMs: Long)
    fun setLooping(loop: Boolean)
    fun setSourcePattern(pattern: TestSourcePattern)
    fun setMovingObjectConfig(
        trajectory: ObjectTrajectory,
        speed: Float,
        toneIndex: Int,
    ) {}
    fun setManualObjectPosition(x: Float, y: Float) {}
    fun loadLocalAudioUri(uriString: String, displayName: String? = null): Result<Unit>
    fun loadSongUri(
        uriString: String,
        displayName: String? = null,
        trackIndex: Int? = null,
    ): Result<LoadedSongInfo?>
    fun clearLocalAudio()
    fun triggerPing(speaker: Speaker71)
    fun updateParams(params: BinauralParams)
    fun updatePack(pack: HrirPack)
    fun isHeadphoneConnected(): Boolean
    fun release()
}

/**
 * State & action coordinator for the HRIR 7.1 Spatial Lab.
 * Accepts nullable/default dependencies so Wave 1 UI compiles standalone prior to Phase 2 wiring.
 */
class HrirLabController(
    private val repository: HrirRepository? = null,
    private val processor: BinauralProcessor? = null,
    private val selfCheckRunner: HrirSelfCheckRunner? = null,
    private val playbackHost: HrirPlaybackHost? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val effectiveRepo: HrirRepository = repository ?: PlaceholderHrirRepository
    private val effectiveHost: HrirPlaybackHost = playbackHost ?: PlaceholderPlaybackHost(processor)

    private val scope = CoroutineScope(SupervisorJob() + workDispatcher)
    private val _state = MutableStateFlow(
        HrirLabState(headphoneConnected = effectiveHost.isHeadphoneConnected()),
    )
    val state: StateFlow<HrirLabState> = _state.asStateFlow()

    private var initialized = false
    private var pingResetJob: Job? = null

    fun initialize() {
        if (initialized) {
            refreshHeadphoneStatus()
            return
        }
        initialized = true

        scope.launch {
            effectiveHost.isPlaying.collect { playing ->
                _state.update { it.copy(isPlaying = playing) }
            }
        }
        scope.launch {
            effectiveHost.telemetry.collect { telemetry ->
                _state.update { it.copy(telemetry = telemetry) }
            }
        }
        scope.launch {
            effectiveHost.playbackPosition.collect { position ->
                _state.update { it.copy(playbackPosition = position) }
            }
        }

        scope.launch {
            refreshHeadphoneStatus()
            val presets = withContext(ioDispatcher) { effectiveRepo.listPresets() }
            val defaultId = effectiveRepo.defaultPresetId()
            val targetId = presets.firstOrNull { it.id == defaultId }?.id
                ?: presets.firstOrNull()?.id
            _state.update { it.copy(presets = presets) }
            if (targetId != null) {
                loadPresetInternal(targetId)
            }
        }
    }

    fun refreshHeadphoneStatus() {
        val connected = runCatching { effectiveHost.isHeadphoneConnected() }.getOrDefault(true)
        _state.update { it.copy(headphoneConnected = connected) }
    }

    fun togglePlayStop() {
        val currentlyPlaying = _state.value.isPlaying
        if (currentlyPlaying) {
            effectiveHost.stop()
        } else {
            _state.value.activePack?.let { pack ->
                effectiveHost.updatePack(pack)
            }
            effectiveHost.updateParams(_state.value.params)
            if (_state.value.loadedAudioUri == null && _state.value.loadedSong == null) {
                val current = _state.value
                effectiveHost.setSourcePattern(current.sourcePattern)
                if (current.sourcePattern == TestSourcePattern.MOVING_OBJECT) {
                    effectiveHost.setMovingObjectConfig(
                        trajectory = current.objectTrajectory,
                        speed = current.objectSpeed,
                        toneIndex = current.objectToneIndex,
                    )
                    if (current.objectTrajectory == ObjectTrajectory.MANUAL_DRAG) {
                        effectiveHost.setManualObjectPosition(
                            current.manualObjectPoint.x,
                            current.manualObjectPoint.y,
                        )
                    }
                }
            }
            effectiveHost.start()
        }
    }

    fun togglePlayPause() {
        val current = _state.value
        if (current.isPlaying && !current.playbackPosition.isPaused) {
            effectiveHost.pause()
        } else {
            current.activePack?.let { effectiveHost.updatePack(it) }
            effectiveHost.updateParams(current.params)
            effectiveHost.resume()
        }
    }

    fun seekToMs(positionMs: Long) {
        val duration = _state.value.loadedSong?.durationMs ?: _state.value.playbackPosition.durationMs
        val clamped = if (duration > 0L) {
            positionMs.coerceIn(0L, duration)
        } else {
            positionMs.coerceAtLeast(0L)
        }
        effectiveHost.seekToMs(clamped)
        _state.update {
            it.copy(playbackPosition = it.playbackPosition.copy(positionMs = clamped))
        }
    }

    fun toggleLooping() {
        val nextLoop = !_state.value.playbackPosition.isLooping
        effectiveHost.setLooping(nextLoop)
        _state.update {
            it.copy(playbackPosition = it.playbackPosition.copy(isLooping = nextLoop))
        }
    }

    fun selectAudioTrack(trackIndex: Int) {
        val current = _state.value
        val uri = current.loadedSong?.uriString ?: current.loadedAudioUri ?: return
        if (current.loadedSong?.selectedTrackIndex == trackIndex) return
        val displayName = current.loadedSong?.displayName ?: current.loadedAudioName
        loadLocalAudioInternal(
            uriString = uri,
            displayName = displayName,
            trackIndex = trackIndex,
        )
    }

    fun setSurround51Mapping(mapping: Surround51Mapping) {
        val nextParams = _state.value.params.copy(surround51Mapping = mapping)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun selectMode(mode: SpatialMode) {
        val nextLastWet = if (mode != SpatialMode.BYPASS) mode else _state.value.lastWetMode
        val nextParams = _state.value.params.copy(mode = mode)
        _state.update {
            it.copy(
                params = nextParams,
                lastWetMode = nextLastWet,
            )
        }
        pushParams(nextParams)
    }

    fun toggleDryWetAB() {
        val current = _state.value
        val targetMode = if (current.isDryBypass) {
            current.lastWetMode
        } else {
            SpatialMode.BYPASS
        }
        selectMode(targetMode)
    }

    fun selectSourcePattern(pattern: TestSourcePattern) {
        effectiveHost.clearLocalAudio()
        effectiveHost.setSourcePattern(pattern)
        val current = _state.value
        if (pattern == TestSourcePattern.MOVING_OBJECT) {
            effectiveHost.setMovingObjectConfig(
                trajectory = current.objectTrajectory,
                speed = current.objectSpeed,
                toneIndex = current.objectToneIndex,
            )
            if (current.objectTrajectory == ObjectTrajectory.MANUAL_DRAG) {
                effectiveHost.setManualObjectPosition(
                    current.manualObjectPoint.x,
                    current.manualObjectPoint.y,
                )
            }
        }
        _state.update {
            it.copy(
                sourcePattern = pattern,
                loadedAudioName = null,
                loadedAudioUri = null,
                loadedSong = null,
                isLoadingSong = false,
                roomViewMode = if (it.roomViewMode == RoomViewMode.MANUAL_DRAG && pattern != TestSourcePattern.MOVING_OBJECT) {
                    RoomViewMode.MULTI_OBJECT
                } else {
                    it.roomViewMode
                },
                playbackPosition = PlaybackPosition(isLooping = it.playbackPosition.isLooping),
            )
        }
    }

    fun setRoomViewMode(mode: RoomViewMode) {
        val current = _state.value
        val nextParams = current.params.copy(
            surroundFocus = (mode == RoomViewMode.SURROUND_FOCUS),
        )
        val hasSong = current.loadedSong != null ||
            current.loadedAudioUri != null ||
            current.loadedAudioName != null
        if (mode == RoomViewMode.MANUAL_DRAG && !hasSong) {
            effectiveHost.setSourcePattern(TestSourcePattern.MOVING_OBJECT)
            effectiveHost.setMovingObjectConfig(
                trajectory = ObjectTrajectory.MANUAL_DRAG,
                speed = current.objectSpeed,
                toneIndex = current.objectToneIndex,
            )
            effectiveHost.setManualObjectPosition(
                current.manualObjectPoint.x,
                current.manualObjectPoint.y,
            )
            _state.update {
                it.copy(
                    roomViewMode = mode,
                    params = nextParams,
                    sourcePattern = TestSourcePattern.MOVING_OBJECT,
                    objectTrajectory = ObjectTrajectory.MANUAL_DRAG,
                )
            }
        } else {
            _state.update {
                it.copy(
                    roomViewMode = mode,
                    params = nextParams,
                )
            }
        }
        pushParams(nextParams)
    }

    fun setObjectTrajectory(trajectory: ObjectTrajectory) {
        val current = _state.value
        _state.update {
            it.copy(
                objectTrajectory = trajectory,
                roomViewMode = when {
                    trajectory == ObjectTrajectory.MANUAL_DRAG -> RoomViewMode.MANUAL_DRAG
                    it.roomViewMode == RoomViewMode.MANUAL_DRAG -> RoomViewMode.MULTI_OBJECT
                    else -> it.roomViewMode
                },
            )
        }
        effectiveHost.setMovingObjectConfig(
            trajectory = trajectory,
            speed = current.objectSpeed,
            toneIndex = current.objectToneIndex,
        )
        if (trajectory == ObjectTrajectory.MANUAL_DRAG) {
            effectiveHost.setManualObjectPosition(
                current.manualObjectPoint.x,
                current.manualObjectPoint.y,
            )
        }
    }

    fun setObjectSpeed(speed: Float) {
        val clamped = speed.coerceIn(OBJECT_SPEED_MIN, OBJECT_SPEED_MAX)
        val current = _state.value
        _state.update { it.copy(objectSpeed = clamped) }
        effectiveHost.setMovingObjectConfig(
            trajectory = current.objectTrajectory,
            speed = clamped,
            toneIndex = current.objectToneIndex,
        )
    }

    fun setObjectTone(toneIndex: Int) {
        val clamped = toneIndex.coerceIn(0, 2)
        val current = _state.value
        _state.update { it.copy(objectToneIndex = clamped) }
        effectiveHost.setMovingObjectConfig(
            trajectory = current.objectTrajectory,
            speed = current.objectSpeed,
            toneIndex = clamped,
        )
    }

    fun setManualObjectPosition(x: Float, y: Float) {
        val clampedX = x.coerceIn(-1f, 1f)
        val clampedY = y.coerceIn(-1f, 1f)
        _state.update {
            it.copy(manualObjectPoint = SpatialPoint(clampedX, clampedY, active = true))
        }
        effectiveHost.setManualObjectPosition(clampedX, clampedY)
    }

    fun setSpeakerTapAction(action: SpeakerTapAction) {
        _state.update { it.copy(speakerTapAction = action) }
    }

    fun onSpeakerTap(speaker: Speaker71) {
        when (_state.value.speakerTapAction) {
            SpeakerTapAction.PING -> triggerSpeakerPing(speaker)
            SpeakerTapAction.SOLO_MUTE -> cycleSpeakerSoloMute(speaker)
        }
    }

    fun onSpeakerLongPress(speaker: Speaker71) {
        cycleSpeakerSoloMute(speaker)
    }

    fun triggerSpeakerPing(speaker: Speaker71) {
        if (!_state.value.isPlaying) {
            _state.value.activePack?.let { effectiveHost.updatePack(it) }
            effectiveHost.updateParams(_state.value.params)
            effectiveHost.start()
        }
        effectiveHost.triggerPing(speaker)
        _state.update { it.copy(pingedSpeaker = speaker) }
        pingResetJob?.cancel()
        pingResetJob = scope.launch {
            delay(PING_PULSE_DURATION_MS)
            _state.update { current ->
                if (current.pingedSpeaker == speaker) current.copy(pingedSpeaker = null) else current
            }
        }
    }

    fun cycleSpeakerSoloMute(speaker: Speaker71) {
        val current = _state.value.params
        val nextParams = when {
            current.soloSpeaker == speaker -> {
                current.copy(
                    soloSpeaker = null,
                    mutedSpeakers = current.mutedSpeakers + speaker,
                )
            }
            speaker in current.mutedSpeakers -> {
                current.copy(
                    mutedSpeakers = current.mutedSpeakers - speaker,
                )
            }
            else -> {
                current.copy(
                    soloSpeaker = speaker,
                    mutedSpeakers = current.mutedSpeakers - speaker,
                )
            }
        }
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun toggleSpeakerMute(speaker: Speaker71) {
        val current = _state.value.params
        val nextMuted = if (speaker in current.mutedSpeakers) {
            current.mutedSpeakers - speaker
        } else {
            current.mutedSpeakers + speaker
        }
        val nextSolo = if (current.soloSpeaker == speaker) null else current.soloSpeaker
        val nextParams = current.copy(mutedSpeakers = nextMuted, soloSpeaker = nextSolo)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun toggleSpeakerSolo(speaker: Speaker71) {
        val current = _state.value.params
        val nextSolo = if (current.soloSpeaker == speaker) null else speaker
        val nextMuted = if (nextSolo == speaker) current.mutedSpeakers - speaker else current.mutedSpeakers
        val nextParams = current.copy(soloSpeaker = nextSolo, mutedSpeakers = nextMuted)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun resetSoloMute() {
        val nextParams = _state.value.params.copy(
            soloSpeaker = null,
            mutedSpeakers = emptySet(),
        )
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun toggleMixerExpanded() {
        _state.update { it.copy(mixerExpanded = !it.mixerExpanded) }
    }

    fun setChannelGainDb(speaker: Speaker71, db: Float) {
        val clamped = db.coerceIn(ChannelMixerState.MIN_GAIN_DB, ChannelMixerState.MAX_GAIN_DB)
        val current = _state.value.params
        val nextGains = current.channelGainsDb.toMutableMap().apply {
            this[speaker] = clamped
        }
        val nextParams = current.copy(channelGainsDb = nextGains)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun applyMixerPreset(preset: MixerPreset) {
        val current = _state.value.params
        val nextParams = when (preset) {
            MixerPreset.FLAT -> current.copy(
                channelGainsDb = emptyMap(),
            )
            MixerPreset.SURROUNDS_PLUS_6 -> current.copy(
                channelGainsDb = Speaker71.entries.associateWith { speaker ->
                    if (speaker in SURROUND_SPEAKERS) 6f else 0f
                },
            )
            MixerPreset.FRONTS_ONLY -> current.copy(
                soloSpeaker = null,
                mutedSpeakers = Speaker71.entries.filterTo(mutableSetOf()) { it !in FRONT_SPEAKERS },
            )
            MixerPreset.REARS_ONLY -> current.copy(
                soloSpeaker = null,
                mutedSpeakers = Speaker71.entries.filterTo(mutableSetOf()) { it !in REAR_SPEAKERS },
            )
            MixerPreset.UNMUTE_ALL -> current.copy(
                soloSpeaker = null,
                mutedSpeakers = emptySet(),
            )
        }
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun setHeadroomDb(db: Float) {
        val clamped = db.coerceIn(HEADROOM_MIN_DB, HEADROOM_MAX_DB)
        val nextParams = _state.value.params.copy(headroomDb = clamped)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun setLfeGainDb(db: Float) {
        val clamped = db.coerceIn(LFE_MIN_DB, LFE_MAX_DB)
        val nextParams = _state.value.params.copy(lfeGainDb = clamped)
        _state.update { it.copy(params = nextParams) }
        pushParams(nextParams)
    }

    fun selectPreset(id: String) {
        if (id == _state.value.selectedPresetId && _state.value.activePack != null) return
        scope.launch {
            loadPresetInternal(id)
        }
    }

    fun importWav(uriString: String, displayName: String? = null) {
        scope.launch {
            _state.update { it.copy(isImportingWav = true, banner = null) }
            val result = withContext(ioDispatcher) {
                effectiveRepo.importWav(uriString, displayName)
            }
            result.fold(
                onSuccess = { pack ->
                    val updatedPresets = withContext(ioDispatcher) { effectiveRepo.listPresets() }
                    val report = runSelfCheckForPack(pack)
                    effectiveHost.updatePack(pack)
                    if (playbackHost == null) {
                        processor?.setPack(pack)
                    }
                    _state.update {
                        it.copy(
                            presets = updatedPresets,
                            selectedPresetId = pack.id,
                            activePack = pack,
                            isImportingWav = false,
                            selfCheckReport = report,
                            banner = null,
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            isImportingWav = false,
                            banner = InlineBannerModel(
                                message = "Could not import HRIR WAV",
                                detail = error.message ?: "Unsupported WAV format or unreadable file.",
                                tone = BannerTone.ERROR,
                                dismissible = true,
                            ),
                        )
                    }
                },
            )
        }
    }

    fun deletePreset(id: String) {
        scope.launch {
            val removed = withContext(ioDispatcher) { effectiveRepo.deletePreset(id) }
            if (!removed) return@launch
            val updatedPresets = withContext(ioDispatcher) { effectiveRepo.listPresets() }
            val wasSelected = _state.value.selectedPresetId == id
            _state.update { it.copy(presets = updatedPresets) }
            if (wasSelected) {
                val fallbackId = updatedPresets.firstOrNull { it.id == effectiveRepo.defaultPresetId() }?.id
                    ?: updatedPresets.firstOrNull()?.id
                if (fallbackId != null) {
                    loadPresetInternal(fallbackId)
                } else {
                    _state.update {
                        it.copy(
                            selectedPresetId = null,
                            activePack = null,
                            selfCheckReport = null,
                        )
                    }
                }
            }
        }
    }

    fun loadLocalAudio(uriString: String, displayName: String? = null) {
        loadLocalAudioInternal(uriString = uriString, displayName = displayName, trackIndex = null)
    }

    private fun loadLocalAudioInternal(
        uriString: String,
        displayName: String?,
        trackIndex: Int?,
    ) {
        scope.launch {
            _state.update { it.copy(isLoadingSong = true, banner = null) }
            val result = withContext(ioDispatcher) {
                effectiveHost.loadSongUri(uriString, displayName, trackIndex)
            }
            result.fold(
                onSuccess = { song ->
                    val label = song?.displayName?.takeIf { it.isNotBlank() }
                        ?: displayName?.takeIf { it.isNotBlank() }
                        ?: uriString.substringAfterLast('/')
                    val desiredLoop = _state.value.playbackPosition.isLooping
                    effectiveHost.setLooping(desiredLoop)

                    var paramsToPush: BinauralParams? = null
                    _state.update { current ->
                        val autoMode = when {
                            song == null -> null
                            song.decodedChannelCount >= 5 && !song.wasDownmixedByDevice ->
                                SpatialMode.NATIVE_71_BINAURAL
                            song.decodedChannelCount <= 2 || song.wasDownmixedByDevice ->
                                SpatialMode.UPMIX_71_BINAURAL
                            else -> null
                        }
                        val nextLastWet = autoMode ?: current.lastWetMode
                        val nextParams = if (autoMode != null && !current.isDryBypass && current.params.mode != autoMode) {
                            current.params.copy(mode = autoMode).also { paramsToPush = it }
                        } else {
                            current.params
                        }
                        current.copy(
                            loadedAudioName = label,
                            loadedAudioUri = uriString,
                            loadedSong = song,
                            isLoadingSong = false,
                            params = nextParams,
                            lastWetMode = nextLastWet,
                            playbackPosition = current.playbackPosition.copy(
                                positionMs = 0L,
                                durationMs = song?.durationMs ?: current.playbackPosition.durationMs,
                                isPaused = false,
                                isLooping = desiredLoop,
                            ),
                            banner = null,
                        )
                    }
                    paramsToPush?.let { pushParams(it) }
                },
                onFailure = { error ->
                    val unsupported = error as? UnsupportedCodecException
                    val message = if (unsupported?.isDolbyCodecUnavailable == true) {
                        "Dolby decoder unavailable on device"
                    } else {
                        "Could not load audio source"
                    }
                    _state.update {
                        it.copy(
                            isLoadingSong = false,
                            banner = InlineBannerModel(
                                message = message,
                                detail = error.message ?: "Unsupported audio format or decoder failure.",
                                tone = BannerTone.ERROR,
                                dismissible = true,
                            ),
                        )
                    }
                },
            )
        }
    }

    fun clearLocalAudio() {
        effectiveHost.clearLocalAudio()
        effectiveHost.setSourcePattern(_state.value.sourcePattern)
        _state.update {
            it.copy(
                loadedAudioName = null,
                loadedAudioUri = null,
                loadedSong = null,
                isLoadingSong = false,
                playbackPosition = PlaybackPosition(isLooping = it.playbackPosition.isLooping),
            )
        }
    }

    fun runSelfCheck() {
        val pack = _state.value.activePack ?: return
        scope.launch {
            val report = runSelfCheckForPack(pack)
            _state.update { it.copy(selfCheckReport = report) }
        }
    }

    fun dismissBanner() {
        _state.update { it.copy(banner = null) }
    }

    fun release() {
        pingResetJob?.cancel()
        effectiveHost.release()
        scope.cancel()
    }

    private suspend fun loadPresetInternal(id: String) {
        _state.update { it.copy(isLoadingPreset = true) }
        val result = withContext(ioDispatcher) { effectiveRepo.loadPack(id) }
        result.fold(
            onSuccess = { pack ->
                val report = runSelfCheckForPack(pack)
                effectiveHost.updatePack(pack)
                if (playbackHost == null) {
                    processor?.setPack(pack)
                }
                _state.update {
                    it.copy(
                        selectedPresetId = pack.id,
                        activePack = pack,
                        isLoadingPreset = false,
                        selfCheckReport = report,
                        banner = if (it.banner?.tone == BannerTone.ERROR) null else it.banner,
                    )
                }
            },
            onFailure = { error ->
                _state.update {
                    it.copy(
                        isLoadingPreset = false,
                        banner = InlineBannerModel(
                            message = "Could not load HRIR preset",
                            detail = error.message ?: "Unable to decode preset $id.",
                            tone = BannerTone.ERROR,
                            dismissible = true,
                        ),
                    )
                }
            },
        )
    }

    private suspend fun runSelfCheckForPack(pack: HrirPack): HrirSelfCheckReport? {
        val runner = selfCheckRunner ?: return null
        return withContext(ioDispatcher) {
            runCatching { runner.run(pack) }.getOrNull()
        }
    }

    private fun pushParams(params: BinauralParams) {
        effectiveHost.updateParams(params)
        if (playbackHost == null) {
            processor?.setParams(params)
        }
    }

    companion object {
        const val HEADROOM_MIN_DB = -18f
        const val HEADROOM_MAX_DB = 0f
        const val LFE_MIN_DB = -12f
        const val LFE_MAX_DB = 6f
        const val OBJECT_SPEED_MIN = 0.25f
        const val OBJECT_SPEED_MAX = 2.0f
        private const val PING_PULSE_DURATION_MS = 600L

        private val SURROUND_SPEAKERS = setOf(Speaker71.SL, Speaker71.SR, Speaker71.BL, Speaker71.BR)
        private val FRONT_SPEAKERS = setOf(Speaker71.FL, Speaker71.FC, Speaker71.FR)
        private val REAR_SPEAKERS = setOf(Speaker71.BL, Speaker71.BR)

        fun createDefault(context: Context): HrirLabController {
            val appContext = context.applicationContext ?: context
            val repository = HrirPresetRepository(appContext)
            val engine = Binaural71Engine()
            val selfCheck = HrirSelfCheck()
            val syntheticSource = Synthetic71TestSource(TestSourcePattern.WALK_71)
            val movingObjectSource = MovingObjectTestSource()
            val decoderBackend = AndroidMediaCodecBackend(appContext)
            val player = HrirAudioPlayer(
                processor = engine,
                initialSource = syntheticSource,
            )
            val playbackHost = AndroidHrirPlaybackHost(
                context = appContext,
                syntheticSource = syntheticSource,
                movingObjectSource = movingObjectSource,
                decoderBackend = decoderBackend,
                player = player,
            )
            return HrirLabController(
                repository = repository,
                processor = engine,
                selfCheckRunner = selfCheck,
                playbackHost = playbackHost,
            )
        }
    }
}

private class AndroidHrirPlaybackHost(
    context: Context,
    private val syntheticSource: Synthetic71TestSource,
    private val movingObjectSource: MovingObjectTestSource,
    private val decoderBackend: MultichannelDecoderBackend,
    private val player: HrirAudioPlayer,
) : HrirPlaybackHost {
    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    private var localSource: MultichannelAudioSource? = null

    @Volatile
    private var currentPattern: TestSourcePattern = TestSourcePattern.WALK_71

    @Volatile
    private var currentSurround51Mapping: Surround51Mapping = Surround51Mapping.DUAL_SPREAD

    override val telemetry: StateFlow<BinauralTelemetry> = player.telemetry
    override val isPlaying: StateFlow<Boolean> = player.isPlaying
    override val playbackPosition: StateFlow<PlaybackPosition> = player.playbackPosition

    override fun start() {
        player.start()
    }

    override fun stop() {
        player.stop()
    }

    override fun pause() {
        player.pause()
    }

    override fun resume() {
        player.resume()
    }

    override fun seekToMs(positionMs: Long) {
        player.seekToMs(positionMs)
    }

    override fun setLooping(loop: Boolean) {
        player.setLooping(loop)
    }

    override fun setSourcePattern(pattern: TestSourcePattern) {
        val hadLocal = localSource != null
        localSource = null
        currentPattern = pattern
        if (pattern == TestSourcePattern.MOVING_OBJECT) {
            player.setSource(movingObjectSource, closePrevious = hadLocal)
        } else {
            syntheticSource.setPattern(pattern)
            player.setSource(syntheticSource, closePrevious = hadLocal)
        }
    }

    override fun setMovingObjectConfig(
        trajectory: ObjectTrajectory,
        speed: Float,
        toneIndex: Int,
    ) {
        val tone = when (toneIndex) {
            1 -> MovingObjectTone.CLICK_TRAIN
            2 -> MovingObjectTone.WARM_SYNTH
            else -> MovingObjectTone.PINK_PULSE
        }
        movingObjectSource.setTrajectory(trajectory)
        movingObjectSource.setSpeed(speed)
        movingObjectSource.setTone(tone)
    }

    override fun setManualObjectPosition(x: Float, y: Float) {
        movingObjectSource.setManualPosition(x, y)
    }

    override fun loadLocalAudioUri(uriString: String, displayName: String?): Result<Unit> =
        loadSongUri(uriString = uriString, displayName = displayName, trackIndex = null).map { }

    override fun loadSongUri(
        uriString: String,
        displayName: String?,
        trackIndex: Int?,
    ): Result<LoadedSongInfo?> {
        val label = displayName?.takeIf { it.isNotBlank() } ?: uriString.substringAfterLast('/')
        return decoderBackend.open(
            uriString = uriString,
            displayName = label,
            requestedTrackIndex = trackIndex,
            initialMapping = currentSurround51Mapping,
        ).map { opened ->
            val hadLocal = localSource != null
            localSource = opened.source
            player.setSource(opened.source, closePrevious = hadLocal)
            opened.songInfo
        }
    }

    override fun clearLocalAudio() {
        val hadLocal = localSource != null
        localSource = null
        if (hadLocal) {
            val fallback = if (currentPattern == TestSourcePattern.MOVING_OBJECT) {
                movingObjectSource
            } else {
                syntheticSource
            }
            player.setSource(fallback, closePrevious = true)
        }
    }

    override fun triggerPing(speaker: Speaker71) {
        player.triggerSpeakerPing(speaker)
    }

    override fun updateParams(params: BinauralParams) {
        currentSurround51Mapping = params.surround51Mapping
        player.setParams(params)
    }

    override fun updatePack(pack: HrirPack) {
        player.setPack(pack)
    }

    override fun isHeadphoneConnected(): Boolean =
        HrirAudioPlayer.isHeadphoneOutputConnected(appContext)

    override fun release() {
        val hadLocal = localSource != null
        localSource = null
        player.release(closeCurrentSource = hadLocal)
    }
}

private object PlaceholderHrirRepository : HrirRepository {
    private const val FALLBACK_ID = "dev_placeholder_synthetic"

    private val fallbackInfo = HrirPresetInfo(
        id = FALLBACK_ID,
        name = "Placeholder HRIR (Unwired)",
        sampleRate = 48_000,
        originalSampleRate = 48_000,
        layout = HrirChannelLayout.HESUVI_14CH,
        impulseLength = 256,
        isBundled = true,
    )

    private val fallbackPack by lazy {
        val left = Speaker71.DIRECTIONAL.associateWith { FloatArray(256).apply { this[0] = 1f } }
        val right = Speaker71.DIRECTIONAL.associateWith { FloatArray(256).apply { this[0] = 1f } }
        HrirPack(
            id = FALLBACK_ID,
            name = fallbackInfo.name,
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 256,
            isBundled = true,
            leftEarFilters = left,
            rightEarFilters = right,
        )
    }

    override fun defaultPresetId(): String = FALLBACK_ID

    override suspend fun listPresets(): List<HrirPresetInfo> = listOf(fallbackInfo)

    override suspend fun loadPack(id: String): Result<HrirPack> = Result.success(fallbackPack)

    override suspend fun importWav(uriString: String, displayName: String?): Result<HrirPack> =
        Result.failure(UnsupportedOperationException("HRIR repository is not wired yet."))

    override suspend fun deletePreset(id: String): Boolean = false
}

private class PlaceholderPlaybackHost(
    private val processor: BinauralProcessor?,
) : HrirPlaybackHost {
    private val _telemetry = MutableStateFlow(BinauralTelemetry())
    override val telemetry: StateFlow<BinauralTelemetry> = _telemetry.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    override val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _playbackPosition = MutableStateFlow(PlaybackPosition())
    override val playbackPosition: StateFlow<PlaybackPosition> = _playbackPosition.asStateFlow()

    override fun start() {
        _isPlaying.value = true
        _playbackPosition.update { it.copy(isPaused = false) }
    }

    override fun stop() {
        _isPlaying.value = false
        _telemetry.value = BinauralTelemetry()
        _playbackPosition.update { it.copy(positionMs = 0L, isPaused = false) }
    }

    override fun pause() {
        _isPlaying.value = false
        _playbackPosition.update { it.copy(isPaused = true) }
    }

    override fun resume() {
        _isPlaying.value = true
        _playbackPosition.update { it.copy(isPaused = false) }
    }

    override fun seekToMs(positionMs: Long) {
        _playbackPosition.update {
            val maxMs = it.durationMs.coerceAtLeast(positionMs)
            it.copy(positionMs = positionMs.coerceIn(0L, maxMs))
        }
    }

    override fun setLooping(loop: Boolean) {
        _playbackPosition.update { it.copy(isLooping = loop) }
    }

    override fun setSourcePattern(pattern: TestSourcePattern) = Unit

    override fun setManualObjectPosition(x: Float, y: Float) {
        _telemetry.update { it.copy(trackedObject = SpatialPoint(x, y, active = true)) }
    }

    override fun loadLocalAudioUri(uriString: String, displayName: String?): Result<Unit> =
        Result.failure(UnsupportedOperationException("Audio playback host is not wired yet."))

    override fun loadSongUri(
        uriString: String,
        displayName: String?,
        trackIndex: Int?,
    ): Result<LoadedSongInfo?> =
        Result.failure(UnsupportedOperationException("Audio playback host is not wired yet."))

    override fun clearLocalAudio() = Unit

    override fun triggerPing(speaker: Speaker71) {
        _telemetry.update { it.copy(activeSpeakerMask = speaker.maskBit) }
    }

    override fun updateParams(params: BinauralParams) {
        processor?.setParams(params)
    }

    override fun updatePack(pack: HrirPack) {
        processor?.setPack(pack)
    }

    override fun isHeadphoneConnected(): Boolean = true

    override fun release() {
        _isPlaying.value = false
    }
}
