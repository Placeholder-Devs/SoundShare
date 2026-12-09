package com.example.soundshare.ui.binaural

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InsetWell
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.math.abs

private val MIXER_SPEAKER_ORDER: List<Speaker71> = listOf(
    Speaker71.FL,
    Speaker71.FC,
    Speaker71.FR,
    Speaker71.SL,
    Speaker71.SR,
    Speaker71.BL,
    Speaker71.BR,
    Speaker71.LFE,
)

private val SURROUND_PRESET_SET = setOf(Speaker71.SL, Speaker71.SR, Speaker71.BL, Speaker71.BR)
private val FRONT_PRESET_MUTED = setOf(Speaker71.SL, Speaker71.SR, Speaker71.BL, Speaker71.BR, Speaker71.LFE)
private val REAR_PRESET_MUTED = setOf(
    Speaker71.FL,
    Speaker71.FC,
    Speaker71.FR,
    Speaker71.SL,
    Speaker71.SR,
    Speaker71.LFE,
)

private const val HEADROOM_MIN_DB = -18f
private const val HEADROOM_MAX_DB = 6f
private const val LFE_MIN_DB = -12f
private const val LFE_MAX_DB = 6f
private const val BASS_BOOST_MIN_DB = 0f
private const val BASS_BOOST_MAX_DB = 12f
private const val MIXER_METER_FLOOR_DB = -60f

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BinauralSettingsSheet(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
    onDismiss: () -> Unit = callbacks.onCloseSettings,
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current

    val wavImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            val name = resolveSheetDisplayName(context, uri)
            callbacks.onImportHrirWav(uri.toString(), name)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SoundShareCorners.sheet,
        containerColor = colors.bgSurface,
        contentColor = colors.inkPrimary,
    ) {
        BinauralSettingsSheetContent(
            state = state,
            callbacks = callbacks,
            onImportWavClick = {
                wavImportLauncher.launch(arrayOf("audio/wav", "audio/x-wav", "audio/*"))
            },
            onDismiss = onDismiss,
        )
    }
}

