package com.example.soundshare.ui.direct

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.HoldToStopButton
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TransportCluster
import com.example.soundshare.ui.state.DirectChatMessage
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
    var showChatSheet by remember { mutableStateOf(false) }

    SoundShareSessionFrame(
        title = stringResource(R.string.direct_receive_title),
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
                    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LedIndicatorDot(
                                    status = if (state.isConnected) {
                                        LedStatus.LIVE
                                    } else {
                                        LedStatus.CONNECTING
                                    },
                                )
                                Text(
                                    text = state.connectionStatus,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.inkPeak,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            Text(
                                text = "${stringResource(R.string.direct_host_ip_label)} · ${state.hostIp}",
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkSecondary,
                            )
                        }
                    }

                    state.errorBanner?.let { banner ->
                        InlineBanner(
                            banner = banner,
                            onDismiss = if (banner.dismissible) onDismissErrorBanner else null,
                        )
                    }

                    state.nowPlaying?.let { np ->
                        DirectNowPlayingCard(
                            nowPlaying = np,
                            statusPrefix = stringResource(R.string.direct_now_playing_host),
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
                    TransportCluster(
                        isPlaying = !(state.nowPlaying?.isPaused ?: false),
                        onPlayPause = onTogglePlayPause,
                        onPrev = onSkipPrev,
                        onNext = onSkipNext,
                        enabled = state.isConnected,
                        hapticEnabled = hapticEnabled,
                    )

                    MirroredActionRow(
                        secondaryContent = {
                            HoldToStopButton(
                                label = stringResource(R.string.direct_leave),
                                connectedCount = if (state.isConnected) 1 else 0,
                                onStopConfirmed = onLeave,
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier.weight(1f),
                            )
                        },
                        primaryContent = {
                            DirectChatTriggerButton(
                                unreadCount = state.unreadChatCount,
                                onClick = {
                                    onOpenChat()
                                    showChatSheet = true
                                },
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier.weight(1f),
                            )
                        },
                    )

                    RoomChatSheet(
                        visible = showChatSheet,
                        messages = state.chatMessages,
                        onSendMessage = onSendChatMessage,
                        onDismiss = { showChatSheet = false },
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
