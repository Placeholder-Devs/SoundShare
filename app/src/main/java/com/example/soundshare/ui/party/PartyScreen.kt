package com.example.soundshare.ui.party

import android.graphics.Bitmap
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.fileshare.FsProtocol
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.HoldToStopButton
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.InsetWell
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PairingCodeStrip
import com.example.soundshare.ui.components.PhoneChipRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.buildJoinUri
import com.example.soundshare.ui.components.generateQrBitmap
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.state.InlineBannerModel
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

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

@OptIn(ExperimentalFoundationApi::class)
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
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val coroutineScope = rememberCoroutineScope()
    var queueSheetOpen by rememberSaveable { mutableStateOf(false) }
    var fullScreenLyrics by rememberSaveable { mutableStateOf(false) }
    val currentTrack = state.queue.getOrNull(state.currentTrackIndex)

    LaunchedEffect(currentTrack?.id) {
        if (currentTrack == null) {
            fullScreenLyrics = false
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
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 2 })
    val reducedMotion = SoundShareThemeTokens.reducedMotion

    CompositionLocalProvider(LocalRootAmbientPalette provides ambientBackdropColors) {
        BoxWithConstraints(modifier = modifier) {
            val isLandscapeSplit = maxWidth > maxHeight && maxWidth >= 540.dp

            SoundShareSessionFrame(
                title = stringResource(R.string.party_title),
                onBack = onBack,
                trailingStatus = if (state.clockLocked) stringResource(R.string.party_status_synced) else null,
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
                    val mediaModel = if (currentTrack != null) {
                        val cleaned = TrackMetadataFormatter.format(
                            rawTitle = currentTrack.title,
                            rawArtist = currentTrack.artist,
                            rawAlbum = currentTrack.album,
                        )
                        val sub = buildArtistAlbumLine(currentTrack).orEmpty()
                        GlobalMediaBarModel(
                            trackId = currentTrack.id,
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
                        )
                    } else {
                        null
                    }
                    if (isLandscapeSplit && !hasRootMediaBar && mediaModel != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = spacing.pageMargin, vertical = spacing.xs),
                            horizontalArrangement = Arrangement.spacedBy(spacing.gap),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            FloatingGlassMediaBar(
                                media = mediaModel,
                                onPlayPause = onPlayPause,
                                onNext = onNext,
                                onSeek = onSeek,
                                onToggleMute = onToggleMute,
                                onResync = onResync,
                                onEndSession = onStopParty,
                                hapticEnabled = hapticEnabled,
                                modifier = Modifier.weight(1.35f),
                            )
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
                                FloatingGlassMediaBar(
                                    media = mediaModel,
                                    onPlayPause = onPlayPause,
                                    onNext = onNext,
                                    onSeek = onSeek,
                                    onToggleMute = onToggleMute,
                                    onResync = onResync,
                                    onEndSession = onStopParty,
                                    hapticEnabled = hapticEnabled,
                                    modifier = Modifier.padding(
                                        horizontal = spacing.pageMargin,
                                        vertical = spacing.xs,
                                    ),
                                )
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

                    if (state.queue.isEmpty() || currentTrack == null) {
                        PartyHostAndCodeSection(
                            isHost = state.isHost,
                            hostIp = state.hostIp,
                            pairingCode = state.pairingCode,
                            hostName = hostName,
                        )

                        PartyPeersAndStatusStrip(
                            statusText = state.statusText,
                            clockLocked = state.clockLocked,
                            peers = state.peers,
                        )

                        if (state.localTransfer != null) {
                            PartyTransferStrip(transfer = state.localTransfer)
                        }

                        PartyEmptyQueueSection(
                            isHost = state.isHost,
                            hostIp = state.hostIp,
                            pairingCode = state.pairingCode,
                            hostName = hostName,
                        )
                    } else if (isLandscapeSplit) {
                        PartyHostAndCodeSection(
                            isHost = state.isHost,
                            hostIp = state.hostIp,
                            pairingCode = state.pairingCode,
                            hostName = hostName,
                        )

                        PartyPeersAndStatusStrip(
                            statusText = state.statusText,
                            clockLocked = state.clockLocked,
                            peers = state.peers,
                        )

                        if (state.localTransfer != null) {
                            PartyTransferStrip(transfer = state.localTransfer)
                        }

                        // Wide landscape keeps Player card in thumb pane & Lyrics card here side-by-side
                        val cleanedTrack = remember(
                            currentTrack.id,
                            currentTrack.title,
                            currentTrack.artist,
                            currentTrack.album,
                        ) {
                            val cleaned = TrackMetadataFormatter.format(
                                rawTitle = currentTrack.title,
                                rawArtist = currentTrack.artist,
                                rawAlbum = currentTrack.album,
                            )
                            currentTrack.copy(title = cleaned.title, artist = cleaned.artist)
                        }
                        PartyLyricsGlassCard(
                            track = cleanedTrack,
                            lyrics = state.lyrics,
                            isPlaying = state.isPlaying,
                            positionMs = state.positionMs,
                            durationMs = state.durationMs,
                            onSeek = onSeek,
                            onEnableOnlineLyrics = onEnableOnlineLyrics,
                            onOpenFullScreenLyrics = { fullScreenLyrics = true },
                            hapticEnabled = hapticEnabled,
                            isHost = state.isHost,
                        )
                    } else {
                        // Portrait: feature separated Player / Lyrics cards right up front with full visibility
                        PartyPeersAndStatusStrip(
                            statusText = state.statusText,
                            clockLocked = state.clockLocked,
                            peers = state.peers,
                        )

                        if (state.localTransfer != null) {
                            PartyTransferStrip(transfer = state.localTransfer)
                        }

                        val cleanedTrack = remember(
                            currentTrack.id,
                            currentTrack.title,
                            currentTrack.artist,
                            currentTrack.album,
                        ) {
                            val cleaned = TrackMetadataFormatter.format(
                                rawTitle = currentTrack.title,
                                rawArtist = currentTrack.artist,
                                rawAlbum = currentTrack.album,
                            )
                            currentTrack.copy(title = cleaned.title, artist = cleaned.artist)
                        }

                        HorizontalPager(
                            state = pagerState,
                            beyondViewportPageCount = 1,
                            pageSpacing = spacing.gap,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("party_player_lyrics_pager"),
                        ) { page ->
                            if (page == 0) {
                                PartyPlayerGlassCard(
                                    track = currentTrack,
                                    albumArt = albumArt,
                                    isAlbumArtError = effectiveArtError,
                                    lyrics = state.lyrics,
                                    isPlaying = state.isPlaying,
                                    positionMs = state.positionMs,
                                    durationMs = state.durationMs,
                                    isHost = state.isHost,
                                    clockLocked = state.clockLocked,
                                    isMuted = state.isMuted,
                                    localVolume = state.localVolume,
                                    onPlayPause = onPlayPause,
                                    onPrev = onPrev,
                                    onNext = onNext,
                                    onSeek = onSeek,
                                    onToggleMute = onToggleMute,
                                    onSetVolume = onSetVolume,
                                    onResync = onResync,
                                    onStopParty = onStopParty,
                                    hapticEnabled = hapticEnabled,
                                    onOpenLyricsPage = {
                                        onToggleLyrics()
                                        coroutineScope.launch {
                                            if (reducedMotion) {
                                                pagerState.scrollToPage(1)
                                            } else {
                                                pagerState.animateScrollToPage(1)
                                            }
                                        }
                                    },
                                    onOpenFullScreenLyrics = { fullScreenLyrics = true },
                                    onSaveCurrentTrack = onSaveCurrentTrack,
                                )
                            } else {
                                PartyLyricsGlassCard(
                                    track = cleanedTrack,
                                    lyrics = state.lyrics,
                                    isPlaying = state.isPlaying,
                                    positionMs = state.positionMs,
                                    durationMs = state.durationMs,
                                    onSeek = onSeek,
                                    onEnableOnlineLyrics = onEnableOnlineLyrics,
                                    onOpenFullScreenLyrics = { fullScreenLyrics = true },
                                    onShowPlayerCard = {
                                        coroutineScope.launch {
                                            if (reducedMotion) {
                                                pagerState.scrollToPage(0)
                                            } else {
                                                pagerState.animateScrollToPage(0)
                                            }
                                        }
                                    },
                                    hapticEnabled = hapticEnabled,
                                    isHost = state.isHost,
                                )
                            }
                        }

                        PartyHostAndCodeSection(
                            isHost = state.isHost,
                            hostIp = state.hostIp,
                            pairingCode = state.pairingCode,
                            hostName = hostName,
                        )

                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.party_channel_mode_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            SegmentedOptionRow(
                                options = listOf(
                                    stringResource(R.string.party_channel_stereo),
                                    stringResource(R.string.party_channel_left),
                                    stringResource(R.string.party_channel_right),
                                ),
                                selectedIndex = state.channelMode.wireValue,
                                onSelect = { idx ->
                                    val mode = StereoChannelMode.entries.getOrElse(idx) { StereoChannelMode.STEREO }
                                    onSetChannelMode(mode)
                                },
                                hapticEnabled = hapticEnabled,
                            )
                        }

                        if (state.telemetry != null) {
                            CollapsibleTelemetryStrip(telemetry = state.telemetry)
                        }
                    }
                },
                thumbContent = {
                    if (isLandscapeSplit && currentTrack != null) {
                        PartyPlayerGlassCard(
                            track = currentTrack,
                            albumArt = albumArt,
                            isAlbumArtError = effectiveArtError,
                            lyrics = state.lyrics,
                            isPlaying = state.isPlaying,
                            positionMs = state.positionMs,
                            durationMs = state.durationMs,
                            isHost = state.isHost,
                            clockLocked = state.clockLocked,
                            isMuted = state.isMuted,
                            localVolume = state.localVolume,
                            onPlayPause = onPlayPause,
                            onPrev = onPrev,
                            onNext = onNext,
                            onSeek = onSeek,
                            onToggleMute = onToggleMute,
                            onSetVolume = onSetVolume,
                            onResync = onResync,
                            onStopParty = onStopParty,
                            hapticEnabled = hapticEnabled,
                            onOpenLyricsPage = onToggleLyrics,
                            onOpenFullScreenLyrics = { fullScreenLyrics = true },
                            onSaveCurrentTrack = onSaveCurrentTrack,
                        )
                    } else if (currentTrack == null && state.isHost) {
                        HostBorderlessTransport(
                            isPlaying = state.isPlaying,
                            onPlayPause = onPlayPause,
                            onPrev = onPrev,
                            onNext = onNext,
                            enabled = false,
                            hapticEnabled = hapticEnabled,
                        )

                        AppleMusicPlayerScrubber(
                            positionMs = state.positionMs,
                            durationMs = state.durationMs,
                            interactive = false,
                            onSeek = onSeek,
                        )
                    }

                    if (isLandscapeSplit || currentTrack == null) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = stringResource(R.string.party_channel_mode_label),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(horizontal = 4.dp),
                            )
                            SegmentedOptionRow(
                                options = listOf(
                                    stringResource(R.string.party_channel_stereo),
                                    stringResource(R.string.party_channel_left),
                                    stringResource(R.string.party_channel_right),
                                ),
                                selectedIndex = state.channelMode.wireValue,
                                onSelect = { idx ->
                                    val mode = StereoChannelMode.entries.getOrElse(idx) { StereoChannelMode.STEREO }
                                    onSetChannelMode(mode)
                                },
                                hapticEnabled = hapticEnabled,
                            )
                        }

                        if (state.telemetry != null) {
                            CollapsibleTelemetryStrip(telemetry = state.telemetry)
                        }
                    }

                    if (state.isHost) {
                        MirroredActionRow(
                            secondaryContent = {
                                HoldToStopButton(
                                    label = stringResource(R.string.party_stop_host),
                                    connectedCount = state.peers.size,
                                    onStopConfirmed = onStopParty,
                                    modifier = Modifier.weight(1f),
                                )
                            },
                            primaryContent = {
                                PrimaryActionButton(
                                    label = stringResource(R.string.party_add_songs),
                                    icon = Icons.Rounded.Add,
                                    onClick = onAddSongs,
                                    modifier = Modifier.weight(1f),
                                )
                            },
                        )
                    } else {
                        HoldToStopButton(
                            label = stringResource(R.string.party_stop_peer),
                            connectedCount = state.peers.size,
                            onStopConfirmed = onStopParty,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
            )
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
        )
    }

    if (fullScreenLyrics && currentTrack != null) {
        val cleaned = TrackMetadataFormatter.format(
            rawTitle = currentTrack.title,
            rawArtist = currentTrack.artist,
            rawAlbum = currentTrack.album,
        )
        val subtitle = buildArtistAlbumLine(currentTrack)
            ?: stringResource(R.string.party_synced_playback)
        FullScreenGlassLyricsDialog(
            track = currentTrack.copy(title = cleaned.title, artist = cleaned.artist),
            subtitle = subtitle,
            albumArt = albumArt,
            lyrics = state.lyrics,
            isPlaying = state.isPlaying,
            positionMs = state.positionMs,
            durationMs = state.durationMs,
            onPlayPause = onPlayPause,
            onPrev = onPrev,
            onNext = onNext,
            onSeek = onSeek,
            onDismiss = { fullScreenLyrics = false },
            isAlbumArtError = effectiveArtError,
            hapticEnabled = hapticEnabled,
            backdropColors = if (colors.bgCanvas.luminance() <= 0.5f) ambientBackdropColors else null,
        )
    }
}

