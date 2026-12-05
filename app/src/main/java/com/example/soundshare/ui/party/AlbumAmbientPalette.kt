package com.example.soundshare.ui.party

import android.graphics.Bitmap
import androidx.annotation.VisibleForTesting
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.example.soundshare.ui.theme.SoundShareThemeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max

/**
 * Extracted ambient backdrop palette for an active media track.
 *
 * When [isActive] is `false`, all three tones match the default canvas color so the
 * idle UI background stays untouched.
 */
@Immutable
data class AmbientBackdropColors(
    val primary: Color,
    val secondary: Color,
    val tertiary: Color,
    val isActive: Boolean = false,
) {
    companion object {
        fun default(baseColor: Color): AmbientBackdropColors =
            AmbientBackdropColors(
                primary = baseColor,
                secondary = baseColor,
                tertiary = baseColor,
                isActive = false,
            )
    }
}

/**
 * Luminance and saturation guardrails so bright, white, or neon album artwork never
 * degrades text/control contrast on dark surfaces.
 */
object PaletteGuardrails {
    const val MIN_CHROMATIC_SATURATION = 0.18f
    const val MAX_CHROMATIC_SATURATION = 0.56f
    const val NEUTRAL_SATURATION_THRESHOLD = 0.08f
    const val MIN_AMBIENT_LIGHTNESS = 0.11f
    const val MAX_AMBIENT_LIGHTNESS = 0.24f
    const val MIN_DEEP_LIGHTNESS = 0.08f
    const val MAX_DEEP_LIGHTNESS = 0.19f

    fun clampSwatch(
        argb: Int,
        minLightness: Float = MIN_AMBIENT_LIGHTNESS,
        maxLightness: Float = MAX_AMBIENT_LIGHTNESS,
        saturationBoost: Float = 1f,
    ): Color {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(argb, hsl)

        // Preserve neutral grayscale covers instead of injecting synthetic hue.
        hsl[1] = if (hsl[1] <= NEUTRAL_SATURATION_THRESHOLD) {
            hsl[1].coerceIn(0f, NEUTRAL_SATURATION_THRESHOLD)
        } else {
            (hsl[1] * saturationBoost).coerceIn(MIN_CHROMATIC_SATURATION, MAX_CHROMATIC_SATURATION)
        }
        hsl[2] = hsl[2].coerceIn(minLightness, maxLightness)
        return Color(ColorUtils.HSLToColor(hsl))
    }

    fun blendWithScrim(
        ambientColor: Color,
        scrimColor: Color,
        ambientWeight: Float = 0.72f,
    ): Color {
        val blendedArgb = ColorUtils.blendARGB(
            scrimColor.toArgb(),
            ambientColor.toArgb(),
            ambientWeight.coerceIn(0f, 1f),
        )
        return Color(blendedArgb)
    }
}

/**
 * Off-main-thread AndroidX [Palette] extractor with deterministic fallbacks and an
 * in-memory LRU cache keyed by track + artwork signature so extraction runs once per track.
 */
