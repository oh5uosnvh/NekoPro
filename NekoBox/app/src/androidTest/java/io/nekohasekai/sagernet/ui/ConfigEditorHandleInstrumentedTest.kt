package io.nekohasekai.sagernet.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.rosemoe.sora.widget.style.SelectionHandleStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConfigEditorHandleInstrumentedTest {
    @Test fun adjacentEndpointsOnTheSameAxisOpenOutwardWithoutOpaquePixels() {
        val bitmap = Bitmap.createBitmap(80, 100, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val style = ConfigEditorHandleStyle(1f)
            val start = SelectionHandleStyle.HandleDescriptor()
            val end = SelectionHandleStyle.HandleDescriptor()
            val anchor = 40f
            style.draw(canvas, SelectionHandleStyle.HANDLE_TYPE_LEFT, anchor, 30f, 16, Color.BLUE, start)
            style.draw(canvas, SelectionHandleStyle.HANDLE_TYPE_RIGHT, anchor, 46f, 16, Color.BLUE, end)
            assertEquals(anchor, start.position.right, 0f)
            assertEquals(anchor, end.position.left, 0f)
            assertTrue(start.position.bottom <= end.position.top)
            assertTrue(Color.alpha(bitmap.getPixel(34, 36)) in 1..160)
            assertEquals(0, Color.alpha(bitmap.getPixel(46, 36)))
            assertEquals(0, Color.alpha(bitmap.getPixel(34, 52)))
            assertTrue(Color.alpha(bitmap.getPixel(46, 52)) in 1..160)

            val insert = SelectionHandleStyle.HandleDescriptor()
            style.draw(canvas, SelectionHandleStyle.HANDLE_TYPE_INSERT, anchor, 70f, 16, Color.BLUE, insert)
            assertFalse(insert.position.isEmpty)
            assertEquals(anchor, insert.position.centerX(), 0f)
            assertTrue(Color.alpha(bitmap.getPixel(40, 80)) > 160)
        } finally {
            bitmap.recycle()
        }
    }
}
