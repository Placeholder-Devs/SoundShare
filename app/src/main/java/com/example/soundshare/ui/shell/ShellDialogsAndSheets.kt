package com.example.soundshare.ui.shell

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.soundshare.R
import com.example.soundshare.surround.SurroundProtocol
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.MirroredActionRow
import com.example.soundshare.ui.components.PrimaryActionButton
import com.example.soundshare.ui.components.SecondaryActionButton
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.components.SixDigitCodeInput
import com.example.soundshare.ui.components.SurfaceSection
import com.example.soundshare.ui.state.ActiveMode
import com.example.soundshare.ui.state.ModeConflictDialogModel
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens

@Composable
fun HandednessPromptDialog(
    onChooseRight: () -> Unit,
    onChooseLeft: () -> Unit,
    onSkip: () -> Unit,
) {
    Dialog(onDismissRequest = onSkip) {
        HandednessPromptCard(
            onChooseRight = onChooseRight,
            onChooseLeft = onChooseLeft,
            onSkip = onSkip,
        )
    }
}

@Composable
fun HandednessPromptCard(
    onChooseRight: () -> Unit,
    onChooseLeft: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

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
            )
            SecondaryActionButton(
                label = stringResource(R.string.handedness_left),
                onClick = onChooseLeft,
                modifier = Modifier.fillMaxWidth(),
            )
            Box(
                modifier = Modifier.fillMaxWidth(),
                contentAlignment = Alignment.Center,
            ) {
                TextButton(
                    onClick = onSkip,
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
) {
    Dialog(onDismissRequest = { if (!model.isStopping) onCancel() }) {
        ModeConflictCard(
            model = model,
            onConfirmStopAndStart = onConfirmStopAndStart,
            onCancel = onCancel,
        )
    }
}

@Composable
fun ModeConflictCard(
    model: ModeConflictDialogModel,
    onConfirmStopAndStart: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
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
            )
            SecondaryActionButton(
                label = stringResource(R.string.mode_conflict_cancel),
                onClick = onCancel,
                enabled = !model.isStopping,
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
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SoundShareCorners.sheet,
        containerColor = colors.bgSurface,
        contentColor = colors.inkPrimary,
        scrimColor = colors.scrim,
        dragHandle = { BottomSheetDefaults.DragHandle(color = colors.border) },
    ) {
        HostModeSheetContent(
            onStartParty = onStartParty,
            onStartSurround = onStartSurround,
            onStartDirectSend = onStartDirectSend,
            onStartDirectDuplex = onStartDirectDuplex,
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
        )
        HairlineDivider()

        HostModeRow(
            icon = Icons.Rounded.SurroundSound,
            title = stringResource(R.string.host_sheet_surround_title),
            subtitle = stringResource(R.string.host_sheet_surround_subtitle),
            isEncrypted = true,
            onClick = onStartSurround,
        )
        HairlineDivider()

        CastPhoneHostRow(
            onStartDirectSend = onStartDirectSend,
            onStartDirectDuplex = onStartDirectDuplex,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HostModeRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    isEncrypted: Boolean,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = spacing.pageMargin, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(SoundShareCorners.inset)
                .background(colors.bgRecessed),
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
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPeak,
                )
                if (isEncrypted) {
                    SecurityBadge(
                        icon = Icons.Rounded.Lock,
                        label = stringResource(R.string.host_sheet_encrypted_badge),
                        isWarning = false,
                    )
                }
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CastPhoneHostRow(
    onStartDirectSend: () -> Unit,
    onStartDirectDuplex: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.pageMargin, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(spacing.gap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(spacing.gap),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(SoundShareCorners.inset)
                    .background(colors.bgRecessed),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cast,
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
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.host_sheet_cast_title),
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPeak,
                    )
                    SecurityBadge(
                        icon = Icons.Rounded.LockOpen,
                        label = stringResource(R.string.host_sheet_unencrypted_badge),
                        isWarning = true,
                    )
                }
                Text(
                    text = stringResource(R.string.host_sheet_cast_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }

        MirroredActionRow(
            secondaryContent = {
                SecondaryActionButton(
                    label = stringResource(R.string.host_sheet_cast_two_way),
                    icon = Icons.Rounded.SwapHoriz,
                    onClick = onStartDirectDuplex,
                    modifier = Modifier.weight(1f),
                )
            },
            primaryContent = {
                SecondaryActionButton(
                    label = stringResource(R.string.host_sheet_cast_send),
                    icon = Icons.Rounded.Headphones,
                    onClick = onStartDirectSend,
                    modifier = Modifier.weight(1f),
                )
            },
        )
    }
}

@Composable
private fun SecurityBadge(
    icon: ImageVector,
    label: String,
    isWarning: Boolean,
) {
    val colors = SoundShareThemeTokens.colors
    val tint = if (isWarning) colors.ledWarning else colors.ledSuccess

    Surface(
        shape = SoundShareCorners.chip,
        color = colors.bgRecessed,
        border = BorderStroke(SoundShareThemeTokens.spacing.hairline, tint.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = tint,
            )
        }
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
) {
    val colors = SoundShareThemeTokens.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        shape = SoundShareCorners.sheet,
        containerColor = colors.bgSurface,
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
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing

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
        if (!ipValid || !codeValid) return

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
                    focusedContainerColor = colors.bgRecessed,
                    unfocusedContainerColor = colors.bgRecessed,
                    errorContainerColor = colors.bgRecessed,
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
                )
            }
        }

        if (requiresCode) {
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
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(SoundShareCorners.inset)
                    .background(colors.bgRecessed)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.LockOpen,
                    contentDescription = null,
                    tint = colors.ledWarning,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.enter_code_unencrypted_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        }

        Spacer(modifier = Modifier.height(spacing.xs))

        PrimaryActionButton(
            label = stringResource(R.string.enter_code_join),
            onClick = { submitJoin() },
        )
    }
}
