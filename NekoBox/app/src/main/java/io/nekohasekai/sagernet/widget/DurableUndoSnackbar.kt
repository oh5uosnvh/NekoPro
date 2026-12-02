package io.nekohasekai.sagernet.widget

import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.snackbar.Snackbar
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.database.DeleteUndoBatch
import io.nekohasekai.sagernet.database.DeleteUndoScope
import io.nekohasekai.sagernet.database.DurableDeleteManager
import io.nekohasekai.sagernet.ktx.Logs
import io.nekohasekai.sagernet.ui.ThemedActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The Snackbar is a view onto an undo batch. Hiding it never commits or discards anything. */
class DurableUndoSnackbar(private val host: ThemedActivity, private val owner: LifecycleOwner) {
    private var snackbar: Snackbar? = null
    private var recovery: Job? = null

    fun show(batch: DeleteUndoBatch, message: String? = null, onRestored: suspend () -> Unit = {}) {
        recovery?.cancel()
        display(batch, message, onRestored)
    }

    private fun display(batch: DeleteUndoBatch, message: String?, onRestored: suspend () -> Unit) {
        snackbar?.dismiss()
        val label = message ?: host.resources.getQuantityString(R.plurals.removed, batch.count, batch.count)
        snackbar = host.snackbar(label).setDuration(Snackbar.LENGTH_LONG).setAction(R.string.undo) {
            owner.lifecycleScope.launch {
                try {
                    if (DurableDeleteManager.undo(batch.id)) {
                        onRestored()
                        restore(batch.scope, batch.groupId.takeIf { batch.scope == DeleteUndoScope.NODES }, onRestored)
                    } else {
                        host.snackbar(R.string.undo_delete_unavailable).show()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logs.w(e)
                    host.snackbar(R.string.undo_delete_unavailable).show()
                }
            }
        }.also { it.show() }
    }

    fun restore(scope: DeleteUndoScope, groupId: Long? = null, onRestored: suspend () -> Unit = {}) {
        recovery?.cancel()
        recovery = owner.lifecycleScope.launch {
            try {
                DurableDeleteManager.latest(scope, groupId)?.let { display(it, null, onRestored) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    fun dismiss() {
        recovery?.cancel()
        snackbar?.dismiss()
        snackbar = null
    }
}
