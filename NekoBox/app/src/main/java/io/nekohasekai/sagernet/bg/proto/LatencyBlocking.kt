package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/** Cancels an in-flight blocking call and joins it before returning its worker slot. */
internal suspend fun <T> latencyBlocking(cancel: () -> Unit, block: () -> T): T = coroutineScope {
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        launch(Dispatchers.IO) {
            if (continuation.isActive) continuation.resumeWith(runCatching(block))
        }
    }
}
