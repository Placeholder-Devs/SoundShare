package com.example.soundshare.ui.direct

import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SessionInviteCard
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.party.TrackMetadataFormatter
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DirectChatMessage
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectSendUiState
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

private val DIRECT_TECHNICAL_STATUS_REGEX = Regex(
    """(?i)(?:\bport\s*\d+\b|\d+(?:\.\d+)?\s*k?hz|\b\d+-bit\b|\bpcm\b|\bflac\b|\blossless\b|\[hi-?res\]|\bmbps\b|\bfull\s+duplex(?:\s+stream)?\b|\bstereo\s*·\s*\d+-bit\b)""",
)

private val DIRECT_FALLBACK_STREAM_TITLE_REGEX = Regex(
    """^(?:audio\s+stream|incoming\s+stream|full\s+duplex\s+stream|hi-?res\s+stream|soundshare\s+stream|\d+(?:\.\d+)?\s*k?hz(?:\s+hi-?res)?\s+stream)$""",
    RegexOption.IGNORE_CASE,
)

internal fun sanitizeDirectStatus(
    rawStatus: String,
    fallbackStatus: String,
): String {
    val trimmed = rawStatus.trim()
    return if (trimmed.isBlank() || DIRECT_TECHNICAL_STATUS_REGEX.containsMatchIn(trimmed)) {
        fallbackStatus
    } else {
        trimmed
    }
}

internal fun resolveHeroTrackMetadata(nowPlaying: DirectNowPlaying?): Pair<String, String>? {
    if (nowPlaying == null) return null
    val rawTitle = nowPlaying.title.trim()
    if (rawTitle.isBlank() || DIRECT_FALLBACK_STREAM_TITLE_REGEX.matches(rawTitle)) {
        return null
    }
    val cleanSub = TrackMetadataFormatter.sanitizeTechnicalSubtitle(nowPlaying.subtitle)
    val formatted = TrackMetadataFormatter.format(rawTitle = rawTitle, rawArtist = cleanSub)
    return formatted.title to formatted.artist
}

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
    @Suppress("UNUSED_PARAMETER")
    val unusedToggle = onTogglePlayPause
    val defaultPresets = rememberDirectPresets()
    val view = LocalView.current
    var showPresetSheet by remember { mutableStateOf(false) }

    SoundShareSessionFrame(
        title = stringResource(R.string.direct_send_title),
        modifier = modifier,
        onBack = onBack,
        onOverflowClick = onOverflowClick,
        readingContent = {
            DirectSecurityNotice()

            when (state) {
                is DirectSendUiState.Idle -> {
                    TonalSurfaceCard(contentPadding = PaddingValues(0.dp)) {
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
                    val hasListeners = state.receiverCount > 0
                    val listenerLabel = when (state.receiverCount) {
                        0 -> stringResource(R.string.direct_listeners_zero)
                        1 -> stringResource(R.string.direct_listeners_one)
                        else -> stringResource(
                            R.string.direct_listeners_many,
                            state.receiverCount,
                        )
                    }
                    val waitingListenerTitle = stringResource(R.string.direct_waiting_listener_title)
                    val liveStreamingLabel = stringResource(R.string.direct_live_streaming_label)
                    val cleanStatus = sanitizeDirectStatus(
                        rawStatus = state.connectionStatus,
                        fallbackStatus = if (hasListeners) liveStreamingLabel else waitingListenerTitle,
                    )
                    val heroStatusTitle = when {
                        !hasListeners && cleanStatus.contains("wait", ignoreCase = true) ->
                            waitingListenerTitle
                        hasListeners && cleanStatus.contains("listener", ignoreCase = true) ->
                            liveStreamingLabel
                        else -> cleanStatus
                    }
                    val presetNameOnly = remember(state.presetLabel) {
                        state.presetLabel.substringBefore("·").trim().takeIf {
                            it.isNotBlank() && !DIRECT_TECHNICAL_STATUS_REGEX.containsMatchIn(it)
                        }
                    }
                    val trackMeta = remember(state.nowPlaying) {
                        resolveHeroTrackMetadata(state.nowPlaying)
                    }

                    SessionInviteCard(
                        hostIp = state.deviceIp,
                        connectedCount = state.receiverCount,
                        modeSlug = "direct_send",
                        hostName = stringResource(R.string.direct_send_title),
                        title = stringResource(R.string.direct_invite_title),
                        ipLabel = stringResource(R.string.direct_listening_ip_label),
                        statusSubtitle = listenerLabel,
                        hapticEnabled = hapticEnabled,
                        testTagPrefix = "direct_send_invite",
                    )

                    DirectLiveHeroCard(
                        isActive = hasListeners,
                        isPaused = state.nowPlaying?.isPaused == true,
                        statusTitle = heroStatusTitle,
                        heroHeadline = "",
                        heroBody = if (hasListeners) {
                            stringResource(R.string.direct_capturing_audio)
                        } else {
                            stringResource(R.string.direct_waiting_listener_body)
                        },
                        heroIcon = Icons.Rounded.Cast,
                        secondaryBadge = presetNameOnly,
                        elapsedText = state.nowPlaying?.elapsedText.orEmpty(),
                        trackMetadata = if (hasListeners) trackMeta else null,
                        testTag = "direct_send_hero_card",
                    )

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
                        icon = Icons.Rounded.Cast,
                        onClick = onStartCasting,
                        hapticEnabled = hapticEnabled,
                    )

                    if (showPresetSheet) {
                        DirectQualityPresetSheet(
                            presets = presets,
                            selectedIndex = selectedPreset.index,
                            onSelectPreset = { index ->
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                onSelectPreset(index)
                            },
                            onDismiss = { showPresetSheet = false },
                        )
                    }
                }

                is DirectSendUiState.Live -> {
                    DirectLiveFooterBar(
                        destructiveLabel = stringResource(R.string.direct_stop_casting),
                        connectedCount = state.receiverCount,
                        unreadChatCount = state.unreadChatCount,
                        chatMessages = state.chatMessages,
                        listenerCount = state.receiverCount,
                        onDestructiveConfirmed = onStopCasting,
                        onOpenChat = onOpenChat,
                        onSendChatMessage = onSendChatMessage,
                        hapticEnabled = hapticEnabled,
                    )
                }
            }
        },
    )
}

