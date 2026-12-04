package io.nekohasekai.sagernet.ui

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import kotlin.math.roundToInt

internal class CardLatencyBinding(private val label: TextView) {
    private val spinner = createSpinner()
    private val swap = ContentSwap(label.parent as FrameLayout)
    var isPending = false
        private set
    private var spinnerTint = 0

    private fun paintSpinner(canvas: android.graphics.Canvas) {
        label.context.getDrawable(R.drawable.latency_dots_card)?.mutate()?.apply {
            setTint(spinnerTint)
            setBounds(0, 0, spinner.width, spinner.height)
            draw(canvas)
        }
    }

    fun showPending(tint: Int, animate: Boolean = true) {
        if (isPending) return
        isPending = true
        spinnerTint = tint
        val outgoing = if (label.text.isEmpty()) spinner else label
        swap.change(outgoing, spinner, animate) {
            // Keep the last text measured, so activating the spinner never changes the slot width.
            label.visibility = View.INVISIBLE
            spinner.setTint(tint)
            spinner.setActive(true)
        }
    }

    fun showResult(animate: Boolean, update: () -> Unit) {
        val from = if (isPending) spinner else label
        // A software draw of an AVD before its first hardware frame may permanently
        // switch it to the UI-thread animator. Snapshot the static vector instead.
        swap.change(from, label, animate, paintOutgoing = if (isPending) ::paintSpinner else label::draw) {
            restoreLabel()
            update()
        }
    }

    fun reset() {
        swap.finish()
        restoreLabel()
    }

    private fun restoreLabel() {
        if (!isPending) return
        isPending = false
        spinner.setActive(false)
        label.visibility = View.VISIBLE
    }

    private fun createSpinner(): LatencySpinnerView {
        val size = (14 * label.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        return LatencySpinnerView(label.context, R.drawable.latency_spinner_card).also {
            (label.parent as FrameLayout).addView(it, FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL))
        }
    }
}
