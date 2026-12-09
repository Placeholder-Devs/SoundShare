package com.example.soundshare.ui.binaural

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.binaural.room3d.Room3DFullscreenOverlay
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InlineBanner
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.state.BannerTone
import com.example.soundshare.ui.state.InlineBannerModel
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

/**
 * Stateless callback contract decoupling [BinauralScreen], [BinauralSettingsSheet], and
 * [Room3DFullscreenOverlay] from controller/service implementations.
 */
@Immutable
data class BinauralUiCallbacks(
    val onBack: () -> Unit = {},
    val onOpen3DRoom: () -> Unit = {},
    val onClose3DRoom: () -> Unit = {},
    val onOpenSettings: () -> Unit = {},
    val onCloseSettings: () -> Unit = {},
    val onRefreshHeadphoneStatus: () -> Unit = {},
    val onDismissError: () -> Unit = {},
    val onSelectPreset: (String) -> Unit = {},
    val onCyclePreset: () -> Unit = {},
    val onToggleDryWet: () -> Unit = {},
    val onToggleMuteBed: () -> Unit = {},
    val onPickAudioFile: (uriString: String, displayName: String?) -> Unit = { _, _ -> },
    val onClearAudioFile: () -> Unit = {},
    val onSpeakerTap: (Speaker71) -> Unit = {},
    val onSpeakerLongPress: (Speaker71) -> Unit = {},
    val onResetSoloMute: () -> Unit = {},
    val onManualObjectPositionChange: (Float, Float) -> Unit = { _, _ -> },
    val onChannelGainChange: (Speaker71, Float) -> Unit = { _, _ -> },
    val onToggleSpeakerMute: (Speaker71) -> Unit = {},
    val onToggleSpeakerSolo: (Speaker71) -> Unit = {},
    val onTriggerSpeakerPing: (Speaker71) -> Unit = {},
    val onApplyMixerPreset: (MixerQuickPreset) -> Unit = {},
    val onSelectSpatialMode: (SpatialMode) -> Unit = {},
    val onHeadroomChange: (Float) -> Unit = {},
    val onLfeGainChange: (Float) -> Unit = {},
    val onBassBoostChange: (Float) -> Unit = {},
    val onSetSurround51Mapping: (Surround51Mapping) -> Unit = {},
    val onSelectAtmosDecoderPreference: (AtmosDecoderPreference) -> Unit = {},
    val onSelectAudioTrack: (Int) -> Unit = {},
    val onToggleLooping: () -> Unit = {},
    val onImportHrirWav: (uriString: String, displayName: String?) -> Unit = { _, _ -> },
    val onDeletePreset: (String) -> Unit = {},
    val onRunSelfCheck: () -> Unit = {},
    val onSelectPattern: (TestSourcePattern) -> Unit = {},
    val onSelectObjectTrajectory: (ObjectTrajectory) -> Unit = {},
    val onObjectSpeedChange: (Float) -> Unit = {},
    val onSelectObjectTone: (Int) -> Unit = {},
    val onToggleTapMode: () -> Unit = {},
    val onTogglePlayStop: () -> Unit = {},
    val onTogglePlayPause: () -> Unit = {},
    val onSeekToMs: (Long) -> Unit = {},
    val onSelectRoomViewMode: (RoomViewMode) -> Unit = {},
    val onSelectCameraPreset: (RoomCameraPreset) -> Unit = {},
    val onResetCamera: () -> Unit = {},
    val onUpdateHudOptions: (Room3DHudOptions) -> Unit = {},
)

private val AUDIO_PICKER_MIME_TYPES = arrayOf(
    "audio/*",
    "video/mp4",
    "audio/mp4",
    "audio/x-m4a",
    "video/x-matroska",
    "audio/x-matroska",
    "application/octet-stream",
)

/**
 * Clean main Spatial 7.1 / Atmos feature screen. Keeps only the 2D Spatial Room card,
 * HRIR profile chips, Wet/Dry & Mute Bed pills, and a single "Pick Audio / Atmos Song" CTA,
 * leaving bottom space for SoundShare's shared `FloatingGlassMediaBar`.
 */
