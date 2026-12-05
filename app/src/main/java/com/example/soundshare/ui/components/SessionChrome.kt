package com.example.soundshare.ui.components

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GppMaybe
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.delay

/**
 * Canonical security icons across all screens:
 * closed padlock for encrypted modes, unambiguous warning shield for unencrypted LAN streams.
 */
object SessionSecurityIcons {
    val Encrypted: ImageVector = Icons.Rounded.Lock
    val Unencrypted: ImageVector = Icons.Rounded.GppMaybe
}

/**
 * Flat tonal card (#121516 in dark, #FBF8F3 in light) using tonal elevation steps
 * instead of heavy nested hairline borders.
 */
@Composable
fun TonalSurfaceCard(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    containerColor: Color = SoundShareThemeTokens.colors.toneBase,
    showSubtlePerimeter: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.surface,
        color = containerColor,
        border = if (showSubtlePerimeter) {
            BorderStroke(
                SoundShareThemeTokens.spacing.hairline,
                colors.border.copy(alpha = if (colors.isDark) 0.25f else 0.4f),
            )
        } else {
            null
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content,
        )
    }
}

/**
 * Nested secondary tonal block (#181C1E in dark, #F1ECE4 in light) without any outline border.
 */
@Composable
fun TonalInsetPanel(
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    containerColor: Color = SoundShareThemeTokens.colors.toneRaised,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(SoundShareCorners.inset)
            .background(containerColor)
            .padding(contentPadding),
        content = content,
    )
}

/**
 * Compact security status pill used in Host sheet and host cards.
 */
