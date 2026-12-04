package io.nekohasekai.sagernet.ui

import android.os.SystemClock
import android.view.View
import androidx.appcompat.widget.SearchView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupSearchInstrumentedTest {
    private fun page(host: MainActivity) = host.supportFragmentManager.fragments.filterIsInstance<GroupFragment>().single()

    @Test fun multiKeywordInputSurvivesRecreateAndExitsViaBackAndClose() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                host.displayFragmentWithId(R.id.nav_group)
                host.supportFragmentManager.executePendingTransactions()
                val page = page(host)
                assertTrue(page.toolbar.menu.performIdentifierAction(R.id.action_search_groups, 0))
                val root = page.requireView()
                assertEquals(View.GONE, page.toolbar.visibility)
                root.findViewById<SearchView>(R.id.group_search_input).setQuery("alpha|beta", false)
            }
            scenario.recreate()
            scenario.onActivity { host ->
                val root = page(host).requireView()
                assertEquals(View.VISIBLE, root.findViewById<View>(R.id.group_search_row).visibility)
                val search = root.findViewById<SearchView>(R.id.group_search_input)
                assertEquals("alpha|beta", search.query.toString())
                search.setQuery("[.*]", false)
            }
            scenario.recreate()
            scenario.onActivity { host ->
                val root = page(host).requireView()
                assertEquals("[.*]", root.findViewById<SearchView>(R.id.group_search_input).query.toString())
                host.onBackPressedDispatcher.onBackPressed()
            }
            awaitClosed(scenario)
            scenario.onActivity { host ->
                val page = page(host)
                assertTrue(page.toolbar.menu.performIdentifierAction(R.id.action_search_groups, 0))
                val root = page.requireView()
                assertEquals("", root.findViewById<SearchView>(R.id.group_search_input).query.toString())
                assertTrue(root.findViewById<View>(R.id.group_search_close).performClick())
            }
            awaitClosed(scenario)
        }
    }

    private fun awaitClosed(scenario: ActivityScenario<MainActivity>) {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            var closed = false
            scenario.onActivity { host ->
                val page = page(host)
                closed = page.toolbar.visibility == View.VISIBLE &&
                    page.requireView().findViewById<View>(R.id.group_search_row).visibility == View.GONE
            }
            if (closed) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        fail("Group toolbar did not return after closing search")
    }
}