@Composable
private fun PartyHostAndCodeSection(
    isHost: Boolean,
    hostIp: String,
    pairingCode: String,
    hostName: String,
) {
    val colors = SoundShareThemeTokens.colors
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current
    var copiedIp by remember { mutableStateOf(false) }

    LaunchedEffect(copiedIp) {
        if (copiedIp) {
            delay(1500L)
            copiedIp = false
        }
    }

    SurfaceSection {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.party_host_ip_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Text(
                    text = hostIp.ifBlank { stringResource(R.string.party_host_ip_unknown) },
                    style = SoundShareThemeTokens.tabular.statMd,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (hostIp.isNotBlank()) {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.bgElevated,
                    border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
                    modifier = Modifier
                        .heightIn(min = 36.dp)
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Button) {
                            clipboard.setText(AnnotatedString(hostIp.trim()))
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            copiedIp = true
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (copiedIp) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            tint = if (copiedIp) colors.ledSuccess else colors.inkPrimary,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(if (copiedIp) R.string.party_copied else R.string.party_copy),
                            style = MaterialTheme.typography.labelMedium,
                            color = if (copiedIp) colors.ledSuccess else colors.inkPrimary,
                        )
                    }
                }
            }
        }

        if (isHost && pairingCode.isNotBlank()) {
            HairlineDivider()
            PairingCodeStrip(
                code6 = pairingCode,
                hostIp = hostIp,
                modeSlug = "party",
                hostName = hostName.ifBlank { stringResource(R.string.party_title) },
                onRotateCode = null,
            )
        }
    }
}

