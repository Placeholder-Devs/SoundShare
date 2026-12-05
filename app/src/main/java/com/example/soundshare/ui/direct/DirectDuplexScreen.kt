package com.example.soundshare.ui.direct

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Podcasts
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SessionInviteCard
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.TonalSurfaceCard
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
    @Suppress("UNUSED_PARAMETER")
    val unusedToggle = onTogglePlayPause
    @Suppress("UNUSED_PARAMETER")
    val unusedPrev = onSkipPrev
    @Suppress("UNUSED_PARAMETER")
    val unusedNext = onSkipNext

    SoundShareSessionFrame(
        title = stringResource(R.string.direct_duplex_title),
        modifier = modifier,
        onBack = onBack,
        onOverflowClick = onOverflowClick,
        readingContent = {
            DirectSecurityNotice()

            when (state) {
                is DirectDuplexUiState.Idle -> {
                    TonalSurfaceCard(contentPadding = PaddingValues(0.dp)) {
                        DirectIpCopyRow(
                            label = stringResource(R.string.direct_device_ip_label),
                            ip = state.deviceIp,
                            hapticEnabled = hapticEnabled,
                        )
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
                    val waitingPeerTitle = stringResource(R.string.direct_waiting_peer_title)
                    val liveStreamingLabel = stringResource(R.string.direct_live_streaming_label)
                    val duplexTitle = stringResource(R.string.direct_duplex_title)
                    val cleanStatus = sanitizeDirectStatus(
                        rawStatus = state.connectionStatus,
                        fallbackStatus = if (state.isConnected) liveStreamingLabel else waitingPeerTitle,
                    )
                    val elapsed = state.nowPlaying?.elapsedText.orEmpty()
                    val trackMeta = remember(state.nowPlaying) {
                        resolveHeroTrackMetadata(state.nowPlaying)
                    }

                    if (state.isHost) {
                        SessionInviteCard(
                            hostIp = state.peerIp,
                            connectedCount = if (state.isConnected) 1 else 0,
                            modeSlug = "direct_duplex",
                            hostName = duplexTitle,
                            title = stringResource(R.string.direct_invite_title),
                            ipLabel = stringResource(R.string.direct_listening_ip_label),
                            hapticEnabled = hapticEnabled,
                            testTagPrefix = "direct_duplex_invite",
                        )

                        val hostHeroBody = when {
                            !state.isConnected -> stringResource(R.string.direct_waiting_peer_body)
                            cleanStatus.contains("two-way", ignoreCase = true) -> ""
                            else -> duplexTitle
                        }

                        DirectLiveHeroCard(
                            isActive = state.isConnected,
                            isPaused = state.nowPlaying?.isPaused == true,
                            statusTitle = cleanStatus,
                            heroHeadline = "",
                            heroBody = hostHeroBody,
                            heroIcon = Icons.Rounded.SwapHoriz,
                            elapsedText = elapsed,
                            trackMetadata = if (state.isConnected) trackMeta else null,
                            testTag = "direct_duplex_hero_card",
                        )
                    } else {
                        DirectPeerStatusCard(
                            isConnected = state.isConnected,
                            statusText = cleanStatus,
                            ipLabel = stringResource(
                                if (state.isConnected && state.peerIp.isNotBlank()) {
                                    R.string.direct_peer_ip_label
                                } else {
                                    R.string.direct_host_ip_label
                                },
                            ),
                            ipValue = state.peerIp.ifBlank {
                                stringResource(R.string.direct_ip_unavailable)
                            },
                            elapsedText = elapsed,
                            testTag = "direct_duplex_peer_card",
                        )

                        val peerHeroHeadline = when {
                            state.isConnected -> duplexTitle
                            cleanStatus.equals(waitingPeerTitle, ignoreCase = true) -> ""
                            else -> waitingPeerTitle
                        }
                        val peerHeroBody = when {
                            state.isConnected -> ""
                            cleanStatus.contains("connect", ignoreCase = true) -> ""
                            else -> stringResource(R.string.direct_connecting_short)
                        }

                        DirectLiveHeroCard(
                            isActive = state.isConnected,
                            isPaused = state.nowPlaying?.isPaused == true,
                            statusTitle = null,
                            heroHeadline = peerHeroHeadline,
                            heroBody = peerHeroBody,
                            heroIcon = Icons.Rounded.SwapHoriz,
                            trackMetadata = if (state.isConnected) trackMeta else null,
                            testTag = "direct_duplex_hero_card",
                        )
                    }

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
                    DirectLiveFooterBar(
                        destructiveLabel = stringResource(
                            if (state.isHost) {
                                R.string.direct_stop_session
                            } else {
                                R.string.direct_leave
                            },
                        ),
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
