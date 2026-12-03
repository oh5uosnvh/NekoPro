package io.nekohasekai.sagernet.widget

import android.os.SystemClock
import android.view.WindowManager
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ui.StunActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DialogBackdropInstrumentedTest {
    @Test fun nestedDialogsShareBackdropAndPreserveDismissListeners() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var parent: AlertDialog
            lateinit var child: AlertDialog
            var dismissals = 0
            fun showDialog(host: StunActivity) = AlertDialog.Builder(host).setTitle("Choice")
                .setSingleChoiceItems(arrayOf("Option"), 0) { _, _ -> }
                .setNegativeButton(android.R.string.cancel, null)
                .showWithDialogBackdrop().apply { setOnDismissListener { dismissals++ } }
            scenario.onActivity { parent = showDialog(it) }
            await(scenario) { parent.window!!.decorView.isAttachedToWindow }
            var shared: Any? = null
            scenario.onActivity { host ->
                assertEquals(0, parent.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                shared = host.window.decorView.getTag(R.id.dialog_backdrop)
                assertNotNull(shared)
                child = showDialog(host)
            }
            await(scenario) { child.window!!.decorView.isAttachedToWindow }
            scenario.onActivity { host ->
                assertSame(shared, host.window.decorView.getTag(R.id.dialog_backdrop))
                child.cancel()
            }
            await(scenario) { dismissals == 1 }
            scenario.onActivity { host ->
                assertSame(shared, host.window.decorView.getTag(R.id.dialog_backdrop))
                assertTrue(parent.isShowing)
                parent.dismiss()
            }
            await(scenario) { dismissals == 2 && it.window.decorView.getTag(R.id.dialog_backdrop) == null }
            scenario.onActivity { assertNull(it.window.decorView.getTag(R.id.dialog_backdrop)) }
        }
    }

    @Test fun standaloneWindowDetachmentClearsTheBackdrop() {
        lateinit var root: android.view.View
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            lateinit var dialog: AlertDialog
            scenario.onActivity { host ->
                root = host.window.decorView
                dialog = AlertDialog.Builder(host).setTitle("Input")
                    .setView(android.widget.EditText(host)).showWithDialogBackdrop()
            }
            await(scenario) { root.getTag(R.id.dialog_backdrop) != null }
            scenario.onActivity { dialog.dismiss() }
            await(scenario) { root.getTag(R.id.dialog_backdrop) == null }
        }
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertNull(root.getTag(R.id.dialog_backdrop))
        }
    }

    private fun await(scenario: ActivityScenario<StunActivity>, condition: (StunActivity) -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        var ready = false
        while (!ready && SystemClock.uptimeMillis() < deadline) {
            scenario.onActivity { ready = condition(it) }
            if (!ready) SystemClock.sleep(30)
        }
        assertTrue("Timed out waiting for dialog/window state", ready)
    }
}
