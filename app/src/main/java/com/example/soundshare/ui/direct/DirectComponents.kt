package com.example.soundshare.ui.direct

import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Radar
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.SessionFooterBar
import com.example.soundshare.ui.components.SessionSecurityIcons
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.state.DirectChatMessage
import com.example.soundshare.ui.state.DirectNowPlaying
import com.example.soundshare.ui.state.DirectQualityPreset
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.delay

/**
 * Mandatory security cue for all Direct screens (Send, Receive, Two-Way).
 * Direct streams are unencrypted TCP/UDP on LAN; never render a closed lock icon.
 */
@Composable
fun DirectSecurityNotice(
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, top = 4.dp, end = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = SessionSecurityIcons.Unencrypted,
            contentDescription = null,
            tint = colors.ledWarning,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = stringResource(R.string.direct_security_notice),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )
    }
}

internal fun isNonZeroElapsedText(raw: String): Boolean {
    val trimmed = raw.trim()
    return trimmed.isNotBlank() &&
        trimmed != "0:00" &&
        trimmed != "00:00" &&
        trimmed != "0:00:00" &&
        trimmed != "00:00:00" &&
        trimmed != "--"
}

/**
 * Shared live-session status header wrapping gracefully at large font scales so status copy is
 * never crushed down to an ellipsis beside role/status pills and elapsed time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DirectStatusHeaderRow(
    ledStatus: LedStatus,
    statusText: String,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeColor: Color = SoundShareThemeTokens.colors.inkSecondary,
    elapsedText: String = "",
) {
    val colors = SoundShareThemeTokens.colors
    val showElapsed = isNonZeroElapsedText(elapsedText)
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = statusText,
            style = MaterialTheme.typography.titleMedium,
            color = if (ledStatus == LedStatus.ERROR) colors.ledError else colors.inkPeak,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterVertically),
        )
        if (!badgeText.isNullOrBlank() || showElapsed) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                if (!badgeText.isNullOrBlank()) {
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = colors.toneHighlight,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            color = badgeColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
                if (showElapsed) {
                    Text(
                        text = elapsedText.trim(),
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

/**
 * Tap-to-copy IP address row styled after Stitch stream_host/code.html.
 */
