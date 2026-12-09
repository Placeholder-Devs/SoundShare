package com.example.soundshare.binaural

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import com.example.soundshare.FileQueueItem
import com.example.soundshare.ui.binaural.AtmosDecoderPreference
import com.example.soundshare.ui.binaural.BinauralParams
import com.example.soundshare.ui.binaural.BinauralSharedMediaState
import com.example.soundshare.ui.binaural.BinauralTelemetry
import com.example.soundshare.ui.binaural.BinauralUiState
import com.example.soundshare.ui.binaural.DolbyDecodeStatus
import com.example.soundshare.ui.binaural.LoadedSongInfo
import com.example.soundshare.ui.binaural.MixerQuickPreset
import com.example.soundshare.ui.binaural.ObjectTrajectory
import com.example.soundshare.ui.binaural.Room3DHudOptions
import com.example.soundshare.ui.binaural.RoomCameraPreset
import com.example.soundshare.ui.binaural.RoomViewMode
import com.example.soundshare.ui.binaural.SpatialMode
import com.example.soundshare.ui.binaural.SpatialPoint
import com.example.soundshare.ui.binaural.Speaker71
import com.example.soundshare.ui.binaural.Surround51Mapping
import com.example.soundshare.ui.binaural.TestSourcePattern
import com.example.soundshare.ui.state.PartyLyricsUi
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
import java.io.File
import java.io.FileOutputStream

/**
 * Abstraction over [NativeBinauralEngine] JNI calls so [BinauralController] is fully testable
 * on the JVM without requiring `libsoundshare_jni.so`.
 */
interface BinauralEngineBridge {
    val isAvailable: Boolean
    fun create(cb: NativeBinauralEngine.Callback): Long
    fun destroy(handle: Long)
    fun loadHrirPack(handle: Long, id: String, name: String, wavBytes: ByteArray, orderHint: Int): Int
    fun setParams(
        handle: Long,
        mode: Int,
        map51: Int,
        bypass: Boolean,
        muteBed: Boolean,
        headroomDb: Float,
        lfeGainDb: Float,
        chGains8: FloatArray,
        muteMask: Int,
        soloIdx: Int,
        bassBoostDb: Float,
    ): Int
    fun setMuteBed(handle: Long, muteBed: Boolean): Int
    fun setAtmosDecoderPreference(handle: Long, pref: Int): Int
    fun openMediaFd(
        handle: Long,
        detachedFd: Int,
        displayName: String?,
        extHint: String?,
        requestedTrackIndex: Int,
    ): Int
    fun clearMediaSource(handle: Long): Int
    fun setTestSource(
        handle: Long,
        patternId: Int,
        trajectoryId: Int,
        speed: Float,
        toneIdx: Int,
        manualX: Float,
        manualY: Float,
    ): Int
    fun triggerPing(handle: Long, speakerIdx: Int): Int
    fun play(handle: Long): Int
    fun pause(handle: Long): Int
    fun resume(handle: Long): Int
    fun stop(handle: Long): Int
    fun seekMs(handle: Long, posMs: Long): Int
    fun setLooping(handle: Long, loop: Boolean): Int
}

object NativeBinauralEngineBridge : BinauralEngineBridge {
    override val isAvailable: Boolean get() = NativeBinauralEngine.isAvailable()

    override fun create(cb: NativeBinauralEngine.Callback): Long =
        NativeBinauralEngine.create(cb)

    override fun destroy(handle: Long) =
        NativeBinauralEngine.destroy(handle)

    override fun loadHrirPack(
        handle: Long,
        id: String,
        name: String,
        wavBytes: ByteArray,
        orderHint: Int,
    ): Int = NativeBinauralEngine.loadHrirPack(handle, id, name, wavBytes, orderHint)

    override fun setParams(
        handle: Long,
        mode: Int,
        map51: Int,
        bypass: Boolean,
        muteBed: Boolean,
        headroomDb: Float,
        lfeGainDb: Float,
        chGains8: FloatArray,
        muteMask: Int,
        soloIdx: Int,
        bassBoostDb: Float,
    ): Int = NativeBinauralEngine.setParams(
        handle,
        mode,
        map51,
        bypass,
        muteBed,
        headroomDb,
        lfeGainDb,
        chGains8,
        muteMask,
        soloIdx,
        bassBoostDb,
    )

    override fun setMuteBed(handle: Long, muteBed: Boolean): Int =
        NativeBinauralEngine.setMuteBed(handle, muteBed)

    override fun setAtmosDecoderPreference(handle: Long, pref: Int): Int =
        NativeBinauralEngine.setAtmosDecoderPreference(handle, pref)

    override fun openMediaFd(
        handle: Long,
        detachedFd: Int,
        displayName: String?,
        extHint: String?,
        requestedTrackIndex: Int,
    ): Int = NativeBinauralEngine.openMediaFd(
        handle,
        detachedFd,
        displayName,
        extHint,
        requestedTrackIndex,
    )

    override fun clearMediaSource(handle: Long): Int =
        NativeBinauralEngine.clearMediaSource(handle)

    override fun setTestSource(
        handle: Long,
        patternId: Int,
        trajectoryId: Int,
        speed: Float,
        toneIdx: Int,
        manualX: Float,
        manualY: Float,
    ): Int = NativeBinauralEngine.setTestSource(
        handle,
        patternId,
        trajectoryId,
        speed,
        toneIdx,
        manualX,
        manualY,
    )

    override fun triggerPing(handle: Long, speakerIdx: Int): Int =
        NativeBinauralEngine.triggerPing(handle, speakerIdx)

    override fun play(handle: Long): Int =
        NativeBinauralEngine.play(handle)

    override fun pause(handle: Long): Int =
        NativeBinauralEngine.pause(handle)

    override fun resume(handle: Long): Int =
        NativeBinauralEngine.resume(handle)

    override fun stop(handle: Long): Int =
        NativeBinauralEngine.stop(handle)

    override fun seekMs(handle: Long, posMs: Long): Int =
        NativeBinauralEngine.seekMs(handle, posMs)

    override fun setLooping(handle: Long, loop: Boolean): Int =
        NativeBinauralEngine.setLooping(handle, loop)
}

interface BinauralServiceController {
    fun start(title: String, subtitle: String, playing: Boolean): Int
    fun stop()
    fun updateMetadata(title: String, subtitle: String, albumArt: Bitmap?, playing: Boolean)
    fun addActionListener(listener: BinauralService.ActionListener)
    fun removeActionListener(listener: BinauralService.ActionListener)
}

class AndroidBinauralServiceController(context: Context) : BinauralServiceController {
    private val appContext: Context = context.applicationContext ?: context

