package com.example.soundshare.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
data class SoundShareSpacing(
    val xs: Dp = 4.dp,
    val sm: Dp = 8.dp,
    val gap: Dp = 12.dp,
    val pageMargin: Dp = 16.dp,
    val lg: Dp = 24.dp,
    val xl: Dp = 32.dp,
    val minTouchTarget: Dp = 48.dp,
    val primaryButtonHeight: Dp = 50.dp,
    val sessionBarHeight: Dp = 64.dp,
    val hairline: Dp = 1.dp,
)

val DefaultSoundShareSpacing = SoundShareSpacing()

val SoundShareMaterialShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(20.dp),
)

object SoundShareCorners {
    val sheet = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    val surface = RoundedCornerShape(16.dp)
    val button = RoundedCornerShape(16.dp)
    val speakerTile = RoundedCornerShape(16.dp)
    val chip = RoundedCornerShape(9999.dp)
    val inset = RoundedCornerShape(12.dp)
    val pill = RoundedCornerShape(9999.dp)
}
