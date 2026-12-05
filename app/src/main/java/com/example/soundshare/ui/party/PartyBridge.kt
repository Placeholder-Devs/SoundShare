package com.example.soundshare.ui.party

import android.content.Context
import android.graphics.Bitmap
import com.example.soundshare.R
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * Bridge connecting the Compose Party Mode UI and [PartyViewModel] to the real
 * [com.example.soundshare.fileshare.FileShareController] and [com.example.soundshare.MainActivity]
 * host actions without leaking Android View / Activity references into Composables.
 */
interface PartyBridge {
    val uiState: StateFlow<PartyUiState>
    val albumArt: StateFlow<Bitmap?>
    val albumArtError: StateFlow<Boolean>
        get() = MutableStateFlow(false)
    val hostName: StateFlow<String>

    fun updateJoinIp(hostIp: String)
    fun updateJoinCode(code6: String)
    fun joinParty(hostIp: String, code6: String)
    fun cancelJoin()
    fun scanForHost() {}
    fun scanQrCode() {}

    fun stopParty()
    fun pickAndAddSongs()
    fun playPause()
    fun seek(positionMs: Int)
    fun next()
    fun prev()
    fun selectTrack(index: Int)
    fun removeTrack(index: Int)
    fun moveTrack(fromIndex: Int, toIndex: Int)
    fun setChannelMode(mode: StereoChannelMode)
    fun toggleMute() {}
    fun setLocalVolume(volume: Float) {}
    fun resync() {}
    fun saveCurrentTrack()
    fun saveTrack(index: Int)
    fun enableOnlineLyricsAndRetry()
    fun backToHome()
}

/**
 * Pure-data labels used to format [com.example.soundshare.fileshare.NativeFileShareEngine.nativeFsGetStatus]
 * metrics without hard-coding English copy inside non-Composable mappers.
 */
data class PartyTelemetryLabels(
    val rttLabel: String = "Round-trip (RTT)",
    val clockSigmaLabel: String = "Clock uncertainty",
    val pllPpmLabel: String = "PLL drift",
    val underrunsLabel: String = "Underruns",
    val clockLockLabel: String = "Clock lock",
    val pllLockLabel: String = "PLL lock",
    val lockedValue: String = "Locked",
    val syncingValue: String = "Syncing",
    val headlineLockedFormat: String = "Clock locked · RTT %1\$s · %2\$d underruns",
    val headlineSyncingFormat: String = "Syncing clock · RTT %1\$s · %2\$d underruns",
) {
    companion object {
        fun from(context: Context): PartyTelemetryLabels = PartyTelemetryLabels(
            rttLabel = context.getString(R.string.party_telemetry_rtt),
            clockSigmaLabel = context.getString(R.string.party_telemetry_clock_sigma),
            pllPpmLabel = context.getString(R.string.party_telemetry_pll_ppm),
            underrunsLabel = context.getString(R.string.party_telemetry_underruns),
            clockLockLabel = context.getString(R.string.party_telemetry_clock_lock),
            pllLockLabel = context.getString(R.string.party_telemetry_pll_lock),
            lockedValue = context.getString(R.string.party_telemetry_locked),
            syncingValue = context.getString(R.string.party_telemetry_unlocked),
            headlineLockedFormat = context.getString(R.string.party_telemetry_headline_locked),
            headlineSyncingFormat = context.getString(R.string.party_telemetry_headline_syncing),
        )
    }
}

/**
 * Maps real engine snapshots (`nativeFsGetStatus(handle, status[12])`, [FsProtocol.Entry],
 * [FsProtocol.Peer]) into UI models. Never invents jitter, bitrate, or per-peer copy progress.
 */
object PartyTelemetryMapper {

