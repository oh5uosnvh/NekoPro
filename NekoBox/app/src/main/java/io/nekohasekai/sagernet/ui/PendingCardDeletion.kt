package io.nekohasekai.sagernet.ui

import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.ktx.runOnMainDispatcher

/** One undo window for consecutive swipes. Replacing its prompt never commits the queue. */
internal class PendingCardDeletion(
    private val makeSnackbar: (Int) -> Snackbar,
    private val refresh: () -> Unit,
    private val commit: suspend (Set<Long>) -> Set<Long>,
    private val rejected: () -> Unit,
    private val duration: Int = Snackbar.LENGTH_LONG,
) {
    private val pending = PendingNodeDeletion<Unit>()
    private var bar: Snackbar? = null
    private var session: Any? = null
    val hiddenIds get() = pending.hiddenIds
    val count get() = pending.count

    fun stage(id: Long): Boolean {
        if (pending.stage(mapOf(id to Unit)).isEmpty()) return false
        refresh()
        val expected = session ?: Any().also { session = it }
        val next = makeSnackbar(count).setDuration(duration)
        next.setAction(R.string.undo) {
            if (session === expected) {
                val current = bar
                bar = null
                session = null
                pending.undo()
                refresh()
                if (current !== next) current?.dismiss()
            }
        }.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar, event: Int) {
                if (bar !== transientBottomBar) return
                bar = null
                session = null
                if (event == DISMISS_EVENT_TIMEOUT) {
                    commitPending()
                } else if (pending.undo().isNotEmpty()) {
                    // Unrelated messages must not silently shorten the undo window.
                    refresh()
                }
            }
        })
        bar = next
        // Material replaces the previous bar; its late callback no longer owns the queue.
        next.show()
        return true
    }

    fun detach() {
        val previous = bar
        bar = null
        session = null
        previous?.dismiss()
        pending.undo()
    }

    private fun commitPending() {
        val ids = pending.beginCommit().keys
        if (ids.isEmpty()) return
        runOnMainDispatcher {
            val removed = try { commit(ids) } catch (_: Exception) { emptySet() }
            pending.finishCommit(ids)
            refresh()
            if (removed.size != ids.size && bar == null) rejected()
        }
    }
}
