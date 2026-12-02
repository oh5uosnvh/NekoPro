package io.nekohasekai.sagernet.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.SearchView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.tabs.TabLayout
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ConfigurationNodeList
import io.nekohasekai.sagernet.widget.GroupPillTabLayout
import io.nekohasekai.sagernet.widget.GroupTabPill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigurationChromeInstrumentedTest {
    @Test fun bothColumnsClipAtTheSameFixedMidpointAndRecoverOnScrollBack() = onMain { context ->
        val list = ConfigurationNodeList(context).apply {
            setBackgroundColor(Color.WHITE)
            clipToPadding = false
            setPadding(0, 64, 0, 0)
            setGroupCapsuleBottom(40)
            layoutManager = GridLayoutManager(context, 2)
            adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 20
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val card = View(parent.context).apply {
                        setBackgroundColor(Color.BLUE)
                        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 50).apply {
                            setMargins(2, 8, 2, 2)
                        }
                    }
                    return object : RecyclerView.ViewHolder(card) {}
                }
                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            }
        }
        layout(list, 240, 240)
        assertEquals(72, list.findViewHolderForAdapterPosition(0)?.itemView?.top)
        fun assertRowPixels(y: Int, color: Int) {
            val frame = draw(list)
            for (x in listOf(30, 150)) assertEquals(color, frame.getPixel(x, y))
            frame.recycle()
        }
        assertRowPixels(71, Color.WHITE)
        assertRowPixels(73, Color.BLUE)
        list.scrollBy(0, 24)
        assertRowPixels(55, Color.WHITE)
        assertRowPixels(57, Color.BLUE)
        list.scrollBy(0, -24)
        assertRowPixels(71, Color.WHITE)
        assertRowPixels(73, Color.BLUE)
    }

    @Test fun sharedTrackAndSingleIndicatorInterpolateBetweenDifferentLabelWidths() = onMain { context ->
        val strip = GroupPillTabLayout(context).apply {
            tabMode = TabLayout.MODE_SCROLLABLE
            setBackgroundColor(Color.TRANSPARENT)
        }
        val short = strip.newTab().apply { GroupTabPill.bindTab(this, "A") }
        val long = strip.newTab().apply { GroupTabPill.bindTab(this, "Dedicated configuration 223") }
        strip.addTab(short)
        strip.addTab(long)
        strip.settleSelection(0)
        layout(strip, 960, 160)
        val shortLabel = short.customView as GroupTabPill
        val longLabel = long.customView as GroupTabPill
        assertTrue(shortLabel.typeface.isBold)
        assertFalse(longLabel.typeface.isBold)
        val attr = context.obtainStyledAttributes(intArrayOf(R.attr.colorMaterial300))
        val accent = try { attr.getColor(0, Color.TRANSPARENT) } finally { attr.recycle() }
        fun accentWidth(): Int {
            val frame = draw(strip)
            val y = strip.getChildAt(0).top + short.view.top + shortLabel.top + shortLabel.height / 2 - 5
            val width = (0 until frame.width).count { frame.getPixel(it, y) == accent }
            frame.recycle()
            return width
        }
        val start = accentWidth()
        strip.followSwipe(0, .5f)
        val middle = accentWidth()
        strip.settleSelection(1)
        layout(strip, 960, 160)
        val end = accentWidth()
        assertTrue(start > 0 && start < middle && middle < end)
        assertFalse(shortLabel.typeface.isBold)
        assertTrue(longLabel.typeface.isBold)
        val frame = draw(strip)
        val row = strip.getChildAt(0)
        assertEquals(ContextCompat.getColor(context, R.color.pre26_card_surface),
            frame.getPixel(row.right - row.height, row.top + row.height / 2))
        frame.recycle()
    }

    @Test fun overflowingTabsKeepBothRoundedEndsInTheViewport() = onMain { context ->
        val strip = GroupPillTabLayout(context).apply {
            tabMode = TabLayout.MODE_SCROLLABLE
            setBackgroundColor(Color.TRANSPARENT)
        }
        repeat(20) { index ->
            strip.addTab(strip.newTab().apply { GroupTabPill.bindTab(this, "Group $index") }, false)
        }
        layout(strip, 240, 160)
        val row = strip.getChildAt(0)
        assertTrue(row.width > strip.width)
        val color = ContextCompat.getColor(context, R.color.pre26_card_surface)
        for (offset in listOf(0, (row.width - strip.width) / 2, row.width - strip.width)) {
            strip.scrollTo(offset, 0)
            val frame = Bitmap.createBitmap(strip.width, strip.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(frame)
            canvas.translate(-strip.scrollX.toFloat(), 0f)
            strip.draw(canvas)
            assertEquals(Color.TRANSPARENT, frame.getPixel(0, row.top))
            assertEquals(Color.TRANSPARENT, frame.getPixel(frame.width - 1, row.top))
            assertEquals(color, frame.getPixel(frame.width / 2, row.top + 3))
            frame.recycle()
        }
    }

    @Test fun emptySearchShowsThemeSpecificStroke() = onMain { context ->
        for ((mode, stroke) in listOf(Configuration.UI_MODE_NIGHT_NO to Color.BLACK,
            Configuration.UI_MODE_NIGHT_YES to Color.WHITE)) {
            val config = Configuration(context.resources.configuration).apply {
                uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or mode
            }
            val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.Theme_SagerNet)
            val search = SearchView(themed)
            val scope = SearchScopeController()
            scope.attach(search, {}, {})
            assertTrue(search.query.isEmpty())
            val plate = search.findViewById<LinearLayout>(androidx.appcompat.R.id.search_plate)
            val button = (plate.getChildAt(plate.indexOfChild(
                search.findViewById<View>(androidx.appcompat.R.id.search_close_btn)) - 1) as LinearLayout).getChildAt(1)
            button.background.setBounds(0, 0, 100, 36)
            val bitmap = Bitmap.createBitmap(100, 36, Bitmap.Config.ARGB_8888)
            button.background.draw(Canvas(bitmap))
            assertEquals(stroke, bitmap.getPixel(50, 0))
            assertEquals(stroke, bitmap.getPixel(50, 35))
            bitmap.recycle()
            scope.detach()
        }
    }

    private fun onMain(test: (Context) -> Unit) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            test(ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet))
        }
    }

    private fun layout(view: View, width: Int, height: Int) {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
        view.layout(0, 0, view.measuredWidth, view.measuredHeight)
    }

    private fun draw(view: View): Bitmap = Bitmap.createBitmap(
        view.width, view.height, Bitmap.Config.ARGB_8888,
    ).also { view.draw(Canvas(it)) }
}
