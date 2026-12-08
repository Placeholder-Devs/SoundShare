package com.example.soundshare.devenv.experiments.hrtf.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.devenv.experiments.hrtf.ChannelMixerState
import com.example.soundshare.devenv.experiments.hrtf.Speaker71
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InsetWell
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HrirChannelMixerPanel(
    channelGainsDb: Map<Speaker71, Float>,
    mutedSpeakers: Set<Speaker71>,
    soloSpeaker: Speaker71?,
    channelRmsDb: FloatArray,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onChannelGainChange: (Speaker71, Float) -> Unit,
    onToggleMute: (Speaker71) -> Unit,
    onToggleSolo: (Speaker71) -> Unit,
    onTriggerPing: (Speaker71) -> Unit,
    onApplyPreset: (MixerPreset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val toggleCd = stringResource(R.string.dev_hrir_mixer_toggle_cd)

    val summaryText = when {
        soloSpeaker != null -> stringResource(R.string.dev_hrir_mixer_summary_solo_fmt, soloSpeaker.label)
        mutedSpeakers.isNotEmpty() -> stringResource(R.string.dev_hrir_mixer_summary_muted_fmt, mutedSpeakers.size)
        else -> stringResource(R.string.dev_hrir_mixer_summary_flat)
    }

    val isFlat = MIXER_SPEAKER_ORDER.all { abs(channelGainsDb[it] ?: 0f) < 0.1f }
    val isSurroundsPlus6 = MIXER_SPEAKER_ORDER.all { speaker ->
        val expected = if (speaker in SURROUND_PRESET_SET) 6f else 0f
        abs((channelGainsDb[speaker] ?: 0f) - expected) < 0.1f
    }
    val isFrontsOnly = soloSpeaker == null && mutedSpeakers == FRONT_PRESET_MUTED
    val isRearsOnly = soloSpeaker == null && mutedSpeakers == REAR_PRESET_MUTED
    val hasAnySoloOrMute = soloSpeaker != null || mutedSpeakers.isNotEmpty()

    SurfaceSection(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SoundShareCorners.chip)
                .clickable(role = Role.Button, onClick = onToggleExpanded)
                .semantics { contentDescription = toggleCd }
                .padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = null,
                    tint = colors.inkPrimary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.dev_hrir_mixer_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = summaryText,
                    style = SoundShareThemeTokens.tabular.statSm,
                    color = when {
                        soloSpeaker != null -> colors.ledWarning
                        mutedSpeakers.isNotEmpty() -> colors.ledError
                        else -> colors.inkSecondary
                    },
                    maxLines = 1,
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) fadeIn(tween(0)) else expandVertically() + fadeIn(),
            exit = if (reducedMotion) fadeOut(tween(0)) else shrinkVertically() + fadeOut(),
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(10.dp))
                HairlineDivider()
                Spacer(modifier = Modifier.height(10.dp))

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(spacing.sm),
                ) {
                    MixerPresetChip(
                        label = stringResource(R.string.dev_hrir_mixer_preset_flat),
                        selected = isFlat,
                        onClick = { onApplyPreset(MixerPreset.FLAT) },
                    )
                    MixerPresetChip(
                        label = stringResource(R.string.dev_hrir_mixer_preset_surrounds_plus6),
                        selected = isSurroundsPlus6,
                        onClick = { onApplyPreset(MixerPreset.SURROUNDS_PLUS_6) },
                    )
                    MixerPresetChip(
                        label = stringResource(R.string.dev_hrir_mixer_preset_fronts_only),
                        selected = isFrontsOnly,
                        onClick = { onApplyPreset(MixerPreset.FRONTS_ONLY) },
                    )
                    MixerPresetChip(
                        label = stringResource(R.string.dev_hrir_mixer_preset_rears_only),
                        selected = isRearsOnly,
                        onClick = { onApplyPreset(MixerPreset.REARS_ONLY) },
                    )
                    MixerPresetChip(
                        label = stringResource(R.string.dev_hrir_mixer_preset_unmute_all),
                        selected = !hasAnySoloOrMute,
                        onClick = { onApplyPreset(MixerPreset.UNMUTE_ALL) },
                    )
                }

                Spacer(modifier = Modifier.height(spacing.gap))

                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    InsetWell {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            MIXER_SPEAKER_ORDER.forEachIndexed { index, speaker ->
                                if (index > 0) {
                                    HairlineDivider()
                                }
                                val gainDb = (channelGainsDb[speaker] ?: 0f).coerceIn(
                                    ChannelMixerState.MIN_GAIN_DB,
                                    ChannelMixerState.MAX_GAIN_DB,
                                )
                                val isExplicitMute = speaker in mutedSpeakers
                                val isSolo = soloSpeaker == speaker
                                val isEffectiveMute = isExplicitMute || (soloSpeaker != null && !isSolo)
                                val rmsDb = channelRmsDb.getOrElse(speaker.channelIndex) { -96f }

                                ChannelMixerStripRow(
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
    }
}

@Composable
private fun ChannelMixerStripRow(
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
        label = "mixer_meter_${speaker.label}",
    )

    val meterColor = when {
        isEffectivelyMuted -> colors.inkMuted
        effectiveRms > -1.0f -> colors.ledError
        effectiveRms > -6.0f -> colors.ledWarning
        effectiveRms > -54.0f -> colors.ledSuccess
        else -> colors.inkMuted
    }

    val gainCd = stringResource(R.string.dev_hrir_mixer_gain_cd, speaker.label)
    val muteCd = stringResource(R.string.dev_hrir_mixer_mute_cd, speaker.label)
    val soloCd = stringResource(R.string.dev_hrir_mixer_solo_cd, speaker.label)
    val pingCd = stringResource(R.string.dev_hrir_mixer_ping_cd, speaker.label)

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

            // Live per-channel RMS meter bar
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

            // Figtree tnum exact gain readout
            Text(
                text = stringResource(R.string.dev_hrir_db_value_fmt, gainDb),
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

            MixerToggleBadgeButton(
                label = stringResource(R.string.dev_hrir_mixer_mute_short),
                active = isMuted,
                activeColor = colors.ledError,
                contentDesc = muteCd,
                onClick = onToggleMute,
            )

            MixerToggleBadgeButton(
                label = stringResource(R.string.dev_hrir_mixer_solo_short),
                active = isSolo,
                activeColor = colors.ledWarning,
                contentDesc = soloCd,
                onClick = onToggleSolo,
            )

            MixerPingIconButton(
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
private fun MixerToggleBadgeButton(
    label: String,
    active: Boolean,
    activeColor: androidx.compose.ui.graphics.Color,
    contentDesc: String,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    Surface(
        shape = SoundShareCorners.chip,
        color = if (active) colors.toneHighlight else colors.bgRecessed,
        border = BorderStroke(
            width = 1.dp,
            color = if (active) activeColor else colors.border,
        ),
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
private fun MixerPingIconButton(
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

@Composable
private fun MixerPresetChip(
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
            .clickable(role = Role.Button) {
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
            )
        }
    }
}

private const val MIXER_METER_FLOOR_DB = -60f