@Composable
fun DirectIpCopyRow(
    label: String,
    ip: String,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600L)
            copied = false
        }
    }

    val hasIp = ip.isNotBlank()
    val copyCd = stringResource(R.string.direct_cd_copy_ip)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(enabled = hasIp, role = Role.Button) {
                clipboard.setText(AnnotatedString(ip.trim()))
                if (hapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                copied = true
            }
            .semantics {
                if (hasIp) contentDescription = "$label, $ip, $copyCd"
            }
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
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = ip.ifBlank { stringResource(R.string.direct_ip_unavailable) },
                style = SoundShareThemeTokens.tabular.statMd,
                color = if (hasIp) colors.inkPeak else colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (hasIp) {
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgElevated,
                border = BorderStroke(
                    SoundShareThemeTokens.spacing.hairline,
                    if (copied) colors.ledSuccess else colors.border,
                ),
            ) {
                Text(
                    text = stringResource(
                        if (copied) R.string.direct_copied else R.string.direct_tap_to_copy,
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (copied) colors.ledSuccess else colors.inkSecondary,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

/**
 * Stitch-styled Now Playing focal SurfaceSection.
 * No seek bar is rendered because Direct modes stream live audio.
 */
@Composable
fun DirectNowPlayingCard(
    nowPlaying: DirectNowPlaying,
    modifier: Modifier = Modifier,
    statusPrefix: String? = null,
) {
    val colors = SoundShareThemeTokens.colors
    val statusLed = when {
        nowPlaying.isPaused -> LedStatus.IDLE
        nowPlaying.isLive -> LedStatus.LIVE
        else -> LedStatus.IDLE
    }
    val playLabel = stringResource(
        if (nowPlaying.isPaused) R.string.direct_now_playing_paused else R.string.direct_now_playing_live,
    )
    val fullStatus = if (!statusPrefix.isNullOrBlank()) {
        "$statusPrefix · $playLabel"
    } else {
        playLabel
    }

    SurfaceSection(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(SoundShareCorners.inset)
                    .background(colors.bgRecessed)
                    .border(
                        width = SoundShareThemeTokens.spacing.hairline,
                        color = colors.border,
                        shape = SoundShareCorners.inset,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (nowPlaying.hasAlbumArt) {
                        Icons.Rounded.Album
                    } else {
                        Icons.Rounded.MusicNote
                    },
                    contentDescription = stringResource(R.string.direct_cd_album_art),
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(26.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = fullStatus,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (statusLed == LedStatus.ERROR) colors.ledError else colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (nowPlaying.elapsedText.isNotBlank()) {
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkMuted,
                        )
                        Text(
                            text = nowPlaying.elapsedText,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
                Text(
                    text = nowPlaying.title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (nowPlaying.subtitle.isNotBlank()) {
                    Text(
                        text = nowPlaying.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Numeric-and-dots IPv4 entry + Scan button + Recent IP chips inside one SurfaceSection.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DirectIpEntrySection(
    hostIpInput: String,
    onHostIpChange: (String) -> Unit,
    recentIps: List<String>,
    isScanning: Boolean,
    onScan: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    TonalSurfaceCard(
        modifier = modifier,
        contentPadding = PaddingValues(0.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.direct_host_ip_label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(SoundShareCorners.inset)
                        .background(colors.toneRaised)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Lan,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            if (hostIpInput.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.direct_ip_hint),
                                    style = SoundShareThemeTokens.tabular.statMd,
                                    color = colors.inkMuted,
                                    maxLines = 1,
                                )
                            }
                            BasicTextField(
                                value = hostIpInput,
                                onValueChange = { raw ->
                                    onHostIpChange(DirectViewModel.sanitizeIpv4Input(raw))
                                },
                                singleLine = true,
                                textStyle = SoundShareThemeTokens.tabular.statMd.copy(
                                    color = colors.inkPeak,
                                ),
                                cursorBrush = SolidColor(colors.inkPeak),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Decimal,
                                    imeAction = ImeAction.Done,
                                ),
                                keyboardActions = KeyboardActions(
                                    onDone = { onSubmit() },
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.toneHighlight,
                    modifier = Modifier
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(SoundShareCorners.pill)
                        .clickable(enabled = !isScanning, role = Role.Button, onClick = onScan),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Radar,
                            contentDescription = null,
                            tint = if (isScanning) colors.inkMuted else colors.inkPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(
                                if (isScanning) R.string.direct_scanning else R.string.direct_scan,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isScanning) colors.inkSecondary else colors.inkPrimary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (recentIps.isNotEmpty()) {
            HairlineDivider()
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.direct_recent_ips),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    recentIps.forEach { ip ->
                        val selectedIp = ip == hostIpInput
                        Surface(
                            shape = SoundShareCorners.chip,
                            color = if (selectedIp) colors.toneHighlight else colors.toneRaised,
                            border = if (selectedIp) {
                                BorderStroke(1.5.dp, colors.inkPrimary)
                            } else {
                                null
                            },
                            modifier = Modifier
                                .heightIn(min = spacing.minTouchTarget)
                                .clip(SoundShareCorners.chip)
                                .semantics { selected = selectedIp }
                                .clickable(role = Role.Button) { onHostIpChange(ip) },
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = ip,
                                    style = SoundShareThemeTokens.tabular.statSm,
                                    color = if (selectedIp) colors.inkPeak else colors.inkPrimary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Flat single-surface live peer/host status card without nested inset boxes.
 */
@Composable
internal fun DirectPeerStatusCard(
    isConnected: Boolean,
    statusText: String,
    ipLabel: String,
    ipValue: String,
    modifier: Modifier = Modifier,
    badgeText: String? = null,
    badgeColor: Color = SoundShareThemeTokens.colors.inkSecondary,
    elapsedText: String = "",
    testTag: String = "direct_peer_status_card",
) {
    val colors = SoundShareThemeTokens.colors

    TonalSurfaceCard(
        modifier = modifier.testTag(testTag),
        contentPadding = PaddingValues(16.dp),
    ) {
        DirectStatusHeaderRow(
            ledStatus = if (isConnected) LedStatus.LIVE else LedStatus.CONNECTING,
            statusText = statusText,
            badgeText = badgeText,
            badgeColor = badgeColor,
            elapsedText = elapsedText,
        )

        Spacer(modifier = Modifier.height(10.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Lan,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = ipLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Text(
                    text = ipValue,
                    style = SoundShareThemeTokens.tabular.statMd,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Shared side-by-side live Direct session footer placing the destructive Stop/Leave control
 * beside the secondary-styled Chat action pill and managing the Room Chat modal sheet.
 */
@Composable
internal fun DirectLiveFooterBar(
    destructiveLabel: String,
    connectedCount: Int,
    unreadChatCount: Int,
    chatMessages: List<DirectChatMessage>,
    onDestructiveConfirmed: () -> Unit,
    onOpenChat: () -> Unit,
    onSendChatMessage: (String) -> Unit,
    modifier: Modifier = Modifier,
    listenerCount: Int? = null,
    hapticEnabled: Boolean = true,
) {
    var showChatSheet by remember { mutableStateOf(false) }
    val chatCd = if (unreadChatCount > 0) {
        stringResource(R.string.direct_cd_chat_unread, unreadChatCount)
    } else {
        stringResource(R.string.direct_cd_chat)
    }

    SessionFooterBar(
        destructiveLabel = destructiveLabel,
        connectedCount = connectedCount,
        onDestructiveConfirmed = onDestructiveConfirmed,
        primaryLabel = stringResource(R.string.direct_chat),
        primaryIcon = Icons.Rounded.Forum,
        onPrimaryClick = {
            onOpenChat()
            showChatSheet = true
        },
        primaryBadgeCount = unreadChatCount,
        primarySecondaryStyle = true,
        primaryContentDescription = chatCd,
        hapticEnabled = hapticEnabled,
        modifier = modifier,
    )

    RoomChatSheet(
        visible = showChatSheet,
        messages = chatMessages,
        listenerCount = listenerCount,
        onSendMessage = onSendChatMessage,
        onDismiss = { showChatSheet = false },
    )
}

/**
 * Thumb-zone quality preset selector row opening the 7-preset ModalBottomSheet.
 */
@Composable
fun DirectQualityPresetRow(
    selectedPreset: DirectQualityPreset,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors

    TonalSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(SoundShareCorners.surface)
            .clickable(role = Role.Button, onClick = onClick),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(SoundShareCorners.inset)
                    .background(colors.toneRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${stringResource(R.string.direct_quality_label)} · ${selectedPreset.name}",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = selectedPreset.detail,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Stitch-styled ModalBottomSheet displaying the 7 Direct audio quality presets.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DirectQualityPresetSheet(
    presets: List<DirectQualityPreset>,
    selectedIndex: Int,
    onSelectPreset: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bgSurface,
        contentColor = colors.inkPrimary,
        scrimColor = colors.scrim,
        shape = SoundShareCorners.sheet,
        dragHandle = null,
    ) {
        DirectQualityPresetSheetContent(
            presets = presets,
            selectedIndex = selectedIndex,
            onSelectPreset = onSelectPreset,
            onDismiss = onDismiss,
        )
    }
}

@Composable
internal fun DirectQualityPresetSheetContent(
    presets: List<DirectQualityPreset>,
    selectedIndex: Int,
    onSelectPreset: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val leftHanded = SoundShareThemeTokens.ergonomics.isLeftHanded

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.bgSurface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.direct_quality_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.direct_quality_sheet_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.cd_dismiss),
                    tint = colors.inkSecondary,
                )
            }
        }
        HairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            presets.forEachIndexed { idx, preset ->
                if (idx > 0) HairlineDivider()
                val isSelected = preset.index == selectedIndex
                val checkIcon: @Composable () -> Unit = {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = colors.inkPeak,
                            modifier = Modifier.size(20.dp),
                        )
                    } else {
                        Spacer(modifier = Modifier.size(20.dp))
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .background(if (isSelected) colors.bgElevated else colors.bgSurface)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.RadioButton) {
                            onSelectPreset(preset.index)
                            onDismiss()
                        }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (leftHanded) {
                        checkIcon()
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (isSelected) colors.inkPeak else colors.inkPrimary,
                        )
                        Text(
                            text = preset.detail,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                        )
                    }
                    if (!leftHanded) {
                        checkIcon()
                    }
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}

/**
 * Stitch-styled ModalBottomSheet for Room Chat.
 * Features hairline-divided message list, #07090A pill input, and #CAC1BC send circle.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoomChatSheet(
    visible: Boolean,
    messages: List<DirectChatMessage>,
    onSendMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    listenerCount: Int? = null,
) {
    if (!visible) return
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.bgSurface,
        contentColor = colors.inkPrimary,
        scrimColor = colors.scrim,
        shape = SoundShareCorners.sheet,
        dragHandle = null,
        modifier = modifier,
    ) {
        RoomChatSheetContent(
            messages = messages,
            listenerCount = listenerCount,
            onSendMessage = onSendMessage,
            onDismiss = onDismiss,
        )
    }
}

/**
 * Inner Room Chat content separated from [ModalBottomSheet] so @Preview and Roborazzi tests
 * can render and snapshot the sheet deterministically in the main Compose tree.
 */
@Composable
fun RoomChatSheetContent(
    messages: List<DirectChatMessage>,
    onSendMessage: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    listenerCount: Int? = null,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current
    var draft by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.lastIndex)
        }
    }

    val sendAction = {
        val text = draft.trim()
        if (text.isNotEmpty()) {
            if (hapticEnabled) {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            onSendMessage(text)
            draft = ""
        }
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.sheet,
        color = colors.bgSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 32.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(colors.border),
                )
            }

            // Header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Forum,
                        contentDescription = null,
                        tint = colors.inkPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.direct_chat_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (listenerCount != null && listenerCount > 0) {
                        val listenerSuffix = if (listenerCount == 1) {
                            stringResource(R.string.direct_chat_listeners_one)
                        } else {
                            stringResource(R.string.direct_chat_listeners_many, listenerCount)
                        }
                        Text(
                            text = listenerSuffix,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.direct_chat_close),
                        tint = colors.inkSecondary,
                    )
                }
            }

            HairlineDivider()

            // Hairline-divided message list
            if (messages.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 140.dp)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(R.string.direct_chat_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 320.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                ) {
                    itemsIndexed(
                        items = messages,
                        key = { _, msg -> msg.id },
                    ) { index, msg ->
                        if (index > 0) {
                            HairlineDivider()
                        }
                        ChatMessageRow(message = msg)
                    }
                }
            }

            HairlineDivider()

            // #07090A pill input + #CAC1BC send circle on #0D1112 footer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.bgCanvas)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = spacing.minTouchTarget)
                        .clip(SoundShareCorners.pill)
                        .background(colors.bgRecessed)
                        .border(spacing.hairline, colors.border, SoundShareCorners.pill)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            text = stringResource(R.string.direct_chat_placeholder),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkMuted,
                            maxLines = 1,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPeak),
                        cursorBrush = SolidColor(colors.inkPeak),
                        maxLines = 3,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { sendAction() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                val canSend = draft.trim().isNotEmpty()
                val sendCd = stringResource(R.string.direct_chat_send)
                Box(
                    modifier = Modifier
                        .size(spacing.minTouchTarget)
                        .clip(CircleShape)
                        .semantics { contentDescription = sendCd }
                        .clickable(
                            enabled = canSend,
                            role = Role.Button,
                            onClick = sendAction,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = if (canSend) colors.inkPrimary else colors.bgElevated,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                tint = if (canSend) colors.onPrimaryFill else colors.inkMuted,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatMessageRow(message: DirectChatMessage) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (message.isSystem) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    modifier = Modifier.weight(1f),
                )
                if (message.timestamp.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = message.timestamp,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (message.isSelf) {
                        stringResource(R.string.direct_chat_you)
                    } else {
                        message.sender
                    },
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = if (message.isSelf) colors.inkPeak else colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (message.timestamp.isNotBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = message.timestamp,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                    )
                }
            }
            Text(
                text = message.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (message.isSelf) colors.inkPeak else colors.inkSecondary,
            )
        }
    }
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true, widthDp = 390, heightDp = 500)
@Composable
private fun RoomChatSheetPreview() {
    com.example.soundshare.ui.theme.SoundShareTheme(
        themeMode = com.example.soundshare.ui.theme.SoundShareThemeMode.DARK,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(SoundShareThemeTokens.colors.scrim)
                .padding(top = 48.dp),
            contentAlignment = Alignment.BottomCenter,
        ) {
            RoomChatSheetContent(
                messages = listOf(
                    DirectChatMessage(1L, "192.168.1.88", "Living room speaker is synced.", "23:41", isSelf = false, isSystem = false),
                    DirectChatMessage(2L, "You", "Streaming Balanced 48 kHz.", "23:42", isSelf = true, isSystem = false),
                ),
                listenerCount = 2,
                onSendMessage = {},
                onDismiss = {},
            )
        }
    }
}
