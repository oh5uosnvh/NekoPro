package io.nekohasekai.sagernet.group

import android.net.VpnService
import android.os.SystemClock
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.bg.BaseService
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Disposable API 35 emulator. Both YAML nodes terminate CONNECT locally. The TEST-NET
 * destination has no HTTP server; a successful marker can only come from the selected node. */
@RunWith(AndroidJUnit4::class)
class AppRouteTrafficInstrumentedTest {
    private class Node(val marker: String) : Closeable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port get() = listener.localPort
        val latencyPort = 18082
        val path = "/latency/${UUID.randomUUID()}"
        val testUrl get() = "http://203.0.113.7:$latencyPort$path"
        val replies = AtomicInteger()
        val rejectedApp = AtomicInteger()
        val rejectedTest = AtomicInteger()
        @Volatile private var online = true
        @Volatile private var active: Socket? = null

        // Keep the same listener, profile and proxy port throughout the outage.
        fun cut() { online = false; active?.close() }
        fun restore() { online = true }

        private val worker = thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = try { listener.accept() } catch (_: IOException) { break }
                active = socket
                try {
                    socket.use { serve(it) }
                } catch (_: IOException) { /* closed by cut(), peer, or read timeout */ }
                finally { active = null }
            }
        }

        private fun serve(socket: Socket) {
            socket.soTimeout = 3500
            val reader = socket.getInputStream().bufferedReader()
            val out = socket.getOutputStream()
            val request = reader.readLine() ?: return
            if (!request.startsWith("CONNECT 203.0.113.7:")) return
            val target = request.substringAfter("CONNECT ").substringBefore(' ')
            while (!reader.readLine().isNullOrEmpty()) Unit
            if (!online) {
                when (target) {
                    "203.0.113.7:18080" -> rejectedApp.incrementAndGet()
                    "203.0.113.7:$latencyPort" -> rejectedTest.incrementAndGet()
                }
                out.write("HTTP/1.1 503 Unavailable\r\nContent-Length: 0\r\n\r\n".toByteArray())
                return
            }
            out.write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
            when (reader.readLine()) {
                "probe" -> out.write("$marker\n".toByteArray())
                "hold" -> {
                    out.write("$marker live\n".toByteArray())
                    if (reader.readLine() == "still live?") out.write("$marker live\n".toByteArray())
                }
                "GET $path HTTP/1.1" -> if (target == "203.0.113.7:$latencyPort") {
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    // The real RTT test can issue two GETs. Force a fresh tunnel for each.
                    out.write("HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n".toByteArray())
                    replies.incrementAndGet()
                }
            }
        }

        override fun close() { listener.close(); active?.close(); worker.join(4000) }
    }

    private fun awaitMarker(port: Int, expected: String) {
        val deadline = SystemClock.elapsedRealtime() + 25000
        var observed = "no connection"
        do {
            observed = runCatching { Socket().use {
                it.connect(InetSocketAddress("203.0.113.7", port), 900)
                it.soTimeout = 1300
                it.getOutputStream().write("probe\n".toByteArray())
                it.getInputStream().bufferedReader().readLine() ?: "EOF"
            } }.getOrElse { it.javaClass.simpleName }
            if (observed == expected) return
            SystemClock.sleep(250)
        } while (SystemClock.elapsedRealtime() < deadline)
        assertEquals("Fresh TCP connection to port $port", expected, observed)
    }

    private fun await(description: String, condition: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + 25000
        do {
            if (condition()) return
            SystemClock.sleep(100)
        } while (SystemClock.elapsedRealtime() < end)
        fail(description)
    }

    private fun awaitControl(scenario: ActivityScenario<MainActivity>, expectSuccess: Boolean, evidence: () -> Boolean) {
        await("Control bar: missing fresh ${if (expectSuccess) "success" else "failure"} on selected proxy") {
            var displayed = false
            scenario.onActivity { activity ->
                val delay = activity.findViewById<TextView>(R.id.vpn_bar_delay)
                val text = delay.text.toString()
                val ms = Regex("[0-9]+").find(text)?.value
                displayed = delay.isShown && if (expectSuccess) {
                    ms != null && text == activity.getString(R.string.vpn_bar_latency, ms)
                } else text == activity.getString(R.string.vpn_bar_latency_failed)
            }
            displayed && evidence()
        }
    }

    private fun clickControl(scenario: ActivityScenario<MainActivity>) = scenario.onActivity { activity ->
        val readouts = activity.findViewById<View>(R.id.vpn_bar_readouts)
        assertTrue("VPN readouts must be visible and enabled", readouts.isShown && readouts.isClickable)
        assertTrue(readouts.performClick())
    }

    private fun checkSameNode(id: Long, scenario: ActivityScenario<MainActivity>) {
        assertEquals("User selection", id, DataStore.selectedProxy)
        assertEquals("Active profile", id, DataStore.currentProfile)
        scenario.onActivity { assertTrue("VPN must be established", it.connection.service?.isVpnEstablished == true) }
    }

    private fun importNodes(group: Long, vararg exits: Node): List<Long> {
        val yaml = exits.joinToString("\n", prefix = "proxies:\n") {
            "  - {name: ${it.marker}, type: http, server: 127.0.0.1, port: ${it.port}}"
        }
        return runBlocking { requireNotNull(RawUpdater.parseRaw(yaml)) }.mapIndexed { i, bean ->
            SagerDatabase.proxyDao.addProxy(ProxyEntity(groupId = group, userOrder = i + 1L).putBean(bean))
        }
    }

    private fun withRunningVpn(test: (ActivityScenario<MainActivity>) -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            SagerNet.startService()
            try { test(scenario) } finally {
                SagerNet.stopService()
                // stopService is a broadcast; do not delete the profile while teardown still uses it.
                await("VPN teardown did not finish") { DataStore.serviceState == BaseService.State.Stopped }
            }
        }
    }

    @Test fun yamlNodesManualPortAndApplicationRulesChooseActualExit() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val rules = SagerDatabase.rulesDao
        Node("A").use { a -> Node("B").use { b ->
            withVpnFixture(a) { group, created ->
                val nodes = importNodes(group, a, b)
                assertEquals(2, nodes.size)
                DataStore.selectedProxy = nodes.first()
                created += rules.createRule(RuleEntity(name = "Manual port", port = "18081", outbound = nodes.last(), enabled = true))
                withRunningVpn {
                    awaitMarker(18080, "A")
                    awaitMarker(18081, "B")
                    val appRule = RuleEntity(name = "This client", packages = setOf(ctx.packageName), outbound = nodes.last(), enabled = true, userOrder = -1)
                    created += rules.createRule(appRule)
                    SagerNet.reloadService()
                    awaitMarker(18080, "B")
                    rules.updateEnabled(created.last(), false)
                    SagerNet.reloadService()
                    awaitMarker(18080, "A")
                }
            }
        } }
    }

    @Test fun currentNodeRecoversFreshAppTrafficAndControlBarUrlTest() {
        Node("A-${UUID.randomUUID()}").use { a -> withVpnFixture(a) { group, _ ->
            val id = importNodes(group, a).single()
            DataStore.selectedProxy = id // the only selection, before starting the VPN
            withRunningVpn { scenario ->
                awaitMarker(18080, a.marker)
                // Drain MainActivity's automatic on-connect URLTest before the manual clicks.
                awaitControl(scenario, true) { a.replies.get() > 0 }
                checkSameNode(id, scenario)

                Socket().use { socket ->
                    socket.connect(InetSocketAddress("203.0.113.7", 18080), 2000)
                    socket.soTimeout = 3000
                    val reader = socket.getInputStream().bufferedReader()
                    val out = socket.getOutputStream()
                    out.write("hold\n".toByteArray())
                    assertEquals("${a.marker} live", reader.readLine())
                    a.cut()
                    val result = try {
                        out.write("still live?\n".toByteArray())
                        reader.readLine()
                    } catch (_: IOException) { null }
                    assertNull("The established stream must no longer deliver data", result)
                }
                val duringFault = try { Socket().use { socket ->
                    socket.connect(InetSocketAddress("203.0.113.7", 18080), 2000)
                    socket.soTimeout = 2000
                    socket.getOutputStream().write("probe\n".toByteArray())
                    socket.getInputStream().bufferedReader().readLine()
                } } catch (_: IOException) { null }
                assertNull("A new app request cannot succeed during the outage", duringFault)
                await("No failed app CONNECT at the selected node") { a.rejectedApp.get() > 0 }
                clickControl(scenario)
                awaitControl(scenario, false) { a.rejectedTest.get() > 0 }
                checkSameNode(id, scenario)

                a.restore() // same listener; no reload, new selection, direct fallback, or service start
                awaitMarker(18080, a.marker)
                val beforeClick = a.replies.get()
                clickControl(scenario)
                awaitControl(scenario, true) { a.replies.get() > beforeClick }
                checkSameNode(id, scenario)
            }
        } }
    }

    private fun withVpnFixture(a: Node, test: (Long, MutableList<Long>) -> Unit) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertNull("CI must grant ACTIVATE_VPN on the disposable emulator", VpnService.prepare(ctx))
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val rules = SagerDatabase.rulesDao
        val oldGroup = DataStore.selectedGroup
        val oldProxy = DataStore.selectedProxy
        val oldCurrent = DataStore.currentProfile
        val oldMode = DataStore.serviceMode
        val oldRoute = DataStore.routeMode
        val oldApps = DataStore.proxyApps
        val oldSniff = DataStore.trafficSniffing
        val oldEnabled = rules.enabledRules().map { it.id }
        val group = groups.createGroup(ProxyGroup(name = "App route fixture", type = GroupType.BASIC,
            connectionTestOverride = a.testUrl))
        val created = mutableListOf<Long>()
        try {
            oldEnabled.forEach { rules.updateEnabled(it, false) }
            DataStore.serviceMode = Key.MODE_VPN
            DataStore.routeMode = 0
            DataStore.proxyApps = false
            DataStore.trafficSniffing = 0
            DataStore.selectedGroup = group
            test(group, created)
        } finally {
            created.forEach { rules.deleteById(it) }
            oldEnabled.forEach { rules.updateEnabled(it, true) }
            DataStore.selectedGroup = oldGroup
            DataStore.selectedProxy = oldProxy
            DataStore.currentProfile = oldCurrent
            DataStore.routeMode = oldRoute
            DataStore.serviceMode = oldMode
            DataStore.trafficSniffing = oldSniff
            DataStore.proxyApps = oldApps
            profiles.deleteByGroup(group)
            groups.deleteById(group)
        }
    }
}
