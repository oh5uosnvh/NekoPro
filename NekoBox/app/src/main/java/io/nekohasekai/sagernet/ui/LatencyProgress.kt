package io.nekohasekai.sagernet.ui

/** A burst of worker completions schedules one UI callback with the latest coherent counts. */
internal class LatencyProgress(
    private val post: (Runnable, Long) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val render: (Snapshot) -> Unit,
) {
    data class Snapshot(val success: Int, val failed: Int) {
        val finished: Int get() = success + failed
    }

    private val lock = Any()
    private var success = 0
    private var failed = 0
    private var scheduled = false
    private var closed = false
    private val publish = Runnable {
        val snapshot = synchronized(lock) {
            if (closed) return@Runnable
            scheduled = false
            Snapshot(success, failed)
        }
        render(snapshot)
    }

    fun snapshot(): Snapshot = synchronized(lock) { Snapshot(success, failed) }

    fun record(succeeded: Boolean) = synchronized(lock) {
        if (closed) return@synchronized
        if (succeeded) success++ else failed++
        if (!scheduled) {
            scheduled = true
            post(publish, 80L)
        }
    }

    /** Called on the render thread before a terminal state is delivered. */
    fun close() = synchronized(lock) {
        closed = true
        if (scheduled) remove(publish)
        scheduled = false
    }
}
