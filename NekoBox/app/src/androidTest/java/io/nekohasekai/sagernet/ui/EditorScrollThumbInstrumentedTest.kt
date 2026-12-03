package io.nekohasekai.sagernet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.View
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.nekohasekai.sagernet.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class EditorScrollThumbInstrumentedTest {
    @Test fun thumbOwnsOnlyItsDragAndReportsLogicalLinesWhileHeld() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, R.style.Theme_SagerNet)
            val host = View(context).apply { layout(0, 0, context.editorDp(300), context.editorDp(400)) }
            var scrollY = 0
            val labels = mutableListOf<String>()
            // Simulate five visual rows over three logical lines, with lines 1 and 2 wrapped.
            val lines = EditorLogicalLines("wrapped one\nwrapped two\nthree")
            val rowStarts = intArrayOf(0, 8, 12, 20, 24)
            val thumb = EditorScrollThumb(host, { 0 }, { host.height }, { 6000 }, { scrollY }, { scrollY = it }) {
                val row = (it * rowStarts.size).toInt().coerceAtMost(rowStarts.lastIndex)
                "${lines.lineAt(rowStarts[row])}/${lines.count}".also(labels::add)
            }
            val bitmap = Bitmap.createBitmap(host.width, host.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                val down = SystemClock.uptimeMillis()
                val x = (host.width - thumb.gutter + context.editorDp(8)).toFloat()
                fun touch(action: Int, touchX: Float, y: Float): Boolean {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, touchX, y, 0)
                    return try { thumb.onTouchEvent(event) } finally { event.recycle() }
                }

                thumb.draw(canvas)
                assertTrue(labels.isEmpty())
                assertFalse(touch(MotionEvent.ACTION_DOWN, x - context.editorDp(20), 8f))
                assertFalse(touch(MotionEvent.ACTION_MOVE, x, 20f))
                assertFalse(touch(MotionEvent.ACTION_DOWN, x, host.height / 2f))
                assertTrue(touch(MotionEvent.ACTION_DOWN, x, 8f))
                thumb.draw(canvas)
                assertTrue(touch(MotionEvent.ACTION_MOVE, x, 8f + host.height / 4f))
                thumb.draw(canvas)
                assertTrue(touch(MotionEvent.ACTION_MOVE, x, 8f + host.height / 2f))
                thumb.draw(canvas)
                assertTrue(touch(MotionEvent.ACTION_MOVE, x, 8f + host.height))
                thumb.draw(canvas)
                assertEquals(6000, scrollY)
                assertTrue(touch(MotionEvent.ACTION_UP, x, 8f + host.height))
                thumb.draw(canvas)
                assertEquals(listOf("1/3", "1/3", "2/3", "3/3"), labels)
            } finally {
                bitmap.recycle()
            }
        }
    }
}
