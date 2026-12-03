package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.drawable.AnimatedVectorDrawable
import android.graphics.drawable.Drawable
import android.view.View
import androidx.annotation.DrawableRes

/** Platform AVDs rotate on RenderThread on hardware-accelerated windows from API 25. */
internal class LatencySpinnerView(context: Context, @DrawableRes private val animationRes: Int) : View(context) {
    private var animation: AnimatedVectorDrawable? = null
    private var started = false
    private var tint = 0xff888888.toInt()
    private var active = false

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = INVISIBLE
    }

    internal val hasAnimationStarted: Boolean get() = started

    fun setTint(color: Int) {
        if (tint == color) return
        tint = color
        animation?.setTint(color)
    }

    fun setActive(value: Boolean) {
        if (active == value) return
        active = value
        visibility = if (value) VISIBLE else INVISIBLE
        syncAnimation()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimation()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    private fun syncAnimation() {
        if (!active || !isAttachedToWindow || !isShown || windowVisibility != VISIBLE) {
            stopAnimation()
        } else if (!started) {
            val drawable = animation ?: (context.getDrawable(animationRes)!!.mutate() as AnimatedVectorDrawable).also {
                animation = it
                it.callback = this
                it.setTint(tint)
                it.setBounds(0, 0, width, height)
            }
            started = true
            drawable.start()
            invalidate()
        }
    }

    private fun stopAnimation() {
        if (!started) return
        started = false
        animation?.stop()
    }

    override fun verifyDrawable(who: Drawable): Boolean = who === animation || super.verifyDrawable(who)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        animation?.setBounds(0, 0, w, h)
    }

    override fun onDraw(canvas: Canvas) {
        animation?.draw(canvas)
    }
}
