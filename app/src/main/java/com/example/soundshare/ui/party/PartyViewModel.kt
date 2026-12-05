package com.example.soundshare.ui.party

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.StereoChannelMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * ViewModel for Party Mode (File Share), wrapping [PartyBridge] and managing local UI state
 * such as lyrics panel visibility, banner dismissal, and optimistic queue removal with Undo.
 */
class PartyViewModel(
    private val bridge: PartyBridge,
    scope: CoroutineScope? = null,
) : ViewModel() {

    private data class LocalUiOverrides(
        val lyricsVisibleOverride: Boolean? = null,
        val dismissedErrorMsg: String? = null,
        val dismissedStatusMsg: String? = null,
        val pendingRemoval: PendingRemoval? = null,
    )

    private data class PendingRemoval(
        val track: PartyTrackUi,
        val originalIndex: Int,
    )

    private val overrides = MutableStateFlow(LocalUiOverrides())

    val albumArt: StateFlow<Bitmap?> = bridge.albumArt
    val albumArtError: StateFlow<Boolean> = bridge.albumArtError
    val hostName: StateFlow<String> = bridge.hostName

    private val _undoCandidate = MutableStateFlow<PartyTrackUi?>(null)
    val undoCandidate: StateFlow<PartyTrackUi?> = _undoCandidate.asStateFlow()

    val uiState: StateFlow<PartyUiState> = combine(
        bridge.uiState,
        overrides,
    ) { rawState, local ->
        when (rawState) {
            is PartyUiState.JoinForm -> {
                val filteredError = if (rawState.errorBanner?.message == local.dismissedErrorMsg) {
                    null
                } else {
                    rawState.errorBanner
                }
                rawState.copy(errorBanner = filteredError)
            }

            is PartyUiState.Active -> {
                val pendingId = local.pendingRemoval?.track?.id
                val visibleQueue = if (pendingId != null) {
                    val activeId = rawState.queue.getOrNull(rawState.currentTrackIndex)?.id
                    val filtered = rawState.queue.filterNot { it.id == pendingId }
                    val adjustedIndex = if (activeId != null) {
                        filtered.indexOfFirst { it.id == activeId }
                    } else {
                        -1
                    }
                    filtered to adjustedIndex
                } else {
                    rawState.queue to rawState.currentTrackIndex
                }

                val filteredError = if (rawState.errorBanner?.message == local.dismissedErrorMsg) {
                    null
                } else {
                    rawState.errorBanner
                }
                val filteredStatus = if (rawState.statusBanner?.message == local.dismissedStatusMsg) {
                    null
                } else {
                    rawState.statusBanner
                }

                val mergedLyrics = if (local.lyricsVisibleOverride != null) {
                    rawState.lyrics.copy(visible = local.lyricsVisibleOverride)
                } else {
                    rawState.lyrics
                }

                rawState.copy(
                    queue = visibleQueue.first,
                    currentTrackIndex = visibleQueue.second,
                    lyrics = mergedLyrics,
                    errorBanner = filteredError,
                    statusBanner = filteredStatus,
                )
            }

            is PartyUiState.Ended -> rawState
        }
    }.stateIn(
        scope = scope ?: viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = bridge.uiState.value,
    )

    fun updateJoinIp(hostIp: String) {
        clearDismissedError()
        bridge.updateJoinIp(hostIp)
    }

    fun updateJoinCode(code6: String) {
        clearDismissedError()
        bridge.updateJoinCode(code6)
    }

    fun joinParty(hostIp: String, code6: String) {
        clearDismissedError()
        bridge.joinParty(hostIp.trim(), code6.filter { it.isDigit() }.take(6))
    }

    fun cancelJoin() {
        bridge.cancelJoin()
    }

    fun scanForHost() {
        bridge.scanForHost()
    }

    fun scanQrCode() {
        bridge.scanQrCode()
    }

    fun stopParty() {
        commitPendingRemoval()
        bridge.stopParty()
    }

    fun pickAndAddSongs() {
        bridge.pickAndAddSongs()
    }

    fun playPause() {
        bridge.playPause()
    }

    fun seek(positionMs: Int) {
        bridge.seek(positionMs)
    }

    fun next() {
        bridge.next()
    }

    fun prev() {
        bridge.prev()
    }

    fun selectTrack(index: Int) {
        val visibleTrack = (uiState.value as? PartyUiState.Active)?.queue?.getOrNull(index) ?: return
        val rawIndex = findRawIndex(visibleTrack.id)
        if (rawIndex >= 0) {
            bridge.selectTrack(rawIndex)
        }
    }

    fun requestRemoveTrack(index: Int) {
        val active = uiState.value as? PartyUiState.Active ?: return
        val track = active.queue.getOrNull(index) ?: return
        commitPendingRemoval()
        val rawIndex = findRawIndex(track.id)
        if (rawIndex < 0) return
        overrides.value = overrides.value.copy(
            pendingRemoval = PendingRemoval(track = track, originalIndex = rawIndex),
        )
        _undoCandidate.value = track
    }

    fun undoRemoveTrack() {
        overrides.value = overrides.value.copy(pendingRemoval = null)
        _undoCandidate.value = null
    }

    fun commitPendingRemoval() {
        val pending = overrides.value.pendingRemoval ?: return
        overrides.value = overrides.value.copy(pendingRemoval = null)
        _undoCandidate.value = null
        val rawIndex = findRawIndex(pending.track.id)
        if (rawIndex >= 0) {
            bridge.removeTrack(rawIndex)
        }
    }

    fun moveTrack(fromVisibleIndex: Int, toVisibleIndex: Int) {
        val active = uiState.value as? PartyUiState.Active ?: return
        val fromTrack = active.queue.getOrNull(fromVisibleIndex) ?: return
        val toTrack = active.queue.getOrNull(toVisibleIndex) ?: return
        if (fromTrack.id == toTrack.id) return
        val rawFrom = findRawIndex(fromTrack.id)
        val rawTo = findRawIndex(toTrack.id)
        if (rawFrom >= 0 && rawTo >= 0) {
            bridge.moveTrack(rawFrom, rawTo)
        }
    }

    fun setChannelMode(mode: StereoChannelMode) {
        bridge.setChannelMode(mode)
    }

    fun toggleMute() {
        bridge.toggleMute()
    }

    fun setLocalVolume(volume: Float) {
        bridge.setLocalVolume(volume.coerceIn(0f, 1f))
    }

    fun resync() {
        bridge.resync()
    }

    fun saveCurrentTrack() {
        bridge.saveCurrentTrack()
    }

    fun saveTrack(visibleIndex: Int) {
        val track = (uiState.value as? PartyUiState.Active)?.queue?.getOrNull(visibleIndex) ?: return
        val rawIndex = findRawIndex(track.id)
        if (rawIndex >= 0) {
            bridge.saveTrack(rawIndex)
        }
    }

    fun toggleLyricsVisible() {
        val currentVisible = (uiState.value as? PartyUiState.Active)?.lyrics?.visible ?: false
        overrides.value = overrides.value.copy(lyricsVisibleOverride = !currentVisible)
    }

    fun enableOnlineLyricsAndRetry() {
        overrides.value = overrides.value.copy(lyricsVisibleOverride = true)
        bridge.enableOnlineLyricsAndRetry()
    }

    fun dismissBanner(isError: Boolean) {
        val raw = bridge.uiState.value
        val message = when (raw) {
            is PartyUiState.JoinForm -> if (isError) raw.errorBanner?.message else null
            is PartyUiState.Active -> if (isError) raw.errorBanner?.message else raw.statusBanner?.message
            is PartyUiState.Ended -> null
        } ?: return
        overrides.value = if (isError) {
            overrides.value.copy(dismissedErrorMsg = message)
        } else {
            overrides.value.copy(dismissedStatusMsg = message)
        }
    }

    fun backToHome() {
        bridge.backToHome()
    }

    override fun onCleared() {
        commitPendingRemoval()
        super.onCleared()
    }

    private fun clearDismissedError() {
        if (overrides.value.dismissedErrorMsg != null) {
            overrides.value = overrides.value.copy(dismissedErrorMsg = null)
        }
    }

    private fun findRawIndex(trackId: String): Int {
        val raw = bridge.uiState.value as? PartyUiState.Active ?: return -1
        return raw.queue.indexOfFirst { it.id == trackId }
    }

    class Factory(
        private val bridge: PartyBridge,
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            require(modelClass.isAssignableFrom(PartyViewModel::class.java)) {
                "Unsupported ViewModel class: ${modelClass.name}"
            }
            return PartyViewModel(bridge) as T
        }
    }
}