@Composable
private fun PartyPeersAndStatusStrip(
    statusText: String,
    clockLocked: Boolean,
    peers: List<PhoneChipModel>,
) {
    val colors = SoundShareThemeTokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LedIndicatorDot(status = if (clockLocked) LedStatus.LIVE else LedStatus.WARNING)
            Text(
                text = statusText.ifBlank {
                    when (peers.size) {
                        0 -> stringResource(R.string.party_waiting_phones)
                        1 -> stringResource(R.string.party_phones_count_one)
                        else -> stringResource(R.string.party_phones_count_many, peers.size)
                    }
                },
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (peers.isNotEmpty()) {
            PhoneChipRow(phones = peers)
        }
    }
}

@Composable
private fun PartyTransferStrip(transfer: PartyTransferUi) {
    val colors = SoundShareThemeTokens.colors
    val clamped = transfer.percent.coerceIn(0, 100)
    SurfaceSection(contentPadding = PaddingValues(14.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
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
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.party_transfer_percent, clamped),
                style = SoundShareThemeTokens.tabular.statSm,
                color = if (transfer.complete) colors.ledSuccess else colors.inkSecondary,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(SoundShareCorners.pill)
                .background(colors.bgRecessed),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(clamped / 100f)
                    .height(6.dp)
                    .clip(SoundShareCorners.pill)
                    .background(if (transfer.complete) colors.ledSuccess else colors.inkPrimary),
            )
        }
    }
}

