package com.example.soundshare.ui.binaural

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.soundshare.R
import com.example.soundshare.ui.theme.SoundShareColors
import com.example.soundshare.ui.theme.SoundShareCorners

/** How many delivered Atmos elements fall in each Dolby category. */
data class AtmosElementCounts(
    val objects: Int = 0,
    val staticObjects: Int = 0,
    val bed: Int = 0,
)

/**
 * Elements the room views draw. Bed elements are shown until Mute Bed is on; objects always are.
 */
fun List<AtmosObjectState>.visibleAtmosElements(muteBedActive: Boolean): List<AtmosObjectState> =
    filter { it.active && !(muteBedActive && it.isBed) }

fun List<AtmosObjectState>.atmosElementCounts(): AtmosElementCounts {
    var objects = 0
    var staticObjects = 0
    var bed = 0
    forEach {
        if (!it.active) return@forEach
        when (it.kind) {
            AtmosElementKind.DYNAMIC_OBJECT -> objects++
            AtmosElementKind.STATIC_OBJECT -> staticObjects++
            AtmosElementKind.BED -> bed++
        }
    }
    return AtmosElementCounts(objects = objects, staticObjects = staticObjects, bed = bed)
}

/**
 * Element colour. Objects use the Dolby Renderer's object yellow (here the theme's amber);
 * bed elements are channel content and take a neutral tone so they read as the room's bed.
 */
fun atmosElementColor(kind: AtmosElementKind, colors: SoundShareColors): Color = when (kind) {
    AtmosElementKind.DYNAMIC_OBJECT, AtmosElementKind.STATIC_OBJECT -> colors.ledWarning
    AtmosElementKind.BED -> colors.inkSecondary
}

/**
 * Speaker level colour on the Dolby Renderer meter scale: green from -93 dB, yellow from
 * -20 dB, orange from -6 dB, red at 0 dB.
 */
fun dolbyMeterColor(levelDb: Float, colors: SoundShareColors): Color = when {
    !levelDb.isFinite() || levelDb < DOLBY_METER_YELLOW_DB -> colors.ledSuccess
    levelDb < DOLBY_METER_ORANGE_DB -> colors.ledWarning
    levelDb < DOLBY_METER_RED_DB -> lerp(colors.ledWarning, colors.ledError, 0.5f)
    else -> colors.ledError
}

private const val DOLBY_METER_YELLOW_DB = -20f
private const val DOLBY_METER_ORANGE_DB = -6f
private const val DOLBY_METER_RED_DB = 0f

/** Glyph shared by the room views and the legend. */
enum class AtmosGlyph { OBJECT, STATIC_OBJECT, IDLE_OBJECT, BED }

fun AtmosObjectState.glyph(): AtmosGlyph = when {
    kind == AtmosElementKind.BED -> AtmosGlyph.BED
    kind == AtmosElementKind.STATIC_OBJECT -> AtmosGlyph.STATIC_OBJECT
    isIdle -> AtmosGlyph.IDLE_OBJECT
    else -> AtmosGlyph.OBJECT
}

/**
 * Legend for the Dolby element categories in the room: objects (moving, yellow, with trails),
 * static objects (yellow, ringed, no trail) and bed elements (neutral rings at speaker positions).
 */
@Composable
fun AtmosElementLegend(
    counts: AtmosElementCounts,
    muteBedActive: Boolean,
    colors: SoundShareColors,
    modifier: Modifier = Modifier,
) {
    val cd = stringResource(
        R.string.binaural_atmos_legend_cd,
        counts.objects,
        counts.staticObjects,
        counts.bed,
    )
    Surface(
        shape = SoundShareCorners.pill,
        color = colors.bgSurface.copy(alpha = 0.86f),
        border = BorderStroke(1.dp, colors.border.copy(alpha = 0.72f)),
        modifier = modifier.semantics { contentDescription = cd },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            LegendEntry(AtmosGlyph.OBJECT, stringResource(R.string.binaural_atmos_legend_objects, counts.objects), colors)
            if (counts.staticObjects > 0) {
                LegendEntry(
                    AtmosGlyph.STATIC_OBJECT,
                    stringResource(R.string.binaural_atmos_legend_static, counts.staticObjects),
                    colors,
                )
            }
            LegendEntry(
                glyph = AtmosGlyph.BED,
                label = stringResource(
                    if (muteBedActive) R.string.binaural_atmos_legend_bed_muted else R.string.binaural_atmos_legend_bed,
                    counts.bed,
                ),
                colors = colors,
                dimmed = muteBedActive,
            )
        }
    }
}

@Composable
private fun LegendEntry(
    glyph: AtmosGlyph,
    label: String,
    colors: SoundShareColors,
    dimmed: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        AtmosGlyphIcon(glyph = glyph, colors = colors, modifier = Modifier.size(9.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (dimmed) colors.inkMuted else colors.inkPeak,
            maxLines = 1,
        )
    }
}

@Composable
fun AtmosGlyphIcon(glyph: AtmosGlyph, colors: SoundShareColors, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val r = size.minDimension / 2f
        val stroke = Stroke(width = 1.4.dp.toPx())
        when (glyph) {
            AtmosGlyph.OBJECT -> drawCircle(color = colors.ledWarning, radius = r)
            AtmosGlyph.STATIC_OBJECT -> {
                drawCircle(color = colors.ledWarning, radius = r * 0.62f)
                drawCircle(color = colors.ledWarning, radius = r - stroke.width / 2f, style = stroke)
            }
            AtmosGlyph.IDLE_OBJECT -> drawCircle(
                color = colors.ledWarning,
                radius = r - stroke.width / 2f,
                style = stroke,
            )
            AtmosGlyph.BED -> drawCircle(
                color = colors.inkSecondary,
                radius = r - stroke.width / 2f,
                style = stroke,
            )
        }
    }
}