/**
 * Shared tonal hero visualizer card replacing empty black voids in live Direct states.
 * Shows concentric animated radar rings while waiting for a peer and balanced equalizer bars
 * when live audio is actively flowing, honoring [SoundShareThemeTokens.reducedMotion].
 */
@Composable
internal fun DirectLiveHeroCard(
    isActive: Boolean,
    isPaused: Boolean,
    statusTitle: String?,
    heroHeadline: String,
    heroBody: String,
    heroIcon: ImageVector,
    modifier: Modifier = Modifier,
    secondaryBadge: String? = null,
    elapsedText: String = "",
    trackMetadata: Pair<String, String>? = null,
    testTag: String = "direct_live_hero_card",
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val ledStatus = when {
        !isActive -> LedStatus.CONNECTING
        isPaused -> LedStatus.IDLE
        else -> LedStatus.LIVE
    }

    TonalSurfaceCard(
        modifier = modifier.testTag(testTag),
        contentPadding = PaddingValues(16.dp),
    ) {
        if (!statusTitle.isNullOrBlank()) {
            DirectStatusHeaderRow(
                ledStatus = ledStatus,
                statusText = statusTitle,
                badgeText = secondaryBadge,
                elapsedText = elapsedText,
            )

            Spacer(modifier = Modifier.height(12.dp))
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (!isActive) {
                DirectWaitingRadarVisual(
                    icon = heroIcon,
                    accentColor = colors.ledWarning,
                    reducedMotion = reducedMotion,
                    contentDescription = heroHeadline.ifBlank { statusTitle.orEmpty() },
                )
            } else {
                DirectEqualizerHeroVisual(
                    icon = heroIcon,
                    isStreaming = !isPaused,
                    accentColor = colors.ledSuccess,
                    reducedMotion = reducedMotion,
                    contentDescription = trackMetadata?.first ?: heroHeadline.ifBlank { statusTitle.orEmpty() },
                )
            }

            if (trackMetadata != null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = trackMetadata.first,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (trackMetadata.second.isNotBlank()) {
                        Text(
                            text = trackMetadata.second,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            } else if (heroHeadline.isNotBlank() || heroBody.isNotBlank()) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (heroHeadline.isNotBlank()) {
                        Text(
                            text = heroHeadline,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.inkPeak,
                            textAlign = TextAlign.Center,
                        )
                    }
                    if (heroBody.isNotBlank()) {
                        Text(
                            text = heroBody,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DirectWaitingRadarVisual(
    icon: ImageVector,
    accentColor: Color,
    reducedMotion: Boolean,
    contentDescription: String,
) {
    val colors = SoundShareThemeTokens.colors
    val ring1Progress: Float
    val ring2Progress: Float
    if (!reducedMotion) {
        val transition = rememberInfiniteTransition(label = "direct_waiting_radar")
        val p1 by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "radar_ring_1",
        )
        ring1Progress = p1
        ring2Progress = (p1 + 0.5f) % 1f
    } else {
        ring1Progress = 0.25f
        ring2Progress = 0.65f
    }

    Box(
        modifier = Modifier
            .size(84.dp)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minR = size.minDimension * 0.28f
            val maxR = size.minDimension * 0.48f
            val strokePx = 1.5.dp.toPx()

            listOf(ring1Progress, ring2Progress).forEach { progress ->
                val radius = minR + (maxR - minR) * progress
                val alpha = if (reducedMotion) 0.22f else (1f - progress) * 0.40f
                drawCircle(
                    color = accentColor.copy(alpha = alpha),
                    radius = radius,
                    style = Stroke(width = strokePx),
                )
            }
        }

        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(colors.toneHighlight),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkPeak,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun DirectEqualizerHeroVisual(
    icon: ImageVector,
    isStreaming: Boolean,
    accentColor: Color,
    reducedMotion: Boolean,
    contentDescription: String,
) {
    val colors = SoundShareThemeTokens.colors
    val phaseA: Float
    val phaseB: Float
    val phaseC: Float
    if (isStreaming && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "direct_live_eq")
        val a by transition.animateFloat(
            initialValue = 0.34f,
            targetValue = 1.0f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 540, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq_a",
        )
        val b by transition.animateFloat(
            initialValue = 0.96f,
            targetValue = 0.32f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 680, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq_b",
        )
        val c by transition.animateFloat(
            initialValue = 0.42f,
            targetValue = 0.92f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "eq_c",
        )
        phaseA = a
        phaseB = b
        phaseC = c
    } else {
        phaseA = if (isStreaming) 0.72f else 0.24f
        phaseB = if (isStreaming) 0.92f else 0.24f
        phaseC = if (isStreaming) 0.56f else 0.24f
    }

    val barWeights = listOf(
        phaseC * 0.75f,
        phaseA * 0.90f,
        phaseB,
        (phaseA + phaseC) * 0.5f,
        phaseB * 0.92f,
        phaseC * 0.86f,
        phaseA * 0.65f,
    )

    Surface(
        shape = SoundShareCorners.pill,
        color = colors.toneHighlight,
        modifier = Modifier.semantics { this.contentDescription = contentDescription },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isStreaming) accentColor else colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                barWeights.forEachIndexed { idx, level ->
                    val barColor = when {
                        !isStreaming -> colors.inkMuted
                        idx in 2..4 -> accentColor
                        else -> colors.inkPrimary
                    }
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(26.dp)
                            .graphicsLayer {
                                scaleY = level.coerceIn(0.22f, 1.0f)
                            }
                            .clip(SoundShareCorners.pill)
                            .background(barColor),
                    )
                }
            }
        }
    }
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
