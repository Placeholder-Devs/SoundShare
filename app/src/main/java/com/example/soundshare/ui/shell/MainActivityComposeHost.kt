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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.FileQueueItem
import com.example.soundshare.FileShareFragment
import com.example.soundshare.HiResAudioHelper
import com.example.soundshare.LyricsHelper
import com.example.soundshare.MainActivity
import com.example.soundshare.R
import com.example.soundshare.SettingsFragment
import com.example.soundshare.binaural.BinauralController
import com.example.soundshare.binaural.BinauralService
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundService
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.binaural.BinauralScreen
import com.example.soundshare.ui.binaural.BinauralUiCallbacks
import com.example.soundshare.ui.direct.DirectBridge
import com.example.soundshare.ui.direct.DirectChatMode
import com.example.soundshare.ui.direct.DirectDuplexScreen
import com.example.soundshare.ui.direct.DirectPresets
import com.example.soundshare.ui.direct.DirectReceiveScreen
import com.example.soundshare.ui.direct.DirectSendScreen
import com.example.soundshare.ui.direct.DirectViewModel
import com.example.soundshare.ui.party.PartyBridge
import com.example.soundshare.ui.party.PartyLyricTimings
import com.example.soundshare.ui.party.PartyQueueModalSheet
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
import com.example.soundshare.ui.state.SurroundUiState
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
    val binauralController = BinauralController(appContext)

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
    private var cachedPartyPhones: List<PhoneChipModel> = emptyList()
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
    private var streamFormatText: String = ""
    private var streamTitle: String = appContext.getString(R.string.direct_stream_fallback_title)
    private var streamSubtitle: String = appContext.getString(R.string.direct_stream_fallback_subtitle)
    private var streamElapsedText: String = "00:00"
    private var streamHasArt: Boolean = false
    private var streamArt: Bitmap? = null
    private var streamDurationMs: Int = 0
    private var streamPositionMs: Int = 0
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
    private var receiveArt: Bitmap? = null
    private var receiveDurationMs: Int = 0
    private var receivePositionMs: Int = 0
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
    private var duplexArt: Bitmap? = null
    private var duplexDurationMs: Int = 0
    private var duplexPositionMs: Int = 0
    private var duplexPaused: Boolean = false

    private val chatIdGen = AtomicLong(1L)
    private var pendingSurroundJoin: Pair<String, String>? = null
    private var stopSessionWaiters = mutableListOf<CompletableDeferred<Boolean>>()

    private val shellBridge = object : ShellBridge {
        override val activeSession: StateFlow<SessionBarModel?> = _activeSession.asStateFlow()

        override suspend fun scanNearbyHosts(): List<NearbyHostItem> =
            discoverNearbyHostsOnLan()

        override fun ownDeviceIps(): Set<String> = buildSet {
            actions.getDeviceIp().trim().takeIf { it.isNotBlank() }?.let { add(it) }
            cachedPartyHostIp.trim().takeIf { cachedPartyIsHost && it.isNotBlank() }?.let { add(it) }
            runCatching {
                val ifaces = java.net.NetworkInterface.getNetworkInterfaces()
                while (ifaces != null && ifaces.hasMoreElements()) {
                    val addrs = ifaces.nextElement().inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is java.net.Inet4Address) {
                            addr.hostAddress?.trim()?.takeIf { it.isNotBlank() }?.let { add(it) }
                        }
                    }
                }
            }
        }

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

        override fun openBinaural() {
            binauralController.initialize()
            binauralController.refreshHeadphoneState()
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

        scope.launch {
            binauralController.uiState.collect {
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
        binauralController.release()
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
            "spatial", "binaural" -> {
                binauralController.initialize()
                shellViewModel.navigateTo(AppDestination.BINAURAL)
            }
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
        val surroundState by surroundViewModel.uiState.collectAsStateWithLifecycle()
        val binauralState by binauralController.uiState.collectAsStateWithLifecycle()
        val receiverMuted by _receiverMuted.collectAsStateWithLifecycle()
        val receiverVolume by _receiverVolume.collectAsStateWithLifecycle()
        val partyUndoTrack by partyViewModel.undoCandidate.collectAsStateWithLifecycle()
        var showGlobalQueueSheet by rememberSaveable { mutableStateOf(false) }

        val globalMediaBar = remember(
            partyState,
            partyArt,
            partyArtError,
            sendState,
            receiveState,
            duplexState,
            surroundState,
            binauralState,
            receiverMuted,
            receiverVolume,
        ) {
            when {
                partyState is PartyUiState.Active -> {
                    val active = partyState as PartyUiState.Active
                    val track = active.queue.getOrNull(active.currentTrackIndex)
                    if (track != null) {
                        val cleaned = TrackMetadataFormatter.format(
                            rawTitle = track.title,
                            rawArtist = track.artist,
                            rawAlbum = track.album,
                        )
                        val cleanAlbum = TrackMetadataFormatter.sanitizeAlbum(track.album)
                        val subtitle = listOfNotNull(
                            cleaned.artist.takeIf { it.isNotBlank() },
                            cleanAlbum.takeIf { it.isNotBlank() && !it.equals(cleaned.artist, ignoreCase = true) },
                        ).joinToString(" · ")
                        val artError = isArtworkErrored(partyArt, active.isAlbumArtError || partyArtError)
                        val chBadge = when (active.channelMode) {
                            StereoChannelMode.STEREO -> null
                            StereoChannelMode.LEFT -> appContext.getString(R.string.party_channel_left)
                            StereoChannelMode.RIGHT -> appContext.getString(R.string.party_channel_right)
                        }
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
                            mode = ActiveMode.PARTY,
                            artist = cleaned.artist,
                            album = cleanAlbum,
                            localVolume = active.localVolume,
                            canPlayPause = true,
                            canPrev = active.queue.isNotEmpty(),
                            canNext = active.queue.isNotEmpty(),
                            canSeek = active.durationMs > 0,
                            canSave = track.canSave && track.ready,
                            channelBadge = chBadge,
                            lyrics = active.lyrics,
                            connectedCount = active.peers.size,
                            activeSessionSummary = active.statusText,
                            hasQueue = active.queue.isNotEmpty(),
                            isLiveStream = false,
                        )
                    } else {
                        null
                    }
                }
                sendState is DirectSendUiState.Live -> {
                    val live = sendState as DirectSendUiState.Live
                    val np = live.nowPlaying
                    if (np != null) {
                        val hasListeners = live.receiverCount > 0
                        val resolved = resolveStreamMediaDisplay(
                            rawTitle = np.title,
                            rawSubtitle = np.subtitle,
                            fallbackTitle = appContext.getString(R.string.mode_direct_send),
                            fallbackStatus = appContext.getString(
                                if (hasListeners) {
                                    R.string.direct_now_playing_live
                                } else {
                                    R.string.direct_waiting_listener_short
                                },
                            ),
                        )
                        GlobalMediaBarModel(
                            trackId = "direct-send-${resolved.title}",
                            title = resolved.title,
                            subtitle = resolved.artist,
                            isPlaying = !np.isPaused,
                            positionMs = np.positionMs,
                            durationMs = np.durationMs,
                            albumArt = np.albumArt,
                            isAlbumArtError = false,
                            hasNext = false,
                            isHost = true,
                            isSynced = hasListeners,
                            isMuted = false,
                            mode = ActiveMode.DIRECT_SEND,
                            artist = resolved.artist,
                            elapsedText = np.elapsedText,
                            canPlayPause = true,
                            canPrev = false,
                            canNext = false,
                            canSeek = false,
                            connectedCount = live.receiverCount,
                            activeSessionSummary = resolved.artist,
                            isLiveStream = true,
                        )
                    } else {
                        null
                    }
                }
                receiveState is DirectReceiveUiState.Live -> {
                    val live = receiveState as DirectReceiveUiState.Live
                    val np = live.nowPlaying
                    if (np != null) {
                        val resolved = resolveStreamMediaDisplay(
                            rawTitle = np.title,
                            rawSubtitle = np.subtitle,
                            fallbackTitle = appContext.getString(R.string.mode_direct_receive),
                            fallbackStatus = appContext.getString(
                                if (live.isConnected) {
                                    R.string.direct_now_playing_live
                                } else {
                                    R.string.direct_connecting_short
                                },
                            ),
                        )
                        GlobalMediaBarModel(
                            trackId = "direct-receive-${resolved.title}",
                            title = resolved.title,
                            subtitle = resolved.artist,
                            isPlaying = !np.isPaused,
                            positionMs = np.positionMs,
                            durationMs = np.durationMs,
                            albumArt = np.albumArt,
                            isAlbumArtError = false,
                            hasNext = false,
                            isHost = false,
                            isSynced = live.isConnected,
                            isMuted = receiverMuted,
                            mode = ActiveMode.DIRECT_RECEIVE,
                            artist = resolved.artist,
                            elapsedText = np.elapsedText,
                            localVolume = receiverVolume,
                            canPlayPause = false,
                            canPrev = false,
                            canNext = false,
                            canSeek = false,
                            connectedCount = if (live.isConnected) 1 else 0,
                            activeSessionSummary = resolved.artist,
                            isLiveStream = true,
                        )
                    } else {
                        null
                    }
                }
                duplexState is DirectDuplexUiState.Live -> {
                    val live = duplexState as DirectDuplexUiState.Live
                    val np = live.nowPlaying
                    if (np != null) {
                        val resolved = resolveStreamMediaDisplay(
                            rawTitle = np.title,
                            rawSubtitle = np.subtitle,
                            fallbackTitle = appContext.getString(R.string.mode_direct_duplex),
                            fallbackStatus = appContext.getString(
                                if (live.isConnected) {
                                    R.string.direct_now_playing_live
                                } else {
                                    R.string.direct_waiting_peer_short
                                },
                            ),
                        )
                        GlobalMediaBarModel(
                            trackId = "direct-duplex-${resolved.title}",
                            title = resolved.title,
                            subtitle = resolved.artist,
                            isPlaying = !np.isPaused,
                            positionMs = np.positionMs,
                            durationMs = np.durationMs,
                            albumArt = np.albumArt,
                            isAlbumArtError = false,
                            hasNext = live.isConnected,
                            isHost = live.isHost,
                            isSynced = live.isConnected,
                            isMuted = receiverMuted,
                            mode = ActiveMode.DIRECT_DUPLEX,
                            artist = resolved.artist,
                            elapsedText = np.elapsedText,
                            localVolume = receiverVolume,
                            canPlayPause = true,
                            canPrev = live.isConnected,
                            canNext = live.isConnected,
                            canSeek = false,
                            connectedCount = if (live.isConnected) 1 else 0,
                            activeSessionSummary = resolved.artist,
                            isLiveStream = true,
                        )
                    } else {
                        null
                    }
                }
                surroundState is SurroundUiState.HostActive -> {
                    val host = surroundState as SurroundUiState.HostActive
                    if (host.trackName.isNotBlank() || host.isStreaming) {
                        val cleanedTitle = if (host.trackName.isNotBlank()) {
                            TrackMetadataFormatter.format(host.trackName).title
                        } else {
                            appContext.getString(R.string.mode_surround)
                        }
                        val activeRoles = host.slots.filter { it.isActive }.joinToString(" · ") { it.role.code }
                        val summary = activeRoles.ifBlank {
                            appContext.getString(R.string.direct_waiting_speakers_short)
                        }
                        // A file can be paused and restarted, and has a position (and a length
                        // when its container declares one); other sources are live streams.
                        val fileKnownLength = host.hasFile && host.durationMs > 0
                        GlobalMediaBarModel(
                            trackId = "surround-host-$cleanedTitle",
                            title = cleanedTitle,
                            subtitle = summary,
                            isPlaying = host.isStreaming && !host.isPaused,
                            positionMs = if (host.hasFile) host.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0,
                            durationMs = if (fileKnownLength) host.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else 0,
                            hasNext = false,
                            isHost = true,
                            isSynced = host.roster.isNotEmpty(),
                            mode = ActiveMode.SURROUND,
                            artist = summary,
                            elapsedText = host.elapsedText,
                            canPlayPause = host.hasFile,
                            canPrev = host.hasFile,
                            canNext = false,
                            canSeek = false,
                            connectedCount = host.roster.size,
                            activeSessionSummary = summary,
                            isLiveStream = !fileKnownLength,
                        )
                    } else {
                        null
                    }
                }
                surroundState is SurroundUiState.PeerActive -> {
                    val peer = surroundState as SurroundUiState.PeerActive
                    if (peer.isAuthenticated && peer.isStreaming) {
                        val roleBadge = peer.currentRole.code.takeIf { it.isNotBlank() }
                        GlobalMediaBarModel(
                            trackId = "surround-peer-${peer.currentRole.code}",
                            title = appContext.getString(R.string.mode_surround),
                            subtitle = SurroundUi.roleBadgeText(peer.currentRole.index),
                            isPlaying = true,
                            positionMs = 0,
                            durationMs = 0,
                            hasNext = false,
                            isHost = false,
                            isSynced = true,
                            isMuted = receiverMuted,
                            mode = ActiveMode.SURROUND,
                            artist = SurroundUi.roleBadgeText(peer.currentRole.index),
                            localVolume = receiverVolume,
                            canPlayPause = false,
                            canPrev = false,
                            canNext = false,
                            canSeek = false,
                            channelBadge = roleBadge,
                            connectedCount = 1,
                            activeSessionSummary = SurroundUi.roleBadgeText(peer.currentRole.index),
                            isLiveStream = true,
                        )
                    } else {
                        null
                    }
                }
                binauralState.isFileSourceActive &&
                    (binauralState.loadedSong != null || binauralState.sharedMedia.title.isNotBlank()) &&
                    (binauralState.isPlaying || binauralState.isPaused || BinauralService.isActive() || binauralState.durationMs > 0L) -> {
                    val song = binauralState.loadedSong
                    val media = binauralState.sharedMedia
                    val title = media.title.ifBlank { song?.title ?: appContext.getString(R.string.binaural_screen_title) }
                    val subtitle = media.subtitle.ifBlank {
                        listOfNotNull(
                            media.artist.takeIf { it.isNotBlank() },
                            media.album.takeIf { it.isNotBlank() && !it.equals(media.artist, ignoreCase = true) },
                        ).joinToString(" · ")
                    }
                    GlobalMediaBarModel(
                        trackId = media.trackId.ifBlank { song?.uriString ?: "binaural-$title" },
                        title = title,
                        subtitle = subtitle,
                        isPlaying = binauralState.isPlaying,
                        positionMs = binauralState.positionMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        durationMs = binauralState.durationMs.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
                        albumArt = media.albumArt,
                        isAlbumArtError = media.isAlbumArtError,
                        hasNext = false,
                        isHost = true,
                        isSynced = true,
                        isMuted = false,
                        mode = ActiveMode.BINAURAL,
                        artist = media.artist,
                        album = media.album,
                        canPlayPause = true,
                        canPrev = false,
                        canNext = false,
                        canSeek = binauralState.durationMs > 0L,
                        channelBadge = if (binauralState.isAtmosStream) "Atmos" else "7.1",
                        lyrics = media.lyrics,
                        connectedCount = 0,
                        activeSessionSummary = binauralState.activePresetName.ifBlank {
                            appContext.getString(R.string.binaural_screen_title)
                        },
                        hasQueue = false,
                        isLiveStream = false,
                    )
                }
                else -> null
            }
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
                onMediaPlayPause = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.playPause()
                        ActiveMode.SURROUND -> surroundViewModel.toggleHostPause()
                        ActiveMode.BINAURAL -> binauralController.togglePlayPause()
                        ActiveMode.DIRECT_SEND -> directViewModel.toggleSendPlayPause()
                        ActiveMode.DIRECT_RECEIVE -> directViewModel.toggleReceivePlayPause()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.toggleDuplexPlayPause()
                        else -> Unit
                    }
                },
                onMediaPrev = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.prev()
                        ActiveMode.SURROUND -> surroundViewModel.restartHostTrack()
                        ActiveMode.DIRECT_RECEIVE -> directViewModel.skipReceivePrev()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.skipDuplexPrev()
                        else -> Unit
                    }
                },
                onMediaNext = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.next()
                        ActiveMode.DIRECT_RECEIVE -> directViewModel.skipReceiveNext()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.skipDuplexNext()
                        else -> Unit
                    }
                },
                onMediaSeek = { pos ->
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.seek(pos)
                        ActiveMode.BINAURAL -> binauralController.seekToMs(pos.toLong())
                        else -> Unit
                    }
                },
                onMediaToggleMute = { partyViewModel.toggleMute() },
                onMediaSetVolume = { vol -> partyViewModel.setLocalVolume(vol) },
                onMediaResync = {
                    if (globalMediaBar?.mode == ActiveMode.PARTY) {
                        partyViewModel.resync()
                    }
                },
                onMediaEndSession = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.stopParty()
                        ActiveMode.SURROUND -> surroundViewModel.stopSession()
                        ActiveMode.BINAURAL -> binauralController.stopPlayback()
                        ActiveMode.DIRECT_SEND -> directViewModel.stopCasting()
                        ActiveMode.DIRECT_RECEIVE -> directViewModel.stopReceiving()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.stopDuplex()
                        else -> Unit
                    }
                },
                onMediaEnableOnlineLyrics = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.enableOnlineLyricsAndRetry()
                        ActiveMode.BINAURAL -> binauralController.retryOnlineLyrics()
                        else -> Unit
                    }
                },
                onMediaSaveTrack = if (globalMediaBar?.mode == ActiveMode.PARTY && globalMediaBar.canSave) {
                    { partyViewModel.saveCurrentTrack() }
                } else {
                    null
                },
                onOpenActiveMode = { shellViewModel.openActiveSession() },
                onOpenQueue = if (globalMediaBar?.mode == ActiveMode.PARTY) {
                    { showGlobalQueueSheet = true }
                } else {
                    null
                },
                onSwipeNext = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.next()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.skipDuplexNext()
                        else -> Unit
                    }
                },
                onSwipePrevious = {
                    when (globalMediaBar?.mode) {
                        ActiveMode.PARTY -> partyViewModel.prev()
                        ActiveMode.DIRECT_DUPLEX -> directViewModel.skipDuplexPrev()
                        else -> Unit
                    }
                },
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
                binauralContent = { onBack ->
                    val binauralCallbacks = remember(binauralController, onBack) {
                        BinauralUiCallbacks(
                            onBack = onBack,
                            onOpen3DRoom = binauralController::open3DRoom,
                            onClose3DRoom = binauralController::close3DRoom,
                            onOpenSettings = binauralController::openSettings,
                            onCloseSettings = binauralController::closeSettings,
                            onRefreshHeadphoneStatus = binauralController::refreshHeadphoneState,
                            onDismissError = binauralController::clearError,
                            onSelectPreset = binauralController::selectPreset,
                            onCyclePreset = binauralController::cyclePreset,
                            onToggleDryWet = binauralController::toggleWetDry,
                            onToggleMuteBed = binauralController::toggleMuteBed,
                            onPickAudioFile = { uri, name -> binauralController.openSongUri(uri, name) },
                            onClearAudioFile = binauralController::clearLocalAudio,
                            onSpeakerTap = binauralController::onSpeakerTap,
                            onSpeakerLongPress = binauralController::onSpeakerLongPress,
                            onResetSoloMute = binauralController::resetSoloMute,
                            onManualObjectPositionChange = binauralController::setManualObjectPosition,
                            onChannelGainChange = binauralController::setChannelGainDb,
                            onToggleSpeakerMute = binauralController::toggleSpeakerMute,
                            onToggleSpeakerSolo = binauralController::toggleSpeakerSolo,
                            onTriggerSpeakerPing = binauralController::triggerPing,
                            onApplyMixerPreset = binauralController::applyMixerPreset,
                            onSelectSpatialMode = binauralController::setSpatialMode,
                            onHeadroomChange = binauralController::setHeadroomDb,
                            onLfeGainChange = binauralController::setLfeGainDb,
                            onBassBoostChange = binauralController::setBassBoostDb,
                            onSetSurround51Mapping = binauralController::setSurround51Mapping,
                            onSelectAtmosDecoderPreference = binauralController::setAtmosDecoderPreference,
                            onSelectAudioTrack = binauralController::selectAudioTrack,
                            onToggleLooping = binauralController::toggleLooping,
                            onImportHrirWav = { uri, name -> binauralController.importHrirWav(uri, name) },
                            onDeletePreset = binauralController::deleteCustomPreset,
                            onRunSelfCheck = {
                                binauralController.uiState.value.selectedPresetId?.let {
                                    binauralController.selectPreset(it)
                                }
                            },
                            onSelectPattern = binauralController::selectTestPattern,
                            onSelectObjectTrajectory = { traj ->
                                val s = binauralController.uiState.value
                                binauralController.setMovingObjectConfig(
                                    traj,
                                    s.movingObjectSpeed,
                                    s.movingObjectToneIndex,
                                )
                            },
                            onObjectSpeedChange = { speed ->
                                val s = binauralController.uiState.value
                                binauralController.setMovingObjectConfig(
                                    s.movingObjectTrajectory,
                                    speed,
                                    s.movingObjectToneIndex,
                                )
                            },
                            onSelectObjectTone = { tone ->
                                val s = binauralController.uiState.value
                                binauralController.setMovingObjectConfig(
                                    s.movingObjectTrajectory,
                                    s.movingObjectSpeed,
                                    tone,
                                )
                            },
                            onToggleTapMode = binauralController::toggleTapMode,
                            onTogglePlayStop = binauralController::togglePlayStop,
                            onTogglePlayPause = binauralController::togglePlayPause,
                            onSeekToMs = binauralController::seekToMs,
                            onSelectRoomViewMode = binauralController::setRoomViewMode,
                            onSelectCameraPreset = binauralController::setRoom3DCameraPreset,
                            onResetCamera = binauralController::resetRoom3DCamera,
                            onUpdateHudOptions = binauralController::updateRoom3DHudOptions,
                        )
                    }
                    BinauralScreen(
                        state = binauralState,
                        callbacks = binauralCallbacks,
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
                        currentActiveSession?.mode == globalMediaBar.mode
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

            val activeParty = partyState as? PartyUiState.Active
            if (showGlobalQueueSheet && activeParty != null) {
                PartyQueueModalSheet(
                    queue = activeParty.queue,
                    currentTrackIndex = activeParty.currentTrackIndex,
                    isPlaying = activeParty.isPlaying,
                    undoTrack = partyUndoTrack,
                    onDismiss = { showGlobalQueueSheet = false },
                    onAddSongs = partyViewModel::pickAndAddSongs,
                    onSelectTrack = partyViewModel::selectTrack,
                    onMoveTrack = partyViewModel::moveTrack,
                    onRemoveTrack = partyViewModel::requestRemoveTrack,
                    onUndoRemove = partyViewModel::undoRemoveTrack,
                    onUndoTimeout = partyViewModel::commitPendingRemoval,
                    onSaveTrack = partyViewModel::saveTrack,
                )
            }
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
        streamFormatText = presetLabel
        streamTitle = appContext.getString(R.string.direct_stream_fallback_title)
        streamSubtitle = appContext.getString(R.string.direct_stream_fallback_subtitle)
        streamElapsedText = "00:00"
        streamHasArt = false
        streamArt = null
        streamDurationMs = 0
        streamPositionMs = 0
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
        onStreamNowPlaying(title, subtitle, null, 0, 0, hasArt)
    }

    fun onStreamNowPlaying(
        title: String,
        subtitle: String,
        albumArt: Bitmap?,
        durationMs: Int,
        positionMs: Int,
        hasArt: Boolean = albumArt != null,
    ) {
        if (title.isNotBlank()) streamTitle = title
        if (subtitle.isNotBlank()) streamSubtitle = subtitle
        streamHasArt = hasArt || albumArt != null
        streamArt = albumArt
        streamDurationMs = durationMs.coerceAtLeast(0)
        streamPositionMs = positionMs.coerceAtLeast(0)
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
        receiveArt = null
        receiveDurationMs = 0
        receivePositionMs = 0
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
        onReceiveNowPlaying(title, subtitle, null, 0, 0, hasArt)
    }

    fun onReceiveNowPlaying(
        title: String,
        subtitle: String,
        albumArt: Bitmap?,
        durationMs: Int,
        positionMs: Int,
        hasArt: Boolean = albumArt != null,
    ) {
        if (title.isNotBlank()) receiveTitle = title
        if (subtitle.isNotBlank()) receiveSubtitle = subtitle
        receiveHasArt = hasArt || albumArt != null
        receiveArt = albumArt
        receiveDurationMs = durationMs.coerceAtLeast(0)
        receivePositionMs = positionMs.coerceAtLeast(0)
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
            duplexArt = null
            duplexDurationMs = 0
            duplexPositionMs = 0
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
        onDuplexNowPlaying(title, subtitle, null, 0, 0, hasArt)
    }

    fun onDuplexNowPlaying(
        title: String,
        subtitle: String,
        albumArt: Bitmap?,
        durationMs: Int,
        positionMs: Int,
        hasArt: Boolean = albumArt != null,
    ) {
        if (title.isNotBlank()) duplexTitle = title
        if (subtitle.isNotBlank()) duplexSubtitle = subtitle
        duplexHasArt = hasArt || albumArt != null
        duplexArt = albumArt
        duplexDurationMs = durationMs.coerceAtLeast(0)
        duplexPositionMs = positionMs.coerceAtLeast(0)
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

    override fun onPartyPhones(names: Array<String>, roles: IntArray, synced: BooleanArray) {
        cachedPartyPhones = names.indices.map { i ->
            val role = roles.getOrElse(i) { 0 }
            val isHost = role and FileShareFragment.PHONE_HOST != 0
            val isSelf = role and FileShareFragment.PHONE_SELF != 0
            PhoneChipModel(
                id = i + 1,
                name = names[i].ifBlank {
                    appContext.getString(if (isHost) R.string.party_phone_host_unnamed else R.string.party_peer_numbered, i)
                },
                status = if (synced.getOrElse(i) { false }) LedStatus.LIVE else LedStatus.WARNING,
                roleLabel = when {
                    isHost && isSelf -> appContext.getString(R.string.party_phone_role_host_self)
                    isHost -> appContext.getString(R.string.party_phone_role_host)
                    isSelf -> appContext.getString(R.string.party_phone_role_self)
                    else -> null
                },
                canRemove = false,
            )
        }
        publishActivePartyIfActive()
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

    override fun onNearbyHosts(hostIps: List<String>, done: Boolean) {
        if (done && hostIps.size == 1) saveRecentIp(hostIps[0])
        _partyState.update { cur ->
            if (cur !is PartyUiState.JoinForm) return@update cur
            val next = cur.copy(isScanning = !done, nearbyHosts = hostIps)
            when {
                // One party nearby: fill it in, as the old single-host scan did.
                done && hostIps.size == 1 -> next.copy(hostIp = hostIps[0], errorBanner = null)
                done && hostIps.isEmpty() -> next.copy(
                    errorBanner = InlineBannerModel(
                        message = appContext.getString(R.string.party_scan_none_found),
                        tone = BannerTone.INFO,
                        dismissible = true,
                    ),
                )
                !done && hostIps.isEmpty() -> next.copy(errorBanner = null)
                else -> next
            }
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
        cachedPartyPhones = emptyList()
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
            phones = cachedPartyPhones,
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
        albumArt = streamArt,
        durationMs = streamDurationMs,
        positionMs = streamPositionMs,
    )

    private fun buildStreamTelemetry(): TelemetrySummary = TelemetrySummary(
        headline = "$streamBitrateText · $streamLatencyText",
        metrics = buildList {
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_bitrate), streamBitrateText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_latency), streamLatencyText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_transferred), streamTotalText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_elapsed), streamDurationText))
            if (streamFormatText.isNotBlank()) {
                add(TelemetryMetric(appContext.getString(R.string.direct_metric_format), streamFormatText))
            }
        },
    )

    private fun buildReceiveNowPlaying(): DirectNowPlaying = DirectNowPlaying(
        title = receiveTitle,
        subtitle = receiveSubtitle,
        elapsedText = receiveElapsedText,
        isLive = actions.isReceiveActive(),
        isPaused = receivePaused,
        hasAlbumArt = receiveHasArt,
        albumArt = receiveArt,
        durationMs = receiveDurationMs,
        positionMs = receivePositionMs,
    )

    private fun buildReceiveTelemetry(): TelemetrySummary = TelemetrySummary(
        headline = "$receiveBitrateText · $receiveLatencyText",
        metrics = buildList {
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_bitrate), receiveBitrateText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_latency), receiveLatencyText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_transferred), receiveTotalText))
            add(TelemetryMetric(appContext.getString(R.string.direct_metric_elapsed), receiveDurationText))
            if (receiveFormatText.isNotBlank()) {
                add(TelemetryMetric(appContext.getString(R.string.direct_metric_format), receiveFormatText))
            }
        },
    )

    private fun buildDuplexNowPlaying(): DirectNowPlaying = DirectNowPlaying(
        title = duplexTitle,
        subtitle = duplexSubtitle,
        elapsedText = duplexElapsedText,
        isLive = actions.isDuplexActive(),
        isPaused = duplexPaused,
        hasAlbumArt = duplexHasArt,
        albumArt = duplexArt,
        durationMs = duplexDurationMs,
        positionMs = duplexPositionMs,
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
            SurroundService.isActive() ||
            BinauralService.isActive() ||
            binauralController.uiState.value.let { it.isPlaying || it.isFileSourceActive }

    private fun stopAllActiveModes() {
        if (actions.isFileShareActive()) actions.stopFileShare()
        if (actions.isStreamActive()) actions.stopStreaming()
        if (actions.isReceiveActive()) actions.stopReceiving()
        if (actions.isDuplexActive()) actions.stopDuplex()
        if (SurroundService.isActive()) surroundViewModel.stopSession()
        if (BinauralService.isActive() ||
            binauralController.uiState.value.let { it.isPlaying || it.isFileSourceActive }
        ) {
            binauralController.stopPlayback()
        }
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
                val hasListeners = (live?.receiverCount ?: 0) > 0
                SessionBarModel(
                    mode = ActiveMode.DIRECT_SEND,
                    title = appContext.getString(R.string.mode_direct_send),
                    statusLine = appContext.getString(
                        if (hasListeners) R.string.direct_now_playing_live else R.string.direct_waiting_listener_short,
                    ),
                    ledStatus = if (hasListeners) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = live?.receiverCount ?: 0,
                )
            }
            actions.isReceiveActive() -> {
                val live = directViewModel.receiveState.value as? DirectReceiveUiState.Live
                val connected = live?.isConnected == true
                SessionBarModel(
                    mode = ActiveMode.DIRECT_RECEIVE,
                    title = appContext.getString(R.string.mode_direct_receive),
                    statusLine = appContext.getString(
                        if (connected) R.string.direct_now_playing_live else R.string.direct_connecting_short,
                    ),
                    ledStatus = if (connected) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = if (connected) 1 else 0,
                )
            }
            actions.isDuplexActive() -> {
                val live = directViewModel.duplexState.value as? DirectDuplexUiState.Live
                val connected = live?.isConnected == true
                SessionBarModel(
                    mode = ActiveMode.DIRECT_DUPLEX,
                    title = appContext.getString(R.string.mode_direct_duplex),
                    statusLine = appContext.getString(
                        if (connected) R.string.direct_now_playing_live else R.string.direct_waiting_peer_short,
                    ),
                    ledStatus = if (connected) LedStatus.LIVE else LedStatus.CONNECTING,
                    connectedCount = if (connected) 1 else 0,
                )
            }
            BinauralService.isActive() || binauralController.uiState.value.isPlaying -> {
                val bin = binauralController.uiState.value
                val trackLabel = bin.sharedMedia.title.ifBlank {
                    bin.loadedSong?.title ?: bin.activePresetName
                }.ifBlank {
                    appContext.getString(R.string.binaural_screen_title)
                }
                SessionBarModel(
                    mode = ActiveMode.BINAURAL,
                    title = appContext.getString(R.string.binaural_screen_title),
                    statusLine = trackLabel,
                    ledStatus = if (bin.isPlaying) LedStatus.LIVE else LedStatus.IDLE,
                    connectedCount = 0,
                )
            }
            else -> null
        }
        _activeSession.value = next
    }

    private fun resolveStreamMediaDisplay(
        rawTitle: String,
        rawSubtitle: String,
        fallbackTitle: String,
        fallbackStatus: String,
    ): TrackMetadataFormatter.DisplayMetadata {
        val trimmedTitle = rawTitle.trim()
        val isGenericTitle = trimmedTitle.isBlank() ||
            trimmedTitle.equals("Audio Stream", ignoreCase = true) ||
            trimmedTitle.equals("Incoming Stream", ignoreCase = true) ||
            trimmedTitle.equals("Full Duplex Stream", ignoreCase = true) ||
            trimmedTitle.equals("Hi-Res Stream", ignoreCase = true) ||
            trimmedTitle.equals("SoundShare Stream", ignoreCase = true) ||
            trimmedTitle.equals("Cast", ignoreCase = true) ||
            trimmedTitle.equals("Two-way audio", ignoreCase = true) ||
            trimmedTitle.matches(Regex("""^\d+(?:\.\d+)?\s*k?hz(?:\s+hi-?res)?\s+stream$""", RegexOption.IGNORE_CASE))
        val effectiveTitle = if (isGenericTitle) fallbackTitle else trimmedTitle
        val cleanedSub = TrackMetadataFormatter.sanitizeTechnicalSubtitle(rawSubtitle)
        val formatted = TrackMetadataFormatter.format(effectiveTitle, cleanedSub)
        return formatted.copy(
            artist = formatted.artist.ifBlank { fallbackStatus },
        )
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
