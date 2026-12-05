package com.example.soundshare.ui.components

import android.content.Context
import android.view.HapticFeedbackConstants
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareMotion
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 56dp full-width primary CTA: solid #CAC1BC fill with #0D1112 text (dark mode),
 * busy spinner ignoring double-taps, and inline disabled reason text underneath.
 */
@Composable
fun PrimaryActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    busy: Boolean = false,
    disabledReason: String? = null,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    Column(modifier = modifier.fillMaxWidth()) {
        Button(
            onClick = {
                if (!busy && enabled) {
                    if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    onClick()
                }
            },
            enabled = enabled && !busy,
            shape = SoundShareCorners.pill,
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.inkPrimary,
                contentColor = colors.onPrimaryFill,
                disabledContainerColor = colors.bgElevated,
                disabledContentColor = colors.inkMuted,
            ),
            contentPadding = PaddingValues(horizontal = 20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(spacing.primaryButtonHeight),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = colors.onPrimaryFill,
                )
                Spacer(modifier = Modifier.width(10.dp))
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (!enabled && !disabledReason.isNullOrBlank()) {
            Text(
                text = disabledReason,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp),
            )
        }
    }
}

@Composable
fun SecondaryActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val view = LocalView.current

    OutlinedButton(
        onClick = {
            if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            onClick()
        },
        enabled = enabled,
        shape = SoundShareCorners.pill,
        border = BorderStroke(
            spacing.hairline,
            if (enabled) colors.border else colors.border.copy(alpha = 0.5f),
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = colors.bgElevated,
            contentColor = colors.inkPrimary,
            disabledContainerColor = colors.bgSurface,
            disabledContentColor = colors.inkMuted,
        ),
        contentPadding = PaddingValues(horizontal = 16.dp),
        modifier = modifier.heightIn(min = spacing.minTouchTarget),
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Stop / Leave control (ui_ux.md §4):
 * - Normal tap when connectedCount == 0.
 * - 700ms hold-to-stop with linear fill indicator and start/confirm haptics when connectedCount >= 1.
 *   Early release shows "Hold to stop" for 2s.
 * - Under TalkBack (touch exploration enabled), replaces hold with tap -> confirmation dialog.
 */
@Composable
fun HoldToStopButton(
    label: String,
    connectedCount: Int,
    onStopConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    busy: Boolean = false,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val spacing = SoundShareThemeTokens.spacing
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val requiresHold = connectedCount >= 1
    val talkBackEnabled = remember(context) { isTalkBackActive(context) }

    var showConfirmDialog by remember { mutableStateOf(false) }
    var showHoldHint by remember { mutableStateOf(false) }
    val fillProgress = remember { Animatable(0f) }

    LaunchedEffect(showHoldHint) {
        if (showHoldHint) {
            delay(2000L)
            showHoldHint = false
        }
    }

    Column(modifier = modifier) {
        Surface(
            shape = SoundShareCorners.pill,
            color = colors.bgElevated,
            border = BorderStroke(
                1.dp,
                if (enabled) colors.ledError.copy(alpha = 0.55f) else colors.border,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = spacing.primaryButtonHeight)
                .clip(SoundShareCorners.pill)
                .semantics {
                    role = Role.Button
                    contentDescription = label
                }
                .pointerInput(enabled, busy, requiresHold, talkBackEnabled) {
                    if (!enabled || busy) return@pointerInput
                    detectTapGestures(
                        onTap = {
                            if (!requiresHold) {
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                }
                                onStopConfirmed()
                            } else if (talkBackEnabled) {
                                showConfirmDialog = true
                            } else {
                                showHoldHint = true
                            }
                        },
                        onPress = {
                            if (!requiresHold || talkBackEnabled) return@detectTapGestures
                            if (hapticEnabled) {
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            val animJob = scope.launch {
                                fillProgress.snapTo(0f)
                                fillProgress.animateTo(
                                    targetValue = 1f,
                                    animationSpec = tween(
                                        durationMillis = SoundShareMotion.HOLD_TO_STOP_MS,
                                        easing = LinearEasing,
                                    ),
                                )
                                if (hapticEnabled) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                                }
                                onStopConfirmed()
                            }
                            val released = tryAwaitRelease()
                            if (animJob.isActive) {
                                animJob.cancel()
                                scope.launch { fillProgress.snapTo(0f) }
                                if (released) {
                                    showHoldHint = true
                                }
                            }
                        },
                    )
                },
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(spacing.primaryButtonHeight),
            ) {
                if (fillProgress.value > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fillProgress.value)
                            .background(colors.ledError.copy(alpha = 0.22f)),
                    )
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (busy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = colors.ledError,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.StopCircle,
                            contentDescription = null,
                            tint = if (enabled) colors.ledError else colors.inkMuted,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (showHoldHint) stringResource(R.string.stop_hold_hint) else label,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (enabled) colors.ledError else colors.inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        AnimatedVisibility(visible = showHoldHint) {
            Text(
                text = stringResource(R.string.stop_hold_hint),
                style = MaterialTheme.typography.bodySmall,
                color = colors.ledWarning,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp),
            )
        }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            containerColor = colors.bgSurface,
            titleContentColor = colors.inkPeak,
            textContentColor = colors.inkSecondary,
            title = { Text(stringResource(R.string.stop_dialog_title)) },
            text = { Text(stringResource(R.string.stop_dialog_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmDialog = false
                        onStopConfirmed()
                    },
                ) {
                    Text(
                        text = stringResource(R.string.stop_dialog_confirm),
                        color = colors.ledError,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text(
                        text = stringResource(R.string.stop_dialog_cancel),
                        color = colors.inkPrimary,
                    )
                }
            },
        )
    }
}

/**
 * Mirrors paired action rows left <-> right when Left-handed mode is active:
 * primary action always sits on the user's thumb side, secondary/stop on the far side.
 */
@Composable
fun MirroredActionRow(
    modifier: Modifier = Modifier,
    secondaryContent: @Composable RowScope.() -> Unit,
    primaryContent: @Composable RowScope.() -> Unit,
) {
    val leftHanded = SoundShareThemeTokens.ergonomics.isLeftHanded
    val gap = SoundShareThemeTokens.spacing.gap
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalAlignment = Alignment.Top,
    ) {
        if (leftHanded) {
            primaryContent()
            secondaryContent()
        } else {
            secondaryContent()
            primaryContent()
        }
    }
}

private fun isTalkBackActive(context: Context): Boolean = try {
    val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    am?.isTouchExplorationEnabled == true
} catch (_: Throwable) {
    false
}
