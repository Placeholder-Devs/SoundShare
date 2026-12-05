package com.example.soundshare.ui.settings

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.QueueMusic
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.SwapCalls
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.soundshare.R
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.LedIndicatorDot
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SessionBar
import com.example.soundshare.ui.components.SoundShareTopBar
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.party.LocalHasRootAmbientBackdrop
import com.example.soundshare.ui.party.LocalHasRootMediaBar
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.LedStatus
import com.example.soundshare.ui.state.SessionBarModel
import com.example.soundshare.ui.state.SettingsUiState
import com.example.soundshare.ui.theme.SoundShareErgonomics
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareTheme
import com.example.soundshare.ui.theme.SoundShareThemeMode
import com.example.soundshare.ui.theme.SoundShareThemeTokens

data class SettingsCallbacks(
    val onClientNameChanged: (String) -> Unit = {},
    val onLeftHandedChanged: (Boolean) -> Unit = {},
    val onReachModeChanged: (Boolean) -> Unit = {},
    val onThemeModeChanged: (SoundShareThemeMode) -> Unit = {},
    val onHapticFeedbackChanged: (Boolean) -> Unit = {},
    val onKeepScreenOnChanged: (Boolean) -> Unit = {},
    val onOpenBatterySettings: () -> Unit = {},
    val onOnlineLyricsChanged: (Boolean) -> Unit = {},
    val onBufferIndexChanged: (Int) -> Unit = {},
    val onToggleQualitySelector: () -> Unit = {},
    val onQualityPresetSelected: (Int) -> Unit = {},
    val onAutoPauseHeadsetChanged: (Boolean) -> Unit = {},
    val onToggleAdvanced: () -> Unit = {},
    val onPerfModeChanged: (Int) -> Unit = {},
    val onAudioGainChanged: (Int) -> Unit = {},
    val onChannelModeChanged: (Int) -> Unit = {},
    val onTcpNoDelayChanged: (Boolean) -> Unit = {},
    val onSocketMultiplierChanged: (Int) -> Unit = {},
    val onConnTimeoutSecondsChanged: (Int) -> Unit = {},
    val onCustomPortTextChanged: (String) -> Unit = {},
    val onAutoReconnectChanged: (Boolean) -> Unit = {},
    val onWakeLockChanged: (Boolean) -> Unit = {},
    val onRequestReset: () -> Unit = {},
    val onDismissResetDialog: () -> Unit = {},
    val onConfirmReset: () -> Unit = {},
)

