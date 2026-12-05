package com.example.soundshare.ui.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.FileQueueItem
import com.example.soundshare.FileShareFragment
import com.example.soundshare.HiResAudioHelper
import com.example.soundshare.LyricsHelper
import com.example.soundshare.MainActivity
import com.example.soundshare.R
import com.example.soundshare.SettingsFragment
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundService
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.direct.DirectBridge
import com.example.soundshare.ui.direct.DirectChatMode
import com.example.soundshare.ui.direct.DirectDuplexScreen
import com.example.soundshare.ui.direct.DirectPresets
import com.example.soundshare.ui.direct.DirectReceiveScreen
import com.example.soundshare.ui.direct.DirectSendScreen
import com.example.soundshare.ui.direct.DirectViewModel
import com.example.soundshare.ui.party.PartyBridge
import com.example.soundshare.ui.party.PartyLyricTimings
import com.example.soundshare.ui.party.PartyRoute
import com.example.soundshare.ui.party.PartyTelemetryMapper
import com.example.soundshare.ui.party.PartyViewModel
import com.example.soundshare.ui.party.TrackMetadataFormatter
import com.example.soundshare.ui.party.isArtworkErrored
import com.example.soundshare.ui.settings.SettingsRepository
import com.example.soundshare.ui.settings.SettingsScreen
import com.example.soundshare.ui.settings.SettingsViewModel
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DirectChatMessage
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectQualityPreset
import com.example.soundshare.ui.state.DirectReceiveUiState
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyTransferUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.surround.ServiceSurroundBridge
import com.example.soundshare.ui.surround.SurroundScreen
import com.example.soundshare.ui.surround.SurroundViewModel
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Callback contract exposed by [MainActivity] so Compose screens and ViewModels invoke the
 * untouched audio, network, MediaProjection, and foreground-service pipelines directly.
 */
interface MainActivityActions {
    fun getDeviceIp(): String
    fun bindDiscoverySocket(socket: DatagramSocket)
    fun collectLanBroadcastTargets(lanOut: MutableList<InetAddress>, otherOut: MutableList<InetAddress>)
    fun hasLanNetwork(): Boolean
    fun getQualityPresetSpecs(): Array<IntArray>

    fun isStreamActive(): Boolean
    fun isReceiveActive(): Boolean
    fun isDuplexActive(): Boolean
    fun isFileShareActive(): Boolean

    fun startStreamingWithPreset(presetIndex: Int)
    fun stopStreaming()
    fun togglePlayPause()
    fun sendDirectChat(text: String)

    fun scanStreamHost()
    fun startReceiving(ip: String)
    fun stopReceiving()
    fun skipPrev()
    fun skipNext()

    fun scanDuplexHost()
    fun startDuplexHost()
    fun joinDuplex(ip: String)
    fun stopDuplex()
    fun toggleDuplexPlayPause()
    fun duplexSkipPrev()
    fun duplexSkipNext()
    fun sendDuplexChat(text: String)

    fun startFileShareHost()
    fun startFileShareJoinWithCode(ip: String, code6: String)
    fun stopFileShare()
    fun pickAndAddPartySongs()
    fun syncPlayPause()
    fun syncSeek(positionMs: Int)
    fun syncSkipNext()
    fun syncSkipPrev()
    fun selectPartyTrack(position: Int, item: FileQueueItem)
    fun removePartyTrack(position: Int, item: FileQueueItem)
    fun movePartyTrack(fromPos: Int, toPos: Int)
    fun setPartyStereoMode(mode: Int)
    fun savePartyCurrentTrack()
    fun downloadPartyTrack(position: Int, item: FileQueueItem)
    fun scanFileShareHost()
}

/**
 * Owns production bridges, ViewModels, merged UDP 5007/5013 nearby discovery, deep-link routing,
 * and Compose state translation for [MainActivity].
 */
