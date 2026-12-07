package io.nekohasekai.sagernet.ui

import android.view.View
import androidx.appcompat.widget.SwitchCompat
import androidx.core.view.descendants
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GroupCredentialSheetInstrumentedTest {
    @Test fun switchRevalidatesImmediatelyAndCloseDiscardsDraft() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            scenario.onActivity { host ->
                fun open() = showGroupCredentialSheet(host, host, -1) { true }
                val sheet = open()
                val cycle = (sheet.input.parent as android.view.ViewGroup).descendants.filterIsInstance<SwitchCompat>().single()
                assertEquals(View.GONE, sheet.trash.visibility)
                assertFalse(cycle.isChecked)
                assertFalse(sheet.save.isEnabled)
                sheet.input.setText("first")
                assertTrue(sheet.save.isEnabled)
                sheet.input.setText("first\nsecond")
                assertFalse(sheet.save.isEnabled)
                assertNull(sheet.input.error)
                cycle.isChecked = true
                assertTrue(sheet.save.isEnabled)
                cycle.isChecked = false
                assertFalse(sheet.save.isEnabled)
                sheet.close.performClick()
                assertFalse(sheet.isShowing)
                val fresh = open()
                assertTrue(fresh.input.text.isNullOrEmpty())
                assertFalse(fresh.save.isEnabled)
                fresh.dismiss()
            }
        }
    }
}
