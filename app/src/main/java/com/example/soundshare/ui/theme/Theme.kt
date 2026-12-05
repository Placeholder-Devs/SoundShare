package com.example.soundshare.ui.theme

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

enum class SoundShareThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

val LocalSoundShareColors = staticCompositionLocalOf { DarkSoundShareColors }
val LocalSoundShareSpacing = staticCompositionLocalOf { DefaultSoundShareSpacing }
val LocalSoundShareTabular = staticCompositionLocalOf { SoundShareTabularTypography }
val LocalSoundShareErgonomics = staticCompositionLocalOf { SoundShareErgonomics() }
val LocalSoundShareMotion = staticCompositionLocalOf { SoundShareMotionScheme() }
val LocalReducedMotion = staticCompositionLocalOf { false }

private fun SoundShareColors.toMaterialColorScheme() = if (isDark) {
    darkColorScheme(
        primary = inkPrimary,
        onPrimary = onPrimaryFill,
        primaryContainer = bgElevated,
        onPrimaryContainer = inkPeak,
        secondary = inkSecondary,
        onSecondary = onPrimaryFill,
        secondaryContainer = bgSurface,
        onSecondaryContainer = inkPrimary,
        tertiary = ledSuccess,
        onTertiary = onPrimaryFill,
        background = bgCanvas,
        onBackground = inkPrimary,
        surface = bgSurface,
        onSurface = inkPrimary,
        surfaceVariant = bgElevated,
        onSurfaceVariant = inkSecondary,
        surfaceContainerLowest = bgRecessed,
        surfaceContainerLow = bgCanvas,
        surfaceContainer = bgSurface,
        surfaceContainerHigh = bgElevated,
        surfaceContainerHighest = bgElevated,
        outline = border,
        outlineVariant = border,
        error = ledError,
        onError = onPrimaryFill,
        scrim = scrim,
    )
} else {
    lightColorScheme(
        primary = inkPrimary,
        onPrimary = onPrimaryFill,
        primaryContainer = bgElevated,
        onPrimaryContainer = inkPeak,
        secondary = inkSecondary,
        onSecondary = onPrimaryFill,
        secondaryContainer = bgSurface,
        onSecondaryContainer = inkPrimary,
        tertiary = ledSuccess,
        onTertiary = onPrimaryFill,
        background = bgCanvas,
        onBackground = inkPrimary,
        surface = bgSurface,
        onSurface = inkPrimary,
        surfaceVariant = bgElevated,
        onSurfaceVariant = inkSecondary,
        surfaceContainerLowest = bgRecessed,
        surfaceContainerLow = bgCanvas,
        surfaceContainer = bgSurface,
        surfaceContainerHigh = bgElevated,
        surfaceContainerHighest = bgElevated,
        outline = border,
        outlineVariant = border,
        error = ledError,
        onError = onPrimaryFill,
        scrim = scrim,
    )
}

@Composable
fun SoundShareTheme(
    themeMode: SoundShareThemeMode = SoundShareThemeMode.DARK,
    ergonomics: SoundShareErgonomics = SoundShareErgonomics(),
    reducedMotion: Boolean = isSystemReducedMotion(LocalContext.current),
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode) {
        SoundShareThemeMode.SYSTEM -> isSystemInDarkTheme()
        SoundShareThemeMode.LIGHT -> false
        SoundShareThemeMode.DARK -> true
    }
    val colors = if (dark) DarkSoundShareColors else LightSoundShareColors
    val motion = SoundShareMotionScheme(reducedMotion = reducedMotion)

    CompositionLocalProvider(
        LocalSoundShareColors provides colors,
        LocalSoundShareSpacing provides DefaultSoundShareSpacing,
        LocalSoundShareTabular provides SoundShareTabularTypography,
        LocalSoundShareErgonomics provides ergonomics,
        LocalSoundShareMotion provides motion,
        LocalReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colors.toMaterialColorScheme(),
            typography = SoundShareTypography,
            shapes = SoundShareMaterialShapes,
            content = content,
        )
    }
}

object SoundShareThemeTokens {
    val colors: SoundShareColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSoundShareColors.current

    val spacing: SoundShareSpacing
        @Composable
        @ReadOnlyComposable
        get() = LocalSoundShareSpacing.current

    val tabular: SoundShareTabularStyles
        @Composable
        @ReadOnlyComposable
        get() = LocalSoundShareTabular.current

    val ergonomics: SoundShareErgonomics
        @Composable
        @ReadOnlyComposable
        get() = LocalSoundShareErgonomics.current

    val motion: SoundShareMotionScheme
        @Composable
        @ReadOnlyComposable
        get() = LocalSoundShareMotion.current

    val reducedMotion: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalReducedMotion.current
}

private fun isSystemReducedMotion(context: Context): Boolean = try {
    Settings.Global.getFloat(
        context.contentResolver,
        Settings.Global.ANIMATOR_DURATION_SCALE,
        1f,
    ) == 0f
} catch (_: Throwable) {
    false
}