@Composable
fun BinauralScreen(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootBottomBar = LocalHasRootMediaBar.current

    val audioFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = resolvePickerDisplayName(context, uri)
            callbacks.onPickAudioFile(uri.toString(), name)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .then(if (hasRootBackdrop) Modifier else Modifier.background(colors.bgCanvas))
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
        BinauralTopBar(
            onBack = callbacks.onBack,
            onOpen3DRoom = callbacks.onOpen3DRoom,
            onOpenSettings = callbacks.onOpenSettings,
            containerColor = if (hasRootBackdrop) Color.Transparent else colors.bgCanvas,
        )

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
            verticalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            if (!state.isNativeEngineAvailable) {
                InlineBanner(
                    banner = InlineBannerModel(
                        message = stringResource(R.string.binaural_engine_unavailable_title),
                        detail = stringResource(R.string.binaural_engine_unavailable_detail),
                        tone = BannerTone.INFO,
                    ),
                )
            }

            if (!state.headphoneConnected && state.isPlaying) {
                InlineBanner(
                    banner = InlineBannerModel(
                        message = stringResource(R.string.binaural_headphone_advisory_title),
                        detail = stringResource(R.string.binaural_headphone_advisory_detail),
                        tone = BannerTone.WARNING,
                        actionLabel = stringResource(R.string.binaural_headphone_recheck),
                    ),
                    onAction = callbacks.onRefreshHeadphoneStatus,
                )
            }

            if (!state.errorMessage.isNullOrBlank()) {
                InlineBanner(
                    banner = InlineBannerModel(
                        message = state.errorMessage,
                        tone = BannerTone.ERROR,
                        dismissible = true,
                    ),
                    onDismiss = callbacks.onDismissError,
                )
            }

            BinauralSpeakerMapCanvas(
                state = state,
                onOpen3DRoom = callbacks.onOpen3DRoom,
                onOpenSettings = callbacks.onOpenSettings,
                onSpeakerTap = callbacks.onSpeakerTap,
                onSpeakerLongPress = callbacks.onSpeakerLongPress,
                onObjectPositionChange = callbacks.onManualObjectPositionChange,
                onResetSoloMute = callbacks.onResetSoloMute,
            )

            QuickSpatialControlStrip(
                state = state,
                onSelectPreset = callbacks.onSelectPreset,
                onToggleDryWet = callbacks.onToggleDryWet,
                onToggleMuteBed = callbacks.onToggleMuteBed,
            )

            PrimaryActionButton(
                label = stringResource(
                    if (state.isLoadingSong) R.string.binaural_loading_song else R.string.binaural_pick_song_cta,
                ),
                icon = Icons.Rounded.AudioFile,
                busy = state.isLoadingSong,
                enabled = !state.isLoadingSong,
                onClick = { audioFileLauncher.launch(AUDIO_PICKER_MIME_TYPES) },
            )

            // Reserve comfortable bottom clearance for FloatingGlassMediaBar
            Spacer(modifier = Modifier.height(96.dp))
        }
    }

    if (state.isSettingsOpen) {
        BinauralSettingsSheet(
            state = state,
            callbacks = callbacks,
            onDismiss = callbacks.onCloseSettings,
        )
    }

    if (state.is3DRoomOpen) {
        Room3DFullscreenOverlay(
            state = state,
            callbacks = callbacks,
            onDismiss = callbacks.onClose3DRoom,
        )
    }
}

@Composable
private fun BinauralTopBar(
    onBack: () -> Unit,
    onOpen3DRoom: () -> Unit,
    onOpenSettings: () -> Unit,
    containerColor: Color,
) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(containerColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = stringResource(R.string.cd_back),
                    tint = colors.inkPrimary,
                )
            }

            Text(
                text = stringResource(R.string.binaural_screen_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
            )

            IconButton(
                onClick = onOpen3DRoom,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.ViewInAr,
                    contentDescription = stringResource(R.string.binaural_cd_open_3d_room),
                    tint = colors.inkPrimary,
                )
            }

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Settings,
                    contentDescription = stringResource(R.string.binaural_cd_open_settings),
                    tint = colors.inkPrimary,
                )
            }
        }
        HairlineDivider()
    }
}

