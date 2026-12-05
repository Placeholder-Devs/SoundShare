package com.example.soundshare.ui.state

enum class LedStatus {
    IDLE,
    CONNECTING,
    LIVE,
    WARNING,
    ERROR,
}

enum class BannerTone {
    INFO,
    WARNING,
    ERROR,
}

data class InlineBannerModel(
    val message: String,
    val detail: String? = null,
    val tone: BannerTone = BannerTone.INFO,
    val actionLabel: String? = null,
    val dismissible: Boolean = false,
)

data class PhoneChipModel(
    val id: Int,
    val name: String,
    val status: LedStatus,
    val roleLabel: String? = null,
    val canRemove: Boolean = false,
)

data class TelemetryMetric(
    val label: String,
    val value: String,
    val tone: LedStatus = LedStatus.IDLE,
)

data class TelemetrySummary(
    val headline: String,
    val metrics: List<TelemetryMetric>,
    val warningHighlight: Boolean = false,
)
