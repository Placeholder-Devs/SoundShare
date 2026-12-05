package com.example.soundshare.ui.home

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SessionBar
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.shell.modeDisplayNameRes
import com.example.soundshare.ui.shell.modeIcon
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.HomeUiState
import com.example.soundshare.ui.state.InlineBannerModel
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
    discoveryError: String? = null,
    scannerNotice: String? = null,
    onDismissScannerNotice: () -> Unit = {},
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val ergonomics = SoundShareThemeTokens.ergonomics
    val pullState = rememberPullToRefreshState()
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootBottomBar = LocalHasRootMediaBar.current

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
        HomeTopBar(onSettingsClick = onSettingsClick)

        // Reading Zone + Thumb Zone (stacks vertically in portrait, splits side-by-side in landscape)
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) {
            val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp
            val nearbyPane: @Composable (Modifier) -> Unit = { paneModifier ->
                PullToRefreshBox(
                    isRefreshing = state.isScanning,
                    onRefresh = onRefresh,
                    state = pullState,
                    indicator = {
                        PullToRefreshDefaults.Indicator(
                            state = pullState,
                            isRefreshing = state.isScanning,
                            containerColor = colors.bgElevated,
                            color = colors.inkPeak,
                            modifier = Modifier.align(Alignment.TopCenter),
                        )
                    },
                    modifier = paneModifier,
                ) {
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

                        if (!scannerNotice.isNullOrBlank()) {
                            item(key = "scanner_notice") {
                                InlineBanner(
                                    banner = InlineBannerModel(
                                        message = scannerNotice,
                                        tone = BannerTone.WARNING,
                                        dismissible = true,
                                    ),
                                    onDismiss = onDismissScannerNotice,
                                )
                            }
                        }

                        item(key = "nearby_header") {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = stringResource(R.string.home_nearby_heading),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = colors.inkPeak,
                                    modifier = Modifier.semantics { heading() },
                                )
                                val trailing = when {
                                    state.isScanning -> stringResource(R.string.home_nearby_refreshing)
                                    state.nearbyHosts.isNotEmpty() -> stringResource(
                                        R.string.home_nearby_count,
                                        state.nearbyHosts.size,
                                    )
                                    else -> null
                                }
                                if (trailing != null) {
                                    Text(
                                        text = trailing,
                                        style = SoundShareThemeTokens.tabular.statSm,
                                        color = colors.inkSecondary,
                                    )
                                }
                            }
                        }

                        if (state.nearbyHosts.isEmpty()) {
                            item(key = "discovery_empty") {
                                DiscoveryStateView(
                                    isScanning = state.isScanning,
                                    errorText = discoveryError,
                                    onRetry = onRefresh,
                                )
                            }
                        } else {
                            item(key = "nearby_list") {
                                SurfaceSection {
                                    state.nearbyHosts.forEachIndexed { index, host ->
                                        if (index > 0) {
                                            HairlineDivider()
                                        }
                                        NearbyHostRow(
                                            host = host,
                                            onClick = { onNearbyHostClick(host) },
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
                    )

                    MirroredActionRow(
                        secondaryContent = {
                            SecondaryActionButton(
                                label = stringResource(R.string.home_action_enter_code),
                                icon = Icons.Rounded.Dialpad,
                                onClick = onEnterCodeClick,
                                modifier = Modifier.weight(1f),
                            )
                        },
                        primaryContent = {
                            SecondaryActionButton(
                                label = stringResource(R.string.home_action_scan_qr),
                                icon = Icons.Rounded.QrCodeScanner,
                                onClick = onScanQrClick,
                                modifier = Modifier.weight(1f),
                            )
                        },
                    )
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
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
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
                onClick = onSettingsClick,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearbyHostRow(
    host: NearbyHostItem,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val isPartyOrSurround = host.mode == ActiveMode.PARTY || host.mode == ActiveMode.SURROUND
    val showClosedLock = isPartyOrSurround && host.isEncrypted
    val isDirect = host.mode == ActiveMode.DIRECT_SEND ||
        host.mode == ActiveMode.DIRECT_RECEIVE ||
        host.mode == ActiveMode.DIRECT_DUPLEX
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
        isDirect || !host.isEncrypted -> stringResource(
            R.string.home_nearby_unencrypted_subtitle,
            host.ip,
        )
        else -> stringResource(R.string.home_nearby_encrypted_subtitle, host.ip)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .clickable(enabled = joinable, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(SoundShareCorners.inset)
                .background(colors.bgRecessed),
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
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = host.name.ifBlank { stringResource(modeDisplayNameRes(host.mode)) },
                    style = MaterialTheme.typography.titleMedium,
                    color = if (joinable) colors.inkPeak else colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(modeDisplayNameRes(host.mode)),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (showClosedLock) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = stringResource(R.string.home_nearby_encrypted_cd),
                        tint = colors.ledSuccess,
                        modifier = Modifier.size(13.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.LockOpen,
                        contentDescription = stringResource(R.string.home_nearby_unencrypted_cd),
                        tint = if (host.incompatibility != null) colors.ledError else colors.ledWarning,
                        modifier = Modifier.size(13.dp),
                    )
                }
                Text(
                    text = subtitleText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = when {
                        host.incompatibility != null -> colors.ledError
                        !joinable -> colors.inkMuted
                        else -> colors.inkSecondary
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (joinable) {
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.bgElevated,
                border = BorderStroke(spacing.hairline, colors.border),
            ) {
                Text(
                    text = stringResource(R.string.home_nearby_join),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkPeak,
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
