package com.example.soundshare.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Immutable

/**
 * Event-driven motion specifications (ui_ux.md §6):
 * - 150-200ms small state transitions
 * - 300ms layout transitions
 * - <= 500ms blocking transitions
 * - 150ms calibration chirp pulse
 * - 700ms hold-to-stop progress fill
 * - Under reduced motion (animatorScale == 0), uses instant / plain crossfade specs without springs.
 */
object SoundShareMotion {
    const val FAST_MS = 160
    const val STANDARD_MS = 300
    const val BLOCKING_MS = 450
    const val CHIRP_PULSE_MS = 150
    const val HOLD_TO_STOP_MS = 700
    const val DISCOVERY_SHIMMER_MAX_MS = 30_000L

    val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

    fun <T> fastSpec(reducedMotion: Boolean): FiniteAnimationSpec<T> =
        tween(durationMillis = if (reducedMotion) 0 else FAST_MS, easing = StandardEasing)

    fun <T> layoutSpec(reducedMotion: Boolean): FiniteAnimationSpec<T> =
        tween(durationMillis = if (reducedMotion) 0 else STANDARD_MS, easing = StandardEasing)

    fun <T> springJoinSpec(reducedMotion: Boolean): FiniteAnimationSpec<T> =
        if (reducedMotion) {
            tween(durationMillis = 0)
        } else {
            spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)
        }
}

@Immutable
data class SoundShareMotionScheme(
    val reducedMotion: Boolean = false,
) {
    fun <T> fast(): FiniteAnimationSpec<T> = SoundShareMotion.fastSpec(reducedMotion)
    fun <T> layout(): FiniteAnimationSpec<T> = SoundShareMotion.layoutSpec(reducedMotion)
    fun <T> springJoin(): FiniteAnimationSpec<T> = SoundShareMotion.springJoinSpec(reducedMotion)
}

@Immutable
data class SoundShareErgonomics(
    val isLeftHanded: Boolean = false,
    val reachMode: Boolean = true,
)
