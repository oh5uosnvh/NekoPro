package io.nekohasekai.sagernet.ipinfo

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.*
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.ContentMotion
import io.nekohasekai.sagernet.widget.canAnimateContent
import java.util.Locale

internal fun Context.column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
internal fun Context.queryText(value: String, sp: Float) = TextView(this).apply {
    text = value; textSize = sp; setTextColor(editorColor(R.color.surge_text_primary))
}
private fun Context.card() = column().apply {
    background = editorShape(editorColor(R.color.vpn_bar_panel), editorDp(14).toFloat())
    val pad = editorDp(12); setPadding(pad, pad, pad, pad)
}
private fun LinearLayout.addCard(view: View) = addView(view, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = context.editorDp(6) })
private fun country(code: String): String = if (code.isBlank()) "" else Locale("", code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE)
private fun LinearLayout.divider() = addView(View(context).apply {
    setBackgroundColor(context.editorColor(R.color.surge_text_secondary)); alpha = .22f
}, LinearLayout.LayoutParams(-1, context.editorDp(1)).apply { topMargin = context.editorDp(5); bottomMargin = topMargin })
private fun Context.ipLabel(ip: String, code: String) = queryText("${IpOwner.countryFlag(code)} $ip".trim(), 17f).apply {
    setTypeface(typeface, Typeface.BOLD); gravity = Gravity.CENTER_VERTICAL; minimumHeight = editorDp(44); isFocusable = true
    contentDescription = "复制 IP：$ip"
    setOnClickListener {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("IP", ip))
        if (android.os.Build.VERSION.SDK_INT < 33) Toast.makeText(context, "已复制 IP", Toast.LENGTH_SHORT).show()
    }
}

/** Scale each card around its own centre. Child views keep their independent refresh/sort animations. */
internal open class QueryCardColumn(ctx: Context) : LinearLayout(ctx) {
    init { orientation = VERTICAL }

    var pageFraction = 1f
        set(value) {
            field = value
            alpha = value
            invalidate()
        }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (pageFraction == 1f) return super.drawChild(canvas, child, drawingTime)
        val saved = canvas.save()
        val scale = ContentMotion.scale(pageFraction)
        canvas.scale(scale, scale, (child.left + child.right) / 2f, (child.top + child.bottom) / 2f)
        return try { super.drawChild(canvas, child, drawingTime) } finally { canvas.restoreToCount(saved) }
    }
}

/** Only the selected scroll view is interactive. The overlay retains the old scroll position during exit. */
internal class QueryPageHost(ctx: Context) : FrameLayout(ctx) {
    private var motion: ValueAnimator? = null
    private var outgoing: ScrollView? = null
    private val ScrollView.cards get() = getChildAt(0) as QueryCardColumn
    private val current get() = getChildAt(0) as? ScrollView

    fun finishMotion() {
        motion?.removeAllListeners()
        motion?.cancel()
        motion = null
        clearOutgoing()
        current?.cards?.pageFraction = 1f
    }

    private fun clearOutgoing() {
        outgoing?.let { overlay.remove(it); it.cards.pageFraction = 1f }
        outgoing = null
    }

    fun showPage(next: ScrollView) {
        val old = current
        if (old === next) return
        val from = old?.cards?.pageFraction ?: 0f
        val animate = old != null && canAnimateContent()
        finishMotion()
        removeAllViews()
        addView(next, LayoutParams(-1, -1))
        next.scrollTo(0, 0)
        if (!animate || old == null) return

        val exitMs = if (old.width > 0 && old.height > 0) (ContentMotion.EXIT_MS * from).toLong() else 0L
        if (exitMs > 0L) {
            outgoing = old
            overlay.add(old)
            old.cards.pageFraction = from
        }
        next.cards.pageFraction = 0f
        val totalMs = exitMs + ContentMotion.ENTER_MS
        motion = ValueAnimator.ofFloat(0f, totalMs.toFloat()).apply {
            duration = totalMs
            interpolator = LinearInterpolator()
            addUpdateListener {
                val time = it.animatedValue as Float
                if (time < exitMs) {
                    old.cards.pageFraction = from * (1f - ContentMotion.easing.getInterpolation(time / exitMs))
                } else {
                    clearOutgoing()
                    next.cards.pageFraction = ContentMotion.easing.getInterpolation((time - exitMs) / ContentMotion.ENTER_MS)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    next.cards.pageFraction = 1f
                    clearOutgoing()
                    motion = null
                }
            })
        }
        motion?.start()
    }

    override fun onDetachedFromWindow() { finishMotion(); super.onDetachedFromWindow() }
}

