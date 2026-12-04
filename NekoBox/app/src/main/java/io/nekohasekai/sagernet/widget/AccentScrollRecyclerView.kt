package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.color.MaterialColors
import io.nekohasekai.sagernet.R
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** A right-edge thumb over the list. Only a DOWN on the visible thumb owns a stream. */
open class AccentScrollRecyclerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : RecyclerView(context, attrs, defStyleAttr) {
    private fun dp(value: Int) = value * resources.displayMetrics.density

    private val edgeInset = dp(2)
    private val thumbWidth = dp(8)
    private val edgeHitWidth = dp(20)
    private val verticalHitSlop = dp(12)
    private val minThumb = dp(32)
    private val maxThumb = dp(52)
    private val paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply { color = MaterialColors.getColor(this@AccentScrollRecyclerView, R.attr.colorPrimary) }
    }

    private val bounds = Rect()
    private val measuredRows = HashMap<Int, Int>()
    private var rowPixels: ScrollRowPixels? = null
    private var observedAdapter: Adapter<*>? = null
    private var observedManager: LinearLayoutManager? = null
    private var measuredWidth = 0
    private var measuredSpanCount = 0
    private var rowStarts: IntArray? = null
    private val observer = object : AdapterDataObserver() {
        override fun onChanged() = clearMeasurements()
        override fun onItemRangeChanged(positionStart: Int, itemCount: Int) = onChanged()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = onChanged()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = onChanged()
        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = onChanged()
    }

    private data class Anchor(val row: Int, val hiddenPixels: Int, val atStart: Boolean, val atEnd: Boolean)

    private data class Thumb(val pixels: ScrollRowPixels, val viewport: Int, val trackTop: Int,
        val size: Float, val range: Long, val offset: Long) {
        val travel = viewport - size
        val fraction get() = offset.toDouble() / range
        fun top(fraction: Double) = trackTop + (travel * fraction).toFloat()
    }

    private class Drag(val pointerId: Int, val grabOffset: Float, val thumb: Thumb) {
        var fraction = thumb.fraction
        var offset = thumb.offset
        var pendingTarget: Long? = null
    }

    private var ownsStream = false
    private var drag: Drag? = null
    private var finishBottomSeek = false
    private var hasThumb = false
    private val thumbFade = ScrollThumbFade(this)
    private val viewport get() = height - paddingTop - paddingBottom

    private fun showThumb() {
        if (!isAttachedToWindow) return
        thumbFade.show(drag != null || scrollState != SCROLL_STATE_IDLE)
    }

    private fun clearMeasurements() {
        finishBottomSeek = false
        measuredRows.clear()
        rowPixels = null
        rowStarts = null
        releasePointer()
        invalidate()
    }

    private fun sampleRows(): Anchor? {
        val manager = layoutManager as? LinearLayoutManager ?: return null
        if (manager.orientation != VERTICAL || manager.reverseLayout || manager.stackFromEnd) return null
        val adapter = adapter
        if (adapter !== observedAdapter) {
            observedAdapter?.unregisterAdapterDataObserver(observer)
            observedAdapter = adapter
            adapter?.registerAdapterDataObserver(observer)
            clearMeasurements()
        }
        if (adapter == null) return null
        val grid = manager as? GridLayoutManager
        val spans = grid?.spanCount ?: 1
        val contentWidth = width - paddingLeft - paddingRight
        if (manager !== observedManager || contentWidth != measuredWidth || spans != measuredSpanCount) {
            observedManager = manager
            measuredWidth = contentWidth
            measuredSpanCount = spans
            clearMeasurements()
        }
        val count = adapter.itemCount
        if (count == 0 || hasPendingAdapterUpdates()) return null
        val lookup = grid?.spanSizeLookup
        if (lookup != null && lookup !is GridLayoutManager.DefaultSpanSizeLookup && rowStarts == null) {
            // Custom spans can include full-width rows, such as a ConcatAdapter header.
            // Use global RecyclerView positions and pack each span group only once.
            val starts = ArrayList<Int>()
            var usedSpans = 0
            for (position in 0 until count) {
                val size = lookup.getSpanSize(position)
                if (usedSpans + size > spans) usedSpans = 0
                if (usedSpans == 0) starts.add(position)
                usedSpans = (usedSpans + size) % spans
            }
            rowStarts = starts.toIntArray()
        }
        val starts = rowStarts
        val rows = starts?.size ?: ((count - 1) / spans + 1)
        var anchorRow = NO_POSITION
        var anchorTop = Int.MAX_VALUE
        var atStart = false
        var atEnd = false
        for (index in 0 until manager.childCount) {
            val child = manager.getChildAt(index) ?: continue
            val position = getChildAdapterPosition(child)
            if (position !in 0 until count) continue
            manager.getDecoratedBoundsWithMargins(child, bounds)
            val height = bounds.height()
            if (height <= 0) continue
            val row = starts?.binarySearch(position)?.let { if (it >= 0) it else -it - 2 } ?: position / spans
            if (measuredRows.put(row, height) != height) rowPixels = null
            if (row == 0 && bounds.top >= paddingTop) atStart = true
            if (row == rows - 1 && bounds.bottom <= this.height - paddingBottom) atEnd = true
            if (bounds.bottom > paddingTop && bounds.top < anchorTop) {
                anchorTop = bounds.top
                anchorRow = row
            }
        }
        if (anchorRow == NO_POSITION) return null
        if (rowPixels == null) rowPixels = ScrollRowPixels(rows, measuredRows)
        return Anchor(anchorRow, paddingTop - anchorTop, atStart, atEnd)
    }

    private fun currentThumb(): Thumb? {
        if (viewport <= 1 || width <= edgeInset + thumbWidth) return null
        val anchor = sampleRows() ?: return null
        val pixels = rowPixels ?: return null
        if (anchor.atStart && anchor.atEnd) return null
        val range = (pixels.total - viewport).coerceAtLeast(1L)
        val offset = when {
            anchor.atStart -> 0L
            anchor.atEnd -> range
            else -> (pixels.top(anchor.row) + anchor.hiddenPixels).coerceIn(0L, range)
        }
        val size = (viewport * (viewport.toDouble() / (viewport + range.toDouble()))).toFloat()
            .coerceIn(minThumb, maxThumb).coerceAtMost(viewport - 1f)
        return Thumb(pixels, viewport, paddingTop, size, range, offset)
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        if (thumbFade.alpha == 0) return
        val active = drag
        val thumb = active?.thumb ?: currentThumb() ?: return
        val top = thumb.top(active?.fraction ?: thumb.fraction)
        val right = width - edgeInset
        val radius = thumbWidth / 2f
        paint.alpha = thumbFade.alpha
        canvas.drawRoundRect(right - thumbWidth, top, right, top + thumb.size, radius, radius, paint)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            endStream()
            // Use the real gutter when one is reserved, without shrinking below the
            // painted thumb itself. Don't steal taps intended for edge card actions.
            val gutter = if (paddingRight > 0) minOf(edgeHitWidth, maxOf(paddingRight.toFloat(), edgeInset + thumbWidth))
                else edgeHitWidth
            if (thumbFade.alpha > 0 && isEnabled && !isLayoutSuppressed && event.x in (width - gutter)..width.toFloat()) {
                val thumb = currentThumb()
                if (thumb != null) {
                    val top = thumb.top(thumb.fraction)
                    if (event.y in (top - verticalHitSlop)..(top + thumb.size + verticalHitSlop)) {
                        ownsStream = true
                        drag = Drag(event.getPointerId(0), event.y - top, thumb)
                        stopScroll()
                        parent?.requestDisallowInterceptTouchEvent(true)
                        showThumb()
                        return true
                    }
                }
            }
        }
        if (!ownsStream) return super.dispatchTouchEvent(event)
        val active = drag
        val pointerIndex = active?.let { event.findPointerIndex(it.pointerId) } ?: -1
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (active != null && pointerIndex >= 0 && isEnabled && !isLayoutSuppressed) {
                    moveThumb(active, event.getY(pointerIndex))
                }
                if (event.actionMasked == MotionEvent.ACTION_UP) endStream()
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.actionIndex == pointerIndex) releasePointer()
            MotionEvent.ACTION_CANCEL -> endStream()
        }
        return true
    }

    private fun moveThumb(active: Drag, y: Float) {
        val manager = observedManager ?: return
        val thumb = active.thumb
        if (viewport != thumb.viewport || paddingTop != thumb.trackTop || adapter !== observedAdapter ||
            layoutManager !== manager || hasPendingAdapterUpdates()) {
            releasePointer()
            return
        }
        val fraction = ((y - active.grabOffset - thumb.trackTop).toDouble() / thumb.travel).coerceIn(0.0, 1.0)
        if (fraction == active.fraction) return
        active.fraction = fraction
        val target = (fraction * thumb.range).roundToLong()
        val delta = target - active.offset
        when {
            active.pendingTarget == null && fraction in 0.0000001..0.9999999 && abs(delta) <= viewport -> {
                // Local movement uses real pixels, even across a boundary between uneven rows.
                scrollBy(0, delta.toInt())
            }
            else -> {
                // Long seeks do not bind and measure every skipped card on the UI thread.
                val row = if (fraction == 1.0) thumb.pixels.count - 1 else thumb.pixels.rowAt(target)
                val spans = (manager as? GridLayoutManager)?.spanCount ?: 1
                val position = rowStarts?.get(row) ?: row * spans
                val offset = if (fraction == 1.0) 0 else (thumb.pixels.top(row) - target).toInt()
                active.pendingTarget = target
                finishBottomSeek = fraction == 1.0
                manager.scrollToPositionWithOffset(position, offset)
            }
        }
        invalidate()
    }

    override fun onScrolled(dx: Int, dy: Int) {
        super.onScrolled(dx, dy)
        drag?.let { if (it.pendingTarget == null) it.offset = (it.offset + dy).coerceIn(0L, it.thumb.range) }
        if (dy != 0) showThumb()
        invalidate()
    }

    override fun onScrollStateChanged(state: Int) {
        super.onScrollStateChanged(state)
        if (hasThumb) showThumb()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // Use the same frozen geometry as draw() during a drag; a transient layout
        // with no sampled rows shouldn't hide the thumb under the pointer.
        val hasNewThumb = currentThumb() != null || drag != null
        if (hasNewThumb && !hasThumb) showThumb()
        if (!hasNewThumb && hasThumb) thumbFade.hide()
        hasThumb = hasNewThumb
        // The finger can lift before RecyclerView lays out the requested final row.
        if (finishBottomSeek) scrollToLastRowEnd()
        val active = drag ?: return
        val target = active.pendingTarget ?: return
        active.offset = target
        active.pendingTarget = null
    }

    private fun scrollToLastRowEnd() {
        finishBottomSeek = false
        val last = layoutManager?.findViewByPosition((adapter?.itemCount ?: 0) - 1) ?: return
        getDecoratedBoundsWithMargins(last, bounds)
        val remaining = bounds.bottom - (height - paddingBottom)
        if (remaining > 0) scrollBy(0, remaining)
    }

    private fun releasePointer() {
        if (drag == null) return
        drag = null
        showThumb()
    }

    private fun endStream() {
        if (!ownsStream) return
        ownsStream = false
        releasePointer()
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    override fun onDetachedFromWindow() {
        endStream()
        thumbFade.hide()
        hasThumb = false
        observedAdapter?.unregisterAdapterDataObserver(observer)
        observedAdapter = null
        clearMeasurements()
        super.onDetachedFromWindow()
    }
}

/** Pixel prefix of measured rows, estimating unseen rows from the running measured mean. */
internal class ScrollRowPixels(val count: Int, heights: Map<Int, Int>) {
    private val rows = heights.keys.toIntArray().apply { sort() }
    private val average = (heights.values.average().takeIf { it.isFinite() } ?: 1.0).roundToInt()
    private val corrections = LongArray(rows.size + 1).apply {
        rows.forEachIndexed { index, row ->
            this[index + 1] = this[index] + heights.getValue(row) - average
        }
    }
    val total = top(count)

    fun top(row: Int): Long {
        val index = rows.binarySearch(row).let { if (it >= 0) it else -it - 1 }
        return row.toLong() * average + corrections[index]
    }

    fun rowAt(offset: Long): Int {
        var low = 0
        var high = count - 1
        while (low < high) {
            val mid = low + (high - low + 1) / 2
            if (top(mid) <= offset) low = mid else high = mid - 1
        }
        return low
    }
}
