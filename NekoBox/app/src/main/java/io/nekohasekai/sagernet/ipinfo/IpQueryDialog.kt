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
import kotlinx.coroutines.flow.collect

internal object IpQueryDialog {
    private val cache = QueryResultCache()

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
        val returnToNode = QueryAction(this, primary)
        val exit = QuerySection(this); val entry = QuerySection(this); val search = QuerySection(this)
        val lists = QueryPage.values().filter { it != QueryPage.REPORT }.associateWith { QueryServiceList(this, it) }
        var net = source()
        var results = cache.forRoute(net.route)
        var manualCarrier = false
        fun carrier() = if (searched == null) results.carrier else manualCarrier
        fun arrangeReport() {
            val manual = searched != null
            mode.display(if (carrier()) "三网" else "本地")
            mode.contentDescription = if (carrier()) "三网模式，切换为本地" else "本地模式，切换为三网"
            report.removeAllViews()
            if (carrier()) { report.addView(help); help.visibility = View.VISIBLE }
            if (manual) {
                returnToNode.display(if (net.hasEntry) "返回当前节点" else "返回当前网络")
                report.addView(returnToNode); report.addView(search)
            } else {
                report.addView(exit); if (net.hasEntry) report.addView(entry)
            }
        }
        lateinit var tasks: QueryTasks<String>
        fun updateDetect() {
            val keys = lists[page]?.services?.map { it.name } ?: if (searched == null) listOf("exit", "entry") else listOf("search")
            detect.display("检测", keys.any(tasks::busy))
        }
        tasks = QueryTasks(scope, ::updateDetect)
        fun render(container: QuerySection, title: String, section: ReportSection, compact: Boolean = false,
            manual: Boolean = false, pending: Boolean = false): Map<String, (AddressReport?) -> Unit> {
            val card = QueryReportCard(this@with, title, section.detail)
            section.notes.forEach(card::note)
            val slots = section.rows.associate { row -> row.ip to card.address(row.ip, row.lines, compact, manual).also {
                if (!pending) it(row.attribution)
            } }
            container.render(card)
            return slots
        }
        fun lookup(target: QuerySource, manual: Boolean, host: suspend () -> String?, save: (ReportSection) -> Unit) {
            val container = if (manual) search else entry
            val title = if (manual) "搜索结果" else "入口 IP"
            val useCarrier = carrier()
            val lookup = QueryReportLookup()
            var slots = emptyMap<String, (AddressReport?) -> Unit>()
            container.message(title, "查询中…")
            tasks.run(if (manual) "search" else "entry", {
                val final = lookup.snapshot()
                render(container, title, final, !manual, manual); save(final)
            }) {
                lookup.run(target, host(), useCarrier, manual, {
                    slots = render(container, title, it, !manual, manual, pending = true)
                }, { ip, result -> slots[ip]?.invoke(result) })
                save(lookup.snapshot())
            }
        }
        fun refreshPage(force: Boolean) {
            val target = net; val data = results; val list = lists[page]
            if (list != null) {
                list.begin()
                if (force) list.services.forEach(data.services::remove)
                list.services.forEach { service ->
                    val cached = data.services[service]
                    if (cached != null) list.bind(service, cached, animate = false) else {
                        fun finish(r: ProbeResult) { data.services[service] = r; list.bind(service, r) }
                        tasks.run(service.name, { finish(ProbeResult(ProbeStatus.UNKNOWN)) }) {
                            val r = ServiceProbe.check(service, target); currentCoroutineContext().ensureActive(); finish(r)
                        }
                    }
                }
                return
            }
            arrangeReport()
            val value = searched
            if (value != null) { lookup(target, true, { ReportAddress.host(value) }) {}; return }
            if (force) { data.exit = null; data.entry = null }
            val cached = data.exit
            if (cached != null) render(exit, target.selfTitle, cached) else {
                fun finish(s: ReportSection) { data.exit = s; render(exit, target.selfTitle, s) }
                exit.message(target.selfTitle, "查询中…")
                tasks.run("exit", { finish(ReportSection(notes = listOf("本次检测失败（查询失败或超时）"))) }) {
                    val addr = target.report(null); currentCoroutineContext().ensureActive()
                    finish(if (addr == null) ReportSection(notes = listOf("本次未取得地址报告")) else
                        ReportSection(rows = listOf(ReportRow(addr.ip, attribution = addr))))
                }
            }
            if (target.hasEntry) {
                val saved = data.entry
                if (saved != null) render(entry, "入口 IP", saved, compact = true)
                else lookup(target, false, target::server) { data.entry = it }
            }
        }
        fun syncRoute(): Boolean {
            val next = source()
            if (next.route == net.route && next.hasEntry == net.hasEntry) return false
            tasks.cancelAll(); net = next; results = cache.forRoute(next.route); visited.clear()
            searched = null; edit.setText(""); report.removeAllViews()
            listOf(search, exit, entry).forEach { it.removeAllViews() }
            arrangeReport(); return true
        }
        select = { next ->
            syncRoute()
            if (page != next || body.childCount == 0) {
                page = next; body.removeAllViews(); body.addView(lists[next] ?: report); scroll.scrollTo(0, 0)
            }
            tabs.setPage(next); updateDetect()
            if (visited.add(next)) refreshPage(false)
        }
        fun submit(value: String?) {
            syncRoute()
            if (searched == null) manualCarrier = results.carrier
            tasks.cancel("entry"); tasks.cancel("exit"); tasks.cancel("search")
            searched = value; if (value == null) edit.setText("")
            visited.remove(QueryPage.REPORT); select(QueryPage.REPORT)
            ViewCompat.getWindowInsetsController(edit)?.hide(WindowInsetsCompat.Type.ime()); scroll.scrollTo(0, 0)
        }
        returnToNode.setOnClickListener { submit(null) }
        go.setOnClickListener { submit(edit.text.toString().trim().ifEmpty { null }) }
        edit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { go.performClick(); true } else false
        }
        fun setMode(next: Boolean) {
            if (syncRoute()) { select(QueryPage.REPORT); return }
            if (searched != null) manualCarrier = next else { results.carrier = next; results.entry = null }
            tasks.cancel("entry"); tasks.cancel("search")
            visited.remove(QueryPage.REPORT); select(QueryPage.REPORT)
        }
        mode.setOnClickListener {
            if (carrier()) setMode(false) else AlertDialog.Builder(activity)
                .setTitle("切换为三网查询？")
                .setMessage("本次将把待查域名（含节点域名）提交给第三方测点，可能消耗拨测额度。纯 IP 不进行拨测。")
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton("切换并检测") { _, _ -> setMode(true) }.show()
        }
        detect.setOnClickListener { if (syncRoute()) select(page) else refreshPage(true) }
        sheet.setOnDismissListener { scope.cancel() }
        sheet.show(); select(QueryPage.REPORT)
        scope.launch { QueryRouteChanges.revisions.collect { if (syncRoute()) select(page) } }
        sheet
    }
}
