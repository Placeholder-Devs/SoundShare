package com.example.soundshare.ui.home

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SessionBar
import com.example.soundshare.ui.components.SessionSecurityIcons
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.shell.filterAndDeduplicateNearbyHosts
import com.example.soundshare.ui.shell.modeDisplayNameRes
import com.example.soundshare.ui.shell.modeIcon
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.NearbyHostItem
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    state: HomeUiState.Ready,
    onRefresh: () -> Unit,
    onNearbyHostClick: (NearbyHostItem) -> Unit,
    onHostClick: () -> Unit,
    onScanQrClick: () -> Unit,
    onEnterCodeClick: () -> Unit,
    onSettingsClick: () -> Unit,
    onOpenActiveSession: () -> Unit,
    onStopActiveSession: () -> Unit,
    modifier: Modifier = Modifier,
    onSpatialClick: () -> Unit = {},
    discoveryError: String? = null,
    scannerNotice: String? = null,
    onDismissScannerNotice: () -> Unit = {},
    activeSessionBanner: SessionBarModel? = null,
    hapticEnabled: Boolean = true,
    scanQrAvailable: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val ergonomics = SoundShareThemeTokens.ergonomics
    val pullState = rememberPullToRefreshState()
    var isPullRefreshActive by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnDismissScannerNotice by rememberUpdatedState(onDismissScannerNotice)
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootBottomBar = LocalHasRootMediaBar.current
    val visibleNearbyHosts = remember(state.nearbyHosts) {
        filterAndDeduplicateNearbyHosts(state.nearbyHosts)
    }
    val showActiveSessionPill = state.activeSession == null &&
        activeSessionBanner != null &&
        activeSessionBanner.mode != ActiveMode.NONE

    LaunchedEffect(state.isScanning) {
        if (!state.isScanning) {
            isPullRefreshActive = false
        }
    }

    LaunchedEffect(scannerNotice) {
        val message = scannerNotice?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(
            message = message,
            duration = SnackbarDuration.Short,
        )
        currentOnDismissScannerNotice()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (hasRootBackdrop) Color.Transparent else colors.bgCanvas)
            .windowInsetsPadding(
                if (hasRootBottomBar) {
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
                    )
                } else {
                    WindowInsets.safeDrawing
                },
            ),
    ) {
        HomeTopBar(
            onSettingsClick = onSettingsClick,
            hapticEnabled = hapticEnabled,
        )

        // Reading Zone + Thumb Zone (stacks vertically in portrait, splits side-by-side in landscape)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp
                val showPullIndicator =
                    pullState.distanceFraction > 0.01f || (isPullRefreshActive && state.isScanning)
                val nearbyPane: @Composable (Modifier) -> Unit = { paneModifier ->
                    PullToRefreshBox(
                        isRefreshing = isPullRefreshActive && state.isScanning,
                        onRefresh = {
                            isPullRefreshActive = true
                            onRefresh()
                        },
                        state = pullState,
                        indicator = {
                            if (showPullIndicator) {
                                PullToRefreshDefaults.Indicator(
                                    state = pullState,
                                    isRefreshing = isPullRefreshActive && state.isScanning,
                                    containerColor = colors.toneRaised,
                                    color = colors.inkPeak,
                                    modifier = Modifier.align(Alignment.TopCenter),
                                )
                            }
                        },
                        modifier = paneModifier,
                    ) {
                        if (visibleNearbyHosts.isEmpty()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
                                verticalArrangement = Arrangement.spacedBy(spacing.gap),
                            ) {
                                if (!isLandscapeSplit && ergonomics.reachMode) {
                                    Spacer(modifier = Modifier.height(spacing.xs))
                                }
                                if (showActiveSessionPill) {
                                    ActiveSessionPill(
                                        session = activeSessionBanner!!,
                                        onClick = onOpenActiveSession,
                                        hapticEnabled = hapticEnabled,
                                    )
                                }
                                NearbySectionHeader(
                                    isScanning = state.isScanning,
                                    hostCount = 0,
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = spacing.sm, bottom = spacing.gap),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    HomeDiscoveryEmptyState(
                                        isScanning = state.isScanning,
                                        errorText = discoveryError,
                                        onRetry = onRefresh,
                                        hapticEnabled = hapticEnabled,
                                    )
                                }
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    horizontal = spacing.pageMargin,
                                    vertical = spacing.gap,
                                ),
                                verticalArrangement = Arrangement.spacedBy(spacing.gap),
                            ) {
                                if (!isLandscapeSplit && ergonomics.reachMode) {
                                    item(key = "reach_spacer") {
                                        Spacer(modifier = Modifier.height(spacing.xs))
                                    }
                                }

                                if (showActiveSessionPill) {
                                    item(key = "active_session_pill") {
                                        ActiveSessionPill(
                                            session = activeSessionBanner!!,
                                            onClick = onOpenActiveSession,
                                            hapticEnabled = hapticEnabled,
                                        )
                                    }
                                }

                                item(key = "nearby_header") {
                                    NearbySectionHeader(
                                        isScanning = state.isScanning,
                                        hostCount = visibleNearbyHosts.size,
                                    )
                                }

                                item(key = "nearby_list") {
                                    TonalSurfaceCard(contentPadding = PaddingValues(0.dp)) {
                                        visibleNearbyHosts.forEachIndexed { index, host ->
                                            if (index > 0) {
                                                HorizontalDivider(
                                                    modifier = Modifier.padding(horizontal = 16.dp),
                                                    thickness = spacing.hairline,
                                                    color = colors.border.copy(alpha = if (colors.isDark) 0.5f else 0.65f),
                                                )
                                            }
                                            NearbyHostRow(
                                                host = host,
                                                onClick = { onNearbyHostClick(host) },
                                                hapticEnabled = hapticEnabled,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val actionsPane: @Composable (Modifier) -> Unit = { paneModifier ->
                    Column(
                        modifier = paneModifier,
                        verticalArrangement = Arrangement.spacedBy(spacing.gap),
                    ) {
                        PrimaryActionButton(
                            label = stringResource(R.string.home_action_host),
                            icon = Icons.Rounded.Add,
                            onClick = onHostClick,
                            hapticEnabled = hapticEnabled,
                        )

                        MirroredActionRow(
                            secondaryContent = {
                                SecondaryActionButton(
                                    label = stringResource(R.string.home_action_enter_code),
                                    icon = Icons.Rounded.Dialpad,
                                    onClick = onEnterCodeClick,
                                    hapticEnabled = hapticEnabled,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("home_enter_code_button"),
                                )
                            },
                            primaryContent = {
                                SecondaryActionButton(
                                    label = stringResource(R.string.home_action_scan_qr),
                                    icon = Icons.Rounded.QrCodeScanner,
                                    onClick = onScanQrClick,
                                    enabled = scanQrAvailable,
                                    hapticEnabled = hapticEnabled,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("home_scan_qr_button"),
                                )
                            },
                        )

                        if (!scanQrAvailable) {
                            Text(
                                text = stringResource(R.string.qr_scan_unavailable),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = spacing.xs),
                            )
                        }

                        val spatialView = LocalView.current
                        TonalSurfaceCard(
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SoundShareCorners.surface)
                                .clickable(role = Role.Button) {
                                    if (hapticEnabled) {
                                        spatialView.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                    }
                                    onSpatialClick()
                                }
                                .testTag("home_spatial_tile"),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(colors.toneRaised),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Headphones,
                                        contentDescription = null,
                                        tint = colors.inkPeak,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = stringResource(R.string.binaural_home_tile_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        color = colors.inkPeak,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = stringResource(R.string.binaural_home_tile_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.inkSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }

                if (isLandscapeSplit) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        val leftThumb = ergonomics.isLeftHanded
                        val verticalDivider: @Composable () -> Unit = {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .width(spacing.hairline)
                                    .background(colors.border),
                            )
                        }
                        if (leftThumb) {
                            actionsPane(
                                Modifier
                                    .weight(0.85f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState())
                                    .padding(spacing.pageMargin),
                            )
                            verticalDivider()
                            nearbyPane(
                                Modifier
                                    .weight(1.15f)
                                    .fillMaxHeight(),
                            )
                        } else {
                            nearbyPane(
                                Modifier
                                    .weight(1.15f)
                                    .fillMaxHeight(),
                            )
                            verticalDivider()
                            actionsPane(
                                Modifier
                                    .weight(0.85f)
                                    .fillMaxHeight()
                                    .verticalScroll(rememberScrollState())
                                    .padding(spacing.pageMargin),
                            )
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        nearbyPane(
                            Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                        HairlineDivider()
                        actionsPane(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
                        )
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
            ) { data ->
                Snackbar(
                    containerColor = colors.toneHighlight,
                    contentColor = colors.inkPeak,
                    actionContentColor = colors.inkPrimary,
                    shape = SoundShareCorners.inset,
                    modifier = Modifier.testTag("home_scanner_snackbar"),
                ) {
                    Text(
                        text = data.visuals.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPeak,
                    )
                }
            }
        }

        if (state.activeSession != null) {
            SessionBar(
                session = state.activeSession,
                modeIcon = modeIcon(state.activeSession.mode),
                onOpenSession = onOpenActiveSession,
                onStopSession = onStopActiveSession,
            )
        }
    }
}

@Composable
private fun HomeTopBar(
    onSettingsClick: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(if (hasRootBackdrop) Color.Transparent else colors.bgCanvas),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.home_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )
            IconButton(
                onClick = {
                    if (hapticEnabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onSettingsClick()
                },
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.home_cd_settings),
                    tint = colors.inkPrimary,
                )
            }
        }
        HairlineDivider()
    }
}

private sealed interface NearbyHeaderBadge {
    data object None : NearbyHeaderBadge
    data object Scanning : NearbyHeaderBadge
    data class Count(val count: Int) : NearbyHeaderBadge
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearbySectionHeader(
    isScanning: Boolean,
    hostCount: Int,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val badgeState = when {
        isScanning -> NearbyHeaderBadge.Scanning
        hostCount > 0 -> NearbyHeaderBadge.Count(hostCount)
        else -> NearbyHeaderBadge.None
    }
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = stringResource(R.string.home_nearby_heading),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .semantics { heading() },
        )
        AnimatedContent(
            targetState = badgeState,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(140))
                }
            },
            label = "nearby_header_trailing",
            modifier = Modifier.align(Alignment.CenterVertically),
        ) { target ->
            when (target) {
                NearbyHeaderBadge.Scanning -> {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        },
                    ) {
                        if (!reducedMotion) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(12.dp),
                                strokeWidth = 1.5.dp,
                                color = colors.inkSecondary,
                            )
                        }
                        Text(
                            text = stringResource(R.string.home_nearby_refreshing),
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                        )
                    }
                }
                is NearbyHeaderBadge.Count -> {
                    Text(
                        text = stringResource(R.string.home_nearby_count, target.count),
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = colors.inkSecondary,
                    )
                }
                NearbyHeaderBadge.None -> Unit
            }
        }
    }
}

