package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import io.nekohasekai.sagernet.R

/** FragmentManager owns the effects; each navigation owns its own completion. */
internal class PageSlideTransition {
    private data class Batch(
        val accepts: (View) -> Boolean,
        val handoff: PageSlideHandoff,
        val motion: HorizontalPageMotion,
        val host: View,
    )
    private val running = linkedSetOf<Animator>()
    private var batch: Batch? = null
    val isRunning: Boolean get() = running.isNotEmpty()

    fun prepare(host: View, motion: HorizontalPageMotion, accepts: (View) -> Boolean, action: () -> Unit): () -> Unit {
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
        val next = Batch(accepts, handoff, motion, host)
        batch = next
        return {
            // runOnCommit does not itself mean that the visible effects have finished.
            host.postOnAnimation { if (batch === next) handoff.commit() }
        }
    }

    fun create(view: View, enter: Boolean, nextAnim: Int): Animator? {
        if (nextAnim != R.animator.page_slide) return null
        val current = batch?.takeIf { it.accepts(view) } ?: return null
        val report = current.handoff.register()
        val motion = current.motion
        val width = current.host.width
        val rtl = current.host.layoutDirection == View.LAYOUT_DIRECTION_RTL
        val originalX = view.translationX
        val originalZ = view.translationZ
        fun apply(fraction: Float) {
            view.translationX = originalX + motion.translation(enter, motion.progress(fraction), width, rtl)
        }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = motion.durationMs
            interpolator = if (motion.isRoute) LinearInterpolator() else rootPageEaseOut
            addUpdateListener { apply(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationStart(animation: Animator) {
                    running.add(animation)
                    // The pushed page covers the other one, and stays on top as it pops.
                    if (enter == motion.incomingOnTop) view.translationZ = originalZ + 1f
                    apply(0f)
                }

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)
                    view.translationZ = originalZ
                    view.translationX = originalX
                    report(!cancelled)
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
