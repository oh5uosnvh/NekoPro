package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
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
            assertTrue(labels.first().typeface.isBold)
        } finally {
            popup.cancelImmediately()
        }
    }

    @Test fun selectedOptionDrawsOnlyTheThemeStroke() = onMain { context ->
        val adapter = ThemedChoiceAdapter(context) { 0 }.apply { add("Selected") }
        val label = adapter.getView(0, null, FrameLayout(context))
            .findViewById<TextView>(R.id.choice_menu_label)
        val stroke = context.resources.getDimensionPixelSize(R.dimen.card_stroke_width_selected)
        val attrs = context.obtainStyledAttributes(intArrayOf(R.attr.colorPrimary))
        val primary = try { attrs.getColor(0, Color.TRANSPARENT) } finally { attrs.recycle() }
        val size = ThemedChoiceStyle.dp(context, 128)
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            label.background.setBounds(0, 0, size, size)
            label.background.draw(Canvas(bitmap))
            assertEquals(Color.TRANSPARENT, bitmap.getPixel(size / 2, size / 2))
            assertTrue(Color.alpha(primary) > 0)
            assertEquals(primary, bitmap.getPixel(size / 2, stroke / 2))
        } finally {
            bitmap.recycle()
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
