package io.nekohasekai.sagernet.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.animation.LinearInterpolator
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import io.nekohasekai.sagernet.widget.ContentMotion

/** Item motion rather than animating the whole result list. Text and stable IDs stay in place. */
internal class GroupSearchAnimator(
    private val enabled: () -> Boolean,
    private val searching: () -> Boolean,
    private val isCard: (RecyclerView.ViewHolder) -> Boolean,
) : SimpleItemAnimator() {
    private enum class Kind { ADD, REMOVE, MOVE, REVEAL }
    private data class Pose(val alpha: Float = 1f, val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
        fun apply(holder: RecyclerView.ViewHolder) = with(holder.itemView) {
            this.alpha = this@Pose.alpha
            scaleX = scale
            scaleY = scale
            translationX = x
            translationY = y
        }
    }
    private data class Motion(val kind: Kind, val from: Pose, val to: Pose, var animator: ValueAnimator? = null)
    private class PreLayout(val reveal: Boolean) : ItemHolderInfo()

    private val pending = LinkedHashMap<RecyclerView.ViewHolder, Motion>()
    private val running = LinkedHashMap<RecyclerView.ViewHolder, Motion>()
    private val touchOwned = mutableSetOf<RecyclerView.ViewHolder>()

    init {
        supportsChangeAnimations = false
        removeDuration = ContentMotion.EXIT_MS
        addDuration = ContentMotion.ENTER_MS
        moveDuration = 185L
    }

    fun takeForTouch(holder: RecyclerView.ViewHolder) {
        endAnimation(holder)
        touchOwned.add(holder)
    }

    fun releaseFromTouch(holder: RecyclerView.ViewHolder) {
        touchOwned.remove(holder)
    }

    override fun recordPreLayoutInformation(state: RecyclerView.State, viewHolder: RecyclerView.ViewHolder,
                                            changeFlags: Int, payloads: MutableList<Any>): ItemHolderInfo =
        PreLayout(RevealPayload in payloads).setFrom(viewHolder)

    override fun animatePersistence(holder: RecyclerView.ViewHolder, pre: ItemHolderInfo, post: ItemHolderInfo): Boolean =
        if ((pre as? PreLayout)?.reveal == true) reveal(holder)
        else super.animatePersistence(holder, pre, post)

    override fun animateChange(oldHolder: RecyclerView.ViewHolder, newHolder: RecyclerView.ViewHolder,
                               pre: ItemHolderInfo, post: ItemHolderInfo): Boolean =
        if (oldHolder === newHolder && (pre as? PreLayout)?.reveal == true) {
            // animateChange has already acquired one RecyclerView reference to the same holder.
            reveal(oldHolder)
        } else super.animateChange(oldHolder, newHolder, pre, post)

    override fun animateChange(oldHolder: RecyclerView.ViewHolder, newHolder: RecyclerView.ViewHolder,
                               fromX: Int, fromY: Int, toX: Int, toY: Int): Boolean {
        if (oldHolder === newHolder) return animateMove(oldHolder, fromX, fromY, toX, toY)
        dispatchChangeFinished(oldHolder, true)
        dispatchChangeFinished(newHolder, false)
        return false
    }

    private fun reveal(holder: RecyclerView.ViewHolder): Boolean =
        queue(holder, Motion(Kind.REVEAL, currentPose(holder), Pose()))

    override fun animateAdd(holder: RecyclerView.ViewHolder): Boolean =
        queue(holder, Motion(Kind.ADD, hidden, Pose()))

    override fun animateAppearance(holder: RecyclerView.ViewHolder, pre: ItemHolderInfo?, post: ItemHolderInfo): Boolean =
        if ((pre as? PreLayout)?.reveal == true) animateAdd(holder)
        else super.animateAppearance(holder, pre, post)

    private fun currentPose(holder: RecyclerView.ViewHolder): Pose = with(holder.itemView) {
        Pose(alpha, scaleX, translationX, translationY)
    }

    override fun animateRemove(holder: RecyclerView.ViewHolder): Boolean {
        val from = currentPose(holder)
        return queue(holder, Motion(Kind.REMOVE, from, hidden.copy(x = from.x, y = from.y)))
    }

    override fun animateMove(holder: RecyclerView.ViewHolder, fromX: Int, fromY: Int, toX: Int, toY: Int): Boolean {
        val view = holder.itemView
        val from = Pose(view.alpha, view.scaleX, fromX - toX + view.translationX, fromY - toY + view.translationY)
        return queue(holder, Motion(Kind.MOVE, from, Pose()))
    }

    private fun queue(holder: RecyclerView.ViewHolder, motion: Motion): Boolean {
        endAnimation(holder)
        if (holder in touchOwned || !enabled() || motion.kind != Kind.REVEAL && motion.from == motion.to) {
            dispatchEnd(holder, motion.kind)
            return false
        }
        motion.from.apply(holder)
        pending[holder] = motion
        return true
    }

    override fun runPendingAnimations() {
        if (pending.isEmpty()) return
        val batch = pending.toMap()
        pending.clear()
        running.putAll(batch)
        val afterExit = if (batch.values.any { it.kind == Kind.REMOVE || it.kind == Kind.REVEAL }) removeDuration else 0L
        val movingCards = if (searching()) batch.entries.filter { (holder, motion) ->
            isCard(holder) && motion.kind == Kind.MOVE && motion.from.y != 0f
        }.sortedBy { it.key.itemView.top }.mapIndexed { index, entry ->
            entry.key to GroupNameOrder.retainedMoveDelay(index)
        }.toMap() else emptyMap()
        for ((holder, motion) in batch) {
            if (running[holder] !== motion) continue
            val delay = when (motion.kind) {
                Kind.REMOVE, Kind.REVEAL -> 0L
                else -> afterExit + (movingCards[holder] ?: 0L)
            }
            motion.animator = ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = delay
                duration = when (motion.kind) {
                    Kind.REMOVE -> removeDuration
                    Kind.MOVE -> moveDuration
                    Kind.REVEAL -> removeDuration + addDuration
                    Kind.ADD -> addDuration
                }
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val fraction = it.animatedValue as Float
                    val cut = removeDuration.toFloat() / (removeDuration + addDuration)
                    val (from, to, progress) = when {
                        motion.kind != Kind.REVEAL -> Triple(motion.from, motion.to, fraction)
                        fraction < cut -> Triple(motion.from, hidden, fraction / cut)
                        else -> Triple(hidden, motion.to, (fraction - cut) / (1f - cut))
                    }
                    val eased = ContentMotion.easing.getInterpolation(progress)
                    fun between(start: Float, end: Float) = start + (end - start) * eased
                    Pose(between(from.alpha, to.alpha), between(from.scale, to.scale),
                        between(from.x, to.x), between(from.y, to.y)).apply(holder)
                }
                addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (running[holder] === motion) endAnimation(holder)
                    }
                })
            }
            motion.animator?.start()
        }
    }

    override fun endAnimation(item: RecyclerView.ViewHolder) {
        val motion = pending.remove(item) ?: running.remove(item) ?: return
        motion.animator?.removeAllListeners()
        motion.animator?.cancel()
        Pose().apply(item)
        dispatchEnd(item, motion.kind)
        if (!isRunning) dispatchAnimationsFinished()
    }

    private fun dispatchEnd(holder: RecyclerView.ViewHolder, kind: Kind) {
        when (kind) {
            Kind.ADD -> dispatchAddFinished(holder)
            Kind.REMOVE -> dispatchRemoveFinished(holder)
            Kind.MOVE -> dispatchMoveFinished(holder)
            Kind.REVEAL -> dispatchChangeFinished(holder, true)
        }
    }

    override fun endAnimations() = (pending.keys.toList() + running.keys.toList()).forEach(::endAnimation)

    override fun isRunning(): Boolean = pending.isNotEmpty() || running.isNotEmpty()

    companion object {
        val RevealPayload = Any()
        private val hidden = Pose(alpha = 0f, scale = ContentMotion.MIN_SCALE)
    }
}
