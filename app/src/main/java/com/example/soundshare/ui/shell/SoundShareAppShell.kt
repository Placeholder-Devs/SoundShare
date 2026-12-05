package com.example.soundshare.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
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
import androidx.compose.runtime.getValue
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
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.AppDestination
import com.example.soundshare.ui.state.GlobalMediaBarModel
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Top-level Compose navigation shell hosting Home, Party, Surround, Direct (Send/Receive/Two-way),
 * and Settings destinations, plus global dialogs/sheets and system-Back session retention.
 */
@Composable
fun SoundShareAppShell(
    viewModel: ShellViewModel,
    mediaBar: GlobalMediaBarModel? = null,
    hapticEnabled: Boolean = true,
    onMediaPlayPause: () -> Unit = {},
    onMediaNext: () -> Unit = {},
    onMediaSeek: (Int) -> Unit = {},
    onMediaToggleMute: () -> Unit = {},
    onMediaResync: () -> Unit = {},
    onMediaEndSession: (() -> Unit)? = null,
    reducedMotion: Boolean? = null,
    partyContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
    surroundContent: @Composable (onBackToHome: () -> Unit) -> Unit = { _ -> },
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

    BackHandler(enabled = activeDestination != AppDestination.HOME) {
        viewModel.onSystemBack()
    }

    val renderBody: @Composable () -> Unit = {
        val motion = SoundShareThemeTokens.motion
        val colors = SoundShareThemeTokens.colors
        val spacing = SoundShareThemeTokens.spacing
        val activeSession = homeState.activeSession
        val suppressPartySessionBar = mediaBar != null && activeSession?.mode == ActiveMode.PARTY
        val dockedSessionBar: (@Composable () -> Unit)? = if (suppressPartySessionBar) {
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
                                        state = if (suppressPartySessionBar) {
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
                                        discoveryError = discoveryError,
                                        scannerNotice = scannerNotice,
                                        onDismissScannerNotice = viewModel::clearScannerNotice,
                                    )
                                }
                                AppDestination.PARTY -> partyContent { viewModel.onSystemBack() }
                                AppDestination.SURROUND -> surroundContent { viewModel.onSystemBack() }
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

                    if (mediaBar != null) {
                        FloatingGlassMediaBar(
                            media = mediaBar,
                            onPlayPause = onMediaPlayPause,
                            onNext = onMediaNext,
                            onSeek = onMediaSeek,
                            onOpenPlayer = { viewModel.openActiveSession() },
                            onToggleMute = onMediaToggleMute,
                            onResync = onMediaResync,
                            onEndSession = onMediaEndSession,
                            hapticEnabled = hapticEnabled,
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

                if (showHostSheet) {
                HostModeBottomSheet(
                    onDismiss = viewModel::dismissHostSheet,
                    onStartParty = viewModel::requestHostParty,
                    onStartSurround = viewModel::requestHostSurround,
                    onStartDirectSend = viewModel::requestHostDirectSend,
                    onStartDirectDuplex = viewModel::requestHostDirectDuplex,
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
                )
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
