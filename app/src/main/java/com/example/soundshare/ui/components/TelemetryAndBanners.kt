package com.example.soundshare.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * 6dp hardware-LED semantic indicator dot (2% accent rule).
 */
@Composable
fun LedIndicatorDot(
    status: LedStatus,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val tint = when (status) {
        LedStatus.LIVE -> colors.ledSuccess
        LedStatus.WARNING, LedStatus.CONNECTING -> colors.ledWarning
        LedStatus.ERROR -> colors.ledError
        LedStatus.IDLE -> colors.inkMuted
    }
    Box(
        modifier = modifier
            .size(6.dp)
            .clip(CircleShape)
            .background(tint),
    )
}

/**
 * Inline status / warning / error banner placed directly under its relevant section.
 * Max 2 visible per section; errors persist until resolved or dismissed.
 */
@Composable
fun InlineBanner(
    banner: InlineBannerModel,
    modifier: Modifier = Modifier,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
) {
    val colors = SoundShareThemeTokens.colors
    val borderColor = when (banner.tone) {
        BannerTone.ERROR -> colors.ledError.copy(alpha = 0.6f)
        BannerTone.WARNING -> colors.ledWarning.copy(alpha = 0.6f)
        BannerTone.INFO -> colors.border
    }
    val messageColor = when (banner.tone) {
        BannerTone.ERROR -> colors.ledError
        BannerTone.WARNING -> colors.ledWarning
        BannerTone.INFO -> colors.inkPrimary
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .semantics {
                liveRegion = if (banner.tone == BannerTone.ERROR) {
                    LiveRegionMode.Assertive
                } else {
                    LiveRegionMode.Polite
                }
            },
        shape = SoundShareCorners.button,
        color = colors.bgSurface,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = banner.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = messageColor,
                )
                if (!banner.detail.isNullOrBlank()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = banner.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
                if (!banner.actionLabel.isNullOrBlank() && onAction != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = colors.bgElevated,
                        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .clip(SoundShareCorners.pill)
                            .clickable(role = Role.Button, onClick = onAction),
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        ) {
                            Text(
                                text = banner.actionLabel,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkPeak,
                            )
                        }
                    }
                }
            }
            if (banner.dismissible && onDismiss != null) {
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
        }
    }
}

/**
 * Stitch-styled flat collapsible telemetry strip (#0D1112 surface, 1dp #282F32 border,
 * hairline-divided grid when expanded; zero nested cards).
 */
@Composable
fun CollapsibleTelemetryStrip(
    telemetry: TelemetrySummary,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = SoundShareMotion.fastSpec(reducedMotion),
        label = "telemetry_chevron",
    )

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = SoundShareCorners.inset,
        color = colors.bgCanvas,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = null,
                        tint = if (telemetry.warningHighlight) colors.ledWarning else colors.inkMuted,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = telemetry.headline,
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkPeak,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(
                    imageVector = Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(
                        if (expanded) R.string.telemetry_collapse else R.string.telemetry_expand,
                    ),
                    tint = colors.inkMuted,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(chevronRotation),
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column {
                    HairlineDivider()
                    val rows = telemetry.metrics.chunked(2)
                    rows.forEachIndexed { rowIdx, pair ->
                        if (rowIdx > 0) HairlineDivider()
                        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            pair.forEachIndexed { colIdx, metric ->
                                if (colIdx > 0) {
                                    Box(
                                        modifier = Modifier
                                            .width(1.dp)
                                            .fillMaxHeight()
                                            .background(colors.border),
                                    )
                                }
                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(
                                        text = metric.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.inkMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = metric.value,
                                        style = SoundShareThemeTokens.tabular.statMd,
                                        color = when (metric.tone) {
                                            LedStatus.WARNING -> colors.ledWarning
                                            LedStatus.ERROR -> colors.ledError
                                            LedStatus.LIVE -> colors.ledSuccess
                                            else -> colors.inkPeak
                                        },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Phone chip with initial avatar, name, 6dp semantic dot, optional role badge, and optional Remove.
 */
@Composable
fun PhoneChip(
    phone: PhoneChipModel,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null,
) {
    val colors = SoundShareThemeTokens.colors
    val initial = phone.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"

    Surface(
        modifier = modifier.heightIn(min = 48.dp),
        shape = SoundShareCorners.chip,
        color = colors.bgElevated,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
    ) {
        Row(
            modifier = Modifier
                .then(
                    if (onClick != null) {
                        Modifier.clickable(role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                )
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(colors.bgRecessed),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = initial,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPeak,
                )
            }
            Column(modifier = Modifier.weight(1f, fill = false)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    LedIndicatorDot(status = phone.status)
                    Text(
                        text = phone.name,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!phone.roleLabel.isNullOrBlank()) {
                    Text(
                        text = phone.roleLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (phone.canRemove && onRemove != null) {
                val cd = stringResource(R.string.cd_remove_phone, phone.name)
                IconButton(
                    onClick = onRemove,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = cd },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = colors.ledError,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PhoneChipRow(
    phones: List<PhoneChipModel>,
    modifier: Modifier = Modifier,
    onPhoneClick: ((PhoneChipModel) -> Unit)? = null,
    onRemovePhone: ((PhoneChipModel) -> Unit)? = null,
) {
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        phones.forEach { phone ->
            PhoneChip(
                phone = phone,
                onClick = onPhoneClick?.let { cb -> { cb(phone) } },
                onRemove = onRemovePhone?.let { cb -> { cb(phone) } },
            )
        }
    }
}

/**
 * Standard Empty / Loading / Error panel for discovery.
 * Waiting spinner only shows while scanning (callers stop scanning after 30s -> static hint).
 */
@Composable
fun DiscoveryStateView(
    isScanning: Boolean,
    errorText: String?,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    SurfaceSection(
        modifier = modifier,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
    ) {
        if (isScanning) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = colors.inkPrimary,
                )
                Text(
                    text = stringResource(R.string.discovery_scanning),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                )
            }
        } else {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.WifiOff,
                    contentDescription = null,
                    tint = if (errorText != null) colors.ledError else colors.inkMuted,
                    modifier = Modifier.size(20.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = errorText ?: stringResource(R.string.discovery_empty_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (errorText != null) colors.ledError else colors.inkPeak,
                    )
                    Text(
                        text = stringResource(R.string.discovery_empty_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    SecondaryActionButton(
                        label = stringResource(R.string.discovery_retry),
                        onClick = onRetry,
                    )
                }
            }
        }
    }
}
