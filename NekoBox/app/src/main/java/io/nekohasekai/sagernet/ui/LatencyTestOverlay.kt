package io.nekohasekai.sagernet.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.LatencyTestStrip
import io.nekohasekai.sagernet.widget.useCardSurface

/** The anchor marks the top of the node area. Only the window overlay holds the strip. */
internal class LatencyTestOverlay(
    private val windowContent: FrameLayout,
    private val anchor: View,
    private val cardList: () -> ConfigurationNodeList? = { null },
    private val fallbackCardInset: Int = 0,
    onCancel: () -> Unit,
) {
    private val host = FrameLayout(windowContent.context).apply { visibility = View.INVISIBLE }
    // Use the same Material layout, theme, font scale and width constraints as a regular bar.
    // This view is only measured. It is never attached or queued with SnackbarManager.
    private val reference = Snackbar.make(anchor.context, windowContent, "0/0", Snackbar.LENGTH_SHORT).useCardSurface().view
    private val strip = LatencyTestStrip(windowContent.context).apply {
        setSizeReference(reference)
        setCancelListener(onCancel)
    }
    private val location = IntArray(2)
    private val preDraw = ViewTreeObserver.OnPreDrawListener {
        // MainActivity retains ConfigurationFragment's view when switching sections.
        val active = strip.visibility == View.VISIBLE
        host.visibility = if (active && anchor.isShown) View.VISIBLE else View.INVISIBLE
        if (active) {
            host.getLocationOnScreen(location)
            val stripBaseY = location[1] + strip.top
            val list = cardList()?.takeIf { it.isShown && it.isLaidOut }
            (list ?: anchor).getLocationOnScreen(location)
            val inset = list?.initialCardTop ?: fallbackCardInset
            strip.positionFromScreenTop(stripBaseY, location[1] + inset - stripBaseY)
        }
        true
    }

    init {
        val margins = reference.layoutParams as MarginLayoutParams
        host.addView(strip, FrameLayout.LayoutParams(margins.width, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            leftMargin = margins.leftMargin
            rightMargin = margins.rightMargin
        })
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.updatePadding(left = safe.left, right = safe.right)
            insets
        }
        windowContent.addView(host, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT))
        host.viewTreeObserver.addOnPreDrawListener(preDraw)
        ViewCompat.requestApplyInsets(host)
    }

    fun running(done: Int, total: Int, failed: Int) = strip.updateRunning(done, total, failed)
    fun completed(available: Int, failed: Int, interrupted: Boolean, shrinkOnExit: Boolean = false) =
        strip.showResult(available, failed, interrupted, shrinkOnExit)
    fun empty(message: CharSequence) = strip.showEmpty(message)

    fun release() {
        host.viewTreeObserver.removeOnPreDrawListener(preDraw)
        strip.release()
        windowContent.removeView(host)
    }
}
