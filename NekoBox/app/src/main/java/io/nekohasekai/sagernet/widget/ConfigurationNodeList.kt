package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import com.simplecityapps.recyclerview_fastscroll.views.FastScrollRecyclerView

/** The top inset still lays out the cards. This only clips their drawing. */
class ConfigurationNodeList @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : FastScrollRecyclerView(context, attrs, defStyleAttr) {
    private val decoratedBounds = Rect()
    private var groupCapsuleBottom = 0
    private var firstRowInset: Int? = null
    private var clipTop = 0f

    internal fun setGroupCapsuleBottom(bottom: Int) {
        groupCapsuleBottom = bottom
        updateClipTop()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        updateClipTop()
    }

    private fun updateClipTop() {
        val first = findViewHolderForAdapterPosition(0)?.itemView
        // The spacing policy is uniform within each layout mode. If the first row
        // is offscreen, read another attached card so mode changes still update the inset.
        val card = first ?: getChildAt(0)
        if (card != null) {
            getDecoratedBoundsWithMargins(card, decoratedBounds)
            firstRowInset = card.top - decoratedBounds.top
        }
        val initialCardTop = paddingTop + (firstRowInset ?: 0)
        val next = if (groupCapsuleBottom > 0) (groupCapsuleBottom + initialCardTop) / 2f else 0f
        if (next != clipTop) {
            clipTop = next
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (clipTop == 0f) {
            super.dispatchDraw(canvas)
            return
        }
        val save = canvas.save()
        // Clip the whole child pass, including both columns and card actions.
        canvas.clipRect(0f, clipTop, width.toFloat(), height.toFloat())
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}
