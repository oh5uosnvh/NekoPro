package io.nekohasekai.sagernet.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import kotlin.math.roundToInt

/** A right-side rail drawn in viewport coordinates, independent of the text widget's gestures. */
internal class EditorScrollThumb(
    private val host: View,
    private val trackTop: () -> Int,
    private val viewport: () -> Int,
    private val maxScroll: () -> Int,
    private val scrollOffset: () -> Int,
    private val scrollTo: (Int) -> Unit,
    private val lineLabel: (Float) -> String,
) {
    private val context = host.context
    val accent = MaterialColors.getColor(host, R.attr.colorPrimary)
    val gutter = context.editorDp(64)
    private val thumbWidth = context.editorDp(4).toFloat()
    private val slop = context.editorDp(6)
    private val minThumbHeight = context.editorDp(32)
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.editorColor(R.color.large_editor_action_text)
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 10f, context.resources.displayMetrics,
        ).coerceAtMost(context.editorDp(12).toFloat())
    }
    private var ownsGesture = false
    private var pointer = MotionEvent.INVALID_POINTER_ID
    private var grabOffset = 0f
    private val left get() = host.width - gutter + slop.toFloat()

    private fun thumbHeight(viewport: Int, range: Int): Float =
        (viewport * viewport.toFloat() / (viewport + range)).coerceAtLeast(minThumbHeight.toFloat())
            .coerceAtMost(maxOf(minThumbHeight.toFloat(), viewport / 2f)).coerceAtMost(viewport - 1f)

    fun draw(canvas: Canvas, offsetX: Int = 0, offsetY: Int = 0) {
        val range = maxScroll()
        val height = viewport()
        if (range <= 0 || height <= 1) return
        val fraction = scrollOffset().coerceIn(0, range).toFloat() / range
        val size = thumbHeight(height, range)
        val x = left + offsetX
        val y = trackTop() + (height - size) * fraction + offsetY
        canvas.drawRoundRect(x, y, x + thumbWidth, y + size, thumbWidth / 2, thumbWidth / 2, thumbPaint)
        if (pointer == MotionEvent.INVALID_POINTER_ID) return
        val label = lineLabel(fraction)
        if (label.isEmpty()) return
        val labelX = x + thumbWidth + slop
        val baseline = y + (size - labelPaint.ascent() - labelPaint.descent()) / 2f
        val available = host.width + offsetX - labelX - slop
        if (available > 0) {
            val scale = (available / labelPaint.measureText(label)).coerceAtMost(1f)
            canvas.save()
            canvas.scale(scale, 1f, labelX, baseline)
            canvas.drawText(label, labelX, baseline, labelPaint)
            canvas.restore()
        }
    }

    /** Returns true only for the stream that starts on the thumb. */
    fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val range = maxScroll()
        val height = viewport()
        if (action == MotionEvent.ACTION_DOWN) {
            if (ownsGesture) reset()
            if (!host.isEnabled || range <= 0 || height <= 1) return false
            val size = thumbHeight(height, range)
            val fraction = scrollOffset().coerceIn(0, range).toFloat() / range
            val top = trackTop() + (height - size) * fraction
            if (event.x !in (left - slop)..(left + thumbWidth + 2 * slop) ||
                event.y !in (top - slop)..(top + size + slop)) return false
            ownsGesture = true
            pointer = event.getPointerId(0)
            grabOffset = event.y - top
            host.parent?.requestDisallowInterceptTouchEvent(true)
            host.invalidate()
        }
        if (!ownsGesture) return false
        val index = event.findPointerIndex(pointer)
        when (action) {
            MotionEvent.ACTION_MOVE -> if (index >= 0 && range > 0 && height > 1) {
                val travel = height - thumbHeight(height, range)
                val fraction = (event.getY(index) - grabOffset - trackTop()) / travel
                scrollTo((fraction.coerceIn(0f, 1f) * range).roundToInt())
                host.invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> reset()
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == index) release()
        }
        return true
    }

    fun reset() {
        ownsGesture = false
        release()
    }

    private fun release() {
        pointer = MotionEvent.INVALID_POINTER_ID
        host.invalidate()
    }
}