/** Swaps old pixels out without delaying result binding or allowing stale callbacks to replace the new view. */
internal class QuerySection(ctx: Context) : FrameLayout(ctx) {
    private var outgoing: View? = null
    private fun finish() {
        outgoing?.let { it.animate().cancel(); overlay.remove(it) }; outgoing = null
        getChildAt(0)?.let { it.animate().cancel(); ContentMotion.apply(it, 1f) }
    }
    fun render(next: View) {
        finish()
        val old = getChildAt(0)
        val animate = old != null && old.width > 0 && old.height > 0 && canAnimateContent()
        removeAllViews(); addView(next, LayoutParams(-1, -2))
        if (!animate || old == null) return
        // Keep only the outgoing view in the overlay, not in the touch/accessibility tree.
        // Unlike a bitmap ghost this also works for a full-width card on high-density phones.
        outgoing = old; overlay.add(old)
        ContentMotion.apply(next, 0f)
        old.animate().alpha(0f).scaleX(.85f).scaleY(.85f).setDuration(ContentMotion.EXIT_MS).withEndAction {
            if (outgoing === old) {
                overlay.remove(old); outgoing = null
                next.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(ContentMotion.ENTER_MS).start()
            }
        }.start()
    }
    override fun onDetachedFromWindow() { finish(); super.onDetachedFromWindow() }
    fun message(title: String, note: String) {
        render(context.column().apply { addCard(context.card().apply {
            addView(context.queryText(title, 15f)); addView(context.queryText(note, 13f))
        }) })
    }
}

/** Heading, source, address and ownership are one surface. A failed attribution never hides a resolved IP. */
internal class QueryReportCard(ctx: Context, title: String, detail: String = "") : LinearLayout(ctx) {
    private val surface = ctx.card()
    init {
        orientation = VERTICAL; addCard(surface)
        surface.addView(ctx.queryText(title, 15f).apply { setTypeface(typeface, Typeface.BOLD) })
        if (detail.isNotBlank()) surface.addView(ctx.queryText(detail, 13f))
    }
    fun note(value: String) { surface.addView(context.queryText(value, 13f)) }
    fun address(ip: String, source: String, compact: Boolean, manual: Boolean): (AddressReport?) -> Unit {
        surface.divider()
        if (source.isNotBlank()) surface.addView(context.queryText(source, 13f))
        val slot = QuerySection(context); surface.addView(slot)
        fun details(r: AddressReport?, fallback: String): LinearLayout = context.column().apply {
            addView(context.ipLabel(ip, r?.country.orEmpty()), LinearLayout.LayoutParams(-1, -2))
            if (r == null) addView(context.queryText(fallback, 13f))
            else {
                val place = listOf(country(r.country), r.city).filter(String::isNotBlank).joinToString(" ")
                if (compact) addView(context.queryText(r.localLabel.ifBlank {
                    listOf(place, r.org.ifBlank { r.asn }).filter(String::isNotBlank).joinToString(" ")
                }.ifBlank { "归属未知" }, 14f)) else {
                    listOf("地区" to place, "ASN" to r.asn, "组织" to r.org).forEach { (k, v) ->
                        addView(context.queryText("$k    ${v.ifBlank { "未知" }}", 14f))
                    }
                    if (r.showExtraFacts(manual)) addFacts(r)
                }
            }
        }
        slot.render(details(null, "正在查询归属…"))
        return { r -> slot.render(details(r, "本次未取得归属")) }
    }
    private fun LinearLayout.addFacts(r: AddressReport) {
        val types = mapOf("hosting" to "机房", "datacenter" to "机房", "isp" to "家宽", "residential" to "家宽", "mobile" to "移动", "business" to "企业", "edu" to "教育网", "pseudo" to "伪家宽")
        listOf("注册地" to "${IpOwner.countryFlag(r.registered)} ${country(r.registered)}".trim(),
            "原生性" to when (r.native) { "native" -> "原生 IP"; "broadcast" -> "广播 IP"; else -> "未知" },
            "类型" to types[r.type].orEmpty(), "黑名单" to when (r.listed) { true -> "命中"; false -> "干净"; null -> "未知" }
        ).chunked(2).forEach { pair ->
            addView(LinearLayout(context).apply { pair.forEachIndexed { index, (k, v) ->
                addView(context.column().apply {
                    background = editorShape(context.editorColor(R.color.pre26_card_surface), context.editorDp(10).toFloat())
                    val pad = context.editorDp(8); setPadding(pad, pad, pad, pad)
                    addView(context.queryText(k, 12f)); addView(context.queryText(v.ifBlank { "未知" }, 16f).apply {
                        setTypeface(typeface, Typeface.BOLD)
                        when (v) { "原生 IP", "干净" -> setTextColor(0xff109865.toInt()); "命中" -> setTextColor(0xffe54848.toInt()); "机房" -> setTextColor(0xffd48923.toInt()) }
                    })
                }, LayoutParams(0, -2, 1f).apply { if (index == 1) marginStart = context.editorDp(6) })
            } }, LayoutParams(-1, -2).apply { topMargin = context.editorDp(6) })
        }
    }
}
