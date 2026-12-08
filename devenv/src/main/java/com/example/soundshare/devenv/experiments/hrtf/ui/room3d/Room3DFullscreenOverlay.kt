package com.example.soundshare.devenv.experiments.hrtf.ui.room3d

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.soundshare.R
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrackingSource
import com.example.soundshare.devenv.experiments.hrtf.ObjectTrajectory
import com.example.soundshare.devenv.experiments.hrtf.RoomViewMode
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.devenv.experiments.hrtf.TestSourcePattern
import com.example.soundshare.devenv.experiments.hrtf.ui.HrirLabController
import com.example.soundshare.devenv.experiments.hrtf.ui.HrirLabState
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.math.abs

private val METER_CHANNEL_ORDER = listOf(
    Speaker71.FL,
    Speaker71.FC,
    Speaker71.FR,
    Speaker71.SL,
    Speaker71.SR,
    Speaker71.BL,
    Speaker71.BR,
    Speaker71.LFE,
)

private const val METER_FLOOR_DB = -60f
private const val METER_CEIL_DB = 0f

/**
 * Full-screen edge-to-edge 3D Spacious Room Visualizer overlay with immersive system bars,
 * compact 8-channel live meter, HRIR preset / Dry-Wet switcher, camera/HUD popover, and
 * docked transport & telemetry bar.
 */
@Composable
fun Room3DFullscreenOverlay(
    state: HrirLabState,
    onDismiss: () -> Unit,
    onTogglePlayStop: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleDryWetAB: () -> Unit,
    onSelectRoomViewMode: (RoomViewMode) -> Unit,
    onCyclePreset: () -> Unit,
    onHeadroomChange: (Float) -> Unit,
    onManualObjectPositionChange: (Float, Float) -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
) {
    val parentIsDark = SoundShareThemeTokens.colors.isDark
    val parentErgonomics = SoundShareThemeTokens.ergonomics
    val parentReducedMotion = SoundShareThemeTokens.reducedMotion

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        SoundShareTheme(
            themeMode = if (parentIsDark) SoundShareThemeMode.DARK else SoundShareThemeMode.LIGHT,
            ergonomics = parentErgonomics,
            reducedMotion = parentReducedMotion,
        ) {
            ImmersiveDialogSystemBarsEffect()
            Room3DOverlayContent(
                state = state,
                onDismiss = onDismiss,
                onTogglePlayStop = onTogglePlayStop,
                onTogglePlayPause = onTogglePlayPause,
                onSeekToMs = onSeekToMs,
                onToggleDryWetAB = onToggleDryWetAB,
                onSelectRoomViewMode = onSelectRoomViewMode,
                onCyclePreset = onCyclePreset,
                onHeadroomChange = onHeadroomChange,
                onManualObjectPositionChange = onManualObjectPositionChange,
                onSpeakerTap = onSpeakerTap,
            )
        }
    }
}

@Composable
private fun ImmersiveDialogSystemBarsEffect() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = findDialogWindow(view)
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousBehavior = controller?.systemBarsBehavior
        if (window != null && controller != null) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            if (controller != null) {
                if (previousBehavior != null) {
                    controller.systemBarsBehavior = previousBehavior
                }
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}

private fun findDialogWindow(view: View): Window? {
    var current: Any? = view.parent
    while (current != null) {
        if (current is DialogWindowProvider) {
            return current.window
        }
        current = (current as? View)?.parent
    }
    return null
}

