package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.view.View
import android.view.animation.DecelerateInterpolator
import io.nekohasekai.sagernet.R

/** Let FragmentManager start and finish effects; never postpone its Animator lifecycle. */
internal class PageSlideTransition(private val onSettled: () -> Unit = {}) {
    private val running = linkedMapOf<Animator, View>()
    private val settled = mutableListOf<() -> Unit>()
    val isRunning: Boolean get() = running.isNotEmpty()

    fun afterSlide(action: () -> Unit) {
        if (isRunning) settled.add(action) else action()
    }

    @Suppress("UNUSED_PARAMETER")
    fun prepare(host: View, isValid: () -> Boolean, isReady: () -> Boolean,
                accepts: (View) -> Boolean) {
        cancel()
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
        return ObjectAnimator.ofFloat(view, View.TRANSLATION_X, from, to).apply {
            duration = DURATION_MS
            interpolator = DecelerateInterpolator()
            running[this] = view
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    running.remove(animation)?.let { page ->
                        page.translationX = 0f
                        page.alpha = 1f
                    }
                    if (running.isEmpty()) {
                        onSettled()
                        val callbacks = settled.toList()
                        settled.clear()
                        callbacks.forEach { it() }
                    }
                }
            })
        }
    }

    fun cancel() {
        settled.clear()
        running.keys.toList().forEach { it.end() }
    }

    companion object { const val DURATION_MS = 260L }
}
