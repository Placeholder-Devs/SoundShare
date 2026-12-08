package com.example.soundshare.ui.party

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.InsetWell
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PhoneChipRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SessionFooterBar
import com.example.soundshare.ui.components.SessionInviteCard
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.player.SharedMusicPlayerScreen
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PartyLyricsUi
import com.example.soundshare.ui.state.PartyTrackUi
import com.example.soundshare.ui.state.PartyTransferUi
import com.example.soundshare.ui.state.PartyUiState
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.StereoChannelMode
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Stateful Party Mode route collecting [PartyViewModel] state and forwarding actions.
 */
@Composable
fun PartyRoute(
    viewModel: PartyViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val albumArt by viewModel.albumArt.collectAsStateWithLifecycle()
    val albumArtError by viewModel.albumArtError.collectAsStateWithLifecycle()
    val hostName by viewModel.hostName.collectAsStateWithLifecycle()
    val undoTrack by viewModel.undoCandidate.collectAsStateWithLifecycle()

    PartyScreen(
        state = state,
        albumArt = albumArt,
        albumArtError = albumArtError,
        hostName = hostName,
        undoTrack = undoTrack,
        hapticEnabled = hapticEnabled,
        onBack = onBack,
        onUpdateJoinIp = viewModel::updateJoinIp,
        onUpdateJoinCode = viewModel::updateJoinCode,
        onJoin = {
            val form = state as? PartyUiState.JoinForm
            if (form != null) viewModel.joinParty(form.hostIp, form.code6)
        },
        onCancelJoin = viewModel::cancelJoin,
        onScanForHost = viewModel::scanForHost,
        onScanQrCode = viewModel::scanQrCode,
        onStopParty = viewModel::stopParty,
        onAddSongs = viewModel::pickAndAddSongs,
        onPlayPause = viewModel::playPause,
        onSeek = viewModel::seek,
        onPrev = viewModel::prev,
        onNext = viewModel::next,
        onSelectTrack = viewModel::selectTrack,
        onMoveTrack = viewModel::moveTrack,
        onRemoveTrack = viewModel::requestRemoveTrack,
        onUndoRemove = viewModel::undoRemoveTrack,
        onCommitRemove = viewModel::commitPendingRemoval,
        onSaveTrack = viewModel::saveTrack,
        onSaveCurrentTrack = viewModel::saveCurrentTrack,
        onSetChannelMode = viewModel::setChannelMode,
        onToggleMute = viewModel::toggleMute,
        onSetVolume = viewModel::setLocalVolume,
        onResync = viewModel::resync,
        onToggleLyrics = viewModel::toggleLyricsVisible,
        onEnableOnlineLyrics = viewModel::enableOnlineLyricsAndRetry,
        onDismissBanner = viewModel::dismissBanner,
        onBackToHome = viewModel::backToHome,
        modifier = modifier,
    )
}

/**
 * Stateless Party Mode screen router handling [PartyUiState.JoinForm], [PartyUiState.Active],
 * and [PartyUiState.Ended].
 */
