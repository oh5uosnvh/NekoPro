package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.nekohasekai.sagernet.R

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
        val direction = when (nextAnim) {
            R.animator.page_slide_forward -> 1f
            R.animator.page_slide_backward -> -1f
            else -> return null
        }
        val width = (view.parent as? View)?.width?.takeIf { it > 0 }
            ?: view.width.takeIf { it > 0 } ?: view.resources.displayMetrics.widthPixels
        val from = if (enter) direction * width else 0f
        val to = if (enter) 0f else -direction * width
        val report = batch?.takeIf { it.accepts(view) }?.handoff?.register()
        return ObjectAnimator.ofFloat(view, View.TRANSLATION_X, from, to).apply {
            duration = DURATION_MS
            interpolator = DecelerateInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationStart(animation: Animator) {
                    running.add(animation)
                }

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)
                    view.translationX = 0f
                    report?.invoke(!cancelled)
                }
            })
        }
    }

    fun cancel() {
        batch?.handoff?.cancel()
        batch = null
        running.toList().forEach { it.end() }
    }

    companion object { const val DURATION_MS = 260L }
}
