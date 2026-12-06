package io.nekohasekai.sagernet.ui

import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

internal object UiPageMotion {
    const val EXIT_MS = 90L
    const val ENTER_MS = 150L
    const val TOTAL_MS = EXIT_MS + ENTER_MS
    const val MIN_SCALE = .96f
    val easing = FastOutSlowInInterpolator()

    fun phase(fraction: Float, enter: Boolean): Float {
        val elapsed = fraction * TOTAL_MS
        val progress = if (enter) (elapsed - EXIT_MS) / ENTER_MS else elapsed / EXIT_MS
        return easing.getInterpolation(progress.coerceIn(0f, 1f))
    }

    fun scale(visibility: Float): Float = MIN_SCALE + (1f - MIN_SCALE) * visibility

    fun apply(view: View, visibility: Float) {
        val scale = scale(visibility)
        view.alpha = visibility
        view.scaleX = scale
        view.scaleY = scale
    }
}
