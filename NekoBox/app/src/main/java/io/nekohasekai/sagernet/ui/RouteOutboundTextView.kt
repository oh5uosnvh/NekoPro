package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import androidx.appcompat.widget.AppCompatTextView
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.motionEnabled
import kotlin.math.roundToInt

/** Draws the transition inside the label; the background, hit target and row never transform. */
class RouteOutboundTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : AppCompatTextView(context, attrs) {
    private val transition = RouteOutboundTransition()
    private var animator: ValueAnimator? = null
    private val startWhenShown = Runnable {
        if (isShown && canAnimate()) startMotion() else settle()
    }

    internal fun bind(ruleId: Long, label: RouteOutboundLabel) {
        if (transition.bind(ruleId, label, canAnimate())) {
            cancelClock()
            // RecyclerView may temporarily remove the parent during a same-holder bind.
            if (isShown) startMotion() else postOnAnimation(startWhenShown)
        } else if (!transition.running) {
            cancelClock()
            render()
        }
    }

    internal fun recycle() {
        cancelClock()
        transition.recycle()
        render()
    }

    private fun canAnimate() = isAttachedToWindow && isLaidOut && windowVisibility == VISIBLE && context.motionEnabled()

    private fun startMotion() {
        val total = RouteOutboundTransition.EXIT_MS + RouteOutboundTransition.ENTER_MS
        val motion = ValueAnimator.ofFloat(0f, total.toFloat()).apply {
            duration = total
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (animator !== it) return@addUpdateListener
                transition.advance(it.animatedValue as Float, ContentMotion.easing::getInterpolation)
                render()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (animator === animation) settle()
                }
            })
        }
        animator = motion
        motion.start()
    }

    private fun render() {
        val label = transition.frame?.label ?: return
        if (text.toString() != label.text || contentDescription == null) {
            text = label.text
            contentDescription = context.getString(R.string.route_quick_choose, label.text)
        }
        if (currentTextColor != label.color) setTextColor(label.color)
        invalidate()
    }

    private fun cancelClock() {
        removeCallbacks(startWhenShown)
        val old = animator
        animator = null
        old?.removeAllUpdateListeners()
        old?.removeAllListeners()
        old?.cancel()
    }

    private fun settle() {
        cancelClock()
        transition.finish()
        render()
    }

    override fun onDetachedFromWindow() {
        settle()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val frame = transition.frame
        if (frame == null || frame.opacity >= 1f) {
            super.onDraw(canvas)
        } else if (frame.opacity > 0f) {
            val saved = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), (255 * frame.opacity).roundToInt())
            canvas.scale(frame.scale, frame.scale, width / 2f, height / 2f)
            super.onDraw(canvas)
            canvas.restoreToCount(saved)
        }
    }
}
