package io.nekohasekai.sagernet.ipinfo

import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.ui.LargeEditorSheet
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class IpQuerySheetInstrumentedTest {
    private fun View.tree(): List<View> = listOf(this) + if (this is ViewGroup)
        (0 until childCount).flatMap { getChildAt(it).tree() } else emptyList()

    @Test fun switchingAndSearchingNeverReplaceTheNodeEntryOrShowRowsOnReport() {
        val queries = mutableListOf<String?>(); val hosts = mutableListOf<String>(); val probes = mutableListOf<String>()
        val fixture = object : QuerySource {
            override val selfTitle = "落地 IP"
            override suspend fun server() = "node.example"
            override suspend fun addresses(host: String): List<String> {
                hosts += host; return if (host == "node.example") listOf("1.1.1.1") else listOf("8.8.8.8")
            }
            override suspend fun report(ip: String?): AddressReport? {
                queries += ip; return AddressReport.parse("""{"ip":"${ip ?: "9.9.9.9"}"}""", ip)
            }
            override suspend fun fetch(url: String, follow: Boolean, head: Boolean, limit: Long): ProbeReply? {
                probes += url; return null
            }
        }
        lateinit var sheet: LargeEditorSheet
        fun views() = sheet.window!!.decorView.tree()
        fun label(t: String) = views().filterIsInstance<TextView>().single { it.text.toString() == t }
        fun idle() = InstrumentationRegistry.getInstrumentation().waitForIdleSync()
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { sheet = IpQueryDialog.show(it) { fixture } }; idle()
            try {
                scenario.onActivity {
                    assertTrue(label("报告").isSelected); assertTrue(views().any { it is ScrollView })
                    assertEquals(listOf("node.example"), hosts); assertTrue(probes.isEmpty()); assertTrue(queries.containsAll(listOf(null, "1.1.1.1")))
                    label("流媒体").performClick()
                }; idle()
                scenario.onActivity {
                    assertTrue(label("流媒体").isSelected); assertTrue(label("Netflix").isShown)
                    assertFalse(views().filterIsInstance<TextView>().any { it.text == "ChatGPT" || it.text == fixture.selfTitle })
                    probes.clear(); views().single { it.contentDescription == "Netflix · 重新检测" }.performClick()
                }; idle()
                scenario.onActivity {
                    assertEquals(listOf("https://www.netflix.com/title/70143836"), probes)
                    views().filterIsInstance<EditText>().single { it.isShown }.setText("manual.example")
                    label("→").performClick()
                }; idle()
                scenario.onActivity {
                    assertTrue(label("报告").isSelected); assertFalse(views().filterIsInstance<TextView>().any { it.text == "Netflix" })
                    assertEquals(listOf("node.example", "manual.example"), hosts); assertTrue(queries.contains("8.8.8.8"))
                    assertTrue(label("1.1.1.1").isShown); assertTrue(label("8.8.8.8").isShown); assertTrue(label("9.9.9.9").isShown)
                }
            } finally { scenario.onActivity { sheet.dismiss() } }
        }
    }
}