@Composable
fun SessionSecurityBadge(
    isEncrypted: Boolean,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val tint = if (isEncrypted) colors.ledSuccess else colors.ledWarning
    Surface(
        modifier = modifier,
        shape = SoundShareCorners.pill,
        color = colors.toneHighlight,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (isEncrypted) SessionSecurityIcons.Encrypted else SessionSecurityIcons.Unencrypted,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = tint,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

/**
 * Unified collapsible Invite card shared across Party, 5.1 Surround, Cast, and Two-way audio.
 *
 * - Displays a sleek single-line header when collapsed, showing inline summary only while collapsed
 *   so pairing code / IP are never duplicated when expanded.
 * - Renders a single standardized Copy button and a single QR modal trigger when a 6-digit code
 *   and Host IP are available.
 * - Auto-collapses once 1 or more peers connect.
 */
@Composable
fun SessionInviteCard(
    hostIp: String,
    connectedCount: Int,
    modeSlug: String,
    hostName: String,
    modifier: Modifier = Modifier,
    title: String = stringResource(R.string.party_invite_title),
    pairingCode: String = "",
    ipLabel: String = stringResource(R.string.party_host_ip_label),
    statusSubtitle: String? = null,
    onRotateCode: (() -> Unit)? = null,
    hapticEnabled: Boolean = true,
    testTagPrefix: String = "session_invite",
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current

    var expanded by rememberSaveable(modeSlug) { mutableStateOf(connectedCount == 0) }
    var lastConnectedCount by rememberSaveable(modeSlug) { mutableIntStateOf(connectedCount) }
    var copiedPrimary by remember { mutableStateOf(false) }
    var copiedIpOnly by remember { mutableStateOf(false) }
    var showQrDialog by rememberSaveable(modeSlug) { mutableStateOf(false) }

    LaunchedEffect(connectedCount) {
        if (lastConnectedCount == 0 && connectedCount >= 1) {
            expanded = false
        } else if (lastConnectedCount >= 1 && connectedCount == 0) {
            expanded = true
        }
        lastConnectedCount = connectedCount
    }

    LaunchedEffect(copiedPrimary) {
        if (copiedPrimary) {
            delay(1600L)
            copiedPrimary = false
        }
    }
    LaunchedEffect(copiedIpOnly) {
        if (copiedIpOnly) {
            delay(1600L)
            copiedIpOnly = false
        }
    }

    val cleanDigits = pairingCode.filter { it.isDigit() }.take(6)
    val hasValidCode = cleanDigits.length == 6
    val spacedCode = if (hasValidCode) FsProtocol.spacedCode(cleanDigits) else pairingCode.trim()
    val cleanIp = hostIp.trim()
    val canCopyPrimary = hasValidCode || cleanIp.isNotBlank()
    val canShowQr = hasValidCode && cleanIp.isNotBlank()
    val collapsedSummary = when {
        hasValidCode && cleanIp.isNotBlank() -> "$spacedCode · $cleanIp"
        hasValidCode -> spacedCode
        cleanIp.isNotBlank() -> cleanIp
        else -> stringResource(R.string.party_host_ip_unknown)
    }

    val copyButtonBg by animateColorAsState(
        targetValue = if (copiedPrimary) colors.ledSuccess.copy(alpha = 0.2f) else colors.toneHighlight,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 180),
        label = "invite_copy_bg",
    )

    TonalSurfaceCard(
        modifier = modifier.testTag("${testTagPrefix}_card"),
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(SoundShareCorners.inset)
                .clickable(role = Role.Button) {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    expanded = !expanded
                }
                .testTag("${testTagPrefix}_header"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.inkPeak,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (!expanded) {
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkMuted,
                        )
                        Text(
                            text = collapsedSummary,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = if (copiedPrimary) colors.ledSuccess else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                }
                if (!expanded && !statusSubtitle.isNullOrBlank()) {
                    Text(
                        text = statusSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (canCopyPrimary) {
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = copyButtonBg,
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .clip(SoundShareCorners.pill)
                            .clickable(role = Role.Button) {
                                val value = if (hasValidCode) cleanDigits else cleanIp
                                clipboard.setText(AnnotatedString(value))
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                }
                                copiedPrimary = true
                            }
                            .testTag("${testTagPrefix}_copy"),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = if (copiedPrimary) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                contentDescription = null,
                                tint = if (copiedPrimary) colors.ledSuccess else colors.inkPeak,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = stringResource(
                                    if (copiedPrimary) R.string.party_copied else R.string.party_copy,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = if (copiedPrimary) colors.ledSuccess else colors.inkPeak,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }

                if (canShowQr) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(colors.toneHighlight)
                            .clickable(role = Role.Button) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                showQrDialog = true
                            }
                            .semantics { contentDescription = title }
                            .testTag("${testTagPrefix}_qr"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = stringResource(R.string.cd_show_qr),
                            tint = colors.inkPeak,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) R.string.party_cd_collapse_invite else R.string.party_cd_expand_invite,
                    ),
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
            exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HairlineDivider()

                if (hasValidCode) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(R.string.pairing_code_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = spacedCode,
                                style = SoundShareThemeTokens.tabular.codeHero,
                                color = colors.inkPeak,
                            )
                            Text(
                                text = stringResource(
                                    if (copiedPrimary) R.string.pairing_code_copied else R.string.pairing_code_hint,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (copiedPrimary) colors.ledSuccess else colors.inkMuted,
                            )
                        }

                        if (onRotateCode != null) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(CircleShape)
                                    .background(colors.toneHighlight)
                                    .clickable(role = Role.Button) {
                                        if (hapticEnabled) {
                                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                        }
                                        onRotateCode()
                                    }
                                    .testTag("${testTagPrefix}_rotate"),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.surround_rotate_code),
                                    tint = colors.inkPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(SoundShareCorners.inset)
                        .then(
                            if (cleanIp.isNotBlank() && hasValidCode) {
                                Modifier.clickable(role = Role.Button) {
                                    clipboard.setText(AnnotatedString(cleanIp))
                                    if (hapticEnabled) {
                                        view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    }
                                    copiedIpOnly = true
                                }
                            } else {
                                Modifier
                            },
                        ),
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
                            text = cleanIp.ifBlank { stringResource(R.string.party_host_ip_unknown) },
                            style = SoundShareThemeTokens.tabular.statMd,
                            color = if (copiedIpOnly) colors.ledSuccess else colors.inkPeak,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (copiedIpOnly) {
                        Text(
                            text = stringResource(R.string.party_copied),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.ledSuccess,
                        )
                    }
                }

                if (!statusSubtitle.isNullOrBlank()) {
                    Text(
                        text = statusSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
    }

    if (showQrDialog && canShowQr) {
        val resolvedHostName = hostName.ifBlank { title }
        val qrPayload = remember(modeSlug, cleanIp, cleanDigits, resolvedHostName) {
            buildJoinUri(
                mode = modeSlug,
                hostIpv4 = cleanIp,
                code6 = cleanDigits,
                hostName = resolvedHostName,
            )
        }
        val qrBitmap = remember(qrPayload) { generateQrBitmap(qrPayload, 512) }

        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            containerColor = colors.toneBase,
            titleContentColor = colors.inkPeak,
            textContentColor = colors.inkSecondary,
            title = { Text(stringResource(R.string.pairing_qr_title)) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(SoundShareCorners.inset)
                                .background(Color.White)
                                .padding(12.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = spacedCode,
                                modifier = Modifier.size(220.dp),
                            )
                        }
                    }
                    Text(
                        text = spacedCode,
                        style = SoundShareThemeTokens.tabular.codeHero,
                        color = colors.inkPeak,
                    )
                    Text(
                        text = cleanIp,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                    )
                    Text(
                        text = stringResource(R.string.pairing_qr_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQrDialog = false }) {
                    Text(
                        text = stringResource(R.string.pairing_qr_close),
                        color = colors.inkPrimary,
                    )
                }
            },
        )
    }
}