class AlbumAmbientPaletteExtractor(
    private val maxCacheEntries: Int = DEFAULT_CACHE_SIZE,
    private val paletteFactory: (Bitmap) -> Palette = { bitmap ->
        Palette.from(bitmap)
            .clearFilters()
            .maximumColorCount(16)
            .generate()
    },
) {
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, AmbientBackdropColors>(
        maxCacheEntries,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AmbientBackdropColors>?): Boolean {
            return size > maxCacheEntries
        }
    }

    fun getCached(
        trackKey: String?,
        bitmap: Bitmap?,
    ): AmbientBackdropColors? {
        if (bitmap == null || bitmap.isRecycled) return null
        val key = buildCacheKey(trackKey, bitmap)
        synchronized(cacheLock) {
            return cache[key]
        }
    }

    suspend fun extract(
        trackKey: String?,
        bitmap: Bitmap?,
        defaultBaseColor: Color,
    ): AmbientBackdropColors {
        if (bitmap == null || bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
            return AmbientBackdropColors.default(defaultBaseColor)
        }
        val key = buildCacheKey(trackKey, bitmap)
        synchronized(cacheLock) {
            cache[key]?.let { return it }
        }
        val computed = withContext(Dispatchers.Default) {
            extractBlocking(bitmap = bitmap, defaultBaseColor = defaultBaseColor)
        }
        synchronized(cacheLock) {
            cache[key] = computed
        }
        return computed
    }

    @VisibleForTesting
    internal fun extractBlocking(
        bitmap: Bitmap,
        defaultBaseColor: Color,
    ): AmbientBackdropColors {
        if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0 || !hasVisiblePixels(bitmap)) {
            return AmbientBackdropColors.default(defaultBaseColor)
        }
        val palette = runCatching { paletteFactory(bitmap) }.getOrNull()
            ?: return AmbientBackdropColors.default(defaultBaseColor)
        return fromPalette(palette = palette, defaultBaseColor = defaultBaseColor)
    }

    private fun hasVisiblePixels(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        val steps = 5
        for (xi in 0..steps) {
            val x = ((w - 1) * xi / steps).coerceIn(0, w - 1)
            for (yi in 0..steps) {
                val y = ((h - 1) * yi / steps).coerceIn(0, h - 1)
                if (android.graphics.Color.alpha(bitmap.getPixel(x, y)) >= 16) {
                    return true
                }
            }
        }
        return false
    }

    @VisibleForTesting
    internal fun fromPalette(
        palette: Palette,
        defaultBaseColor: Color,
    ): AmbientBackdropColors {
        // Priority specified for ambient playback backdrops:
        // dark vibrant -> dark muted -> muted, then controlled fallbacks.
        val prioritizedRgb = listOfNotNull(
            palette.darkVibrantSwatch?.rgb,
            palette.darkMutedSwatch?.rgb,
            palette.mutedSwatch?.rgb,
            palette.dominantSwatch?.rgb,
            palette.vibrantSwatch?.rgb,
            palette.lightMutedSwatch?.rgb,
        ).distinct()

        if (prioritizedRgb.isEmpty()) {
            return AmbientBackdropColors.default(defaultBaseColor)
        }

        val firstRgb = prioritizedRgb[0]
        val secondRgb = prioritizedRgb.getOrElse(1) { firstRgb }
        val thirdRgb = prioritizedRgb.getOrElse(2) { secondRgb }
        val isLightBase = defaultBaseColor.luminance() > 0.5f

        val primary = if (isLightBase) {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = firstRgb,
                    minLightness = 0.85f,
                    maxLightness = 0.92f,
                    saturationBoost = 0.65f,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = 0.65f,
            )
        } else {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = firstRgb,
                    minLightness = PaletteGuardrails.MIN_AMBIENT_LIGHTNESS,
                    maxLightness = PaletteGuardrails.MAX_AMBIENT_LIGHTNESS,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = 0.80f,
            )
        }
        val secondary = if (isLightBase) {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = secondRgb,
                    minLightness = 0.86f,
                    maxLightness = 0.93f,
                    saturationBoost = 0.60f,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = if (prioritizedRgb.size >= 2) 0.60f else 0.45f,
            )
        } else {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = secondRgb,
                    minLightness = PaletteGuardrails.MIN_AMBIENT_LIGHTNESS,
                    maxLightness = PaletteGuardrails.MAX_AMBIENT_LIGHTNESS - 0.02f,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = if (prioritizedRgb.size >= 2) 0.76f else 0.56f,
            )
        }
        val tertiary = if (isLightBase) {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = thirdRgb,
                    minLightness = 0.88f,
                    maxLightness = 0.94f,
                    saturationBoost = 0.55f,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = if (prioritizedRgb.size >= 3) 0.52f else 0.35f,
            )
        } else {
            PaletteGuardrails.blendWithScrim(
                ambientColor = PaletteGuardrails.clampSwatch(
                    argb = thirdRgb,
                    minLightness = PaletteGuardrails.MIN_DEEP_LIGHTNESS,
                    maxLightness = PaletteGuardrails.MAX_DEEP_LIGHTNESS,
                ),
                scrimColor = defaultBaseColor,
                ambientWeight = if (prioritizedRgb.size >= 3) 0.72f else 0.44f,
            )
        }

        return AmbientBackdropColors(
            primary = primary,
            secondary = secondary,
            tertiary = tertiary,
            isActive = true,
        )
    }

    @VisibleForTesting
    internal fun buildCacheKey(
        trackKey: String?,
        bitmap: Bitmap,
    ): String {
        val safeTrack = trackKey?.takeIf { it.isNotBlank() } ?: "anon"
        val sampleHash = sampleBitmapSignature(bitmap)
        return "$safeTrack|${bitmap.width}x${bitmap.height}|$sampleHash"
    }

    @VisibleForTesting
    internal fun clearCache() {
        synchronized(cacheLock) {
            cache.clear()
        }
    }

    private fun sampleBitmapSignature(bitmap: Bitmap): Int {
        val w = bitmap.width
        val h = bitmap.height
        val xs = intArrayOf(0, w / 4, w / 2, (w * 3) / 4, max(0, w - 1))
        val ys = intArrayOf(0, h / 4, h / 2, (h * 3) / 4, max(0, h - 1))
        var hash = 17
        for (i in xs.indices) {
            val px = xs[i].coerceIn(0, w - 1)
            val py = ys[i].coerceIn(0, h - 1)
            val pixel = runCatching { bitmap.getPixel(px, py) }.getOrDefault(0)
            hash = 31 * hash + pixel
        }
        return hash
    }

    companion object {
        const val DEFAULT_CACHE_SIZE = 24
        val Default = AlbumAmbientPaletteExtractor()
    }
}

val LocalHasRootAmbientBackdrop = staticCompositionLocalOf { false }
val LocalHasRootMediaBar = staticCompositionLocalOf { false }
val LocalRootAmbientPalette = staticCompositionLocalOf<AmbientBackdropColors?> { null }

fun isArtworkErrored(
    bitmap: Bitmap?,
    explicitError: Boolean,
): Boolean = explicitError || (bitmap != null && (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0))

private const val BACKDROP_CROSSFADE_DURATION_MS = 700

