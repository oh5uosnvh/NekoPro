package io.nekohasekai.sagernet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import androidx.core.content.ContextCompat
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Visual-only backing when replacing content in-place; does not retain the old view tree. */
internal class OutgoingPageLayer private constructor(
    private val host: View,
    private val drawable: BitmapDrawable,
    private val bounds: Rect,
) {
    fun render(remaining: Float) {
        val scale = UiPageMotion.scale(remaining)
        val dx = (bounds.width() * (1f - scale) / 2f).roundToInt()
        val dy = (bounds.height() * (1f - scale) / 2f).roundToInt()
        drawable.setBounds(bounds.left + dx, bounds.top + dy, bounds.right - dx, bounds.bottom - dy)
        drawable.alpha = (255 * remaining).roundToInt()
    }

    fun remove() = host.overlay.remove(drawable)

    companion object {
        private const val MAX_PIXELS = 1_500_000.0

        fun capture(view: View): OutgoingPageLayer? {
            val host = view.parent as? View ?: return null
            if (!view.isLaidOut || !view.isShown || view.width <= 0 || view.height <= 0) return null
            val sample = sqrt(MAX_PIXELS / (view.width.toDouble() * view.height)).coerceAtMost(1.0)
            val bitmap = Bitmap.createBitmap((view.width * sample).roundToInt().coerceAtLeast(1),
                (view.height * sample).roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(ContextCompat.getColor(view.context, R.color.surge_canvas))
            view.draw(Canvas(bitmap).apply { scale(bitmap.width.toFloat() / view.width, bitmap.height.toFloat() / view.height) })
            val bounds = Rect(view.left, view.top, view.right, view.bottom)
            val drawable = BitmapDrawable(host.resources, bitmap).apply {
                isFilterBitmap = true
                this.bounds = bounds
            }
            host.overlay.add(drawable)
            return OutgoingPageLayer(host, drawable, bounds)
        }
    }
}