class MainActivityComposeHost(
    private val activity: Activity,
    private val actions: MainActivityActions,
    private val fileShareBridge: FileShareFragment,
) : FileShareFragment.PartyStateSink {

    private val appContext: Context = activity.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(SettingsFragment.PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val settingsRepository = SettingsRepository(appContext, null)
    val settingsViewModel = SettingsViewModel(settingsRepository, ownsRepository = false)

    val surroundBridge = ServiceSurroundBridge(appContext)
    val surroundViewModel = SurroundViewModel(surroundBridge)

    private val _activeSession = MutableStateFlow<SessionBarModel?>(null)
    private val _partyState = MutableStateFlow<PartyUiState>(
        PartyUiState.JoinForm(hostIp = loadRecentIps().firstOrNull().orEmpty()),
    )
    private val _partyArt = MutableStateFlow<Bitmap?>(null)
    private val _partyArtError = MutableStateFlow(false)
    private val _partyHostName = MutableStateFlow("")
    private val _receiverMuted = MutableStateFlow(false)
    private val _receiverVolume = MutableStateFlow(readMusicStreamNormalizedVolume())

    private val allDirectPresets: List<DirectQualityPreset> = DirectPresets.fromResources(appContext)
    @Volatile
    private var filteredDirectPresets: List<DirectQualityPreset> = allDirectPresets

    // Guarded / single-writer tracking fields for incremental state mapping.
    private val rawQueueItems = mutableListOf<FileQueueItem>()
    private var lastParsedLyrics: LyricsHelper.ParsedLyrics? = null
    private var lastLyricsPositionMs: Int = 0
    private var lastTransferTrackId: String = ""
    private var lastTransferTrackName: String = ""
    private var currentTrackDurationMs: Int = 0
    private var cachedPartyHostIp: String = ""
    private var cachedPartyIsHost: Boolean = false
    private var cachedPartyCode: String = ""
    private var cachedPartyStatusText: String = appContext.getString(R.string.party_status_ready)
    private var cachedPartySynced: Boolean = false
    private var cachedPartyPeers: List<PhoneChipModel> = emptyList()
    private var cachedPartyIsPlaying: Boolean = false
    private var cachedPartyPosMs: Int = 0
    private var cachedPartyChannelMode: StereoChannelMode = StereoChannelMode.STEREO
    private var cachedPartyTransfer: PartyTransferUi? = null
    private var cachedPartyLyrics: PartyLyricsUi = PartyLyricsUi()
    private var cachedPartyTrackIndex: Int = -1
    private var currentPlayingTrackId: String = ""
    private var lastPartyQueueSignature: String = ""

    private var streamLatencyText: String = "--"
    private var streamBitrateText: String = "0 kbps"
    private var streamTotalText: String = "0 MB"
    private var streamDurationText: String = "00:00"
    private var streamTitle: String = appContext.getString(R.string.direct_stream_fallback_title)
    private var streamSubtitle: String = appContext.getString(R.string.direct_stream_fallback_subtitle)
    private var streamElapsedText: String = "00:00"
    private var streamHasArt: Boolean = false
    private var streamPaused: Boolean = false

    private var receiveLatencyText: String = "--"
    private var receiveBitrateText: String = "0 kbps"
    private var receiveTotalText: String = "0 MB"
    private var receiveDurationText: String = "00:00"
    private var receiveFormatText: String = ""
    private var receiveTitle: String = appContext.getString(R.string.direct_receive_fallback_title)
    private var receiveSubtitle: String = appContext.getString(R.string.direct_receive_fallback_subtitle)
    private var receiveElapsedText: String = "00:00"
    private var receiveHasArt: Boolean = false
    private var receivePaused: Boolean = false

    private var duplexSentText: String = "0 kbps"
    private var duplexRecvText: String = "0 kbps"
    private var duplexDurationText: String = "00:00"
    private var duplexSrText: String = "48.0 kHz"
    private var duplexPingText: String = "--"
    private var duplexChText: String = "Stereo"
    private var duplexTitle: String = appContext.getString(R.string.direct_duplex_fallback_title)
    private var duplexSubtitle: String = appContext.getString(R.string.direct_duplex_fallback_subtitle)
    private var duplexElapsedText: String = "00:00"
    private var duplexHasArt: Boolean = false
    private var duplexPaused: Boolean = false

    private val chatIdGen = AtomicLong(1L)
    private var pendingSurroundJoin: Pair<String, String>? = null
    private var stopSessionWaiters = mutableListOf<CompletableDeferred<Boolean>>()

    private val shellBridge = object : ShellBridge {
        override val activeSession: StateFlow<SessionBarModel?> = _activeSession.asStateFlow()

        override suspend fun scanNearbyHosts(): List<NearbyHostItem> =
            discoverNearbyHostsOnLan()

        override fun startPartyHost() {
            actions.startFileShareHost()
        }

        override fun joinParty(hostIp: String, code6: String) {
            saveRecentIp(hostIp)
            actions.startFileShareJoinWithCode(hostIp, code6)
        }

        override fun startSurroundHost() {
            pendingSurroundJoin = null
            surroundViewModel.onBind()
            surroundViewModel.selectHostMode(true)
            surroundViewModel.startSession()
            recomputeActiveSession()
        }

        override fun joinSurround(hostIp: String, code6: String) {
            pendingSurroundJoin = hostIp.trim() to code6.trim()
            surroundViewModel.onBind()
            surroundViewModel.selectHostMode(false)
            surroundViewModel.updateHostIpInput(hostIp)
            surroundViewModel.updateCodeInput(code6)
            val snap = surroundBridge.snapshots.value
            if (snap.hasEngine && snap.serviceMode == SurroundService.MODE_PEER &&
                snap.engineState == SurroundProtocol.STATE_IDLE
            ) {
                pendingSurroundJoin = null
                surroundViewModel.connectOrDisconnect()
            } else {
                surroundViewModel.startSession()
            }
            recomputeActiveSession()
        }

        override fun startDirectSend() {
            val presetIdx = settingsViewModel.uiState.value.defaultQualityPresetIndex
                .coerceIn(0, allDirectPresets.lastIndex)
            directViewModel.selectQualityPreset(presetIdx)
            actions.startStreamingWithPreset(presetIdx)
        }

        override fun joinDirectReceive(hostIp: String) {
            saveRecentIp(hostIp)
            directViewModel.updateReceiveHostIp(hostIp)
            actions.startReceiving(hostIp)
        }

        override fun openDirectDuplex(hostIp: String?) {
            val clean = hostIp?.trim().orEmpty()
            if (clean.isEmpty()) {
                actions.startDuplexHost()
            } else {
                saveRecentIp(clean)
                directViewModel.updateDuplexHostIp(clean)
                actions.joinDuplex(clean)
            }
        }

        override suspend fun stopActiveSession(): Boolean {
            if (!hasAnyActiveMode()) return true
            val deferred = CompletableDeferred<Boolean>()
            synchronized(stopSessionWaiters) {
                stopSessionWaiters.add(deferred)
            }
            stopAllActiveModes()
            return withTimeoutOrNull(4_000L) { deferred.await() } ?: !hasAnyActiveMode()
        }

        override fun stopActiveSessionAsync() {
            stopAllActiveModes()
        }
    }

    val shellViewModel = ShellViewModel(prefs, shellBridge)

    private val partyBridge = object : PartyBridge {
        override val uiState: StateFlow<PartyUiState> = _partyState.asStateFlow()
        override val albumArt: StateFlow<Bitmap?> = _partyArt.asStateFlow()
        override val albumArtError: StateFlow<Boolean> = _partyArtError.asStateFlow()
        override val hostName: StateFlow<String> = _partyHostName.asStateFlow()

        override fun updateJoinIp(hostIp: String) {
            _partyState.update { current ->
                if (current is PartyUiState.JoinForm) {
                    current.copy(hostIp = hostIp, errorBanner = null)
                } else {
                    current
                }
            }
        }

        override fun updateJoinCode(code6: String) {
            val cleaned = code6.filter { it.isDigit() }.take(6)
            _partyState.update { current ->
                if (current is PartyUiState.JoinForm) {
                    current.copy(code6 = cleaned, errorBanner = null)
                } else {
                    current
                }
            }
        }

        override fun joinParty(hostIp: String, code6: String) {
            val cleanIp = hostIp.trim()
            val cleanCode = code6.filter { it.isDigit() }.take(6)
            if (cleanIp.isEmpty() || cleanCode.length != 6) {
                _partyState.update { current ->
                    if (current is PartyUiState.JoinForm) {
                        current.copy(
                            errorBanner = InlineBannerModel(
                                message = appContext.getString(R.string.party_join_code_error),
                                tone = BannerTone.ERROR,
                                dismissible = true,
                            ),
                        )
                    } else {
                        current
                    }
                }
                return
            }
            saveRecentIp(cleanIp)
            actions.startFileShareJoinWithCode(cleanIp, cleanCode)
        }

        override fun cancelJoin() {
            actions.stopFileShare()
            resetPartyToJoinForm()
        }

        override fun scanForHost() {
            actions.scanFileShareHost()
        }

        override fun scanQrCode() {
            QrCodeScannerHelper.launchScan(activity) { result ->
                when (result) {
                    is QrScanResult.Success -> {
                        if (result.payload.mode == "party") {
                            shellViewModel.requestJoinParty(
                                result.payload.hostIpv4,
                                result.payload.code6,
                            )
                        } else if (result.payload.mode == "surround") {
                            shellViewModel.requestJoinSurround(
                                result.payload.hostIpv4,
                                result.payload.code6,
                            )
                        }
                    }
                    is QrScanResult.InvalidCode -> {
                        _partyState.update { current ->
                            if (current is PartyUiState.JoinForm) {
                                current.copy(
                                    errorBanner = InlineBannerModel(
                                        message = appContext.getString(R.string.qr_scan_invalid),
                                        tone = BannerTone.ERROR,
                                        dismissible = true,
                                    ),
                                )
                            } else {
                                current
                            }
                        }
                    }
                    is QrScanResult.Unavailable -> {
                        _partyState.update { current ->
                            if (current is PartyUiState.JoinForm) {
                                current.copy(
                                    errorBanner = InlineBannerModel(
                                        message = appContext.getString(R.string.qr_scan_unavailable),
                                        tone = BannerTone.WARNING,
                                        dismissible = true,
                                    ),
                                )
                            } else {
                                current
                            }
                        }
                    }
                    QrScanResult.Cancelled -> Unit
                }
            }
        }

        override fun stopParty() {
            actions.stopFileShare()
        }

        override fun pickAndAddSongs() {
            actions.pickAndAddPartySongs()
        }

        override fun playPause() {
            actions.syncPlayPause()
        }

        override fun seek(positionMs: Int) {
            actions.syncSeek(positionMs)
        }

        override fun next() {
            actions.syncSkipNext()
        }

        override fun prev() {
            actions.syncSkipPrev()
        }

        override fun selectTrack(index: Int) {
            val item = synchronized(rawQueueItems) { rawQueueItems.getOrNull(index) } ?: return
            actions.selectPartyTrack(index, item)
        }

        override fun removeTrack(index: Int) {
            val item = synchronized(rawQueueItems) { rawQueueItems.getOrNull(index) } ?: return
            actions.removePartyTrack(index, item)
        }

        override fun moveTrack(fromIndex: Int, toIndex: Int) {
            actions.movePartyTrack(fromIndex, toIndex)
        }

        override fun setChannelMode(mode: StereoChannelMode) {
            cachedPartyChannelMode = mode
            actions.setPartyStereoMode(mode.wireValue)
            publishActivePartyIfActive()
        }

        override fun toggleMute() {
            val nextMuted = !_receiverMuted.value
            _receiverMuted.value = nextMuted
            runCatching {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return@runCatching
                am.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (nextMuted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                    0,
                )
            }
            publishActivePartyIfActive()
        }

        override fun setLocalVolume(volume: Float) {
            val clamped = volume.coerceIn(0f, 1f)
            _receiverVolume.value = clamped
            if (clamped > 0f && _receiverMuted.value) {
                _receiverMuted.value = false
                runCatching {
                    val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        ?: return@runCatching
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
            }
            runCatching {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return@runCatching
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val target = (clamped * max).toInt().coerceIn(0, max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            }
            publishActivePartyIfActive()
        }

        override fun resync() {
            actions.setPartyStereoMode(cachedPartyChannelMode.wireValue)
            publishActivePartySnapshot()
        }

        override fun saveCurrentTrack() {
            actions.savePartyCurrentTrack()
        }

        override fun saveTrack(index: Int) {
            val item = synchronized(rawQueueItems) { rawQueueItems.getOrNull(index) } ?: return
            actions.downloadPartyTrack(index, item)
        }

        override fun enableOnlineLyricsAndRetry() {
            SettingsFragment.setOnlineLyricsEnabled(appContext, true)
            settingsRepository.refreshFromPlatform()
            val cur = fileShareBridge.currentTrackItem ?: return
            onLyricsLoading()
            LyricsHelper.fetchLyrics(
                appContext,
                cur,
                object : LyricsHelper.LyricsCallback {
                    override fun onLyricsLoaded(lyrics: LyricsHelper.ParsedLyrics?) {
                        onLyricsLoaded(lyrics)
                    }

                    override fun onLyricsError(message: String?) {
                        onLyricsLoaded(null)
                    }
                },
            )
        }

        override fun backToHome() {
            shellViewModel.onSystemBack()
        }
    }

    val partyViewModel = PartyViewModel(partyBridge)

    private val directBridge = object : DirectBridge {
        override fun startCasting(presetIndex: Int) {
            actions.startStreamingWithPreset(presetIndex)
        }

        override fun stopCasting() {
            actions.stopStreaming()
        }

        override fun toggleSendPlayPause() {
            actions.togglePlayPause()
        }

        override fun retryMediaProjectionConsent() {
            val presetIdx = (directViewModel.sendState.value as? DirectSendUiState.Idle)
                ?.selectedPresetIndex
                ?: DirectPresets.DEFAULT_INDEX
            actions.startStreamingWithPreset(presetIdx)
        }

        override fun scanForStreamHost() {
            actions.scanStreamHost()
        }

        override fun startReceiving(hostIp: String) {
            saveRecentIp(hostIp)
            actions.startReceiving(hostIp)
        }

        override fun stopReceiving() {
            actions.stopReceiving()
        }

        override fun toggleReceivePlayPause() {
            actions.togglePlayPause()
        }

        override fun skipReceivePrev() {
            actions.skipPrev()
        }

        override fun skipReceiveNext() {
            actions.skipNext()
        }

        override fun scanForDuplexHost() {
            actions.scanDuplexHost()
        }

        override fun startDuplexHost() {
            actions.startDuplexHost()
        }

        override fun joinDuplex(hostIp: String) {
            saveRecentIp(hostIp)
            actions.joinDuplex(hostIp)
        }

        override fun stopDuplex() {
            actions.stopDuplex()
        }

        override fun toggleDuplexPlayPause() {
            actions.toggleDuplexPlayPause()
        }

        override fun skipDuplexPrev() {
            actions.duplexSkipPrev()
        }

        override fun skipDuplexNext() {
            actions.duplexSkipNext()
        }

        override fun sendChatMessage(mode: DirectChatMode, message: String) {
            when (mode) {
                DirectChatMode.SEND, DirectChatMode.RECEIVE -> actions.sendDirectChat(message)
                DirectChatMode.DUPLEX -> actions.sendDuplexChat(message)
            }
        }
    }

    val directViewModel: DirectViewModel = DirectViewModel(directBridge)

    init {
        fileShareBridge.setPartyStateSink(this)

        val defaultPreset = settingsRepository.snapshot.value.defaultQualityPresetIndex
            .coerceIn(0, allDirectPresets.lastIndex)
        val initialRecents = loadRecentIps()
        directViewModel.updateSendState(
            DirectSendUiState.Idle(
                deviceIp = actions.getDeviceIp(),
                presets = filteredDirectPresets,
                selectedPresetIndex = defaultPreset,
            ),
        )
        directViewModel.updateReceiveState(
            DirectReceiveUiState.Idle(
                hostIpInput = initialRecents.firstOrNull().orEmpty(),
                recentIps = initialRecents,
            ),
        )
        directViewModel.updateDuplexState(
            DirectDuplexUiState.Idle(
                deviceIp = actions.getDeviceIp(),
                hostIpInput = initialRecents.firstOrNull().orEmpty(),
                recentIps = initialRecents,
            ),
        )

        scope.launch {
            surroundBridge.snapshots.collect { snap ->
                val pending = pendingSurroundJoin
                if (pending != null && snap.hasEngine &&
                    snap.serviceMode == SurroundService.MODE_PEER &&
                    snap.engineState == SurroundProtocol.STATE_IDLE
                ) {
                    pendingSurroundJoin = null
                    surroundViewModel.updateHostIpInput(pending.first)
                    surroundViewModel.updateCodeInput(pending.second)
                    surroundViewModel.connectOrDisconnect()
                }
                recomputeActiveSession()
                resolveStopWaitersIfIdle()
            }
        }
    }

    fun setSettingsChangedListener(listener: SettingsFragment.OnSettingsChangedListener?) {
        settingsRepository.setOnSettingsChangedListener(listener)
        SettingsFragment.setOnSettingsChangedListener(listener)
    }

    fun dispose() {
        fileShareBridge.setAttached(false)
        fileShareBridge.setPartyStateSink(null)
        surroundBridge.unbind()
        settingsRepository.release()
        SettingsFragment.setOnSettingsChangedListener(null)
        scope.cancel()
    }

    fun handleIntent(intent: Intent?) {
        if (intent == null) return
        val data = intent.data
        if (Intent.ACTION_VIEW == intent.action && data != null) {
            shellViewModel.handleJoinUri(data.toString())
            return
        }
        val tab = intent.getStringExtra(MainActivity.EXTRA_OPEN_TAB) ?: return
        when (tab) {
            "party" -> shellViewModel.navigateTo(AppDestination.PARTY)
            "surround" -> shellViewModel.navigateTo(AppDestination.SURROUND)
            "settings" -> shellViewModel.navigateTo(AppDestination.SETTINGS)
            "direct", "stream" -> {
                val dest = when {
                    actions.isReceiveActive() -> AppDestination.DIRECT_RECEIVE
                    actions.isDuplexActive() -> AppDestination.DIRECT_DUPLEX
                    else -> AppDestination.DIRECT_SEND
                }
                shellViewModel.navigateTo(dest)
            }
        }
    }

    fun createContentView(): ComposeView = ComposeView(activity).apply {
        setContent { this@MainActivityComposeHost.RootContent() }
    }

    @Composable
    fun RootContent() {
        val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
        val hapticEnabled = settingsState.settings.hapticFeedback
        val sendState by directViewModel.sendState.collectAsStateWithLifecycle()
        val receiveState by directViewModel.receiveState.collectAsStateWithLifecycle()
        val duplexState by directViewModel.duplexState.collectAsStateWithLifecycle()
        val partyState by partyViewModel.uiState.collectAsStateWithLifecycle()
        val partyArt by partyViewModel.albumArt.collectAsStateWithLifecycle()
        val partyArtError by partyViewModel.albumArtError.collectAsStateWithLifecycle()
        val globalMediaBar = remember(partyState, partyArt, partyArtError) {
            val active = partyState as? PartyUiState.Active ?: return@remember null
            val track = active.queue.getOrNull(active.currentTrackIndex) ?: return@remember null
            val cleaned = TrackMetadataFormatter.format(
                rawTitle = track.title,
                rawArtist = track.artist,
                rawAlbum = track.album,
            )
            val subtitle = listOfNotNull(
                cleaned.artist.takeIf { it.isNotBlank() },
                track.album.trim().takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            val artError = isArtworkErrored(partyArt, active.isAlbumArtError || partyArtError)
            GlobalMediaBarModel(
                trackId = track.id,
                title = cleaned.title,
                subtitle = subtitle,
                isPlaying = active.isPlaying,
                positionMs = active.positionMs,
                durationMs = active.durationMs,
                albumArt = partyArt,
                isAlbumArtError = artError,
                hasNext = active.queue.isNotEmpty(),
                isHost = active.isHost,
                isSynced = active.clockLocked,
                isMuted = active.isMuted,
            )
        }

        SoundShareTheme(
            themeMode = settingsState.settings.themeMode,
            ergonomics = SoundShareErgonomics(
                isLeftHanded = settingsState.settings.isLeftHanded,
                reachMode = settingsState.settings.reachMode,
            ),
        ) {
            SoundShareAppShell(
                viewModel = shellViewModel,
                mediaBar = globalMediaBar,
                hapticEnabled = hapticEnabled,
                onMediaPlayPause = partyViewModel::playPause,
                onMediaNext = partyViewModel::next,
                onMediaSeek = partyViewModel::seek,
                onMediaToggleMute = partyViewModel::toggleMute,
                onMediaResync = partyViewModel::resync,
                onMediaEndSession = partyViewModel::stopParty,
                partyContent = { onBack ->
                    PartyRoute(
                        viewModel = partyViewModel,
                        onBack = onBack,
                        hapticEnabled = hapticEnabled,
                    )
                },
                surroundContent = { onBack ->
                    SurroundScreen(
                        viewModel = surroundViewModel,
                        onBack = onBack,
                        hapticEnabled = hapticEnabled,
                    )
                },
                directSendContent = { onBack ->
                    DirectSendScreen(
                        state = sendState,
                        onBack = onBack,
                        onSelectPreset = directViewModel::selectQualityPreset,
                        onStartCasting = directViewModel::startCasting,
                        onStopCasting = directViewModel::stopCasting,
                        onTogglePlayPause = directViewModel::toggleSendPlayPause,
                        onRetryConsent = directViewModel::retrySendConsent,
                        onDismissConsentError = directViewModel::dismissSendConsentError,
                        onSendChatMessage = { msg ->
                            directViewModel.sendChatMessage(DirectChatMode.SEND, msg)
                        },
                        onOpenChat = { directViewModel.markChatRead(DirectChatMode.SEND) },
                        onBannerAction = directViewModel::triggerSendBannerAction,
                        onDismissBanner = directViewModel::dismissSendBanner,
                        hapticEnabled = hapticEnabled,
                    )
                },
                directReceiveContent = { onBack ->
                    DirectReceiveScreen(
                        state = receiveState,
                        onBack = onBack,
                        onHostIpChange = directViewModel::updateReceiveHostIp,
                        onScan = directViewModel::scanForStreamHost,
                        onConnect = directViewModel::startReceiving,
                        onLeave = directViewModel::stopReceiving,
                        onTogglePlayPause = directViewModel::toggleReceivePlayPause,
                        onSkipPrev = directViewModel::skipReceivePrev,
                        onSkipNext = directViewModel::skipReceiveNext,
                        onSendChatMessage = { msg ->
                            directViewModel.sendChatMessage(DirectChatMode.RECEIVE, msg)
                        },
                        onOpenChat = { directViewModel.markChatRead(DirectChatMode.RECEIVE) },
                        onDismissErrorBanner = directViewModel::dismissReceiveErrorBanner,
                        hapticEnabled = hapticEnabled,
                    )
                },
                directDuplexContent = { onBack ->
                    DirectDuplexScreen(
                        state = duplexState,
                        onBack = onBack,
                        onHostIpChange = directViewModel::updateDuplexHostIp,
                        onScan = directViewModel::scanForDuplexHost,
                        onHost = directViewModel::startDuplexHost,
                        onJoin = directViewModel::joinDuplex,
                        onLeave = directViewModel::stopDuplex,
                        onTogglePlayPause = directViewModel::toggleDuplexPlayPause,
                        onSkipPrev = directViewModel::skipDuplexPrev,
                        onSkipNext = directViewModel::skipDuplexNext,
                        onSendChatMessage = { msg ->
                            directViewModel.sendChatMessage(DirectChatMode.DUPLEX, msg)
                        },
                        onOpenChat = { directViewModel.markChatRead(DirectChatMode.DUPLEX) },
                        onDismissErrorBanner = directViewModel::dismissDuplexErrorBanner,
                        hapticEnabled = hapticEnabled,
                    )
                },
                settingsContent = { onBack, _ ->
                    val currentActiveSession by _activeSession.collectAsStateWithLifecycle()
                    val visibleActiveSession = if (
                        globalMediaBar != null &&
                        currentActiveSession?.mode == ActiveMode.PARTY
                    ) {
                        null
                    } else {
                        currentActiveSession
                    }
                    SettingsScreen(
                        viewModel = settingsViewModel,
                        onBack = onBack,
                        activeSession = visibleActiveSession,
                        onOpenSession = shellViewModel::openActiveSession,
                        onStopSession = shellViewModel::stopActiveSessionFromBar,
                    )
                },
            )
        }
    }

    // =========================================================================
    // MainActivity Direct / System Callbacks
    // =========================================================================

    fun onDeviceIpChanged(ip: String) {
        val clean = ip.ifBlank { "" }
        cachedPartyHostIp = if (cachedPartyIsHost && clean.isNotBlank()) clean else cachedPartyHostIp
        val curSend = directViewModel.sendState.value
        when (curSend) {
            is DirectSendUiState.Idle -> directViewModel.updateSendState(curSend.copy(deviceIp = clean))
            is DirectSendUiState.Live -> directViewModel.updateSendState(curSend.copy(deviceIp = clean))
        }
        val curDuplex = directViewModel.duplexState.value
        if (curDuplex is DirectDuplexUiState.Idle) {
            directViewModel.updateDuplexState(curDuplex.copy(deviceIp = clean))
        }
        publishActivePartyIfActive()
        recomputeActiveSession()
    }

    fun onCapabilitiesDetected(caps: HiResAudioHelper.Capabilities?) {
        if (caps == null) return
        val specs = actions.getQualityPresetSpecs()
        val filtered = mutableListOf<DirectQualityPreset>()
        for (i in specs.indices) {
            val preset = specs[i]
            val sr = preset[0]
            val ch = preset[1]
            val bps = preset[3]
            val comp = if (preset.size > 4) preset[4] else 0
            val isFloatFlag = if (preset.size > 5) preset[5] else 0
            var supported = true
            if (sr == 96000 && !caps.supports96kHz) supported = false
            if (sr == 192000 && !caps.supports192kHz) supported = false
            if (bps == 24 && !caps.supports24bit) supported = false
            if (bps == 32 && !caps.supports32bit && !(isFloatFlag == 1 && caps.supportsFloat)) {
                supported = false
            }
            if (isFloatFlag == 1 && !caps.supportsFloat) supported = false
            if (comp == 1 && (!caps.supportsFlacEncode || !caps.supportsFlacDecode)) supported = false
            if (supported && i < allDirectPresets.size) {
                val rawBps = sr.toLong() * ch * bps
                val suffix = if (comp == 1) {
                    String.format(Locale.US, " (~%.1f Mbps)", rawBps * 0.55 / 1_000_000.0)
                } else {
                    String.format(Locale.US, " (%.1f Mbps)", rawBps / 1_000_000.0)
                }
                val base = allDirectPresets[i]
                filtered.add(base.copy(detail = base.detail + suffix))
            }
        }
        if (filtered.isNotEmpty()) {
            filteredDirectPresets = filtered
            val cur = directViewModel.sendState.value
            if (cur is DirectSendUiState.Idle) {
                val keepIdx = if (filtered.any { it.index == cur.selectedPresetIndex }) {
                    cur.selectedPresetIndex
                } else {
                    filtered.firstOrNull { it.index == DirectPresets.DEFAULT_INDEX }?.index
                        ?: filtered.first().index
                }
                directViewModel.updateSendState(
                    cur.copy(presets = filtered, selectedPresetIndex = keepIdx),
                )
            }
        }
    }

    fun onStatusChanged(msg: String) {
        val isPermissionOrStartError =
            msg.contains("denied", ignoreCase = true) ||
                msg.contains("failed", ignoreCase = true) ||
                msg.contains("blocked", ignoreCase = true) ||
                msg.contains("Another ", ignoreCase = true) ||
                msg.contains("Could not start", ignoreCase = true) ||
                msg.contains("Audio permission", ignoreCase = true)
        if (actions.isStreamActive()) {
            val cur = directViewModel.sendState.value
            if (cur is DirectSendUiState.Live) {
                directViewModel.updateSendState(cur.copy(connectionStatus = msg))
            }
        } else if (isPermissionOrStartError) {
            val cur = directViewModel.sendState.value
            if (cur is DirectSendUiState.Idle &&
                shellViewModel.activeDestination.value == AppDestination.DIRECT_SEND
            ) {
                directViewModel.updateSendState(
                    cur.copy(
                        consentError = InlineBannerModel(
                            message = msg,
                            tone = BannerTone.ERROR,
                            actionLabel = appContext.getString(R.string.direct_retry_permission),
                            dismissible = true,
                        ),
                    ),
                )
            }
        }

        if (actions.isReceiveActive()) {
            val cur = directViewModel.receiveState.value
            if (cur is DirectReceiveUiState.Live) {
                directViewModel.updateReceiveState(cur.copy(connectionStatus = msg))
            }
        } else if (msg.startsWith("Stopped:", ignoreCase = true) ||
            msg.contains("Cannot connect", ignoreCase = true) ||
            msg.contains("timed out", ignoreCase = true)
        ) {
            val cur = directViewModel.receiveState.value
            if (cur is DirectReceiveUiState.Idle) {
                directViewModel.updateReceiveState(
                    cur.copy(
                        errorBanner = InlineBannerModel(
                            message = msg,
                            tone = BannerTone.ERROR,
                            dismissible = true,
                        ),
                    ),
                )
            }
        }
        recomputeActiveSession()
    }

    fun onStreamStarted(presetLabel: String) {
        streamPaused = false
        streamLatencyText = "--"
        streamBitrateText = "0 kbps"
        streamTotalText = "0 MB"
        streamDurationText = "00:00"
        streamTitle = appContext.getString(R.string.direct_stream_fallback_title)
        streamSubtitle = appContext.getString(R.string.direct_stream_fallback_subtitle)
        streamElapsedText = "00:00"
        streamHasArt = false
        directViewModel.updateSendState(
            DirectSendUiState.Live(
                deviceIp = actions.getDeviceIp(),
                presetLabel = presetLabel,
                connectionStatus = appContext.getString(R.string.direct_status_waiting_receivers),
                receiverCount = 0,
                nowPlaying = buildStreamNowPlaying(),
                telemetry = buildStreamTelemetry(),
                chatMessages = emptyList(),
                unreadChatCount = 0,
                banners = listOf(
                    InlineBannerModel(
                        message = appContext.getString(R.string.direct_recents_hint),
                        tone = BannerTone.INFO,
                        dismissible = true,
                    ),
                ),
            ),
        )
        recomputeActiveSession()
    }

    fun onStreamReceiverCount(count: Int) {
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            val status = if (count > 0) {
                appContext.getString(R.string.direct_status_streaming_count, count)
            } else {
                appContext.getString(R.string.direct_status_waiting_receivers)
            }
            directViewModel.updateSendState(
                cur.copy(receiverCount = count, connectionStatus = status),
            )
            recomputeActiveSession()
        }
    }

    fun onStreamReset() {
        val selectedPreset = (directViewModel.sendState.value as? DirectSendUiState.Idle)
            ?.selectedPresetIndex
            ?: settingsViewModel.uiState.value.defaultQualityPresetIndex
        directViewModel.updateSendState(
            DirectSendUiState.Idle(
                deviceIp = actions.getDeviceIp(),
                presets = filteredDirectPresets,
                selectedPresetIndex = selectedPreset,
            ),
        )
        recomputeActiveSession()
        resolveStopWaitersIfIdle()
    }

    fun onStreamPlayPause(paused: Boolean) {
        streamPaused = paused
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            directViewModel.updateSendState(cur.copy(nowPlaying = buildStreamNowPlaying()))
        }
    }

    fun onStreamLatency(latencyMs: Long) {
        streamLatencyText = if (latencyMs >= 0) "$latencyMs ms" else "--"
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            directViewModel.updateSendState(cur.copy(telemetry = buildStreamTelemetry()))
        }
    }

    fun onStreamNowPlaying(title: String, subtitle: String, hasArt: Boolean) {
        if (title.isNotBlank()) streamTitle = title
        if (subtitle.isNotBlank()) streamSubtitle = subtitle
        streamHasArt = hasArt
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            directViewModel.updateSendState(cur.copy(nowPlaying = buildStreamNowPlaying()))
        }
    }

    fun onStreamElapsed(elapsed: String) {
        streamElapsedText = elapsed
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            directViewModel.updateSendState(cur.copy(nowPlaying = buildStreamNowPlaying()))
        }
    }

    fun onStreamStats(bitrate: String, total: String, duration: String) {
        streamBitrateText = bitrate
        streamTotalText = total
        streamDurationText = duration
        val cur = directViewModel.sendState.value
        if (cur is DirectSendUiState.Live) {
            directViewModel.updateSendState(cur.copy(telemetry = buildStreamTelemetry()))
        }
    }

    fun onStreamChatMessage(sender: String, text: String, isSelf: Boolean, isSystem: Boolean) {
        val cur = directViewModel.sendState.value as? DirectSendUiState.Live ?: return
        val msg = DirectChatMessage(
            id = chatIdGen.getAndIncrement(),
            sender = sender,
            text = text,
            timestamp = formatNowTime(),
            isSelf = isSelf,
            isSystem = isSystem,
        )
        val unreadInc = if (!isSelf && !isSystem) 1 else 0
        directViewModel.updateSendState(
            cur.copy(
                chatMessages = cur.chatMessages + msg,
                unreadChatCount = cur.unreadChatCount + unreadInc,
            ),
        )
    }

    fun onReceiveConnecting(hostIp: String) {
        receivePaused = false
        receiveLatencyText = "--"
        receiveBitrateText = "0 kbps"
        receiveTotalText = "0 MB"
        receiveDurationText = "00:00"
        receiveFormatText = ""
        receiveTitle = appContext.getString(R.string.direct_receive_fallback_title)
        receiveSubtitle = appContext.getString(R.string.direct_receive_fallback_subtitle)
        receiveElapsedText = "00:00"
        receiveHasArt = false
        directViewModel.updateReceiveState(
            DirectReceiveUiState.Live(
                hostIp = hostIp,
                connectionStatus = appContext.getString(R.string.direct_status_connecting_to, hostIp),
                isConnected = false,
                nowPlaying = buildReceiveNowPlaying(),
                telemetry = buildReceiveTelemetry(),
                chatMessages = emptyList(),
                unreadChatCount = 0,
            ),
        )
        recomputeActiveSession()
    }

    fun onReceiveConnected(sampleRateFormat: String, hostIp: String) {
        receiveFormatText = sampleRateFormat
        val cur = directViewModel.receiveState.value as? DirectReceiveUiState.Live
        val existingChat = cur?.chatMessages.orEmpty()
        val unread = cur?.unreadChatCount ?: 0
        directViewModel.updateReceiveState(
            DirectReceiveUiState.Live(
                hostIp = hostIp,
                connectionStatus = sampleRateFormat,
                isConnected = true,
                nowPlaying = buildReceiveNowPlaying(),
                telemetry = buildReceiveTelemetry(),
                chatMessages = existingChat,
                unreadChatCount = unread,
            ),
        )
        recomputeActiveSession()
    }

    fun onReceiveReset() {
        val recents = loadRecentIps()
        val prevIp = (directViewModel.receiveState.value as? DirectReceiveUiState.Idle)?.hostIpInput
            ?: recents.firstOrNull().orEmpty()
        directViewModel.updateReceiveState(
            DirectReceiveUiState.Idle(
                hostIpInput = prevIp,
                recentIps = recents,
            ),
        )
        recomputeActiveSession()
        resolveStopWaitersIfIdle()
    }

    fun onReceivePlayPause(paused: Boolean) {
        receivePaused = paused
        val cur = directViewModel.receiveState.value
        if (cur is DirectReceiveUiState.Live) {
            directViewModel.updateReceiveState(cur.copy(nowPlaying = buildReceiveNowPlaying()))
        }
    }

    fun onReceiveLatency(latencyMs: Long) {
        receiveLatencyText = if (latencyMs >= 0) "$latencyMs ms" else "--"
        val cur = directViewModel.receiveState.value
        if (cur is DirectReceiveUiState.Live) {
            directViewModel.updateReceiveState(cur.copy(telemetry = buildReceiveTelemetry()))
        }
    }

    fun onReceiveNowPlaying(title: String, subtitle: String, hasArt: Boolean) {
        if (title.isNotBlank()) receiveTitle = title
        if (subtitle.isNotBlank()) receiveSubtitle = subtitle
        receiveHasArt = hasArt
        val cur = directViewModel.receiveState.value
        if (cur is DirectReceiveUiState.Live) {
            directViewModel.updateReceiveState(cur.copy(nowPlaying = buildReceiveNowPlaying()))
        }
    }

    fun onReceiveElapsed(elapsed: String) {
        receiveElapsedText = elapsed
        val cur = directViewModel.receiveState.value
        if (cur is DirectReceiveUiState.Live) {
            directViewModel.updateReceiveState(cur.copy(nowPlaying = buildReceiveNowPlaying()))
        }
    }

    fun onReceiveStats(bitrate: String, total: String, duration: String) {
        receiveBitrateText = bitrate
        receiveTotalText = total
        receiveDurationText = duration
        val cur = directViewModel.receiveState.value
        if (cur is DirectReceiveUiState.Live) {
            directViewModel.updateReceiveState(cur.copy(telemetry = buildReceiveTelemetry()))
        }
    }

    fun onReceiveChatMessage(sender: String, text: String, isSelf: Boolean, isSystem: Boolean) {
        val cur = directViewModel.receiveState.value as? DirectReceiveUiState.Live ?: return
        val msg = DirectChatMessage(
            id = chatIdGen.getAndIncrement(),
            sender = sender,
            text = text,
            timestamp = formatNowTime(),
            isSelf = isSelf,
            isSystem = isSystem,
        )
        val unreadInc = if (!isSelf && !isSystem) 1 else 0
        directViewModel.updateReceiveState(
            cur.copy(
                chatMessages = cur.chatMessages + msg,
                unreadChatCount = cur.unreadChatCount + unreadInc,
            ),
        )
    }

    fun onReceiveScanResult(hostIp: String?) {
        val cur = directViewModel.receiveState.value as? DirectReceiveUiState.Idle ?: return
        if (!hostIp.isNullOrBlank()) {
            saveRecentIp(hostIp)
            directViewModel.updateReceiveState(
                cur.copy(
                    hostIpInput = hostIp,
                    recentIps = loadRecentIps(),
                    isScanning = false,
                    scanTimedOut = false,
                    errorBanner = null,
                ),
            )
        } else {
            directViewModel.updateReceiveState(
                cur.copy(isScanning = false, scanTimedOut = true),
            )
        }
    }

    fun onDuplexActiveChanged(active: Boolean, isHost: Boolean, peerIp: String) {
        if (active) {
            duplexPaused = false
            duplexSentText = "0 kbps"
            duplexRecvText = "0 kbps"
            duplexDurationText = "00:00"
            duplexSrText = "48.0 kHz"
            duplexPingText = "--"
            duplexChText = "Stereo"
            duplexTitle = appContext.getString(R.string.direct_duplex_fallback_title)
            duplexSubtitle = appContext.getString(R.string.direct_duplex_fallback_subtitle)
            duplexElapsedText = "00:00"
            duplexHasArt = false
            directViewModel.updateDuplexState(
                DirectDuplexUiState.Live(
                    isHost = isHost,
                    peerIp = peerIp.ifBlank { actions.getDeviceIp() },
                    connectionStatus = if (isHost) {
                        appContext.getString(R.string.direct_status_waiting_peer)
                    } else {
                        appContext.getString(R.string.direct_status_connecting_to, peerIp)
                    },
                    isConnected = false,
                    nowPlaying = buildDuplexNowPlaying(),
                    telemetry = buildDuplexTelemetry(),
                ),
            )
        } else {
            val recents = loadRecentIps()
            val prevIp = (directViewModel.duplexState.value as? DirectDuplexUiState.Idle)?.hostIpInput
                ?: recents.firstOrNull().orEmpty()
            directViewModel.updateDuplexState(
                DirectDuplexUiState.Idle(
                    deviceIp = actions.getDeviceIp(),
                    hostIpInput = prevIp,
                    recentIps = recents,
                ),
            )
        }
        recomputeActiveSession()
        resolveStopWaitersIfIdle()
    }

    fun onDuplexStatus(msg: String) {
        when (val cur = directViewModel.duplexState.value) {
            is DirectDuplexUiState.Live ->
                directViewModel.updateDuplexState(cur.copy(connectionStatus = msg))
            is DirectDuplexUiState.Idle -> {
                if (msg.contains("denied", ignoreCase = true) ||
                    msg.contains("failed", ignoreCase = true) ||
                    msg.contains("error", ignoreCase = true) ||
                    msg.contains("Requires", ignoreCase = true) ||
                    msg.contains("Another ", ignoreCase = true)
                ) {
                    directViewModel.updateDuplexState(
                        cur.copy(
                            errorBanner = InlineBannerModel(
                                message = msg,
                                tone = BannerTone.ERROR,
                                dismissible = true,
                            ),
                        ),
                    )
                }
            }
        }
        recomputeActiveSession()
    }

    fun onDuplexConnectionStatus(status: String, connected: Boolean) {
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        directViewModel.updateDuplexState(
            cur.copy(connectionStatus = status, isConnected = connected),
        )
        recomputeActiveSession()
    }

    fun onDuplexPlayPause(paused: Boolean) {
        duplexPaused = paused
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        directViewModel.updateDuplexState(cur.copy(nowPlaying = buildDuplexNowPlaying()))
    }

    fun onDuplexStats(
        sentKbps: String,
        recvKbps: String,
        duration: String,
        sr: String,
        ping: String,
        ch: String,
    ) {
        duplexSentText = sentKbps
        duplexRecvText = recvKbps
        duplexDurationText = duration
        duplexSrText = sr
        duplexPingText = ping
        duplexChText = ch
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        directViewModel.updateDuplexState(cur.copy(telemetry = buildDuplexTelemetry()))
    }

    fun onDuplexNowPlaying(title: String, subtitle: String, hasArt: Boolean) {
        if (title.isNotBlank()) duplexTitle = title
        if (subtitle.isNotBlank()) duplexSubtitle = subtitle
        duplexHasArt = hasArt
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        directViewModel.updateDuplexState(cur.copy(nowPlaying = buildDuplexNowPlaying()))
    }

    fun onDuplexElapsed(elapsed: String) {
        duplexElapsedText = elapsed
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        directViewModel.updateDuplexState(cur.copy(nowPlaying = buildDuplexNowPlaying()))
    }

    fun onDuplexChatMessage(sender: String, text: String, isSelf: Boolean, isSystem: Boolean) {
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Live ?: return
        val msg = DirectChatMessage(
            id = chatIdGen.getAndIncrement(),
            sender = sender,
            text = text,
            timestamp = formatNowTime(),
            isSelf = isSelf,
            isSystem = isSystem,
        )
        val unreadInc = if (!isSelf && !isSystem) 1 else 0
        directViewModel.updateDuplexState(
            cur.copy(
                chatMessages = cur.chatMessages + msg,
                unreadChatCount = cur.unreadChatCount + unreadInc,
            ),
        )
    }

    fun onDuplexScanResult(hostIp: String?) {
        val cur = directViewModel.duplexState.value as? DirectDuplexUiState.Idle ?: return
        if (!hostIp.isNullOrBlank()) {
            saveRecentIp(hostIp)
            directViewModel.updateDuplexState(
                cur.copy(
                    hostIpInput = hostIp,
                    recentIps = loadRecentIps(),
                    isScanning = false,
                    scanTimedOut = false,
                    errorBanner = null,
                ),
            )
        } else {
            directViewModel.updateDuplexState(
                cur.copy(isScanning = false, scanTimedOut = true),
            )
        }
    }

    // =========================================================================
    // FileShareFragment.PartyStateSink (Party Mode Bridge)
    // =========================================================================

    override fun onDeviceIp(ip: String) {
        if (cachedPartyIsHost && ip.isNotBlank()) {
            cachedPartyHostIp = ip
            publishActivePartyIfActive()
        }
    }

    override fun onPairingCode(code: String?) {
        cachedPartyCode = code?.filter { it.isDigit() }?.take(6).orEmpty()
        publishActivePartyIfActive()
    }

    override fun onSessionInfo(isHost: Boolean, hostIp: String?) {
        cachedPartyIsHost = isHost
        cachedPartyHostIp = hostIp?.takeIf { it.isNotBlank() } ?: if (isHost) actions.getDeviceIp() else ""
        if (!isHost && !hostIp.isNullOrBlank()) {
            _partyHostName.value = hostIp
        }
        publishActivePartyIfActive()
    }

    override fun onSyncStatus(synced: Boolean, peerCount: Int, isHost: Boolean) {
        cachedPartySynced = synced
        cachedPartyPeers = if (peerCount <= 0) {
            emptyList()
        } else {
            (0 until peerCount).map { idx ->
                PhoneChipModel(
                    id = idx + 1,
                    name = appContext.getString(R.string.party_peer_numbered, idx + 1),
                    status = if (synced) LedStatus.LIVE else LedStatus.WARNING,
                    roleLabel = null,
                    canRemove = false,
                )
            }
        }
        publishActivePartyIfActive()
        recomputeActiveSession()
    }

    override fun onStatus(status: String) {
        cachedPartyStatusText = status
        when (val cur = _partyState.value) {
            is PartyUiState.JoinForm -> {
                val isError = status.contains("failed", ignoreCase = true) ||
                    status.contains("rejected", ignoreCase = true) ||
                    status.contains("wrong", ignoreCase = true) ||
                    status.contains("No host found", ignoreCase = true)
                _partyState.value = cur.copy(
                    errorBanner = if (isError) {
                        InlineBannerModel(message = status, tone = BannerTone.ERROR, dismissible = true)
                    } else {
                        cur.errorBanner
                    },
                )
            }
            is PartyUiState.Active -> publishActivePartyIfActive()
            is PartyUiState.Ended -> Unit
        }
        recomputeActiveSession()
    }

    override fun onPeerIp(ip: String) {
        _partyState.update { cur ->
            if (cur is PartyUiState.JoinForm) cur.copy(hostIp = ip) else cur
        }
    }

    override fun onScanResult(hostIp: String?) {
        if (!hostIp.isNullOrBlank()) {
            saveRecentIp(hostIp)
        }
        _partyState.update { cur ->
            if (cur is PartyUiState.JoinForm) {
                if (!hostIp.isNullOrBlank()) {
                    cur.copy(hostIp = hostIp, errorBanner = null)
                } else {
                    cur.copy(
                        errorBanner = InlineBannerModel(
                            message = appContext.getString(R.string.party_scan_none_found),
                            tone = BannerTone.INFO,
                            dismissible = true,
                        ),
                    )
                }
            } else {
                cur
            }
        }
    }

    override fun onQueueUpdated(items: List<FileQueueItem>, currentPlayingIndex: Int) {
        val signature = buildQueueSignature(items, currentPlayingIndex)
        if (signature == lastPartyQueueSignature && _partyState.value is PartyUiState.Active) {
            return
        }
        lastPartyQueueSignature = signature
        synchronized(rawQueueItems) {
            rawQueueItems.clear()
            rawQueueItems.addAll(items)
        }
        cachedPartyTrackIndex = currentPlayingIndex
        publishActivePartyIfActive()
    }

    override fun onQueueMovedLocally(fromPosition: Int, toPosition: Int) {
        synchronized(rawQueueItems) {
            if (fromPosition in rawQueueItems.indices && toPosition in rawQueueItems.indices) {
                val moved = rawQueueItems.removeAt(fromPosition)
                rawQueueItems.add(toPosition, moved)
            }
        }
        lastPartyQueueSignature = ""
        publishActivePartyIfActive()
    }

    override fun onConnectedUiShown() {
        cachedPartyTransfer = null
        cachedPartyLyrics = PartyLyricsUi()
        publishActivePartySnapshot()
        recomputeActiveSession()
    }

    override fun onTransferProgressVisible(show: Boolean) {
        if (!show) {
            cachedPartyTransfer = null
            publishActivePartyIfActive()
        }
    }

    override fun onTransferProgress(percent: Int, speed: String) {
        lastTransferTrackName = speed.removePrefix("Receiving ").ifBlank {
            appContext.getString(R.string.party_transfer_fallback_name)
        }
        cachedPartyTransfer = PartyTransferUi(
            trackId = lastTransferTrackId,
            trackName = lastTransferTrackName,
            percent = percent.coerceIn(0, 100),
            complete = false,
        )
        publishActivePartyIfActive()
    }

    override fun onTransferComplete() {
        cachedPartyTransfer = PartyTransferUi(
            trackId = lastTransferTrackId,
            trackName = lastTransferTrackName,
            percent = 100,
            complete = true,
        )
        publishActivePartyIfActive()
    }

    override fun onPlaybackControlsVisible(show: Boolean) {
        publishActivePartyIfActive()
    }

    override fun onPlaybackUpdated(positionMs: Int, durationMs: Int, isPlaying: Boolean) {
        cachedPartyPosMs = positionMs
        if (durationMs > 0) {
            currentTrackDurationMs = durationMs
        }
        cachedPartyIsPlaying = isPlaying
        lastLyricsPositionMs = positionMs
        lastParsedLyrics?.let { parsed ->
            val activeIdx = parsed.getActiveLineIndex(positionMs.toLong())
            val activeText = cachedPartyLyrics.lines.getOrNull(activeIdx)
                ?: parsed.getActiveLineText(positionMs.toLong())
            cachedPartyLyrics = cachedPartyLyrics.copy(
                activeLineIndex = activeIdx,
                activeLineText = activeText,
            )
        }
        publishActivePartyIfActive()
    }

    override fun onCurrentTrackItem(item: FileQueueItem?) {
        if (item != null) {
            val changed = item.id != currentPlayingTrackId
            currentPlayingTrackId = item.id
            lastTransferTrackId = item.id
            currentTrackDurationMs = item.durationMs.coerceAtLeast(0)
            if (changed) {
                cachedPartyPosMs = 0
                lastLyricsPositionMs = 0
                lastParsedLyrics = null
                cachedPartyLyrics = PartyLyricsUi(visible = cachedPartyLyrics.visible)
            }
        }
    }

    override fun onCurrentPlayingTrack(
        index: Int,
        fileName: String?,
        artist: String?,
        album: String?,
        formatDesc: String?,
        albumArt: Bitmap?,
        durationMs: Int,
    ) {
        val indexChanged = index != cachedPartyTrackIndex
        cachedPartyTrackIndex = index
        currentTrackDurationMs = durationMs.coerceAtLeast(0)
        if (indexChanged) {
            cachedPartyPosMs = 0
            lastLyricsPositionMs = 0
        }
        val artErrored = albumArt != null && (albumArt.isRecycled || albumArt.width <= 0 || albumArt.height <= 0)
        _partyArtError.value = artErrored
        _partyArt.value = if (artErrored) null else albumArt
        publishActivePartyIfActive()
        recomputeActiveSession()
    }

    override fun onPlaybackTitle(title: String?) {
        publishActivePartyIfActive()
    }

    override fun onPlayPauseIcon(isPlaying: Boolean) {
        cachedPartyIsPlaying = isPlaying
        publishActivePartyIfActive()
    }

    override fun onLyricsLoaded(lyrics: LyricsHelper.ParsedLyrics?) {
        lastParsedLyrics = lyrics
        cachedPartyLyrics = if (lyrics == null) {
            PartyLyricsUi(visible = cachedPartyLyrics.visible)
        } else {
            val built = PartyLyricTimings.build(lyrics.lines, currentTrackDurationMs.toLong())
            val activeIdx = lyrics.getActiveLineIndex(lastLyricsPositionMs.toLong())
            val activeText = built.cleanLines.getOrNull(activeIdx)
                ?: PartyLyricTimings.stripEnhancedTags(lyrics.getActiveLineText(lastLyricsPositionMs.toLong()))
            PartyLyricsUi(
                visible = cachedPartyLyrics.visible,
                optInRequired = false,
                loading = false,
                isSynced = lyrics.isSynced,
                source = lyrics.source,
                lines = built.cleanLines,
                activeLineIndex = activeIdx,
                activeLineText = activeText,
                plainText = lyrics.plainText,
                lineStartMs = built.lineStartMs,
                lineEndMs = built.lineEndMs,
                lineWords = built.lineWords,
            )
        }
        publishActivePartyIfActive()
    }

    override fun onLyricsLoading() {
        lastParsedLyrics = null
        cachedPartyLyrics = PartyLyricsUi(
            visible = cachedPartyLyrics.visible,
            loading = true,
        )
        publishActivePartyIfActive()
    }

    override fun onLyricsOptInPrompt() {
        lastParsedLyrics = null
        cachedPartyLyrics = PartyLyricsUi(
            visible = true,
            optInRequired = true,
            loading = false,
        )
        publishActivePartyIfActive()
    }

    override fun onResetUi() {
        currentPlayingTrackId = ""
        resetPartyToJoinForm()
        recomputeActiveSession()
        resolveStopWaitersIfIdle()
    }

    // =========================================================================
    // Internal Helpers
    // =========================================================================

    private fun resetPartyToJoinForm() {
        synchronized(rawQueueItems) { rawQueueItems.clear() }
        lastPartyQueueSignature = ""
        lastParsedLyrics = null
        cachedPartyCode = ""
        cachedPartyIsHost = false
        cachedPartyHostIp = ""
        cachedPartySynced = false
        cachedPartyPeers = emptyList()
        cachedPartyTrackIndex = -1
        cachedPartyPosMs = 0
        currentTrackDurationMs = 0
        cachedPartyIsPlaying = false
        cachedPartyTransfer = null
        cachedPartyLyrics = PartyLyricsUi()
        _partyArt.value = null
        _partyHostName.value = ""
        if (_receiverMuted.value) {
            runCatching {
                val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    ?: return@runCatching
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
        _receiverMuted.value = false
        _receiverVolume.value = readMusicStreamNormalizedVolume()
        _partyState.value = PartyUiState.JoinForm(
            hostIp = loadRecentIps().firstOrNull().orEmpty(),
        )
    }

    private fun readMusicStreamNormalizedVolume(): Float = runCatching {
        val am = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return@runCatching 1f
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        cur.toFloat() / max.toFloat()
    }.getOrDefault(1f)

    private fun publishActivePartyIfActive() {
        if (_partyState.value is PartyUiState.Active || actions.isFileShareActive()) {
            publishActivePartySnapshot()
        }
    }

    private fun publishActivePartySnapshot() {
        val queueUi: List<PartyTrackUi> = synchronized(rawQueueItems) {
            rawQueueItems.map { item ->
                val cleaned = TrackMetadataFormatter.format(
                    rawTitle = item.fileName,
                    rawArtist = item.artist,
                    rawAlbum = item.album,
                )
                PartyTrackUi(
                    id = item.id,
                    title = cleaned.title,
                    artist = cleaned.artist,
                    album = item.album,
                    durationMs = item.durationMs,
                    durationText = FsProtocol.formatDuration(item.durationMs),
                    formatDesc = item.formatDesc,
                    ready = item.isReady,
                    canSave = item.isReady,
                )
            }
        }
        val activeTrack = queueUi.getOrNull(cachedPartyTrackIndex)
        val duration = (activeTrack?.durationMs ?: currentTrackDurationMs).coerceAtLeast(0)
        _partyState.value = PartyUiState.Active(
            isHost = cachedPartyIsHost,
            hostIp = cachedPartyHostIp,
            pairingCode = cachedPartyCode,
            statusText = cachedPartyStatusText,
            clockLocked = cachedPartySynced,
            peers = cachedPartyPeers,
            queue = queueUi,
            currentTrackIndex = cachedPartyTrackIndex,
            isPlaying = cachedPartyIsPlaying,
            positionMs = cachedPartyPosMs.coerceAtMost(duration.coerceAtLeast(1)),
            durationMs = duration,
            channelMode = cachedPartyChannelMode,
            isMuted = _receiverMuted.value,
            localVolume = _receiverVolume.value,
            localTransfer = cachedPartyTransfer,
            lyrics = cachedPartyLyrics,
            telemetry = null,
            errorBanner = null,
            statusBanner = null,
        )
    }

    private fun buildStreamNowPlaying(): DirectNowPlaying = DirectNowPlaying(
        title = streamTitle,
        subtitle = streamSubtitle,
        elapsedText = streamElapsedText,
        isLive = actions.isStreamActive(),
        isPaused = streamPaused,
        hasAlbumArt = streamHasArt,
    )

    private fun buildStreamTelemetry(): TelemetrySummary = TelemetrySummary(
        headline = "$streamBitrateText · $streamLatencyText",
        metrics = listOf(
            TelemetryMetric(appContext.getString(R.string.direct_metric_bitrate), streamBitrateText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_latency), streamLatencyText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_transferred), streamTotalText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_elapsed), streamDurationText),
        ),
    )

    private fun buildReceiveNowPlaying(): DirectNowPlaying = DirectNowPlaying(
        title = receiveTitle,
        subtitle = receiveSubtitle,
        elapsedText = receiveElapsedText,
        isLive = actions.isReceiveActive(),
        isPaused = receivePaused,
        hasAlbumArt = receiveHasArt,
    )

    private fun buildReceiveTelemetry(): TelemetrySummary = TelemetrySummary(
        headline = "$receiveBitrateText · $receiveLatencyText",
        metrics = listOf(
            TelemetryMetric(appContext.getString(R.string.direct_metric_bitrate), receiveBitrateText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_latency), receiveLatencyText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_transferred), receiveTotalText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_elapsed), receiveDurationText),
        ),
    )

    private fun buildDuplexNowPlaying(): DirectNowPlaying = DirectNowPlaying(
        title = duplexTitle,
        subtitle = duplexSubtitle,
        elapsedText = duplexElapsedText,
        isLive = actions.isDuplexActive(),
        isPaused = duplexPaused,
        hasAlbumArt = duplexHasArt,
    )

    private fun buildDuplexTelemetry(): TelemetrySummary = TelemetrySummary(
        headline = "↑ $duplexSentText · ↓ $duplexRecvText · $duplexPingText",
        metrics = listOf(
            TelemetryMetric(appContext.getString(R.string.direct_metric_sent), duplexSentText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_received), duplexRecvText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_latency), duplexPingText),
            TelemetryMetric(appContext.getString(R.string.direct_metric_format), "$duplexSrText · $duplexChText"),
            TelemetryMetric(appContext.getString(R.string.direct_metric_elapsed), duplexDurationText),
        ),
    )

    private fun hasAnyActiveMode(): Boolean =
        actions.isFileShareActive() ||
            actions.isStreamActive() ||
            actions.isReceiveActive() ||
            actions.isDuplexActive() ||
            SurroundService.isActive()

    private fun stopAllActiveModes() {
        if (actions.isFileShareActive()) actions.stopFileShare()
        if (actions.isStreamActive()) actions.stopStreaming()
        if (actions.isReceiveActive()) actions.stopReceiving()
        if (actions.isDuplexActive()) actions.stopDuplex()
        if (SurroundService.isActive()) surroundViewModel.stopSession()
        recomputeActiveSession()
        resolveStopWaitersIfIdle()
    }

    private fun resolveStopWaitersIfIdle() {
        if (!hasAnyActiveMode()) {
            val completed = synchronized(stopSessionWaiters) {
                if (stopSessionWaiters.isEmpty()) return
                stopSessionWaiters.toList().also { stopSessionWaiters.clear() }
            }
            completed.forEach { it.complete(true) }
        }
    }

    private fun recomputeActiveSession() {
        val snap = surroundBridge.snapshots.value
        val next: SessionBarModel? = when {
            actions.isFileShareActive() || _partyState.value is PartyUiState.Active -> {
                val active = _partyState.value as? PartyUiState.Active
                val track = active?.queue?.getOrNull(active.currentTrackIndex)
                SessionBarModel(
                    mode = ActiveMode.PARTY,
                    title = track?.title ?: appContext.getString(R.string.mode_party),
                    statusLine = active?.statusText ?: cachedPartyStatusText,
                    ledStatus = if (active?.clockLocked == true) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = active?.peers?.size ?: 0,
                )
            }
            SurroundService.isActive() || (snap.hasEngine && snap.phase != SurroundUi.PHASE_IDLE) -> {
                val isHost = snap.serviceMode == SurroundService.MODE_HOST
                val peerConnected = snap.engineState == SurroundProtocol.STATE_CONNECTED ||
                    snap.engineState == SurroundProtocol.STATE_STREAMING ||
                    snap.engineState == SurroundProtocol.STATE_CALIBRATING
                SessionBarModel(
                    mode = ActiveMode.SURROUND,
                    title = appContext.getString(R.string.mode_surround),
                    statusLine = snap.message.ifBlank { SurroundProtocol.stateName(snap.engineState) },
                    ledStatus = when (snap.engineState) {
                        SurroundProtocol.STATE_STREAMING,
                        SurroundProtocol.STATE_HOST_STREAMING,
                        SurroundProtocol.STATE_CALIBRATING,
                        SurroundProtocol.STATE_HOST_CALIBRATING,
                        -> LedStatus.LIVE
                        SurroundProtocol.STATE_ERROR -> LedStatus.ERROR
                        else -> LedStatus.CONNECTING
                    },
                    connectedCount = if (isHost) snap.rosterIds.size else if (peerConnected) 1 else 0,
                )
            }
            actions.isStreamActive() -> {
                val live = directViewModel.sendState.value as? DirectSendUiState.Live
                SessionBarModel(
                    mode = ActiveMode.DIRECT_SEND,
                    title = appContext.getString(R.string.mode_direct_send),
                    statusLine = live?.connectionStatus ?: appContext.getString(R.string.direct_send_title),
                    ledStatus = if ((live?.receiverCount ?: 0) > 0) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = live?.receiverCount ?: 0,
                )
            }
            actions.isReceiveActive() -> {
                val live = directViewModel.receiveState.value as? DirectReceiveUiState.Live
                SessionBarModel(
                    mode = ActiveMode.DIRECT_RECEIVE,
                    title = appContext.getString(R.string.mode_direct_receive),
                    statusLine = live?.connectionStatus ?: appContext.getString(R.string.direct_receive_title),
                    ledStatus = if (live?.isConnected == true) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = if (live?.isConnected == true) 1 else 0,
                )
            }
            actions.isDuplexActive() -> {
                val live = directViewModel.duplexState.value as? DirectDuplexUiState.Live
                SessionBarModel(
                    mode = ActiveMode.DIRECT_DUPLEX,
                    title = appContext.getString(R.string.mode_direct_duplex),
                    statusLine = live?.connectionStatus ?: appContext.getString(R.string.direct_duplex_title),
                    ledStatus = if (live?.isConnected == true) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = if (live?.isConnected == true) 1 else 0,
                )
            }
            else -> null
        }
        _activeSession.value = next
    }

    /**
     * Probing both UDP 5007 (Party / Direct) and UDP 5013 (5.1 Surround) concurrently on LAN &
     * hotspot targets without starting SurroundService.
     */
    private suspend fun discoverNearbyHostsOnLan(): List<NearbyHostItem> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, NearbyHostItem>()
        val socks = mutableListOf<DatagramSocket>()
        try {
            val lanTargets = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
            val otherTargets = mutableListOf<InetAddress>()
            actions.collectLanBroadcastTargets(lanTargets, otherTargets)

            val primary = DatagramSocket().apply {
                broadcast = true
                actions.bindDiscoverySocket(this)
                soTimeout = 80
            }
            socks.add(primary)

            val secondary: DatagramSocket? = if (actions.hasLanNetwork() && otherTargets.isNotEmpty()) {
                DatagramSocket().apply {
                    broadcast = true
                    soTimeout = 80
                }.also { socks.add(it) }
            } else {
                lanTargets.addAll(otherTargets)
                null
            }

            val query5007 = "SS_DISCOVER_ALL".toByteArray(StandardCharsets.UTF_8)
            val query5013 = "SS_SURROUND_DISCOVER:1".toByteArray(StandardCharsets.UTF_8)
            val recvBuf = ByteArray(512)
            val start = android.os.SystemClock.elapsedRealtime()
            val deadline = start + 2_400L
            var rounds = 0

            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (rounds < 4 && now >= start + rounds * 600L) {
                    sendProbeBurst(primary, lanTargets, query5007, 5007)
                    sendProbeBurst(primary, lanTargets, query5013, SurroundProtocol.PORT_DISCOVERY)
                    if (secondary != null) {
                        sendProbeBurst(secondary, otherTargets, query5007, 5007)
                        sendProbeBurst(secondary, otherTargets, query5013, SurroundProtocol.PORT_DISCOVERY)
                    }
                    rounds++
                }
                for (sock in socks) {
                    val pkt = DatagramPacket(recvBuf, recvBuf.size)
                    try {
                        sock.receive(pkt)
                    } catch (_: IOException) {
                        continue
                    }
                    val reply = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                    val srcIp = pkt.address?.hostAddress.orEmpty()
                    if (srcIp.isBlank()) continue
                    parseDiscoveredReply(reply, srcIp)?.let { item ->
                        found["${item.mode.name}|${item.ip}"] = item
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            socks.forEach { sock ->
                try {
                    sock.close()
                } catch (_: Exception) {
                }
            }
        }
        found.values.toList()
    }

    private fun sendProbeBurst(
        socket: DatagramSocket,
        targets: List<InetAddress>,
        payload: ByteArray,
        port: Int,
    ) {
        for (addr in targets) {
            try {
                socket.send(DatagramPacket(payload, payload.size, addr, port))
            } catch (_: IOException) {
            }
        }
    }

    private fun parseDiscoveredReply(reply: String, srcIp: String): NearbyHostItem? = when {
        reply.startsWith("SS_HOST_FILE:") -> NearbyHostItem(
            mode = ActiveMode.PARTY,
            name = appContext.getString(R.string.mode_party),
            ip = srcIp,
            isEncrypted = true,
            pairingOpen = true,
        )
        reply.startsWith("SS_HOST_STREAM:") -> NearbyHostItem(
            mode = ActiveMode.DIRECT_SEND,
            name = appContext.getString(R.string.mode_direct_send),
            ip = srcIp,
            isEncrypted = false,
            pairingOpen = true,
        )
        reply.startsWith("SS_HOST_DUPLEX:") -> NearbyHostItem(
            mode = ActiveMode.DIRECT_DUPLEX,
            name = appContext.getString(R.string.mode_direct_duplex),
            ip = srcIp,
            isEncrypted = false,
            pairingOpen = true,
        )
        reply.startsWith("SS_SURROUND_HOST:") -> {
            // Wire format (rust/soundshare-core/src/discovery.rs):
            // SS_SURROUND_HOST:<proto_ver>:<ipv4>:<8-hex session_id>:<0|1 pairing>:<name>
            val parts = reply.split(':', limit = 6)
            if (parts.size < 6) {
                null
            } else {
                val protoVer = parts[1].toIntOrNull()
                val rawPairing = parts[4] == "1"
                val rawName = parts[5].ifBlank { appContext.getString(R.string.mode_surround) }
                val compatibility = when {
                    protoVer == null || protoVer > 1 ->
                        appContext.getString(R.string.home_incompat_too_new)
                    protoVer < 1 ->
                        appContext.getString(R.string.home_incompat_too_old)
                    else -> null
                }
                NearbyHostItem(
                    mode = ActiveMode.SURROUND,
                    name = rawName,
                    ip = srcIp,
                    isEncrypted = true,
                    pairingOpen = rawPairing && compatibility == null,
                    incompatibility = compatibility,
                )
            }
        }
        else -> null
    }

    private fun loadRecentIps(): List<String> {
        val listRaw = prefs.getString(KEY_RECENT_HOST_IPS, "").orEmpty()
        val parsed = listRaw.split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toMutableList()
        val legacySingle = prefs.getString(KEY_RECENT_HOST_IP, "").orEmpty().trim()
        if (legacySingle.isNotEmpty() && !parsed.contains(legacySingle)) {
            parsed.add(0, legacySingle)
        }
        return parsed.distinct().take(4)
    }

    private fun saveRecentIp(ip: String) {
        val clean = ip.trim()
        if (clean.isEmpty()) return
        val updated = (listOf(clean) + loadRecentIps()).distinct().take(4)
        prefs.edit()
            .putString(KEY_RECENT_HOST_IP, clean)
            .putString(KEY_RECENT_HOST_IPS, updated.joinToString(","))
            .apply()
    }

    private fun buildQueueSignature(items: List<FileQueueItem>, currentPlayingIndex: Int): String =
        buildString {
            append(currentPlayingIndex)
            append('|')
            for (item in items) {
                append(item.id)
                append(':')
                append(item.isReady)
                append(':')
                append(item.durationMs)
                append(';')
            }
        }

    private fun formatNowTime(): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())

    companion object {
        private const val KEY_RECENT_HOST_IP = "recent_host_ip"
        private const val KEY_RECENT_HOST_IPS = "recent_host_ips"
    }
}
