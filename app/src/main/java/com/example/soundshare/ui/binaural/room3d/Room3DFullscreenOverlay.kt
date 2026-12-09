package com.example.soundshare.ui.binaural.room3d

import android.view.HapticFeedbackConstants
import android.view.View
import android.view.Window
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.example.soundshare.ui.binaural.AtmosElementLegend
import com.example.soundshare.ui.binaural.BinauralUiCallbacks
import com.example.soundshare.ui.binaural.BinauralUiState
import com.example.soundshare.ui.binaural.ObjectTrackingSource
import com.example.soundshare.ui.binaural.ObjectTrajectory
import com.example.soundshare.ui.binaural.Room3DHudOptions
import com.example.soundshare.ui.binaural.RoomCameraPreset
import com.example.soundshare.ui.binaural.RoomViewMode
import com.example.soundshare.ui.binaural.TestSourcePattern
import com.example.soundshare.ui.binaural.atmosElementCounts
import com.example.soundshare.ui.binaural.visibleAtmosElements
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Full-screen edge-to-edge 3D Spatial Room Visualizer overlay with immersive system bars,
 * Preset / Wet-Dry / Mute Bed HUD pills, tap-to-toggle cinema mode, camera & overlay popover,
 * and slim docked transport bar.
 */
@Composable
fun Room3DFullscreenOverlay(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
    onDismiss: () -> Unit = callbacks.onClose3DRoom,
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
                callbacks = callbacks,
                onDismiss = onDismiss,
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
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
    onDismiss: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val selectedPreset = remember(state.presets, state.selectedPresetId) {
        state.presets.firstOrNull { it.id == state.selectedPresetId }
    }
    val dims = remember(state.roomDimensions, selectedPreset) {
        if (state.roomDimensions.widthM > 0f && state.roomDimensions.depthM > 0f) {
            // Keep studio-proportioned room for crisp 3D spatial legibility
            RoomDimensionPresets.forPreset(selectedPreset)
        } else {
            RoomDimensionPresets.STUDIO
        }
    }

    var localCameraResetToken by remember { mutableIntStateOf(0) }
    var hudPanelExpanded by remember { mutableStateOf(false) }
    var cinemaMode by remember { mutableStateOf(false) }

    val isInteractiveDragEnabled = !state.isFileSourceActive &&
        state.activePattern == TestSourcePattern.MOVING_OBJECT &&
        state.movingObjectTrajectory == ObjectTrajectory.MANUAL_DRAG
    val effectiveDragObjectMode = isInteractiveDragEnabled && state.room3DHudOptions.dragObjectMode

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bgRecessed),
    ) {
        Room3DCanvas(
            dims = dims,
            cameraPreset = state.room3DCameraPreset,
            cameraResetToken = state.room3DCameraResetToken + localCameraResetToken,
            hudOptions = state.room3DHudOptions,
            roomViewMode = state.roomViewMode,
            channelRmsDb = state.telemetry.channelRmsDb,
            mutedSpeakers = state.params.mixer.muted,
            soloSpeaker = state.params.mixer.solo,
            activeSpeakerMask = state.telemetry.activeSpeakerMask,
            muteBedActive = state.muteBedChannels || state.telemetry.muteBedActive,
            roomSnapshot = state.telemetry.roomSnapshot,
            trackedObject = state.telemetry.trackedObject,
            manualObjectPoint = state.manualObjectPoint,
            isPlaying = state.isPlaying && !state.isPaused,
            isInteractiveDragEnabled = isInteractiveDragEnabled,
            dragObjectMode = effectiveDragObjectMode,
            onManualObjectPositionChange = callbacks.onManualObjectPositionChange,
            onSpeakerTap = callbacks.onSpeakerTap,
            onBackgroundTap = {
                if (hudPanelExpanded) {
                    hudPanelExpanded = false
                } else {
                    cinemaMode = !cinemaMode
                }
            },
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
            val popoverMaxHeight = (maxHeight - if (isCompactHeight) 140.dp else 190.dp)
                .coerceAtLeast(150.dp)

            AnimatedVisibility(
                visible = !cinemaMode,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    TopLeftHudPills(
                        state = state,
                        onCyclePreset = callbacks.onCyclePreset,
                        onToggleDryWet = callbacks.onToggleDryWet,
                        onToggleMuteBed = callbacks.onToggleMuteBed,
                        modifier = Modifier.weight(1f, fill = false),
                    )

                    Spacer(modifier = Modifier.width(8.dp))

                    TopRightControlsColumn(
                        isInteractiveDragEnabled = isInteractiveDragEnabled,
                        dragObjectMode = effectiveDragObjectMode,
                        hudPanelExpanded = hudPanelExpanded,
                        cameraPreset = state.room3DCameraPreset,
                        hudOptions = state.room3DHudOptions,
                        popoverMaxHeight = popoverMaxHeight,
                        onToggleHudPanel = { hudPanelExpanded = !hudPanelExpanded },
                        onDismiss = onDismiss,
                        onToggleDragObjectMode = {
                            callbacks.onUpdateHudOptions(
                                state.room3DHudOptions.copy(
                                    dragObjectMode = !state.room3DHudOptions.dragObjectMode,
                                ),
                            )
                        },
                        onSelectCameraPreset = { preset ->
                            callbacks.onSelectCameraPreset(preset)
                            localCameraResetToken++
                        },
                        onResetCamera = {
                            callbacks.onResetCamera()
                            localCameraResetToken++
                        },
                        onUpdateHudOptions = callbacks.onUpdateHudOptions,
                    )
                }
            }

            AnimatedVisibility(
                visible = !cinemaMode,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.BottomCenter),
            ) {
                BottomDockedTransportBar(
                    state = state,
                    isWideWidth = isWideWidth,
                    isCompactHeight = isCompactHeight,
                    onTogglePlayStop = callbacks.onTogglePlayStop,
                    onTogglePlayPause = callbacks.onTogglePlayPause,
                    onSeekToMs = callbacks.onSeekToMs,
                    onHeadroomChange = callbacks.onHeadroomChange,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopLeftHudPills(
    state: BinauralUiState,
    onCyclePreset: () -> Unit,
    onToggleDryWet: () -> Unit,
    onToggleMuteBed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val fallbackName = stringResource(R.string.binaural_3d_preset_fallback)
    val presetName = shortPresetLabel(state, fallbackName)
    val presetCd = stringResource(R.string.binaural_3d_preset_cycle_cd)
    val abCd = stringResource(R.string.binaural_wet_dry_cd)
    val muteBedCd = stringResource(R.string.binaural_mute_bed_cd)

    val snapshot = state.telemetry.roomSnapshot
    val muteBedActive = state.muteBedChannels || state.telemetry.muteBedActive
    val isRealAtmos = snapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD &&
        snapshot.atmosObjects.visibleAtmosElements(muteBedActive).isNotEmpty()
    val isMovingObj = !isRealAtmos && !state.isFileSourceActive &&
        state.activePattern == TestSourcePattern.MOVING_OBJECT
    val statusLedColor = when {
        isRealAtmos -> colors.ledSuccess
        isMovingObj -> colors.ledWarning
        else -> colors.inkMuted
    }

    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 1. Preset pill
        Surface(
            shape = SoundShareCorners.pill,
            color = colors.bgSurface.copy(alpha = 0.86f),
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

        // 2. Wet / Dry A/B pill
        val isDry = state.params.bypass
        Surface(
            shape = SoundShareCorners.pill,
            color = if (isDry) {
                colors.bgRecessed.copy(alpha = 0.88f)
            } else {
                colors.toneHighlight.copy(alpha = 0.88f)
            },
            border = BorderStroke(
                width = 1.dp,
                color = if (isDry) colors.ledWarning.copy(alpha = 0.78f) else colors.ledSuccess.copy(alpha = 0.78f),
            ),
            modifier = Modifier
                .clip(SoundShareCorners.pill)
                .clickable(role = Role.Button) {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onToggleDryWet()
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
                        .background(if (isDry) colors.ledWarning else colors.ledSuccess),
                )
                Text(
                    text = stringResource(
                        if (isDry) R.string.binaural_3d_dry_label else R.string.binaural_3d_wet_label,
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inkPeak,
                    maxLines = 1,
                )
            }
        }

        // 3. Mute Bed pill (shown when state.canMuteBed == true)
        if (state.canMuteBed) {
            val isMuted = state.muteBedChannels
            Surface(
                shape = SoundShareCorners.pill,
                color = if (isMuted) {
                    colors.toneHighlight.copy(alpha = 0.90f)
                } else {
                    colors.bgSurface.copy(alpha = 0.86f)
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isMuted) colors.ledSuccess.copy(alpha = 0.80f) else colors.border.copy(alpha = 0.72f),
                ),
                modifier = Modifier
                    .clip(SoundShareCorners.pill)
                    .clickable(role = Role.Switch) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onToggleMuteBed()
                    }
                    .semantics {
                        selected = isMuted
                        contentDescription = muteBedCd
                    },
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
                            .background(if (isMuted) colors.ledSuccess else colors.inkMuted),
                    )
                    Text(
                        text = stringResource(R.string.binaural_3d_mute_bed),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (isMuted) colors.inkPeak else colors.inkPrimary,
                        maxLines = 1,
                    )
                }
            }
        }

        // 4. Dolby element legend: moving objects, static objects, bed elements.
        if (snapshot.trackingSource == ObjectTrackingSource.REAL_ATMOS_OAMD && snapshot.atmosObjects.isNotEmpty()) {
            AtmosElementLegend(
                counts = snapshot.atmosObjects.atmosElementCounts(),
                muteBedActive = muteBedActive,
                colors = colors,
            )
        }
    }
}