/**
 * Standardized sticky footer action bar across all active session modes:
 * destructive Stop/Leave pill paired with the high-contrast warm cream primary CTA.
 */
@Composable
fun SessionFooterBar(
    destructiveLabel: String,
    onDestructiveConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    connectedCount: Int = 0,
    destructiveEnabled: Boolean = true,
    destructiveBusy: Boolean = false,
    primaryLabel: String? = null,
    primaryIcon: ImageVector? = null,
    onPrimaryClick: (() -> Unit)? = null,
    primaryEnabled: Boolean = true,
    primaryBusy: Boolean = false,
    primaryDisabledReason: String? = null,
    primaryBadgeCount: Int = 0,
    primarySecondaryStyle: Boolean = false,
    primaryContentDescription: String? = null,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    if (primaryLabel != null && onPrimaryClick != null) {
        MirroredActionRow(
            modifier = modifier.fillMaxWidth(),
            secondaryContent = {
                HoldToStopButton(
                    label = destructiveLabel,
                    connectedCount = connectedCount,
                    onStopConfirmed = onDestructiveConfirmed,
                    enabled = destructiveEnabled,
                    busy = destructiveBusy,
                    hapticEnabled = hapticEnabled,
                    modifier = Modifier.weight(1f),
                )
            },
            primaryContent = {
                if (primarySecondaryStyle) {
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = if (primaryEnabled) colors.toneRaised else colors.toneBase,
                        border = BorderStroke(
                            spacing.hairline,
                            if (primaryEnabled) colors.border else colors.border.copy(alpha = 0.45f),
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .height(spacing.primaryButtonHeight)
                            .clip(SoundShareCorners.pill)
                            .then(
                                if (!primaryContentDescription.isNullOrBlank()) {
                                    Modifier.semantics { contentDescription = primaryContentDescription }
                                } else {
                                    Modifier
                                },
                            )
                            .clickable(enabled = primaryEnabled && !primaryBusy, role = Role.Button) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                onPrimaryClick()
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            if (primaryIcon != null) {
                                Icon(
                                    imageVector = primaryIcon,
                                    contentDescription = null,
                                    tint = if (primaryEnabled) colors.inkPrimary else colors.inkMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                            }
                            Text(
                                text = primaryLabel,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (primaryEnabled) colors.inkPeak else colors.inkMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (primaryBadgeCount > 0) {
                                Spacer(modifier = Modifier.width(6.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(colors.inkPrimary)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = primaryBadgeCount.coerceAtMost(99).toString(),
                                        style = SoundShareThemeTokens.tabular.statSm.copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = colors.onPrimaryFill,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                } else {
                    PrimaryActionButton(
                        label = primaryLabel,
                        icon = primaryIcon,
                        onClick = onPrimaryClick,
                        enabled = primaryEnabled,
                        busy = primaryBusy,
                        disabledReason = primaryDisabledReason,
                        hapticEnabled = hapticEnabled,
                        modifier = Modifier.weight(1f),
                    )
                }
            },
        )
    } else {
        HoldToStopButton(
            label = destructiveLabel,
            connectedCount = connectedCount,
            onStopConfirmed = onDestructiveConfirmed,
            enabled = destructiveEnabled,
            busy = destructiveBusy,
            hapticEnabled = hapticEnabled,
            modifier = modifier.fillMaxWidth(),
        )
    }
}
