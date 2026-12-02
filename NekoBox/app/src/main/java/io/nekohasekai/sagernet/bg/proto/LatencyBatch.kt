package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger

internal object LatencyBatch {
    // A forced replacement waits for the cancelled batch to release sockets/boxes.
    private val activeBatch = Mutex()

    suspend fun <T> run(items: List<T>, concurrency: Int, isCurrent: () -> Boolean, probe: suspend (T) -> Unit) {
        activeBatch.withLock {
            coroutineScope {
                val next = AtomicInteger()
                repeat(minOf(items.size, LatencySettings.concurrency(concurrency))) {
                    launch(Dispatchers.IO) {
                        while (isCurrent()) {
                            ensureActive()
                            val item = items.getOrNull(next.getAndIncrement()) ?: break
                            probe(item)
                        }
                    }
                }
            }
        }
    }
}
