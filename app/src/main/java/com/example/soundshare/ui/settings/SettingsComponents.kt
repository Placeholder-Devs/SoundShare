package com.example.soundshare.ui.settings

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.soundshare.ui.components.HairlineDivider
import com.example.soundshare.ui.components.InsetWell
import com.example.soundshare.ui.components.SegmentedOptionRow
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlin.math.roundToInt

@Composable
internal fun SettingsSectionTitle(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = SoundShareThemeTokens.colors.inkPeak,
        modifier = modifier
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .semantics { heading() },
    )
}

@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current

    fun toggle(newValue: Boolean) {
        if (hapticEnabled || newValue) {
            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        onCheckedChange(newValue)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Switch) { toggle(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPeak,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = { toggle(it) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onPrimaryFill,
                checkedTrackColor = colors.inkPrimary,
                checkedBorderColor = colors.inkPrimary,
                uncheckedThumbColor = colors.inkSecondary,
                uncheckedTrackColor = colors.bgRecessed,
                uncheckedBorderColor = colors.border,
            ),
        )
    }
}

@Composable
internal fun SettingsTextFieldRow(
    title: String,
    subtitle: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    textStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    errorText: String? = null,
    fieldModifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val focusManager = LocalFocusManager.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPeak,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        InsetWell(
            modifier = fieldModifier
                .border(
                    width = SoundShareThemeTokens.spacing.hairline,
                    color = if (errorText != null) colors.ledError else colors.border,
                    shape = SoundShareCorners.inset,
                ),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(
                        text = placeholder,
                        style = textStyle,
                        color = colors.inkMuted,
                    )
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    textStyle = textStyle.copy(color = colors.inkPeak),
                    cursorBrush = SolidColor(colors.inkPrimary),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { focusManager.clearFocus() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (!errorText.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(SoundShareCorners.inset)
                    .background(colors.bgRecessed)
                    .border(
                        width = SoundShareThemeTokens.spacing.hairline,
                        color = colors.ledError.copy(alpha = 0.65f),
                        shape = SoundShareCorners.inset,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                Text(
                    text = errorText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.ledError,
                )
            }
        }
    }
}

@Composable
internal fun SettingsSegmentedRow(
    title: String,
    subtitle: String,
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
    valueLabel: String? = null,
) {
    val colors = SoundShareThemeTokens.colors

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPeak,
                    modifier = Modifier.weight(1f),
                )
                if (!valueLabel.isNullOrBlank()) {
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = valueLabel,
                        style = SoundShareThemeTokens.tabular.statMd,
                        color = colors.inkPrimary,
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        SegmentedOptionRow(
            options = options,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            hapticEnabled = hapticEnabled,
        )
    }
}

