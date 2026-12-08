package com.example.soundshare.ui.surround

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.surround.SurroundUi
import com.example.soundshare.ui.components.CollapsibleTelemetryStrip
import com.example.soundshare.ui.components.DiscoveryStateView
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PhoneChipRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SessionFooterBar
import com.example.soundshare.ui.components.SessionInviteCard
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SoundShareSessionFrame
import com.example.soundshare.ui.components.SurroundRoomMap
import com.example.soundshare.ui.components.TonalInsetPanel
import com.example.soundshare.ui.components.TonalSurfaceCard
import com.example.soundshare.ui.party.TrackMetadataFormatter
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.DiscoveredSurroundHost
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.PhoneChipModel
import com.example.soundshare.ui.state.SurroundCodecMode
import com.example.soundshare.ui.state.SurroundRole
import com.example.soundshare.ui.state.SurroundSlotUi
import com.example.soundshare.ui.state.SurroundUiState
import com.example.soundshare.ui.state.TelemetryMetric
import com.example.soundshare.ui.state.TelemetrySummary
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

data class SurroundScreenActions(
    val onBack: () -> Unit = {},
    val onSelectHostMode: (Boolean) -> Unit = {},
    val onHostNameChange: (String) -> Unit = {},
    val onSelectCodecMode: (SurroundCodecMode) -> Unit = {},
    val onSetBassManagement: (Boolean) -> Unit = {},
    val onSetIdleVirtual51: (Boolean) -> Unit = {},
    val onSetAtmos: (Boolean) -> Unit = {},
    val onToggleHostPause: () -> Unit = {},
    val onRestartHostTrack: () -> Unit = {},
    val onStartSession: () -> Unit = {},
    val onStopSession: () -> Unit = {},
    val onRotateCode: () -> Unit = {},
    val onChooseMusic: () -> Unit = {},
    val onToggleActiveVirtual51: () -> Unit = {},
    val onEnableVirtual51: () -> Unit = {},
    val onHostRestartClockFault: () -> Unit = {},
    val onDismissSourceError: () -> Unit = {},
    val onHostCalibrate: () -> Unit = {},
    val onHostSlotClick: (SurroundSlotUi) -> Unit = {},
    val onHostRosterClick: (PhoneChipModel) -> Unit = {},
    val onHostRosterRemove: (PhoneChipModel) -> Unit = {},
    val onHostIpInputChange: (String) -> Unit = {},
    val onCodeInputChange: (String) -> Unit = {},
    val onSelectDiscoveredHost: (DiscoveredSurroundHost) -> Unit = {},
    val onStartDiscovery: () -> Unit = {},
    val onConnectOrDisconnect: () -> Unit = {},
    val onOpenPositionSheet: () -> Unit = {},
    val onDismissSilentHint: () -> Unit = {},
    val onNudgeStep: (Int) -> Unit = {},
    val onResetNudge: () -> Unit = {},
    val onDeviceLatencyInputChange: (String) -> Unit = {},
    val onSaveDeviceLatency: () -> Unit = {},
    val onPeerCalibrate: () -> Unit = {},
    val onPeerDisconnect: () -> Unit = {},
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SurroundScreen(
    viewModel: SurroundViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> viewModel.onBind()
                Lifecycle.Event.ON_STOP -> viewModel.onUnbind()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            viewModel.onBind()
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onUnbind()
        }
    }

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val deviceLatencyInput by viewModel.deviceLatencyInput.collectAsStateWithLifecycle()
    val validationError by viewModel.validationError.collectAsStateWithLifecycle()
    val selectedSpeaker by viewModel.selectedSpeakerSheet.collectAsStateWithLifecycle()
    val showPositionSheet by viewModel.showPositionSheet.collectAsStateWithLifecycle()

    val pickAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            val (mime, name) = resolveDocumentMeta(context, uri)
            viewModel.onSourceFilePicked(uri, mime, name)
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            viewModel.requestPeerCalibration()
        } else {
            viewModel.onMicPermissionDenied()
        }
    }

    val actions = remember(viewModel, context) {
        SurroundScreenActions(
            onBack = onBack,
            onSelectHostMode = viewModel::selectHostMode,
            onHostNameChange = viewModel::updateHostName,
            onSelectCodecMode = viewModel::selectCodecMode,
            onSetBassManagement = viewModel::setBassManagement,
            onSetIdleVirtual51 = viewModel::setIdleVirtual51,
            onSetAtmos = viewModel::setAtmos,
            onToggleHostPause = viewModel::toggleHostPause,
            onRestartHostTrack = viewModel::restartHostTrack,
            onStartSession = viewModel::startSession,
            onStopSession = viewModel::stopSession,
            onRotateCode = viewModel::hostRotateCode,
            onChooseMusic = { pickAudioLauncher.launch(arrayOf("audio/*")) },
            onToggleActiveVirtual51 = { viewModel.toggleActiveVirtual51() },
            onEnableVirtual51 = { viewModel.toggleActiveVirtual51(true) },
            onHostRestartClockFault = viewModel::hostRestartFromClockFault,
            onDismissSourceError = viewModel::dismissSourceError,
            onHostCalibrate = viewModel::hostStartCalibrationFirstPeer,
            onHostSlotClick = { slot ->
                if (slot.isActive) viewModel.openSpeakerSheetForRole(slot.role)
            },
            onHostRosterClick = viewModel::openSpeakerSheetForChip,
            onHostRosterRemove = { chip -> viewModel.hostKickSpeaker(chip.id) },
            onHostIpInputChange = viewModel::updateHostIpInput,
            onCodeInputChange = viewModel::updateCodeInput,
            onSelectDiscoveredHost = viewModel::selectDiscoveredHost,
            onStartDiscovery = { viewModel.startDiscovery() },
            onConnectOrDisconnect = viewModel::connectOrDisconnect,
            onOpenPositionSheet = viewModel::openPositionSheet,
            onDismissSilentHint = viewModel::dismissSilentRoleHint,
            onNudgeStep = viewModel::nudge,
            onResetNudge = viewModel::resetNudge,
            onDeviceLatencyInputChange = viewModel::updateDeviceLatencyInput,
            onSaveDeviceLatency = viewModel::saveDeviceLatency,
            onPeerCalibrate = {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED
                ) {
                    viewModel.requestPeerCalibration()
                } else {
                    micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            },
            onPeerDisconnect = { viewModel.connectOrDisconnect() },
        )
    }

    SurroundScreenContent(
        uiState = uiState,
        deviceLatencyInput = deviceLatencyInput,
        validationError = validationError,
        actions = actions,
        hapticEnabled = hapticEnabled,
        modifier = modifier,
    )

    val speaker = selectedSpeaker
    if (speaker != null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::dismissSpeakerSheet,
            sheetState = sheetState,
            shape = SoundShareCorners.sheet,
            containerColor = SoundShareThemeTokens.colors.bgSurface,
            contentColor = SoundShareThemeTokens.colors.inkPrimary,
        ) {
            HostSpeakerSheetContent(
                speaker = speaker,
                onCalibrateWithSpeaker = { viewModel.hostCalibrateWithSpeaker(speaker.peerId) },
                onKickSpeaker = { viewModel.hostKickSpeaker(speaker.peerId) },
                onDismiss = viewModel::dismissSpeakerSheet,
                hapticEnabled = hapticEnabled,
            )
        }
    }

    val peerState = uiState as? SurroundUiState.PeerActive
    if (showPositionSheet && peerState != null && peerState.isAuthenticated) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = viewModel::dismissPositionSheet,
            sheetState = sheetState,
            shape = SoundShareCorners.sheet,
            containerColor = SoundShareThemeTokens.colors.bgSurface,
            contentColor = SoundShareThemeTokens.colors.inkPrimary,
        ) {
            ChoosePositionSheetContent(
                currentRole = peerState.currentRole,
                slots = peerState.slots,
                enabled = !peerState.isCalibrating,
                onSelectRole = viewModel::selectPeerRole,
                onDismiss = viewModel::dismissPositionSheet,
                hapticEnabled = hapticEnabled,
            )
        }
    }
}

