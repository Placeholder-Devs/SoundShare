package com.example.soundshare.ui.state

import android.graphics.Bitmap

data class DirectQualityPreset(
    val index: Int,
    val name: String,
    val detail: String,
)

data class DirectChatMessage(
    val id: Long,
    val sender: String,
    val text: String,
    val timestamp: String,
    val isSelf: Boolean,
    val isSystem: Boolean,
)

data class DirectNowPlaying(
    val title: String,
    val subtitle: String,
    val elapsedText: String,
    val isLive: Boolean,
    val isPaused: Boolean,
    val hasAlbumArt: Boolean = false,
    val albumArt: Bitmap? = null,
    val durationMs: Int = 0,
    val positionMs: Int = 0,
)

sealed interface DirectSendUiState {
    data class Idle(
        val deviceIp: String = "",
        val presets: List<DirectQualityPreset> = emptyList(),
        val selectedPresetIndex: Int = 2,
        val consentError: InlineBannerModel? = null,
    ) : DirectSendUiState

    data class Live(
        val deviceIp: String,
        val presetLabel: String,
        val connectionStatus: String,
        val receiverCount: Int,
        val nowPlaying: DirectNowPlaying? = null,
        val telemetry: TelemetrySummary? = null,
        val chatMessages: List<DirectChatMessage> = emptyList(),
        val unreadChatCount: Int = 0,
        val banners: List<InlineBannerModel> = emptyList(),
    ) : DirectSendUiState
}

sealed interface DirectReceiveUiState {
    data class Idle(
        val hostIpInput: String = "",
        val recentIps: List<String> = emptyList(),
        val isScanning: Boolean = false,
        val scanTimedOut: Boolean = false,
        val errorBanner: InlineBannerModel? = null,
    ) : DirectReceiveUiState

    data class Live(
        val hostIp: String,
        val connectionStatus: String,
        val isConnected: Boolean,
        val nowPlaying: DirectNowPlaying? = null,
        val telemetry: TelemetrySummary? = null,
        val chatMessages: List<DirectChatMessage> = emptyList(),
        val unreadChatCount: Int = 0,
        val errorBanner: InlineBannerModel? = null,
    ) : DirectReceiveUiState
}

sealed interface DirectDuplexUiState {
    data class Idle(
        val deviceIp: String = "",
        val hostIpInput: String = "",
        val recentIps: List<String> = emptyList(),
        val isScanning: Boolean = false,
        val scanTimedOut: Boolean = false,
        val errorBanner: InlineBannerModel? = null,
    ) : DirectDuplexUiState

    data class Live(
        val isHost: Boolean,
        val peerIp: String,
        val connectionStatus: String,
        val isConnected: Boolean,
        val nowPlaying: DirectNowPlaying? = null,
        val telemetry: TelemetrySummary? = null,
        val chatMessages: List<DirectChatMessage> = emptyList(),
        val unreadChatCount: Int = 0,
        val errorBanner: InlineBannerModel? = null,
    ) : DirectDuplexUiState
}