@Composable
fun PartyScreen(
    state: PartyUiState,
    modifier: Modifier = Modifier,
    albumArt: Bitmap? = null,
    albumArtError: Boolean = false,
    hostName: String = "",
    undoTrack: PartyTrackUi? = null,
    hapticEnabled: Boolean = true,
    onBack: () -> Unit = {},
    onUpdateJoinIp: (String) -> Unit = {},
    onUpdateJoinCode: (String) -> Unit = {},
    onJoin: () -> Unit = {},
    onCancelJoin: () -> Unit = {},
    onScanForHost: () -> Unit = {},
    onScanQrCode: () -> Unit = {},
    onStopParty: () -> Unit = {},
    onAddSongs: () -> Unit = {},
    onPlayPause: () -> Unit = {},
    onSeek: (Int) -> Unit = {},
    onPrev: () -> Unit = {},
    onNext: () -> Unit = {},
    onSelectTrack: (Int) -> Unit = {},
    onMoveTrack: (Int, Int) -> Unit = { _, _ -> },
    onRemoveTrack: (Int) -> Unit = {},
    onUndoRemove: () -> Unit = {},
    onCommitRemove: () -> Unit = {},
    onSaveTrack: (Int) -> Unit = {},
    onSaveCurrentTrack: () -> Unit = {},
    onSetChannelMode: (StereoChannelMode) -> Unit = {},
    onToggleMute: () -> Unit = {},
    onSetVolume: (Float) -> Unit = {},
    onResync: () -> Unit = {},
    onToggleLyrics: () -> Unit = {},
    onEnableOnlineLyrics: () -> Unit = {},
    onDismissBanner: (isError: Boolean) -> Unit = {},
    onBackToHome: () -> Unit = {},
) {
    when (state) {
        is PartyUiState.JoinForm -> PartyJoinFormScreen(
            state = state,
            onBack = onBack,
            onIpChange = onUpdateJoinIp,
            onCodeChange = onUpdateJoinCode,
            onJoin = onJoin,
            onCancelJoin = onCancelJoin,
            onScanForHost = onScanForHost,
            onScanQrCode = onScanQrCode,
            onDismissError = { onDismissBanner(true) },
            modifier = modifier,
        )

        is PartyUiState.Active -> PartyActiveScreen(
            state = state,
            albumArt = albumArt,
            albumArtError = albumArtError,
            hostName = hostName,
            undoTrack = undoTrack,
            hapticEnabled = hapticEnabled,
            onBack = onBack,
            onStopParty = onStopParty,
            onAddSongs = onAddSongs,
            onPlayPause = onPlayPause,
            onSeek = onSeek,
            onPrev = onPrev,
            onNext = onNext,
            onSelectTrack = onSelectTrack,
            onMoveTrack = onMoveTrack,
            onRemoveTrack = onRemoveTrack,
            onUndoRemove = onUndoRemove,
            onCommitRemove = onCommitRemove,
            onSaveTrack = onSaveTrack,
            onSaveCurrentTrack = onSaveCurrentTrack,
            onSetChannelMode = onSetChannelMode,
            onToggleMute = onToggleMute,
            onSetVolume = onSetVolume,
            onResync = onResync,
            onToggleLyrics = onToggleLyrics,
            onEnableOnlineLyrics = onEnableOnlineLyrics,
            onDismissError = { onDismissBanner(true) },
            onDismissStatus = { onDismissBanner(false) },
            modifier = modifier,
        )

        is PartyUiState.Ended -> PartyEndedScreen(
            state = state,
            onBackToHome = onBackToHome,
            modifier = modifier,
        )
    }
}