@Composable
fun SurroundScreenContent(
    uiState: SurroundUiState,
    actions: SurroundScreenActions,
    modifier: Modifier = Modifier,
    deviceLatencyInput: String = "",
    validationError: SurroundValidationError? = null,
    hapticEnabled: Boolean = true,
    telemetryInitiallyExpanded: Boolean = false,
) {
    when (uiState) {
        is SurroundUiState.Unavailable -> {
            SurroundUnavailableContent(
                state = uiState,
                onBack = actions.onBack,
                modifier = modifier,
            )
        }
        is SurroundUiState.Idle -> {
            SurroundIdleContent(
                state = uiState,
                actions = actions,
                hapticEnabled = hapticEnabled,
                modifier = modifier,
            )
        }
        is SurroundUiState.HostActive -> {
            SurroundHostActiveContent(
                state = uiState,
                actions = actions,
                hapticEnabled = hapticEnabled,
                telemetryInitiallyExpanded = telemetryInitiallyExpanded,
                modifier = modifier,
            )
        }
        is SurroundUiState.PeerActive -> {
            SurroundPeerActiveContent(
                state = uiState,
                deviceLatencyInput = deviceLatencyInput,
                validationError = validationError,
                actions = actions,
                hapticEnabled = hapticEnabled,
                telemetryInitiallyExpanded = telemetryInitiallyExpanded,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun SurroundUnavailableContent(
    state: SurroundUiState.Unavailable,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    SoundShareSessionFrame(
        title = stringResource(R.string.surround_title),
        onBack = onBack,
        modifier = modifier,
        readingContent = {
            InlineBanner(
                banner = InlineBannerModel(
                    message = state.message,
                    tone = BannerTone.ERROR,
                ),
            )
            TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = colors.ledError,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = SurroundProtocol.NOT_AVAILABLE_MESSAGE,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
        },
        thumbContent = {
            SecondaryActionButton(
                label = stringResource(R.string.cd_back),
                onClick = onBack,
                modifier = Modifier.fillMaxWidth(),
            )
        },
    )
}

@Composable
private fun SurroundIdleContent(
    state: SurroundUiState.Idle,
    actions: SurroundScreenActions,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val selectable = SurroundUi.modeSelectable(state.phase)
    val isStartingOrStopping = state.phase == SurroundUi.PHASE_STARTING ||
        state.phase == SurroundUi.PHASE_STOPPING
    val startLabel = when (state.phase) {
        SurroundUi.PHASE_STARTING -> stringResource(R.string.surround_starting)
        SurroundUi.PHASE_STOPPING -> stringResource(R.string.surround_stopping)
        else -> stringResource(R.string.surround_start)
    }

    SoundShareSessionFrame(
        title = stringResource(R.string.surround_title),
        onBack = actions.onBack,
        modifier = modifier,
        readingContent = {
            TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
                Text(
                    text = stringResource(R.string.surround_choose_role),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                )
                Spacer(modifier = Modifier.height(10.dp))
                SegmentedOptionRow(
                    options = listOf(
                        stringResource(R.string.surround_mode_peer),
                        stringResource(R.string.surround_mode_host),
                    ),
                    selectedIndex = if (state.isHostSelected) 1 else 0,
                    onSelect = { idx -> actions.onSelectHostMode(idx == 1) },
                    enabled = selectable,
                    hapticEnabled = hapticEnabled,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.surround_mode_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }

            if (state.isHostSelected) {
                TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
                    Text(
                        text = stringResource(R.string.surround_host_options),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.surround_name_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    TonalInsetPanel(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 24.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (state.hostName.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.surround_host_name_hint),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.inkMuted,
                                )
                            }
                            BasicTextField(
                                value = state.hostName,
                                onValueChange = actions.onHostNameChange,
                                enabled = selectable,
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.inkPeak),
                                cursorBrush = SolidColor(colors.inkPeak),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.surround_format_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SurroundCodecMode.entries.chunked(2).forEach { rowCodecs ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                rowCodecs.forEach { codec ->
                                    val selected = state.codecMode == codec
                                    Surface(
                                        shape = SoundShareCorners.chip,
                                        color = if (selected) colors.inkPrimary else colors.toneRaised,
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(SoundShareCorners.chip)
                                            .clickable(enabled = selectable, role = Role.RadioButton) {
                                                if (hapticEnabled) {
                                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                }
                                                actions.onSelectCodecMode(codec)
                                            },
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                        ) {
                                            Text(
                                                text = codec.label,
                                                style = MaterialTheme.typography.labelMedium.copy(
                                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                                ),
                                                color = if (selected) colors.onPrimaryFill else colors.inkPrimary,
                                                textAlign = TextAlign.Center,
                                            )
                                        }
                                    }
                                }
                                if (rowCodecs.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HairlineDivider()
                    Spacer(modifier = Modifier.height(12.dp))
                    SurroundModeSelector(
                        atmos = state.atmos,
                        enabled = selectable,
                        onSetAtmos = actions.onSetAtmos,
                        hapticEnabled = hapticEnabled,
                    )

                    Spacer(modifier = Modifier.height(16.dp))
                    HairlineDivider()
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingSwitchRow(
                        title = stringResource(R.string.surround_virtual51),
                        subtitle = stringResource(R.string.surround_virtual51_desc),
                        checked = state.virtual51,
                        enabled = selectable,
                        onCheckedChange = actions.onSetIdleVirtual51,
                        hapticEnabled = hapticEnabled,
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    HairlineDivider()
                    Spacer(modifier = Modifier.height(12.dp))
                    SettingSwitchRow(
                        title = stringResource(R.string.surround_bass_mgmt),
                        subtitle = stringResource(R.string.compose_surround_bass_mgmt_desc),
                        checked = state.bassManagement,
                        enabled = selectable,
                        onCheckedChange = actions.onSetBassManagement,
                        hapticEnabled = hapticEnabled,
                    )
                }
            }

            if (state.errorBanner != null) {
                InlineBanner(banner = state.errorBanner)
            }
        },
        thumbContent = {
            PrimaryActionButton(
                label = startLabel,
                onClick = actions.onStartSession,
                enabled = SurroundUi.startStopEnabled(state.phase),
                busy = isStartingOrStopping,
                hapticEnabled = hapticEnabled,
            )
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SurroundHostActiveContent(
    state: SurroundUiState.HostActive,
    actions: SurroundScreenActions,
    hapticEnabled: Boolean,
    telemetryInitiallyExpanded: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val activeSlotCount = state.slots.count { it.isActive }
    val canCalibrate = state.trackName.isNotBlank() &&
        state.isStreaming &&
        state.roster.isNotEmpty() &&
        state.calibrateEnabled

    SoundShareSessionFrame(
        title = stringResource(R.string.surround_title),
        onBack = actions.onBack,
        trailingStatus = stringResource(R.string.compose_surround_active_count, activeSlotCount),
        modifier = modifier,
        readingContent = {
            if (state.trackName.isNotBlank()) {
                val cleanedTrack = remember(state.trackName) {
                    TrackMetadataFormatter.format(rawTitle = state.trackName)
                }
                val displayTrackTitle = if (cleanedTrack.artist.isNotBlank()) {
                    "${cleanedTrack.artist} · ${cleanedTrack.title}"
                } else {
                    cleanedTrack.title
                }
                TonalSurfaceCard(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = displayTrackTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (state.clockFaultRetryAvailable) colors.ledError else colors.inkPeak,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.align(Alignment.CenterVertically),
                        )
                        if (state.formatBadge.isNotBlank() || state.elapsedText.isNotBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.align(Alignment.CenterVertically),
                            ) {
                                if (state.formatBadge.isNotBlank()) {
                                    Surface(
                                        shape = SoundShareCorners.pill,
                                        color = colors.toneHighlight,
                                    ) {
                                        Text(
                                            text = state.formatBadge,
                                            style = SoundShareThemeTokens.tabular.statSm,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                }
                                if (state.elapsedText.isNotBlank()) {
                                    Text(
                                        text = state.elapsedText,
                                        style = SoundShareThemeTokens.tabular.statSm,
                                        color = colors.inkSecondary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                    if (state.hasFile) {
                        HostTrackControls(
                            isPaused = state.isPaused,
                            positionMs = state.positionMs,
                            durationMs = state.durationMs,
                            enabled = state.phase != SurroundUi.PHASE_STOPPING,
                            onTogglePause = actions.onToggleHostPause,
                            onRestart = actions.onRestartHostTrack,
                            hapticEnabled = hapticEnabled,
                        )
                    }
                }
            }

            // Collapsible Invite card (auto-collapses once speakers connect)
            SessionInviteCard(
                hostIp = state.hostIp,
                connectedCount = state.roster.size,
                modeSlug = "surround",
                hostName = stringResource(R.string.surround_title),
                pairingCode = state.pairingCode,
                statusSubtitle = if (state.hostIp.isBlank()) {
                    stringResource(R.string.surround_no_network_ip)
                } else {
                    null
                },
                onRotateCode = actions.onRotateCode,
                hapticEnabled = hapticEnabled,
                testTagPrefix = "surround_invite",
            )

            // Active host banners (max 2 visible to respect banner density)
            state.banners.take(2).forEach { rawBanner ->
                val resolvedAction = when (rawBanner.actionLabel) {
                    SurroundViewModel.HOST_RETRY_ACTION_TOKEN -> stringResource(R.string.surround_host_retry)
                    SurroundViewModel.HOST_VIRTUAL51_TURN_ON_TOKEN -> stringResource(R.string.surround_turn_on)
                    else -> rawBanner.actionLabel
                }
                val actionCallback: (() -> Unit)? = when (rawBanner.actionLabel) {
                    SurroundViewModel.HOST_RETRY_ACTION_TOKEN -> actions.onHostRestartClockFault
                    SurroundViewModel.HOST_VIRTUAL51_TURN_ON_TOKEN -> actions.onEnableVirtual51
                    else -> null
                }
                InlineBanner(
                    banner = rawBanner.copy(actionLabel = resolvedAction),
                    onAction = actionCallback,
                    onDismiss = if (rawBanner.dismissible) actions.onDismissSourceError else null,
                )
            }

            // 5.1 Surround Room Map (FL always front-left, never mirrored) with inline Calibrate trigger
            val showCalFooter = state.isCalibrating ||
                state.calibrationStatus.isNotBlank() ||
                state.calibrationResults.isNotEmpty()
            SurroundRoomMap(
                slots = state.slots,
                onSlotClick = actions.onHostSlotClick,
                interactive = true,
                headerAction = {
                    HostRoomCalibrateHeaderPill(
                        enabled = canCalibrate,
                        busy = state.isCalibrating,
                        onClick = actions.onHostCalibrate,
                        hapticEnabled = hapticEnabled,
                    )
                },
                footerContent = if (showCalFooter) {
                    {
                        HairlineDivider()
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = state.calibrationStatus.ifBlank {
                                stringResource(R.string.surround_cal_section_title)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            color = if (state.isCalibrating) colors.ledWarning else colors.inkPeak,
                        )
                        if (state.calibrationResults.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                state.calibrationResults.forEach { line ->
                                    Surface(
                                        shape = SoundShareCorners.inset,
                                        color = colors.toneHighlight,
                                    ) {
                                        Text(
                                            text = line,
                                            style = SoundShareThemeTokens.tabular.statSm,
                                            color = colors.inkPeak,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    null
                },
            )

            // Roster chips
            TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.surround_roster),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = colors.toneHighlight,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Speaker,
                                contentDescription = null,
                                tint = if (state.roster.isNotEmpty()) colors.inkPrimary else colors.inkMuted,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = state.roster.size.toString(),
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = if (state.roster.isNotEmpty()) colors.inkPeak else colors.inkMuted,
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
                if (state.roster.isEmpty()) {
                    Text(
                        text = stringResource(R.string.surround_no_speakers),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                } else {
                    PhoneChipRow(
                        phones = state.roster,
                        onPhoneClick = actions.onHostRosterClick,
                        onRemovePhone = actions.onHostRosterRemove,
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.surround_host_map_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                }
            }

            // 5.1 / Dolby Atmos mode (reopens the current Dolby track)
            TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
                SurroundModeSelector(
                    atmos = state.atmos,
                    enabled = state.phase != SurroundUi.PHASE_STOPPING,
                    onSetAtmos = actions.onSetAtmos,
                    hapticEnabled = hapticEnabled,
                    switchNote = stringResource(R.string.surround_mode_switch_note),
                )
            }

            // Virtual 5.1 toggle card (restarts stream)
            Virtual51ThumbPill(
                enabled = state.virtual51,
                interactive = state.phase != SurroundUi.PHASE_STOPPING,
                onClick = actions.onToggleActiveVirtual51,
                hapticEnabled = hapticEnabled,
            )

            if (state.telemetry != null) {
                CollapsibleTelemetryStrip(
                    telemetry = state.telemetry,
                    initiallyExpanded = telemetryInitiallyExpanded,
                )
            }

            ResamplingDetailsDisclosure(hapticEnabled = hapticEnabled)
        },
        thumbContent = {
            SessionFooterBar(
                destructiveLabel = stringResource(R.string.surround_stop),
                onDestructiveConfirmed = actions.onStopSession,
                connectedCount = state.roster.size,
                destructiveEnabled = SurroundUi.startStopEnabled(state.phase),
                destructiveBusy = state.phase == SurroundUi.PHASE_STOPPING,
                primaryLabel = stringResource(
                    if (state.trackName.isNotBlank()) {
                        R.string.surround_change_track
                    } else {
                        R.string.surround_pick_file
                    },
                ),
                primaryIcon = Icons.Rounded.LibraryMusic,
                onPrimaryClick = actions.onChooseMusic,
                primaryEnabled = state.phase != SurroundUi.PHASE_STOPPING,
                hapticEnabled = hapticEnabled,
            )
        },
    )
}

@Composable
private fun SurroundPeerActiveContent(
    state: SurroundUiState.PeerActive,
    deviceLatencyInput: String,
    validationError: SurroundValidationError?,
    actions: SurroundScreenActions,
    hapticEnabled: Boolean,
    telemetryInitiallyExpanded: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    var overflowOpen by remember { mutableStateOf(false) }

    val trailingCode = if (state.isAuthenticated && state.currentRole != SurroundRole.STANDBY) {
        state.currentRole.code
    } else {
        null
    }

    Box(modifier = modifier) {
        SoundShareSessionFrame(
            title = stringResource(R.string.surround_title),
            onBack = actions.onBack,
            trailingStatus = trailingCode,
            onOverflowClick = if (state.isAuthenticated) {
                { overflowOpen = true }
            } else {
                null
            },
            readingContent = {
                if (!state.isAuthenticated) {
                    PeerUnauthenticatedReadingZone(
                        state = state,
                        validationError = validationError,
                        actions = actions,
                        hapticEnabled = hapticEnabled,
                    )
                } else {
                    PeerAuthenticatedReadingZone(
                        state = state,
                        deviceLatencyInput = deviceLatencyInput,
                        validationError = validationError,
                        actions = actions,
                        hapticEnabled = hapticEnabled,
                    )
                }
            },
            thumbContent = {
                if (!state.isAuthenticated) {
                    val isSessionConnecting = state.engineState == SurroundProtocol.STATE_CONNECTING ||
                        state.engineState == SurroundProtocol.STATE_AUTHENTICATING
                    SecondaryActionButton(
                        label = stringResource(R.string.surround_scan),
                        icon = Icons.Rounded.Search,
                        onClick = actions.onStartDiscovery,
                        enabled = !state.isScanning && !isSessionConnecting,
                        hapticEnabled = hapticEnabled,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    SessionFooterBar(
                        destructiveLabel = stringResource(R.string.surround_stop),
                        onDestructiveConfirmed = actions.onStopSession,
                        connectedCount = 0,
                        destructiveEnabled = SurroundUi.startStopEnabled(state.phase),
                        destructiveBusy = state.phase == SurroundUi.PHASE_STOPPING,
                        primaryLabel = stringResource(
                            if (isSessionConnecting) R.string.surround_disconnect else R.string.surround_connect,
                        ),
                        onPrimaryClick = actions.onConnectOrDisconnect,
                        primaryEnabled = state.phase != SurroundUi.PHASE_STOPPING,
                        hapticEnabled = hapticEnabled,
                    )
                } else {
                    if (state.telemetry != null) {
                        CollapsibleTelemetryStrip(
                            telemetry = state.telemetry,
                            initiallyExpanded = telemetryInitiallyExpanded,
                        )
                    }
                    SessionFooterBar(
                        destructiveLabel = stringResource(R.string.compose_surround_leave),
                        onDestructiveConfirmed = actions.onStopSession,
                        connectedCount = 1,
                        destructiveEnabled = SurroundUi.startStopEnabled(state.phase),
                        destructiveBusy = state.phase == SurroundUi.PHASE_STOPPING,
                        primaryLabel = stringResource(R.string.compose_surround_calibrate_cta),
                        primaryIcon = Icons.Rounded.Mic,
                        onPrimaryClick = actions.onPeerCalibrate,
                        primaryEnabled = !state.isCalibrating,
                        primaryBusy = state.isCalibrating,
                        hapticEnabled = hapticEnabled,
                    )
                }
            },
        )

        DropdownMenu(
            expanded = overflowOpen,
            onDismissRequest = { overflowOpen = false },
            modifier = Modifier.background(colors.bgElevated),
        ) {
            DropdownMenuItem(
                text = {
                    Text(
                        text = stringResource(R.string.surround_disconnect),
                        color = colors.inkPrimary,
                    )
                },
                onClick = {
                    overflowOpen = false
                    actions.onPeerDisconnect()
                },
            )
        }
    }
}

@Composable
private fun PeerUnauthenticatedReadingZone(
    state: SurroundUiState.PeerActive,
    validationError: SurroundValidationError?,
    actions: SurroundScreenActions,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val statusLed = when (state.engineState) {
        SurroundProtocol.STATE_CONNECTING,
        SurroundProtocol.STATE_AUTHENTICATING,
        SurroundProtocol.STATE_DISCOVERING,
        -> LedStatus.CONNECTING
        SurroundProtocol.STATE_ERROR,
        SurroundProtocol.STATE_DISCONNECTED,
        -> LedStatus.ERROR
        else -> LedStatus.IDLE
    }

    TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = SurroundUi.readout(SurroundUi.statusTitle(state.engineState)),
            style = MaterialTheme.typography.titleLarge,
            color = if (statusLed == LedStatus.ERROR) colors.ledError else colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.surround_find_pair_title),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )
    }

    if (state.errorBanner != null) {
        InlineBanner(banner = state.errorBanner)
    }

    if (validationError == SurroundValidationError.INVALID_IPV4) {
        InlineBanner(
            banner = InlineBannerModel(
                message = stringResource(R.string.compose_surround_err_invalid_ipv4),
                tone = BannerTone.ERROR,
            ),
        )
    } else if (validationError == SurroundValidationError.INVALID_CODE) {
        InlineBanner(
            banner = InlineBannerModel(
                message = stringResource(R.string.compose_surround_err_invalid_code),
                tone = BannerTone.ERROR,
            ),
        )
    }

    if (state.discoveredHosts.isNotEmpty()) {
        TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
            Text(
                text = stringResource(R.string.compose_surround_discovered_hosts),
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPeak,
            )
            Spacer(modifier = Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                state.discoveredHosts.forEach { host ->
                    val compatible = host.incompatibility == null && host.pairing
                    val selected = state.hostIpInput.trim() == host.replyIp
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(SoundShareCorners.inset)
                            .background(if (selected) colors.toneHighlight else colors.toneRaised)
                            .clickable(enabled = compatible, role = Role.Button) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                actions.onSelectDiscoveredHost(host)
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = host.name,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (compatible) colors.inkPeak else colors.inkMuted,
                            )
                            Text(
                                text = buildString {
                                    append(host.replyIp)
                                    if (host.incompatibility != null) {
                                        append(" · ")
                                        append(host.incompatibility)
                                    } else if (!host.pairing) {
                                        append(" · ")
                                        append(stringResource(R.string.compose_surround_host_not_accepting))
                                    }
                                },
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = if (compatible) colors.inkSecondary else colors.inkMuted,
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.ledSuccess,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }
    } else if (state.isScanning || state.scanTimedOut) {
        DiscoveryStateView(
            isScanning = state.isScanning,
            errorText = if (state.scanTimedOut) stringResource(R.string.discovery_empty_title) else null,
            onRetry = actions.onStartDiscovery,
        )
    }

    // Manual IPv4 + 6-digit pairing code
    TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.compose_surround_host_ip_label),
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(6.dp))
        TonalInsetPanel(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 24.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (state.hostIpInput.isEmpty()) {
                    Text(
                        text = stringResource(R.string.surround_host_ip_hint),
                        style = SoundShareThemeTokens.tabular.statMd,
                        color = colors.inkMuted,
                    )
                }
                BasicTextField(
                    value = state.hostIpInput,
                    onValueChange = actions.onHostIpInputChange,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    textStyle = SoundShareThemeTokens.tabular.statMd.copy(color = colors.inkPeak),
                    cursorBrush = SolidColor(colors.inkPeak),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.surround_code_hint),
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        SixDigitCodeInput(
            value = state.codeInput,
            onValueChange = actions.onCodeInputChange,
            isError = validationError == SurroundValidationError.INVALID_CODE,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PeerAuthenticatedReadingZone(
    state: SurroundUiState.PeerActive,
    deviceLatencyInput: String,
    validationError: SurroundValidationError?,
    actions: SurroundScreenActions,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val statusLed = when {
        state.errorBanner != null -> LedStatus.ERROR
        state.isCalibrating -> LedStatus.WARNING
        state.isStreaming -> LedStatus.LIVE
        else -> LedStatus.LIVE
    }

    // Status + Role header
    TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = SurroundUi.readout(SurroundUi.statusTitle(state.engineState)),
                style = MaterialTheme.typography.titleLarge,
                color = if (statusLed == LedStatus.ERROR) colors.ledError else colors.inkPeak,
            )
            Text(
                text = if (state.hostIpInput.isNotBlank()) {
                    stringResource(R.string.surround_connected_host_ip, state.hostIpInput)
                } else {
                    stringResource(R.string.surround_connected_host_summary)
                },
                style = SoundShareThemeTokens.tabular.statSm,
                color = colors.inkSecondary,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(14.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Column {
                Text(
                    text = stringResource(R.string.surround_role_caption),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.currentRole != SurroundRole.STANDBY) {
                        Surface(
                            shape = SoundShareCorners.inset,
                            color = colors.inkPrimary,
                        ) {
                            Text(
                                text = state.currentRole.code,
                                style = SoundShareThemeTokens.tabular.statSm.copy(
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = colors.onPrimaryFill,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    Text(
                        text = if (state.currentRole != SurroundRole.STANDBY) {
                            SurroundUi.roleLabel(state.currentRole.index)
                        } else {
                            SurroundUi.speakerSheetRoleLabel(state.currentRole.index)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPeak,
                    )
                }
            }
            SecondaryActionButton(
                label = stringResource(R.string.compose_surround_choose_position),
                onClick = actions.onOpenPositionSheet,
                enabled = !state.isCalibrating,
                hapticEnabled = hapticEnabled,
            )
        }
    }

    // Required Peer Banners (max 2 visible under status block; calibration/error shown cleanly)
    if (state.errorBanner != null) {
        InlineBanner(banner = state.errorBanner)
    }
    if (state.diagnosisBanner != null) {
        val banner = if (state.telemetry != null && state.diagnosisBanner.tone != BannerTone.ERROR) {
            state.diagnosisBanner.copy(detail = null)
        } else {
            state.diagnosisBanner
        }
        InlineBanner(banner = banner)
    }
    if (state.silentHintBanner != null) {
        InlineBanner(
            banner = state.silentHintBanner,
            onDismiss = actions.onDismissSilentHint,
        )
    }
    if (state.calibrationBanner != null) {
        val msg = if (state.calibrationBanner.message == SurroundViewModel.MIC_DENIED_TOKEN) {
            stringResource(R.string.surround_mic_denied)
        } else {
            state.calibrationBanner.message
        }
        InlineBanner(banner = state.calibrationBanner.copy(message = msg))
    }

    // Room Map (interactive tap opens Choose Position sheet; FL always front-left)
    SurroundRoomMap(
        slots = state.slots,
        onSlotClick = { actions.onOpenPositionSheet() },
        interactive = !state.isCalibrating,
    )

    // Fine-tune -1 ms / +1 ms stepper + Reset + Device delay (0-200 ms)
    TonalSurfaceCard(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.surround_nudge_title),
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.surround_nudge_label),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SecondaryActionButton(
                label = stringResource(R.string.surround_nudge_minus),
                icon = Icons.Rounded.Remove,
                onClick = { actions.onNudgeStep(-1) },
                hapticEnabled = hapticEnabled,
                modifier = Modifier.weight(1f),
            )

            TonalInsetPanel(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = SurroundProtocol.formatOffsetMs(state.nudgeUs),
                        style = SoundShareThemeTokens.tabular.statMd,
                        color = colors.inkPeak,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            SecondaryActionButton(
                label = stringResource(R.string.surround_nudge_plus),
                icon = Icons.Rounded.Add,
                onClick = { actions.onNudgeStep(+1) },
                hapticEnabled = hapticEnabled,
                modifier = Modifier.weight(1f),
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.surround_nudge_limit_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    actions.onResetNudge()
                },
                enabled = state.nudgeUs != 0,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.RestartAlt,
                    contentDescription = null,
                    tint = if (state.nudgeUs != 0) colors.inkPrimary else colors.inkMuted,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(R.string.compose_surround_reset_nudge),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (state.nudgeUs != 0) colors.inkPrimary else colors.inkMuted,
                )
            }
        }

        if (!state.nudgeError.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            InlineBanner(
                banner = InlineBannerModel(
                    message = state.nudgeError,
                    tone = BannerTone.ERROR,
                ),
            )
        }

        Spacer(modifier = Modifier.height(16.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = stringResource(R.string.surround_latency_label),
            style = MaterialTheme.typography.labelMedium,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(SoundShareCorners.inset)
                    .background(colors.toneRaised)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    if (deviceLatencyInput.isEmpty()) {
                        Text(
                            text = stringResource(R.string.surround_latency_hint),
                            style = SoundShareThemeTokens.tabular.statMd,
                            color = colors.inkMuted,
                        )
                    }
                    BasicTextField(
                        value = deviceLatencyInput,
                        onValueChange = actions.onDeviceLatencyInputChange,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        textStyle = SoundShareThemeTokens.tabular.statMd.copy(color = colors.inkPeak),
                        cursorBrush = SolidColor(colors.inkPeak),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.compose_surround_delay_unit_ms),
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = colors.inkMuted,
                )
            }
            SecondaryActionButton(
                label = stringResource(R.string.surround_save),
                onClick = actions.onSaveDeviceLatency,
                hapticEnabled = hapticEnabled,
            )
        }

        if (validationError == SurroundValidationError.INVALID_LATENCY) {
            Spacer(modifier = Modifier.height(8.dp))
            InlineBanner(
                banner = InlineBannerModel(
                    message = stringResource(R.string.compose_surround_err_invalid_latency),
                    tone = BannerTone.ERROR,
                ),
            )
        }
    }

    ResamplingDetailsDisclosure(hapticEnabled = hapticEnabled)
}

@Composable
private fun HostRoomCalibrateHeaderPill(
    enabled: Boolean,
    busy: Boolean,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val context = LocalContext.current
    val view = LocalView.current

    val containerColor = when {
        busy || enabled -> colors.toneHighlight
        else -> colors.toneRaised
    }
    val contentColor = when {
        busy -> colors.ledWarning
        enabled -> colors.inkPeak
        else -> colors.inkMuted
    }
    val border = when {
        busy -> BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.ledWarning.copy(alpha = 0.45f))
        enabled -> BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.inkPrimary.copy(alpha = 0.25f))
        else -> null
    }

    Surface(
        shape = SoundShareCorners.pill,
        color = containerColor,
        border = border,
        modifier = Modifier
            .padding(start = 8.dp)
            .heightIn(min = 36.dp)
            .clip(SoundShareCorners.pill)
            .clickable(enabled = !busy, role = Role.Button) {
                if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                if (enabled) {
                    onClick()
                } else {
                    Toast.makeText(
                        context,
                        context.getString(R.string.compose_surround_calibrate_unavailable_toast),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
            .semantics {
                if (!enabled) disabled()
            }
            .testTag("surround_room_calibrate"),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    strokeWidth = 1.75.dp,
                    color = colors.ledWarning,
                )
            } else {
                Icon(
                    imageVector = Icons.Rounded.Mic,
                    contentDescription = null,
                    tint = if (enabled) colors.inkPrimary else colors.inkMuted,
                    modifier = Modifier.size(15.dp),
                )
            }
            Text(
                text = stringResource(R.string.compose_surround_calibrate_cta),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = contentColor,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun ResamplingDetailsDisclosure(
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val view = LocalView.current
    val audioNoteCd = stringResource(R.string.compose_surround_cd_audio_note)
    var expanded by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(SoundShareCorners.pill)
                .clickable(role = Role.Button) {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    expanded = !expanded
                }
                .padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Info,
                contentDescription = audioNoteCd,
                tint = colors.inkMuted,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(
                    if (expanded) R.string.compose_surround_hide_details else R.string.compose_surround_details,
                ),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkMuted,
                modifier = Modifier.size(16.dp),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) EnterTransition.None else fadeIn() + expandVertically(),
            exit = if (reducedMotion) ExitTransition.None else fadeOut() + shrinkVertically(),
        ) {
            TonalInsetPanel(
                contentPadding = PaddingValues(16.dp),
                modifier = Modifier.padding(top = 4.dp),
            ) {
                Text(
                    text = stringResource(R.string.surround_bitperfect_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }
    }
}

/** Host file controls: progress (when the length is known), Restart and Play/Pause. */
@Composable
private fun HostTrackControls(
    isPaused: Boolean,
    positionMs: Long,
    durationMs: Long,
    enabled: Boolean,
    onTogglePause: () -> Unit,
    onRestart: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    if (durationMs > 0) {
        Spacer(modifier = Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(4.dp)
                .clip(SoundShareCorners.pill),
            color = colors.inkPrimary,
            trackColor = colors.toneHighlight,
        )
    }
    Spacer(modifier = Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onRestart()
            },
            enabled = enabled,
            modifier = Modifier
                .size(48.dp)
                .testTag("surround_host_restart"),
        ) {
            Icon(
                imageVector = Icons.Rounded.SkipPrevious,
                contentDescription = stringResource(R.string.surround_restart_track),
                tint = colors.inkPrimary,
            )
        }
        FilledIconButton(
            onClick = {
                if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onTogglePause()
            },
            enabled = enabled,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = colors.inkPrimary,
                contentColor = colors.onPrimaryFill,
            ),
            modifier = Modifier
                .size(56.dp)
                .testTag("surround_host_play_pause"),
        ) {
            Icon(
                imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = stringResource(
                    if (isPaused) R.string.surround_resume else R.string.surround_pause,
                ),
            )
        }
    }
    if (isPaused) {
        Text(
            text = stringResource(R.string.surround_paused_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun Virtual51ThumbPill(
    enabled: Boolean,
    interactive: Boolean,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val toggleCd = stringResource(R.string.compose_surround_cd_virtual51_toggle)

    Surface(
        shape = SoundShareCorners.surface,
        color = colors.toneBase,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(SoundShareCorners.surface)
            .toggleable(
                value = enabled,
                enabled = interactive,
                role = Role.Switch,
                onValueChange = {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                },
            ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.compose_surround_virtual51_short),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPeak,
                )
                Text(
                    text = stringResource(R.string.compose_surround_virtual51_restart_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Switch(
                checked = enabled,
                onCheckedChange = null,
                enabled = interactive,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onPrimaryFill,
                    checkedTrackColor = colors.inkPrimary,
                    uncheckedThumbColor = colors.inkSecondary,
                    uncheckedTrackColor = colors.toneHighlight,
                    uncheckedBorderColor = colors.border,
                    disabledCheckedThumbColor = colors.onPrimaryFill.copy(alpha = 0.6f),
                    disabledCheckedTrackColor = colors.inkMuted,
                    disabledUncheckedThumbColor = colors.inkMuted,
                    disabledUncheckedTrackColor = colors.toneRaised,
                    disabledUncheckedBorderColor = colors.border.copy(alpha = 0.5f),
                ),
                modifier = Modifier.semantics { contentDescription = toggleCd },
            )
        }
    }
}

/** The 5.1 (default) / Dolby Atmos switch, with a line describing the selected mode. */
@Composable
private fun SurroundModeSelector(
    atmos: Boolean,
    enabled: Boolean,
    onSetAtmos: (Boolean) -> Unit,
    hapticEnabled: Boolean,
    switchNote: String? = null,
) {
    val colors = SoundShareThemeTokens.colors
    Text(
        text = stringResource(R.string.surround_mode_label),
        style = MaterialTheme.typography.labelMedium,
        color = colors.inkSecondary,
    )
    Spacer(modifier = Modifier.height(8.dp))
    SegmentedOptionRow(
        options = listOf(
            stringResource(R.string.surround_mode_51),
            stringResource(R.string.surround_mode_atmos),
        ),
        selectedIndex = if (atmos) 1 else 0,
        onSelect = { idx -> onSetAtmos(idx == 1) },
        enabled = enabled,
        hapticEnabled = hapticEnabled,
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = stringResource(
            if (atmos) R.string.surround_mode_atmos_desc else R.string.surround_mode_51_desc,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = colors.inkSecondary,
    )
    if (!switchNote.isNullOrBlank()) {
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = switchNote,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkMuted,
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { next ->
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onCheckedChange(next)
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkPeak,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimaryFill,
                checkedTrackColor = colors.inkPrimary,
                uncheckedThumbColor = colors.inkSecondary,
                uncheckedTrackColor = colors.toneHighlight,
                uncheckedBorderColor = colors.border,
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HostSpeakerSheetContent(
    speaker: HostSpeakerSheetModel,
    onCalibrateWithSpeaker: () -> Unit,
    onKickSpeaker: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val roles = listOf(
        SurroundRole.FL,
        SurroundRole.FR,
        SurroundRole.FC,
        SurroundRole.LFE,
        SurroundRole.SL,
        SurroundRole.SR,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Speaker,
                contentDescription = null,
                tint = colors.inkPrimary,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = speaker.name,
                    style = MaterialTheme.typography.headlineSmall,
                    color = colors.inkPeak,
                )
                Text(
                    text = SurroundUi.speakerSheetRoleLabel(speaker.role.index),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }

        // Read-only position indicator (Host cannot assign roles per Truth Rule)
        TonalInsetPanel(contentPadding = PaddingValues(16.dp)) {
            Text(
                text = stringResource(R.string.surround_sheet_roles_title),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(8.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                roles.forEach { r ->
                    val active = r == speaker.role
                    Surface(
                        shape = SoundShareCorners.inset,
                        color = if (active) colors.inkPrimary else colors.toneHighlight,
                    ) {
                        Text(
                            text = r.code,
                            style = SoundShareThemeTokens.tabular.statSm.copy(
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (active) colors.onPrimaryFill else colors.inkSecondary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.surround_sheet_roles_note),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
            )
        }

        Text(
            text = if (!speaker.lastCalibrationNote.isNullOrBlank()) {
                stringResource(R.string.compose_surround_host_last_cal, speaker.lastCalibrationNote)
            } else {
                stringResource(R.string.surround_sheet_cal_default)
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )

        PrimaryActionButton(
            label = stringResource(R.string.surround_calibrate_with),
            icon = Icons.Rounded.Mic,
            onClick = onCalibrateWithSpeaker,
            hapticEnabled = hapticEnabled,
        )

        MirroredActionRow(
            secondaryContent = {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = colors.toneRaised,
                    border = BorderStroke(1.dp, colors.ledError.copy(alpha = 0.55f)),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = SoundShareThemeTokens.spacing.minTouchTarget)
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Button) {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            }
                            onKickSpeaker()
                        },
                ) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.surround_kick),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.ledError,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            },
            primaryContent = {
                SecondaryActionButton(
                    label = stringResource(R.string.surround_sheet_dismiss),
                    onClick = onDismiss,
                    hapticEnabled = hapticEnabled,
                    modifier = Modifier.weight(1f),
                )
            },
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
fun ChoosePositionSheetContent(
    currentRole: SurroundRole,
    slots: List<SurroundSlotUi>,
    enabled: Boolean,
    onSelectRole: (Int) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val slotByRole = slots.associateBy { it.role }
    val roles = listOf(
        SurroundRole.FL,
        SurroundRole.FR,
        SurroundRole.FC,
        SurroundRole.LFE,
        SurroundRole.SL,
        SurroundRole.SR,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text(
                text = stringResource(R.string.compose_surround_choose_position),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.compose_surround_choose_position_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        TonalInsetPanel(contentPadding = PaddingValues(8.dp)) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                roles.forEach { role ->
                    val slot = slotByRole[role]
                    val isSelf = currentRole == role || slot?.isSelf == true
                    val holder = slot?.deviceName?.takeIf { it.isNotBlank() }
                    val holderText = when {
                        isSelf -> stringResource(R.string.compose_surround_spot_this_phone)
                        holder != null -> stringResource(R.string.compose_surround_spot_held_by, holder)
                        else -> stringResource(R.string.compose_surround_spot_free)
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(SoundShareCorners.inset)
                            .background(if (isSelf) colors.toneHighlight else Color.Transparent)
                            .clickable(enabled = enabled, role = Role.Button) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                onSelectRole(role.index)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = SoundShareCorners.inset,
                            color = if (isSelf) colors.inkPrimary else colors.toneHighlight,
                        ) {
                            Text(
                                text = role.code,
                                style = SoundShareThemeTokens.tabular.statSm.copy(fontWeight = FontWeight.SemiBold),
                                color = if (isSelf) colors.onPrimaryFill else colors.inkPeak,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = SurroundUi.roleLabel(role.index),
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.inkPeak,
                            )
                            Text(
                                text = holderText,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isSelf) colors.ledSuccess else colors.inkSecondary,
                            )
                        }
                        if (isSelf) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.ledSuccess,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(SoundShareCorners.inset)
                        .clickable(enabled = enabled, role = Role.Button) {
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            onSelectRole(SurroundProtocol.ROLE_ANY)
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = SoundShareCorners.inset,
                        color = colors.toneHighlight,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SurroundSound,
                            contentDescription = null,
                            tint = colors.inkPrimary,
                            modifier = Modifier
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                                .size(16.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.surround_any_role),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPeak,
                        )
                        Text(
                            text = stringResource(R.string.compose_surround_any_free_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }

        SecondaryActionButton(
            label = stringResource(R.string.surround_sheet_dismiss),
            onClick = onDismiss,
            hapticEnabled = hapticEnabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(modifier = Modifier.height(8.dp))
    }
}

private fun resolveDocumentMeta(context: Context, uri: Uri): Pair<String?, String?> {
    var mime: String? = null
    var name: String? = null
    try {
        mime = context.contentResolver.getType(uri)
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) name = c.getString(0)
        }
    } catch (_: RuntimeException) {
    }
    return mime to name
}

// =========================================================================
// Compose Previews (all required SurroundUiState variants)
// =========================================================================

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun PreviewSurroundUnavailable() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        SurroundScreenContent(
            uiState = SurroundUiState.Unavailable(SurroundProtocol.NOT_AVAILABLE_MESSAGE),
            actions = SurroundScreenActions(),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun PreviewSurroundIdleSpeaker() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        SurroundScreenContent(
            uiState = SurroundUiState.Idle(
                isHostSelected = false,
                phase = SurroundUi.PHASE_IDLE,
                hostName = "Pixel 8",
            ),
            actions = SurroundScreenActions(),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun PreviewSurroundIdleHost() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        SurroundScreenContent(
            uiState = SurroundUiState.Idle(
                isHostSelected = true,
                phase = SurroundUi.PHASE_IDLE,
                hostName = "Living Room Pixel",
                codecMode = SurroundCodecMode.FLAC_24,
                bassManagement = true,
                virtual51 = true,
            ),
            actions = SurroundScreenActions(),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun PreviewSurroundHostStreaming() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        SurroundScreenContent(
            uiState = previewHostStreamingState(),
            actions = SurroundScreenActions(),
            telemetryInitiallyExpanded = true,
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun PreviewSurroundPeerAuthenticated() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK, reducedMotion = true) {
        SurroundScreenContent(
            uiState = previewPeerAuthenticatedState(),
            deviceLatencyInput = "12",
            actions = SurroundScreenActions(),
        )
    }
}

internal fun previewHostStreamingState(): SurroundUiState.HostActive = SurroundUiState.HostActive(
    phase = SurroundUi.PHASE_RUNNING,
    engineState = SurroundProtocol.STATE_HOST_STREAMING,
    hostIp = "192.168.1.42",
    pairingCode = "739204",
    isStreaming = true,
    isCalibrating = false,
    virtual51 = false,
    trackName = "Hans Zimmer - Time (5.1).flac",
    formatBadge = "FLAC",
    elapsedText = "02:14",
    slots = listOf(
        SurroundSlotUi(SurroundRole.FL, "Pixel 8", isActive = true),
        SurroundSlotUi(SurroundRole.FC, null, isActive = false),
        SurroundSlotUi(SurroundRole.FR, "Galaxy S24", isActive = true),
        SurroundSlotUi(SurroundRole.LFE, null, isActive = false),
        SurroundSlotUi(SurroundRole.SL, "iPad Air", isActive = true),
        SurroundSlotUi(SurroundRole.SR, null, isActive = false),
    ),
    roster = listOf(
        PhoneChipModel(1, "Pixel 8", LedStatus.LIVE, "FL — Front left", canRemove = true),
        PhoneChipModel(2, "Galaxy S24", LedStatus.LIVE, "FR — Front right", canRemove = true),
        PhoneChipModel(3, "iPad Air", LedStatus.LIVE, "SL — Surround left", canRemove = true),
    ),
    calibrationStatus = "",
    calibrationResults = emptyList(),
    calibrateEnabled = true,
    calibrateDisabledReason = null,
    telemetry = TelemetrySummary(
        headline = "Speakers: 3 · Worst RTT: 1.8 ms · 0 lost",
        metrics = listOf(
            TelemetryMetric("Speakers", "3"),
            TelemetryMetric("Epoch", "4"),
            TelemetryMetric("Worst RTT", "1.8 ms"),
            TelemetryMetric("Packets", "1420"),
            TelemetryMetric("FEC recovered", "2"),
            TelemetryMetric("Lost", "0"),
            TelemetryMetric("Late", "1"),
            TelemetryMetric("Auth failures", "0"),
        ),
    ),
    banners = listOf(
        InlineBannerModel(
            message = SurroundUi.silentRoleBannerText(true, false, intArrayOf(0, 1, 4)),
            tone = BannerTone.WARNING,
            actionLabel = SurroundViewModel.HOST_VIRTUAL51_TURN_ON_TOKEN,
        ),
    ),
    clockFaultRetryAvailable = false,
)

internal fun previewPeerAuthenticatedState(): SurroundUiState.PeerActive = SurroundUiState.PeerActive(
    phase = SurroundUi.PHASE_RUNNING,
    engineState = SurroundProtocol.STATE_STREAMING,
    isAuthenticated = true,
    isStreaming = true,
    isCalibrating = false,
    hostIpInput = "192.168.1.42",
    codeInput = "739204",
    discoveredHosts = emptyList(),
    isScanning = false,
    scanTimedOut = false,
    currentRole = SurroundRole.SL,
    roleOffsetUs = 14_000,
    nudgeUs = 3_000,
    deviceLatencyMs = 12,
    slots = listOf(
        SurroundSlotUi(SurroundRole.FL),
        SurroundSlotUi(SurroundRole.FR),
        SurroundSlotUi(SurroundRole.FC),
        SurroundSlotUi(SurroundRole.LFE),
        SurroundSlotUi(SurroundRole.SL, "This phone", isActive = true, isSelf = true),
        SurroundSlotUi(SurroundRole.SR),
    ),
    diagnosisBanner = InlineBannerModel(
        message = "Playing SL (RL) (buffer 12 ms).",
        detail = "UDP 5011 · 420 pkts · 0 lost · 12 ms buf · clock locked",
        tone = BannerTone.INFO,
    ),
    silentHintBanner = InlineBannerModel(
        message = SurroundUi.peerSilentRoleHint(true, SurroundRole.SL.index),
        tone = BannerTone.WARNING,
        dismissible = true,
    ),
    calibrationBanner = null,
    errorBanner = null,
    nudgeError = null,
    telemetry = TelemetrySummary(
        headline = "UDP 5011 · 420 pkts · 0 lost · 12 ms buf · clock locked",
        metrics = listOf(
            TelemetryMetric("Role", "SL (RL)"),
            TelemetryMetric("Epoch", "4"),
            TelemetryMetric("RTT", "1.4 ms"),
            TelemetryMetric("Clock", "Locked (±42 µs)", LedStatus.LIVE),
            TelemetryMetric("PLL", "+1.20 ppm (locked)", LedStatus.LIVE),
            TelemetryMetric("Buffer", "12 ms"),
            TelemetryMetric("Packets", "420"),
            TelemetryMetric("FEC recovered", "0"),
            TelemetryMetric("Lost", "0"),
            TelemetryMetric("Late", "0"),
            TelemetryMetric("Auth failures", "0"),
        ),
    ),
)
