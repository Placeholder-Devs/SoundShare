package com.example.soundshare.ui.direct

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import com.example.soundshare.R
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectReceiveUiState
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun DirectReceiveScreen(
    state: DirectReceiveUiState,
    onBack: () -> Unit,
    onHostIpChange: (String) -> Unit,
    onScan: () -> Unit,
    onConnect: () -> Unit,
    onLeave: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrev: () -> Unit,
    onSkipNext: () -> Unit,
    onSendChatMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOverflowClick: (() -> Unit)? = null,
    onOpenChat: () -> Unit = {},
    onDismissErrorBanner: () -> Unit = {},
    hapticEnabled: Boolean = true,
) {
    @Suppress("UNUSED_PARAMETER")
    val unusedToggle = onTogglePlayPause
    @Suppress("UNUSED_PARAMETER")
    val unusedPrev = onSkipPrev
    @Suppress("UNUSED_PARAMETER")
    val unusedNext = onSkipNext

    SoundShareSessionFrame(
        title = stringResource(R.string.mode_direct_receive),
        modifier = modifier,
        onBack = onBack,
        onOverflowClick = onOverflowClick,
        readingContent = {
            DirectSecurityNotice()

            when (state) {
                is DirectReceiveUiState.Idle -> {
                    DirectIpEntrySection(
                        hostIpInput = state.hostIpInput,
                        onHostIpChange = onHostIpChange,
                        recentIps = state.recentIps,
                        isScanning = state.isScanning,
                        onScan = onScan,
                        onSubmit = {
                            if (state.hostIpInput.isNotBlank()) onConnect()
                        },
                    )

                    DiscoveryStateView(
                        isScanning = state.isScanning,
                        errorText = if (state.scanTimedOut) {
                            stringResource(R.string.direct_scan_timed_out)
                        } else {
                            null
                        },
                        onRetry = onScan,
                    )

                    state.errorBanner?.let { banner ->
                        InlineBanner(
                            banner = banner,
                            onDismiss = if (banner.dismissible) onDismissErrorBanner else null,
                        )
                    }
                }

                is DirectReceiveUiState.Live -> {
                    val colors = SoundShareThemeTokens.colors
                    val liveLabel = stringResource(R.string.direct_live_streaming_label)
                    val waitingHostLabel = stringResource(R.string.direct_waiting_host)
                    val cleanStatus = sanitizeDirectStatus(
                        rawStatus = state.connectionStatus,
                        fallbackStatus = if (state.isConnected) liveLabel else waitingHostLabel,
                    )
                    val elapsed = state.nowPlaying?.elapsedText.orEmpty()
                    val trackMeta = remember(state.nowPlaying) {
                        resolveHeroTrackMetadata(state.nowPlaying)
                    }

                    DirectPeerStatusCard(
                        isConnected = state.isConnected,
                        statusText = cleanStatus,
                        ipLabel = stringResource(R.string.direct_host_ip_label),
                        ipValue = state.hostIp.ifBlank {
                            stringResource(R.string.direct_ip_unavailable)
                        },
                        badgeText = if (state.isConnected) {
                            stringResource(R.string.direct_now_playing_live)
                        } else {
                            null
                        },
                        badgeColor = colors.ledSuccess,
                        elapsedText = elapsed,
                        testTag = "direct_receive_status_card",
                    )

                    val heroHeadline = when {
                        state.isConnected ->
                            if (cleanStatus.equals(liveLabel, ignoreCase = true)) "" else liveLabel
                        else ->
                            if (cleanStatus.equals(waitingHostLabel, ignoreCase = true)) "" else waitingHostLabel
                    }
                    val heroBody = when {
                        state.isConnected -> stringResource(R.string.direct_receive_fallback_subtitle)
                        cleanStatus.contains("connect", ignoreCase = true) -> ""
                        else -> stringResource(R.string.direct_connecting_short)
                    }

                    DirectLiveHeroCard(
                        isActive = state.isConnected,
                        isPaused = state.nowPlaying?.isPaused == true,
                        statusTitle = null,
                        heroHeadline = heroHeadline,
                        heroBody = heroBody,
                        heroIcon = Icons.Rounded.Headphones,
                        trackMetadata = if (state.isConnected) trackMeta else null,
                        testTag = "direct_receive_hero_card",
                    )

                    state.errorBanner?.let { banner ->
                        InlineBanner(
                            banner = banner,
                            onDismiss = if (banner.dismissible) onDismissErrorBanner else null,
                        )
                    }

                    state.telemetry?.let { summary ->
                        CollapsibleTelemetryStrip(telemetry = summary)
                    }
                }
            }
        },
        thumbContent = {
            when (state) {
                is DirectReceiveUiState.Idle -> {
                    val canConnect = state.hostIpInput.isNotBlank()
                    PrimaryActionButton(
                        label = stringResource(R.string.direct_connect),
                        icon = Icons.Rounded.Headphones,
                        onClick = onConnect,
                        enabled = canConnect,
                        disabledReason = if (canConnect) {
                            null
                        } else {
                            stringResource(R.string.direct_enter_ip_hint)
                        },
                        hapticEnabled = hapticEnabled,
                    )
                }

                is DirectReceiveUiState.Live -> {
                    DirectLiveFooterBar(
                        destructiveLabel = stringResource(R.string.direct_leave),
                        connectedCount = if (state.isConnected) 1 else 0,
                        unreadChatCount = state.unreadChatCount,
                        chatMessages = state.chatMessages,
                        onDestructiveConfirmed = onLeave,
                        onOpenChat = onOpenChat,
                        onSendChatMessage = onSendChatMessage,
                        hapticEnabled = hapticEnabled,
                    )
                }
            }
        },
    )
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DirectReceiveIdlePreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        DirectReceiveScreen(
            state = DirectReceiveUiState.Idle(
                hostIpInput = "192.168.1.42",
                recentIps = listOf("192.168.1.42", "192.168.1.105"),
                isScanning = false,
            ),
            onBack = {},
            onHostIpChange = {},
            onScan = {},
            onConnect = {},
            onLeave = {},
            onTogglePlayPause = {},
            onSkipPrev = {},
            onSkipNext = {},
            onSendChatMessage = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DirectReceiveLivePreview() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.LIGHT,
        ergonomics = SoundShareErgonomics(isLeftHanded = true),
    ) {
        DirectReceiveScreen(
            state = DirectReceiveUiState.Live(
                hostIp = "192.168.1.42",
                connectionStatus = "Connected to host",
                isConnected = true,
                nowPlaying = DirectNowPlaying(
                    title = "Kiara",
                    subtitle = "Bonobo · Black Sands",
                    elapsedText = "01:18",
                    isLive = true,
                    isPaused = false,
                    hasAlbumArt = true,
                ),
                telemetry = TelemetrySummary(
                    headline = "44.1 kHz · 924 kbps · 12 ms",
                    metrics = listOf(
                        TelemetryMetric("Bitrate", "924 kbps"),
                        TelemetryMetric("Received", "18.4 MB"),
                        TelemetryMetric("Duration", "02:45"),
                        TelemetryMetric("Sample rate", "44.1 kHz"),
                        TelemetryMetric("Format", "PCM 16-bit"),
                        TelemetryMetric("Latency", "12 ms", LedStatus.WARNING),
                    ),
                    warningHighlight = true,
                ),
                unreadChatCount = 1,
            ),
            onBack = {},
            onHostIpChange = {},
            onScan = {},
            onConnect = {},
            onLeave = {},
            onTogglePlayPause = {},
            onSkipPrev = {},
            onSkipNext = {},
            onSendChatMessage = {},
        )
    }
}
