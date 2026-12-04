package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.LatencySpinnerView
import io.nekohasekai.sagernet.widget.canAnimateContent
import kotlin.math.roundToInt

internal class CardLatencyBinding(private val label: TextView) : View.OnAttachStateChangeListener {
    private val spinner = createSpinner()
    private val swap = ContentSwap(label.parent as FrameLayout)
    private var retiringLabel: ValueAnimator? = null
    var isPending = false
        private set
    private var spinnerTint = 0

    init { label.addOnAttachStateChangeListener(this) }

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
        spinner.setTint(tint)
        // Use the real text for its exit, preserving partial opacity if the previous result
        // is still entering. A bitmap ghost could previously be dropped on interrupted swaps.
        val hasOldResult = label.text.isNotEmpty() && label.width > 0
        val oldAlpha = label.alpha
        swap.finish()
        if (!animate || !hasOldResult || !label.canAnimateContent()) {
            label.visibility = View.INVISIBLE
            swap.change(spinner, spinner, animate) { spinner.setActive(true) }
            return
        }
        label.isClickable = false
        ContentMotion.apply(label, oldAlpha)
        val exit = ValueAnimator.ofFloat(oldAlpha, 0f).apply {
            duration = ContentMotion.EXIT_MS
            interpolator = ContentMotion.easing
            addUpdateListener { ContentMotion.apply(label, it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (retiringLabel !== animation) return
                    retiringLabel = null
                    label.visibility = View.INVISIBLE
                    ContentMotion.apply(label, 1f)
                    swap.change(spinner, spinner) { spinner.setActive(true) }
                }
            })
        }
        retiringLabel = exit
        exit.start()
    }

    fun showResult(animate: Boolean, update: () -> Unit) {
        val fromSpinner = isPending && retiringLabel == null && spinner.visibility == View.VISIBLE
        val from = if (fromSpinner) spinner else label
        stopRetiringLabel()
        // A software draw of an AVD before its first hardware frame may permanently
        // switch it to the UI-thread animator. Snapshot the static vector instead.
        swap.change(from, label, animate, paintOutgoing = if (fromSpinner) ::paintSpinner else label::draw) {
            restoreLabel()
            ContentMotion.apply(label, 1f)
            update()
        }
    }

    fun reset() {
        stopRetiringLabel()
        swap.finish()
        restoreLabel()
        ContentMotion.apply(label, 1f)
    }

    private fun stopRetiringLabel() {
        val exit = retiringLabel
        retiringLabel = null
        exit?.cancel()
    }

    override fun onViewAttachedToWindow(v: View) = Unit
    override fun onViewDetachedFromWindow(v: View) = reset()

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
