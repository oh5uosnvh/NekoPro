package io.nekohasekai.sagernet.ipinfo

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal object IpQueryDialog {
    fun show(activity: AppCompatActivity, source: () -> QuerySource = ::QueryNetwork): LargeEditorSheet = with(activity) {
        val primary = getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val mode = QueryAction(this, primary).apply { display("本地") }
        val detect = QueryAction(this, primary).apply { display("检测") }
        val actions = LinearLayout(this).apply { addView(mode); addView(detect) }
        val sheet = LargeEditorSheet(this, R.string.ip_query_title, null, alwaysExpanded = true, headerActions = actions)
        val scope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        val root = column(); sheet.setBody(root)
        val edit = EditText(this).apply {
            setSingleLine(true); setHint(R.string.ip_query_search_hint); textSize = 15f; background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val go = queryText("→", 20f).apply {
            gravity = Gravity.CENTER; background = editorShape(primary, editorDp(28).toFloat())
            setTextColor(Color.WHITE); contentDescription = getString(R.string.ip_query_search); isFocusable = true
        }
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = editorCapsule(); setPadding(editorDp(12), 0, editorDp(3), 0)
            addView(ImageView(this@with).apply {
                setImageResource(R.drawable.ic_topbar_search); importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                // The original toolbar glyph is pure white: give it an accent field in light themes, too.
                background = editorShape(primary, editorDp(18).toFloat()); val pad = editorDp(4); setPadding(pad, pad, pad, pad)
            }, editorDp(28), editorDp(28))
            addView(edit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = editorDp(5) }); addView(go, editorDp(50), editorDp(42))
        }, -1, editorDp(48))
        var page = QueryPage.REPORT
        var carrier = false
        var searched: String? = null
        val visited = mutableSetOf<QueryPage>()
        lateinit var select: (QueryPage) -> Unit
        val tabs = QueryTabs(this, primary) { select(it) }
        root.addView(tabs, LinearLayout.LayoutParams(-1, editorDp(44)).apply { setMargins(0, editorDp(10), 0, editorDp(8)) })
        val body = column()
        val scroll = ScrollView(this).apply { addView(body) }; root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val report = column()
        val help = LinearLayout(this).apply {
            visibility = View.GONE; gravity = Gravity.CENTER_VERTICAL
            addView(queryText("三网 · 域名提交给第三方测点，可能消耗额度", 13f), LinearLayout.LayoutParams(0, -2, 1f))
            addView(QueryAction(this@with, primary).apply { display("配置拨测"); setOnClickListener { CarrierDnsSettings.show(activity) } })
        }
        val exit = QuerySection(this); val entry = QuerySection(this); val search = QuerySection(this)
        listOf(help, search, exit, entry).forEach { report.addView(it) }
        val lists = QueryPage.values().filter { it != QueryPage.REPORT }.associateWith { QueryServiceList(this, it) }
        lateinit var tasks: QueryTasks<String>
        fun updateDetect() {
            val keys = lists[page]?.services?.map { it.name } ?: listOf("exit", "entry", "search")
            detect.display("检测", keys.any(tasks::busy))
        }
        tasks = QueryTasks(scope, ::updateDetect)
        fun lookup(key: String, container: QuerySection, net: QuerySource, host: suspend () -> String?) {
            val manual = key == "search"
            val title = if (manual) "搜索结果" else "入口 IP"
            val useCarrier = carrier
            container.message(title, "查询中…")
            val pending = mutableMapOf<String, MutableList<(AddressReport?) -> Unit>>()
            var resolved = false
            tasks.run(key, {
                if (!resolved) container.message(title, "本次检测失败（查询失败或超时）")
                else pending.values.flatten().forEach { it(null) }
            }) {
                val name = host()
                if (name == null) {
                    container.message(title, if (manual) "请输入有效 IP 或域名" else "没有已连接的单一节点地址"); return@run
                }
                val literal = ReportAddress.literal(name)
                val detail = if (literal != null) "" else "$name · ${if (useCarrier) "三网" else "本机 DNS"}"
                val card = QueryReportCard(this@with, title, detail)
                fun add(raw: List<String>, group: String = "") {
                    val ips = raw.mapNotNull(ReportAddress::literal).distinct()
                    if (ips.isEmpty()) card.note(if (group.isEmpty()) "本次未取得解析结果" else "$group · 本次未取得解析结果")
                    ips.forEachIndexed { index, ip -> pending.getOrPut(ip) { mutableListOf() }.add(
                        card.address(ip, if (index == 0) group else "", compact = !manual, manual = manual)) }
                }
                when {
                    literal != null -> add(listOf(literal))
                    useCarrier -> {
                        val result = net.carrierDns(name)
                        if (result.note.isNotBlank()) card.note(result.note)
                        result.displayGroups().forEach { (group, ips) -> add(ips, group) }
                    }
                    else -> add(net.addresses(name))
                }
                resolved = true; container.render(card)
                // Keep carrier groups in order; attribute a shared address once, then bind all occurrences.
                val limit = Semaphore(4)
                coroutineScope {
                    pending.keys.toList().forEach { ip -> launch {
                        val addr = try { limit.withPermit { net.report(ip) } }
                            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                        pending.remove(ip)?.forEach { it(addr) }
                    } }
                }
            }
        }
        fun refreshReport() {
            val net = source()
            exit.message(net.selfTitle, "查询中…")
            tasks.run("exit", { exit.message(net.selfTitle, "本次检测失败（查询失败或超时）") }) {
                val addr = net.report(null)
                if (addr == null) exit.message(net.selfTitle, "本次未取得地址报告") else {
                    val card = QueryReportCard(this@with, net.selfTitle)
                    card.address(addr.ip, "", compact = false, manual = false)(addr); exit.render(card)
                }
            }
            lookup("entry", entry, net, net::server)
            searched?.let { lookup("search", search, net) { ReportAddress.host(it) } }
        }
        fun refreshPage() {
            val list = lists[page]
            if (list == null) { refreshReport(); return }
            val net = source(); list.begin()
            list.services.forEach { service -> tasks.run(service.name, { list.bind(service, ProbeResult(ProbeStatus.UNKNOWN)) }) {
                list.bind(service, ServiceProbe.check(service, net))
            } }
        }
        select = { next ->
            if (page != next || body.childCount == 0) {
                page = next; body.removeAllViews(); body.addView(lists[next] ?: report); scroll.scrollTo(0, 0)
            }
            tabs.setPage(next); updateDetect()
            if (visited.add(next)) refreshPage()
        }
        fun submit() {
            val value = edit.text.toString().trim()
            select(QueryPage.REPORT); searched = value
            lookup("search", search, source()) { ReportAddress.host(value) }
            ViewCompat.getWindowInsetsController(edit)?.hide(WindowInsetsCompat.Type.ime()); scroll.scrollTo(0, 0)
        }
        go.setOnClickListener { submit() }; edit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { submit(); true } else false
        }
        fun setMode(next: Boolean) {
            carrier = next; mode.display(if (next) "三网" else "本地")
            mode.contentDescription = if (next) "三网模式，切换为本地" else "本地模式，切换为三网"
            help.visibility = if (next) View.VISIBLE else View.GONE
            select(QueryPage.REPORT); refreshReport()
        }
        mode.contentDescription = "本地模式，切换为三网"
        mode.setOnClickListener {
            if (carrier) setMode(false) else AlertDialog.Builder(activity)
                .setTitle("切换为三网查询？")
                .setMessage("本次将把待查域名（含节点域名）提交给第三方测点，可能消耗拨测额度。纯 IP 不进行拨测。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("切换并检测") { _, _ -> setMode(true) }.show()
        }
        detect.setOnClickListener { refreshPage() }
        sheet.setOnDismissListener { scope.cancel() }
        sheet.show(); select(QueryPage.REPORT)
        sheet
    }
}
