package com.example.soundshare.ui.components

import android.graphics.Bitmap
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.theme.SoundShareCorners
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.delay
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class JoinUriPayload(
    val mode: String,
    val hostIpv4: String,
    val code6: String,
    val hostName: String,
)

/**
 * Builds the canonical join deep link:
 * soundshare://join?v=1&m=<party|surround>&h=<ipv4>&c=<code>&n=<urlencoded host name>
 */
fun buildJoinUri(
    mode: String,
    hostIpv4: String,
    code6: String,
    hostName: String,
): String {
    val cleanMode = if (mode == "surround") "surround" else "party"
    val cleanIp = hostIpv4.trim()
    val cleanCode = code6.filter { it.isDigit() }.take(6)
    val encodedName = URLEncoder.encode(hostName.trim(), StandardCharsets.UTF_8.name())
    return "soundshare://join?v=1&m=$cleanMode&h=$cleanIp&c=$cleanCode&n=$encodedName"
}

fun parseJoinUri(raw: String?): JoinUriPayload? {
    if (raw.isNullOrBlank()) return null
    return try {
        val uri = Uri.parse(raw.trim())
        if (uri.scheme != "soundshare" || uri.host != "join") return null
        val mode = uri.getQueryParameter("m") ?: return null
        if (mode != "party" && mode != "surround") return null
        val ip = uri.getQueryParameter("h")?.trim().orEmpty()
        val code = uri.getQueryParameter("c")?.trim().orEmpty()
        val name = uri.getQueryParameter("n")?.trim().orEmpty()
        if (ip.isEmpty() || code.length != 6 || !code.all { it.isDigit() }) return null
        JoinUriPayload(mode = mode, hostIpv4 = ip, code6 = code, hostName = name)
    } catch (_: Throwable) {
        null
    }
}

fun generateQrBitmap(payload: String, sizePx: Int = 512): Bitmap? {
    if (payload.isBlank() || sizePx <= 0) return null
    return try {
        val hints = mapOf(EncodeHintType.MARGIN to 1)
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val pixels = IntArray(sizePx * sizePx)
        val dark = android.graphics.Color.BLACK
        val light = android.graphics.Color.WHITE
        for (y in 0 until sizePx) {
            val offset = y * sizePx
            for (x in 0 until sizePx) {
                pixels[offset + x] = if (matrix.get(x, y)) dark else light
            }
        }
        Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888)
    } catch (_: Throwable) {
        null
    }
}

