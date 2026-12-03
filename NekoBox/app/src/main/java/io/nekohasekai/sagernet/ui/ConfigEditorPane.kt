package io.nekohasekai.sagernet.ui

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.LinearLayout
import io.github.rosemoe.sora.widget.CodeEditor

/** A dedicated gutter keeps the thumb outside Sora's cursor and selection hit areas. */
internal class ConfigEditorPane(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    override fun onFinishInflate() {
        super.onFinishInflate()
        val editor = getChildAt(0) as CodeEditor
        layoutDirection = LAYOUT_DIRECTION_LTR // Keep the gutter on the physical right.
        editor.layoutDirection = LAYOUT_DIRECTION_LOCALE
        editor.isVerticalScrollBarEnabled = false
        val rail = Rail(editor)
        addView(rail, LayoutParams(rail.thumb.gutter, LayoutParams.MATCH_PARENT))
    }

    private inner class Rail(private val editor: CodeEditor) : View(context) {
        private var lastOffset = -1
        private var lastRange = -1
        // Sora can finish rewrapping asynchronously and advance a fling without another
        // ScrollEvent. Observe the actual geometry when the window is already drawing.
        private val refresh = ViewTreeObserver.OnPreDrawListener {
            val offset = editor.offsetY
            val range = scrollRange()
            if (offset != lastOffset || range != lastRange) {
                lastOffset = offset
                lastRange = range
                invalidate()
            }
            true
        }
        val thumb = EditorScrollThumb(
            host = this,
            trackTop = { 0 },
            viewport = { height },
            maxScroll = ::scrollRange,
            scrollOffset = { editor.offsetY },
            scrollTo = { offset ->
                editor.scroller.forceFinished(true)
                editor.eventHandler.scrollBy(0f, (offset - editor.offsetY).toFloat())
            },
            lineLabel = ::lineLabel,
        )

        private fun scrollRange() = if (editor.layout == null) 0 else editor.scrollMaxY

        private fun lineLabel(fraction: Float): String {
            val layout = editor.layout ?: return ""
            val rowCount = layout.rowCount
            if (rowCount == 0) return ""
            val row = (fraction * rowCount).toInt().coerceIn(0, rowCount - 1)
            return "${layout.getLineNumberForRow(row) + 1}/${editor.lineCount}"
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            thumb.draw(canvas)
        }

        override fun onTouchEvent(event: MotionEvent): Boolean = thumb.onTouchEvent(event)

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            viewTreeObserver.addOnPreDrawListener(refresh)
        }

        override fun onDetachedFromWindow() {
            viewTreeObserver.removeOnPreDrawListener(refresh)
            thumb.reset()
            super.onDetachedFromWindow()
        }
    }
}