@Composable
private fun TopRightControlsColumn(
    isInteractiveDragEnabled: Boolean,
    dragObjectMode: Boolean,
    hudPanelExpanded: Boolean,
    cameraPreset: RoomCameraPreset,
    hudOptions: Room3DHudOptions,
    popoverMaxHeight: Dp,
    onToggleHudPanel: () -> Unit,
    onDismiss: () -> Unit,
    onToggleDragObjectMode: () -> Unit,
    onSelectCameraPreset: (RoomCameraPreset) -> Unit,
    onResetCamera: () -> Unit,
    onUpdateHudOptions: (Room3DHudOptions) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val hudCd = stringResource(R.string.binaural_3d_hud_cd)
    val exitCd = stringResource(R.string.binaural_3d_exit_cd)
    val modeCd = stringResource(R.string.binaural_3d_mode_toggle_cd)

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
                                if (dragObjectMode) R.string.binaural_3d_steer_short else R.string.binaural_3d_orbit_short,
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
                        text = stringResource(R.string.binaural_3d_hud_btn),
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
                        text = stringResource(R.string.binaural_3d_exit),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onPrimaryFill,
                        maxLines = 1,
                    )
                }
            }
        }

        AnimatedVisibility(visible = hudPanelExpanded) {
            HudAndCameraPopover(
                cameraPreset = cameraPreset,
                hudOptions = hudOptions,
                maxHeight = popoverMaxHeight,
                onSelectCameraPreset = onSelectCameraPreset,
                onResetCamera = onResetCamera,
                onUpdateHudOptions = onUpdateHudOptions,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HudAndCameraPopover(
    cameraPreset: RoomCameraPreset,
    hudOptions: Room3DHudOptions,
    maxHeight: Dp,
    onSelectCameraPreset: (RoomCameraPreset) -> Unit,
    onResetCamera: () -> Unit,
    onUpdateHudOptions: (Room3DHudOptions) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors

    Surface(
        shape = SoundShareCorners.surface,
        color = colors.bgSurface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, colors.border),
        modifier = Modifier
            .widthIn(min = 236.dp, max = 288.dp)
            .heightIn(max = maxHeight),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.binaural_3d_camera_section),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.inkSecondary,
                )
                OverlayOptionChip(
                    label = stringResource(R.string.binaural_3d_reset_view),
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
                text = stringResource(R.string.binaural_3d_hud_section),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OverlayOptionChip(
                    label = stringResource(R.string.binaural_hud_trails_toggle),
                    selected = hudOptions.showTrails,
                    onClick = {
                        onUpdateHudOptions(hudOptions.copy(showTrails = !hudOptions.showTrails))
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.binaural_hud_labels_toggle),
                    selected = hudOptions.showSpeakerOverlays,
                    onClick = {
                        onUpdateHudOptions(hudOptions.copy(showSpeakerOverlays = !hudOptions.showSpeakerOverlays))
                    },
                )
                OverlayOptionChip(
                    label = stringResource(R.string.binaural_hud_stems_toggle),
                    selected = hudOptions.showHeightStems,
                    onClick = {
                        onUpdateHudOptions(hudOptions.copy(showHeightStems = !hudOptions.showHeightStems))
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
    icon: ImageVector? = null,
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
    state: BinauralUiState,
    isWideWidth: Boolean,
    isCompactHeight: Boolean,
    onTogglePlayStop: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekToMs: (Long) -> Unit,
    onHeadroomChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val hasSong = state.isFileSourceActive || state.loadedSong != null
    val isActivelyPlaying = state.isPlaying && !state.isPaused
    var headroomPopoverExpanded by remember { mutableStateOf(false) }
    val headroomCd = stringResource(R.string.binaural_3d_headroom_cd)
    val playPauseCd = stringResource(
        if (isActivelyPlaying) R.string.binaural_3d_pause_cd else R.string.binaural_3d_play_cd,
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.binaural_headroom_label),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkSecondary,
                            maxLines = 1,
                        )
                        Slider(
                            value = state.params.headroomDb.coerceIn(-18f, 6f),
                            onValueChange = onHeadroomChange,
                            valueRange = -18f..6f,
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
                            text = stringResource(R.string.binaural_3d_headroom_fmt, state.params.headroomDb),
                            style = SoundShareThemeTokens.tabular.statSm.copy(fontSize = 11.sp),
                            color = colors.inkPeak,
                            maxLines = 1,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                    ) {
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
                                    text = stringResource(R.string.binaural_3d_stop_label),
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
                            if (isActivelyPlaying || state.isPaused) {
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
                    Surface(
                        shape = SoundShareCorners.pill,
                        color = colors.bgElevated,
                        border = BorderStroke(1.dp, colors.border),
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            text = patternLabel(state.activePattern),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }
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
    state: BinauralUiState,
    isWideWidth: Boolean,
    onSeekToMs: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val songTitle = state.loadedSong?.title?.takeIf { it.isNotBlank() }
        ?: state.loadedSong?.displayName?.takeIf { it.isNotBlank() }
        ?: state.sharedMedia.title.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.binaural_3d_untitled_song)

    val totalMs = (state.loadedSong?.durationMs?.takeIf { it > 0L } ?: state.durationMs)
        .coerceAtLeast(0L)
    val posMs = if (totalMs > 0L) {
        state.positionMs.coerceIn(0L, totalMs)
    } else {
        state.positionMs.coerceAtLeast(0L)
    }
    val sliderMax = totalMs.coerceAtLeast(1L).toFloat()
    val seekCd = stringResource(R.string.binaural_3d_seek_cd)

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
                        if (totalMs > 0L) formatMmSs(totalMs) else stringResource(R.string.binaural_3d_time_unknown)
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

private fun shortPresetLabel(state: BinauralUiState, fallback: String): String {
    val raw = state.presets.firstOrNull { it.id == state.selectedPresetId }?.name
        ?: state.activePresetName.takeIf { it.isNotBlank() }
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
    return stringResource(R.string.binaural_3d_time_fmt, mins, secs)
}

@Composable
private fun cameraPresetLabel(preset: RoomCameraPreset): String = when (preset) {
    RoomCameraPreset.THEATER_REAR -> stringResource(R.string.binaural_cam_theater)
    RoomCameraPreset.TOP_DOWN -> stringResource(R.string.binaural_cam_top)
    RoomCameraPreset.SIDE_STAGE -> stringResource(R.string.binaural_cam_side)
    RoomCameraPreset.FRONT_HERO -> stringResource(R.string.binaural_cam_hero)
}

@Composable
private fun patternLabel(pattern: TestSourcePattern): String = when (pattern) {
    TestSourcePattern.WALK_71 -> stringResource(R.string.binaural_pattern_walk)
    TestSourcePattern.ORBIT_360 -> stringResource(R.string.binaural_pattern_orbit)
    TestSourcePattern.STEREO_CHORD -> stringResource(R.string.binaural_pattern_stereo)
    TestSourcePattern.PING_ONLY -> stringResource(R.string.binaural_pattern_ping)
    TestSourcePattern.MOVING_OBJECT -> stringResource(R.string.binaural_pattern_moving_object)
}
