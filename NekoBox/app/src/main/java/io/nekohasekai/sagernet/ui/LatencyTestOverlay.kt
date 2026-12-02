package io.nekohasekai.sagernet.ui

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.GroupTabPill
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import kotlin.math.max

/**
 * Inserts one row between the group tabs and the pager while the test strip is visible.
 * Counter updates only repaint the strip within its measured row.
 */
class LatencyTestOverlay(
    private val root: View,
    private val onCancel: () -> Unit,
) {
    private val host = root.findViewById<FrameLayout>(R.id.group_list_foreground)
    private val strip = LatencyTestStrip(root.context)
    private var released = false
    private var globalObserver: ViewTreeObserverHandle? = null
    private var lastWidth = -1
    private var lastHeight = -1
    private var lastMargin = -1
    private var lastPill: GroupTabPill? = null
    private val layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncGeometry() }
    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { if (!released) installGeometryObserver() }
        override fun onViewDetachedFromWindow(v: View) { globalObserver?.remove(); globalObserver = null }
    }

    init {
        strip.setCancelListener { if (!released) onCancel() }
        host?.addView(strip, FrameLayout.LayoutParams(1, fallbackHeight()))
        host?.addOnLayoutChangeListener(layoutListener)
        host?.addOnAttachStateChangeListener(attachListener)
        installGeometryObserver()
        syncGeometry()
    }

    /** Real test callback: updates only the strip, never the node list. */
    fun running(done: Int, total: Int, failed: Int) {
        if (!released) { syncGeometry(); strip.updateRunning(done, total, failed) }
    }

    /** Keeps the completed/interrupted result under the same strip dimensions. */
    fun completed(available: Int, failed: Int, interrupted: Boolean = false) {
        if (!released) { syncGeometry(); strip.showResult(available, failed, interrupted) }
    }

    /** Shows a same-sized empty-state strip and clears old counters. */
    fun empty(message: CharSequence) {
        if (!released) { syncGeometry(); strip.showEmpty(message) }
    }

    fun release() {
        if (released) return
        released = true
        host?.removeOnLayoutChangeListener(layoutListener)
        host?.removeOnAttachStateChangeListener(attachListener)
        globalObserver?.remove()
        globalObserver = null
        strip.release()
        if (strip.parent === host) host?.removeView(strip)
    }

    /** Useful to the real fragment when its tabs become visible after setup. */
    fun refresh() { if (!released) syncGeometry() }

    internal val stripForTests: LatencyTestStrip get() = strip

    private fun syncGeometry() {
        val container = host ?: return
        if (released || container.width <= 0) return
        val tabs = root.findViewById<View>(R.id.group_tab)
            ?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }
        val pill = tabs?.let(::findPill)
        val actualHeight = pill?.height?.takeIf { it > 0 } ?: fallbackHeight()
        val margin = max(1, (16f * root.resources.displayMetrics.density).toInt())
        val available = (container.width - 2 * margin).coerceAtLeast(1)
        if (pill !== lastPill || actualHeight != lastHeight) {
            strip.copyPillStyle(pill, actualHeight)
            lastPill = pill
        }
        if (available != lastWidth) strip.setAvailableWidth(available)
        if (available != lastWidth || actualHeight != lastHeight || margin != lastMargin) {
            val lp = strip.layoutParams as FrameLayout.LayoutParams
            // Reserve a fixed canvas once. The painted strip width animates
            // internally, so progress digits never remeasure the pager siblings.
            lp.width = available
            lp.height = actualHeight
            lp.leftMargin = margin
            lp.rightMargin = margin
            strip.layoutParams = lp
            lastWidth = available
            lastHeight = actualHeight
            lastMargin = margin
        }
    }

    private fun fallbackHeight(): Int {
        return LatencyTestStrip.defaultHeight(root.resources.displayMetrics.density)
    }

    private fun findPill(view: View): GroupTabPill? {
        if (view is GroupTabPill) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) {
            findPill(view.getChildAt(i))?.let { return it }
        }
        return null
    }

    private fun installGeometryObserver() {
        globalObserver?.remove()
        val observer = root.viewTreeObserver
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener { syncGeometry() }
        observer.addOnGlobalLayoutListener(listener)
        globalObserver = ViewTreeObserverHandle(observer, listener)
    }

    private class ViewTreeObserverHandle(
        private val observer: android.view.ViewTreeObserver,
        private val listener: android.view.ViewTreeObserver.OnGlobalLayoutListener,
    ) {
        fun remove() { if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener) }
    }
}
