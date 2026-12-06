package io.nekohasekai.sagernet.ui

import android.content.Context
import android.provider.Settings
import android.view.View
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.widget.motionEnabled

internal object UiPageMotion {
    const val MIN_SCALE = .982f
    const val INCOMING_FADE_FRACTION = .42f
    val easing = FastOutSlowInInterpolator()

    fun durationMs(): Long = PageTransitionTiming.durationMs(DataStore.pageTransitionSpeed)

    fun enabled(context: Context): Boolean = context.motionEnabled() &&
        Settings.Global.getFloat(context.contentResolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f) > 0f

    fun progress(fraction: Float) = easing.getInterpolation(fraction.coerceIn(0f, 1f))

    // Let the incoming page become the backing early, while the top outgoing page is still visible.
    fun incomingAlpha(fraction: Float) = progress(fraction / INCOMING_FADE_FRACTION)

    fun scale(visibility: Float): Float = MIN_SCALE + (1f - MIN_SCALE) * visibility

    fun apply(view: View, alpha: Float, size: Float = alpha) {
        val scale = scale(size)
        view.alpha = alpha
        view.scaleX = scale
        view.scaleY = scale
    }
}
