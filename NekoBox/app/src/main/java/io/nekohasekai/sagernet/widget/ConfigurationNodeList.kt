package io.nekohasekai.sagernet.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Rect
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.view.OneShotPreDrawListener
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/** The top inset still lays out the cards. This only clips their drawing. */
class ConfigurationNodeList @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0,
) : AccentScrollRecyclerView(context, attrs, defStyleAttr) {
    private val decoratedBounds = Rect()
    private var modePreDraw: OneShotPreDrawListener? = null

    internal fun revealLayoutChange() {
        finishLayoutChange()
        if (!canAnimateContent() || childCount == 0) return
        // The layout manager and mode-dependent bindings change in the same traversal.
        // Set the starting alpha before that traversal draws the new cards.
        modePreDraw = OneShotPreDrawListener.add(this) {
            modePreDraw = null
            if (canAnimateContent() && childCount > 0) {
                alpha = .6f
                animate().alpha(1f).setDuration(180L).setInterpolator(ContentMotion.easing).start()
            }
        }
    }

    private fun finishLayoutChange() {
        modePreDraw?.removeListener()
        modePreDraw = null
        animate().cancel()
        alpha = 1f
    }

    override fun onDetachedFromWindow() {
        finishLayoutChange()
        super.onDetachedFromWindow()
    }
    private var groupCapsuleBottom = 0
    private var firstRowInset: Int? = null
    private var clipTop = 0
    internal val initialCardTop: Int get() = clipTop
    internal var onDragCancelled: (() -> Unit)? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // ItemTouchHelper reports IDLE for both UP and CANCEL. Mark the gesture first.
        if (event.actionMasked == MotionEvent.ACTION_CANCEL) onDragCancelled?.invoke()
        return super.dispatchTouchEvent(event)
    }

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
        // Use the zero-offset card frame, not its current scrolled position.
        // Both spans use the same row spacing and therefore the same draw clip.
        val next = maxOf(groupCapsuleBottom, paddingTop + (firstRowInset ?:
            resources.getDimensionPixelSize(io.nekohasekai.sagernet.R.dimen.rule_card_vertical_margin)))
        if (next != clipTop) {
            clipTop = next
            invalidate()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (clipTop == 0) {
            super.dispatchDraw(canvas)
            return
        }
        val save = canvas.save()
        // Clip the whole child pass, including both columns and card actions.
        canvas.clipRect(0, clipTop, width, height)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(save)
    }
}

/** RecyclerView moves the neighbours. ItemTouchHelper alone translates the lifted card. */
internal class NodeCardAnimator : DefaultItemAnimator() {
    private val touchOwned = mutableSetOf<RecyclerView.ViewHolder>()

    fun takeForDrag(holder: RecyclerView.ViewHolder) {
        endAnimation(holder)
        touchOwned.add(holder)
    }

    fun releaseFromDrag(holder: RecyclerView.ViewHolder) { touchOwned.remove(holder) }

    init { supportsChangeAnimations = false }

    override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
        if (holder.itemView.context.motionEnabled()) return super.animateRemove(holder)
        dispatchRemoveFinished(holder)
        return false
    }

    override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean {
        if (holder.itemView.context.motionEnabled()) return super.animateAdd(holder)
        dispatchAddFinished(holder)
        return false
    }

    override fun animateMove(holder: RecyclerView.ViewHolder, fromX: Int, fromY: Int,
        toX: Int, toY: Int): Boolean {
        if (holder !in touchOwned && holder.itemView.context.motionEnabled()) {
            return super.animateMove(holder, fromX, fromY, toX, toY)
        }
        dispatchMoveFinished(holder)
        return false
    }
}

internal class NodeCardDragCallback(
    private val animator: NodeCardAnimator,
    private val canStart: (RecyclerView.ViewHolder) -> Boolean,
    private val start: () -> Unit,
    private val move: (from: Int, to: Int) -> Boolean,
    private val finish: (cancelled: Boolean) -> Unit,
    private val scroll: (RecyclerView, Int) -> Int,
) : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN or
    ItemTouchHelper.START or ItemTouchHelper.END, 0) {
    private val dropBounds = Rect()
    private var selected: RecyclerView.ViewHolder? = null
    private var cancelled = false

    fun cancelGesture() { cancelled = true }

    override fun getDragDirs(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
        if (!canStart(viewHolder)) return 0
        val horizontal = if ((recyclerView.layoutManager as? GridLayoutManager)
                ?.spanCount == 2) ItemTouchHelper.START or ItemTouchHelper.END else 0
        return ItemTouchHelper.UP or ItemTouchHelper.DOWN or horizontal
    }

    override fun isItemViewSwipeEnabled() = false

    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && viewHolder != null) {
            selected = viewHolder
            animator.takeForDrag(viewHolder)
            cancelled = false
            start()
        } else if (actionState == ItemTouchHelper.ACTION_STATE_IDLE && selected != null) {
            selected = null
            // clearView can belong to a prior recovery and can run after another drag starts.
            finish(cancelled)
        }
        super.onSelectedChanged(viewHolder, actionState)
    }

    override fun onMove(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder): Boolean = selected === viewHolder && !cancelled &&
        move(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)

    override fun onMoved(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder, fromPos: Int,
        target: RecyclerView.ViewHolder, toPos: Int, x: Int, y: Int) {
        val layout = recyclerView.layoutManager as? LinearLayoutManager ?: return
        if (layout is GridLayoutManager) return

        // A moved holder can be LinearLayoutManager's anchor. Its adapter position already
        // points to the destination while its bounds still describe the source. Keep the
        // affected rows in place by pinning the moved holder to its new decorated bounds.
        layout.getDecoratedBoundsWithMargins(target.itemView, dropBounds)
        val targetTop = dropBounds.top
        val targetBottom = dropBounds.bottom
        layout.getDecoratedBoundsWithMargins(viewHolder.itemView, dropBounds)
        // Moving down preserves the bottom of the affected rows, even with uneven heights.
        val sourceHeight = dropBounds.height()
        val top = if (fromPos < toPos) targetBottom - sourceHeight else targetTop
        layout.scrollToPositionWithOffset(toPos, top - recyclerView.paddingTop)
    }

    override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
        super.clearView(recyclerView, viewHolder)
        animator.releaseFromDrag(viewHolder)
    }

    override fun chooseDropTarget(selected: RecyclerView.ViewHolder, dropTargets: List<RecyclerView.ViewHolder>,
        curX: Int, curY: Int): RecyclerView.ViewHolder? {
        // Compare layout centres, independent of temporary neighbour translations. The grid
        // must be able to pick the cell diagonally across a row without visiting an extra cell.
        val source = selected.itemView
        val x = curX + source.width / 2f
        val y = curY + source.height / 2f
        fun distance(view: View): Float {
            val dx = x - view.left - view.width / 2f
            val dy = y - view.top - view.height / 2f
            return dx * dx + dy * dy
        }
        return dropTargets.minByOrNull { distance(it.itemView) }
            ?.takeIf { distance(it.itemView) < distance(source) }
    }

    override fun interpolateOutOfBoundsScroll(recyclerView: RecyclerView, viewSize: Int,
        viewSizeOutOfBounds: Int, totalSize: Int, msSinceStartScroll: Long): Int =
        scroll(recyclerView, viewSizeOutOfBounds)

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
}
