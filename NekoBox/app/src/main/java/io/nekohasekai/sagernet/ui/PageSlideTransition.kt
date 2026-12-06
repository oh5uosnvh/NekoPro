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
        val durationMs: Long,
    )
    private val running = linkedSetOf<Animator>()
    private var batch: Batch? = null
    val isRunning: Boolean get() = running.isNotEmpty()

    fun prepare(host: View, durationMs: Long, accepts: (View) -> Boolean, action: () -> Unit): () -> Unit {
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
        val next = Batch(accepts, handoff, durationMs)
        batch = next
        return {
            // runOnCommit does not itself mean that the visible effects have finished.
            host.postOnAnimation { if (batch === next) handoff.commit() }
        }
    }

    fun create(view: View, enter: Boolean, nextAnim: Int): Animator? {
        if (nextAnim != R.animator.page_scale_fade) return null
        val current = batch?.takeIf { it.accepts(view) } ?: return null
        val report = current.handoff.register()
        val original = UiPageMotion.ViewState(view)
        val originalZ = view.translationZ
        fun apply(fraction: Float) = original.apply(view, enter, fraction)
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = current.durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { apply(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationStart(animation: Animator) {
                    running.add(animation)
                    // Keep the outgoing page above the incoming backing while it fades.
                    if (!enter) view.translationZ = originalZ + 1f
                    apply(0f)
                }

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)
                    view.translationZ = originalZ
                    original.restore(view)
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
