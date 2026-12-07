package io.nekohasekai.sagernet.ipinfo

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.widget.FrameLayout
import android.widget.LinearLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.ContentSwap
import io.nekohasekai.sagernet.widget.canAnimateContent
import io.nekohasekai.sagernet.widget.motionEnabled

/** Separate the 48dp touch target from the smaller painted capsule. */
internal class QueryAction(ctx: Context, private val accent: Int) : FrameLayout(ctx) {
    private val swap = ContentSwap(this)
    private var key: String? = null

    init { isFocusable = true; minimumWidth = ctx.editorDp(58); minimumHeight = ctx.editorDp(48) }

    fun display(label: String, busy: Boolean = false) {
        val nextKey = if (busy) "检测中" else label
        if (key == nextKey) return
        key = nextKey
        isEnabled = !busy
        contentDescription = nextKey
        val child = if (busy) DottedRing(context, accent) else context.queryText(label, 14f).apply {
            gravity = Gravity.CENTER
            background = editorShape(accent, context.editorDp(20).toFloat())
            setTextColor(Color.WHITE)
            setPadding(context.editorDp(10), 0, context.editorDp(10), 0)
        }
        child.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        val old = getChildAt(0)
        fun update() {
            old?.clearAnimation()
            removeAllViews()
            addView(child, LayoutParams(if (busy) context.editorDp(28) else -2, context.editorDp(if (busy) 28 else 34), Gravity.CENTER))
        }
        if (old != null) swap.change(old, child, update = ::update) else update()
    }
}

private class DottedRing(context: Context, accent: Int) : View(context) {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    override fun onDraw(canvas: Canvas) {
        val mid = width.coerceAtMost(height) / 2f
        canvas.save(); canvas.translate(width / 2f, height / 2f)
        repeat(10) { i ->
            ink.alpha = 45 + i * 23
            canvas.drawCircle(0f, -mid * .72f, mid * .12f, ink)
            canvas.rotate(36f)
        }
        canvas.restore()
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (context.motionEnabled()) startAnimation(RotateAnimation(0f, 360f, Animation.RELATIVE_TO_SELF, .5f, Animation.RELATIVE_TO_SELF, .5f).apply {
            duration = 860; repeatCount = Animation.INFINITE; interpolator = LinearInterpolator()
        })
    }
    override fun onDetachedFromWindow() { clearAnimation(); super.onDetachedFromWindow() }
}

/** Move one real indicator using the laid-out tab bounds (also correct in RTL). */
internal class QueryTabs(ctx: Context, private val accent: Int, select: (QueryPage) -> Unit) : FrameLayout(ctx) {
    private val pill = View(ctx).apply { background = editorShape(accent, ctx.editorDp(28).toFloat()) }
    private val labels = LinearLayout(ctx)
    private var page = QueryPage.REPORT
    init {
        background = ctx.editorCapsule(); addView(pill, LayoutParams(1, -1, Gravity.LEFT)); addView(labels, LayoutParams(-1, -1))
        val titles = listOf(R.string.ip_query_tab_report, R.string.ip_query_tab_ai, R.string.ip_query_tab_streaming)
        QueryPage.values().forEach { p -> labels.addView(ctx.queryText(ctx.getString(titles[p.ordinal]), 15f).apply {
            gravity = Gravity.CENTER; isFocusable = true; setOnClickListener { select(p) }
            addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
                if (p == page && (l != ol || r != or)) position(false)
            }
        }, LinearLayout.LayoutParams(0, -1, 1f)) }
        setPage(page)
    }
    fun setPage(next: QueryPage) {
        val changed = next != page; page = next
        QueryPage.values().forEach { p -> (labels.getChildAt(p.ordinal) as android.widget.TextView).apply {
            isSelected = p == next; setTextColor(if (isSelected) Color.WHITE else context.editorColor(R.color.surge_text_primary))
        } }
        position(changed)
    }
    private fun position(animate: Boolean) {
        val target = labels.getChildAt(page.ordinal) ?: return
        if (target.width == 0) return
        if (pill.layoutParams.width != target.width) pill.layoutParams = pill.layoutParams.apply { width = target.width }
        pill.animate().cancel()
        if (animate && canAnimateContent()) pill.animate().translationX(target.left.toFloat()).setDuration(210).start()
        else pill.translationX = target.left.toFloat()
    }
}
