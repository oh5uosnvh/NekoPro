package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.view.View
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.motionEnabled

/** FragmentManager owns the effects; each navigation owns its own completion. */
internal class PageSlideTransition {
    private data class Batch(val accepts: (View) -> Boolean, val handoff: PageSlideHandoff)
    private val running = linkedSetOf<Animator>()
    private var batch: Batch? = null
    val isRunning: Boolean get() = running.isNotEmpty()

    fun prepare(host: View, accepts: (View) -> Boolean, action: () -> Unit): () -> Unit {
        val handoff = PageSlideHandoff {
            val finished = batch
            // Let FragmentManager remove/reset its outgoing view before handing over the screen.
            host.postOnAnimation {
                if (batch === finished) {
                    batch = null
                    if (host.isAttachedToWindow) action()
                }
            }
        }
        val next = Batch(accepts, handoff)
        batch = next
        return {
            // runOnCommit does not itself mean that the visible effects have finished.
            host.postOnAnimation { if (batch === next) handoff.commit() }
        }
    }

    fun create(view: View, enter: Boolean, nextAnim: Int): Animator? {
        if (nextAnim != R.animator.page_fade) return null
        val enabled = view.context.motionEnabled()
        val start = if (enabled && enter) 0f else 1f
        val end = if (enabled && !enter) 0f else 1f
        val report = batch?.takeIf { it.accepts(view) }?.handoff?.register()
        return ObjectAnimator.ofPropertyValuesHolder(view,
            PropertyValuesHolder.ofFloat(View.ALPHA, start, end),
            PropertyValuesHolder.ofFloat(View.SCALE_X, UiPageMotion.scale(start), UiPageMotion.scale(end)),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, UiPageMotion.scale(start), UiPageMotion.scale(end)),
        ).apply {
            duration = if (enabled) UiPageMotion.TOTAL_MS else 0L
            // Keep both effects on the same clock, but never draw both page contents together.
            interpolator = android.animation.TimeInterpolator { fraction -> UiPageMotion.phase(fraction, enter) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationStart(animation: Animator) {
                    running.add(animation)
                    if (enter && enabled) UiPageMotion.apply(view, 0f)
                }

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)
                    UiPageMotion.apply(view, 1f)
                    report?.invoke(!cancelled)
                    animation.removeListener(this)
                }
            })
        }
    }

    fun cancel() {
        batch?.handoff?.cancel()
        batch = null
        running.toList().forEach { it.end() }
    }

}