/**
 * Stitch-styled #07090A inset pairing code strip with XXX XXX tabular digits,
 * rolling animation on rotation, copy button, QR dialog trigger, and optional New code action.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PairingCodeStrip(
    code6: String,
    hostIp: String,
    modeSlug: String,
    hostName: String,
    modifier: Modifier = Modifier,
    onRotateCode: (() -> Unit)? = null,
    hapticEnabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val reducedMotion = SoundShareThemeTokens.reducedMotion
    val clipboard = LocalClipboardManager.current
    val view = LocalView.current

    var copied by remember { mutableStateOf(false) }
    var showQrDialog by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500L)
            copied = false
        }
    }

    val digits = code6.filter { it.isDigit() }.take(6)
    val spacedCode = if (digits.length == 6) {
        "${digits.substring(0, 3)} ${digits.substring(3, 6)}"
    } else {
        code6
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(colors.bgRecessed)
            .clickable(enabled = digits.length == 6, role = Role.Button) {
                clipboard.setText(AnnotatedString(digits))
                if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                copied = true
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.pairing_code_label),
                style = MaterialTheme.typography.labelMedium,
                color = colors.inkSecondary,
            )
            Spacer(modifier = Modifier.height(2.dp))
            AnimatedContent(
                targetState = spacedCode,
                transitionSpec = {
                    if (reducedMotion) {
                        fadeIn() togetherWith fadeOut()
                    } else {
                        (slideInVertically { it / 2 } + fadeIn()) togetherWith
                            (slideOutVertically { -it / 2 } + fadeOut())
                    }
                },
                label = "pairing_code_roll",
            ) { current ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = current.ifBlank { "--- ---" },
                        style = SoundShareThemeTokens.tabular.codeHero,
                        color = colors.inkPeak,
                    )
                }
            }
            Text(
                text = if (copied) {
                    stringResource(R.string.pairing_code_copied)
                } else {
                    hostIp.ifBlank { stringResource(R.string.pairing_code_hint) }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (copied) colors.ledSuccess else colors.inkMuted,
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (onRotateCode != null) {
                StitchCircleIconPill(
                    icon = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.pairing_code_new),
                    tint = colors.inkPrimary,
                    onClick = {
                        if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        onRotateCode()
                    },
                )
            }
            StitchCircleIconPill(
                icon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.cd_copy_code),
                tint = if (copied) colors.ledSuccess else colors.inkPrimary,
                onClick = {
                    if (digits.length == 6) {
                        clipboard.setText(AnnotatedString(digits))
                        if (hapticEnabled) view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        copied = true
                    }
                },
            )
            if (digits.length == 6 && hostIp.isNotBlank()) {
                StitchCircleIconPill(
                    icon = Icons.Rounded.QrCode2,
                    contentDescription = stringResource(R.string.cd_show_qr),
                    tint = colors.inkPrimary,
                    onClick = { showQrDialog = true },
                )
            }
        }
    }

    if (showQrDialog) {
        val qrPayload = remember(modeSlug, hostIp, digits, hostName) {
            buildJoinUri(modeSlug, hostIp, digits, hostName)
        }
        val qrBitmap = remember(qrPayload) { generateQrBitmap(qrPayload, 512) }

        AlertDialog(
            onDismissRequest = { showQrDialog = false },
            containerColor = colors.bgSurface,
            titleContentColor = colors.inkPeak,
            textContentColor = colors.inkSecondary,
            title = { Text(stringResource(R.string.pairing_qr_title)) },
            text = {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (qrBitmap != null) {
                        Box(
                            modifier = Modifier
                                .clip(SoundShareCorners.inset)
                                .background(Color.White)
                                .padding(12.dp),
                        ) {
                            Image(
                                bitmap = qrBitmap.asImageBitmap(),
                                contentDescription = spacedCode,
                                modifier = Modifier.size(220.dp),
                            )
                        }
                    }
                    Text(
                        text = spacedCode,
                        style = SoundShareThemeTokens.tabular.codeHero,
                        color = colors.inkPeak,
                    )
                    Text(
                        text = stringResource(R.string.pairing_qr_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showQrDialog = false }) {
                    Text(
                        text = stringResource(R.string.pairing_qr_close),
                        color = colors.inkPrimary,
                    )
                }
            },
        )
    }
}

@Composable
private fun StitchCircleIconPill(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val colors = SoundShareThemeTokens.colors
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(SoundShareCorners.pill)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = SoundShareCorners.pill,
            color = colors.bgElevated,
            border = BorderStroke(SoundShareThemeTokens.spacing.hairline, colors.border),
            modifier = Modifier.size(36.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

/**
 * 6-box numeric code entry supporting single-box typing, backspace, and 6-digit paste,
 * wrapping cleanly at 200% font scale (FlowRow) with >= 48dp touch height.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SixDigitCodeInput(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    isError: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = SoundShareThemeTokens.colors
    val digits = value.filter { it.isDigit() }.take(6)

    BasicTextField(
        value = digits,
        onValueChange = { raw ->
            onValueChange(raw.filter { it.isDigit() }.take(6))
        },
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        cursorBrush = SolidColor(colors.inkPeak),
        modifier = modifier.fillMaxWidth(),
        decorationBox = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (index in 0 until 6) {
                    val ch = digits.getOrNull(index)?.toString() ?: ""
                    val focused = index == digits.length.coerceAtMost(5) && digits.length < 6
                    Surface(
                        shape = SoundShareCorners.inset,
                        color = colors.bgRecessed,
                        border = BorderStroke(
                            width = if (focused || isError) 1.5.dp else 1.dp,
                            color = when {
                                isError -> colors.ledError
                                focused -> colors.inkPrimary
                                else -> colors.border
                            },
                        ),
                        modifier = Modifier
                            .width(44.dp)
                            .heightIn(min = 48.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = ch,
                                style = SoundShareThemeTokens.tabular.codeHero,
                                color = colors.inkPeak,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (index == 2) {
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                }
            }
        },
    )
}
