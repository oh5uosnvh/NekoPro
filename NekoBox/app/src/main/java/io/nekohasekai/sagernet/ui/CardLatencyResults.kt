package io.nekohasekai.sagernet.ui

/** One scheduled card refresh for a burst of completions. Workers never touch views. */
internal class CardLatencyResults<T : Any>(
    private val targets: Set<Long>,
    private val post: (Runnable) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val refresh: () -> Unit,
) {
    private val lock = Any()
    private val results = HashMap<Long, T>()
    private var running = true
    private var scheduled = false
    private val publish = Runnable {
        synchronized(lock) {
            if (!running) return@Runnable
            scheduled = false
        }
        refresh()
    }

    data class State<T>(val pending: Boolean, val result: T?)

    fun state(id: Long): State<T>? = synchronized(lock) {
        val result = results[id]
        when {
            result != null -> State(false, result)
            running && id in targets -> State(true, null)
            else -> null
        }
    }

    fun complete(id: Long, result: T) = synchronized(lock) {
        if (!running || id !in targets) return@synchronized
        results[id] = result
        if (!scheduled) {
            scheduled = true
            post(publish)
        }
    }

    /** Stop pending states and suppress queued refreshes. The caller renders the final snapshot. */
    fun stop() = synchronized(lock) {
        running = false
        if (scheduled) remove(publish)
        scheduled = false
    }
}
