package io.nekohasekai.sagernet.ipinfo

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.core.view.doOnPreDraw
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.canAnimateContent

private class ServiceRow(ctx: Context, val service: QueryService) : LinearLayout(ctx) {
    var result: ProbeResult? = null
        private set
    private val meta = ctx.queryText("", 12f)
    private val dot = View(ctx)
    init {
        minimumHeight = ctx.editorDp(62); gravity = Gravity.CENTER_VERTICAL
        background = editorShape(ctx.editorColor(R.color.vpn_bar_panel), ctx.editorDp(14).toFloat())
        layoutParams = LayoutParams(-1, -2).apply { bottomMargin = ctx.editorDp(6) }
        val gap = ctx.editorDp(12); setPadding(gap, ctx.editorDp(6), gap, ctx.editorDp(6))
        addView(ImageView(ctx).apply { setImageResource(service.icon) }, ctx.editorDp(28), ctx.editorDp(28))
        addView(ctx.column().apply { addView(ctx.queryText(service.label, 16f)); addView(meta) }, LayoutParams(0, -2, 1f).apply { marginStart = gap; marginEnd = gap })
        addView(dot, ctx.editorDp(11), ctx.editorDp(11)); bind(null)
    }
    fun bind(value: ProbeResult?) {
        result = value
        dot.visibility = if (value == null) INVISIBLE else VISIBLE
        val status = value?.status
        if (status != null) dot.background = editorShape(if (status == ProbeStatus.AVAILABLE) 0xff10a875.toInt() else 0xffed4646.toInt(), context.editorDp(10).toFloat())
        meta.text = if (value == null) "检测中…" else listOfNotNull(value.status.queryLabel,
            value.displayRegion(service)?.let { "${IpOwner.countryFlag(it)} $it" },
            value.ms.takeIf { it >= 0 }?.let { "$it ms" }).joinToString(" · ")
    }
}

internal class QueryServiceList(ctx: Context, page: QueryPage) : LinearLayout(ctx) {
    private val rows = QueryService.values().filter { it.page == page }.associateWith { ServiceRow(ctx, it) }
    val services get() = rows.keys
    private var generation = 0
    private var sortPending = false
    init { orientation = VERTICAL; rows.values.forEach { addView(it) } }

    fun begin() {
        ++generation; sortPending = false
        rows.values.forEach { row -> resetMotion(row); row.bind(null) }
    }
    fun bind(service: QueryService, result: ProbeResult, animate: Boolean = canAnimateContent()) {
        rows.getValue(service).bind(result)
        if (rows.values.all { it.result != null }) finish(animate)
    }
    private fun resetMotion(view: View) {
        view.animate().cancel(); view.animate().startDelay = 0; view.translationY = 0f; ContentMotion.apply(view, 1f)
    }
    private fun finish(animate: Boolean = canAnimateContent()) {
        val ordered = rows.values.availableFirst { it.result?.status }
        val reds = ordered.filter { it.result?.status != ProbeStatus.AVAILABLE }
        if (reds.isEmpty()) return
        val token = generation
        fun arrange() {
            val tops = ordered.associateWith { it.top }
            if (ordered.indices.any { getChildAt(it) !== ordered[it] }) {
                removeAllViews(); ordered.forEach { addView(it) }
            }
            if (!animate) { ordered.forEach(::resetMotion); return }
            doOnPreDraw {
                if (token == generation) {
                    sortPending = false
                    ordered.forEach { row ->
                        if (row in reds) {
                            ContentMotion.apply(row, 0f)
                            row.animate().alpha(1f).scaleX(1f).scaleY(1f).setStartDelay(115).setDuration(165).start()
                        } else {
                            row.translationY = (tops.getValue(row) - row.top).toFloat()
                            row.animate().translationY(0f).setStartDelay(0).setDuration(205).start()
                        }
                    }
                }
            }
            invalidate()
        }
        if (!animate) { arrange(); return }
        sortPending = true
        var remaining = reds.size
        reds.forEach { row -> row.animate().alpha(0f).scaleX(.82f).scaleY(.82f).setStartDelay(0)
            .setDuration(110).withEndAction { if (generation == token && --remaining == 0) arrange() }.start() }
    }
    override fun onDetachedFromWindow() {
        ++generation; rows.values.forEach(::resetMotion)
        if (sortPending) { sortPending = false; finish(false) }
        super.onDetachedFromWindow()
    }
}
