package io.nekohasekai.sagernet.ipinfo

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.ui.StunActivity
import kotlinx.coroutines.CompletableDeferred
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IpQuerySheetInstrumentedTest {
    private fun View.tree(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).tree() } else emptyList()
    private val ins get() = InstrumentationRegistry.getInstrumentation()
    private fun waitUntil(check: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 6000L
        while (!check()) { check(SystemClock.uptimeMillis() < end) { "Query UI did not reach expected state" }; SystemClock.sleep(25) }
    }

    @Test fun reportCombinesCopyTargetsAndNeverSubstitutesLocalAnswersForCarrierResults() {
        val queries = mutableListOf<String?>(); val local = mutableListOf<String>(); val remote = mutableListOf<String>()
        var activeRoute = QueryRoute(21, 1, System.nanoTime()); var servers = 0; var probes = 0
        fun fixture() = object : QuerySource {
            override val route = activeRoute.copy()
            override val selfTitle = if (hasEntry) "落地 IP" else "当前网络出口 IP（未连接）"
            override suspend fun server(): String { servers++; return "1.1.1.1" }
            override suspend fun addresses(host: String): List<String> { local += host; return listOf("8.8.8.8") }
            override suspend fun carrierDns(host: String): CarrierDnsResult {
                remote += host; return CarrierDnsResult(mapOf("移动" to listOf("4.4.4.4"), "电信" to listOf("4.4.4.4")), "测试测点 · 2/3")
            }
            override suspend fun report(ip: String?): AddressReport? {
                queries += ip
                val cc = if (ip == "8.8.8.8") "CN" else "US"
                return AddressReport.parse("""{"ip":"${ip ?: "9.9.9.9"}","location":{"country":"$cc"}}""", ip)
            }
            override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? { probes++; return null }
        }
        lateinit var sheet: LargeEditorSheet
        fun views() = sheet.window!!.decorView.tree()
        fun label(t: String) = views().filterIsInstance<TextView>().single { it.text.toString() == t }
        fun addr(ip: String) = views().single { it.contentDescription == "复制 IP：$ip" }
        fun manual(value: String) { views().filterIsInstance<EditText>().single { it.isShown }.setText(value); label("→").performClick() }
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { sheet = IpQueryDialog.show(it) { fixture() } }; ins.waitForIdleSync()
            try {
                scenario.onActivity {
                    assertTrue(label("报告").isSelected); assertTrue(local.isEmpty()); assertTrue(remote.isEmpty())
                    assertTrue(queries.containsAll(listOf(null, "1.1.1.1")))
                    assertTrue((label("落地 IP").parent as ViewGroup).tree().contains(addr("9.9.9.9")))
                    assertTrue((label("入口 IP").parent as ViewGroup).tree().contains(addr("1.1.1.1")))
                    addr("1.1.1.1").performClick()
                    assertEquals("1.1.1.1", (it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
                    manual("manual.example")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("manual.example"), local)
                    val manualCard = label("搜索结果").parent as ViewGroup
                    assertTrue(addr("8.8.8.8") in manualCard.tree()); assertFalse(manualCard.tree().filterIsInstance<TextView>().any { it.text == "黑名单" })
                    assertFalse(views().filterIsInstance<TextView>().any { it.text in listOf("落地 IP", "入口 IP", "黑名单") })
                    assertTrue(remote.isEmpty())
                    views().single { it.contentDescription == "本地模式，切换为三网" }.performClick()
                }
                waitUntil {
                    ins.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("切换并检测")?.firstOrNull { it.isClickable }
                        ?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
                }
                waitUntil { var done = false; scenario.onActivity { done = remote.isNotEmpty() }; done }
                scenario.onActivity {
                    assertEquals(listOf("manual.example"), remote); assertEquals(listOf("manual.example"), local)
                    assertTrue(label("测试测点 · 2/3").isShown); assertTrue(label("联通 · 本次未取得解析结果").isShown)
                    assertTrue(views().any { it.contentDescription == "配置拨测" && it.isShown })
                    assertTrue(label("移动 / 电信").isShown); assertEquals(1, views().count { it.contentDescription == "复制 IP：4.4.4.4" }); assertEquals(1, queries.count { it == "4.4.4.4" })
                    manual("2001:4860:4860::8888")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(addr("2001:4860:4860::8888").isShown); assertEquals(1, local.size); assertEquals(1, remote.size)
                    assertEquals(1, servers); assertEquals(1, queries.count { it == null })
                    views().single { it.contentDescription == "返回当前节点" }.performClick()
                    assertTrue(addr("1.1.1.1").isShown); assertFalse(views().filterIsInstance<TextView>().any { it.text == "搜索结果" })
                    assertTrue(views().any { it.contentDescription == "本地模式，切换为三网" })
                    label("AI").performClick(); label("流媒体").performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    val measured = probes; assertTrue(measured > 0); val reports = queries.toList()
                    sheet.dismiss(); sheet = IpQueryDialog.show(it) { fixture() }
                    assertTrue(addr("9.9.9.9").isShown); assertTrue(addr("1.1.1.1").isShown)
                    label("AI").performClick(); label("流媒体").performClick(); label("报告").performClick()
                    assertEquals(measured, probes); assertEquals(reports, queries); assertEquals(1, servers)
                    views().single { it.contentDescription == "检测" }.performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(2, servers); assertEquals(2, queries.count { it == null })
                    activeRoute = activeRoute.copy(profileId = 22); QueryRouteChanges.changed()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(3, servers); assertEquals(3, queries.count { it == null })
                    activeRoute = activeRoute.copy(profileId = null); QueryRouteChanges.changed()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(label("当前网络出口 IP（未连接）").isShown)
                    assertFalse(views().filterIsInstance<TextView>().any { it.text == "入口 IP" })
                    assertEquals(3, servers); assertEquals(4, queries.count { it == null })
                    manual("8.8.8.8"); manual("")
                    assertTrue(label("当前网络出口 IP（未连接）").isShown); assertEquals(3, servers)
                }
            } finally { scenario.onActivity { sheet.dismiss() } }
        }
    }
    @Test fun topDetectRechecksWholeTabAndCompletedRowsMoveAvailableFirst() {
        val gate = CompletableDeferred<Unit>(); val probes = mutableListOf<String>()
        val fixture = object : QuerySource {
            override val selfTitle = "当前网络出口 IP（未连接）"
            override suspend fun server(): String? = null
            override suspend fun addresses(host: String) = emptyList<String>()
            override suspend fun report(ip: String?): AddressReport? = null
            override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? {
                probes += url; gate.await()
                return if (url.contains("api.x.ai")) ProbeReply(200, url.toHttpUrl(), Headers.Builder().build(), "ip=1.1.1.1\nloc=JP") else null
            }
        }
        lateinit var sheet: LargeEditorSheet
        fun views() = sheet.window!!.decorView.tree()
        fun label(t: String) = views().filterIsInstance<TextView>().single { it.text.toString() == t }
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { sheet = IpQueryDialog.show(it) { fixture } }; ins.waitForIdleSync()
            try {
                // The busy ring deliberately animates until the fixture is released. Waiting for
                // UI idleness here can outlast the 10s query deadline and observe the idle button.
                scenario.onActivity {
                    label("AI").performClick()
                    assertTrue(label("AI").isSelected)
                    val busy = views().filterIsInstance<QueryAction>().singleOrNull { it.contentDescription == "检测中" }
                    assertTrue("Pending AI probes must show one disabled busy action", busy != null && busy.isShown && !busy.isEnabled)
                    assertFalse(views().any { it.contentDescription?.contains("重新检测") == true })
                    gate.complete(Unit)
                }
                waitUntil {
                    var sorted = false; scenario.onActivity {
                        val labels = views().filterIsInstance<TextView>().map { it.text.toString() }
                        sorted = labels.indexOf("Grok") in 0 until labels.indexOf("ChatGPT")
                    }; sorted
                }
                scenario.onActivity {
                    val labels = views().filterIsInstance<TextView>().map { it.text.toString() }
                    assertTrue(labels.any { "可用" in it && "JP" in it }); assertTrue(labels.any { "本次检测失败" in it })
                    assertFalse(labels.any { "未确定" in it }); probes.clear()
                    views().single { it.contentDescription == "检测" }.performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(probes.any { "api.x.ai" in it }); assertTrue(probes.any { "chatgpt.com" in it })
                    label("报告").performClick(); assertFalse(views().filterIsInstance<TextView>().any { it.text == "Grok" })
                }
            } finally { scenario.onActivity { sheet.dismiss() } }
        }
    }
}