@Composable
internal fun SettingsStepSliderRow(
    title: String,
    subtitle: String,
    valueLabel: String,
    value: Int,
    minValue: Int,
    maxValue: Int,
    onValueChange: (Int) -> Unit,
    decreaseDescription: String,
    increaseDescription: String,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val view = LocalView.current
    val range = (maxValue - minValue).coerceAtLeast(1)
    val clamped = value.coerceIn(minValue, maxValue)
    val fraction = ((clamped - minValue).toFloat() / range.toFloat()).coerceIn(0f, 1f)

    fun commit(next: Int) {
        val bounded = next.coerceIn(minValue, maxValue)
        if (bounded != clamped) {
            if (hapticEnabled) {
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            }
            onValueChange(bounded)
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPeak,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = valueLabel,
                style = SoundShareThemeTokens.tabular.statMd,
                color = colors.inkPeak,
            )
        }
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = colors.inkSecondary,
        )

        // Never mirror continuous sliders/steppers across handedness.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { stateDescription = valueLabel },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StepIconButton(
                    icon = Icons.Rounded.Remove,
                    contentDescription = decreaseDescription,
                    enabled = clamped > minValue,
                    onClick = { commit(clamped - 1) },
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .pointerInput(minValue, maxValue, clamped) {
                            detectTapGestures { offset ->
                                val f = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                                commit(minValue + (f * range).roundToInt())
                            }
                        }
                        .pointerInput(minValue, maxValue) {
                            detectDragGestures { change, _ ->
                                change.consume()
                                val f = (change.position.x / size.width.coerceAtLeast(1))
                                    .coerceIn(0f, 1f)
                                commit(minValue + (f * range).roundToInt())
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val trackH = 6.dp.toPx()
                        val trackY = (size.height - trackH) / 2f
                        val radius = CornerRadius(trackH / 2f, trackH / 2f)

                        drawRoundRect(
                            color = colors.bgRecessed,
                            topLeft = Offset(0f, trackY),
                            size = Size(size.width, trackH),
                            cornerRadius = radius,
                        )
                        val fillW = (size.width * fraction).coerceIn(0f, size.width)
                        if (fillW > 0f) {
                            drawRoundRect(
                                color = colors.inkPrimary,
                                topLeft = Offset(0f, trackY),
                                size = Size(fillW, trackH),
                                cornerRadius = radius,
                            )
                        }
                        val thumbR = 7.dp.toPx()
                        val cx = fillW.coerceIn(thumbR, (size.width - thumbR).coerceAtLeast(thumbR))
                        drawCircle(
                            color = colors.inkPeak,
                            radius = thumbR,
                            center = Offset(cx, size.height / 2f),
                        )
                    }
                }

                StepIconButton(
                    icon = Icons.Rounded.Add,
                    contentDescription = increaseDescription,
                    enabled = clamped < maxValue,
                    onClick = { commit(clamped + 1) },
                )
            }
        }
    }
}

@Composable
private fun StepIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .background(colors.bgElevated)
            .border(
                width = SoundShareThemeTokens.spacing.hairline,
                color = if (enabled) colors.border else colors.border.copy(alpha = 0.5f),
                shape = CircleShape,
            ),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) colors.inkPrimary else colors.inkMuted,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
internal fun SettingsQualityPresetRow(
    title: String,
    subtitle: String,
    presetLabels: List<String>,
    selectedIndex: Int,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onSelectPreset: (Int) -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val motion = SoundShareThemeTokens.motion
    val view = LocalView.current
    val safeIndex = selectedIndex.coerceIn(0, presetLabels.lastIndex)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button) {
                    if (hapticEnabled) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    onToggleExpanded()
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPeak,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = presetLabels[safeIndex],
                    style = SoundShareThemeTokens.tabular.statMd,
                    color = colors.inkPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(if (expanded) 180f else 0f),
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(motion.fast()) + expandVertically(motion.layout()),
            exit = fadeOut(motion.fast()) + shrinkVertically(motion.layout()),
        ) {
            InsetWell(
                modifier = Modifier
                    .padding(start = 16.dp, end = 16.dp, bottom = 14.dp)
                    .border(
                        width = SoundShareThemeTokens.spacing.hairline,
                        color = colors.border,
                        shape = SoundShareCorners.inset,
                    ),
            ) {
                presetLabels.forEachIndexed { index, label ->
                    if (index > 0) {
                        HairlineDivider()
                    }
                    val isSelected = index == safeIndex
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .semantics { selected = isSelected }
                            .clickable(role = Role.RadioButton) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                                onSelectPreset(index)
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = label,
                            style = SoundShareThemeTokens.tabular.statMd,
                            color = if (isSelected) colors.inkPeak else colors.inkSecondary,
                            modifier = Modifier.weight(1f),
                        )
                        if (isSelected) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = colors.inkPeak,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsInfoRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPeak,
        )
        Text(
            text = value,
            style = SoundShareThemeTokens.tabular.statMd,
            color = colors.inkSecondary,
        )
    }
}

@Composable
internal fun SettingsDangerButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    hapticEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    OutlinedButton(
        onClick = {
            if (hapticEnabled) {
                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            onClick()
        },
        shape = SoundShareCorners.pill,
        border = BorderStroke(spacing.hairline, colors.ledError.copy(alpha = 0.55f)),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.bgElevated,
            contentColor = colors.ledError,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = spacing.primaryButtonHeight),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.ledError,
            modifier = Modifier.size(18.dp),
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            color = colors.ledError,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