/**
 * Extracts and smoothly animates ambient background colors for an active track.
 * Reverts smoothly to [defaultBaseColor] whenever [isActive] is false, [isAlbumArtError] is true,
 * or [albumArt] is null.
 */
@Composable
fun rememberAmbientBackdropColors(
    trackKey: String?,
    albumArt: Bitmap?,
    isActive: Boolean,
    isAlbumArtError: Boolean = false,
    defaultBaseColor: Color = SoundShareThemeTokens.colors.bgCanvas,
    extractor: AlbumAmbientPaletteExtractor = AlbumAmbientPaletteExtractor.Default,
): AmbientBackdropColors {
    val errored = isArtworkErrored(albumArt, isAlbumArtError)
    val activeBitmap = if (isActive && !errored && albumArt != null) albumArt else null
    var targetPalette by remember(trackKey, activeBitmap, isActive, defaultBaseColor) {
        mutableStateOf(
            if (!isActive || activeBitmap == null) {
                AmbientBackdropColors.default(defaultBaseColor)
            } else {
                extractor.getCached(trackKey, activeBitmap)
                    ?: AmbientBackdropColors.default(defaultBaseColor)
            },
        )
    }

    LaunchedEffect(trackKey, activeBitmap, isActive, defaultBaseColor) {
        targetPalette = if (!isActive || activeBitmap == null) {
            AmbientBackdropColors.default(defaultBaseColor)
        } else {
            extractor.extract(
                trackKey = trackKey,
                bitmap = activeBitmap,
                defaultBaseColor = defaultBaseColor,
            )
        }
    }

    val durationMs = if (SoundShareThemeTokens.reducedMotion) 0 else BACKDROP_CROSSFADE_DURATION_MS
    val colorSpec = tween<Color>(
        durationMillis = durationMs,
        easing = FastOutSlowInEasing,
    )
    val animatedPrimary by animateColorAsState(
        targetValue = targetPalette.primary,
        animationSpec = colorSpec,
        label = "ambientPrimary",
    )
    val animatedSecondary by animateColorAsState(
        targetValue = targetPalette.secondary,
        animationSpec = colorSpec,
        label = "ambientSecondary",
    )
    val animatedTertiary by animateColorAsState(
        targetValue = targetPalette.tertiary,
        animationSpec = colorSpec,
        label = "ambientTertiary",
    )

    return AmbientBackdropColors(
        primary = animatedPrimary,
        secondary = animatedSecondary,
        tertiary = animatedTertiary,
        isActive = targetPalette.isActive,
    )
}

/**
 * Glassy multi-stop ambient backdrop rendered over [baseColor] without heavy full-screen blur.
 *
 * When [backdropColors] has settled to the default idle palette ([baseColor] across all stops),
 * only [baseColor] is painted so the default idle background remains completely unchanged.
 */
@Composable
fun GlassyAmbientBackdrop(
    backdropColors: AmbientBackdropColors,
    modifier: Modifier = Modifier,
    baseColor: Color = SoundShareThemeTokens.colors.bgCanvas,
) {
    val durationMs = if (SoundShareThemeTokens.reducedMotion) 0 else BACKDROP_CROSSFADE_DURATION_MS
    val glowStrength by animateFloatAsState(
        targetValue = if (backdropColors.isActive) 1f else 0f,
        animationSpec = tween(
            durationMillis = durationMs,
            easing = FastOutSlowInEasing,
        ),
        label = "ambientGlowStrength",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(baseColor)
            .drawBehind {
                if (glowStrength <= 0.005f) return@drawBehind
                val maxDim = max(size.width, size.height).coerceAtLeast(1f)

                // Layered multi-stop color washes with soft radial falloff.
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            backdropColors.primary.copy(alpha = 0.90f * glowStrength),
                            backdropColors.primary.copy(alpha = 0.42f * glowStrength),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.22f, size.height * 0.20f),
                        radius = maxDim * 0.85f,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            backdropColors.secondary.copy(alpha = 0.82f * glowStrength),
                            backdropColors.secondary.copy(alpha = 0.34f * glowStrength),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.84f, size.height * 0.44f),
                        radius = maxDim * 0.78f,
                    ),
                )
                drawRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            backdropColors.tertiary.copy(alpha = 0.78f * glowStrength),
                            backdropColors.tertiary.copy(alpha = 0.28f * glowStrength),
                            Color.Transparent,
                        ),
                        center = Offset(size.width * 0.32f, size.height * 0.86f),
                        radius = maxDim * 0.80f,
                    ),
                )

                // Protective dark scrim preserving contrast behind cards, controls, and lyrics.
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            baseColor.copy(alpha = 0.34f * glowStrength),
                            baseColor.copy(alpha = 0.24f * glowStrength),
                            baseColor.copy(alpha = 0.48f * glowStrength),
                        ),
                    ),
                )

                // Subtle diagonal specular glass sheen for translucent depth without blur cost.
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color.White.copy(alpha = 0.055f * glowStrength),
                            Color.White.copy(alpha = 0.018f * glowStrength),
                            Color.Transparent,
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(size.width * 0.85f, size.height * 0.65f),
                    ),
                )
            },
    )
}
