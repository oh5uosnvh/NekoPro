package io.nekohasekai.sagernet.ui

import android.view.View

internal object UiPageMotion {
    const val EXTRA_MS = 150L
    const val MIN_SCALE = .96f

    fun scale(visibility: Float): Float = MIN_SCALE + (1f - MIN_SCALE) * visibility

    fun apply(view: View, visibility: Float) {
        val scale = scale(visibility)
        view.alpha = visibility
        view.scaleX = scale
        view.scaleY = scale
    }
}