    override fun start(title: String, subtitle: String, playing: Boolean): Int =
        BinauralService.start(appContext, title, subtitle, playing)

    override fun stop() = BinauralService.stop(appContext)

    override fun updateMetadata(title: String, subtitle: String, albumArt: Bitmap?, playing: Boolean) =
        BinauralService.updateMetadata(appContext, title, subtitle, albumArt, playing)

    override fun addActionListener(listener: BinauralService.ActionListener) =
        BinauralService.addActionListener(listener)

    override fun removeActionListener(listener: BinauralService.ActionListener) =
        BinauralService.removeActionListener(listener)
}

interface BinauralMediaAccess {
    suspend fun extractMetadata(
        uri: Uri,
        explicitDisplayName: String?,
    ): BinauralMetadataHelper.ExtractedMedia

    fun openDetachedFd(uri: Uri): Int

    fun fetchLyrics(
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    )

    fun enableOnlineLyricsAndRetry(
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    )
}

class AndroidBinauralMediaAccess(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BinauralMediaAccess {
    private val appContext: Context = context.applicationContext ?: context

    override suspend fun extractMetadata(
        uri: Uri,
        explicitDisplayName: String?,
    ): BinauralMetadataHelper.ExtractedMedia =
        BinauralMetadataHelper.extractMetadata(appContext, uri, explicitDisplayName, ioDispatcher)

    override fun openDetachedFd(uri: Uri): Int {
        val cr = appContext.contentResolver
        runCatching {
            val pfd = cr.openFileDescriptor(uri, "r")
            if (pfd != null) {
                if (pfd.statSize > 0L) {
                    return pfd.detachFd()
                }
                pfd.close()
            }
        }

        // Virtual / non-seekable streams: spill to app cache so Symphonia / NDK receive a seekable fd.
        val cacheDir = File(appContext.cacheDir, "binaural_media").apply { mkdirs() }
        val tempFile = File(cacheDir, "active_source.bin")
        cr.openInputStream(uri)?.use { input ->
            FileOutputStream(tempFile).use { output ->
                input.copyTo(output, bufferSize = 32 * 1024)
            }
        } ?: throw IllegalStateException("Unable to open audio URI: $uri")
        return ParcelFileDescriptor.open(tempFile, ParcelFileDescriptor.MODE_READ_ONLY).detachFd()
    }

    override fun fetchLyrics(
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    ) {
        BinauralMetadataHelper.fetchLyrics(
            context = appContext,
            queueItem = queueItem,
            trackDurationMs = trackDurationMs,
            currentPositionMs = currentPositionMs,
            currentlyVisible = currentlyVisible,
            onLyricsUpdated = onLyricsUpdated,
        )
    }

    override fun enableOnlineLyricsAndRetry(
        queueItem: FileQueueItem,
        trackDurationMs: Long,
        currentPositionMs: () -> Long,
        currentlyVisible: () -> Boolean,
        onLyricsUpdated: (PartyLyricsUi) -> Unit,
    ) {
        BinauralMetadataHelper.enableOnlineLyricsAndRetry(
            context = appContext,
            queueItem = queueItem,
            trackDurationMs = trackDurationMs,
            currentPositionMs = currentPositionMs,
            currentlyVisible = currentlyVisible,
            onLyricsUpdated = onLyricsUpdated,
        )
    }
}

/**
 * Single source of truth owning `StateFlow<BinauralUiState>` for SoundShare Spatial 7.1 / Atmos.
 * Bridges Rust `NativeBinauralEngine`, `BinauralService`, `HrirPresetRepository`, and
 * `BinauralMetadataHelper` while degrading cleanly when `NativeBinauralEngine.isAvailable()` is false.
 */
class BinauralController(
    context: Context,
    private val repository: HrirPresetRepository = HrirPresetRepository(context.applicationContext ?: context),
    private val engineBridge: BinauralEngineBridge = NativeBinauralEngineBridge,
    private val serviceController: BinauralServiceController = AndroidBinauralServiceController(context.applicationContext ?: context),
    private val mediaAccess: BinauralMediaAccess = AndroidBinauralMediaAccess(context.applicationContext ?: context),
    private val headphoneChecker: () -> Boolean = { isHeadphoneOutputConnected(context.applicationContext ?: context) },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val workDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    private val appContext: Context = context.applicationContext ?: context
    private val binauralPrefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + workDispatcher)

    private val _uiState = MutableStateFlow(
        BinauralUiState(
            isNativeEngineAvailable = engineBridge.isAvailable,
            headphoneConnected = runCatching { headphoneChecker() }.getOrDefault(true),
            atmosDecoderPreference = loadPersistedAtmosDecoderPreference(),
            params = BinauralParams(bassBoostDb = loadPersistedBassBoostDb()),
        ),
    )
    val uiState: StateFlow<BinauralUiState> = _uiState.asStateFlow()
    val state: StateFlow<BinauralUiState> get() = uiState

    @Volatile
    private var engineHandle: Long = 0L

    @Volatile
    private var initialized = false

    @Volatile
    private var released = false

    @Volatile
    private var lastWetMode: SpatialMode = SpatialMode.NATIVE_71_BINAURAL

    @Volatile
    private var currentQueueItem: FileQueueItem? = null

    @Volatile
    private var currentSongUri: String? = null

    @Volatile
    private var activeSongRequestToken: Int = 0

    private var pingResetJob: Job? = null
    private var audioDeviceCallback: AudioDeviceCallback? = null

    private val serviceActionListener = object : BinauralService.ActionListener {
        override fun onNotificationPlayPause() {
            togglePlayPause()
        }

        override fun onNotificationStop() {
            stopPlayback()
        }
    }

    private val nativeCallback = object : NativeBinauralEngine.Callback {
        override fun onBinauralEvent(
            kind: Int,
            a: Long,
            b: Long,
            text: String?,
            payload: ByteArray?,
        ) {
            handleNativeEvent(kind, a, b, text, payload)
        }

        override fun onTelemetry(scalars: FloatArray, packedObjects: ByteArray?) {
            handleNativeTelemetry(scalars, packedObjects)
        }
    }

    fun initialize() {
        if (released) return
        if (initialized) {
            refreshHeadphoneState()
            return
        }
        initialized = true
        serviceController.addActionListener(serviceActionListener)
        registerAudioDeviceCallback()

        scope.launch {
            refreshHeadphoneState()
            val presets = runCatching {
                withContext(ioDispatcher) { repository.listPresets() }
            }.getOrDefault(emptyList())

            val defaultId = repository.defaultPresetId()
            val initialPreset = presets.firstOrNull { it.id == defaultId } ?: presets.firstOrNull()
            _uiState.update {
                it.copy(
                    isNativeEngineAvailable = engineBridge.isAvailable,
                    presets = presets,
                    selectedPresetId = it.selectedPresetId ?: initialPreset?.id,
                    activePresetName = if (it.activePresetName.isBlank()) initialPreset?.name.orEmpty() else it.activePresetName,
                )
            }

            if (engineBridge.isAvailable) {
                val handle = ensureEngineHandle()
                if (handle > 0L) {
                    engineBridge.setAtmosDecoderPreference(
                        handle,
                        _uiState.value.atmosDecoderPreference.nativeCode,
                    )
                    pushParamsToNative(handle, _uiState.value.params)
                    val targetId = _uiState.value.selectedPresetId
                    if (targetId != null) {
                        loadPresetInternal(targetId)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Clean Main Screen Actions

    fun selectPreset(id: String) {
        if (released) return
        scope.launch {
            loadPresetInternal(id)
        }
    }

    fun cyclePreset() {
        if (released) return
        val presets = _uiState.value.presets
        if (presets.isEmpty()) return
        val currentIdx = presets.indexOfFirst { it.id == _uiState.value.selectedPresetId }
        val nextPreset = presets[(currentIdx + 1) % presets.size]
        selectPreset(nextPreset.id)
    }

    fun toggleWetDry() {
        if (released) return
        val current = _uiState.value
        val nextBypass = !current.params.bypass
        val nextMode = if (!nextBypass && current.params.mode == SpatialMode.BYPASS) {
            lastWetMode
        } else {
            current.params.mode
        }
        val nextParams = current.params.copy(mode = nextMode, bypass = nextBypass)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun toggleMuteBed() {
        if (released) return
        val current = _uiState.value
        if (!current.canMuteBed) {
            return
        }
        val nextMuteBed = !current.muteBedChannels
        val nextParams = current.params.copy(muteBedChannels = nextMuteBed)
        _uiState.update {
            it.copy(
                muteBedChannels = nextMuteBed,
                params = nextParams,
                telemetry = it.telemetry.copy(muteBedActive = nextMuteBed),
            )
        }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.setMuteBed(handle, nextMuteBed)
        }
    }

    fun openSongUri(
        uri: Uri,
        displayName: String? = null,
        trackIndex: Int? = null,
    ) {
        openSongUri(uri.toString(), displayName, trackIndex)
    }

    fun openSongUri(
        uriString: String,
        displayName: String? = null,
        trackIndex: Int? = null,
    ) {
        if (released) return
        val requestToken = ++activeSongRequestToken
        currentSongUri = uriString
        scope.launch {
            _uiState.update { it.copy(isLoadingSong = true, errorMessage = null) }

            val uri = runCatching { Uri.parse(uriString) }.getOrNull()
            if (uri == null) {
                _uiState.update {
                    it.copy(isLoadingSong = false, errorMessage = "Invalid audio URI")
                }
                return@launch
            }

            val extracted = runCatching {
                mediaAccess.extractMetadata(uri, displayName)
            }.getOrNull()

            if (requestToken != activeSongRequestToken || released) return@launch

            if (extracted != null) {
                currentQueueItem = extracted.queueItem
                _uiState.update {
                    it.copy(
                        sharedMedia = extracted.sharedMedia,
                        durationMs = extracted.durationMs,
                    )
                }
                mediaAccess.fetchLyrics(
                    queueItem = extracted.queueItem,
                    trackDurationMs = extracted.durationMs,
                    currentPositionMs = { _uiState.value.positionMs },
                    currentlyVisible = { _uiState.value.sharedMedia.lyrics.visible },
                    onLyricsUpdated = { updatedLyrics ->
                        if (requestToken == activeSongRequestToken && !released) {
                            _uiState.update { state ->
                                state.copy(sharedMedia = state.sharedMedia.copy(lyrics = updatedLyrics))
                            }
                        }
                    },
                )
            }

            if (!engineBridge.isAvailable) {
                _uiState.update {
                    it.copy(
                        isLoadingSong = false,
                        isNativeEngineAvailable = false,
                        errorMessage = "Spatial audio engine is unavailable in this build.",
                    )
                }
                return@launch
            }

            val handle = ensureEngineHandle()
            if (handle <= 0L) {
                _uiState.update {
                    it.copy(
                        isLoadingSong = false,
                        errorMessage = "Could not initialize native spatial engine.",
                    )
                }
                return@launch
            }

            val fd = runCatching {
                withContext(ioDispatcher) { mediaAccess.openDetachedFd(uri) }
            }.getOrElse { err ->
                _uiState.update {
                    it.copy(
                        isLoadingSong = false,
                        errorMessage = err.message ?: "Could not open audio file.",
                    )
                }
                return@launch
            }

            val resolvedName = extracted?.displayName
                ?: displayName?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment
                ?: "Audio Track"
            val extHint = extracted?.containerExt?.takeIf { it.isNotBlank() }

            val rc = engineBridge.openMediaFd(
                handle = handle,
                detachedFd = fd,
                displayName = resolvedName,
                extHint = extHint,
                requestedTrackIndex = trackIndex ?: -1,
            )

            if (requestToken != activeSongRequestToken || released) return@launch

            if (rc < 0) {
                _uiState.update {
                    it.copy(
                        isLoadingSong = false,
                        errorMessage = formatNativeError("Could not decode audio file", rc),
                    )
                }
                return@launch
            }

            val current = _uiState.value
            val songInfo = LoadedSongInfo(
                uriString = uriString,
                title = extracted?.sharedMedia?.title ?: resolvedName,
                artist = extracted?.sharedMedia?.artist.orEmpty(),
                album = extracted?.sharedMedia?.album.orEmpty(),
                displayName = resolvedName,
                containerExt = extHint.orEmpty(),
                codecLabel = "",
                sampleRate = 48_000,
                channelCount = 2,
                durationMs = extracted?.durationMs ?: 0L,
                trackIndex = trackIndex ?: 0,
            )

            _uiState.update {
                it.copy(
                    isLoadingSong = false,
                    isFileSourceActive = true,
                    loadedSong = songInfo,
                    positionMs = 0L,
                    durationMs = extracted?.durationMs ?: it.durationMs,
                    canMuteBed = false,
                    muteBedChannels = false,
                    isAtmosStream = false,
                    params = it.params.copy(muteBedChannels = false),
                    errorMessage = null,
                )
            }

            engineBridge.setLooping(handle, current.isLooping)
            pushParamsToNative(handle, _uiState.value.params)
            val playRc = engineBridge.play(handle)
            if (playRc >= 0) {
                _uiState.update { it.copy(isPlaying = true, isPaused = false) }
                startForegroundService()
            } else {
                _uiState.update {
                    it.copy(errorMessage = formatNativeError("Could not start playback", playRc))
                }
            }
        }
    }

    fun open3DRoom() {
        _uiState.update { it.copy(is3DRoomOpen = true) }
    }

    fun close3DRoom() {
        _uiState.update { it.copy(is3DRoomOpen = false) }
    }

    fun openSettings() {
        _uiState.update { it.copy(isSettingsOpen = true) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(isSettingsOpen = false) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    // ------------------------------------------------------------------ Shared Media Player Actions

    fun togglePlayStop() {
        if (_uiState.value.isPlaying || _uiState.value.isPaused) {
            stopPlayback()
        } else {
            togglePlayPause()
        }
    }

    fun togglePlayPause() {
        if (released) return
        if (!engineBridge.isAvailable) {
            _uiState.update {
                it.copy(
                    isNativeEngineAvailable = false,
                    errorMessage = "Spatial audio engine is unavailable in this build.",
                )
            }
            return
        }

        val handle = ensureEngineHandle()
        if (handle <= 0L) {
            _uiState.update { it.copy(errorMessage = "Native spatial engine failed to start.") }
            return
        }

        val current = _uiState.value
        when {
            current.isPlaying && !current.isPaused -> {
                val rc = engineBridge.pause(handle)
                if (rc >= 0) {
                    _uiState.update { it.copy(isPlaying = false, isPaused = true) }
                    syncServiceNotification(isPlaying = false)
                }
            }
            current.isPaused -> {
                pushParamsToNative(handle, current.params)
                val rc = engineBridge.resume(handle)
                if (rc >= 0) {
                    _uiState.update { it.copy(isPlaying = true, isPaused = false) }
                    startForegroundService()
                }
            }
            else -> {
                pushParamsToNative(handle, current.params)
                if (!current.isFileSourceActive) {
                    pushTestSourceToNative(handle, current)
                }
                val rc = engineBridge.play(handle)
                if (rc >= 0) {
                    _uiState.update { it.copy(isPlaying = true, isPaused = false, errorMessage = null) }
                    startForegroundService()
                } else {
                    _uiState.update {
                        it.copy(errorMessage = formatNativeError("Playback failed", rc))
                    }
                }
            }
        }
    }

    fun seekToMs(ms: Long) {
        if (released) return
        val duration = _uiState.value.durationMs
        val clamped = if (duration > 0L) ms.coerceIn(0L, duration) else ms.coerceAtLeast(0L)
        _uiState.update {
            it.copy(
                positionMs = clamped,
                sharedMedia = it.sharedMedia.copy(
                    lyrics = BinauralMetadataHelper.updateLyricsActiveLine(it.sharedMedia.lyrics, clamped),
                ),
            )
        }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.seekMs(handle, clamped)
        }
    }

    fun stopPlayback() {
        pingResetJob?.cancel()
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.stop(handle)
        }
        serviceController.stop()
        _uiState.update {
            it.copy(
                isPlaying = false,
                isPaused = false,
                positionMs = 0L,
                telemetry = BinauralTelemetry(muteBedActive = it.muteBedChannels),
            )
        }
    }

    fun retryOnlineLyrics() {
        val item = currentQueueItem ?: return
        mediaAccess.enableOnlineLyricsAndRetry(
            queueItem = item,
            trackDurationMs = _uiState.value.durationMs,
            currentPositionMs = { _uiState.value.positionMs },
            currentlyVisible = { true },
            onLyricsUpdated = { updatedLyrics ->
                if (!released) {
                    _uiState.update { state ->
                        state.copy(sharedMedia = state.sharedMedia.copy(lyrics = updatedLyrics))
                    }
                }
            },
        )
    }

    fun setLooping(loop: Boolean) {
        _uiState.update { it.copy(isLooping = loop) }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.setLooping(handle, loop)
        }
    }

    fun toggleLooping() {
        setLooping(!_uiState.value.isLooping)
    }

    fun clearLocalAudio() {
        activeSongRequestToken++
        currentSongUri = null
        currentQueueItem = null
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.clearMediaSource(handle)
            pushTestSourceToNative(handle, _uiState.value)
        }
        _uiState.update {
            it.copy(
                loadedSong = null,
                isFileSourceActive = false,
                isLoadingSong = false,
                positionMs = 0L,
                durationMs = 0L,
                canMuteBed = false,
                muteBedChannels = false,
                isAtmosStream = false,
                params = it.params.copy(muteBedChannels = false),
                sharedMedia = BinauralSharedMediaState(),
            )
        }
        if (_uiState.value.isPlaying) {
            syncServiceNotification(isPlaying = true)
        }
    }

    // ------------------------------------------------------------------ Spatial Settings Actions

    fun setChannelGainDb(speaker: Speaker71, db: Float) {
        val clamped = db.coerceIn(
            com.example.soundshare.ui.binaural.ChannelMixerState.MIN_GAIN_DB,
            com.example.soundshare.ui.binaural.ChannelMixerState.MAX_GAIN_DB,
        )
        val current = _uiState.value
        val nextGains = current.params.mixer.gainsDb.toMutableMap().apply {
            this[speaker] = clamped
        }
        val nextParams = current.params.copy(
            mixer = current.params.mixer.copy(gainsDb = nextGains),
        )
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun toggleSpeakerMute(speaker: Speaker71) {
        val current = _uiState.value
        val mixer = current.params.mixer
        val nextMuted = if (speaker in mixer.muted) mixer.muted - speaker else mixer.muted + speaker
        val nextSolo = if (mixer.solo == speaker) null else mixer.solo
        val nextParams = current.params.copy(
            mixer = mixer.copy(muted = nextMuted, solo = nextSolo),
        )
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun toggleSpeakerSolo(speaker: Speaker71) {
        val current = _uiState.value
        val mixer = current.params.mixer
        val nextSolo = if (mixer.solo == speaker) null else speaker
        val nextMuted = if (nextSolo == speaker) mixer.muted - speaker else mixer.muted
        val nextParams = current.params.copy(
            mixer = mixer.copy(solo = nextSolo, muted = nextMuted),
        )
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun cycleSpeakerSoloMute(speaker: Speaker71) {
        val current = _uiState.value
        val mixer = current.params.mixer
        val nextMixer = when {
            mixer.solo == speaker -> mixer.copy(solo = null, muted = mixer.muted + speaker)
            speaker in mixer.muted -> mixer.copy(muted = mixer.muted - speaker)
            else -> mixer.copy(solo = speaker, muted = mixer.muted - speaker)
        }
        val nextParams = current.params.copy(mixer = nextMixer)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun resetSoloMute() {
        val current = _uiState.value
        val nextParams = current.params.copy(
            mixer = current.params.mixer.copy(muted = emptySet(), solo = null),
        )
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun applyMixerPreset(preset: MixerQuickPreset) {
        val current = _uiState.value
        val mixer = current.params.mixer
        val nextMixer = when (preset) {
            MixerQuickPreset.FLAT -> mixer.copy(
                gainsDb = Speaker71.entries.associateWith { 0f },
                muted = emptySet(),
                solo = null,
            )
            MixerQuickPreset.SURROUNDS_PLUS_6 -> mixer.copy(
                gainsDb = Speaker71.entries.associateWith { sp ->
                    if (sp in SURROUND_SPEAKERS) 6f else 0f
                },
                muted = emptySet(),
                solo = null,
            )
            MixerQuickPreset.FRONTS -> mixer.copy(
                solo = null,
                muted = Speaker71.entries.filterTo(mutableSetOf()) { it !in FRONT_SPEAKERS },
            )
            MixerQuickPreset.REARS -> mixer.copy(
                solo = null,
                muted = Speaker71.entries.filterTo(mutableSetOf()) { it !in REAR_SPEAKERS },
            )
        }
        val nextParams = current.params.copy(mixer = nextMixer)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setHeadroomDb(db: Float) {
        val clamped = db.coerceIn(HEADROOM_MIN_DB, HEADROOM_MAX_DB)
        val nextParams = _uiState.value.params.copy(headroomDb = clamped)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setBassBoostDb(db: Float) {
        if (released) return
        val clamped = db.coerceIn(BASS_BOOST_MIN_DB, BASS_BOOST_MAX_DB)
        binauralPrefs.edit().putFloat(KEY_BASS_BOOST_DB, clamped).apply()
        val nextParams = _uiState.value.params.copy(bassBoostDb = clamped)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setLfeGainDb(db: Float) {
        val clamped = db.coerceIn(LFE_MIN_DB, LFE_MAX_DB)
        val nextParams = _uiState.value.params.copy(lfeGainDb = clamped)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setSpatialMode(mode: SpatialMode) {
        val isBypass = mode == SpatialMode.BYPASS
        if (!isBypass) {
            lastWetMode = mode
        }
        val nextParams = _uiState.value.params.copy(mode = mode, bypass = isBypass)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setSurround51Mapping(mapping: Surround51Mapping) {
        val nextParams = _uiState.value.params.copy(surround51Mapping = mapping)
        _uiState.update { it.copy(params = nextParams) }
        pushParamsIfReady(nextParams)
    }

    fun setAtmosDecoderPreference(preference: AtmosDecoderPreference) {
        if (released) return
        binauralPrefs.edit()
            .putInt(KEY_ATMOS_DECODER_PREFERENCE, preference.nativeCode)
            .apply()
        _uiState.update { it.copy(atmosDecoderPreference = preference) }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.setAtmosDecoderPreference(handle, preference.nativeCode)
        }
    }

    fun selectAudioTrack(idx: Int) {
        val current = _uiState.value
        val uri = current.loadedSong?.uriString ?: currentSongUri ?: return
        if (current.loadedSong?.trackIndex == idx) return
        val displayName = current.loadedSong?.displayName
        openSongUri(uri, displayName, idx)
    }

    fun importHrirWav(uri: Uri, displayName: String? = null) {
        importHrirWav(uri.toString(), displayName)
    }

    fun importHrirWav(uriString: String, displayName: String? = null) {
        if (released) return
        scope.launch {
            _uiState.update { it.copy(isLoadingPack = true, errorMessage = null) }
            val result = withContext(ioDispatcher) {
                repository.importWav(uriString, displayName)
            }
            result.fold(
                onSuccess = { loaded ->
                    val updatedPresets = withContext(ioDispatcher) { repository.listPresets() }
                    _uiState.update {
                        it.copy(
                            presets = updatedPresets,
                            selectedPresetId = loaded.info.id,
                            activePresetName = loaded.info.name,
                            isLoadingPack = false,
                        )
                    }
                    val handle = if (engineBridge.isAvailable) ensureEngineHandle() else 0L
                    if (handle > 0L) {
                        val rc = engineBridge.loadHrirPack(
                            handle = handle,
                            id = loaded.info.id,
                            name = loaded.info.name,
                            wavBytes = loaded.wavBytes,
                            orderHint = loaded.orderHint,
                        )
                        android.util.Log.i("BinauralCtrl", "loadPresetInternal id=${loaded.info.id} rc=$rc bytes=${loaded.wavBytes.size}")
                        if (rc < 0) {
                            _uiState.update {
                                it.copy(errorMessage = formatNativeError("Could not load imported HRIR", rc))
                            }
                        }
                    }
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isLoadingPack = false,
                            errorMessage = err.message ?: "Could not import HRIR WAV file.",
                        )
                    }
                },
            )
        }
    }

    fun deleteCustomPreset(id: String) {
        if (released) return
        scope.launch {
            val removed = withContext(ioDispatcher) { repository.deletePreset(id) }
            if (!removed) return@launch
            val updatedPresets = withContext(ioDispatcher) { repository.listPresets() }
            val wasSelected = _uiState.value.selectedPresetId == id
            _uiState.update { it.copy(presets = updatedPresets) }
            if (wasSelected) {
                val fallbackId = updatedPresets.firstOrNull { it.id == repository.defaultPresetId() }?.id
                    ?: updatedPresets.firstOrNull()?.id
                if (fallbackId != null) {
                    loadPresetInternal(fallbackId)
                } else {
                    _uiState.update {
                        it.copy(selectedPresetId = null, activePresetName = "")
                    }
                }
            }
        }
    }

    fun selectTestPattern(pattern: TestSourcePattern) {
        activeSongRequestToken++
        currentSongUri = null
        currentQueueItem = null
        _uiState.update {
            it.copy(
                activePattern = pattern,
                loadedSong = null,
                isFileSourceActive = false,
                isLoadingSong = false,
                positionMs = 0L,
                durationMs = 0L,
                canMuteBed = false,
                muteBedChannels = false,
                isAtmosStream = false,
                params = it.params.copy(muteBedChannels = false),
                sharedMedia = BinauralSharedMediaState(),
                roomViewMode = if (it.roomViewMode == RoomViewMode.MANUAL_DRAG && pattern != TestSourcePattern.MOVING_OBJECT) {
                    RoomViewMode.MULTI_OBJECT
                } else {
                    it.roomViewMode
                },
            )
        }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.clearMediaSource(handle)
            pushTestSourceToNative(handle, _uiState.value)
        }
    }

    fun setMovingObjectConfig(trajectory: ObjectTrajectory, speed: Float, toneIndex: Int) {
        val clampedSpeed = speed.coerceIn(OBJECT_SPEED_MIN, OBJECT_SPEED_MAX)
        val clampedTone = toneIndex.coerceIn(0, 2)
        _uiState.update {
            it.copy(
                movingObjectTrajectory = trajectory,
                movingObjectSpeed = clampedSpeed,
                movingObjectToneIndex = clampedTone,
                roomViewMode = when {
                    trajectory == ObjectTrajectory.MANUAL_DRAG -> RoomViewMode.MANUAL_DRAG
                    it.roomViewMode == RoomViewMode.MANUAL_DRAG -> RoomViewMode.MULTI_OBJECT
                    else -> it.roomViewMode
                },
            )
        }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            pushTestSourceToNative(handle, _uiState.value)
        }
    }

    fun setManualObjectPosition(x: Float, y: Float) {
        val cx = x.coerceIn(-1f, 1f)
        val cy = y.coerceIn(-1f, 1f)
        _uiState.update {
            val point = SpatialPoint(cx, cy, active = true)
            it.copy(
                manualObjectPoint = point,
                telemetry = it.telemetry.copy(trackedObject = point),
            )
        }
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            pushTestSourceToNative(handle, _uiState.value)
        }
    }

    fun triggerPing(speaker: Speaker71) {
        if (released) return
        if (engineBridge.isAvailable) {
            val handle = ensureEngineHandle()
            if (handle > 0L) {
                if (!_uiState.value.isPlaying) {
                    pushParamsToNative(handle, _uiState.value.params)
                    if (!_uiState.value.isFileSourceActive) {
                        pushTestSourceToNative(handle, _uiState.value)
                    }
                    if (engineBridge.play(handle) >= 0) {
                        _uiState.update { it.copy(isPlaying = true, isPaused = false) }
                        startForegroundService()
                    }
                }
                engineBridge.triggerPing(handle, speaker.channelIndex)
            }
        }
        _uiState.update {
            it.copy(telemetry = it.telemetry.copy(pingedSpeaker = speaker))
        }
        pingResetJob?.cancel()
        pingResetJob = scope.launch {
            delay(PING_PULSE_DURATION_MS)
            _uiState.update { current ->
                if (current.telemetry.pingedSpeaker == speaker) {
                    current.copy(telemetry = current.telemetry.copy(pingedSpeaker = null))
                } else {
                    current
                }
            }
        }
    }

    fun toggleTapMode() {
        _uiState.update { it.copy(isTapToSoloMuteMode = !it.isTapToSoloMuteMode) }
    }

    fun onSpeakerTap(speaker: Speaker71) {
        if (_uiState.value.isTapToSoloMuteMode) {
            cycleSpeakerSoloMute(speaker)
        } else {
            triggerPing(speaker)
        }
    }

    fun onSpeakerLongPress(speaker: Speaker71) {
        cycleSpeakerSoloMute(speaker)
    }

    fun setRoomViewMode(mode: RoomViewMode) {
        val current = _uiState.value
        if (mode == RoomViewMode.MANUAL_DRAG && !current.isFileSourceActive) {
            _uiState.update {
                it.copy(
                    roomViewMode = mode,
                    activePattern = TestSourcePattern.MOVING_OBJECT,
                    movingObjectTrajectory = ObjectTrajectory.MANUAL_DRAG,
                    telemetry = it.telemetry.copy(
                        roomSnapshot = it.telemetry.roomSnapshot.copy(viewMode = mode),
                    ),
                )
            }
            val handle = engineHandle
            if (engineBridge.isAvailable && handle > 0L) {
                pushTestSourceToNative(handle, _uiState.value)
            }
        } else {
            _uiState.update {
                it.copy(
                    roomViewMode = mode,
                    telemetry = it.telemetry.copy(
                        roomSnapshot = it.telemetry.roomSnapshot.copy(viewMode = mode),
                    ),
                )
            }
        }
    }

    fun setRoom3DCameraPreset(preset: RoomCameraPreset) {
        _uiState.update { it.copy(room3DCameraPreset = preset) }
    }

    fun resetRoom3DCamera() {
        _uiState.update {
            it.copy(
                room3DCameraPreset = RoomCameraPreset.THEATER_REAR,
                room3DCameraResetToken = it.room3DCameraResetToken + 1,
            )
        }
    }

    fun updateRoom3DHudOptions(options: Room3DHudOptions) {
        _uiState.update { it.copy(room3DHudOptions = options) }
    }

    fun updateRoom3DHudOptions(transform: (Room3DHudOptions) -> Room3DHudOptions) {
        _uiState.update { it.copy(room3DHudOptions = transform(it.room3DHudOptions)) }
    }

    fun refreshHeadphoneState() {
        val connected = runCatching { headphoneChecker() }.getOrDefault(true)
        _uiState.update { it.copy(headphoneConnected = connected) }
    }

    fun release() {
        if (released) return
        released = true
        pingResetJob?.cancel()
        serviceController.removeActionListener(serviceActionListener)
        unregisterAudioDeviceCallback()
        val handle = engineHandle
        engineHandle = 0L
        if (engineBridge.isAvailable && handle > 0L) {
            engineBridge.stop(handle)
            engineBridge.destroy(handle)
        }
        serviceController.stop()
        scope.cancel()
    }

    // ------------------------------------------------------------------ Internal Engine & Callbacks

    private suspend fun loadPresetInternal(id: String) {
        _uiState.update { it.copy(isLoadingPack = true, errorMessage = null) }
        val result = withContext(ioDispatcher) { repository.loadPresetBytes(id) }
        result.fold(
            onSuccess = { loaded ->
                _uiState.update {
                    it.copy(
                        selectedPresetId = loaded.info.id,
                        activePresetName = loaded.info.name,
                        isLoadingPack = false,
                    )
                }
                if (engineBridge.isAvailable) {
                    val handle = ensureEngineHandle()
                    if (handle > 0L) {
                        val rc = engineBridge.loadHrirPack(
                            handle = handle,
                            id = loaded.info.id,
                            name = loaded.info.name,
                            wavBytes = loaded.wavBytes,
                            orderHint = loaded.orderHint,
                        )
                        android.util.Log.i("BinauralCtrl", "loadPresetInternal id=${loaded.info.id} rc=$rc bytes=${loaded.wavBytes.size}")
                        if (rc < 0) {
                            _uiState.update {
                                it.copy(errorMessage = formatNativeError("Failed to apply HRIR pack", rc))
                            }
                        }
                    }
                }
                if (_uiState.value.isPlaying) {
                    syncServiceNotification(isPlaying = true)
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        isLoadingPack = false,
                        errorMessage = err.message ?: "Unable to load HRIR preset $id",
                    )
                }
            },
        )
    }

    private fun loadPersistedBassBoostDb(): Float = runCatching {
        binauralPrefs.getFloat(KEY_BASS_BOOST_DB, 0f)
    }.getOrDefault(0f).takeIf { it.isFinite() }?.coerceIn(BASS_BOOST_MIN_DB, BASS_BOOST_MAX_DB) ?: 0f

    private fun loadPersistedAtmosDecoderPreference(): AtmosDecoderPreference {
        val code = runCatching {
            binauralPrefs.getInt(
                KEY_ATMOS_DECODER_PREFERENCE,
                AtmosDecoderPreference.PHONE_DOLBY.nativeCode,
            )
        }.getOrDefault(AtmosDecoderPreference.PHONE_DOLBY.nativeCode)
        return AtmosDecoderPreference.fromNativeCode(code)
    }

    @Synchronized
    private fun ensureEngineHandle(): Long {
        if (!engineBridge.isAvailable || released) return 0L
        if (engineHandle > 0L) return engineHandle
        val created = engineBridge.create(nativeCallback)
        if (created > 0L) {
            engineHandle = created
            engineBridge.setAtmosDecoderPreference(
                created,
                _uiState.value.atmosDecoderPreference.nativeCode,
            )
        }
        return engineHandle
    }

    private fun pushParamsIfReady(params: BinauralParams) {
        val handle = engineHandle
        if (engineBridge.isAvailable && handle > 0L) {
            pushParamsToNative(handle, params)
        }
    }

    private fun pushParamsToNative(handle: Long, params: BinauralParams) {
        val chGains8 = FloatArray(8) { idx ->
            Speaker71.fromIndex(idx)?.let { params.mixer.gainDbFor(it) } ?: 0f
        }
        val muteMask = params.mixer.muted.fold(0) { acc, sp -> acc or sp.maskBit }
        val soloIdx = params.mixer.solo?.channelIndex ?: -1
        engineBridge.setParams(
            handle = handle,
            mode = params.mode.nativeCode,
            map51 = params.surround51Mapping.nativeCode,
            bypass = params.bypass,
            muteBed = params.muteBedChannels,
            headroomDb = params.headroomDb,
            lfeGainDb = params.lfeGainDb,
            chGains8 = chGains8,
            muteMask = muteMask,
            soloIdx = soloIdx,
            bassBoostDb = params.bassBoostDb,
        )
    }

    private fun pushTestSourceToNative(handle: Long, state: BinauralUiState) {
        engineBridge.setTestSource(
            handle = handle,
            patternId = state.activePattern.nativeCode,
            trajectoryId = state.movingObjectTrajectory.nativeCode,
            speed = state.movingObjectSpeed,
            toneIdx = state.movingObjectToneIndex,
            manualX = state.manualObjectPoint.x,
            manualY = state.manualObjectPoint.y,
        )
    }

    private fun handleNativeTelemetry(scalars: FloatArray, packedObjects: ByteArray?) {
        if (released) return
        val currentMode = _uiState.value.roomViewMode
        val decoded = BinauralTelemetryDecoder.decodeTelemetry(scalars, packedObjects, currentMode)
        _uiState.update { state ->
            val updatedLyrics = BinauralMetadataHelper.updateLyricsActiveLine(
                state.sharedMedia.lyrics,
                decoded.positionMs,
            )
            val activelyPlaying = decoded.isPlaying && !decoded.isPaused
            val effectiveMuteBed = if (state.canMuteBed) decoded.telemetry.muteBedActive else false
            state.copy(
                telemetry = decoded.telemetry,
                positionMs = decoded.positionMs,
                durationMs = if (decoded.durationMs > 0L) decoded.durationMs else state.durationMs,
                isPlaying = activelyPlaying,
                isPaused = decoded.isPaused,
                muteBedChannels = effectiveMuteBed,
                sharedMedia = state.sharedMedia.copy(lyrics = updatedLyrics),
            )
        }
    }

    private fun handleNativeEvent(
        kind: Int,
        a: Long,
        b: Long,
        text: String?,
        payload: ByteArray?,
    ) {
        if (released) return
        when (kind) {
            NativeBinauralEngine.EV_STATE -> {
                val ev = BinauralTelemetryDecoder.decodeStateEvent(a, b, text)
                val activelyPlaying = ev.isPlaying && !ev.isPaused
                _uiState.update { state ->
                    val nextMuteBed = if (ev.canMuteBed) ev.muteBedActive else false
                    state.copy(
                        isPlaying = activelyPlaying,
                        isPaused = ev.isPaused,
                        canMuteBed = ev.canMuteBed,
                        isAtmosStream = ev.isAtmosStream,
                        muteBedChannels = nextMuteBed,
                        params = state.params.copy(muteBedChannels = nextMuteBed),
                        durationMs = if (ev.durationMs > 0L) ev.durationMs else state.durationMs,
                    )
                }
                if (activelyPlaying || ev.isPaused) {
                    syncServiceNotification(isPlaying = activelyPlaying)
                }
            }
            NativeBinauralEngine.EV_PACK_LOADED -> {
                val ev = BinauralTelemetryDecoder.decodePackLoadedEvent(a, b, text)
                _uiState.update { state ->
                    val updatedPresets = state.presets.map { info ->
                        if (info.id == ev.packId) {
                            info.copy(
                                sampleRate = if (ev.sampleRate > 0) ev.sampleRate else info.sampleRate,
                                originalSampleRate = if (ev.originalSampleRate > 0) ev.originalSampleRate else info.originalSampleRate,
                                layout = ev.layout,
                                impulseLength = if (ev.impulseLength > 0) ev.impulseLength else info.impulseLength,
                            )
                        } else {
                            info
                        }
                    }
                    val matchedName = updatedPresets.firstOrNull { it.id == ev.packId }?.name
                        ?: state.activePresetName
                    state.copy(
                        presets = updatedPresets,
                        selectedPresetId = ev.packId.ifBlank { state.selectedPresetId },
                        activePresetName = matchedName,
                        isLoadingPack = false,
                    )
                }
            }
            NativeBinauralEngine.EV_SELF_CHECK -> {
                val report = BinauralTelemetryDecoder.decodeSelfCheck(a, b, text, payload)
                _uiState.update { it.copy(selfCheckReport = report) }
            }
            NativeBinauralEngine.EV_TRACK_INFO -> {
                val info = BinauralTelemetryDecoder.decodeTrackInfo(a, b, text, payload)
                android.util.Log.i(
                    "BinauralCtrl",
                    "EV_TRACK_INFO codec=${info.codecLabel} decoder=${info.decoderName} ch=${info.channelCount} sr=${info.sampleRate} dolby=${info.dolbyStatus} atmos=${info.isDolbyAtmosJoc} canMuteBed=${info.canMuteBed}",
                )
                var paramsToPush: BinauralParams? = null
                _uiState.update { state ->
                    val existing = state.loadedSong
                    val isInitialTrackLoad = existing == null ||
                        existing.decoderName == null ||
                        existing.trackIndex != info.selectedTrackIndex
                    val updatedSong = (existing ?: LoadedSongInfo(
                        uriString = currentSongUri.orEmpty(),
                        title = state.sharedMedia.title.ifBlank { "Audio Track" },
                        artist = state.sharedMedia.artist,
                        album = state.sharedMedia.album,
                        displayName = state.sharedMedia.title.ifBlank { "Audio Track" },
                        containerExt = "",
                        codecLabel = info.codecLabel,
                        sampleRate = info.sampleRate,
                        channelCount = info.channelCount,
                        durationMs = state.durationMs,
                        trackIndex = info.selectedTrackIndex,
                    )).copy(
                        codecLabel = info.codecLabel.ifBlank { existing?.codecLabel.orEmpty() },
                        decoderName = info.decoderName ?: existing?.decoderName,
                        sampleRate = if (info.sampleRate > 0) info.sampleRate else existing?.sampleRate ?: 48_000,
                        channelCount = if (info.channelCount > 0) info.channelCount else existing?.channelCount ?: 2,
                        trackIndex = info.selectedTrackIndex,
                        availableTracks = info.availableTracks.ifEmpty { existing?.availableTracks.orEmpty() },
                        dolbyStatus = info.dolbyStatus,
                        isDolbyAtmosJoc = info.isDolbyAtmosJoc,
                        canMuteBed = info.canMuteBed,
                    )

                    val nextMuteBed = if (info.canMuteBed) state.muteBedChannels else false
                    val nextParams = if (isInitialTrackLoad) {
                        val autoMode = when {
                            info.channelCount >= 5 && info.dolbyStatus != DolbyDecodeStatus.DOLBY_DOWNMIXED_TO_STEREO ->
                                SpatialMode.NATIVE_71_BINAURAL
                            else -> SpatialMode.UPMIX_71_BINAURAL
                        }
                        lastWetMode = autoMode
                        if (!state.params.bypass &&
                            (state.params.mode != autoMode || state.params.muteBedChannels != nextMuteBed)
                        ) {
                            state.params.copy(mode = autoMode, muteBedChannels = nextMuteBed).also {
                                paramsToPush = it
                            }
                        } else if (state.params.muteBedChannels != nextMuteBed) {
                            state.params.copy(muteBedChannels = nextMuteBed).also {
                                paramsToPush = it
                            }
                        } else {
                            state.params
                        }
                    } else if (state.params.muteBedChannels != nextMuteBed) {
                        state.params.copy(muteBedChannels = nextMuteBed).also {
                            paramsToPush = it
                        }
                    } else {
                        state.params
                    }

                    state.copy(
                        loadedSong = updatedSong,
                        isLoadingSong = false,
                        canMuteBed = info.canMuteBed,
                        isAtmosStream = info.isDolbyAtmosJoc,
                        muteBedChannels = nextMuteBed,
                        params = nextParams,
                    )
                }
                paramsToPush?.let { pushParamsIfReady(it) }
            }
            NativeBinauralEngine.EV_ERROR -> {
                _uiState.update {
                    it.copy(
                        isLoadingSong = false,
                        isLoadingPack = false,
                        errorMessage = text?.takeIf { msg -> msg.isNotBlank() }
                            ?: formatNativeError("Spatial engine error", a.toInt()),
                    )
                }
            }
        }
    }

    private fun startForegroundService() {
        val (title, subtitle, _) = notificationDetails()
        serviceController.start(title, subtitle, true)
        syncServiceNotification(isPlaying = true)
    }

    private fun syncServiceNotification(isPlaying: Boolean) {
        val (title, subtitle, art) = notificationDetails()
        serviceController.updateMetadata(title, subtitle, art, isPlaying)
    }

    private fun notificationDetails(): Triple<String, String, Bitmap?> {
        val state = _uiState.value
        return if (state.isFileSourceActive && state.sharedMedia.title.isNotBlank()) {
            val sub = state.sharedMedia.subtitle.ifBlank { state.activePresetName }
            Triple(state.sharedMedia.title, sub, state.sharedMedia.albumArt)
        } else {
            Triple("Spatial 7.1 / Atmos", state.activePresetName.ifBlank { "Headphone spatializer" }, null)
        }
    }

    private fun registerAudioDeviceCallback() {
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val cb = object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                    refreshHeadphoneState()
                }

                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                    refreshHeadphoneState()
                }
            }
            am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
            audioDeviceCallback = cb
        }
    }

    private fun unregisterAudioDeviceCallback() {
        val cb = audioDeviceCallback ?: return
        audioDeviceCallback = null
        runCatching {
            val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            am.unregisterAudioDeviceCallback(cb)
        }
    }

    private fun formatNativeError(prefix: String, code: Int): String = when (code) {
        NativeBinauralEngine.ERR_UNSUPPORTED -> "$prefix: unsupported audio codec or format"
        NativeBinauralEngine.ERR_DECODE -> "$prefix: audio decoder error"
        NativeBinauralEngine.ERR_IO -> "$prefix: I/O error reading source"
        NativeBinauralEngine.ERR_NOT_AVAILABLE -> "$prefix: native engine unavailable"
        else -> "$prefix (code $code)"
    }

    companion object {
        const val HEADROOM_MIN_DB = -18f
        const val HEADROOM_MAX_DB = 6f
        const val LFE_MIN_DB = -12f
        const val LFE_MAX_DB = 6f
        const val BASS_BOOST_MIN_DB = 0f
        const val BASS_BOOST_MAX_DB = 12f
        const val OBJECT_SPEED_MIN = 0.25f
        const val OBJECT_SPEED_MAX = 2.0f
        private const val PING_PULSE_DURATION_MS = 600L
        private const val PREFS_NAME = "binaural_prefs"
        private const val KEY_ATMOS_DECODER_PREFERENCE = "atmos_decoder_preference"
        private const val KEY_BASS_BOOST_DB = "bass_boost_db"

        private val SURROUND_SPEAKERS = setOf(Speaker71.SL, Speaker71.SR, Speaker71.BL, Speaker71.BR)
        private val FRONT_SPEAKERS = setOf(Speaker71.FL, Speaker71.FC, Speaker71.FR)
        private val REAR_SPEAKERS = setOf(Speaker71.BL, Speaker71.BR)

        private val HEADPHONE_DEVICE_TYPES = intArrayOf(
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )

        fun isHeadphoneOutputConnected(context: Context): Boolean {
            return runCatching {
                val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return@runCatching true
                val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                outputs.any { device -> device.type in HEADPHONE_DEVICE_TYPES }
            }.getOrDefault(true)
        }
    }
}