    fun fromNativeStatus(
        status: LongArray,
        labels: PartyTelemetryLabels = PartyTelemetryLabels(),
    ): TelemetrySummary? {
        if (status.size < 10) return null
        val clockLocked = status[4] != 0L
        val rttUs = status[5].coerceAtLeast(0L)
        val clockSigmaUs = status[6].coerceAtLeast(0L)
        val pllPpmX100 = status[7]
        val underrunFrames = status[8].coerceAtLeast(0L)
        val pllLocked = status[9] != 0L

        val rttText = formatMicros(rttUs)
        val sigmaText = formatMicros(clockSigmaUs)
        val ppmText = String.format(Locale.US, "%+.2f ppm", pllPpmX100 / 100.0)
        val headline = if (clockLocked) {
            String.format(Locale.US, labels.headlineLockedFormat, rttText, underrunFrames)
        } else {
            String.format(Locale.US, labels.headlineSyncingFormat, rttText, underrunFrames)
        }

        val underrunTone = if (underrunFrames > 0L) LedStatus.WARNING else LedStatus.LIVE
        val metrics = listOf(
            TelemetryMetric(
                label = labels.rttLabel,
                value = rttText,
                tone = if (rttUs > 25_000L) LedStatus.WARNING else LedStatus.IDLE,
            ),
            TelemetryMetric(
                label = labels.clockSigmaLabel,
                value = sigmaText,
                tone = if (clockLocked) LedStatus.LIVE else LedStatus.WARNING,
            ),
            TelemetryMetric(
                label = labels.pllPpmLabel,
                value = ppmText,
                tone = LedStatus.IDLE,
            ),
            TelemetryMetric(
                label = labels.underrunsLabel,
                value = underrunFrames.toString(),
                tone = underrunTone,
            ),
            TelemetryMetric(
                label = labels.clockLockLabel,
                value = if (clockLocked) labels.lockedValue else labels.syncingValue,
                tone = if (clockLocked) LedStatus.LIVE else LedStatus.WARNING,
            ),
            TelemetryMetric(
                label = labels.pllLockLabel,
                value = if (pllLocked) labels.lockedValue else labels.syncingValue,
                tone = if (pllLocked) LedStatus.LIVE else LedStatus.WARNING,
            ),
        )
        return TelemetrySummary(
            headline = headline,
            metrics = metrics,
            warningHighlight = !clockLocked || underrunFrames > 0L,
        )
    }

    fun toPartyTrackUi(entry: FsProtocol.Entry): PartyTrackUi {
        val hasLocalCopy = entry.ready
        return PartyTrackUi(
            id = entry.id,
            title = entry.name,
            artist = entry.artist,
            album = entry.album,
            durationMs = entry.durationMs,
            durationText = FsProtocol.formatDuration(entry.durationMs),
            formatDesc = entry.formatDesc,
            ready = entry.ready,
            canSave = hasLocalCopy,
        )
    }

    fun toPhoneChipModel(peer: FsProtocol.Peer): PhoneChipModel = PhoneChipModel(
        id = peer.id,
        name = peer.name.ifBlank { "Phone ${peer.id}" },
        status = if (peer.synced) LedStatus.LIVE else LedStatus.WARNING,
        roleLabel = null,
        canRemove = false,
    )

    private fun formatMicros(us: Long): String = if (us < 1000L) {
        "$us µs"
    } else {
        String.format(Locale.US, "%.1f ms", us / 1000.0)
    }
}

/**
 * Lightweight [PartyBridge] implementation for Compose previews and unit tests.
 */
open class NoOpPartyBridge(
    initialState: PartyUiState = PartyUiState.JoinForm(),
    initialArt: Bitmap? = null,
    initialHostName: String = "",
) : PartyBridge {
    private val _uiState = MutableStateFlow(initialState)
    override val uiState: StateFlow<PartyUiState> = _uiState.asStateFlow()

    private val _albumArt = MutableStateFlow(initialArt)
    override val albumArt: StateFlow<Bitmap?> = _albumArt.asStateFlow()

    private val _hostName = MutableStateFlow(initialHostName)
    override val hostName: StateFlow<String> = _hostName.asStateFlow()

    fun setState(state: PartyUiState) {
        _uiState.value = state
    }

    override fun updateJoinIp(hostIp: String) {
        val current = _uiState.value as? PartyUiState.JoinForm ?: return
        _uiState.value = current.copy(hostIp = hostIp, errorBanner = null)
    }

    override fun updateJoinCode(code6: String) {
        val current = _uiState.value as? PartyUiState.JoinForm ?: return
        _uiState.value = current.copy(code6 = code6.filter { it.isDigit() }.take(6), errorBanner = null)
    }

    override fun joinParty(hostIp: String, code6: String) = Unit
    override fun cancelJoin() = Unit
    override fun stopParty() = Unit
    override fun pickAndAddSongs() = Unit
    override fun playPause() = Unit
    override fun seek(positionMs: Int) = Unit
    override fun next() = Unit
    override fun prev() = Unit
    override fun selectTrack(index: Int) = Unit
    override fun removeTrack(index: Int) = Unit
    override fun moveTrack(fromIndex: Int, toIndex: Int) = Unit
    override fun setChannelMode(mode: StereoChannelMode) = Unit
    override fun saveCurrentTrack() = Unit
    override fun saveTrack(index: Int) = Unit
    override fun enableOnlineLyricsAndRetry() = Unit
    override fun backToHome() = Unit
}
