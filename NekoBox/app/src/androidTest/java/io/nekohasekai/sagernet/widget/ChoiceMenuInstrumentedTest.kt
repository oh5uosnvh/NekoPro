package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
class ChoiceMenuInstrumentedTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun popupListLaysOutItsPreferenceOptions() = onMain { context ->
        val adapter = ThemedChoiceAdapter(context) { 0 }.apply {
            addAll("Basic", "Subscription")
        }
        val popup = ChoiceMenuPopup(View(context), null, adapter, 0, null)
        try {
            val list = popup.listView
            assertSame(adapter, list.adapter)
            assertEquals(2, list.count)
            val size = View.MeasureSpec.makeMeasureSpec(ThemedChoiceStyle.dp(context, 280), View.MeasureSpec.EXACTLY)
            list.measure(size, size)
            list.layout(0, 0, list.measuredWidth, list.measuredHeight)

            val labels = (0 until list.childCount).map { index ->
                list.getChildAt(index).findViewById<TextView>(R.id.choice_menu_label)
            }
            assertEquals(listOf("Basic", "Subscription"), labels.map { it.text.toString() })
            assertTrue(labels.all { it.visibility == View.VISIBLE && it.width > 0 && it.height > 0 })
            assertEquals(labels[1].typeface.style, labels[0].typeface.style)
            assertEquals(labels[1].currentTextColor, labels[0].currentTextColor)
        } finally {
            popup.cancelImmediately()
        }
    }

    @Test fun selectedOptionAddsOnlyTheThemeStrokeToTheNormalRow() = onMain { context ->
        val adapter = ThemedChoiceAdapter(context) { 0 }.apply { addAll("Selected", "Idle") }
        val parent = FrameLayout(context)
        val selected = adapter.getView(0, null, parent).findViewById<TextView>(R.id.choice_menu_label)
        val idle = adapter.getView(1, null, parent).findViewById<TextView>(R.id.choice_menu_label)
        val stroke = context.resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected)
        val attrs = context.obtainStyledAttributes(intArrayOf(R.attr.colorPrimary))
        val primary = try { attrs.getColor(0, Color.TRANSPARENT) } finally { attrs.recycle() }
        val size = ThemedChoiceStyle.dp(context, 128)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            idle.background.setBounds(0, 0, size, size)
            idle.background.draw(Canvas(bitmap))
            val fill = bitmap.getPixel(size / 2, size / 2)
            assertTrue(Color.alpha(fill) > 0)
            bitmap.eraseColor(Color.TRANSPARENT)
            selected.background.setBounds(0, 0, size, size)
            selected.background.draw(Canvas(bitmap))
            assertEquals(fill, bitmap.getPixel(size / 2, size / 2))
            assertTrue(Color.alpha(primary) > 0)
            assertEquals(primary, bitmap.getPixel(size / 2, stroke / 2))
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun formChoiceAddsBackdropWhileOrdinaryAnchoredPopupLeavesHostClear() {
        ActivityScenario.launch(StunActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            scenario.onActivity { host ->
                val root = host.window.decorView
                val anchor = host.findViewById<View>(R.id.toolbar)
                val ordinary = AnimatedPopupWindow(View(host), 100, 100, true, anchor)
                try {
                    ordinary.showAsDropDown(anchor)
                    assertTrue(ordinary.isShowing)
                    assertNull(root.getTag(R.id.dialog_backdrop))
                } finally {
                    ordinary.cancelImmediately()
                }
                val adapter = ThemedChoiceAdapter(host) { 0 }.apply { add("Preference option") }
                val formAnchor = host.findViewById<View>(R.id.nat_stun_server)
                val choice = ChoiceMenuPopup(formAnchor, null, adapter, 0, null)
                try {
                    choice.show()
                    assertTrue(choice.isShowing)
                    assertNotNull(root.getTag(R.id.dialog_backdrop))
                } finally {
                    choice.cancelImmediately()
                }
            }
        }
    }

    private fun onMain(block: (Context) -> Unit) {
        // Propagate assertion failures to JUnit instead of throwing on the UI thread.
        var result: Result<Unit>? = null
        instrumentation.runOnMainSync {
            result = runCatching {
                block(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet))
            }
        }
        checkNotNull(result).getOrThrow()
    }
}
