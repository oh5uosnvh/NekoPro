package io.nekohasekai.sagernet.group

import android.net.VpnService
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.Key
import io.nekohasekai.sagernet.SagerNet
import io.nekohasekai.sagernet.database.*
import io.nekohasekai.sagernet.ui.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Disposable API 35 emulator. Both YAML nodes terminate CONNECT locally. The TEST-NET
 * destination has no HTTP server; a successful marker can only come from the selected node. */
@RunWith(AndroidJUnit4::class)
class AppRouteTrafficInstrumentedTest {
    private class Node(val marker: String) : Closeable {
        private val listener = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val port get() = listener.localPort
        private val worker = thread(isDaemon = true) {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                runCatching { socket.use {
                    it.soTimeout = 3000
                    val reader = it.getInputStream().bufferedReader()
                    val request = reader.readLine() ?: return@use
                    if (!request.startsWith("CONNECT 203.0.113.7:")) return@use
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    it.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    if (reader.readLine() == "probe") {
                        it.getOutputStream().write("$marker\n".toByteArray())
                    }
                } }
            }
        }
        override fun close() { listener.close(); worker.join(3500) }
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

    @Test fun yamlNodesManualPortAndApplicationRulesChooseActualExit() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        assertNull("CI must grant ACTIVATE_VPN on the disposable emulator", VpnService.prepare(ctx))
        val groups = SagerDatabase.groupDao
        val profiles = SagerDatabase.proxyDao
        val rules = SagerDatabase.rulesDao
        val oldProxy = DataStore.selectedProxy
        val oldCurrent = DataStore.currentProfile
        val oldMode = DataStore.serviceMode
        val oldRoute = DataStore.routeMode
        val oldApps = DataStore.proxyApps
        val oldSniff = DataStore.trafficSniffing
        val oldEnabled = rules.enabledRules().map { it.id }
        val group = groups.createGroup(ProxyGroup(name = "App route fixture", type = GroupType.BASIC))
        val created = mutableListOf<Long>()
        try {
            oldEnabled.forEach { rules.updateEnabled(it, false) }
            DataStore.serviceMode = Key.MODE_VPN
            DataStore.routeMode = 0
            DataStore.proxyApps = false
            DataStore.trafficSniffing = 0
            Node("A").use { a -> Node("B").use { b ->
                val yaml = """
                    proxies:
                      - {name: A, type: http, server: 127.0.0.1, port: ${a.port}}
                      - {name: B, type: http, server: 127.0.0.1, port: ${b.port}}
                """.trimIndent()
                val nodes = runBlocking { requireNotNull(RawUpdater.parseRaw(yaml)) }.mapIndexed { i, bean ->
                    profiles.addProxy(ProxyEntity(groupId = group, userOrder = i + 1L).putBean(bean))
                }
                assertEquals(2, nodes.size)
                DataStore.selectedProxy = nodes.first()
                created += rules.createRule(RuleEntity(name = "Manual port", port = "18081", outbound = nodes.last(), enabled = true))
                ActivityScenario.launch(MainActivity::class.java).use {
                    SagerNet.startService()
                    try {
                        awaitMarker(18080, "A")
                        awaitMarker(18081, "B")
                        val appRule = RuleEntity(name = "This client", packages = setOf(ctx.packageName), outbound = nodes.last(), enabled = true, userOrder = -1)
                        created += rules.createRule(appRule)
                        SagerNet.reloadService()
                        awaitMarker(18080, "B")
                        rules.updateEnabled(created.last(), false)
                        SagerNet.reloadService()
                        awaitMarker(18080, "A")
                    } finally { SagerNet.stopService() }
                }
            } }
        } finally {
            created.forEach { rules.deleteById(it) }
            oldEnabled.forEach { rules.updateEnabled(it, true) }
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
