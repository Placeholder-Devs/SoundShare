package com.example.soundshare.ui.direct

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material3.Icon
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
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.HoldToStopButton
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TransportCluster
import com.example.soundshare.ui.state.DirectDuplexUiState
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun DirectDuplexScreen(
    state: DirectDuplexUiState,
    onBack: () -> Unit,
    onHostIpChange: (String) -> Unit,
    onScan: () -> Unit,
    onHost: () -> Unit,
    onJoin: () -> Unit,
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
        title = stringResource(R.string.direct_duplex_title),
        modifier = modifier,
        onBack = onBack,
        onOverflowClick = onOverflowClick,
        readingContent = {
            DirectSecurityNotice()

            when (state) {
                is DirectDuplexUiState.Idle -> {
                    SurfaceSection {
                        DirectIpCopyRow(
                            label = stringResource(R.string.direct_device_ip_label),
                            ip = state.deviceIp,
                            hapticEnabled = hapticEnabled,
                        )
                        HairlineDivider()
                        FixedFormatRow()
                    }

                    DirectIpEntrySection(
                        hostIpInput = state.hostIpInput,
                        onHostIpChange = onHostIpChange,
                        recentIps = state.recentIps,
                        isScanning = state.isScanning,
                        onScan = onScan,
                        onSubmit = {
                            if (state.hostIpInput.isNotBlank()) onJoin()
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

                is DirectDuplexUiState.Live -> {
                    val colors = SoundShareThemeTokens.colors
                    SurfaceSection {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Row(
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
                                )
                            }
                            Text(
                                text = stringResource(
                                    if (state.isHost) {
                                        R.string.direct_duplex_host_role
                                    } else {
                                        R.string.direct_duplex_join_role
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                            )
                        }
                        HairlineDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Lan,
                                contentDescription = null,
                                tint = colors.inkPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.direct_peer_ip_label),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.inkSecondary,
                                )
                                Text(
                                    text = state.peerIp.ifBlank {
                                        stringResource(R.string.direct_waiting_peer)
                                    },
                                    style = SoundShareThemeTokens.tabular.statMd,
                                    color = if (state.peerIp.isNotBlank()) {
                                        colors.inkPeak
                                    } else {
                                        colors.inkSecondary
                                    },
                                )
                            }
                        }
                        HairlineDivider()
                        FixedFormatRow()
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
                            statusPrefix = stringResource(R.string.direct_now_playing_peer),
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
                is DirectDuplexUiState.Idle -> {
                    val spacing = SoundShareThemeTokens.spacing
                    MirroredActionRow(
                        secondaryContent = {
                            SecondaryActionButton(
                                label = stringResource(R.string.direct_join),
                                onClick = onJoin,
                                enabled = state.hostIpInput.isNotBlank(),
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = spacing.primaryButtonHeight),
                            )
                        },
                        primaryContent = {
                            PrimaryActionButton(
                                label = stringResource(R.string.direct_host),
                                icon = Icons.Rounded.Podcasts,
                                onClick = onHost,
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier.weight(1f),
                            )
                        },
                    )
                }

                is DirectDuplexUiState.Live -> {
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

@Composable
private fun FixedFormatRow() {
    val colors = SoundShareThemeTokens.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.GraphicEq,
            contentDescription = null,
            tint = colors.inkPrimary,
            modifier = Modifier.size(20.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.direct_duplex_format_label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Text(
                text = stringResource(R.string.direct_duplex_format_value),
                style = SoundShareThemeTokens.tabular.statMd,
                color = colors.inkPeak,
            )
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DirectDuplexIdlePreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        DirectDuplexScreen(
            state = DirectDuplexUiState.Idle(
                deviceIp = "192.168.1.42",
                hostIpInput = "192.168.1.88",
                recentIps = listOf("192.168.1.88", "192.168.1.51"),
            ),
            onBack = {},
            onHostIpChange = {},
            onScan = {},
            onHost = {},
            onJoin = {},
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
private fun DirectDuplexLivePreview() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.DARK,
        ergonomics = SoundShareErgonomics(isLeftHanded = false),
    ) {
        DirectDuplexScreen(
            state = DirectDuplexUiState.Live(
                isHost = true,
                peerIp = "192.168.1.88",
                connectionStatus = "Connected — Two-way",
                isConnected = true,
                nowPlaying = DirectNowPlaying(
                    title = "Midnight City",
                    subtitle = "M83 · Hurry Up, We're Dreaming",
                    elapsedText = "02:09",
                    isLive = true,
                    isPaused = false,
                    hasAlbumArt = true,
                ),
                telemetry = TelemetrySummary(
                    headline = "48.0 kHz · 1536 kbps · 8 ms",
                    metrics = listOf(
                        TelemetryMetric("Send rate", "1536 kbps"),
                        TelemetryMetric("Receive rate", "1536 kbps"),
                        TelemetryMetric("Duration", "04:15"),
                        TelemetryMetric("Sample rate", "48.0 kHz"),
                        TelemetryMetric("Ping", "8 ms", LedStatus.LIVE),
                        TelemetryMetric("Channels", "Stereo"),
                    ),
                ),
                unreadChatCount = 3,
            ),
            onBack = {},
            onHostIpChange = {},
            onScan = {},
            onHost = {},
            onJoin = {},
            onLeave = {},
            onTogglePlayPause = {},
            onSkipPrev = {},
            onSkipNext = {},
            onSendChatMessage = {},
        )
    }
}
