package com.example.soundshare.ui.state

import android.graphics.Bitmap

enum class ActiveMode {
    NONE,
    PARTY,
    SURROUND,
    BINAURAL,
    DIRECT_SEND,
    DIRECT_RECEIVE,
    DIRECT_DUPLEX,
}

enum class AppDestination {
    HOME,
    PARTY,
    SURROUND,
    BINAURAL,
    DIRECT_SEND,
    DIRECT_RECEIVE,
    DIRECT_DUPLEX,
    SETTINGS,
}

data class NearbyHostItem(
    val mode: ActiveMode,
    val name: String,
    val ip: String,
    val isEncrypted: Boolean,
    val pairingOpen: Boolean = true,
    val incompatibility: String? = null,
)

data class SessionBarModel(
    val mode: ActiveMode,
    val title: String,
    val statusLine: String,
    val ledStatus: LedStatus,
    val connectedCount: Int,
)

data class GlobalMediaBarModel(
    val trackId: String,
    val title: String,
    val subtitle: String,
    val isPlaying: Boolean,
    val positionMs: Int,
    val durationMs: Int,
    val albumArt: Bitmap? = null,
    val isAlbumArtError: Boolean = false,
    val hasNext: Boolean = true,
    val isHost: Boolean = true,
    val isSynced: Boolean = true,
    val isMuted: Boolean = false,
    val mode: ActiveMode = ActiveMode.PARTY,
    val artist: String = "",
    val album: String = "",
    val elapsedText: String = "",
    val localVolume: Float = 1f,
    val canPlayPause: Boolean = true,
    val canPrev: Boolean = true,
    val canNext: Boolean = true,
    val canSeek: Boolean = true,
    val canSave: Boolean = false,
    val channelBadge: String? = null,
    val lyrics: PartyLyricsUi = PartyLyricsUi(),
    val connectedCount: Int = 0,
    val activeSessionSummary: String = "",
    val hasQueue: Boolean = false,
    val isLiveStream: Boolean = false,
)

data class ModeConflictDialogModel(
    val activeMode: ActiveMode,
    val requestedMode: ActiveMode,
    val isStopping: Boolean,
)

sealed interface HomeUiState {
    data class Ready(
        val nearbyHosts: List<NearbyHostItem> = emptyList(),
        val isScanning: Boolean = false,
        val scanTimedOut: Boolean = false,
        val showHandednessPrompt: Boolean = false,
        val activeSession: SessionBarModel? = null,
        val conflictDialog: ModeConflictDialogModel? = null,
    ) : HomeUiState
}
