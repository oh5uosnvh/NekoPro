package io.nekohasekai.sagernet.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import kotlin.math.roundToInt

internal class CardLatencyBinding(private val label: TextView) {
    private val spinner = createSpinner()
    private var pending = false

    fun showPending(tint: Int) {
        if (pending) return
        label.animate().cancel()
        label.alpha = 1f
        pending = true
        // Keep the last text measured, so activating the spinner never changes the slot width.
        label.visibility = View.INVISIBLE
        spinner.setTint(tint)
        spinner.setActive(true)
    }

    fun showResult(fade: Boolean = false) {
        if (!pending) return
        reset()
        if (fade && label.isAttachedToWindow && label.isShown) {
            label.alpha = 0f
            label.animate().alpha(1f).setDuration(150L).start()
        }
    }

    fun reset() {
        label.animate().cancel()
        label.alpha = 1f
        if (!pending) return
        pending = false
        spinner.setActive(false)
        label.visibility = View.VISIBLE
    }

    private fun createSpinner(): LatencySpinnerView {
        val size = (14 * label.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        return LatencySpinnerView(label.context, 8).also {
            it.setActive(false)
            (label.parent as FrameLayout).addView(it, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }
}
