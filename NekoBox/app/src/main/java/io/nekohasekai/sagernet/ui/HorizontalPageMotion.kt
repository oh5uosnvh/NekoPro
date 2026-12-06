package io.nekohasekai.sagernet.ui

import kotlin.math.PI
import kotlin.math.exp

/** Geometry is expressed in logical widths (positive = toward end), then mirrored for RTL. */
internal enum class HorizontalPageMotion(
    val durationMs: Long,
    private val enterFrom: Float,
    private val exitTo: Float,
    val incomingOnTop: Boolean,
) {
    NEXT(300, 1f, -1f, true),
    PREVIOUS(300, -1f, 1f, true),
    PUSH(449, 1f, -.3f, true),
    POP(449, -.3f, 1f, false);

    val isRoute: Boolean get() = this == PUSH || this == POP

    fun translation(enter: Boolean, progress: Float, width: Int, rtl: Boolean): Float {
        val fraction = if (enter) enterFrom * (1f - progress) else exitTo * progress
        return fraction * width * if (rtl) -1 else 1
    }

    fun progress(fraction: Float): Float {
        if (fraction <= 0f) return 0f
        if (fraction >= 1f) return 1f
        if (!isRoute) return fraction // The tab animator uses a platform PathInterpolator.
        // Prism CardRouteMixin: critically damped 0.3 s spring launched at 9 widths/s.
        // 449 ms is the first millisecond below its distance and velocity tolerances.
        val t = fraction.toDouble() * durationMs / 1000.0
        val omega = 2 * PI / .3
        return (1 - (1 + (omega - 9) * t) * exp(-omega * t)).toFloat()
    }

    companion object {
        fun between(from: Int, to: Int): HorizontalPageMotion = if (to < from) PREVIOUS else NEXT
    }
}
