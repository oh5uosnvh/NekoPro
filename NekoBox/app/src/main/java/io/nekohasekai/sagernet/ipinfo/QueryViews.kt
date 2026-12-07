package io.nekohasekai.sagernet.ipinfo

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.animation.Animation
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.widget.*
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.*
import io.nekohasekai.sagernet.widget.motionEnabled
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
internal fun LinearLayout.message(title: String, message: String) {
    removeAllViews(); addCard(context.card().apply {
        addView(context.queryText(title, 15f)); if (message.isNotBlank()) addView(context.queryText(message, 13f))
    })
}
private fun country(code: String): String = if (code.isBlank()) "" else Locale("", code).getDisplayCountry(Locale.SIMPLIFIED_CHINESE)
internal fun AddressReport.placeAndOwner() = localLabel.ifBlank { listOf(country(country), city, org.ifBlank { asn }).filter { it.isNotBlank() }.joinToString(" ") }.ifBlank { "归属未知" }
internal fun LinearLayout.reportCard(r: AddressReport, clear: Boolean = true) {
    if (clear) removeAllViews()
    addCard(context.card().apply {
        addView(context.queryText("${IpOwner.countryFlag(r.country)} ${r.ip}".trim(), 17f).apply { setTypeface(typeface, Typeface.BOLD) })
        listOf("地区" to listOf(country(r.country), r.city).filter(String::isNotBlank).joinToString(" "), "ASN" to r.asn, "组织" to r.org).forEach { (k, v) ->
            addView(context.queryText("$k    ${v.ifBlank { "未知" }}", 14f))
        }
    })
    val type = mapOf("hosting" to "机房", "datacenter" to "机房", "isp" to "家宽", "residential" to "家宽", "mobile" to "移动", "business" to "企业", "edu" to "教育网", "pseudo" to "伪家宽")
    listOf("注册地" to "${IpOwner.countryFlag(r.registered)} ${country(r.registered)}".trim(),
        "原生性" to when (r.native) { "native" -> "原生 IP"; "broadcast" -> "广播 IP"; else -> "未知" },
        "类型" to type[r.type].orEmpty(), "黑名单" to when (r.listed) { true -> "命中"; false -> "干净"; null -> "未知" }
    ).chunked(2).forEach { pair ->
        addCard(LinearLayout(context).apply { pair.forEachIndexed { index, (k, v) ->
            addView(context.card().apply {
                addView(context.queryText(k, 12f)); addView(context.queryText(v.ifBlank { "未知" }, 16f).apply {
                    setTypeface(typeface, Typeface.BOLD)
                    when (v) { "原生 IP", "干净" -> setTextColor(0xff109865.toInt()); "命中" -> setTextColor(0xffe54848.toInt()); "机房" -> setTextColor(0xffd48923.toInt()) }
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (index == 1) marginStart = context.editorDp(6) })
        } })
    }
}
internal fun View.spin(running: Boolean) {
    if (!running || !context.motionEnabled()) { clearAnimation(); return }
    if (animation == null) startAnimation(RotateAnimation(0f, 360f, Animation.RELATIVE_TO_SELF, .5f, Animation.RELATIVE_TO_SELF, .5f).apply {
        duration = 800; repeatCount = Animation.INFINITE; interpolator = LinearInterpolator()
    })
}
internal class QueryRow(val ctx: Context, private val service: QueryService) {
    val retry = ctx.editorIcon(R.drawable.query_refresh, R.string.ip_query_refresh).apply {
        contentDescription = "${service.label} · ${ctx.getString(R.string.ip_query_refresh)}"
    }
    private val name = ctx.queryText(service.label, 16f)
    private val meta = ctx.queryText("", 12f)
    private val dot = ctx.queryText("●", 15f)
    val row = LinearLayout(ctx).apply {
        minimumHeight = ctx.editorDp(62); gravity = Gravity.CENTER_VERTICAL
        background = editorShape(ctx.editorColor(R.color.vpn_bar_panel), ctx.editorDp(14).toFloat())
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = ctx.editorDp(6) }
        setPadding(ctx.editorDp(12), 0, 0, 0)
        addView(ImageView(ctx).apply { setImageResource(service.icon) }, ctx.editorDp(28), ctx.editorDp(28))
        addView(ctx.column().apply { addView(name); addView(meta) }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = ctx.editorDp(12) })
        addView(dot); addView(retry, ctx.editorDp(48), ctx.editorDp(48))
    }
    init { bind(null) }
    fun bind(result: ProbeResult?) {
        name.animate().cancel(); meta.animate().cancel()
        dot.setTextColor(when (result?.status) {
            ProbeStatus.AVAILABLE -> 0xff10a875.toInt(); ProbeStatus.BLOCKED -> 0xffed4646.toInt()
            ProbeStatus.LIMITED -> 0xffdb9228.toInt(); else -> 0xff999999.toInt()
        })
        dot.contentDescription = when (result?.status) {
            ProbeStatus.AVAILABLE -> "可用"; ProbeStatus.BLOCKED -> "受限"; ProbeStatus.LIMITED -> "仅部分内容"; else -> "未确定"
        }
        meta.visibility = if (result == null) View.GONE else View.VISIBLE
        meta.text = result?.let { listOfNotNull(
            it.region.takeIf(String::isNotEmpty)?.let { cc -> "${IpOwner.countryFlag(cc)} $cc" },
            if (it.status == ProbeStatus.UNKNOWN) "未确定" else if (it.status == ProbeStatus.LIMITED) "部分可用" else null,
            if (it.ms >= 0) "${it.ms} ms" else "查询失败或超时").joinToString(" · ") }
        if (result != null && ctx.motionEnabled()) {
            name.translationY = ctx.editorDp(7).toFloat(); name.animate().translationY(0f).setDuration(180).start()
            meta.alpha = 0f; meta.scaleX = .92f; meta.scaleY = .92f
            meta.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        }
    }
}