@Composable
private fun HomeDiscoveryEmptyState(
    isScanning: Boolean,
    errorText: String?,
    onRetry: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val resolvedError = if (!isScanning) errorText else null
    val isError = resolvedError != null

    Column(
        modifier = modifier
            .fillMaxWidth()
            .widthIn(max = 360.dp)
            .padding(horizontal = spacing.sm, vertical = spacing.sm)
            .semantics {
                if (isScanning) {
                    liveRegion = LiveRegionMode.Polite
                }
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(spacing.sm),
    ) {
        DiscoveryBeacon(
            isScanning = isScanning,
            isError = isError,
        )

        Spacer(modifier = Modifier.height(2.dp))

        Text(
            text = when {
                isScanning -> stringResource(R.string.home_nearby_scanning_hint)
                resolvedError != null -> resolvedError
                else -> stringResource(R.string.home_nearby_empty_title)
            },
            style = MaterialTheme.typography.titleMedium,
            color = if (isError) colors.ledError else colors.inkPeak,
            textAlign = TextAlign.Center,
        )

        if (!isScanning) {
            Text(
                text = stringResource(R.string.home_nearby_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                textAlign = TextAlign.Center,
            )

            Spacer(modifier = Modifier.height(spacing.xs))

            SecondaryActionButton(
                label = stringResource(R.string.discovery_retry),
                icon = Icons.Rounded.Refresh,
                onClick = onRetry,
                hapticEnabled = hapticEnabled,
            )
        }
    }
}

@Composable
private fun DiscoveryBeacon(
    isScanning: Boolean,
    isError: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val ringColor = if (isError) colors.ledError else colors.inkPrimary

    val ring1Progress: Float
    val ring2Progress: Float
    if (isScanning && !reducedMotion) {
        val infiniteTransition = rememberInfiniteTransition(label = "discovery_radar")
        val anim1 by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "radar_ring_1",
        )
        val anim2 by infiniteTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                initialStartOffset = StartOffset(1100),
                repeatMode = RepeatMode.Restart,
            ),
            label = "radar_ring_2",
        )
        ring1Progress = anim1
        ring2Progress = anim2
    } else {
        ring1Progress = 0f
        ring2Progress = 0f
    }

    Box(
        modifier = modifier.size(76.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val strokePx = 1.5.dp.toPx()
            val innerRadius = size.minDimension * 0.28f
            val outerRadius = size.minDimension * 0.49f
            val peakAlpha = if (colors.isDark) 0.34f else 0.28f

            when {
                isScanning && !reducedMotion -> {
                    listOf(ring1Progress, ring2Progress).forEach { progress ->
                        val radius = innerRadius + (outerRadius - innerRadius) * progress
                        val alpha = (1f - progress) * peakAlpha
                        drawCircle(
                            color = ringColor.copy(alpha = alpha),
                            radius = radius,
                            style = Stroke(width = strokePx),
                        )
                    }
                }
                isScanning -> {
                    drawCircle(
                        color = ringColor.copy(alpha = 0.24f),
                        radius = size.minDimension * 0.36f,
                        style = Stroke(width = strokePx),
                    )
                    drawCircle(
                        color = ringColor.copy(alpha = 0.12f),
                        radius = size.minDimension * 0.46f,
                        style = Stroke(width = strokePx),
                    )
                }
                else -> {
                    drawCircle(
                        color = ringColor.copy(alpha = if (isError) 0.22f else 0.12f),
                        radius = size.minDimension * 0.40f,
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(if (isError) colors.ledError.copy(alpha = 0.14f) else colors.toneRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (isError) Icons.Rounded.WifiOff else Icons.Rounded.Wifi,
                contentDescription = null,
                tint = when {
                    isError -> colors.ledError
                    isScanning -> colors.inkPeak
                    else -> colors.inkSecondary
                },
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun ActiveSessionPill(
    session: SessionBarModel,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current
    val modeLabel = stringResource(modeDisplayNameRes(session.mode))
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = colors.toneBase,
        border = BorderStroke(
            spacing.hairline,
            colors.border.copy(alpha = if (colors.isDark) 0.35f else 0.5f),
        ),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.minTouchTarget)
            .clip(RoundedCornerShape(24.dp))
            .clickable(role = Role.Button) {
                if (hapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                onClick()
            }
            .testTag("home_active_session_pill"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            Icon(
                imageVector = modeIcon(session.mode),
                contentDescription = null,
                tint = colors.inkPeak,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = stringResource(R.string.home_active_session_pill_fmt, modeLabel),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPeak,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.toneHighlight,
            ) {
                Text(
                    text = stringResource(R.string.home_active_session_open),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPeak,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearbyHostRow(
    host: NearbyHostItem,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current
    val isDirect = host.mode == ActiveMode.DIRECT_SEND ||
        host.mode == ActiveMode.DIRECT_RECEIVE ||
        host.mode == ActiveMode.DIRECT_DUPLEX
    val isEncryptedSession = !isDirect && host.isEncrypted
    val joinable = host.incompatibility == null &&
        !(host.mode == ActiveMode.SURROUND && !host.pairingOpen)

    val subtitleText = when {
        host.incompatibility != null -> stringResource(
            R.string.home_nearby_incompatible,
            host.incompatibility,
        )
        host.mode == ActiveMode.SURROUND && !host.pairingOpen -> stringResource(
            R.string.home_nearby_pairing_closed,
            host.ip,
        )
        !isEncryptedSession -> stringResource(
            R.string.home_nearby_unencrypted_subtitle,
            host.ip,
        )
        else -> stringResource(R.string.home_nearby_encrypted_subtitle, host.ip)
    }

    val securityIcon = when {
        host.incompatibility != null -> SessionSecurityIcons.Unencrypted
        isEncryptedSession -> SessionSecurityIcons.Encrypted
        else -> SessionSecurityIcons.Unencrypted
    }
    val securityTint = when {
        host.incompatibility != null -> colors.ledError
        isEncryptedSession -> colors.ledSuccess
        else -> colors.ledWarning
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .semantics(mergeDescendants = true) {}
            .clickable(enabled = joinable, role = Role.Button) {
                if (hapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                onClick()
            }
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(SoundShareCorners.inset)
                .background(colors.toneRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = modeIcon(host.mode),
                contentDescription = null,
                tint = if (joinable) colors.inkPeak else colors.inkMuted,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val modeLabel = stringResource(modeDisplayNameRes(host.mode))
            val cleanName = host.name.trim()
            val primaryTitle = cleanName.ifBlank { modeLabel }
            val showModeLabel = cleanName.isNotBlank() &&
                !cleanName.equals(modeLabel, ignoreCase = true)

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = primaryTitle,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (joinable) colors.inkPeak else colors.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                if (showModeLabel) {
                    Text(
                        text = modeLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.CenterVertically),
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = securityIcon,
                    contentDescription = null,
                    tint = securityTint,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = subtitleText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = when {
                        host.incompatibility != null -> colors.ledError
                        !joinable -> colors.inkMuted
                        else -> colors.inkSecondary
                    },
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (joinable) {
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.toneHighlight,
            ) {
                Text(
                    text = stringResource(R.string.home_nearby_join),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPeak,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
            }
        }
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun HomeScreenEmptyPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        HomeScreen(
            state = HomeUiState.Ready(),
            onRefresh = {},
            onNearbyHostClick = {},
            onHostClick = {},
            onScanQrClick = {},
            onEnterCodeClick = {},
            onSettingsClick = {},
            onOpenActiveSession = {},
            onStopActiveSession = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun HomeScreenPopulatedPreview() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.DARK,
        ergonomics = SoundShareErgonomics(isLeftHanded = false, reachMode = true),
    ) {
        HomeScreen(
            state = HomeUiState.Ready(
                nearbyHosts = listOf(
                    NearbyHostItem(
                        mode = ActiveMode.PARTY,
                        name = "Living Room Party",
                        ip = "192.168.1.42",
                        isEncrypted = true,
                    ),
                    NearbyHostItem(
                        mode = ActiveMode.SURROUND,
                        name = "Studio 5.1",
                        ip = "192.168.1.18",
                        isEncrypted = true,
                        pairingOpen = true,
                    ),
                    NearbyHostItem(
                        mode = ActiveMode.DIRECT_SEND,
                        name = "Pixel 8 Stream",
                        ip = "192.168.1.77",
                        isEncrypted = false,
                    ),
                ),
                activeSession = SessionBarModel(
                    mode = ActiveMode.PARTY,
                    title = "Party",
                    statusLine = "Hosting · 2 phones synced",
                    ledStatus = LedStatus.LIVE,
                    connectedCount = 2,
                ),
            ),
            onRefresh = {},
            onNearbyHostClick = {},
            onHostClick = {},
            onScanQrClick = {},
            onEnterCodeClick = {},
            onSettingsClick = {},
            onOpenActiveSession = {},
            onStopActiveSession = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun HomeScreenLightLeftPreview() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.LIGHT,
        ergonomics = SoundShareErgonomics(isLeftHanded = true, reachMode = true),
    ) {
        HomeScreen(
            state = HomeUiState.Ready(isScanning = true),
            onRefresh = {},
            onNearbyHostClick = {},
            onHostClick = {},
            onScanQrClick = {},
            onEnterCodeClick = {},
            onSettingsClick = {},
            onOpenActiveSession = {},
            onStopActiveSession = {},
        )
    }
}
