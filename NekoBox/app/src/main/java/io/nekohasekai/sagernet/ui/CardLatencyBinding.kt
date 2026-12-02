package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Rect
import android.util.AttributeSet
import android.view.View
import android.widget.TextView
import io.nekohasekai.sagernet.widget.DottedLatencyDrawable
import kotlin.math.roundToInt

internal class CardLatencyTextView(context: Context, attrs: AttributeSet?) : TextView(context, attrs) {
    // Superclass construction can dispatch visibility callbacks before initialization.
    private var binding: CardLatencyBinding? = null
    val latencyBinding: CardLatencyBinding
        get() = binding ?: CardLatencyBinding(this).also { binding = it }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        binding?.updateVisibility()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        binding?.updateVisibility()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        binding?.attach()
    }

    override fun onDetachedFromWindow() {
        binding?.detach()
        super.onDetachedFromWindow()
    }
}

internal class CardLatencyBinding(private val label: TextView) {
    private val spinner = DottedLatencyDrawable().apply {
        val size = (14 * label.resources.displayMetrics.density).roundToInt().coerceAtLeast(1)
        setBounds(0, 0, size, size)
    }
    private val visibleBounds = Rect()
    private var pending = false
    private var fading = false

    fun showPending(tint: Int) {
        if (!pending) {
            stopFade()
            pending = true
            spinner.setTint(tint)
            label.setCompoundDrawablesRelative(null, null, spinner, null)
        }
        attach()
    }

    fun showResult(fade: Boolean) {
        if (!pending) return
        val animate = fade && isOnScreen()
        reset()
        if (animate) {
            fading = true
            label.alpha = 0f
            label.animate().alpha(1f).setDuration(180L).withEndAction {
                fading = false
            }.start()
        }
    }

    fun attach() {
        if (pending) updateVisibility()
    }

    fun detach() {
        spinner.stop()
        stopFade()
    }

    fun reset() {
        detach()
        if (pending) label.setCompoundDrawablesRelative(null, null, null, null)
        pending = false
    }

    private fun isOnScreen() = label.isAttachedToWindow && label.isShown &&
        label.windowVisibility == View.VISIBLE && label.getGlobalVisibleRect(visibleBounds)

    fun updateVisibility() {
        // RecyclerView detaches recycled rows. Attached rows can enter the viewport
        // by scrolling without a visibility callback, so keep their spinner ready.
        if (label.isAttachedToWindow && label.isShown && label.windowVisibility == View.VISIBLE) {
            if (pending) spinner.start()
        } else {
            spinner.stop()
            if (fading) stopFade()
        }
    }

    private fun stopFade() {
        if (fading) label.animate().withEndAction(null).cancel()
        fading = false
        label.alpha = 1f
    }
}
