package com.example.soundshare.ui.state

enum class StereoChannelMode(val wireValue: Int) {
    STEREO(0),
    LEFT(1),
    RIGHT(2),
}

data class PartyTrackUi(
    val id: String,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Int,
    val durationText: String,
    val formatDesc: String,
    val ready: Boolean,
    val canSave: Boolean,
)

data class PartyTransferUi(
    val trackId: String,
    val trackName: String,
    val percent: Int,
    val complete: Boolean,
)

data class PartyLyricWordUi(
    val text: String,
    val startMs: Long,
    val endMs: Long,
)

data class PartyLyricsUi(
    val visible: Boolean = false,
    val optInRequired: Boolean = false,
    val loading: Boolean = false,
    val isSynced: Boolean = false,
    val source: String = "",
    val lines: List<String> = emptyList(),
    val activeLineIndex: Int = -1,
    val activeLineText: String = "",
    val plainText: String = "",
    val lineStartMs: List<Long> = emptyList(),
    val lineEndMs: List<Long> = emptyList(),
    val lineWords: List<List<PartyLyricWordUi>> = emptyList(),
)

sealed interface PartyUiState {
    data class JoinForm(
        val hostIp: String = "",
        val code6: String = "",
        val isConnecting: Boolean = false,
        val isAuthenticating: Boolean = false,
        val errorBanner: InlineBannerModel? = null,
        /** "Find host" is scanning the network. */
        val isScanning: Boolean = false,
        /** Party hosts the last scan found (their reply addresses), in the order they answered. */
        val nearbyHosts: List<String> = emptyList(),
    ) : PartyUiState

    data class Active(
        val isHost: Boolean,
        val hostIp: String,
        val pairingCode: String,
        val statusText: String,
        val clockLocked: Boolean,
        /** The other phones (host: its guests; guest: the host and the other guests). */
        val peers: List<PhoneChipModel>,
        /** Every phone in the party, this one included, for the Connected devices list. */
        val phones: List<PhoneChipModel> = emptyList(),
        val queue: List<PartyTrackUi>,
        val currentTrackIndex: Int,
        val isPlaying: Boolean,
        val positionMs: Int,
        val durationMs: Int,
        val channelMode: StereoChannelMode,
        val isAlbumArtError: Boolean = false,
        val isMuted: Boolean = false,
        val localVolume: Float = 1f,
        val localTransfer: PartyTransferUi? = null,
        val lyrics: PartyLyricsUi = PartyLyricsUi(),
        val telemetry: TelemetrySummary? = null,
        val errorBanner: InlineBannerModel? = null,
        val statusBanner: InlineBannerModel? = null,
    ) : PartyUiState

    data class Ended(
        val message: String,
        val isError: Boolean,
    ) : PartyUiState
}
