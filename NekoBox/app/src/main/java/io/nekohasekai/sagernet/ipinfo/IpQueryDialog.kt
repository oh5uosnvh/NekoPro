package io.nekohasekai.sagernet.ipinfo

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.getColorAttr
import io.nekohasekai.sagernet.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal object IpQueryDialog {
    fun show(activity: AppCompatActivity, source: () -> QuerySource = ::QueryNetwork): LargeEditorSheet = with(activity) {
        val sheet = LargeEditorSheet(this, R.string.ip_query_title, null,
            secondaryIcon = R.drawable.query_refresh, secondaryLabel = R.string.ip_query_refresh,
            centerTitle = true, alwaysExpanded = true)
        sheet.trash.visibility = View.GONE
        sheet.save.visibility = View.GONE
        val refresh = requireNotNull(sheet.secondary)
        val scope = CoroutineScope(lifecycleScope.coroutineContext + SupervisorJob(lifecycleScope.coroutineContext[Job]))
        val root = column()
        sheet.setBody(root)
        val primary = getColorAttr(androidx.appcompat.R.attr.colorPrimary)
        val edit = EditText(this).apply {
            setSingleLine(true); setHint(R.string.ip_query_search_hint); textSize = 15f; background = null
            imeOptions = EditorInfo.IME_ACTION_SEARCH
        }
        val go = queryText("→", 20f).apply {
            gravity = Gravity.CENTER; background = editorShape(primary, editorDp(28).toFloat())
            setTextColor(Color.WHITE); contentDescription = getString(R.string.ip_query_search)
        }
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL; background = editorCapsule()
            setPadding(editorDp(14), 0, editorDp(3), 0)
            addView(queryText("🔍", 22f), LinearLayout.LayoutParams(editorDp(28), -2))
            addView(edit, LinearLayout.LayoutParams(0, -2, 1f)); addView(go, editorDp(50), editorDp(42))
        }, -1, editorDp(48))
        val tabs = LinearLayout(this).apply { background = editorCapsule() }
        root.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { setMargins(0, editorDp(10), 0, editorDp(8)) })
        val body = column()
        val scroll = ScrollView(this).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val report = column(); val exit = column(); val entry = column(); val search = column()
        listOf(search, exit, entry).forEach { report.addView(it) }
        val pages = QueryPage.values().associateWith { if (it == QueryPage.REPORT) report else column() }
        val rows = QueryService.values().associateWith { service ->
            QueryRow(this, service).also { pages.getValue(service.page).addView(it.row) }
        }
        var page = QueryPage.REPORT
        var searched: String? = null
        val visited = mutableSetOf<QueryPage>()
        fun keys() = if (page == QueryPage.REPORT) listOf("exit", "entry", "search")
            else rows.keys.filter { it.page == page }.map { it.name }
        lateinit var tasks: QueryTasks<String>
        tasks = QueryTasks(scope, {
            refresh.spin(keys().any { tasks.busy(it) })
            rows.forEach { (service, row) -> row.retry.spin(tasks.busy(service.name)) }
        })
        fun check(service: QueryService, net: QuerySource = source()) {
            val row = rows.getValue(service)
            row.bind(null)
            tasks.run(service.name, { row.bind(ProbeResult(ProbeStatus.UNKNOWN)) }) {
                row.bind(ServiceProbe.check(service, net))
            }
        }
        rows.forEach { (service, row) -> row.retry.setOnClickListener { check(service) } }

        fun lookup(key: String, container: LinearLayout, net: QuerySource, host: suspend () -> String?) {
            val title = if (key == "entry") "入口 IP" else "搜索结果"
            container.message(title, "查询中…")
            var haveAddresses = false
            tasks.run(key, {
                if (haveAddresses) container.addView(queryText("部分地址未取得归属", 13f))
                else container.message(title, "查询超时或失败")
            }) {
                val name = host()
                if (name == null) {
                    container.message(title, if (key == "entry") "没有已连接的单一节点地址" else "请输入有效 IP 或域名")
                    return@run
                }
                val domain = ReportAddress.literal(name) == null
                val source = if (domain) "$title · 本机 DNS（非三网）" else title
                val ips = net.addresses(name)
                haveAddresses = ips.isNotEmpty()
                container.message(source, if (domain) name else "")
                if (ips.isEmpty()) container.addView(queryText("无可用解析结果", 14f))
                // Show all resolved addresses before waiting for slower attribution. Keep ordering stable.
                val limit = Semaphore(4)
                coroutineScope {
                    ips.forEach { ip ->
                        val slot = column(); container.addView(slot); slot.message(ip, "归属未知")
                        launch {
                            val addr = limit.withPermit { net.report(ip) } ?: return@launch
                            if (key == "search") slot.reportCard(addr) else slot.message(ip, addr.placeAndOwner())
                        }
                    }
                }
            }
        }
        fun refreshPage() {
            val net = source()
            if (page == QueryPage.REPORT) {
                exit.message(net.selfTitle, "查询中…")
                tasks.run("exit", { exit.message(net.selfTitle, "查询超时或失败") }) {
                    val addr = net.report(null)
                    exit.message(net.selfTitle, if (addr == null) "未取得地址报告" else "")
                    if (addr != null) exit.reportCard(addr, clear = false)
                }
                lookup("entry", entry, net, net::server)
                searched?.let { lookup("search", search, net) { ReportAddress.host(it) } }
            } else rows.keys.filter { it.page == page }.forEach { check(it, net) }
        }
        val labels = listOf(R.string.ip_query_tab_report, R.string.ip_query_tab_ai, R.string.ip_query_tab_streaming)
        fun select(next: QueryPage) {
            page = next
            body.removeAllViews(); body.addView(pages.getValue(page)); scroll.scrollTo(0, 0)
            QueryPage.values().forEach { p -> (tabs.getChildAt(p.ordinal) as TextView).apply {
                isSelected = p == page
                background = if (isSelected) editorShape(primary, editorDp(28).toFloat()) else null
                setTextColor(if (isSelected) Color.WHITE else editorColor(R.color.surge_text_primary))
            } }
            refresh.spin(keys().any { tasks.busy(it) })
            if (visited.add(next)) refreshPage()
        }
        QueryPage.values().forEach { p -> tabs.addView(queryText(getString(labels[p.ordinal]), 15f).apply {
            gravity = Gravity.CENTER; setOnClickListener { select(p) }
        }, LinearLayout.LayoutParams(0, editorDp(44), 1f)) }
        fun submit() {
            select(QueryPage.REPORT)
            val value = edit.text.toString().trim()
            searched = value
            lookup("search", search, source()) { ReportAddress.host(value) }
            scroll.scrollTo(0, 0)
        }
        go.setOnClickListener { submit() }; edit.setOnEditorActionListener { _, id, _ ->
            if (id == EditorInfo.IME_ACTION_SEARCH) { submit(); true } else false
        }
        refresh.setOnClickListener { refreshPage() }
        sheet.setOnDismissListener { scope.cancel(); refresh.spin(false); rows.values.forEach { it.retry.spin(false) } }
        sheet.show(); select(QueryPage.REPORT)
        sheet
    }
}