@Composable
private fun PartyEmptyQueueSection(
    isHost: Boolean,
    hostIp: String,
    pairingCode: String,
    hostName: String,
) {
    val colors = SoundShareThemeTokens.colors
    val cleanCode = pairingCode.filter { it.isDigit() }
    val showQr = isHost && cleanCode.length == 6 && hostIp.isNotBlank()

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(
                if (isHost) R.string.party_queue_empty_host_title else R.string.party_queue_empty_peer_title,
            ),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(
                if (isHost) R.string.party_queue_empty_host_body else R.string.party_queue_empty_peer_body,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )

        if (showQr) {
            val payload = remember(hostIp, cleanCode, hostName) {
                buildJoinUri(
                    mode = "party",
                    hostIpv4 = hostIp,
                    code6 = cleanCode,
                    hostName = hostName,
                )
            }
            val qrBitmap = remember(payload) { generateQrBitmap(payload, 384) }
            if (qrBitmap != null) {
                Spacer(modifier = Modifier.height(14.dp))
                InsetWell {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(SoundShareCorners.inset)
                                .background(Color.White)
                                .padding(10.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = FsProtocol.spacedCode(cleanCode),
                                modifier = Modifier.size(148.dp),
                            )
                        }
                        Text(
                            text = stringResource(R.string.pairing_qr_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPeak,
                        )
                        Text(
                            text = stringResource(R.string.party_qr_empty_hint),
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
private fun PartyPlayerGlassCard(
    track: PartyTrackUi,
    albumArt: Bitmap?,
    isAlbumArtError: Boolean,
    lyrics: PartyLyricsUi,
    isPlaying: Boolean,
    positionMs: Int,
    durationMs: Int,
    isHost: Boolean,
    clockLocked: Boolean,
    isMuted: Boolean,
    localVolume: Float,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Int) -> Unit,
    onToggleMute: () -> Unit,
    onSetVolume: (Float) -> Unit,
    onResync: () -> Unit,
    onStopParty: () -> Unit,
    hapticEnabled: Boolean,
    onOpenLyricsPage: () -> Unit,
    onOpenFullScreenLyrics: () -> Unit,
    onSaveCurrentTrack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cleaned = remember(track.id, track.title, track.artist, track.album) {
        TrackMetadataFormatter.format(
            rawTitle = track.title,
            rawArtist = track.artist,
            rawAlbum = track.album,
        )
    }
    ElevatedGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("party_player_card"),
        contentPadding = PaddingValues(14.dp),
    ) {
        PartyAlbumArtworkFrame(
            trackTitle = cleaned.title,
            formatDesc = track.formatDesc,
            albumArt = albumArt,
            isAlbumArtError = isAlbumArtError,
            isPlaying = isPlaying,
            maxFrameWidth = 280.dp,
        )

        Spacer(modifier = Modifier.height(8.dp))

        val colors = SoundShareThemeTokens.colors
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = cleaned.title,
                    style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildArtistAlbumLine(track)
                    ?: stringResource(
                        if (isHost) {
                            R.string.party_synced_playback
                        } else if (clockLocked) {
                            R.string.party_receiver_synced_badge
                        } else {
                            R.string.party_receiver_syncing_badge
                        },
                    )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactPillButton(
                    icon = Icons.Rounded.Lyrics,
                    label = stringResource(R.string.party_lyrics_button),
                    selected = lyrics.visible,
                    enabled = true,
                    onClick = onOpenLyricsPage,
                    modifier = Modifier.testTag("party_open_lyrics_page_btn"),
                )
                if (lyrics.isSynced || lyrics.plainText.isNotBlank()) {
                    CompactPillButton(
                        icon = Icons.Rounded.OpenInFull,
                        label = stringResource(R.string.party_lyrics_fullscreen_open),
                        selected = false,
                        enabled = true,
                        onClick = onOpenFullScreenLyrics,
                        iconOnly = true,
                    )
                }
                CompactPillButton(
                    icon = Icons.Rounded.Bookmark,
                    label = stringResource(R.string.party_save_button),
                    selected = false,
                    enabled = track.canSave && track.ready,
                    onClick = onSaveCurrentTrack,
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        AppleMusicPlayerScrubber(
            positionMs = positionMs,
            durationMs = durationMs,
            interactive = isHost,
            onSeek = onSeek,
        )

        Spacer(modifier = Modifier.height(6.dp))

        if (isHost) {
            HostBorderlessTransport(
                isPlaying = isPlaying,
                onPlayPause = onPlayPause,
                onPrev = onPrev,
                onNext = onNext,
                enabled = true,
                hapticEnabled = hapticEnabled,
            )
        } else {
            ReceiverControlStrip(
                isSynced = clockLocked,
                isMuted = isMuted,
                volume = localVolume,
                onToggleMute = onToggleMute,
                onVolumeChange = onSetVolume,
                onResync = onResync,
                onLeaveSession = onStopParty,
                hapticEnabled = hapticEnabled,
            )
        }
    }
}

@Composable
private fun CompactPillButton(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconOnly: Boolean = false,
) {
    val colors = SoundShareThemeTokens.colors
    Surface(
        shape = SoundShareCorners.pill,
        color = if (selected) colors.inkPrimary else colors.bgElevated,
        border = BorderStroke(
            SoundShareThemeTokens.spacing.hairline,
            if (selected) colors.inkPrimary else colors.border,
        ),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(SoundShareCorners.pill)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClickLabel = if (iconOnly) label else null,
                onClick = onClick,
            ),
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = if (iconOnly) 12.dp else 10.dp,
                vertical = 8.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = if (iconOnly) label else null,
                tint = when {
                    !enabled -> colors.inkMuted
                    selected -> colors.onPrimaryFill
                    else -> colors.inkPrimary
                },
                modifier = Modifier.size(16.dp),
            )
            if (!iconOnly) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = when {
                        !enabled -> colors.inkMuted
                        selected -> colors.onPrimaryFill
                        else -> colors.inkPrimary
                    },
                    maxLines = 1,
                )
            }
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LedIndicatorDot(status = if (state.isError) LedStatus.ERROR else LedStatus.IDLE)
                    Text(
                        text = stringResource(
                            if (state.isError) R.string.party_ended_title_error else R.string.party_ended_title_done,
                        ),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                    )
                }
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
    val album = track.album.trim().takeIf { it.isNotBlank() }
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