@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    activeSession: SessionBarModel? = null,
    onOpenSession: () -> Unit = {},
    onStopSession: () -> Unit = {},
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshDiagnostics()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val callbacks = SettingsCallbacks(
        onClientNameChanged = viewModel::onClientNameChanged,
        onLeftHandedChanged = viewModel::onLeftHandedChanged,
        onReachModeChanged = viewModel::onReachModeChanged,
        onThemeModeChanged = viewModel::onThemeModeChanged,
        onHapticFeedbackChanged = viewModel::onHapticFeedbackChanged,
        onKeepScreenOnChanged = viewModel::onKeepScreenOnChanged,
        onOpenBatterySettings = {
            if (!viewModel.onOpenBatterySettings(context)) {
                Toast.makeText(
                    context,
                    context.getString(R.string.settings_battery_fallback_toast),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        },
        onOnlineLyricsChanged = viewModel::onOnlineLyricsChanged,
        onBufferIndexChanged = viewModel::onBufferIndexChanged,
        onToggleQualitySelector = viewModel::onToggleQualitySelector,
        onQualityPresetSelected = viewModel::onDefaultQualityPresetChanged,
        onAutoPauseHeadsetChanged = viewModel::onAutoPauseHeadsetChanged,
        onToggleAdvanced = viewModel::onToggleAdvanced,
        onPerfModeChanged = viewModel::onPerfModeChanged,
        onAudioGainChanged = viewModel::onAudioGainChanged,
        onChannelModeChanged = viewModel::onChannelModeChanged,
        onTcpNoDelayChanged = viewModel::onTcpNoDelayChanged,
        onSocketMultiplierChanged = viewModel::onSocketMultiplierChanged,
        onConnTimeoutSecondsChanged = viewModel::onConnTimeoutSecondsChanged,
        onCustomPortTextChanged = viewModel::onCustomPortTextChanged,
        onAutoReconnectChanged = viewModel::onAutoReconnectChanged,
        onWakeLockChanged = viewModel::onWakeLockChanged,
        onRequestReset = viewModel::onRequestReset,
        onDismissResetDialog = viewModel::onDismissResetDialog,
        onConfirmReset = viewModel::onConfirmReset,
    )

    SettingsScreenContent(
        state = state,
        callbacks = callbacks,
        onBack = onBack,
        activeSession = activeSession,
        onOpenSession = onOpenSession,
        onStopSession = onStopSession,
        modifier = modifier,
    )
}

@Composable
fun SettingsScreenContent(
    state: SettingsScreenUiState,
    callbacks: SettingsCallbacks,
    onBack: (() -> Unit)? = null,
    activeSession: SessionBarModel? = null,
    onOpenSession: () -> Unit = {},
    onStopSession: () -> Unit = {},
    scrollState: ScrollState = rememberScrollState(),
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val ergonomics = SoundShareThemeTokens.ergonomics
    val settings = state.settings
    val hasRootBackdrop = LocalHasRootAmbientBackdrop.current
    val hasRootBottomBar = LocalHasRootMediaBar.current

    val presetLabels = listOf(
        stringResource(R.string.settings_quality_preset_0),
        stringResource(R.string.settings_quality_preset_1),
        stringResource(R.string.settings_quality_preset_2),
        stringResource(R.string.settings_quality_preset_3),
        stringResource(R.string.settings_quality_preset_4),
        stringResource(R.string.settings_quality_preset_5),
        stringResource(R.string.settings_quality_preset_6),
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (hasRootBackdrop) Color.Transparent else colors.bgCanvas)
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
        SoundShareTopBar(
            title = stringResource(R.string.settings_title),
            onBack = onBack,
            containerColor = if (hasRootBackdrop) Color.Transparent else colors.bgCanvas,
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 760.dp)
                    .padding(horizontal = spacing.pageMargin, vertical = spacing.gap),
                verticalArrangement = Arrangement.spacedBy(spacing.gap),
            ) {
                if (ergonomics.reachMode) {
                    Spacer(modifier = Modifier.height(spacing.xs))
                }

                BasicsSection(settings = settings, callbacks = callbacks)

                AudioSection(
                    settings = settings,
                    defaultQualityPresetIndex = state.defaultQualityPresetIndex,
                    qualitySelectorExpanded = state.qualitySelectorExpanded,
                    presetLabels = presetLabels,
                    callbacks = callbacks,
                )

                AdvancedSection(
                    settings = settings,
                    expanded = state.advancedExpanded,
                    callbacks = callbacks,
                )

                AboutSection(
                    settings = settings,
                    resetFeedbackVisible = state.resetFeedbackVisible,
                    callbacks = callbacks,
                )

                Spacer(modifier = Modifier.height(spacing.sm))
            }
        }

        if (activeSession != null) {
            SessionBar(
                session = activeSession,
                modeIcon = modeIconFor(activeSession.mode),
                onOpenSession = onOpenSession,
                onStopSession = onStopSession,
            )
        }
    }

    if (state.showResetConfirmDialog) {
        AlertDialog(
            onDismissRequest = callbacks.onDismissResetDialog,
            containerColor = colors.bgSurface,
            titleContentColor = colors.inkPeak,
            textContentColor = colors.inkSecondary,
            title = { Text(stringResource(R.string.settings_reset_dialog_title)) },
            text = { Text(stringResource(R.string.settings_reset_dialog_message)) },
            confirmButton = {
                TextButton(onClick = callbacks.onConfirmReset) {
                    Text(
                        text = stringResource(R.string.settings_reset_dialog_confirm),
                        color = colors.ledError,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = callbacks.onDismissResetDialog) {
                    Text(
                        text = stringResource(R.string.settings_reset_dialog_cancel),
                        color = colors.inkPrimary,
                    )
                }
            },
        )
    }
}