@Composable
private fun Room3DOverlayContent(
    state: HrirLabState,
    onDismiss: () -> Unit,
    onTogglePlayStop: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onToggleDryWetAB: () -> Unit,
    onSelectRoomViewMode: (RoomViewMode) -> Unit,
    onCyclePreset: () -> Unit,
    onHeadroomChange: (Float) -> Unit,
    onManualObjectPositionChange: (Float, Float) -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors

    var cameraPreset by remember { mutableStateOf(RoomCameraPreset.PERSPECTIVE_ISO) }
    var cameraResetToken by remember { mutableIntStateOf(0) }
    var roomSizeOverride by remember { mutableStateOf(RoomSizeOverride.AUTO) }
    var hudOptions by remember { mutableStateOf(Room3DHudOptions()) }
    var dragObjectMode by remember { mutableStateOf(state.isInteractiveDragEnabled) }
    var hudPanelExpanded by remember { mutableStateOf(false) }
    var meterCollapsed by remember { mutableStateOf(false) }

    val dims = remember(state.activePack, roomSizeOverride) {
        RoomDimensions.forPack(state.activePack, roomSizeOverride)
    }
    val effectiveDragObjectMode = state.isInteractiveDragEnabled && dragObjectMode

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgRecessed),
    ) {
        Room3DCanvas(
            dims = dims,
            cameraPreset = cameraPreset,
            cameraResetToken = cameraResetToken,
            hudOptions = hudOptions,
            roomViewMode = state.roomViewMode,
            channelRmsDb = state.telemetry.channelRmsDb,
            mutedSpeakers = state.params.mutedSpeakers,
            soloSpeaker = state.params.soloSpeaker,
            activeSpeakerMask = state.effectiveActiveSpeakerMask,
            roomSnapshot = state.telemetry.roomSnapshot,
            trackedObject = state.telemetry.trackedObject,
            manualObjectPoint = state.manualObjectPoint,
            isPlaying = state.isPlaying,
            isInteractiveDragEnabled = state.isInteractiveDragEnabled,
            dragObjectMode = effectiveDragObjectMode,
            onManualObjectPositionChange = onManualObjectPositionChange,
            onSpeakerTap = onSpeakerTap,
            modifier = Modifier.fillMaxSize(),
        )

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .displayCutoutPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            val isCompactHeight = maxHeight < 460.dp
            val isWideWidth = maxWidth >= 600.dp
            val meterBarHeight = if (isCompactHeight) 46.dp else 72.dp
            val popoverMaxHeight = (maxHeight - if (isCompactHeight) 140.dp else 190.dp)
                .coerceAtLeast(150.dp)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                TopLeftHudColumn(
                    state = state,
                    showChannelLevels = hudOptions.showChannelLevels,
                    meterCollapsed = meterCollapsed,
                    meterBarHeight = meterBarHeight,
                    onToggleMeterCollapsed = { meterCollapsed = !meterCollapsed },
                    onSpeakerTap = onSpeakerTap,
                    onCyclePreset = onCyclePreset,
                    onToggleDryWetAB = onToggleDryWetAB,
                    modifier = Modifier.weight(1f, fill = false),
                )

                Spacer(modifier = Modifier.width(8.dp))

                TopRightControlsColumn(
                    state = state,
                    isWideWidth = isWideWidth,
                    isInteractiveDragEnabled = state.isInteractiveDragEnabled,
                    dragObjectMode = effectiveDragObjectMode,
                    hudPanelExpanded = hudPanelExpanded,
                    cameraPreset = cameraPreset,
                    roomViewMode = state.roomViewMode,
                    roomSizeOverride = roomSizeOverride,
                    hudOptions = hudOptions,
                    popoverMaxHeight = popoverMaxHeight,
                    onToggleHudPanel = { hudPanelExpanded = !hudPanelExpanded },
                    onDismiss = onDismiss,
                    onToggleDragObjectMode = { dragObjectMode = !dragObjectMode },
                    onSelectCameraPreset = { preset ->
                        cameraPreset = preset
                        cameraResetToken++
                    },
                    onResetCamera = { cameraResetToken++ },
                    onSelectRoomViewMode = { mode ->
                        if (mode == RoomViewMode.MANUAL_DRAG) {
                            dragObjectMode = true
                        }
                        onSelectRoomViewMode(mode)
                    },
                    onSelectRoomSizeOverride = { roomSizeOverride = it },
                    onUpdateHudOptions = { hudOptions = it },
                )
            }

            BottomDockedTransportBar(
                state = state,
                isWideWidth = isWideWidth,
                isCompactHeight = isCompactHeight,
                onTogglePlayStop = onTogglePlayStop,
                onTogglePlayPause = onTogglePlayPause,
                onSeekToMs = onSeekToMs,
                onHeadroomChange = onHeadroomChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun TopLeftHudColumn(
    state: HrirLabState,
    showChannelLevels: Boolean,
    meterCollapsed: Boolean,
    meterBarHeight: Dp,
    onToggleMeterCollapsed: () -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
    onCyclePreset: () -> Unit,
    onToggleDryWetAB: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PresetAndDryWetRow(
            state = state,
            onCyclePreset = onCyclePreset,
            onToggleDryWetAB = onToggleDryWetAB,
        )

        if (showChannelLevels) {
            CompactEightChannelMeterCard(
                channelRmsDb = state.telemetry.channelRmsDb,
                mutedSpeakers = state.params.mutedSpeakers,
                soloSpeaker = state.params.soloSpeaker,
                activeSpeakerMask = state.effectiveActiveSpeakerMask,
                collapsed = meterCollapsed,
                barHeight = meterBarHeight,
                onToggleCollapsed = onToggleMeterCollapsed,
                onSpeakerTap = onSpeakerTap,
            )
        }
    }
}

