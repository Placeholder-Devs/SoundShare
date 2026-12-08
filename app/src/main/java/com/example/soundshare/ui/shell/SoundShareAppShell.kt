package com.example.soundshare.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.ui.components.SessionBar
import com.example.soundshare.ui.home.HomeScreen
import com.example.soundshare.ui.party.FloatingGlassMediaBar
import com.example.soundshare.ui.party.GlassyAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.party.LocalRootAmbientPalette
import com.example.soundshare.ui.party.rememberAmbientBackdropColors
import com.example.soundshare.ui.player.SharedMusicPlayerScreen
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Top-level Compose navigation shell hosting Home, Party, Surround, Direct (Send/Receive/Two-way),
 * and Settings destinations, plus the unified mini-player / expandable [SharedMusicPlayerScreen],
 * global dialogs/sheets, and system-Back session retention.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun SoundShareAppShell(
    viewModel: ShellViewModel,
    mediaBar: GlobalMediaBarModel? = null,
    hapticEnabled: Boolean = true,
    onMediaPlayPause: () -> Unit = {},
    onMediaPrev: () -> Unit = {},
    onMediaNext: () -> Unit = {},
    onMediaSeek: (Int) -> Unit = {},
    onMediaToggleMute: () -> Unit = {},
    onMediaSetVolume: (Float) -> Unit = {},
    onMediaResync: () -> Unit = {},
    onMediaEndSession: (() -> Unit)? = null,
    onMediaEnableOnlineLyrics: () -> Unit = {},
    onMediaSaveTrack: (() -> Unit)? = null,
    onOpenActiveMode: (() -> Unit)? = null,
    onOpenQueue: (() -> Unit)? = null,
    onOpenFullScreenLyrics: (() -> Unit)? = null,
    onSwipeNext: () -> Unit = onMediaNext,
    onSwipePrevious: () -> Unit = onMediaPrev,
    initialPlayerExpanded: Boolean = false,
    onPlayerExpandedChange: ((Boolean) -> Unit)? = null,
    reducedMotion: Boolean? = null,
    partyContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    surroundContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    binauralContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    directSendContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    directReceiveContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    directDuplexContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    settingsContent: @Composable (
        onBackToHome: () -> Unit,
        sessionBar: (@Composable () -> Unit)?,
    ) -> Unit = { _, _ -> },
) {
    val context = LocalContext.current
    val homeState by viewModel.uiState.collectAsStateWithLifecycle()
    val activeDestination by viewModel.activeDestination.collectAsStateWithLifecycle()
    val ergonomics by viewModel.ergonomics.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val discoveryError by viewModel.discoveryError.collectAsStateWithLifecycle()
    val scannerNotice by viewModel.scannerNotice.collectAsStateWithLifecycle()
    val showHostSheet by viewModel.showHostSheet.collectAsStateWithLifecycle()
    val enterCodePrefill by viewModel.enterCodePrefill.collectAsStateWithLifecycle()

    var scanQrAvailable by rememberSaveable {
        mutableStateOf(QrCodeScannerHelper.isBasicEnvironmentSupported(context))
    }
    LaunchedEffect(context) {
        QrCodeScannerHelper.checkAvailability(context) { available ->
            scanQrAvailable = available
        }
    }

    var isPlayerExpanded by rememberSaveable { mutableStateOf(initialPlayerExpanded) }
    LaunchedEffect(mediaBar == null) {
        if (mediaBar == null && isPlayerExpanded) {
            isPlayerExpanded = false
            onPlayerExpandedChange?.invoke(false)
        }
    }
    val playerVisible = isPlayerExpanded && mediaBar != null

    BackHandler(enabled = playerVisible) {
        isPlayerExpanded = false
        onPlayerExpandedChange?.invoke(false)
    }

    BackHandler(enabled = !playerVisible && activeDestination != AppDestination.HOME) {
        viewModel.onSystemBack()
    }

    val renderBody: @Composable () -> Unit = {
        val motion = SoundShareThemeTokens.motion
        val colors = SoundShareThemeTokens.colors
        val spacing = SoundShareThemeTokens.spacing
        val effectiveReducedMotion = SoundShareThemeTokens.reducedMotion
        val activeSession = homeState.activeSession
        val suppressSessionBar = mediaBar != null && activeSession?.mode == mediaBar.mode
        val dockedSessionBar: (@Composable () -> Unit)? = if (suppressSessionBar) {
            null
        } else {
            activeSession?.let { session ->
                {
                    SessionBar(
                        session = session,
                        modeIcon = modeIcon(session.mode),
                        onOpenSession = viewModel::openActiveSession,
                        onStopSession = viewModel::stopActiveSessionFromBar,
                    )
                }
            }
        }

        val rootBackdropColors = rememberAmbientBackdropColors(
            trackKey = mediaBar?.trackId,
            albumArt = mediaBar?.albumArt,
            isActive = mediaBar != null &&
                mediaBar.isPlaying &&
                mediaBar.albumArt != null &&
                !mediaBar.isAlbumArtError,
            isAlbumArtError = mediaBar?.isAlbumArtError == true,
            defaultBaseColor = colors.bgCanvas,
        )
        val hasRootMediaBar = mediaBar != null

        CompositionLocalProvider(
            LocalHasRootAmbientBackdrop provides true,
            LocalHasRootMediaBar provides hasRootMediaBar,
            LocalRootAmbientPalette provides rootBackdropColors,
        ) {
            SharedTransitionLayout(modifier = Modifier.fillMaxSize()) {
                Box(modifier = Modifier.fillMaxSize()) {
                    GlassyAmbientBackdrop(
                        backdropColors = rootBackdropColors,
                        baseColor = colors.bgCanvas,
                        modifier = Modifier.testTag("root_ambient_backdrop"),
                    )

                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            Crossfade(
                                targetState = activeDestination,
                                animationSpec = motion.fast(),
                                label = "shell_destination",
                            ) { destination ->
                                when (destination) {
                                    AppDestination.HOME -> {
                                        HomeScreen(
                                            state = if (suppressSessionBar) {
                                                homeState.copy(activeSession = null)
                                            } else {
                                                homeState
                                            },
                                            onRefresh = viewModel::refreshNearbyHosts,
                                            onNearbyHostClick = viewModel::onNearbyHostClicked,
                                            onHostClick = viewModel::openHostSheet,
                                            onScanQrClick = {
                                                QrCodeScannerHelper.launchScan(context) { result ->
                                                    when (result) {
                                                        is QrScanResult.Success -> {
                                                            when (result.payload.mode) {
                                                                "party" -> viewModel.requestJoinParty(
                                                                    result.payload.hostIpv4,
                                                                    result.payload.code6,
                                                                )
                                                                "surround" -> viewModel.requestJoinSurround(
                                                                    result.payload.hostIpv4,
                                                                    result.payload.code6,
                                                                )
                                                            }
                                                            viewModel.clearScannerNotice()
                                                        }
                                                        is QrScanResult.InvalidCode -> {
                                                            viewModel.reportScannerNotice(
                                                                context.getString(R.string.qr_scan_invalid),
                                                            )
                                                        }
                                                        is QrScanResult.Unavailable -> {
                                                            scanQrAvailable = false
                                                            viewModel.reportScannerNotice(
                                                                context.getString(R.string.qr_scan_unavailable),
                                                            )
                                                        }
                                                        QrScanResult.Cancelled -> Unit
                                                    }
                                                }
                                            },
                                            onEnterCodeClick = { viewModel.openEnterCodeSheet() },
                                            onSettingsClick = viewModel::openSettings,
                                            onOpenActiveSession = viewModel::openActiveSession,
                                            onStopActiveSession = viewModel::stopActiveSessionFromBar,
                                            onSpatialClick = viewModel::requestOpenBinaural,
                                            discoveryError = discoveryError,
                                            scannerNotice = scannerNotice,
                                            onDismissScannerNotice = viewModel::clearScannerNotice,
                                            scanQrAvailable = scanQrAvailable,
                                            activeSessionBanner = if (suppressSessionBar) activeSession else null,
                                        )
                                    }
                                    AppDestination.PARTY -> partyContent { viewModel.onSystemBack() }
                                    AppDestination.SURROUND -> surroundContent { viewModel.onSystemBack() }
                                    AppDestination.BINAURAL -> binauralContent { viewModel.onSystemBack() }
                                    AppDestination.DIRECT_SEND -> directSendContent { viewModel.onSystemBack() }
                                    AppDestination.DIRECT_RECEIVE -> directReceiveContent { viewModel.onSystemBack() }
                                    AppDestination.DIRECT_DUPLEX -> directDuplexContent { viewModel.onSystemBack() }
                                    AppDestination.SETTINGS -> settingsContent(
                                        { viewModel.onSystemBack() },
                                        dockedSessionBar,
                                    )
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = mediaBar != null && !playerVisible,
                            enter = if (effectiveReducedMotion) {
                                EnterTransition.None
                            } else {
                                fadeIn(animationSpec = spring(stiffness = 380f))
                            },
                            exit = if (effectiveReducedMotion) {
                                ExitTransition.None
                            } else {
                                fadeOut(animationSpec = spring(stiffness = 420f))
                            },
                            label = "mini_player_visibility",
                        ) {
                            if (mediaBar != null) {
                                FloatingGlassMediaBar(
                                    media = mediaBar,
                                    onPlayPause = onMediaPlayPause,
                                    onNext = onMediaNext,
                                    onSeek = onMediaSeek,
                                    onOpenPlayer = {
                                        isPlayerExpanded = true
                                        onPlayerExpandedChange?.invoke(true)
                                    },
                                    onToggleMute = onMediaToggleMute,
                                    onResync = onMediaResync,
                                    onEndSession = onMediaEndSession,
                                    hapticEnabled = hapticEnabled,
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    animatedVisibilityScope = this@AnimatedVisibility,
                                    onSwipeNext = onSwipeNext,
                                    onSwipePrevious = onSwipePrevious,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .windowInsetsPadding(
                                            WindowInsets.safeDrawing.only(
                                                WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                                            ),
                                        )
                                        .padding(horizontal = spacing.pageMargin, vertical = spacing.xs),
                                )
                            }
                        }
                    }

                    if (showHostSheet) {
                        HostModeBottomSheet(
                            onDismiss = viewModel::dismissHostSheet,
                            onStartParty = viewModel::requestHostParty,
                            onStartSurround = viewModel::requestHostSurround,
                            onStartDirectSend = viewModel::requestHostDirectSend,
                            onStartDirectDuplex = viewModel::requestHostDirectDuplex,
                            hapticEnabled = hapticEnabled,
                        )
                    }

                    enterCodePrefill?.let { prefill ->
                        EnterCodeSheet(
                            initialMode = prefill.mode,
                            initialIp = prefill.hostIp,
                            onDismiss = viewModel::dismissEnterCodeSheet,
                            onJoinParty = viewModel::requestJoinParty,
                            onJoinSurround = viewModel::requestJoinSurround,
                            onJoinDirectReceive = viewModel::requestJoinDirectReceive,
                            onJoinDirectDuplex = viewModel::requestJoinDirectDuplex,
                            hapticEnabled = hapticEnabled,
                        )
                    }

                    if (homeState.showHandednessPrompt) {
                        HandednessPromptDialog(
                            onChooseRight = { viewModel.chooseHandedness(isLeftHanded = false) },
                            onChooseLeft = { viewModel.chooseHandedness(isLeftHanded = true) },
                            onSkip = viewModel::skipHandednessPrompt,
                        )
                    }

                    homeState.conflictDialog?.let { conflict ->
                        ModeConflictDialog(
                            model = conflict,
                            onConfirmStopAndStart = viewModel::confirmModeConflict,
                            onCancel = viewModel::dismissModeConflict,
                            hapticEnabled = hapticEnabled,
                        )
                    }

                    AnimatedVisibility(
                        visible = playerVisible,
                        enter = if (effectiveReducedMotion) {
                            EnterTransition.None
                        } else {
                            fadeIn(animationSpec = spring(stiffness = 340f))
                        },
                        exit = if (effectiveReducedMotion) {
                            ExitTransition.None
                        } else {
                            fadeOut(animationSpec = spring(stiffness = 380f))
                        },
                        label = "shared_player_visibility",
                    ) {
                        val activePlayer = mediaBar
                        if (activePlayer != null) {
                            SharedMusicPlayerScreen(
                                player = activePlayer,
                                onCollapse = {
                                    isPlayerExpanded = false
                                    onPlayerExpandedChange?.invoke(false)
                                },
                                onPlayPause = onMediaPlayPause,
                                onPrev = onMediaPrev,
                                onNext = onMediaNext,
                                onSeek = onMediaSeek,
                                onToggleMute = onMediaToggleMute,
                                onVolumeChange = onMediaSetVolume,
                                onResync = onMediaResync,
                                onLeaveSession = {
                                    isPlayerExpanded = false
                                    onPlayerExpandedChange?.invoke(false)
                                    onMediaEndSession?.invoke()
                                },
                                onEnableOnlineLyrics = onMediaEnableOnlineLyrics,
                                onSaveTrack = onMediaSaveTrack,
                                onOpenActiveMode = if (activeSession != null || onOpenActiveMode != null) {
                                    {
                                        isPlayerExpanded = false
                                        onPlayerExpandedChange?.invoke(false)
                                        if (onOpenActiveMode != null) {
                                            onOpenActiveMode()
                                        } else {
                                            viewModel.openActiveSession()
                                        }
                                    }
                                } else {
                                    null
                                },
                                onOpenQueue = onOpenQueue,
                                onOpenFullScreenLyrics = onOpenFullScreenLyrics,
                                onSwipeNext = onSwipeNext,
                                onSwipePrevious = onSwipePrevious,
                                hapticEnabled = hapticEnabled,
                                backdropColors = rootBackdropColors,
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this@AnimatedVisibility,
                            )
                        }
                    }
                }
            }
        }
    }

    if (reducedMotion != null) {
        SoundShareTheme(
            themeMode = themeMode,
            ergonomics = ergonomics,
            reducedMotion = reducedMotion,
            content = renderBody,
        )
    } else {
        SoundShareTheme(
            themeMode = themeMode,
            ergonomics = ergonomics,
            content = renderBody,
        )
    }
}
