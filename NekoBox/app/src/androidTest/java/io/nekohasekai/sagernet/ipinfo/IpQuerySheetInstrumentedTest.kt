package io.nekohasekai.sagernet.ipinfo

import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.EditText
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.ui.StunActivity
import io.nekohasekai.sagernet.widget.motionEnabled
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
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

    @Test fun entryResultMovesAsExitReportExpands() = verifyEntryFrames(entryFirst = true)

    @Test fun pendingEntryMovesBeforeItsResultArrives() = verifyEntryFrames(entryFirst = false)

    private fun verifyEntryFrames(entryFirst: Boolean) {
        val entryReady = CompletableDeferred<String?>()
        var exitReady = CompletableDeferred<AddressReport?>()
        val address = AddressReport("9.9.9.9", "US", "City", "AS1", "Long organization name ".repeat(5), "", "", "", null, "")
        val source = object : QuerySource {
            override val selfTitle = "落地 IP"
            override suspend fun server() = entryReady.await()
            override suspend fun report(ip: String?) = if (ip == null) exitReady.await() else address.copy(ip = ip)
            override suspend fun addresses(host: String): List<String> = error("Unexpected lookup")
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String = error("Unexpected request")
        }
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var sheet: LargeEditorSheet
            lateinit var exit: QueryExitSection
            lateinit var entry: View
            fun entryHasResult() = entry.tree().any { it.contentDescription == "复制 IP：1.1.1.1" }
            val frames = mutableListOf<Int>()
            var onFrame: (Int) -> Unit = {}
            val listener = ViewTreeObserver.OnPreDrawListener { frames += entry.top; onFrame(entry.top); true }
            var start = 0
            scenario.onActivity {
                org.junit.Assume.assumeTrue(it.motionEnabled())
                sheet = IpQueryDialog.show(it) { source }
                exit = sheet.window!!.decorView.tree().filterIsInstance<QueryExitSection>().single()
                entry = (exit.parent as ViewGroup).getChildAt(1)
                if (entryFirst) entryReady.complete("1.1.1.1")
            }
            try {
                // onActivity() waits for the whole UI to go idle. The busy ring keeps drawing
                // until *we* release the fixture (or its 23/90 s production deadline fires).
                // Read geometry and release results on main without waiting for idle.
                fun <T> onMain(action: () -> T): T {
                    var result: Result<T>? = null
                    ins.runOnMainSync { result = runCatching(action) }
                    return result!!.getOrThrow()
                }
                fun awaitPhase(phase: String, ready: () -> Boolean) {
                    val end = SystemClock.uptimeMillis() + 6_000L
                    while (!onMain(ready)) {
                        check(SystemClock.uptimeMillis() < end) {
                            onMain { "$phase (entryFirst=$entryFirst): entry=${entry.top}, " +
                                "card=${exit.getChildAt(0)?.measuredHeight}, frames=${frames.takeLast(40)}" }
                        }
                        SystemClock.sleep(25)
                    }
                }
                awaitPhase("pending exit") {
                    entry.top > 0 && entryHasResult() == entryFirst &&
                        exit.tree().filterIsInstance<TextView>().any { it.text == "查询中…" }
                }
                onMain {
                    start = entry.top
                    entry.viewTreeObserver.addOnPreDrawListener(listener)
                    check(exitReady.complete(address))
                }
                awaitPhase("expanded exit") {
                    val measuredCard = exit.getChildAt(0).measuredHeight
                    measuredCard > start && frames.lastOrNull() == measuredCard &&
                        exit.tree().any { it.contentDescription == "复制 IP：${address.ip}" }
                }
                onMain {
                    val end = exit.getChildAt(0).measuredHeight
                    assertEquals("First drawn frame teleported: $frames", start, frames.first())
                    assertTrue("Expected multiple distinct intermediate positions: $frames",
                        frames.distinct().count { it > start && it < end } >= 2)
                    assertTrue("Entry reversed during expansion: $frames", frames.zipWithNext().all { (a, b) -> a <= b })
                    assertEquals(end, entry.top)
                    assertEquals(entryFirst, entryHasResult())
                    if (!entryFirst) entryReady.complete("1.1.1.1")
                }
                awaitPhase("entry result bound") {
                    entryHasResult() && entry.top == exit.getChildAt(0).measuredHeight
                }
                if (entryFirst) {
                    // Explicit lines make the new target taller even on a wide display.
                    val taller = address.copy(org = List(3) { address.org }.joinToString("\n"))
                    var turn = -1
                    var oldEnd = 0
                    onMain {
                        oldEnd = entry.top
                        frames.clear()
                        exitReady = CompletableDeferred()
                        onFrame = { top ->
                            if (turn < 0 && top in (start + 1) until oldEnd) {
                                turn = frames.lastIndex
                                exitReady.complete(taller)
                            }
                        }
                        val detect = sheet.window!!.decorView.tree().single { it.contentDescription == "检测" }
                        detect.performClick()
                    }
                    awaitPhase("retargeted exit") {
                        val end = exit.getChildAt(0).measuredHeight
                        turn >= 0 && end > oldEnd && frames.lastOrNull() == end
                    }
                    onMain {
                        val up = frames.drop(turn)
                        assertEquals(oldEnd, frames.first())
                        assertEquals("The new result must start at the last drawn height: $up", up.first(), up[1])
                        assertTrue("Expected smooth reversal: $up", up.zipWithNext().all { (a, b) -> b >= a })
                        assertTrue("Expected multiple distinct intermediate positions after retarget: $up",
                            up.distinct().count { it > up.first() && it < up.last() } >= 2)
                        assertEquals(exit.getChildAt(0).measuredHeight, entry.top)
                    }
                }
            } finally {
                ins.runOnMainSync { entry.viewTreeObserver.removeOnPreDrawListener(listener); sheet.dismiss() }
            }
        }
    }

    @Test fun reportUsesUnifiedLookupAndKeepsCopyTargetsAndRouteCache() {
        val queries = mutableListOf<String?>(); val resolved = mutableListOf<String>()
        var activeRoute = QueryRoute(21, 1, System.nanoTime()); var servers = 0
        val extraRequests = mutableListOf<String>()
        fun fixture() = object : QuerySource {
            override val route = activeRoute.copy()
            override val selfTitle = if (hasEntry) "落地 IP" else "当前网络出口 IP（未连接）"
            override suspend fun server(): String { servers++; return "1.1.1.1" }
            override suspend fun addresses(host: String): List<String> { resolved += host; return listOf("8.8.8.8") }
            override suspend fun report(ip: String?): AddressReport? {
                queries += ip
                val cc = if (ip == "8.8.8.8") "CN" else "US"
                return AddressReport.parse("""{"ip":"${ip ?: "9.9.9.9"}","location":{"country":"$cc"}}""", ip)
            }
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String? {
                extraRequests += url
                return null
            }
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
                    assertTrue(resolved.isEmpty())
                    val field = views().filterIsInstance<EditText>().single { it.isShown }
                    val icon = (field.parent as ViewGroup).tree().filterIsInstance<ImageView>().single()
                    assertNull(icon.background); assertNotNull(icon.colorFilter)
                    assertFalse(views().filterIsInstance<TextView>().any { it.text.toString() in setOf("报告", "AI", "流媒体") })
                    val oldLabels = listOf("本地", "三网", "配置拨测", "第三方测点")
                    assertFalse(views().filterIsInstance<TextView>().any { label -> oldLabels.any { it in label.text } })
                    assertEquals(2, queries.size)
                    assertEquals(setOf(null, "1.1.1.1"), queries.toSet())
                    assertTrue((label("落地 IP").parent as ViewGroup).tree().contains(addr("9.9.9.9")))
                    assertTrue((label("入口 IP").parent as ViewGroup).tree().contains(addr("1.1.1.1")))
                    addr("1.1.1.1").performClick()
                    assertEquals("1.1.1.1", (it.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip!!.getItemAt(0).text.toString())
                    manual("manual.example")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("manual.example"), resolved)
                    val manualCard = label("搜索结果").parent as ViewGroup
                    assertTrue(addr("8.8.8.8") in manualCard.tree()); assertFalse(manualCard.tree().filterIsInstance<TextView>().any { it.text == "黑名单" })
                    assertFalse(views().filterIsInstance<TextView>().any { it.text in listOf("落地 IP", "入口 IP", "黑名单") })
                    views().single { it.contentDescription == "检测" }.performClick()
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertEquals(listOf("manual.example", "manual.example"), resolved)
                    assertEquals(2, queries.count { it == "8.8.8.8" })
                    manual("2001:4860:4860::8888")
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    assertTrue(addr("2001:4860:4860::8888").isShown); assertEquals(2, resolved.size)
                    assertEquals(1, servers); assertEquals(1, queries.count { it == null })
                    views().single { it.contentDescription == "返回当前节点" }.performClick()
                    assertTrue(addr("1.1.1.1").isShown); assertFalse(views().filterIsInstance<TextView>().any { it.text == "搜索结果" })
                }; ins.waitForIdleSync()
                scenario.onActivity {
                    val reports = queries.toList()
                    sheet.dismiss(); sheet = IpQueryDialog.show(it) { fixture() }
                    assertTrue(addr("9.9.9.9").isShown); assertTrue(addr("1.1.1.1").isShown)
                    assertEquals(reports, queries); assertEquals(1, servers)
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
                    assertTrue("Unexpected requests: $extraRequests", extraRequests.isEmpty())
                    assertTrue(label("当前网络出口 IP（未连接）").isShown); assertEquals(3, servers)
                }
            } finally { scenario.onActivity { sheet.dismiss() } }
        }
    }

    @Test fun interruptedReportResumesOnceAndCompletedReportStaysBound() {
        val firstCancelled = CountDownLatch(1)
        var reports = 0
        val fixture = object : QuerySource {
            override val selfTitle = "当前网络出口 IP（未连接）"
            override val hasEntry = false
            override suspend fun server(): String = error("Unexpected entry query")
            override suspend fun addresses(host: String): List<String> = error("Unexpected DNS lookup")
            override suspend fun getJson(url: String, limit: Long, followRedirects: Boolean): String = error("Unexpected request: $url")
            override suspend fun report(ip: String?): AddressReport {
                assertNull(ip)
                reports++
                // The first request stays pending until ON_STOP cancels it. The restarted
                // request can finish immediately, without waiting on an idle-sync callback.
                if (reports == 1) try {
                    awaitCancellation()
                } catch (cancel: CancellationException) {
                    if (cancel !is TimeoutCancellationException) firstCancelled.countDown()
                    throw cancel
                }
                return AddressReport("9.9.9.9", "US", "", "", "", "", "", "", null, "")
            }
        }
        lateinit var sheet: LargeEditorSheet
        fun action() = sheet.window!!.decorView.tree().filterIsInstance<QueryAction>().single()
        val coverClass = io.nekohasekai.sagernet.ui.AssetsActivity::class.java
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            val monitor = ins.addMonitor(coverClass.name, null, false)
            var cover: android.app.Activity? = null
            try {
                scenario.onActivity {
                    sheet = IpQueryDialog.show(it) { fixture }
                    assertEquals(1, reports)
                    assertEquals("检测中", action().contentDescription)
                    assertFalse(action().isEnabled)
                    // Cover the host in the same UI turn that observed the pending request.
                    it.startActivity(android.content.Intent(it, coverClass))
                }
                cover = checkNotNull(monitor.waitForActivityWithTimeout(6_000L)) { "Cover activity did not launch" }
                assertTrue("ON_STOP must cancel the pending report before its timeout",
                    firstCancelled.await(6, TimeUnit.SECONDS))
                ins.runOnMainSync { cover?.finish() }
                waitUntil { scenario.state == Lifecycle.State.RESUMED }
                scenario.onActivity {
                    assertEquals(2, reports)
                }
                waitUntil {
                    var ready = false
                    scenario.onActivity { ready = action().isEnabled && action().contentDescription == "检测" }
                    ready
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity {
                    assertEquals(2, reports)
                    assertTrue(sheet.window!!.decorView.tree().any { it.contentDescription == "复制 IP：9.9.9.9" })
                }
            } finally {
                ins.removeMonitor(monitor)
                ins.runOnMainSync { cover?.let { if (!it.isFinishing && !it.isDestroyed) it.finish() }; sheet.dismiss() }
            }
        }
    }
}
