package io.nekohasekai.sagernet.ui

/** Main-thread only. Progress and the worker's result cache do not wait for card rendering. */
internal class CardLatencyRenderQueue<H : Any>(
    private val postFrame: (Runnable) -> Unit,
    private val removeFrame: (Runnable) -> Unit,
    private val render: (H, animate: Boolean) -> Unit,
) {
    private val pending = LinkedHashMap<H, Boolean>()
    private var posted = false
    private val frame = Runnable(::drainFrame)

    val hasPending: Boolean get() = pending.isNotEmpty()

    fun enqueue(holder: H, animate: Boolean) {
        // A terminal/no-motion update can replace a previously queued animation, not vice versa.
        pending[holder] = animate && pending[holder] != false
        schedule()
    }

    fun remove(holder: H) {
        pending.remove(holder)
        if (!hasPending && posted) {
            removeFrame(frame)
            posted = false
        }
    }

    fun clear() {
        pending.clear()
        if (posted) removeFrame(frame)
        posted = false
    }

    private fun schedule() {
        if (posted || !hasPending) return
        posted = true
        postFrame(frame)
    }

    private fun drainFrame() {
        // Keep posted true during render so a synchronous enqueue cannot add a second callback.
        try {
            repeat(minOf(MAX_CARDS_PER_FRAME, pending.size)) {
                val entries = pending.entries.iterator()
                if (!entries.hasNext()) return
                val (holder, animate) = entries.next()
                entries.remove()
                render(holder, animate)
            }
        } finally {
            posted = false
            schedule()
        }
    }

    companion object {
        // Each label can require remeasuring the status slot and its auto-sizing protocol sibling.
        const val MAX_CARDS_PER_FRAME = 3
    }
}
