package com.example.soundshare.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/**
 * Hardware-minimal monochrome color palette ("Cool Obsidian + Warm Bone" in dark mode,
 * "Warm Stone" in light mode) with 2% hardware-LED semantic accents.
 */
@Immutable
data class SoundShareColors(
    val isDark: Boolean,
    val bgRecessed: Color,
    val bgCanvas: Color,
    val bgSurface: Color,
    val bgElevated: Color,
    val border: Color,
    val inkMuted: Color,
    val inkSecondary: Color,
    val inkPrimary: Color,
    val inkPeak: Color,
    val onPrimaryFill: Color,
    val ledSuccess: Color,
    val ledWarning: Color,
    val ledError: Color,
    val scrim: Color,
    val toneBase: Color = bgSurface,
    val toneRaised: Color = bgElevated,
    val toneHighlight: Color = bgElevated,
)

val DarkSoundShareColors = SoundShareColors(
    isDark = true,
    bgRecessed = Color(0xFF07090A),
    bgCanvas = Color(0xFF0D1112),
    bgSurface = Color(0xFF14191B),
    bgElevated = Color(0xFF1D2326),
    border = Color(0xFF282F32),
    inkMuted = Color(0xFF6F6D6E),
    inkSecondary = Color(0xFF9A9592),
    inkPrimary = Color(0xFFCAC1BC),
    inkPeak = Color(0xFFEAE5E1),
    onPrimaryFill = Color(0xFF0D1112),
    ledSuccess = Color(0xFF6B9E78),
    ledWarning = Color(0xFFC49A52),
    ledError = Color(0xFFB8544A),
    scrim = Color(0xB307090A),
    toneBase = Color(0xFF121516),
    toneRaised = Color(0xFF181C1E),
    toneHighlight = Color(0xFF202528),
)

val LightSoundShareColors = SoundShareColors(
    isDark = false,
    bgRecessed = Color(0xFFE6E0D8),
    bgCanvas = Color(0xFFF4F0EA),
    bgSurface = Color(0xFFFCF9F5),
    bgElevated = Color(0xFFEBE6DE),
    border = Color(0xFFCFC7BC),
    inkMuted = Color(0xFF6B655E),
    inkSecondary = Color(0xFF554F49),
    inkPrimary = Color(0xFF1C1A18),
    inkPeak = Color(0xFF0D1112),
    onPrimaryFill = Color(0xFFFCF9F5),
    ledSuccess = Color(0xFF3A6E47),
    ledWarning = Color(0xFF8A6118),
    ledError = Color(0xFF9E3930),
    scrim = Color(0x800D1112),
    toneBase = Color(0xFFFBF8F3),
    toneRaised = Color(0xFFF1ECE4),
    toneHighlight = Color(0xFFE6E0D7),
)