@Composable
fun BinauralSettingsSheetContent(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
    onImportWavClick: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = spacing.pageMargin, vertical = spacing.xs),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.binaural_settings_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
            )
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.binaural_settings_done),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkPrimary,
                )
            }
        }

        HairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
            verticalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            ChannelMixerSection(
                mixer = state.params.mixer,
                channelRmsDb = state.telemetry.channelRmsDb,
                onChannelGainChange = callbacks.onChannelGainChange,
                onToggleMute = callbacks.onToggleSpeakerMute,
                onToggleSolo = callbacks.onToggleSpeakerSolo,
                onTriggerPing = callbacks.onTriggerSpeakerPing,
                onApplyMixerPreset = callbacks.onApplyMixerPreset,
                onResetSoloMute = callbacks.onResetSoloMute,
            )

            AudioAndMappingSection(
                state = state,
                callbacks = callbacks,
            )

            HrirProfilesAndSelfCheckSection(
                presets = state.presets,
                selectedPresetId = state.selectedPresetId,
                isLoadingPack = state.isLoadingPack,
                selfCheckReport = state.selfCheckReport,
                onSelectPreset = callbacks.onSelectPreset,
                onImportWavClick = onImportWavClick,
                onDeletePreset = callbacks.onDeletePreset,
                onRunSelfCheck = callbacks.onRunSelfCheck,
            )

            TestSignalsSection(
                state = state,
                callbacks = callbacks,
            )

            Room3DAndEngineInfoSection(
                state = state,
                callbacks = callbacks,
            )

            Spacer(modifier = Modifier.height(spacing.sm))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChannelMixerSection(
    mixer: ChannelMixerState,
    channelRmsDb: FloatArray,
    onChannelGainChange: (Speaker71, Float) -> Unit,
    onToggleMute: (Speaker71) -> Unit,
    onToggleSolo: (Speaker71) -> Unit,
    onTriggerPing: (Speaker71) -> Unit,
    onApplyMixerPreset: (MixerQuickPreset) -> Unit,
    onResetSoloMute: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    val summaryText = when {
        mixer.solo != null -> stringResource(R.string.binaural_mixer_summary_solo_fmt, mixer.solo.label)
        mixer.muted.isNotEmpty() -> stringResource(R.string.binaural_mixer_summary_muted_fmt, mixer.muted.size)
        else -> stringResource(R.string.binaural_mixer_summary_flat)
    }

    val isFlat = MIXER_SPEAKER_ORDER.all { abs(mixer.gainDbFor(it)) < 0.1f }
    val isSurroundsPlus6 = MIXER_SPEAKER_ORDER.all { speaker ->
        val expected = if (speaker in SURROUND_PRESET_SET) 6f else 0f
        abs(mixer.gainDbFor(speaker) - expected) < 0.1f
    }
    val isFrontsOnly = mixer.solo == null && mixer.muted == FRONT_PRESET_MUTED
    val isRearsOnly = mixer.solo == null && mixer.muted == REAR_PRESET_MUTED
    val hasAnySoloOrMute = mixer.solo != null || mixer.muted.isNotEmpty()

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.binaural_mixer_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = summaryText,
                style = SoundShareThemeTokens.tabular.statSm,
                color = when {
                    mixer.solo != null -> colors.ledWarning
                    mixer.muted.isNotEmpty() -> colors.ledError
                    else -> colors.inkSecondary
                },
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(10.dp))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            SheetChip(
                label = stringResource(R.string.binaural_mixer_preset_flat),
                selected = isFlat,
                onClick = { onApplyMixerPreset(MixerQuickPreset.FLAT) },
            )
            SheetChip(
                label = stringResource(R.string.binaural_mixer_preset_surrounds_plus6),
                selected = isSurroundsPlus6,
                onClick = { onApplyMixerPreset(MixerQuickPreset.SURROUNDS_PLUS_6) },
            )
            SheetChip(
                label = stringResource(R.string.binaural_mixer_preset_fronts),
                selected = isFrontsOnly,
                onClick = { onApplyMixerPreset(MixerQuickPreset.FRONTS) },
            )
            SheetChip(
                label = stringResource(R.string.binaural_mixer_preset_rears),
                selected = isRearsOnly,
                onClick = { onApplyMixerPreset(MixerQuickPreset.REARS) },
            )
            SheetChip(
                label = stringResource(R.string.binaural_mixer_preset_unmute_all),
                selected = !hasAnySoloOrMute,
                onClick = onResetSoloMute,
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            InsetWell {
                Column(modifier = Modifier.fillMaxWidth()) {
                    MIXER_SPEAKER_ORDER.forEachIndexed { index, speaker ->
                        if (index > 0) HairlineDivider()
                        val gainDb = mixer.gainDbFor(speaker)
                        val isExplicitMute = speaker in mixer.muted
                        val isSolo = mixer.solo == speaker
                        val isEffectiveMute = isExplicitMute || (mixer.solo != null && !isSolo)
                        val rmsDb = channelRmsDb.getOrElse(speaker.channelIndex) { -96f }

                        MixerChannelRow(
                            speaker = speaker,
                            gainDb = gainDb,
                            rmsDb = rmsDb,
                            isMuted = isExplicitMute,
                            isSolo = isSolo,
                            isEffectivelyMuted = isEffectiveMute,
                            onGainChange = { nextDb -> onChannelGainChange(speaker, nextDb) },
                            onToggleMute = { onToggleMute(speaker) },
                            onToggleSolo = { onToggleSolo(speaker) },
                            onPing = { onTriggerPing(speaker) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MixerChannelRow(
    speaker: Speaker71,
    gainDb: Float,
    rmsDb: Float,
    isMuted: Boolean,
    isSolo: Boolean,
    isEffectivelyMuted: Boolean,
    onGainChange: (Float) -> Unit,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onPing: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val effectiveRms = if (isEffectivelyMuted) MIXER_METER_FLOOR_DB else rmsDb
    val targetFill = ((effectiveRms - MIXER_METER_FLOOR_DB) / -MIXER_METER_FLOOR_DB).coerceIn(0f, 1f)
    val animatedFill by animateFloatAsState(
        targetValue = targetFill,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 75),
        label = "binaural_mixer_meter_${speaker.label}",
    )

    val meterColor = when {
        isEffectivelyMuted -> colors.inkMuted
        effectiveRms > -1.0f -> colors.ledError
        effectiveRms > -6.0f -> colors.ledWarning
        effectiveRms > -54.0f -> colors.ledSuccess
        else -> colors.inkMuted
    }

    val gainCd = stringResource(R.string.binaural_mixer_gain_cd, speaker.label)
    val muteCd = stringResource(R.string.binaural_mixer_mute_cd, speaker.label)
    val soloCd = stringResource(R.string.binaural_mixer_solo_cd, speaker.label)
    val pingCd = stringResource(R.string.binaural_mixer_ping_cd, speaker.label)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = speaker.label,
                style = SoundShareThemeTokens.tabular.statMd,
                color = when {
                    isSolo -> colors.ledWarning
                    isEffectivelyMuted -> colors.inkMuted
                    else -> colors.inkPeak
                },
                modifier = Modifier.width(34.dp),
                maxLines = 1,
            )

            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(6.dp)
                    .clip(SoundShareCorners.pill)
                    .background(colors.bgRecessed),
            ) {
                if (animatedFill > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(animatedFill)
                            .clip(SoundShareCorners.pill)
                            .background(meterColor),
                    )
                }
            }

            Text(
                text = stringResource(R.string.binaural_db_value_fmt, gainDb),
                style = SoundShareThemeTokens.tabular.statSm,
                color = when {
                    isEffectivelyMuted -> colors.inkMuted
                    abs(gainDb) >= 0.1f -> colors.inkPeak
                    else -> colors.inkSecondary
                },
                textAlign = TextAlign.End,
                modifier = Modifier.width(62.dp),
                maxLines = 1,
            )

            MixerBadgeButton(
                label = stringResource(R.string.binaural_mixer_mute_short),
                active = isMuted,
                activeColor = colors.ledError,
                contentDesc = muteCd,
                onClick = onToggleMute,
            )

            MixerBadgeButton(
                label = stringResource(R.string.binaural_mixer_solo_short),
                active = isSolo,
                activeColor = colors.ledWarning,
                contentDesc = soloCd,
                onClick = onToggleSolo,
            )

            MixerPingButton(
                contentDesc = pingCd,
                onClick = onPing,
            )
        }

        Slider(
            value = gainDb,
            onValueChange = onGainChange,
            valueRange = ChannelMixerState.MIN_GAIN_DB..ChannelMixerState.MAX_GAIN_DB,
            colors = SliderDefaults.colors(
                thumbColor = if (isEffectivelyMuted) colors.inkMuted else colors.inkPeak,
                activeTrackColor = if (isEffectivelyMuted) colors.inkMuted else colors.inkPrimary,
                inactiveTrackColor = colors.bgRecessed,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(30.dp)
                .semantics { contentDescription = gainCd },
        )
    }
}

@Composable
private fun MixerBadgeButton(
    label: String,
    active: Boolean,
    activeColor: Color,
    contentDesc: String,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.chip,
        color = if (active) colors.toneHighlight else colors.bgRecessed,
        border = BorderStroke(1.dp, if (active) activeColor else colors.border),
        modifier = Modifier
            .size(width = 32.dp, height = 30.dp)
            .clip(SoundShareCorners.chip)
            .semantics {
                selected = active
                contentDescription = contentDesc
            }
            .clickable(role = Role.Switch) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (active) activeColor else colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MixerPingButton(
    contentDesc: String,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.chip,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
        modifier = Modifier
            .size(width = 32.dp, height = 30.dp)
            .clip(SoundShareCorners.chip)
            .semantics { contentDescription = contentDesc }
            .clickable(role = Role.Button) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                contentDescription = null,
                tint = colors.inkPrimary,
                modifier = Modifier.size(15.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AudioAndMappingSection(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val song = state.loadedSong

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.binaural_audio_mapping_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(10.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        Text(
            text = stringResource(R.string.binaural_spatial_mode_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        val modeOptions = listOf(
            stringResource(R.string.binaural_mode_bypass),
            stringResource(R.string.binaural_mode_virtual_stereo),
            stringResource(R.string.binaural_mode_upmix_71),
            stringResource(R.string.binaural_mode_native_71),
        )
        SegmentedOptionRow(
            options = modeOptions,
            selectedIndex = SpatialMode.entries.indexOf(state.params.mode).coerceAtLeast(0),
            onSelect = { index ->
                SpatialMode.entries.getOrNull(index)?.let(callbacks.onSelectSpatialMode)
            },
        )

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        SheetSliderRow(
            label = stringResource(R.string.binaural_headroom_label),
            value = state.params.headroomDb,
            valueRange = HEADROOM_MIN_DB..HEADROOM_MAX_DB,
            onValueChange = callbacks.onHeadroomChange,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        SheetSliderRow(
            label = stringResource(R.string.binaural_lfe_trim_label),
            value = state.params.lfeGainDb,
            valueRange = LFE_MIN_DB..LFE_MAX_DB,
            onValueChange = callbacks.onLfeGainChange,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        SheetSliderRow(
            label = stringResource(R.string.binaural_bass_boost_label),
            value = state.params.bassBoostDb,
            valueRange = BASS_BOOST_MIN_DB..BASS_BOOST_MAX_DB,
            onValueChange = callbacks.onBassBoostChange,
        )

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        Text(
            text = stringResource(R.string.binaural_mapping_51_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        val mappingOptions = listOf(
            stringResource(R.string.binaural_mapping_spread),
            stringResource(R.string.binaural_mapping_side),
            stringResource(R.string.binaural_mapping_back),
        )
        SegmentedOptionRow(
            options = mappingOptions,
            selectedIndex = Surround51Mapping.entries.indexOf(state.params.surround51Mapping).coerceAtLeast(0),
            onSelect = { index ->
                Surround51Mapping.entries.getOrNull(index)?.let(callbacks.onSetSurround51Mapping)
            },
        )

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        val activeDecoderLabel = state.activeDecoderLabel
            ?: stringResource(R.string.binaural_atmos_decoder_active_idle)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.binaural_atmos_decoder_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.binaural_atmos_decoder_active_fmt, activeDecoderLabel),
                style = SoundShareThemeTokens.tabular.statSm,
                color = if (state.activeDecoderLabel != null) colors.inkPeak else colors.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
        Spacer(modifier = Modifier.height(spacing.sm))
        AtmosDecoderSegmentedSwitch(
            selectedPreference = state.atmosDecoderPreference,
            onSelect = callbacks.onSelectAtmosDecoderPreference,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(
                when (state.atmosDecoderPreference) {
                    AtmosDecoderPreference.PHONE_DOLBY -> R.string.binaural_atmos_decoder_desc_phone_dolby
                    AtmosDecoderPreference.OPEN_JOC -> R.string.binaural_atmos_decoder_desc_open_joc
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )

        if (song != null && song.availableTracks.size > 1) {
            Spacer(modifier = Modifier.height(spacing.gap))
            HairlineDivider()
            Spacer(modifier = Modifier.height(spacing.gap))

            Text(
                text = stringResource(R.string.binaural_audio_tracks_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(spacing.sm))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                song.availableTracks.forEachIndexed { idx, track ->
                    val chLabel = when {
                        track.channelCount >= 7 -> "7.1"
                        track.channelCount in 5..6 -> "5.1"
                        track.channelCount == 2 -> "2.0"
                        track.channelCount == 1 -> "1.0"
                        else -> "${track.channelCount}ch"
                    }
                    SheetChip(
                        label = stringResource(
                            R.string.binaural_track_item_fmt,
                            idx + 1,
                            chLabel,
                            track.codecLabel,
                        ),
                        selected = track.index == song.trackIndex,
                        onClick = { callbacks.onSelectAudioTrack(track.index) },
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.sm))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Repeat,
                    contentDescription = null,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.binaural_loop_label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                )
            }
            Switch(
                checked = state.isLooping,
                onCheckedChange = { callbacks.onToggleLooping() },
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onPrimaryFill,
                    checkedTrackColor = colors.inkPrimary,
                    uncheckedThumbColor = colors.inkSecondary,
                    uncheckedTrackColor = colors.bgRecessed,
                ),
            )
        }

        if (state.isFileSourceActive || song != null) {
            Spacer(modifier = Modifier.height(spacing.sm))
            SecondaryActionButton(
                label = stringResource(R.string.binaural_clear_song),
                icon = Icons.Rounded.Close,
                onClick = callbacks.onClearAudioFile,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun AtmosDecoderSegmentedSwitch(
    selectedPreference: AtmosDecoderPreference,
    onSelect: (AtmosDecoderPreference) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    val options = listOf(
        AtmosDecoderPreference.PHONE_DOLBY to stringResource(R.string.binaural_atmos_decoder_phone_dolby),
        AtmosDecoderPreference.OPEN_JOC to stringResource(R.string.binaural_atmos_decoder_open_joc),
    )

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SoundShareCorners.pill,
        color = colors.bgRecessed,
        border = BorderStroke(spacing.hairline, colors.border),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEach { (preference, label) ->
                val isSelected = preference == selectedPreference
                Surface(
                    shape = SoundShareCorners.pill,
                    color = if (isSelected) colors.toneHighlight else colors.bgRecessed,
                    border = if (isSelected) {
                        BorderStroke(spacing.hairline, colors.inkPrimary)
                    } else {
                        null
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp)
                        .clip(SoundShareCorners.pill)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Tab) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            onSelect(preference)
                        },
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) colors.inkPeak else colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HrirProfilesAndSelfCheckSection(
    presets: List<HrirPresetInfo>,
    selectedPresetId: String?,
    isLoadingPack: Boolean,
    selfCheckReport: HrirSelfCheckReport?,
    onSelectPreset: (String) -> Unit,
    onImportWavClick: () -> Unit,
    onDeletePreset: (String) -> Unit,
    onRunSelfCheck: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.binaural_hrir_library_title),
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            SecondaryActionButton(
                label = stringResource(R.string.binaural_import_hrir_wav),
                icon = Icons.Rounded.UploadFile,
                enabled = !isLoadingPack,
                onClick = onImportWavClick,
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))

        if (presets.isNotEmpty()) {
            InsetWell {
                presets.forEachIndexed { index, preset ->
                    if (index > 0) HairlineDivider()
                    val isSelected = preset.id == selectedPresetId
                    val layoutText = when (preset.layout) {
                        HrirChannelLayout.HESUVI_14CH -> stringResource(R.string.binaural_layout_14ch)
                        HrirChannelLayout.HESUVI_7CH_SYMMETRIC -> stringResource(R.string.binaural_layout_7ch)
                        HrirChannelLayout.STEREO_2CH -> stringResource(R.string.binaural_layout_2ch)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .background(if (isSelected) colors.toneHighlight else colors.toneRaised)
                            .clickable(role = Role.RadioButton) { onSelectPreset(preset.id) }
                            .padding(
                                start = 14.dp,
                                end = if (preset.isBundled) 14.dp else 4.dp,
                                top = 10.dp,
                                bottom = 10.dp,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (isSelected) colors.inkPeak else colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = stringResource(
                                        if (preset.isBundled) R.string.binaural_preset_bundled else R.string.binaural_preset_custom,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkMuted,
                                )
                            }
                            Text(
                                text = stringResource(
                                    R.string.binaural_preset_meta_fmt,
                                    layoutText,
                                    preset.originalSampleRate,
                                    preset.impulseLength,
                                ),
                                style = SoundShareThemeTokens.tabular.statSm,
                                color = colors.inkSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!preset.isBundled) {
                            val deleteCd = stringResource(R.string.binaural_delete_preset_cd, preset.name)
                            IconButton(
                                onClick = { onDeletePreset(preset.id) },
                                modifier = Modifier
                                    .size(48.dp)
                                    .semantics { contentDescription = deleteCd },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = null,
                                    tint = colors.ledError,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(spacing.gap))
        }

        // Compact HRIR Self-Check badge
        InsetWell {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        val statusColor = when {
                            selfCheckReport == null -> colors.inkMuted
                            selfCheckReport.passed -> colors.ledSuccess
                            else -> colors.ledWarning
                        }
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusColor),
                        )
                        Text(
                            text = stringResource(R.string.binaural_self_check_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.inkPeak,
                        )
                        Text(
                            text = when {
                                selfCheckReport == null -> stringResource(R.string.binaural_self_check_pending)
                                selfCheckReport.passed -> stringResource(R.string.binaural_self_check_pass)
                                else -> stringResource(R.string.binaural_self_check_warn)
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = statusColor,
                        )
                    }

                    Surface(
                        shape = SoundShareCorners.pill,
                        color = colors.bgElevated,
                        border = BorderStroke(spacing.hairline, colors.border),
                        modifier = Modifier
                            .heightIn(min = 36.dp)
                            .clip(SoundShareCorners.pill)
                            .clickable(role = Role.Button, onClick = onRunSelfCheck),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = colors.inkPrimary,
                                modifier = Modifier.size(14.dp),
                            )
                            Text(
                                text = stringResource(R.string.binaural_self_check_rerun),
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.inkPrimary,
                            )
                        }
                    }
                }

                if (selfCheckReport != null) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SelfCheckChip(
                            label = stringResource(R.string.binaural_check_fl_l, selfCheckReport.flLeftRightDb),
                            ok = selfCheckReport.flLeftRightDb > 0f,
                        )
                        SelfCheckChip(
                            label = stringResource(R.string.binaural_check_fr_r, selfCheckReport.frRightLeftDb),
                            ok = selfCheckReport.frRightLeftDb > 0f,
                        )
                        SelfCheckChip(
                            label = stringResource(R.string.binaural_check_front_rear, selfCheckReport.frontRearDifferenceDb),
                            ok = selfCheckReport.frontRearDifferenceDb > 0.25f,
                        )
                        SelfCheckChip(
                            label = stringResource(R.string.binaural_check_center_fmt, abs(selfCheckReport.fcCenterBalanceDb)),
                            ok = abs(selfCheckReport.fcCenterBalanceDb) <= 2.5f,
                        )
                    }
                    if (selfCheckReport.message.isNotBlank()) {
                        Text(
                            text = selfCheckReport.message,
                            style = SoundShareThemeTokens.tabular.statSm,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SelfCheckChip(
    label: String,
    ok: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val tint = if (ok) colors.ledSuccess else colors.ledWarning
    Surface(
        shape = SoundShareCorners.chip,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, tint.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = if (ok) Icons.Rounded.Check else Icons.Rounded.WarningAmber,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(13.dp),
            )
            Text(
                text = label,
                style = SoundShareThemeTokens.tabular.statSm,
                color = colors.inkPrimary,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TestSignalsSection(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.binaural_test_signals_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(10.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            TestSourcePattern.entries.forEach { pattern ->
                val label = when (pattern) {
                    TestSourcePattern.WALK_71 -> stringResource(R.string.binaural_pattern_walk)
                    TestSourcePattern.ORBIT_360 -> stringResource(R.string.binaural_pattern_orbit)
                    TestSourcePattern.STEREO_CHORD -> stringResource(R.string.binaural_pattern_stereo)
                    TestSourcePattern.PING_ONLY -> stringResource(R.string.binaural_pattern_ping)
                    TestSourcePattern.MOVING_OBJECT -> stringResource(R.string.binaural_pattern_moving_object)
                }
                SheetChip(
                    label = label,
                    selected = !state.isFileSourceActive && state.activePattern == pattern,
                    onClick = { callbacks.onSelectPattern(pattern) },
                )
            }
        }

        AnimatedVisibility(visible = !state.isFileSourceActive && state.activePattern == TestSourcePattern.MOVING_OBJECT) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(spacing.gap))
                InsetWell {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        Text(
                            text = stringResource(R.string.binaural_trajectory_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        ) {
                            ObjectTrajectory.entries.forEach { trajectory ->
                                val label = when (trajectory) {
                                    ObjectTrajectory.MANUAL_DRAG -> stringResource(R.string.binaural_trajectory_drag)
                                    ObjectTrajectory.ORBIT_360 -> stringResource(R.string.binaural_trajectory_orbit)
                                    ObjectTrajectory.FIGURE_8 -> stringResource(R.string.binaural_trajectory_figure_8)
                                    ObjectTrajectory.FRONT_TO_BACK -> stringResource(R.string.binaural_trajectory_front_back)
                                    ObjectTrajectory.DIAGONAL_SWEEP -> stringResource(R.string.binaural_trajectory_diagonal)
                                }
                                SheetChip(
                                    label = label,
                                    selected = state.movingObjectTrajectory == trajectory,
                                    onClick = { callbacks.onSelectObjectTrajectory(trajectory) },
                                )
                            }
                        }

                        HairlineDivider()

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.binaural_object_speed_label),
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = stringResource(R.string.binaural_object_speed_fmt, state.movingObjectSpeed),
                                style = SoundShareThemeTokens.tabular.statMd,
                                color = colors.inkPeak,
                            )
                        }
                        Slider(
                            value = state.movingObjectSpeed.coerceIn(0.1f, 2.0f),
                            onValueChange = callbacks.onObjectSpeedChange,
                            valueRange = 0.1f..2.0f,
                            enabled = state.movingObjectTrajectory != ObjectTrajectory.MANUAL_DRAG,
                            colors = SliderDefaults.colors(
                                thumbColor = colors.inkPeak,
                                activeTrackColor = colors.inkPrimary,
                                inactiveTrackColor = colors.bgRecessed,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        HairlineDivider()

                        Text(
                            text = stringResource(R.string.binaural_object_tone_label),
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        val toneLabels = listOf(
                            stringResource(R.string.binaural_object_tone_pink),
                            stringResource(R.string.binaural_object_tone_click),
                            stringResource(R.string.binaural_object_tone_synth),
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(spacing.sm),
                        ) {
                            toneLabels.forEachIndexed { idx, label ->
                                SheetChip(
                                    label = label,
                                    selected = state.movingObjectToneIndex == idx,
                                    onClick = { callbacks.onSelectObjectTone(idx) },
                                )
                            }
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        Text(
            text = stringResource(R.string.binaural_tap_mode_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        SegmentedOptionRow(
            options = listOf(
                stringResource(R.string.binaural_tap_mode_ping),
                stringResource(R.string.binaural_tap_mode_solo_mute),
            ),
            selectedIndex = if (state.isTapToSoloMuteMode) 1 else 0,
            onSelect = { idx ->
                val wantSoloMute = idx == 1
                if (wantSoloMute != state.isTapToSoloMuteMode) {
                    callbacks.onToggleTapMode()
                }
            },
        )

        Spacer(modifier = Modifier.height(spacing.gap))

        val isPlayingTestSignal = state.isPlaying && !state.isFileSourceActive
        PrimaryActionButton(
            label = stringResource(
                if (isPlayingTestSignal) R.string.binaural_test_stop else R.string.binaural_test_play,
            ),
            icon = if (isPlayingTestSignal) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
            onClick = callbacks.onTogglePlayStop,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Room3DAndEngineInfoSection(
    state: BinauralUiState,
    callbacks: BinauralUiCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val telemetry = state.telemetry
    val song = state.loadedSong

    SurfaceSection(contentPadding = PaddingValues(16.dp)) {
        Text(
            text = stringResource(R.string.binaural_room_engine_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.inkPeak,
        )
        Spacer(modifier = Modifier.height(10.dp))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        Text(
            text = stringResource(R.string.binaural_camera_preset_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        val camOptions = RoomCameraPreset.entries.map { preset ->
            when (preset) {
                RoomCameraPreset.THEATER_REAR -> stringResource(R.string.binaural_cam_theater)
                RoomCameraPreset.TOP_DOWN -> stringResource(R.string.binaural_cam_top)
                RoomCameraPreset.SIDE_STAGE -> stringResource(R.string.binaural_cam_side)
                RoomCameraPreset.FRONT_HERO -> stringResource(R.string.binaural_cam_hero)
            }
        }
        SegmentedOptionRow(
            options = camOptions,
            selectedIndex = RoomCameraPreset.entries.indexOf(state.room3DCameraPreset).coerceAtLeast(0),
            onSelect = { idx ->
                RoomCameraPreset.entries.getOrNull(idx)?.let(callbacks.onSelectCameraPreset)
            },
        )

        Spacer(modifier = Modifier.height(spacing.gap))

        Text(
            text = stringResource(R.string.binaural_room_view_label),
            style = MaterialTheme.typography.labelLarge,
            color = colors.inkSecondary,
        )
        Spacer(modifier = Modifier.height(spacing.sm))
        val viewOptions = listOf(
            stringResource(R.string.binaural_view_multi_object),
            stringResource(R.string.binaural_view_surround_focus),
            stringResource(R.string.binaural_view_centroid),
            stringResource(R.string.binaural_view_manual_drag),
        )
        SegmentedOptionRow(
            options = viewOptions,
            selectedIndex = RoomViewMode.entries.indexOf(state.roomViewMode).coerceAtLeast(0),
            onSelect = { idx ->
                RoomViewMode.entries.getOrNull(idx)?.let(callbacks.onSelectRoomViewMode)
            },
        )

        Spacer(modifier = Modifier.height(spacing.gap))

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(spacing.sm),
            verticalArrangement = Arrangement.spacedBy(spacing.sm),
        ) {
            SheetChip(
                label = stringResource(R.string.binaural_hud_trails_toggle),
                selected = state.room3DHudOptions.showTrails,
                onClick = {
                    callbacks.onUpdateHudOptions(
                        state.room3DHudOptions.copy(showTrails = !state.room3DHudOptions.showTrails),
                    )
                },
            )
            SheetChip(
                label = stringResource(R.string.binaural_hud_labels_toggle),
                selected = state.room3DHudOptions.showSpeakerOverlays,
                onClick = {
                    callbacks.onUpdateHudOptions(
                        state.room3DHudOptions.copy(
                            showSpeakerOverlays = !state.room3DHudOptions.showSpeakerOverlays,
                        ),
                    )
                },
            )
            SheetChip(
                label = stringResource(R.string.binaural_hud_stems_toggle),
                selected = state.room3DHudOptions.showHeightStems,
                onClick = {
                    callbacks.onUpdateHudOptions(
                        state.room3DHudOptions.copy(
                            showHeightStems = !state.room3DHudOptions.showHeightStems,
                        ),
                    )
                },
            )
        }

        Spacer(modifier = Modifier.height(spacing.gap))
        HairlineDivider()
        Spacer(modifier = Modifier.height(spacing.gap))

        InsetWell {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TelemetryInfoRow(
                    label = stringResource(R.string.binaural_telemetry_lr_label),
                    value = stringResource(
                        R.string.binaural_telemetry_lr_fmt,
                        telemetry.leftRmsDb.coerceAtLeast(-96f),
                        telemetry.rightRmsDb.coerceAtLeast(-96f),
                    ),
                )
                HairlineDivider()
                TelemetryInfoRow(
                    label = stringResource(R.string.binaural_telemetry_ild_label),
                    value = stringResource(R.string.binaural_telemetry_ild_fmt, telemetry.ildDb),
                )
                HairlineDivider()
                TelemetryInfoRow(
                    label = stringResource(R.string.binaural_telemetry_channels_label),
                    value = stringResource(R.string.binaural_telemetry_channels_fmt, telemetry.effectiveChannels),
                )
                HairlineDivider()
                TelemetryInfoRow(
                    label = stringResource(R.string.binaural_telemetry_latency_label),
                    value = stringResource(
                        R.string.binaural_telemetry_latency_fmt,
                        telemetry.outputLatencyMs,
                        telemetry.underrunCount,
                    ),
                )
                HairlineDivider()
                val codecInfo = if (song != null) {
                    val decoder = song.decoderName?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""
                    "${song.codecLabel} · ${song.channelCount}ch · ${song.sampleRate} Hz$decoder"
                } else {
                    stringResource(R.string.binaural_telemetry_codec_none)
                }
                TelemetryInfoRow(
                    label = stringResource(R.string.binaural_telemetry_codec_label),
                    value = codecInfo,
                )
            }
        }
    }
}

@Composable
private fun TelemetryInfoRow(
    label: String,
    value: String,
) {
    val colors = SoundShareThemeTokens.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = SoundShareThemeTokens.tabular.statSm,
            color = colors.inkPeak,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SheetSliderRow(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
            )
            Text(
                text = stringResource(R.string.binaural_db_value_fmt, value),
                style = SoundShareThemeTokens.tabular.statMd,
                color = colors.inkPeak,
            )
        }
        Slider(
            value = value.coerceIn(valueRange.start, valueRange.endInclusive),
            onValueChange = onValueChange,
            valueRange = valueRange,
            colors = SliderDefaults.colors(
                thumbColor = colors.inkPeak,
                activeTrackColor = colors.inkPrimary,
                inactiveTrackColor = colors.bgRecessed,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SheetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.chip,
        color = if (selected) colors.toneHighlight else colors.bgRecessed,
        border = BorderStroke(
            width = SoundShareThemeTokens.spacing.hairline,
            color = if (selected) colors.inkPrimary else colors.border,
        ),
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(SoundShareCorners.chip)
            .semantics { this.selected = selected }
            .clickable(role = Role.Tab) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                onClick()
            },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (selected) colors.inkPeak else colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private fun resolveSheetDisplayName(context: Context, uri: Uri): String? {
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