@Composable
private fun ObjectTrackingSourceStatusPill(state: HrirLabState) {
    val colors = SoundShareThemeTokens.colors
    val snapshot = state.telemetry.roomSnapshot
    val isRealAtmos = snapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        snapshot.atmosDynamicObjectCount > 0
    val isTestVbap = !isRealAtmos &&
        (state.isInteractiveDragEnabled || state.isMovingObjectPatternActive)

    val containerColor = when {
        isRealAtmos -> colors.toneHighlight.copy(alpha = 0.92f)
        isTestVbap -> colors.toneRaised.copy(alpha = 0.92f)
        else -> colors.bgSurface.copy(alpha = 0.90f)
    }
    val borderColor = when {
        isRealAtmos -> colors.ledSuccess.copy(alpha = 0.72f)
        isTestVbap -> colors.ledWarning.copy(alpha = 0.65f)
        else -> colors.border
    }
    val dotColor = when {
        isRealAtmos -> colors.ledSuccess
        isTestVbap -> colors.ledWarning
        else -> colors.inkMuted
    }
    val textColor = when {
        isRealAtmos -> colors.inkPeak
        isTestVbap -> colors.inkPrimary
        else -> colors.inkSecondary
    }
    val labelText = when {
        isRealAtmos -> stringResource(
            R.string.dev_hrir_atmos_source_oamd_fmt,
            snapshot.atmosDynamicObjectCount,
        )
        isTestVbap -> stringResource(R.string.dev_hrir_atmos_source_test_vbap)
        else -> stringResource(R.string.dev_hrir_atmos_source_channel_estimate)
    }

    Surface(
        shape = SoundShareCorners.pill,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
            Text(
                text = labelText,
                style = SoundShareThemeTokens.tabular.statSm.copy(
                    fontSize = 10.sp,
                    fontWeight = if (isRealAtmos || isTestVbap) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = textColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CompactEightChannelMeterCard(
    channelRmsDb: FloatArray,
    mutedSpeakers: Set<Speaker71>,
    soloSpeaker: Speaker71?,
    activeSpeakerMask: Int,
    collapsed: Boolean,
    barHeight: Dp,
    onToggleCollapsed: () -> Unit,
    onSpeakerTap: (Speaker71) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val toggleCd = stringResource(R.string.dev_hrir_3d_meter_toggle_cd)

    Surface(
        shape = SoundShareCorners.inset,
        color = colors.bgSurface.copy(alpha = 0.88f),
        border = BorderStroke(1.dp, colors.border),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .clip(SoundShareCorners.chip)
                    .clickable(role = Role.Button, onClick = onToggleCollapsed)
                    .semantics { contentDescription = toggleCd },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.dev_hrir_3d_meter_title),
                    style = SoundShareThemeTokens.tabular.statSm.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = colors.inkPeak,
                    maxLines = 1,
                )
                Icon(
                    imageVector = if (collapsed) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }

            AnimatedVisibility(visible = !collapsed) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Column(
                            modifier = Modifier.height(barHeight + 24.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                            horizontalAlignment = Alignment.End,
                        ) {
                            Text(
                                text = stringResource(R.string.dev_hrir_3d_meter_scale_top),
                                style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 9.sp),
                                color = colors.inkMuted,
                                maxLines = 1,
                            )
                            Text(
                                text = stringResource(R.string.dev_hrir_3d_meter_scale_bottom),
                                style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 9.sp),
                                color = colors.inkMuted,
                                maxLines = 1,
                            )
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            METER_CHANNEL_ORDER.forEachIndexed { colIndex, speaker ->
                                VerticalChannelBarColumn(
                                    columnNumber = colIndex + 1,
                                    speaker = speaker,
                                    dbFs = channelRmsDb.getOrElse(speaker.channelIndex) { -96f },
                                    isMuted = speaker in mutedSpeakers ||
                                        (soloSpeaker != null && soloSpeaker != speaker),
                                    isSoloed = soloSpeaker == speaker,
                                    isSignalActive = (activeSpeakerMask and speaker.maskBit) != 0,
                                    barHeight = barHeight,
                                    onTap = { onSpeakerTap(speaker) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerticalChannelBarColumn(
    columnNumber: Int,
    speaker: Speaker71,
    dbFs: Float,
    isMuted: Boolean,
    isSoloed: Boolean,
    isSignalActive: Boolean,
    barHeight: Dp,
    onTap: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val targetFraction = if (isMuted) {
        0f
    } else {
        ((dbFs - METER_FLOOR_DB) / (METER_CEIL_DB - METER_FLOOR_DB)).coerceIn(0f, 1f)
    }
    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 80),
        label = "room3d_ch_meter_${speaker.label}",
    )

    val fillColor = when {
        isMuted -> colors.inkMuted.copy(alpha = 0.32f)
        isSoloed -> colors.ledWarning
        isSignalActive && dbFs > -12f -> colors.ledSuccess
        else -> colors.inkPrimary
    }
    val labelColor = when {
        isMuted -> colors.inkMuted
        isSoloed -> colors.ledWarning
        isSignalActive -> colors.inkPeak
        else -> colors.inkSecondary
    }
    val channelCd = stringResource(R.string.dev_hrir_3d_meter_channel_cd, speaker.label)

    Column(
        modifier = Modifier
            .width(15.dp)
            .clip(SoundShareCorners.chip)
            .clickable(role = Role.Button, onClick = onTap)
            .semantics { contentDescription = channelCd },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = columnNumber.toString(),
            style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 8.sp, lineHeight = 10.sp),
            color = colors.inkMuted,
            maxLines = 1,
        )
        Box(
            modifier = Modifier
                .width(8.dp)
                .height(barHeight)
                .clip(SoundShareCorners.pill)
                .background(colors.bgRecessed),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (animatedFraction > 0.01f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(animatedFraction)
                        .clip(SoundShareCorners.pill)
                        .background(fillColor),
                )
            }
        }
        Text(
            text = speaker.label,
            style = SoundShareThemeTokens.tabular.statSm.copy(
                fontSize = 8.sp,
                lineHeight = 10.sp,
                fontWeight = if (isSoloed || isSignalActive) FontWeight.SemiBold else FontWeight.Normal,
            ),
            color = labelColor,
            maxLines = 1,
        )
    }
}

@Composable
private fun PresetAndDryWetRow(
    state: HrirLabState,
    onCyclePreset: () -> Unit,
    onToggleDryWetAB: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val fallbackName = stringResource(R.string.dev_hrir_3d_preset_fallback)
    val presetName = shortPresetLabel(state, fallbackName)
    val presetCd = stringResource(R.string.dev_hrir_3d_preset_cycle_cd)
    val abCd = stringResource(R.string.dev_hrir_ab_toggle_cd)

    val snapshot = state.telemetry.roomSnapshot
    val isRealAtmos = snapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        snapshot.atmosDynamicObjectCount > 0
    val isTestVbap = !isRealAtmos &&
        (state.isInteractiveDragEnabled || state.isMovingObjectPatternActive)
    val statusLedColor = when {
        isRealAtmos -> colors.ledSuccess
        isTestVbap -> colors.ledWarning
        else -> colors.inkMuted
    }

    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            shape = SoundShareCorners.pill,
            color = colors.bgSurface.copy(alpha = 0.84f),
            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
            modifier = Modifier
                .clip(SoundShareCorners.pill)
                .clickable(role = Role.Button) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onCyclePreset()
                }
                .semantics { contentDescription = presetCd },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(statusLedColor),
                )
                Text(
                    text = presetName,
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 108.dp),
                )
            }
        }

        Surface(
            shape = SoundShareCorners.pill,
            color = if (state.isDryBypass) {
                colors.bgRecessed.copy(alpha = 0.86f)
            } else {
                colors.toneHighlight.copy(alpha = 0.86f)
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (state.isDryBypass) colors.ledWarning.copy(alpha = 0.78f) else colors.ledSuccess.copy(alpha = 0.78f),
            ),
            modifier = Modifier
                .clip(SoundShareCorners.pill)
                .clickable(role = Role.Button) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onToggleDryWetAB()
                }
                .semantics { contentDescription = abCd },
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (state.isDryBypass) colors.ledWarning else colors.ledSuccess),
                )
                Text(
                    text = stringResource(
                        if (state.isDryBypass) R.string.dev_hrir_3d_dry_label else R.string.dev_hrir_3d_wet_label,
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inkPeak,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun TopRightControlsColumn(
    state: HrirLabState,
    isWideWidth: Boolean,
    isInteractiveDragEnabled: Boolean,
    dragObjectMode: Boolean,
    hudPanelExpanded: Boolean,
    cameraPreset: RoomCameraPreset,
    roomViewMode: RoomViewMode,
    roomSizeOverride: RoomSizeOverride,
    hudOptions: Room3DHudOptions,
    popoverMaxHeight: Dp,
    onToggleHudPanel: () -> Unit,
    onDismiss: () -> Unit,
    onToggleDragObjectMode: () -> Unit,
    onSelectCameraPreset: (RoomCameraPreset) -> Unit,
    onResetCamera: () -> Unit,
    onSelectRoomViewMode: (RoomViewMode) -> Unit,
    onSelectRoomSizeOverride: (RoomSizeOverride) -> Unit,
    onUpdateHudOptions: (Room3DHudOptions) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val hudCd = stringResource(R.string.dev_hrir_3d_hud_cam_cd)
    val exitCd = stringResource(R.string.dev_hrir_3d_exit_cd)
    val modeCd = stringResource(R.string.dev_hrir_3d_mode_toggle_cd)

    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (isInteractiveDragEnabled) {
                Surface(
                    shape = SoundShareCorners.pill,
                    color = if (dragObjectMode) {
                        colors.toneHighlight.copy(alpha = 0.88f)
                    } else {
                        colors.bgSurface.copy(alpha = 0.84f)
                    },
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (dragObjectMode) colors.ledSuccess.copy(alpha = 0.8f) else colors.border.copy(alpha = 0.72f),
                    ),
                    modifier = Modifier
                        .clip(SoundShareCorners.pill)
                        .clickable(role = Role.Button, onClick = onToggleDragObjectMode)
                        .semantics {
                            selected = dragObjectMode
                            contentDescription = modeCd
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (dragObjectMode) colors.ledSuccess else colors.inkSecondary),
                        )
                        Text(
                            text = stringResource(
                                when {
                                    dragObjectMode && isWideWidth -> R.string.dev_hrir_3d_mode_steer_object
                                    dragObjectMode -> R.string.dev_hrir_3d_mode_steer_short
                                    isWideWidth -> R.string.dev_hrir_3d_mode_orbit_camera
                                    else -> R.string.dev_hrir_3d_mode_orbit_short
                                },
                            ),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkPeak,
                            maxLines = 1,
                        )
                    }
                }
            }

            Surface(
                shape = SoundShareCorners.pill,
                color = if (hudPanelExpanded) {
                    colors.toneHighlight.copy(alpha = 0.90f)
                } else {
                    colors.bgSurface.copy(alpha = 0.84f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (hudPanelExpanded) colors.inkPrimary else colors.border.copy(alpha = 0.72f),
                ),
                modifier = Modifier
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button, onClick = onToggleHudPanel)
                    .semantics {
                        selected = hudPanelExpanded
                        contentDescription = hudCd
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Tune,
                        contentDescription = null,
                        tint = colors.inkPeak,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(
                            if (isWideWidth) R.string.dev_hrir_3d_hud_cam_btn else R.string.dev_hrir_3d_hud_btn_short,
                        ),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkPeak,
                        maxLines = 1,
                    )
                }
            }

            Surface(
                shape = SoundShareCorners.pill,
                color = colors.inkPeak,
                modifier = Modifier
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Button, onClick = onDismiss)
                    .semantics { contentDescription = exitCd },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = null,
                        tint = colors.onPrimaryFill,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(
                            if (isWideWidth) R.string.dev_hrir_3d_exit_room else R.string.dev_hrir_3d_exit_short,
                        ),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onPrimaryFill,
                        maxLines = 1,
                    )
                }
            }
        }

        AnimatedVisibility(visible = hudPanelExpanded) {
            HudAndCameraPopover(
                state = state,
                cameraPreset = cameraPreset,
                roomViewMode = roomViewMode,
                roomSizeOverride = roomSizeOverride,
                hudOptions = hudOptions,
                maxHeight = popoverMaxHeight,
                onSelectCameraPreset = onSelectCameraPreset,
                onResetCamera = onResetCamera,
                onSelectRoomViewMode = onSelectRoomViewMode,
                onSelectRoomSizeOverride = onSelectRoomSizeOverride,
                onUpdateHudOptions = onUpdateHudOptions,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HudAndCameraPopover(
    state: HrirLabState,
    cameraPreset: RoomCameraPreset,
    roomViewMode: RoomViewMode,
    roomSizeOverride: RoomSizeOverride,
    hudOptions: Room3DHudOptions,
    maxHeight: Dp,
    onSelectCameraPreset: (RoomCameraPreset) -> Unit,
    onResetCamera: () -> Unit,
    onSelectRoomViewMode: (RoomViewMode) -> Unit,
    onSelectRoomSizeOverride: (RoomSizeOverride) -> Unit,
    onUpdateHudOptions: (Room3DHudOptions) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors

    Surface(
        shape = SoundShareCorners.surface,
        color = colors.bgSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .widthIn(min = 240.dp, max = 296.dp)
            .heightIn(max = maxHeight),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ObjectTrackingSourceStatusPill(state = state)

            HairlineDivider()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.dev_hrir_3d_camera_section),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_reset_view),
                    selected = false,
                    icon = Icons.Rounded.Refresh,
                    onClick = onResetCamera,
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RoomCameraPreset.entries.forEach { preset ->
                    OverlayOptionChip(
                        label = cameraPresetLabel(preset),
                        selected = preset == cameraPreset,
                        onClick = { onSelectCameraPreset(preset) },
                    )
                }
            }

            HairlineDivider()

            Text(
                text = stringResource(R.string.dev_hrir_3d_view_mode_section),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RoomViewMode.entries.forEach { mode ->
                    OverlayOptionChip(
                        label = roomViewModeLabel(mode),
                        selected = mode == roomViewMode,
                        onClick = { onSelectRoomViewMode(mode) },
                    )
                }
            }

            HairlineDivider()

            Text(
                text = stringResource(R.string.dev_hrir_3d_room_size_section),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                RoomSizeOverride.entries.forEach { sizeOption ->
                    OverlayOptionChip(
                        label = roomSizeLabel(sizeOption),
                        selected = sizeOption == roomSizeOverride,
                        onClick = { onSelectRoomSizeOverride(sizeOption) },
                    )
                }
            }

            HairlineDivider()

            Text(
                text = stringResource(R.string.dev_hrir_3d_hud_section),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_channel_activity),
                    selected = hudOptions.showChannelActivity,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showChannelActivity = !hudOptions.showChannelActivity),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_channel_levels),
                    selected = hudOptions.showChannelLevels,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showChannelLevels = !hudOptions.showChannelLevels),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_object_trails),
                    selected = hudOptions.showTrails,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showTrails = !hudOptions.showTrails),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_height_stems),
                    selected = hudOptions.showHeightStems,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showHeightStems = !hudOptions.showHeightStems),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_floor_guides),
                    selected = hudOptions.showFloorGuides,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showFloorGuides = !hudOptions.showFloorGuides),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_front_screen),
                    selected = hudOptions.showFrontScreen,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showFrontScreen = !hudOptions.showFrontScreen),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_speaker_labels),
                    selected = hudOptions.showSpeakerLabels,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showSpeakerLabels = !hudOptions.showSpeakerLabels),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_3d_hud_room_dimensions),
                    selected = hudOptions.showRoomDimensions,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showRoomDimensions = !hudOptions.showRoomDimensions),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_atmos_hud_object_ids),
                    selected = hudOptions.showObjectIds,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showObjectIds = !hudOptions.showObjectIds),
                        )
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.dev_hrir_atmos_hud_bed_vs_objects),
                    selected = hudOptions.showBedVsObjects,
                    onClick = {
                        onUpdateHudOptions(
                            hudOptions.copy(showBedVsObjects = !hudOptions.showBedVsObjects),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun OverlayOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    val colors = SoundShareThemeTokens.colors
    Surface(
        shape = SoundShareCorners.chip,
        color = if (selected) colors.inkPeak else colors.bgElevated,
        border = BorderStroke(1.dp, if (selected) colors.inkPeak else colors.border),
        modifier = Modifier
            .clip(SoundShareCorners.chip)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) colors.onPrimaryFill else colors.inkPrimary,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) colors.onPrimaryFill else colors.inkPrimary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BottomDockedTransportBar(
    state: HrirLabState,
    isWideWidth: Boolean,
    isCompactHeight: Boolean,
    onTogglePlayStop: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onHeadroomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val hasSong = state.loadedSong != null || state.loadedAudioName != null
    val isActivelyPlaying = state.isPlaying && !state.playbackPosition.isPaused
    var headroomPopoverExpanded by remember { mutableStateOf(false) }
    val headroomCd = stringResource(R.string.dev_hrir_3d_headroom_cd)
    val playPauseCd = stringResource(
        if (isActivelyPlaying) R.string.dev_hrir_3d_pause_cd else R.string.dev_hrir_3d_play_cd,
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        AnimatedVisibility(visible = headroomPopoverExpanded) {
            Surface(
                shape = SoundShareCorners.surface,
                color = colors.bgSurface.copy(alpha = 0.92f),
                border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
                modifier = Modifier.widthIn(min = 240.dp, max = 360.dp),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    HeadroomInlineControl(
                        headroomDb = state.params.headroomDb,
                        onHeadroomChange = onHeadroomChange,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        EarIldReadout(
                            leftRmsDb = state.telemetry.leftRmsDb,
                            rightRmsDb = state.telemetry.rightRmsDb,
                            ildDb = state.telemetry.ildDb,
                        )
                        Surface(
                            shape = SoundShareCorners.pill,
                            color = if (state.isPlaying) colors.bgElevated else colors.bgRecessed,
                            border = BorderStroke(1.dp, colors.border),
                            modifier = Modifier
                                .clip(SoundShareCorners.pill)
                                .clickable(
                                    enabled = state.isPlaying,
                                    role = Role.Button,
                                    onClick = {
                                        onTogglePlayStop()
                                        headroomPopoverExpanded = false
                                    },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = null,
                                    tint = if (state.isPlaying) colors.inkPeak else colors.inkMuted,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = stringResource(R.string.dev_hrir_3d_stop_label),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (state.isPlaying) colors.inkPeak else colors.inkMuted,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }

        Surface(
            shape = SoundShareCorners.surface,
            color = colors.bgSurface.copy(alpha = 0.84f),
            border = BorderStroke(1.dp, colors.border.copy(alpha = 0.68f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = 10.dp,
                        vertical = if (isCompactHeight) 5.dp else 6.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = colors.inkPeak,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            if (isActivelyPlaying || state.playbackPosition.isPaused) {
                                onTogglePlayPause()
                            } else {
                                onTogglePlayStop()
                            }
                        }
                        .semantics { contentDescription = playPauseCd },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isActivelyPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = colors.onPrimaryFill,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (hasSong) {
                    SongSeekRow(
                        state = state,
                        isWideWidth = isWideWidth,
                        onSeekToMs = onSeekToMs,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    TestPatternBadge(
                        state = state,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Spacer(modifier = Modifier.weight(1f))
                }

                Surface(
                    shape = CircleShape,
                    color = if (headroomPopoverExpanded) colors.toneHighlight else colors.bgElevated,
                    border = BorderStroke(
                        1.dp,
                        if (headroomPopoverExpanded) colors.inkPrimary else colors.border.copy(alpha = 0.72f),
                    ),
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable(role = Role.Button) {
                            headroomPopoverExpanded = !headroomPopoverExpanded
                        }
                        .semantics {
                            selected = headroomPopoverExpanded
                            contentDescription = headroomCd
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                            contentDescription = null,
                            tint = colors.inkPeak,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SongSeekRow(
    state: HrirLabState,
    isWideWidth: Boolean,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val songTitle = state.loadedSong?.title?.takeIf { it.isNotBlank() }
        ?: state.loadedSong?.displayName
        ?: state.loadedAudioName
        ?: stringResource(R.string.dev_hrir_3d_untitled_song)

    val totalMs = (state.loadedSong?.durationMs?.takeIf { it > 0L } ?: state.playbackPosition.durationMs)
        .coerceAtLeast(0L)
    val posMs = if (totalMs > 0L) {
        state.playbackPosition.positionMs.coerceIn(0L, totalMs)
    } else {
        state.playbackPosition.positionMs.coerceAtLeast(0L)
    }
    val sliderMax = totalMs.coerceAtLeast(1L).toFloat()
    val seekCd = stringResource(R.string.dev_hrir_song_seek_cd)

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = songTitle,
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkPeak,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = if (isWideWidth) 160.dp else 88.dp),
            )
            Slider(
                value = posMs.toFloat().coerceIn(0f, sliderMax),
                onValueChange = { value -> onSeekToMs(value.toLong()) },
                valueRange = 0f..sliderMax,
                enabled = totalMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = colors.inkPeak,
                    activeTrackColor = colors.inkPrimary,
                    inactiveTrackColor = colors.bgRecessed,
                ),
                modifier = Modifier
                    .weight(1f)
                    .height(22.dp)
                    .semantics { contentDescription = seekCd },
            )
            Text(
                text = if (isWideWidth) {
                    "${formatMmSs(posMs)} / ${
                        if (totalMs > 0L) formatMmSs(totalMs) else stringResource(R.string.dev_hrir_song_time_unknown)
                    }"
                } else {
                    formatMmSs(posMs)
                },
                style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 11.sp),
                color = colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun TestPatternBadge(
    state: HrirLabState,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val patternName = patternLabel(state.sourcePattern)
    val badgeText = if (state.sourcePattern == TestSourcePattern.MOVING_OBJECT) {
        stringResource(
            R.string.dev_hrir_3d_pattern_trajectory_fmt,
            patternName,
            trajectoryLabel(state.objectTrajectory),
        )
    } else {
        stringResource(R.string.dev_hrir_3d_pattern_badge_fmt, patternName)
    }

    Surface(
        shape = SoundShareCorners.pill,
        color = colors.bgElevated,
        border = BorderStroke(1.dp, colors.border),
        modifier = modifier,
    ) {
        Text(
            text = badgeText,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun HeadroomInlineControl(
    headroomDb: Float,
    onHeadroomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val minDb = HrirLabController.HEADROOM_MIN_DB
    val maxDb = HrirLabController.HEADROOM_MAX_DB

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.dev_hrir_3d_headroom_label),
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkSecondary,
            maxLines = 1,
        )
        Slider(
            value = headroomDb.coerceIn(minDb, maxDb),
            onValueChange = onHeadroomChange,
            valueRange = minDb..maxDb,
            colors = SliderDefaults.colors(
                thumbColor = colors.inkPeak,
                activeTrackColor = colors.inkPrimary,
                inactiveTrackColor = colors.bgRecessed,
            ),
            modifier = Modifier
                .weight(1f)
                .height(22.dp),
        )
        Text(
            text = stringResource(R.string.dev_hrir_3d_headroom_fmt, headroomDb),
            style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 11.sp),
            color = colors.inkPeak,
            maxLines = 1,
        )
    }
}

@Composable
private fun EarIldReadout(
    leftRmsDb: Float,
    rightRmsDb: Float,
    ildDb: Float,
) {
    val colors = SoundShareThemeTokens.colors
    val ildText = when {
        ildDb > 0.25f -> stringResource(R.string.dev_hrir_3d_ild_left_fmt, ildDb)
        ildDb < -0.25f -> stringResource(R.string.dev_hrir_3d_ild_right_fmt, abs(ildDb))
        else -> stringResource(R.string.dev_hrir_3d_ild_center_fmt, abs(ildDb))
    }
    val ildColor = if (abs(ildDb) > 1.0f) colors.ledSuccess else colors.inkPeak

    Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text(
            text = stringResource(
                R.string.dev_hrir_3d_ear_lr_fmt,
                leftRmsDb.coerceAtLeast(-99f),
                rightRmsDb.coerceAtLeast(-99f),
            ),
            style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 11.sp),
            color = colors.inkSecondary,
            maxLines = 1,
        )
        Text(
            text = ildText,
            style = SoundShareThemeTokens.tabular.statSm.copy(
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            color = ildColor,
            maxLines = 1,
        )
    }
}

private fun shortPresetLabel(state: HrirLabState, fallback: String): String {
    val raw = state.presets.firstOrNull { it.id == state.selectedPresetId }?.name
        ?: state.activePack?.name
        ?: fallback
    return when {
        raw.contains("DTS", ignoreCase = true) -> "DTS"
        raw.contains("Atmos", ignoreCase = true) -> "Atmos"
        raw.contains("OpenAL", ignoreCase = true) || raw.contains("oal", ignoreCase = true) -> "OpenAL"
        else -> raw
    }
}

@Composable
private fun formatMmSs(ms: Long): String {
    val totalSec = ms.coerceAtLeast(0L) / 1000L
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return stringResource(R.string.dev_hrir_song_time_fmt, mins, secs)
}

@Composable
private fun cameraPresetLabel(preset: RoomCameraPreset): String = when (preset) {
    RoomCameraPreset.PERSPECTIVE_ISO -> stringResource(R.string.dev_hrir_3d_cam_iso)
    RoomCameraPreset.BEHIND_LISTENER -> stringResource(R.string.dev_hrir_3d_cam_listener)
    RoomCameraPreset.TOP_DOWN -> stringResource(R.string.dev_hrir_3d_cam_top)
    RoomCameraPreset.FRONT_STAGE -> stringResource(R.string.dev_hrir_3d_cam_stage)
}

@Composable
private fun roomViewModeLabel(mode: RoomViewMode): String = when (mode) {
    RoomViewMode.MULTI_OBJECT -> stringResource(R.string.dev_hrir_room_mode_objects)
    RoomViewMode.SURROUND_FOCUS -> stringResource(R.string.dev_hrir_room_mode_surround_focus)
    RoomViewMode.SINGLE_CENTROID -> stringResource(R.string.dev_hrir_room_mode_centroid)
    RoomViewMode.MANUAL_DRAG -> stringResource(R.string.dev_hrir_room_mode_drag_test)
}

@Composable
private fun roomSizeLabel(size: RoomSizeOverride): String = when (size) {
    RoomSizeOverride.AUTO -> stringResource(R.string.dev_hrir_3d_size_auto)
    RoomSizeOverride.COMPACT -> stringResource(R.string.dev_hrir_3d_size_compact)
    RoomSizeOverride.STUDIO -> stringResource(R.string.dev_hrir_3d_size_studio)
    RoomSizeOverride.HALL -> stringResource(R.string.dev_hrir_3d_size_spacious)
}

@Composable
private fun patternLabel(pattern: TestSourcePattern): String = when (pattern) {
    TestSourcePattern.WALK_71 -> stringResource(R.string.dev_hrir_pattern_walk)
    TestSourcePattern.ORBIT_360 -> stringResource(R.string.dev_hrir_pattern_orbit)
    TestSourcePattern.STEREO_CHORD -> stringResource(R.string.dev_hrir_pattern_stereo)
    TestSourcePattern.PING_ONLY -> stringResource(R.string.dev_hrir_pattern_ping)
    TestSourcePattern.MOVING_OBJECT -> stringResource(R.string.dev_hrir_pattern_moving_object)
}

@Composable
private fun trajectoryLabel(trajectory: ObjectTrajectory): String = when (trajectory) {
    ObjectTrajectory.MANUAL_DRAG -> stringResource(R.string.dev_hrir_3d_trajectory_drag)
    ObjectTrajectory.ORBIT_360 -> stringResource(R.string.dev_hrir_3d_trajectory_orbit)
    ObjectTrajectory.FIGURE_8 -> stringResource(R.string.dev_hrir_3d_trajectory_figure_eight)
    ObjectTrajectory.FRONT_TO_BACK -> stringResource(R.string.dev_hrir_3d_trajectory_front_back)
    ObjectTrajectory.DIAGONAL_SWEEP -> stringResource(R.string.dev_hrir_3d_trajectory_diagonal)
}
