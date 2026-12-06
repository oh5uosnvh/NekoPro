package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator
import io.nekohasekai.sagernet.R

/** FragmentManager owns the effects; each navigation owns its own completion. */
internal class PageSlideTransition {
    private data class Batch(val accepts: (View) -> Boolean, val handoff: PageSlideHandoff)
    private val running = linkedSetOf<Animator>()
    private var batch: Batch? = null
    private var durationMs = 0L
    val isRunning: Boolean get() = running.isNotEmpty()

    fun prepare(host: View, length: Long, accepts: (View) -> Boolean, action: () -> Unit): () -> Unit {
        durationMs = length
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
        val current = batch?.takeIf { it.accepts(view) } ?: return null
        val report = current.handoff.register()
        val length = durationMs
        val originalZ = view.translationZ
        fun apply(fraction: Float) {
            val progress = UiPageMotion.progress(fraction)
            if (enter) UiPageMotion.apply(view, UiPageMotion.incomingAlpha(fraction), progress)
            else UiPageMotion.apply(view, 1f - progress)
        }
        return ValueAnimator.ofFloat(0f, 1f).apply {
            duration = length
            interpolator = LinearInterpolator()
            addUpdateListener { apply(it.animatedFraction) }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationStart(animation: Animator) {
                    running.add(animation)
                    // A hidden-but-retained view is normally drawn in child order; a removed
                    // view is drawn as a disappearing child. Keep the same layering for both.
                    if (!enter) view.translationZ = originalZ + 1f
                    apply(0f)
                }

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)
                    view.translationZ = originalZ
                    UiPageMotion.apply(view, 1f)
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
