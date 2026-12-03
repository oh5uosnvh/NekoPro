package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Choreographer
import android.view.View
import kotlin.math.cos
import kotlin.math.sin

/** Only this small view rotates. Its dots stay in its display list on hardware canvases. */
internal class LatencySpinnerView(context: Context, private val dotCount: Int) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val x = FloatArray(dotCount) { cos(it * 2 * Math.PI / dotCount).toFloat() }
    private val y = FloatArray(dotCount) { sin(it * 2 * Math.PI / dotCount).toFloat() }
    private var tint = 0xff888888.toInt()
    private var active = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setTint(color: Int) {
        if (tint == color) return
        tint = color
        invalidate()
    }

    fun setActive(value: Boolean) {
        active = value
        visibility = if (value) VISIBLE else INVISIBLE
        syncClock()
    }

    // Ancestor visibility changes also reach this callback.
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncClock()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncClock()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncClock()
    }

    override fun onDetachedFromWindow() {
        Clock.remove(this)
        super.onDetachedFromWindow()
    }

    private fun syncClock() {
        if (active && isAttachedToWindow && isShown && windowVisibility == VISIBLE) Clock.add(this)
        else Clock.remove(this)
    }

    override fun onDraw(canvas: Canvas) {
        val size = minOf(width, height)
        val radius = size * .36f
        val dot = size * .065f
        paint.color = tint
        for (i in 0 until dotCount) {
            paint.alpha = if (dotCount == 8) 55 + i * 25 else (45 + i * 18).coerceAtMost(235)
            canvas.drawCircle(width / 2f + x[i] * radius, height / 2f + y[i] * radius, dot, paint)
        }
    }

    private object Clock : Choreographer.FrameCallback {
        // Indexed iteration does not allocate an iterator every frame. Registration is on main.
        private val spinners = ArrayList<LatencySpinnerView>()

        fun add(spinner: LatencySpinnerView) {
            if (spinner in spinners) return
            spinners.add(spinner)
            if (spinners.size == 1) Choreographer.getInstance().postFrameCallback(this)
        }

        fun remove(spinner: LatencySpinnerView) {
            if (spinners.remove(spinner) && spinners.isEmpty()) Choreographer.getInstance().removeFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            val cardPhase = (frameTimeNanos % 700_000_000L) * (360f / 700_000_000L)
            val stripPhase = (frameTimeNanos % 900_000_000L) * (360f / 900_000_000L)
            for (i in spinners.indices) {
                val spinner = spinners[i]
                spinner.rotation = if (spinner.dotCount == 8) cardPhase else stripPhase
            }
            if (spinners.isNotEmpty()) Choreographer.getInstance().postFrameCallback(this)
        }
    }
}
