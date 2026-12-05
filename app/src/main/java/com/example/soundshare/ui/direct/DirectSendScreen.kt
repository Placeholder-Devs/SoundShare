package com.example.soundshare.ui.direct

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Podcasts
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
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.HoldToStopButton
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TransportCluster
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DirectChatMessage
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun DirectSendScreen(
    state: DirectSendUiState,
    onBack: () -> Unit,
    onSelectPreset: (Int) -> Unit,
    onStartCasting: () -> Unit,
    onStopCasting: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onRetryConsent: () -> Unit,
    onDismissConsentError: () -> Unit,
    onSendChatMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    onOverflowClick: (() -> Unit)? = null,
    onOpenChat: () -> Unit = {},
    onBannerAction: (InlineBannerModel) -> Unit = {},
    onDismissBanner: (InlineBannerModel) -> Unit = {},
    hapticEnabled: Boolean = true,
) {
    val defaultPresets = rememberDirectPresets()
    var showPresetSheet by remember { mutableStateOf(false) }
    var showChatSheet by remember { mutableStateOf(false) }

    SoundShareSessionFrame(
        title = stringResource(R.string.direct_send_title),
        modifier = modifier,
        onBack = onBack,
        onOverflowClick = onOverflowClick,
        readingContent = {
            DirectSecurityNotice()

            when (state) {
                is DirectSendUiState.Idle -> {
                    SurfaceSection {
                        DirectIpCopyRow(
                            label = stringResource(R.string.direct_device_ip_label),
                            ip = state.deviceIp,
                            hapticEnabled = hapticEnabled,
                        )
                    }

                    state.consentError?.let { errorBanner ->
                        InlineBanner(
                            banner = errorBanner,
                            onAction = onRetryConsent,
                            onDismiss = if (errorBanner.dismissible) onDismissConsentError else null,
                        )
                    }
                }

                is DirectSendUiState.Live -> {
                    val colors = SoundShareThemeTokens.colors
                    SurfaceSection {
                        DirectIpCopyRow(
                            label = stringResource(R.string.direct_host_ip_label),
                            ip = state.deviceIp,
                            hapticEnabled = hapticEnabled,
                        )
                        HairlineDivider()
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
                                    status = if (state.receiverCount > 0) {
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
                                text = state.presetLabel,
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkSecondary,
                            )
                        }
                        HairlineDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LedIndicatorDot(
                                status = if (state.receiverCount > 0) {
                                    LedStatus.LIVE
                                } else {
                                    LedStatus.IDLE
                                },
                            )
                            Text(
                                text = when (state.receiverCount) {
                                    0 -> stringResource(R.string.direct_listeners_zero)
                                    1 -> stringResource(R.string.direct_listeners_one)
                                    else -> stringResource(
                                        R.string.direct_listeners_many,
                                        state.receiverCount,
                                    )
                                },
                                style = SoundShareThemeTokens.tabular.statMd,
                                color = colors.inkPrimary,
                            )
                        }
                    }

                    state.banners.take(2).forEach { banner ->
                        InlineBanner(
                            banner = banner,
                            onAction = if (banner.actionLabel != null) {
                                { onBannerAction(banner) }
                            } else {
                                null
                            },
                            onDismiss = if (banner.dismissible) {
                                { onDismissBanner(banner) }
                            } else {
                                null
                            },
                        )
                    }

                    state.nowPlaying?.let { np ->
                        DirectNowPlayingCard(nowPlaying = np)
                    }

                    state.telemetry?.let { summary ->
                        CollapsibleTelemetryStrip(telemetry = summary)
                    }
                }
            }
        },
        thumbContent = {
            when (state) {
                is DirectSendUiState.Idle -> {
                    val presets = state.presets.ifEmpty { defaultPresets }
                    val selectedPreset = presets.firstOrNull { it.index == state.selectedPresetIndex }
                        ?: presets.getOrElse(DirectPresets.DEFAULT_INDEX) { presets.first() }

                    DirectQualityPresetRow(
                        selectedPreset = selectedPreset,
                        onClick = { showPresetSheet = true },
                    )
                    PrimaryActionButton(
                        label = stringResource(R.string.direct_start_casting),
                        icon = Icons.Rounded.Podcasts,
                        onClick = onStartCasting,
                        hapticEnabled = hapticEnabled,
                    )

                    if (showPresetSheet) {
                        DirectQualityPresetSheet(
                            presets = presets,
                            selectedIndex = selectedPreset.index,
                            onSelectPreset = onSelectPreset,
                            onDismiss = { showPresetSheet = false },
                        )
                    }
                }

                is DirectSendUiState.Live -> {
                    if (state.nowPlaying != null) {
                        TransportCluster(
                            isPlaying = !state.nowPlaying.isPaused,
                            onPlayPause = onTogglePlayPause,
                            onPrev = null,
                            onNext = null,
                            hapticEnabled = hapticEnabled,
                        )
                    }

                    MirroredActionRow(
                        secondaryContent = {
                            HoldToStopButton(
                                label = stringResource(R.string.direct_stop_casting),
                                connectedCount = state.receiverCount,
                                onStopConfirmed = onStopCasting,
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier.weight(1.25f),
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
                                modifier = Modifier.weight(0.75f),
                            )
                        },
                    )

                    RoomChatSheet(
                        visible = showChatSheet,
                        messages = state.chatMessages,
                        listenerCount = state.receiverCount,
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
private fun DirectSendIdlePreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        DirectSendScreen(
            state = DirectSendUiState.Idle(
                deviceIp = "192.168.1.42",
                selectedPresetIndex = 2,
            ),
            onBack = {},
            onSelectPreset = {},
            onStartCasting = {},
            onStopCasting = {},
            onTogglePlayPause = {},
            onRetryConsent = {},
            onDismissConsentError = {},
            onSendChatMessage = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DirectSendConsentErrorPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.LIGHT) {
        DirectSendScreen(
            state = DirectSendUiState.Idle(
                deviceIp = "192.168.1.42",
                selectedPresetIndex = 2,
                consentError = InlineBannerModel(
                    message = "Casting needs permission to capture audio",
                    detail = "Allow screen and audio capture when prompted so other phones can listen.",
                    tone = BannerTone.ERROR,
                    actionLabel = "Try again",
                    dismissible = true,
                ),
            ),
            onBack = {},
            onSelectPreset = {},
            onStartCasting = {},
            onStopCasting = {},
            onTogglePlayPause = {},
            onRetryConsent = {},
            onDismissConsentError = {},
            onSendChatMessage = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun DirectSendLivePreview() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.DARK,
        ergonomics = SoundShareErgonomics(isLeftHanded = true),
    ) {
        DirectSendScreen(
            state = DirectSendUiState.Live(
                deviceIp = "192.168.1.42",
                presetLabel = "Balanced · 48 kHz Stereo 16-bit",
                connectionStatus = "Casting live",
                receiverCount = 2,
                nowPlaying = DirectNowPlaying(
                    title = "Blurred",
                    subtitle = "Kiasmos · Blurred EP",
                    elapsedText = "01:42",
                    isLive = true,
                    isPaused = false,
                    hasAlbumArt = true,
                ),
                telemetry = TelemetrySummary(
                    headline = "48.0 kHz · 912 kbps · 9 ms",
                    metrics = listOf(
                        TelemetryMetric("Bitrate", "912 kbps"),
                        TelemetryMetric("Total sent", "34.2 MB"),
                        TelemetryMetric("Duration", "03:12"),
                        TelemetryMetric("Sample rate", "48.0 kHz"),
                        TelemetryMetric("Format", "PCM 16-bit"),
                        TelemetryMetric("Latency", "9 ms", LedStatus.WARNING),
                    ),
                    warningHighlight = true,
                ),
                chatMessages = listOf(
                    DirectChatMessage(1L, "192.168.1.88", "Living room phone is synced.", "23:41", isSelf = false, isSystem = false),
                    DirectChatMessage(2L, "You", "Streaming Balanced 48 kHz.", "23:42", isSelf = true, isSystem = false),
                ),
                unreadChatCount = 2,
                banners = listOf(
                    InlineBannerModel(
                        message = "96 kHz capture not supported on this phone — streaming 48 kHz / 16-bit",
                        tone = BannerTone.WARNING,
                        dismissible = true,
                    ),
                ),
            ),
            onBack = {},
            onSelectPreset = {},
            onStartCasting = {},
            onStopCasting = {},
            onTogglePlayPause = {},
            onRetryConsent = {},
            onDismissConsentError = {},
            onSendChatMessage = {},
        )
    }
}