@Composable
fun PartyJoinFormScreen(
    state: PartyUiState.JoinForm,
    onBack: () -> Unit,
    onIpChange: (String) -> Unit,
    onCodeChange: (String) -> Unit,
    onJoin: () -> Unit,
    onCancelJoin: () -> Unit,
    onScanForHost: () -> Unit,
    onScanQrCode: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val busy = state.isConnecting || state.isAuthenticating
    val cleanIp = state.hostIp.trim()
    val cleanCode = state.code6.filter { it.isDigit() }
    val canJoin = !busy && cleanIp.isNotEmpty() && cleanCode.length == 6
    val disabledReason = when {
        busy -> null
        cleanIp.isEmpty() -> stringResource(R.string.party_join_disabled_ip)
        cleanCode.length < 6 -> stringResource(R.string.party_join_disabled_code)
        else -> null
    }

    SoundShareSessionFrame(
        title = stringResource(R.string.party_join_title),
        onBack = onBack,
        modifier = modifier,
        readingContent = {
            if (state.errorBanner != null) {
                InlineBanner(
                    banner = state.errorBanner,
                    onDismiss = onDismissError,
                )
            }

            SurfaceSection(contentPadding = PaddingValues(16.dp)) {
                Text(
                    text = stringResource(R.string.party_join_card_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.party_join_card_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = stringResource(R.string.party_join_ip_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = state.hostIp,
                    onValueChange = onIpChange,
                    enabled = !busy,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.party_join_ip_hint),
                            style = SoundShareThemeTokens.tabular.statMd,
                            color = colors.inkMuted,
                        )
                    },
                    textStyle = SoundShareThemeTokens.tabular.statMd.copy(color = colors.inkPeak),
                    shape = SoundShareCorners.inset,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = colors.bgRecessed,
                        unfocusedContainerColor = colors.bgRecessed,
                        disabledContainerColor = colors.bgRecessed,
                        focusedBorderColor = colors.inkPrimary,
                        unfocusedBorderColor = colors.border,
                        disabledBorderColor = colors.border,
                        errorBorderColor = colors.ledError,
                        cursorColor = colors.inkPeak,
                    ),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = stringResource(R.string.party_join_code_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(8.dp))
                SixDigitCodeInput(
                    value = state.code6,
                    onValueChange = onCodeChange,
                    isError = state.errorBanner != null,
                    enabled = !busy,
                )

                if (!busy && (state.isScanning || state.nearbyHosts.isNotEmpty())) {
                    Spacer(modifier = Modifier.height(14.dp))
                    NearbyPartyHosts(
                        hosts = state.nearbyHosts,
                        scanning = state.isScanning,
                        selectedIp = cleanIp,
                        onPick = onIpChange,
                    )
                }

                if (busy) {
                    Spacer(modifier = Modifier.height(14.dp))
                    InsetWell {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = stringResource(
                                    if (state.isAuthenticating) {
                                        R.string.party_join_authenticating
                                    } else {
                                        R.string.party_join_connecting
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                            )
                        }
                    }
                }
            }
        },
        thumbContent = {
            if (!busy) {
                MirroredActionRow(
                    secondaryContent = {
                        SecondaryActionButton(
                            label = stringResource(R.string.party_join_find_host),
                            icon = Icons.Rounded.Search,
                            onClick = onScanForHost,
                            enabled = !state.isScanning,
                            modifier = Modifier.weight(1f),
                        )
                    },
                    primaryContent = {
                        SecondaryActionButton(
                            label = stringResource(R.string.party_join_scan_qr),
                            icon = Icons.Rounded.QrCodeScanner,
                            onClick = onScanQrCode,
                            modifier = Modifier.weight(1f),
                        )
                    },
                )
                PrimaryActionButton(
                    label = stringResource(R.string.party_join_cta),
                    onClick = onJoin,
                    enabled = canJoin,
                    disabledReason = disabledReason,
                )
            } else {
                PrimaryActionButton(
                    label = stringResource(
                        if (state.isAuthenticating) {
                            R.string.party_join_authenticating
                        } else {
                            R.string.party_join_connecting
                        },
                    ),
                    onClick = {},
                    enabled = false,
                    busy = true,
                )
                SecondaryActionButton(
                    label = stringResource(R.string.party_join_cancel),
                    onClick = onCancelJoin,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}

/** Party hosts found by "Find host"; tapping one fills in its address. */
@Composable
private fun NearbyPartyHosts(
    hosts: List<String>,
    scanning: Boolean,
    selectedIp: String,
    onPick: (String) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Text(
        text = stringResource(R.string.party_nearby_title),
        style = MaterialTheme.typography.labelMedium,
        color = colors.inkSecondary,
    )
    Spacer(modifier = Modifier.height(6.dp))
    InsetWell {
        Column(modifier = Modifier.fillMaxWidth()) {
            hosts.forEach { ip ->
                val selected = ip == selectedIp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { onPick(ip) }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.party_nearby_host_fmt, ip),
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selected) colors.inkPeak else colors.inkPrimary,
                    )
                    if (selected) {
                        Text(
                            text = stringResource(R.string.party_nearby_selected),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
            if (scanning) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.party_nearby_scanning),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun PartyActiveScreen(
    state: PartyUiState.Active,
    albumArt: Bitmap?,
    hostName: String,
    undoTrack: PartyTrackUi?,
    onBack: () -> Unit,
    onStopParty: () -> Unit,
    onAddSongs: () -> Unit,
    onPlayPause: () -> Unit,
    onSeek: (Int) -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSelectTrack: (Int) -> Unit,
    onMoveTrack: (Int, Int) -> Unit,
    onRemoveTrack: (Int) -> Unit,
    onUndoRemove: () -> Unit,
    onCommitRemove: () -> Unit,
    onSaveTrack: (Int) -> Unit,
    onSaveCurrentTrack: () -> Unit,
    onSetChannelMode: (StereoChannelMode) -> Unit,
    onToggleLyrics: () -> Unit,
    onEnableOnlineLyrics: () -> Unit,
    onDismissError: () -> Unit,
    onDismissStatus: () -> Unit,
    modifier: Modifier = Modifier,
    albumArtError: Boolean = false,
    hapticEnabled: Boolean = true,
    onToggleMute: () -> Unit = {},
    onSetVolume: (Float) -> Unit = {},
    onResync: () -> Unit = {},
) {
    @Suppress("UNUSED_VARIABLE")
    val unusedToggle = onToggleLyrics
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    var queueSheetOpen by rememberSaveable { mutableStateOf(false) }
    var standalonePlayerExpanded by rememberSaveable { mutableStateOf(false) }
    var showStopConfirmDialog by rememberSaveable { mutableStateOf(false) }
    val currentTrack = state.queue.getOrNull(state.currentTrackIndex)
    val requestStopParty: () -> Unit = {
        if (state.isHost && state.peers.isNotEmpty()) {
            showStopConfirmDialog = true
        } else {
            onStopParty()
        }
    }

    LaunchedEffect(currentTrack?.id) {
        if (currentTrack == null) {
            standalonePlayerExpanded = false
        }
    }

    val effectiveArtError = isArtworkErrored(albumArt, state.isAlbumArtError || albumArtError)
    val isAmbientActive = currentTrack != null && state.isPlaying && albumArt != null && !effectiveArtError
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootMediaBar = LocalHasRootMediaBar.current
    val ambientBackdropColors = LocalRootAmbientPalette.current ?: rememberAmbientBackdropColors(
        trackKey = currentTrack?.id,
        albumArt = albumArt,
        isActive = isAmbientActive,
        isAlbumArtError = effectiveArtError,
        defaultBaseColor = colors.bgCanvas,
    )
    val channelBadge = when (state.channelMode) {
        StereoChannelMode.STEREO -> null
        StereoChannelMode.LEFT -> stringResource(R.string.party_channel_left)
        StereoChannelMode.RIGHT -> stringResource(R.string.party_channel_right)
    }
    val mediaModel = remember(currentTrack, state, albumArt, effectiveArtError, channelBadge) {
        currentTrack?.let { track ->
            val cleaned = TrackMetadataFormatter.format(
                rawTitle = track.title,
                rawArtist = track.artist,
                rawAlbum = track.album,
            )
            val sub = buildArtistAlbumLine(track).orEmpty()
            GlobalMediaBarModel(
                trackId = track.id,
                title = cleaned.title,
                subtitle = sub,
                isPlaying = state.isPlaying,
                positionMs = state.positionMs,
                durationMs = state.durationMs,
                albumArt = albumArt,
                isAlbumArtError = effectiveArtError,
                hasNext = state.queue.isNotEmpty(),
                isHost = state.isHost,
                isSynced = state.clockLocked,
                isMuted = state.isMuted,
                mode = ActiveMode.PARTY,
                artist = cleaned.artist,
                album = TrackMetadataFormatter.sanitizeAlbum(track.album),
                localVolume = state.localVolume,
                canPlayPause = true,
                canPrev = state.queue.isNotEmpty(),
                canNext = state.queue.isNotEmpty(),
                canSeek = state.durationMs > 0,
                canSave = track.canSave && track.ready,
                channelBadge = channelBadge,
                lyrics = state.lyrics,
                connectedCount = state.peers.size,
                activeSessionSummary = state.statusText,
                hasQueue = state.queue.isNotEmpty(),
            )
        }
    }

    CompositionLocalProvider(LocalRootAmbientPalette provides ambientBackdropColors) {
        SharedTransitionLayout(modifier = modifier) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp
                val showStandalonePlayer = !hasRootMediaBar && standalonePlayerExpanded && mediaModel != null

                val trailingStatus = when {
                    state.isHost && state.peers.isEmpty() -> stringResource(R.string.party_status_zero_joined)
                    state.clockLocked -> stringResource(R.string.party_status_synced)
                    else -> stringResource(R.string.party_status_waiting)
                }

                SoundShareSessionFrame(
                    title = stringResource(R.string.party_title),
                    onBack = onBack,
                    trailingStatus = trailingStatus,
                    backdrop = if (hasRootBackdrop) {
                        null
                    } else {
                        {
                            GlassyAmbientBackdrop(
                                backdropColors = ambientBackdropColors,
                                baseColor = colors.bgCanvas,
                                modifier = Modifier.testTag("party_ambient_backdrop"),
                            )
                        }
                    },
                    bottomBar = {
                        if (isLandscapeSplit && !hasRootMediaBar && mediaModel != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = spacing.pageMargin, vertical = spacing.xs),
                                horizontalArrangement = Arrangement.spacedBy(spacing.gap),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AnimatedVisibility(
                                    visible = !showStandalonePlayer,
                                    enter = if (reducedMotion) EnterTransition.None else fadeIn(spring(stiffness = 380f)),
                                    exit = if (reducedMotion) ExitTransition.None else fadeOut(spring(stiffness = 420f)),
                                    modifier = Modifier.weight(1.35f),
                                ) {
                                    FloatingGlassMediaBar(
                                        media = mediaModel,
                                        onPlayPause = onPlayPause,
                                        onNext = onNext,
                                        onSeek = onSeek,
                                        onOpenPlayer = { standalonePlayerExpanded = true },
                                        onToggleMute = onToggleMute,
                                        onResync = onResync,
                                        onEndSession = requestStopParty,
                                        hapticEnabled = hapticEnabled,
                                        sharedTransitionScope = this@SharedTransitionLayout,
                                        animatedVisibilityScope = this@AnimatedVisibility,
                                    )
                                }
                                PartyDockedQueueBar(
                                    queue = state.queue,
                                    currentTrackIndex = state.currentTrackIndex,
                                    onClick = { queueSheetOpen = true },
                                    modifier = Modifier.weight(0.65f),
                                )
                            }
                        } else {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (!hasRootMediaBar && mediaModel != null) {
                                    AnimatedVisibility(
                                        visible = !showStandalonePlayer,
                                        enter = if (reducedMotion) EnterTransition.None else fadeIn(spring(stiffness = 380f)),
                                        exit = if (reducedMotion) ExitTransition.None else fadeOut(spring(stiffness = 420f)),
                                    ) {
                                        FloatingGlassMediaBar(
                                            media = mediaModel,
                                            onPlayPause = onPlayPause,
                                            onNext = onNext,
                                            onSeek = onSeek,
                                            onOpenPlayer = { standalonePlayerExpanded = true },
                                            onToggleMute = onToggleMute,
                                            onResync = onResync,
                                            onEndSession = requestStopParty,
                                            hapticEnabled = hapticEnabled,
                                            sharedTransitionScope = this@SharedTransitionLayout,
                                            animatedVisibilityScope = this@AnimatedVisibility,
                                            modifier = Modifier.padding(
                                                horizontal = spacing.pageMargin,
                                                vertical = spacing.xs,
                                            ),
                                        )
                                    }
                                }
                                PartyDockedQueueBar(
                                    queue = state.queue,
                                    currentTrackIndex = state.currentTrackIndex,
                                    onClick = { queueSheetOpen = true },
                                )
                            }
                        }
                    },
                    readingContent = {
                        if (state.errorBanner != null) {
                            InlineBanner(
                                banner = state.errorBanner,
                                onDismiss = onDismissError,
                            )
                        }
                        if (state.statusBanner != null) {
                            InlineBanner(
                                banner = state.statusBanner,
                                onDismiss = onDismissStatus,
                            )
                        }

                        SessionInviteCard(
                            hostIp = state.hostIp,
                            connectedCount = state.peers.size,
                            modeSlug = "party",
                            hostName = hostName,
                            pairingCode = if (state.isHost) state.pairingCode else "",
                            title = stringResource(R.string.party_invite_title),
                            hapticEnabled = hapticEnabled,
                            testTagPrefix = "party_invite",
                        )

                        PartyConnectedDevicesCard(
                            isHost = state.isHost,
                            statusText = state.statusText,
                            clockLocked = state.clockLocked,
                            peers = state.peers,
                            phones = state.phones,
                        )

                        PartyThisPhoneOutputCard(
                            channelMode = state.channelMode,
                            onSetChannelMode = onSetChannelMode,
                            hapticEnabled = hapticEnabled,
                        )

                        if (state.localTransfer != null) {
                            PartyTransferStrip(transfer = state.localTransfer)
                        }

                        if (state.queue.isNotEmpty() && currentTrack != null) {
                            PartyUpNextCard(
                                queue = state.queue,
                                currentTrackIndex = state.currentTrackIndex,
                                onOpenQueue = { queueSheetOpen = true },
                                hapticEnabled = hapticEnabled,
                            )

                            if (!isLandscapeSplit && state.telemetry != null) {
                                CollapsibleTelemetryStrip(telemetry = state.telemetry)
                            }
                        }
                    },
                    thumbContent = {
                        if ((isLandscapeSplit || currentTrack == null) && state.telemetry != null) {
                            CollapsibleTelemetryStrip(telemetry = state.telemetry)
                        }

                        SessionFooterBar(
                            destructiveLabel = stringResource(
                                if (state.isHost) R.string.party_stop_host else R.string.party_stop_peer,
                            ),
                            onDestructiveConfirmed = requestStopParty,
                            connectedCount = state.peers.size,
                            primaryLabel = if (state.isHost) stringResource(R.string.party_add_songs) else null,
                            primaryIcon = if (state.isHost) Icons.Rounded.Add else null,
                            onPrimaryClick = if (state.isHost) onAddSongs else null,
                            hapticEnabled = hapticEnabled,
                        )
                    },
                )

                if (!hasRootMediaBar) {
                    AnimatedVisibility(
                        visible = showStandalonePlayer,
                        enter = if (reducedMotion) EnterTransition.None else fadeIn(spring(stiffness = 340f)),
                        exit = if (reducedMotion) ExitTransition.None else fadeOut(spring(stiffness = 380f)),
                    ) {
                        if (mediaModel != null) {
                            SharedMusicPlayerScreen(
                                player = mediaModel,
                                onCollapse = { standalonePlayerExpanded = false },
                                onPlayPause = onPlayPause,
                                onPrev = onPrev,
                                onNext = onNext,
                                onSeek = onSeek,
                                onToggleMute = onToggleMute,
                                onVolumeChange = onSetVolume,
                                onResync = onResync,
                                onLeaveSession = {
                                    standalonePlayerExpanded = false
                                    requestStopParty()
                                },
                                onEnableOnlineLyrics = onEnableOnlineLyrics,
                                onSaveTrack = onSaveCurrentTrack,
                                onOpenQueue = { queueSheetOpen = true },
                                onOpenActiveMode = { standalonePlayerExpanded = false },
                                hapticEnabled = hapticEnabled,
                                backdropColors = ambientBackdropColors,
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this@AnimatedVisibility,
                            )
                        }
                    }
                }
            }
        }
    }

    if (queueSheetOpen) {
        PartyQueueModalSheet(
            queue = state.queue,
            currentTrackIndex = state.currentTrackIndex,
            isPlaying = state.isPlaying,
            undoTrack = undoTrack,
            onDismiss = { queueSheetOpen = false },
            onAddSongs = onAddSongs,
            onSelectTrack = onSelectTrack,
            onMoveTrack = onMoveTrack,
            onRemoveTrack = onRemoveTrack,
            onUndoRemove = onUndoRemove,
            onUndoTimeout = onCommitRemove,
            onSaveTrack = onSaveTrack,
            hapticEnabled = hapticEnabled,
        )
    }

    if (showStopConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showStopConfirmDialog = false },
            containerColor = colors.bgSurface,
            titleContentColor = colors.inkPeak,
            textContentColor = colors.inkSecondary,
            title = {
                Text(text = stringResource(R.string.party_stop_confirm_title))
            },
            text = {
                Text(text = stringResource(R.string.party_stop_confirm_message, state.peers.size))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showStopConfirmDialog = false
                        onStopParty()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.party_stop_confirm_action),
                        color = colors.ledError,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showStopConfirmDialog = false }) {
                    Text(
                        text = stringResource(R.string.party_stop_confirm_cancel),
                        color = colors.inkPrimary,
                    )
                }
            },
            modifier = Modifier.testTag("party_stop_confirm_dialog"),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartyConnectedDevicesCard(
    isHost: Boolean,
    statusText: String,
    clockLocked: Boolean,
    peers: List<PhoneChipModel>,
    phones: List<PhoneChipModel> = emptyList(),
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    // Every phone in the party (this one included) once the host has reported its guests;
    // until then, the other phones.
    val shown = phones.ifEmpty { peers }

    TonalSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("party_connected_devices_card"),
        contentPadding = PaddingValues(16.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.party_connected_devices_title),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.inkPeak,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .padding(end = 8.dp),
            )
            if (peers.isNotEmpty() || isHost) {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.toneHighlight,
                    modifier = Modifier.align(Alignment.CenterVertically),
                ) {
                    Text(
                        // No guests yet: 0, next to "No listeners yet". Otherwise every phone.
                        text = (if (peers.isEmpty()) 0 else shown.size).toString(),
                        style = SoundShareThemeTokens.tabular.statSm,
                        color = if (peers.isNotEmpty()) colors.inkPeak else colors.inkSecondary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }
        }

        if (peers.isEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.party_no_listeners),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            if (statusText.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.height(12.dp))
            PhoneChipRow(phones = shown)
        }
    }
}

