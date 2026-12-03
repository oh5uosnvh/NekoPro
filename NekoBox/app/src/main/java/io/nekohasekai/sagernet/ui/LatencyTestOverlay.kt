package io.nekohasekai.sagernet.ui

import android.view.View
import android.widget.FrameLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.LatencyTestStrip

/** A preinstalled row. Only showing and retiring it changes the list's top inset. */
internal class LatencyTestOverlay(
    root: View,
    onHeightChanged: (Int) -> Unit,
    onCancel: () -> Unit,
) {
    private val host = root.findViewById<FrameLayout>(R.id.group_list_foreground)
    private val strip = LatencyTestStrip(root.context)
    private val margin = (16 * root.resources.displayMetrics.density + .5f).toInt()
    private val rowHeight = LatencyTestStrip.defaultHeight(root.resources.displayMetrics.density)
    private val layoutListener = View.OnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
        if (right - left != oldRight - oldLeft) updateWidth(right - left)
    }

    init {
        strip.setCancelListener(onCancel)
        strip.setRowVisibilityListener { visible -> onHeightChanged(if (visible) rowHeight else 0) }
        host.addView(strip, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, rowHeight).apply {
            leftMargin = margin
            rightMargin = margin
        })
        host.addOnLayoutChangeListener(layoutListener)
        if (host.width > 0) updateWidth(host.width)
    }

    fun running(done: Int, total: Int, failed: Int) = strip.updateRunning(done, total, failed)
    fun completed(available: Int, failed: Int, interrupted: Boolean) = strip.showResult(available, failed, interrupted)
    fun empty(message: CharSequence) = strip.showEmpty(message)

    fun release() {
        host.removeOnLayoutChangeListener(layoutListener)
        strip.release()
        host.removeView(strip)
    }

    private fun updateWidth(width: Int) = strip.setAvailableWidth((width - 2 * margin).coerceAtLeast(1))
}
