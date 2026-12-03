package io.nekohasekai.sagernet.ui

import android.content.res.Configuration
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class CardLayoutInstrumentedTest {
    @Test fun resetStatusFitsInDualColumnAndEllipsizesOnlyOnOverflow() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_profile, null)
                    .findViewById<View>(R.id.status_row)
                val status = row.findViewById<TextView>(R.id.profile_status)
                val protocol = row.findViewById<TextView>(R.id.profile_type)
                val locale = Configuration(activity.resources.configuration).apply { setLocale(Locale.SIMPLIFIED_CHINESE) }
                val reset = activity.createConfigurationContext(locale).getString(R.string.connection_test_reset)
                for (fontScale in listOf(1f, 1.3f)) {
                    status.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, 14 * fontScale * row.resources.displayMetrics.density)
                    protocol.text = "XHTTP"
                    status.text = reset
                    row.layoutAtWidth(160)
                    assertEquals(0, status.layout.getEllipsisCount(0))
                    assertTrue(status.width >= status.paint.measureText(reset))
                    assertTrue(protocol.width > 0)

                    status.text = reset.repeat(12)
                    row.layoutAtWidth(160)
                    assertTrue(status.layout.getEllipsisCount(0) > 0)
                    assertTrue(protocol.width > 0)
                }
            }
        }
    }

    @Test fun groupCardRowsStayAlignedWithMissingDetailsAndDuringUpdate() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val row = activity.layoutInflater.inflate(R.layout.layout_group_item, null)
                val name = row.findViewById<TextView>(R.id.group_name)
                val traffic = row.findViewById<TextView>(R.id.group_traffic)
                val status = row.findViewById<TextView>(R.id.group_status)
                val update = row.findViewById<View>(R.id.group_update)
                val progress = row.findViewById<View>(R.id.subscription_update_progress)
                name.text = "Local"
                status.text = "30 profiles"
                row.findViewById<View>(R.id.edit).visibility = View.GONE
                update.visibility = View.INVISIBLE
                row.layoutAtWidth(320)
                val localHeight = row.height
                val localFooterTop = (status.parent as View).top

                name.text = "Subscription"
                status.text = "30 profiles | Updated 12-03"
                row.findViewById<View>(R.id.edit).visibility = View.VISIBLE
                traffic.text = "12.33 GB / 300 GB \u00b7 2026-12-31"
                traffic.visibility = View.VISIBLE
                update.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(1, traffic.lineCount)
                assertEquals(localFooterTop, (status.parent as View).top)
                assertEquals(traffic.bottom, localFooterTop)

                traffic.text = ""
                traffic.visibility = View.INVISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                update.visibility = View.INVISIBLE
                progress.visibility = View.VISIBLE
                row.layoutAtWidth(320)
                assertEquals(localHeight, row.height)
                assertEquals(localFooterTop, (status.parent as View).top)
            }
        }
    }

    private fun View.layoutAtWidth(dp: Int) {
        val px = (dp * resources.displayMetrics.density).roundToInt()
        measure(MeasureSpec.makeMeasureSpec(px, MeasureSpec.EXACTLY), MeasureSpec.UNSPECIFIED)
        layout(0, 0, measuredWidth, measuredHeight)
    }
}
