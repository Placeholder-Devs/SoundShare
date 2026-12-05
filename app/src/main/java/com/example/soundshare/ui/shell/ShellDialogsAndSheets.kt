package com.example.soundshare.ui.shell

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.soundshare.R
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SessionSecurityBadge
import com.example.soundshare.ui.components.SessionSecurityIcons
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.components.TonalInsetPanel
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.ModeConflictDialogModel
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun HandednessPromptDialog(
    onChooseRight: () -> Unit,
    onChooseLeft: () -> Unit,
    onSkip: () -> Unit,
    hapticEnabled: Boolean = true,
) {
    Dialog(onDismissRequest = onSkip) {
        HandednessPromptCard(
            onChooseRight = onChooseRight,
            onChooseLeft = onChooseLeft,
            onSkip = onSkip,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
fun HandednessPromptCard(
    onChooseRight: () -> Unit,
    onChooseLeft: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    SurfaceSection(
        modifier = modifier,
        contentPadding = PaddingValues(20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            Text(
                text = stringResource(R.string.handedness_prompt_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.handedness_prompt_message),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(spacing.xs))
            PrimaryActionButton(
                label = stringResource(R.string.handedness_right),
                onClick = onChooseRight,
                hapticEnabled = hapticEnabled,
            )
            SecondaryActionButton(
                label = stringResource(R.string.handedness_left),
                onClick = onChooseLeft,
                hapticEnabled = hapticEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = {
                        if (hapticEnabled) {
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        }
                        onSkip()
                    },
                    modifier = Modifier.heightIn(min = spacing.minTouchTarget),
                ) {
                    Text(
                        text = stringResource(R.string.handedness_skip),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
    }
}

@Composable
fun ModeConflictDialog(
    model: ModeConflictDialogModel,
    onConfirmStopAndStart: () -> Unit,
    onCancel: () -> Unit,
    hapticEnabled: Boolean = true,
) {
    Dialog(onDismissRequest = { if (!model.isStopping) onCancel() }) {
        ModeConflictCard(
            model = model,
            onConfirmStopAndStart = onConfirmStopAndStart,
            onCancel = onCancel,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
fun ModeConflictCard(
    model: ModeConflictDialogModel,
    onConfirmStopAndStart: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val activeLabel = stringResource(modeDisplayNameRes(model.activeMode))
    val requestedLabel = stringResource(modeDisplayNameRes(model.requestedMode))

    SurfaceSection(
        modifier = modifier,
        contentPadding = PaddingValues(20.dp),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            Text(
                text = stringResource(R.string.mode_conflict_title),
                style = MaterialTheme.typography.headlineSmall,
                color = colors.inkPeak,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.mode_conflict_message, activeLabel, requestedLabel),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(spacing.xs))
            PrimaryActionButton(
                label = if (model.isStopping) {
                    stringResource(R.string.mode_conflict_stopping)
                } else {
                    stringResource(R.string.mode_conflict_confirm)
                },
                onClick = onConfirmStopAndStart,
                enabled = !model.isStopping,
                busy = model.isStopping,
                hapticEnabled = hapticEnabled,
            )
            SecondaryActionButton(
                label = stringResource(R.string.mode_conflict_cancel),
                onClick = onCancel,
                enabled = !model.isStopping,
                hapticEnabled = hapticEnabled,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostModeBottomSheet(
    onDismiss: () -> Unit,
    onStartParty: () -> Unit,
    onStartSurround: () -> Unit,
    onStartDirectSend: () -> Unit,
    onStartDirectDuplex: () -> Unit,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SoundShareCorners.sheet,
        containerColor = colors.toneBase,
        contentColor = colors.inkPrimary,
        scrimColor = colors.scrim,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        HostModeSheetContent(
            onStartParty = onStartParty,
            onStartSurround = onStartSurround,
            onStartDirectSend = onStartDirectSend,
            onStartDirectDuplex = onStartDirectDuplex,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
fun HostModeSheetContent(
    onStartParty: () -> Unit,
    onStartSurround: () -> Unit,
    onStartDirectSend: () -> Unit,
    onStartDirectDuplex: () -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = spacing.lg),
    ) {
        Text(
            text = stringResource(R.string.host_sheet_title),
            style = MaterialTheme.typography.headlineSmall,
            color = colors.inkPeak,
            modifier = Modifier
                .padding(horizontal = spacing.pageMargin, vertical = spacing.gap)
                .semantics { heading() },
        )
        HairlineDivider()

        HostModeRow(
            icon = Icons.Rounded.MusicNote,
            title = stringResource(R.string.host_sheet_party_title),
            subtitle = stringResource(R.string.host_sheet_party_subtitle),
            isEncrypted = true,
            onClick = onStartParty,
            hapticEnabled = hapticEnabled,
        )
        SheetRowDivider()

        HostModeRow(
            icon = Icons.Rounded.SurroundSound,
            title = stringResource(R.string.host_sheet_surround_title),
            subtitle = stringResource(R.string.host_sheet_surround_subtitle),
            isEncrypted = true,
            onClick = onStartSurround,
            hapticEnabled = hapticEnabled,
        )
        SheetRowDivider()

        HostModeRow(
            icon = Icons.Rounded.Cast,
            title = stringResource(R.string.host_sheet_cast_send_title),
            subtitle = stringResource(R.string.host_sheet_cast_send_subtitle),
            isEncrypted = false,
            onClick = onStartDirectSend,
            hapticEnabled = hapticEnabled,
        )
        SheetRowDivider()

        HostModeRow(
            icon = Icons.Rounded.SwapHoriz,
            title = stringResource(R.string.host_sheet_two_way_title),
            subtitle = stringResource(R.string.host_sheet_two_way_subtitle),
            isEncrypted = false,
            onClick = onStartDirectDuplex,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
private fun SheetRowDivider() {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = spacing.pageMargin),
        thickness = spacing.hairline,
        color = colors.border.copy(alpha = if (colors.isDark) 0.5f else 0.65f),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostModeRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isEncrypted: Boolean,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button) {
                if (hapticEnabled) {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                }
                onClick()
            }
            .padding(horizontal = spacing.pageMargin, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(SoundShareCorners.inset)
                .background(colors.toneRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkPeak,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                SessionSecurityBadge(
                    isEncrypted = isEncrypted,
                    label = stringResource(
                        if (isEncrypted) {
                            R.string.host_sheet_encrypted_badge
                        } else {
                            R.string.host_sheet_unencrypted_badge
                        },
                    ),
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = colors.inkMuted,
            modifier = Modifier.size(20.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EnterCodeSheet(
    initialMode: ActiveMode,
    initialIp: String,
    onDismiss: () -> Unit,
    onJoinParty: (ip: String, code6: String) -> Unit,
    onJoinSurround: (ip: String, code6: String) -> Unit,
    onJoinDirectReceive: (ip: String) -> Unit,
    onJoinDirectDuplex: (ip: String) -> Unit,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SoundShareCorners.sheet,
        containerColor = colors.toneBase,
        contentColor = colors.inkPrimary,
        scrimColor = colors.scrim,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        EnterCodeSheetContent(
            initialMode = initialMode,
            initialIp = initialIp,
            onJoinParty = onJoinParty,
            onJoinSurround = onJoinSurround,
            onJoinDirectReceive = onJoinDirectReceive,
            onJoinDirectDuplex = onJoinDirectDuplex,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
fun EnterCodeSheetContent(
    initialMode: ActiveMode,
    initialIp: String,
    onJoinParty: (ip: String, code6: String) -> Unit,
    onJoinSurround: (ip: String, code6: String) -> Unit,
    onJoinDirectReceive: (ip: String) -> Unit,
    onJoinDirectDuplex: (ip: String) -> Unit,
    modifier: Modifier = Modifier,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val view = LocalView.current

    val modes = remember {
        listOf(
            ActiveMode.PARTY,
            ActiveMode.SURROUND,
            ActiveMode.DIRECT_RECEIVE,
            ActiveMode.DIRECT_DUPLEX,
        )
    }
    val modeLabels = listOf(
        stringResource(R.string.enter_code_mode_party),
        stringResource(R.string.enter_code_mode_surround),
        stringResource(R.string.enter_code_mode_receive),
        stringResource(R.string.enter_code_mode_duplex),
    )

    var selectedIndex by rememberSaveable(initialMode) {
        mutableStateOf(modes.indexOf(initialMode).coerceAtLeast(0))
    }
    var ipText by rememberSaveable(initialIp) { mutableStateOf(initialIp) }
    var codeText by rememberSaveable { mutableStateOf("") }
    var showIpError by remember { mutableStateOf(false) }
    var showCodeError by remember { mutableStateOf(false) }

    val selectedMode = modes[selectedIndex]
    val requiresCode = selectedMode == ActiveMode.PARTY || selectedMode == ActiveMode.SURROUND

    fun submitJoin() {
        val cleanIp = ipText.trim()
        val ipValid = SurroundProtocol.isValidIpv4(cleanIp)
        val cleanCode = codeText.filter { it.isDigit() }
        val codeValid = !requiresCode || SurroundProtocol.isValidCode6(cleanCode)
        showIpError = !ipValid
        showCodeError = !codeValid
        if (!ipValid || !codeValid) {
            if (hapticEnabled) {
                view.performHapticFeedback(HapticFeedbackConstants.REJECT)
            }
            return
        }

        if (hapticEnabled) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        }
        when (selectedMode) {
            ActiveMode.PARTY -> onJoinParty(cleanIp, cleanCode)
            ActiveMode.SURROUND -> onJoinSurround(cleanIp, cleanCode)
            ActiveMode.DIRECT_RECEIVE -> onJoinDirectReceive(cleanIp)
            ActiveMode.DIRECT_DUPLEX -> onJoinDirectDuplex(cleanIp)
            else -> Unit
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = spacing.pageMargin)
            .padding(bottom = spacing.lg),
        verticalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Text(
            text = stringResource(R.string.enter_code_sheet_title),
            style = MaterialTheme.typography.headlineSmall,
            color = colors.inkPeak,
            modifier = Modifier
                .padding(top = spacing.xs)
                .semantics { heading() },
        )

        SegmentedOptionRow(
            options = modeLabels,
            selectedIndex = selectedIndex,
            onSelect = { index ->
                selectedIndex = index
                showCodeError = false
            },
            hapticEnabled = hapticEnabled,
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = stringResource(R.string.enter_code_ip_label),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
            )
            OutlinedTextField(
                value = ipText,
                onValueChange = {
                    ipText = it
                    if (showIpError) showIpError = false
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.enter_code_ip_placeholder),
                        style = SoundShareThemeTokens.tabular.statMd,
                        color = colors.inkMuted,
                    )
                },
                textStyle = SoundShareThemeTokens.tabular.statMd.copy(color = colors.inkPeak),
                singleLine = true,
                isError = showIpError,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = if (requiresCode) ImeAction.Next else ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { submitJoin() },
                ),
                shape = SoundShareCorners.inset,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.toneRaised,
                    unfocusedContainerColor = colors.toneRaised,
                    errorContainerColor = colors.toneRaised,
                    focusedBorderColor = colors.inkPrimary,
                    unfocusedBorderColor = colors.border,
                    errorBorderColor = colors.ledError,
                    cursorColor = colors.inkPeak,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = spacing.minTouchTarget),
            )
            if (showIpError) {
                Text(
                    text = stringResource(R.string.enter_code_ip_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ledError,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        AnimatedContent(
            targetState = requiresCode,
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    fadeIn(animationSpec = tween(180)) togetherWith fadeOut(animationSpec = tween(140))
                }
            },
            label = "enter_code_mode_body",
        ) { needsCode ->
            if (needsCode) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.enter_code_digits_label),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                    SixDigitCodeInput(
                        value = codeText,
                        onValueChange = {
                            codeText = it
                            if (showCodeError) showCodeError = false
                        },
                        isError = showCodeError,
                    )
                    if (showCodeError) {
                        Text(
                            text = stringResource(R.string.enter_code_digits_error),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.ledError,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            } else {
                TonalInsetPanel(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = SessionSecurityIcons.Unencrypted,
                            contentDescription = null,
                            tint = colors.ledWarning,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.enter_code_unencrypted_note),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(spacing.xs))

        PrimaryActionButton(
            label = stringResource(R.string.enter_code_join),
            onClick = { submitJoin() },
            hapticEnabled = false,
        )
    }
}
