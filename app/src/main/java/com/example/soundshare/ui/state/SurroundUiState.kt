package com.example.soundshare.ui.state

enum class SurroundRole(val index: Int, val code: String) {
    FL(0, "FL"),
    FR(1, "FR"),
    FC(2, "FC"),
    LFE(3, "LFE"),
    SL(4, "SL"),
    SR(5, "SR"),
    STANDBY(255, "");

    companion object {
        fun fromIndex(index: Int): SurroundRole =
            entries.firstOrNull { it.index == index } ?: STANDBY
    }
}

enum class SurroundCodecMode(val wireValue: Int, val label: String) {
    PCM_16(1, "PCM 16-bit"),
    PCM_24(2, "PCM 24-bit"),
    FLAC_16(3, "FLAC 16-bit"),
    FLAC_24(4, "FLAC 24-bit"),
}

data class SurroundSlotUi(
    val role: SurroundRole,
    val deviceName: String? = null,
    val isActive: Boolean = false,
    val isStalled: Boolean = false,
    val isPulsingChirp: Boolean = false,
    val isSelf: Boolean = false,
)

data class DiscoveredSurroundHost(
    val name: String,
    val replyIp: String,
    val pairing: Boolean,
    val incompatibility: String? = null,
)

sealed interface SurroundUiState {
    data class Unavailable(val message: String) : SurroundUiState

    data class Idle(
        val isHostSelected: Boolean = false,
        val phase: Int = 0,
        val hostName: String = "",
        val codecMode: SurroundCodecMode = SurroundCodecMode.PCM_24,
        val bassManagement: Boolean = false,
        val virtual51: Boolean = false,
        val atmos: Boolean = false,
        val errorBanner: InlineBannerModel? = null,
    ) : SurroundUiState

    data class HostActive(
        val phase: Int,
        val engineState: Int,
        val hostIp: String,
        val pairingCode: String,
        val isStreaming: Boolean,
        val isCalibrating: Boolean,
        val virtual51: Boolean,
        val atmos: Boolean = false,
        val trackName: String,
        val formatBadge: String,
        val elapsedText: String,
        val slots: List<SurroundSlotUi>,
        /** A file is playing: Play/Pause and Restart apply. */
        val hasFile: Boolean = false,
        val isPaused: Boolean = false,
        val positionMs: Long = 0L,
        /** 0 = unknown length. */
        val durationMs: Long = 0L,
        val roster: List<PhoneChipModel>,
        val calibrationStatus: String,
        val calibrationResults: List<String>,
        val calibrateEnabled: Boolean,
        val calibrateDisabledReason: String?,
        val telemetry: TelemetrySummary?,
        val banners: List<InlineBannerModel>,
        val clockFaultRetryAvailable: Boolean,
    ) : SurroundUiState

    data class PeerActive(
        val phase: Int,
        val engineState: Int,
        val isAuthenticated: Boolean,
        val isStreaming: Boolean,
        val isCalibrating: Boolean,
        val hostIpInput: String,
        val codeInput: String,
        val discoveredHosts: List<DiscoveredSurroundHost>,
        val isScanning: Boolean,
        val scanTimedOut: Boolean,
        val currentRole: SurroundRole,
        val roleOffsetUs: Int,
        val nudgeUs: Int,
        val deviceLatencyMs: Int,
        val slots: List<SurroundSlotUi>,
        val diagnosisBanner: InlineBannerModel?,
        val silentHintBanner: InlineBannerModel?,
        val calibrationBanner: InlineBannerModel?,
        val errorBanner: InlineBannerModel?,
        val nudgeError: String?,
        val telemetry: TelemetrySummary?,
    ) : SurroundUiState
}