@Composable
private fun QuickSpatialControlStrip(
    state: BinauralUiState,
    onSelectPreset: (String) -> Unit,
    onToggleDryWet: () -> Unit,
    onToggleMuteBed: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.binaural_presets_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )

        Spacer(modifier = Modifier.height(spacing.sm))

        if (state.presets.isEmpty()) {
            Text(
                text = stringResource(R.string.binaural_presets_empty),
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkMuted,
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.presets.forEach { preset ->
                    val isSelected = preset.id == state.selectedPresetId
                    val label = friendlyPresetLabel(preset)
                    Surface(
                        shape = SoundShareCorners.chip,
                        color = if (isSelected) colors.toneHighlight else colors.bgRecessed,
                        border = BorderStroke(
                            width = spacing.hairline,
                            color = if (isSelected) colors.inkPrimary else colors.border,
                        ),
                        modifier = Modifier
                            .heightIn(min = 38.dp)
                            .clip(SoundShareCorners.chip)
                            .semantics { selected = isSelected }
                            .clickable(role = Role.Tab) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                onSelectPreset(preset.id)
                            },
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (isSelected) {
                                Box(
                                    modifier = Modifier
                                        .size(6.dp)
                                        .clip(CircleShape)
                                        .background(colors.ledSuccess),
                                )
                            }
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = if (isSelected) colors.inkPeak else colors.inkSecondary,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        // Balanced 2-pill Action Row: Wet / Dry + Mute Bed
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isDry = state.params.bypass
            val wetDryCd = stringResource(R.string.binaural_wet_dry_cd)
            Surface(
                shape = SoundShareCorners.pill,
                color = if (isDry) colors.bgRecessed else colors.toneHighlight,
                border = BorderStroke(
                    width = 1.dp,
                    color = if (isDry) colors.ledWarning else colors.ledSuccess,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = spacing.minTouchTarget)
                    .clip(SoundShareCorners.pill)
                    .semantics {
                        selected = !isDry
                        contentDescription = wetDryCd
                    }
                    .clickable(role = Role.Switch) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onToggleDryWet()
                    },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (isDry) colors.ledWarning else colors.ledSuccess),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (isDry) R.string.binaural_wet_dry_dry else R.string.binaural_wet_dry_wet,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPeak,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val canMute = state.canMuteBed
            val isBedMuted = state.muteBedChannels && canMute
            val muteBedCd = stringResource(R.string.binaural_mute_bed_cd)
            Surface(
                shape = SoundShareCorners.pill,
                color = when {
                    !canMute -> colors.bgRecessed
                    isBedMuted -> colors.toneHighlight
                    else -> colors.bgElevated
                },
                border = BorderStroke(
                    width = 1.dp,
                    color = when {
                        !canMute -> colors.border.copy(alpha = 0.45f)
                        isBedMuted -> colors.ledSuccess
                        else -> colors.border
                    },
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = spacing.minTouchTarget)
                    .clip(SoundShareCorners.pill)
                    .semantics {
                        selected = isBedMuted
                        contentDescription = muteBedCd
                    }
                    .clickable(enabled = canMute, role = Role.Switch) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onToggleMuteBed()
                    },
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(
                                    when {
                                        !canMute -> colors.inkMuted.copy(alpha = 0.45f)
                                        isBedMuted -> colors.ledSuccess
                                        else -> colors.inkMuted
                                    },
                                ),
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        Text(
                            text = stringResource(
                                if (isBedMuted) R.string.binaural_mute_bed_active else R.string.binaural_mute_bed_label,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            color = if (canMute) colors.inkPeak else colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!canMute) {
                        Text(
                            text = stringResource(R.string.binaural_mute_bed_atmos_only),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun friendlyPresetLabel(preset: HrirPresetInfo): String = when {
    preset.id.contains("atmos", ignoreCase = true) ||
        preset.name.contains("atmos", ignoreCase = true) -> stringResource(R.string.binaural_preset_atmos_short)
    preset.id.contains("dts", ignoreCase = true) ||
        preset.name.contains("dts", ignoreCase = true) -> stringResource(R.string.binaural_preset_dts_short)
    preset.id.contains("oal", ignoreCase = true) ||
        preset.name.contains("openal", ignoreCase = true) -> stringResource(R.string.binaural_preset_oal_short)
    else -> preset.name
}

private fun resolvePickerDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else {
                null
            }
        }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')
}

@Preview(showBackground = true)
@Composable
private fun BinauralScreenDarkPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.DARK) {
        BinauralScreen(
            state = sampleBinauralUiState(),
            callbacks = BinauralUiCallbacks(),
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun BinauralScreenLightPreview() {
    SoundShareTheme(themeMode = SoundShareThemeMode.LIGHT) {
        BinauralScreen(
            state = sampleBinauralUiState(),
            callbacks = BinauralUiCallbacks(),
        )
    }
}

private fun sampleBinauralUiState(): BinauralUiState = BinauralUiState(
    isNativeEngineAvailable = true,
    headphoneConnected = true,
    isPlaying = true,
    canMuteBed = true,
    muteBedChannels = false,
    isAtmosStream = true,
    presets = listOf(
        HrirPresetInfo(
            id = "hrir_atmos",
            name = "Dolby Atmos",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 512,
            isBundled = true,
        ),
        HrirPresetInfo(
            id = "hrir_dts_spacious_earbuds",
            name = "DTS Spacious Earbuds",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 512,
            isBundled = true,
        ),
        HrirPresetInfo(
            id = "hrir_oal_dflt",
            name = "OpenAL Soft",
            sampleRate = 48_000,
            originalSampleRate = 48_000,
            layout = HrirChannelLayout.HESUVI_14CH,
            impulseLength = 256,
            isBundled = true,
        ),
    ),
    selectedPresetId = "hrir_atmos",
    activePresetName = "Dolby Atmos",
    telemetry = BinauralTelemetry(
        activeSpeakerMask = Speaker71.FL.maskBit or Speaker71.FR.maskBit,
        roomSnapshot = AcousticRoomSnapshot(
            trackingSource = ObjectTrackingSource.REAL_ATMOS_OAMD,
            atmosObjects = listOf(
                AtmosObjectState(
                    objectId = 1,
                    x = 0.28f,
                    y = 0.35f,
                    z = 0.45f,
                    size = 0.25f,
                    gainDb = -6f,
                    active = true,
                ),
            ),
            atmosTotalObjectCount = 1,
            lfePulseLevel = 0.45f,
        ),
    ),
)