@Composable
private fun BasicsSection(
    settings: SettingsUiState,
    callbacks: SettingsCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    SurfaceSection {
        SettingsSectionTitle(stringResource(R.string.settings_section_basics))
        HairlineDivider()

        SettingsTextFieldRow(
            title = stringResource(R.string.settings_client_name_title),
            subtitle = stringResource(R.string.settings_client_name_subtitle),
            value = settings.clientName,
            placeholder = stringResource(R.string.settings_client_name_hint),
            onValueChange = callbacks.onClientNameChanged,
        )
        HairlineDivider()

        SettingsSegmentedRow(
            title = stringResource(R.string.settings_hand_title),
            subtitle = stringResource(R.string.settings_hand_subtitle),
            options = listOf(
                stringResource(R.string.settings_hand_right),
                stringResource(R.string.settings_hand_left),
            ),
            selectedIndex = if (settings.isLeftHanded) 1 else 0,
            onSelect = { index -> callbacks.onLeftHandedChanged(index == 1) },
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsSwitchRow(
            title = stringResource(R.string.settings_reach_mode_title),
            subtitle = stringResource(R.string.settings_reach_mode_subtitle),
            checked = settings.reachMode,
            onCheckedChange = callbacks.onReachModeChanged,
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsSegmentedRow(
            title = stringResource(R.string.settings_theme_title),
            subtitle = stringResource(R.string.settings_theme_subtitle),
            options = listOf(
                stringResource(R.string.settings_theme_system),
                stringResource(R.string.settings_theme_light),
                stringResource(R.string.settings_theme_dark),
            ),
            selectedIndex = when (settings.themeMode) {
                SoundShareThemeMode.SYSTEM -> 0
                SoundShareThemeMode.LIGHT -> 1
                SoundShareThemeMode.DARK -> 2
            },
            onSelect = { index ->
                val mode = when (index) {
                    1 -> SoundShareThemeMode.LIGHT
                    2 -> SoundShareThemeMode.DARK
                    else -> SoundShareThemeMode.SYSTEM
                }
                callbacks.onThemeModeChanged(mode)
            },
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsSwitchRow(
            title = stringResource(R.string.settings_haptic_title),
            subtitle = stringResource(R.string.settings_haptic_subtitle),
            checked = settings.hapticFeedback,
            onCheckedChange = callbacks.onHapticFeedbackChanged,
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsSwitchRow(
            title = stringResource(R.string.settings_keep_screen_on_title),
            subtitle = stringResource(R.string.settings_keep_screen_on_subtitle),
            checked = settings.keepScreenOn,
            onCheckedChange = callbacks.onKeepScreenOnChanged,
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("battery_optimization_section")
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LedIndicatorDot(
                    status = if (settings.batteryExempt) LedStatus.LIVE else LedStatus.WARNING,
                )
                Text(
                    text = stringResource(R.string.settings_battery_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPeak,
                )
            }
            Text(
                text = if (settings.batteryExempt) {
                    stringResource(R.string.settings_battery_unrestricted)
                } else {
                    stringResource(R.string.settings_battery_restricted, settings.batteryTip)
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (settings.batteryExempt) colors.inkSecondary else colors.ledWarning,
            )
            if (!settings.batteryExempt) {
                SecondaryActionButton(
                    label = stringResource(R.string.settings_battery_open_button),
                    onClick = callbacks.onOpenBatterySettings,
                    hapticEnabled = settings.hapticFeedback,
                )
            }
        }
        HairlineDivider()

        SettingsSwitchRow(
            title = stringResource(R.string.settings_online_lyrics_title),
            subtitle = stringResource(R.string.settings_online_lyrics_subtitle),
            checked = settings.onlineLyricsEnabled,
            onCheckedChange = callbacks.onOnlineLyricsChanged,
            hapticEnabled = settings.hapticFeedback,
        )
    }
}

@Composable
private fun AudioSection(
    settings: SettingsUiState,
    defaultQualityPresetIndex: Int,
    qualitySelectorExpanded: Boolean,
    presetLabels: List<String>,
    callbacks: SettingsCallbacks,
) {
    SurfaceSection {
        SettingsSectionTitle(stringResource(R.string.settings_section_audio))
        HairlineDivider()

        SettingsStepSliderRow(
            title = stringResource(R.string.settings_buffer_title),
            subtitle = stringResource(R.string.settings_buffer_subtitle),
            valueLabel = if (settings.bufferIndex == 0) {
                stringResource(R.string.settings_buffer_auto)
            } else {
                settings.bufferLabel
            },
            value = settings.bufferIndex,
            minValue = 0,
            maxValue = SettingsRepository.BUFFER_VALUES.lastIndex,
            onValueChange = callbacks.onBufferIndexChanged,
            decreaseDescription = stringResource(R.string.settings_cd_decrease_buffer),
            increaseDescription = stringResource(R.string.settings_cd_increase_buffer),
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsQualityPresetRow(
            title = stringResource(R.string.settings_quality_preset_title),
            subtitle = stringResource(R.string.settings_quality_preset_subtitle),
            presetLabels = presetLabels,
            selectedIndex = defaultQualityPresetIndex,
            expanded = qualitySelectorExpanded,
            onToggleExpanded = callbacks.onToggleQualitySelector,
            onSelectPreset = callbacks.onQualityPresetSelected,
            hapticEnabled = settings.hapticFeedback,
        )
        HairlineDivider()

        SettingsSwitchRow(
            title = stringResource(R.string.settings_auto_pause_title),
            subtitle = stringResource(R.string.settings_auto_pause_subtitle),
            checked = settings.autoPauseOnHeadset,
            onCheckedChange = callbacks.onAutoPauseHeadsetChanged,
            hapticEnabled = settings.hapticFeedback,
        )
    }
}

@Composable
private fun AdvancedSection(
    settings: SettingsUiState,
    expanded: Boolean,
    callbacks: SettingsCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    val motion = SoundShareThemeTokens.motion
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = SoundShareMotion.fastSpec(reducedMotion),
        label = "advanced_chevron",
    )
    val toggleCd = stringResource(
        if (expanded) R.string.settings_cd_collapse_advanced else R.string.settings_cd_expand_advanced,
    )

    SurfaceSection {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClick = callbacks.onToggleAdvanced)
                .semantics {
                    heading()
                    contentDescription = toggleCd
                }
                .testTag("advanced_header")
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.settings_section_advanced),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                )
                Text(
                    text = stringResource(R.string.settings_section_advanced_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier
                    .size(24.dp)
                    .rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(motion.fast()) + expandVertically(motion.layout()),
            exit = fadeOut(motion.fast()) + shrinkVertically(motion.layout()),
        ) {
            Column {
                HairlineDivider()
                SettingsSegmentedRow(
                    title = stringResource(R.string.settings_perf_mode_title),
                    subtitle = stringResource(R.string.settings_perf_mode_subtitle),
                    options = listOf(
                        stringResource(R.string.settings_perf_mode_low_latency),
                        stringResource(R.string.settings_perf_mode_none),
                        stringResource(R.string.settings_perf_mode_power_saving),
                    ),
                    selectedIndex = settings.perfModeIndex,
                    onSelect = callbacks.onPerfModeChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsSegmentedRow(
                    title = stringResource(R.string.settings_gain_title),
                    subtitle = stringResource(R.string.settings_gain_subtitle),
                    valueLabel = settings.audioGainLabel,
                    options = listOf(
                        stringResource(R.string.settings_gain_0),
                        stringResource(R.string.settings_gain_3),
                        stringResource(R.string.settings_gain_6),
                        stringResource(R.string.settings_gain_9),
                    ),
                    selectedIndex = settings.audioGainIndex,
                    onSelect = callbacks.onAudioGainChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsSegmentedRow(
                    title = stringResource(R.string.settings_channel_mode_title),
                    subtitle = stringResource(R.string.settings_channel_mode_subtitle),
                    valueLabel = settings.channelModeLabel,
                    options = listOf(
                        stringResource(R.string.settings_channel_stereo),
                        stringResource(R.string.settings_channel_mono),
                        stringResource(R.string.settings_channel_inverted),
                    ),
                    selectedIndex = settings.channelModeIndex,
                    onSelect = callbacks.onChannelModeChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsSwitchRow(
                    title = stringResource(R.string.settings_tcp_nodelay_title),
                    subtitle = stringResource(R.string.settings_tcp_nodelay_subtitle),
                    checked = settings.tcpNoDelay,
                    onCheckedChange = callbacks.onTcpNoDelayChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsStepSliderRow(
                    title = stringResource(R.string.settings_socket_buffer_title),
                    subtitle = stringResource(R.string.settings_socket_buffer_subtitle),
                    valueLabel = stringResource(
                        R.string.settings_socket_buffer_value,
                        settings.socketMultiplier,
                    ),
                    value = settings.socketMultiplier,
                    minValue = SettingsRepository.MIN_SOCKET_MULTIPLIER,
                    maxValue = SettingsRepository.MAX_SOCKET_MULTIPLIER,
                    onValueChange = callbacks.onSocketMultiplierChanged,
                    decreaseDescription = stringResource(R.string.settings_cd_decrease_socket_buffer),
                    increaseDescription = stringResource(R.string.settings_cd_increase_socket_buffer),
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsStepSliderRow(
                    title = stringResource(R.string.settings_conn_timeout_title),
                    subtitle = stringResource(R.string.settings_conn_timeout_subtitle),
                    valueLabel = stringResource(
                        R.string.settings_conn_timeout_value,
                        settings.connTimeoutSeconds * 1000,
                    ),
                    value = settings.connTimeoutSeconds,
                    minValue = SettingsRepository.MIN_CONN_TIMEOUT_SEC,
                    maxValue = SettingsRepository.MAX_CONN_TIMEOUT_SEC,
                    onValueChange = callbacks.onConnTimeoutSecondsChanged,
                    decreaseDescription = stringResource(R.string.settings_cd_decrease_timeout),
                    increaseDescription = stringResource(R.string.settings_cd_increase_timeout),
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsTextFieldRow(
                    title = stringResource(R.string.settings_port_title),
                    subtitle = stringResource(R.string.settings_port_subtitle),
                    value = settings.customPortText,
                    placeholder = stringResource(R.string.settings_port_hint),
                    onValueChange = callbacks.onCustomPortTextChanged,
                    keyboardType = KeyboardType.Number,
                    textStyle = SoundShareThemeTokens.tabular.statMd,
                    errorText = settings.customPortError,
                    fieldModifier = Modifier.testTag("custom_port_input"),
                    modifier = Modifier.testTag("custom_port_section"),
                )
                HairlineDivider()

                SettingsSwitchRow(
                    title = stringResource(R.string.settings_auto_reconnect_title),
                    subtitle = stringResource(R.string.settings_auto_reconnect_subtitle),
                    checked = settings.autoReconnect,
                    onCheckedChange = callbacks.onAutoReconnectChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
                HairlineDivider()

                SettingsSwitchRow(
                    title = stringResource(R.string.settings_wakelock_title),
                    subtitle = stringResource(R.string.settings_wakelock_subtitle),
                    checked = settings.wakeLockEnabled,
                    onCheckedChange = callbacks.onWakeLockChanged,
                    hapticEnabled = settings.hapticFeedback,
                )
            }
        }
    }
}

@Composable
private fun AboutSection(
    settings: SettingsUiState,
    resetFeedbackVisible: Boolean,
    callbacks: SettingsCallbacks,
) {
    val colors = SoundShareThemeTokens.colors
    SurfaceSection {
        SettingsSectionTitle(stringResource(R.string.settings_section_about))
        HairlineDivider()

        SettingsInfoRow(
            label = stringResource(R.string.settings_device_label),
            value = settings.deviceModel,
        )
        HairlineDivider()

        SettingsInfoRow(
            label = stringResource(R.string.settings_audio_caps_label),
            value = settings.audioCapabilities,
        )
        HairlineDivider()

        SettingsInfoRow(
            label = stringResource(R.string.settings_app_version_label),
            value = settings.appVersionText,
        )
        HairlineDivider()

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (resetFeedbackVisible) {
                Text(
                    text = stringResource(R.string.settings_reset_done),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ledSuccess,
                )
            }
            SettingsDangerButton(
                label = stringResource(R.string.settings_reset_button),
                icon = Icons.Rounded.RestartAlt,
                onClick = callbacks.onRequestReset,
                hapticEnabled = settings.hapticFeedback,
            )
        }
    }
}

private fun modeIconFor(mode: ActiveMode): ImageVector = when (mode) {
    ActiveMode.PARTY -> Icons.Rounded.QueueMusic
    ActiveMode.SURROUND -> Icons.Rounded.SurroundSound
    ActiveMode.DIRECT_SEND -> Icons.Rounded.Cast
    ActiveMode.DIRECT_RECEIVE -> Icons.Rounded.Headphones
    ActiveMode.DIRECT_DUPLEX -> Icons.Rounded.SwapCalls
    ActiveMode.NONE -> Icons.Rounded.Speaker
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsPreview_DarkCollapsed() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.DARK,
        ergonomics = SoundShareErgonomics(isLeftHanded = false, reachMode = true),
        reducedMotion = true,
    ) {
        SettingsScreenContent(
            state = previewSampleState(advancedExpanded = false, batteryExempt = true),
            callbacks = SettingsCallbacks(),
            onBack = {},
            activeSession = SessionBarModel(
                mode = ActiveMode.PARTY,
                title = "Party · Host",
                statusLine = "Playing · 2 phones synced",
                ledStatus = LedStatus.LIVE,
                connectedCount = 2,
            ),
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsPreview_DarkExpandedPortError() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.DARK,
        ergonomics = SoundShareErgonomics(isLeftHanded = false, reachMode = true),
        reducedMotion = true,
    ) {
        SettingsScreenContent(
            state = previewSampleState(
                advancedExpanded = true,
                batteryExempt = true,
                customPortText = "5012",
                customPortError = "Use 1025–65535. Ports 5001–5007 and 5010–5015 are reserved by SoundShare (ping, chat, duplex, discovery, 5.1 surround, file share sync). Default: 5000.",
            ),
            callbacks = SettingsCallbacks(),
            onBack = {},
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
private fun SettingsPreview_LightLeftHandedBatteryRestricted() {
    SoundShareTheme(
        themeMode = SoundShareThemeMode.LIGHT,
        ergonomics = SoundShareErgonomics(isLeftHanded = true, reachMode = true),
        reducedMotion = true,
    ) {
        SettingsScreenContent(
            state = previewSampleState(
                advancedExpanded = false,
                batteryExempt = false,
                isLeftHanded = true,
                themeMode = SoundShareThemeMode.LIGHT,
            ),
            callbacks = SettingsCallbacks(),
            onBack = {},
        )
    }
}

private fun previewSampleState(
    advancedExpanded: Boolean,
    batteryExempt: Boolean,
    isLeftHanded: Boolean = false,
    themeMode: SoundShareThemeMode = SoundShareThemeMode.DARK,
    customPortText: String = "5000",
    customPortError: String? = null,
): SettingsScreenUiState = SettingsScreenUiState(
    settings = SettingsUiState(
        clientName = "Living Room Phone",
        isLeftHanded = isLeftHanded,
        reachMode = true,
        themeMode = themeMode,
        hapticFeedback = true,
        keepScreenOn = false,
        batteryExempt = batteryExempt,
        batteryTip = "Settings → Apps → SoundShare → Battery → Unrestricted (or \"Don't optimise\").",
        onlineLyricsEnabled = false,
        bufferIndex = 0,
        bufferLabel = "Auto",
        autoPauseOnHeadset = true,
        perfModeIndex = 0,
        perfModeLabel = "Low latency",
        audioGainIndex = 0,
        audioGainLabel = "0 dB (Flat)",
        channelModeIndex = 0,
        channelModeLabel = "Stereo (L/R)",
        tcpNoDelay = true,
        socketMultiplier = 4,
        connTimeoutSeconds = 3,
        customPortText = customPortText,
        customPortError = customPortError,
        autoReconnect = true,
        wakeLockEnabled = true,
        deviceModel = "Google Pixel 8 (Android 14)",
        audioCapabilities = "Playback: up to 32-bit float / 192 kHz (if the device supports it). Capture: system audio via MediaProjection, may be limited to 48 kHz / 16-bit.",
        appVersionText = "Version 1.0 (build 1), Android SDK 34\nNative audio engine: available",
    ),
    defaultQualityPresetIndex = 2,
    advancedExpanded = advancedExpanded,
)
