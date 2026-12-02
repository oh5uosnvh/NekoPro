package io.nekohasekai.sagernet.widget

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.doOnPreDraw
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import com.google.android.material.tabs.TabLayout
import kotlin.math.roundToInt

/** Animates stable pills between their old and new viewport bounds after one layout. */
internal class GroupPillMotion(private val strip: GroupPillTabLayout) {
    private data class Frame(val center: Float, val top: Float, val width: Int, val height: Int,
                             val scale: Float, val alpha: Float, val fill: Float, val fromRight: Boolean) {
        val left get() = center - width / 2f
        val right get() = center + width / 2f
    }

    private class Ghost(val bitmap: Bitmap, var frame: Frame)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private var ghosts = emptyMap<Long, Ghost>()
    private var pending: OneShotPreDrawListener? = null
    private var animator: ValueAnimator? = null
    private var bound = emptyMap<Long, TabLayout.Tab>()
    private var selected: Long? = null
    // A second mutation before layout must start from the last drawable geometry,
    // rather than reading zero or recycled bounds from the new TabViews.
    private var pendingFrames: Map<Long, Frame>? = null

    fun change(
        before: Map<Long, TabLayout.Tab>,
        afterIds: List<Long>,
        selectedId: Long?,
        revealSelection: Boolean,
        update: () -> Map<Long, TabLayout.Tab>,
        alignSelection: () -> Unit,
    ) {
        val scroll = strip.scrollX
        val frames = pendingFrames ?: before.mapNotNull { (id, tab) ->
            frame(tab)?.let { id to it }
        }.toMap()
        val afterSet = afterIds.toHashSet()
        val departing = ghosts.filterKeys { it !in afterSet }.toMutableMap()
        val returning = ghosts.filterKeys { it in afterSet }.mapValues { it.value.frame }
        for ((id, oldFrame) in frames) {
            if (id in afterSet || id in departing || oldFrame.alpha <= 0f ||
                oldFrame.right <= 0f || oldFrame.left >= strip.width) continue
            val pill = before[id]?.customView as? GroupTabPill ?: continue
            if (pill.width == 0 || pill.height == 0) continue
            val bitmap = Bitmap.createBitmap(pill.width, pill.height, Bitmap.Config.ARGB_8888)
            pill.draw(Canvas(bitmap))
            departing[id] = Ghost(bitmap, oldFrame)
        }

        finish()
        selected = selectedId
        strip.lockViewport(scroll, strip.selectedTabPosition)
        bound = update()
        alignSelection()
        pendingFrames = frames
        ghosts = departing
        val oldOrder = before.keys.toList()
        pending = strip.doOnPreDraw {
            pending = null
            pendingFrames = null
            alignSelection()
            val selectedTab = bound[selectedId]?.view
            val maxScroll = (strip.getChildAt(0).width - strip.width).coerceAtLeast(0)
            val clamped = scroll.coerceIn(0, maxScroll)
            val endScroll = if (revealSelection && selectedTab != null &&
                (selectedTab.left < clamped || selectedTab.right > clamped + strip.width)
            ) ((selectedTab.left + selectedTab.right - strip.width) / 2).coerceIn(0, maxScroll) else clamped

            strip.updateLockedViewport(endScroll)
            val target = bound.mapNotNull { (id, tab) -> frame(tab)?.let { id to it } }.toMap()
            val rtl = strip.layoutDirection == View.LAYOUT_DIRECTION_RTL
            val starts = target.mapValues { (id, end) ->
                frames[id] ?: returning[id]?.copy(fill = 0f) ?: end.copy(
                    center = gapCenter(id, afterIds, frames, end.center, rtl), scale = 0f, alpha = 0f, fill = 0f,
                )
            }
            val leaving = ghosts.mapValues { (id, ghost) ->
                val start = ghost.frame
                start to gapCenter(id, oldOrder, target, start.center, rtl)
            }
            val fillDirection = frames[selectedId]?.let { incoming ->
                val outgoing = frames.entries.firstOrNull { it.key != selectedId && it.value.fill > 0f }?.value
                if (outgoing == null) incoming.fromRight else incoming.center < outgoing.center
            } ?: false

            strip.drawLeavingPills = { canvas ->
                for (ghost in ghosts.values) {
                    val frame = ghost.frame
                    val save = canvas.save()
                    canvas.translate(frame.left, frame.top)
                    canvas.scale(frame.scale, frame.scale, frame.width / 2f, frame.height / 2f)
                    paint.alpha = (255 * frame.alpha).roundToInt()
                    canvas.drawBitmap(ghost.bitmap, 0f, 0f, paint)
                    canvas.restoreToCount(save)
                }
            }
            fun render(progress: Float) {
                for ((id, end) in target) {
                    val tab = bound.getValue(id)
                    val pill = tab.customView as? GroupTabPill ?: continue
                    val start = starts.getValue(id)
                    tab.view.translationX = mix(start.center, end.center, progress) - end.center
                    pill.scaleX = mix(start.scale, 1f, progress)
                    pill.scaleY = pill.scaleX
                    pill.alpha = mix(start.alpha, 1f, progress)
                    val fill = if (id == selectedId) 1f else 0f
                    if (start.fill != fill || pill.selectionProgress != fill) {
                        val fromRight = if (start.fill in 0f..1f && start.fill != 0f && start.fill != 1f) {
                            start.fromRight
                        } else if (id == selectedId) fillDirection else !fillDirection
                        pill.updateProgress(mix(start.fill, fill, progress), fromRight)
                    }
                }
                for ((id, pair) in leaving) {
                    val (start, center) = pair
                    ghosts.getValue(id).frame = start.copy(center = mix(start.center, center, progress),
                        scale = start.scale * (1f - progress), alpha = start.alpha * (1f - progress))
                }
                strip.invalidate()
            }
            // Install the start transforms in this pre-draw, before the new layout can be seen.
            render(0f)
            animator = ValueAnimator.ofFloat(0f, 1f).also { motion ->
                motion.duration = 280L
                motion.interpolator = FastOutSlowInInterpolator()
                motion.addUpdateListener { render(it.animatedValue as Float) }
                motion.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish()
                })
            }
            animator?.start()
        }
        strip.invalidate()
    }

    private fun frame(tab: TabLayout.Tab): Frame? {
        val pill = tab.customView as? GroupTabPill ?: return null
        val view = tab.view
        if (pill.width == 0 || pill.height == 0) return null
        val parent = strip.getChildAt(0)
        return Frame(parent.left + view.x + pill.left + pill.width / 2f - strip.scrollX,
            (parent.top + view.top + pill.top).toFloat(), pill.width, pill.height,
            pill.scaleX, pill.alpha, pill.selectionProgress, pill.fillFromRight)
    }

    private fun gapCenter(id: Long, order: List<Long>, frames: Map<Long, Frame>, fallback: Float, rtl: Boolean): Float {
        val index = order.indexOf(id)
        if (index < 0) return fallback
        val before = (index - 1 downTo 0).firstNotNullOfOrNull { frames[order[it]] }
        val after = (index + 1 until order.size).firstNotNullOfOrNull { frames[order[it]] }
        val start = if (rtl) before?.left else before?.right
        val end = if (rtl) after?.right else after?.left
        return when {
            start != null && end != null -> (start + end) / 2f
            start != null -> start
            end != null -> end
            else -> fallback
        }
    }

    fun finish() {
        if (pending == null && animator == null && !strip.isViewportLocked) return
        pending?.removeListener()
        pending = null
        pendingFrames = null
        animator?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }
        animator = null
        strip.drawLeavingPills = null
        ghosts = emptyMap()
        for ((id, tab) in bound) {
            tab.view.translationX = 0f
            (tab.customView as? GroupTabPill)?.apply {
                scaleX = 1f
                scaleY = 1f
                alpha = 1f
                settleSelected(id == selected)
            }
        }
        bound = emptyMap()
        strip.unlockViewport()
        strip.invalidate()
    }

    private fun mix(from: Float, to: Float, progress: Float) = from + (to - from) * progress
}