@Composable
private fun PartyThisPhoneOutputCard(
    channelMode: StereoChannelMode,
    onSetChannelMode: (StereoChannelMode) -> Unit,
    hapticEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors

    TonalSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("party_this_phone_output_card"),
        contentPadding = PaddingValues(16.dp),
    ) {
        Text(
            text = stringResource(R.string.party_this_phone_output),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SegmentedOptionRow(
            options = listOf(
                stringResource(R.string.party_channel_stereo),
                stringResource(R.string.party_channel_left),
                stringResource(R.string.party_channel_right),
            ),
            selectedIndex = channelMode.wireValue,
            onSelect = { idx ->
                val mode = StereoChannelMode.entries.getOrElse(idx) { StereoChannelMode.STEREO }
                onSetChannelMode(mode)
            },
            hapticEnabled = hapticEnabled,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PartyUpNextCard(
    queue: List<PartyTrackUi>,
    currentTrackIndex: Int,
    onOpenQueue: () -> Unit,
    hapticEnabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val upcomingTracks = remember(queue, currentTrackIndex) {
        when {
            queue.isEmpty() -> emptyList()
            currentTrackIndex < 0 -> queue.take(3)
            currentTrackIndex < queue.lastIndex -> queue.drop(currentTrackIndex + 1).take(3)
            else -> emptyList()
        }
    }
    val queueCountText = when (queue.size) {
        1 -> stringResource(R.string.party_queue_bar_one)
        else -> stringResource(R.string.party_queue_bar_many, queue.size)
    }

    TonalSurfaceCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("party_up_next_card")
            .clip(SoundShareCorners.surface)
            .clickable(role = Role.Button) {
                if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onOpenQueue()
            },
        contentPadding = PaddingValues(16.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .padding(end = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.party_up_next_title),
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inkPeak,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                shape = SoundShareCorners.pill,
                color = colors.toneHighlight,
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                Row(
                    modifier = Modifier.padding(start = 10.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = queueCountText,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkPrimary,
                        maxLines = 1,
                    )
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        if (upcomingTracks.isEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.party_up_next_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            val basePosition = if (currentTrackIndex >= 0) currentTrackIndex + 2 else 1
            Spacer(modifier = Modifier.height(12.dp))
            HairlineDivider()
            Spacer(modifier = Modifier.height(12.dp))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                upcomingTracks.forEachIndexed { idx, track ->
                    val cleaned = remember(track.id, track.title, track.artist, track.album) {
                        TrackMetadataFormatter.format(
                            rawTitle = track.title,
                            rawArtist = track.artist,
                            rawAlbum = track.album,
                        )
                    }
                    val artistLine = cleaned.artist.takeIf { it.isNotBlank() }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 34.dp, minHeight = 34.dp)
                                .clip(SoundShareCorners.inset)
                                .background(colors.toneHighlight)
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = (basePosition + idx).toString(),
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkPeak,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = cleaned.title,
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPeak,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (artistLine != null) {
                                Text(
                                    text = artistLine,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (track.durationText.isNotBlank()) {
                            Text(
                                text = track.durationText,
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PartyTransferStrip(transfer: PartyTransferUi) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val clamped = transfer.percent.coerceIn(0, 100)
    val animatedFraction by animateFloatAsState(
        targetValue = (clamped / 100f).coerceIn(0f, 1f),
        animationSpec = if (reducedMotion) snap() else spring(stiffness = 380f),
        label = "party_transfer_progress",
    )

    TonalSurfaceCard(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = if (transfer.complete) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                    contentDescription = null,
                    tint = if (transfer.complete) colors.ledSuccess else colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = if (transfer.complete) {
                        stringResource(R.string.party_transfer_complete)
                    } else {
                        stringResource(R.string.party_transfer_receiving, transfer.trackName)
                    },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.party_transfer_percent, clamped),
                style = SoundShareThemeTokens.tabular.statSm,
                color = if (transfer.complete) colors.ledSuccess else colors.inkSecondary,
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(SoundShareCorners.pill)
                .background(colors.toneRaised),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(animatedFraction)
                    .height(6.dp)
                    .clip(SoundShareCorners.pill)
                    .background(if (transfer.complete) colors.ledSuccess else colors.inkPrimary),
            )
        }
    }
}

@Composable
fun PartyEndedScreen(
    state: PartyUiState.Ended,
    onBackToHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    SoundShareSessionFrame(
        title = stringResource(R.string.party_title),
        onBack = onBackToHome,
        modifier = modifier,
        readingContent = {
            SurfaceSection(contentPadding = PaddingValues(16.dp)) {
                Text(
                    text = stringResource(
                        if (state.isError) R.string.party_ended_title_error else R.string.party_ended_title_done,
                    ),
                    style = MaterialTheme.typography.titleLarge,
                    color = if (state.isError) colors.ledError else colors.inkPeak,
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = state.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        },
        thumbContent = {
            PrimaryActionButton(
                label = stringResource(R.string.party_back_to_home),
                onClick = onBackToHome,
            )
        },
    )
}

private fun buildArtistAlbumLine(track: PartyTrackUi): String? {
    val cleaned = TrackMetadataFormatter.format(
        rawTitle = track.title,
        rawArtist = track.artist,
        rawAlbum = track.album,
    )
    val artist = cleaned.artist.takeIf { it.isNotBlank() }
    val album = TrackMetadataFormatter.sanitizeAlbum(track.album).takeIf { it.isNotBlank() }
    val joined = listOfNotNull(artist, album).joinToString(" · ")
    return joined.ifBlank { null }
}

@Preview(showBackground = true)
@Composable
private fun PartyJoinFormPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        PartyScreen(
            state = PartyUiState.JoinForm(
                hostIp = "192.168.1.42",
                code6 = "4829",
            ),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PartyActiveEmptyPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        PartyScreen(
            state = PartyUiState.Active(
                isHost = true,
                hostIp = "192.168.1.42",
                pairingCode = "482917",
                statusText = "Waiting for phones to join",
                clockLocked = true,
                peers = emptyList(),
                queue = emptyList(),
                currentTrackIndex = -1,
                isPlaying = false,
                positionMs = 0,
                durationMs = 0,
                channelMode = StereoChannelMode.STEREO,
            ),
            hostName = "Studio Phone",
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PartyActivePlayingPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        PartyScreen(
            state = PartyUiState.Active(
                isHost = true,
                hostIp = "192.168.1.42",
                pairingCode = "482917",
                statusText = "2 phones connected · 2 synced",
                clockLocked = true,
                peers = listOf(
                    PhoneChipModel(1, "Pixel 8", LedStatus.LIVE),
                    PhoneChipModel(2, "Galaxy S24", LedStatus.LIVE),
                ),
                queue = listOf(
                    PartyTrackUi(
                        id = "1",
                        title = "Singularity",
                        artist = "Jon Hopkins",
                        album = "Singularity",
                        durationMs = 389_000,
                        durationText = "6:29",
                        formatDesc = "FLAC Lossless",
                        ready = true,
                        canSave = true,
                    ),
                    PartyTrackUi(
                        id = "2",
                        title = "Blurred",
                        artist = "Kiasmos",
                        album = "Blurred EP",
                        durationMs = 304_000,
                        durationText = "5:04",
                        formatDesc = "FLAC Lossless",
                        ready = true,
                        canSave = true,
                    ),
                ),
                currentTrackIndex = 0,
                isPlaying = true,
                positionMs = 134_000,
                durationMs = 389_000,
                channelMode = StereoChannelMode.STEREO,
                lyrics = PartyLyricsUi(
                    visible = true,
                    isSynced = true,
                    source = "lrclib.net",
                    lines = listOf(
                        "Instrumental intro",
                        "Sub-bass pulse builds",
                        "Main arpeggio enters",
                    ),
                    activeLineIndex = 1,
                    activeLineText = "Sub-bass pulse builds",
                ),
                telemetry = TelemetrySummary(
                    headline = "Clock locked · RTT 1.4 ms · 0 underruns",
                    metrics = listOf(
                        TelemetryMetric("Round-trip (RTT)", "1.4 ms"),
                        TelemetryMetric("Clock uncertainty", "42 µs", LedStatus.LIVE),
                        TelemetryMetric("PLL drift", "+0.34 ppm"),
                        TelemetryMetric("Underruns", "0", LedStatus.LIVE),
                        TelemetryMetric("Clock lock", "Locked", LedStatus.LIVE),
                        TelemetryMetric("PLL lock", "Locked", LedStatus.LIVE),
                    ),
                ),
            ),
            hostName = "Studio Phone",
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PartyEndedPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        PartyScreen(
            state = PartyUiState.Ended(
                message = FsProtocol.errorText(-8),
                isError = true,
            ),
        )
    }
}
