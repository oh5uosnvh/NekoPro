package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.bg.GuardedProcessPool
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.fmt.buildConfig
import io.nekohasekai.sagernet.ktx.Logs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import libcore.Libcore
import moe.matsuri.nb4a.net.LocalResolverImpl
import java.io.IOException

/** A single-worker ephemeral sing-box instance. Teardown completes before the next profile. */
class TestInstance(profile: ProxyEntity, private val link: String, private val timeout: Int) : BoxInstance(profile) {

    suspend fun doTest(): Int = withContext(Dispatchers.IO) {
        val fatal = CompletableDeferred<IOException>()
        processes = GuardedProcessPool { fatal.complete(it) }
        try {
            coroutineScope {
                val monitor = launch { throw fatal.await() }
                try {
                    init()
                    ensureActive()
                    launch()
                    if (processes.processCount > 0) {
                        // Allow an external plugin to bind its local port before dialing it.
                        delay(500)
                    }
                    ensureActive()
                    val cancellation = Libcore.newLatencyCancellation()
                    latencyBlocking(cancellation::cancel) {
                        Libcore.urlTestCancellable(box, link, timeout, cancellation)
                    }
                } finally {
                    monitor.cancel()
                }
            }
        } finally {
            withContext(NonCancellable) {
                if (isBoxInitialized) runCatching { box.close() }.onFailure { Logs.w(it) }
                for (instance in externalInstances.values) {
                    runCatching { instance.close() }.onFailure { Logs.w(it) }
                }
                processes.closeAndJoin()
                deleteCacheFiles()
            }
        }
    }

    override fun buildConfig() {
        config = buildConfig(profile, true)
    }

    override suspend fun loadConfig() {
        box = Libcore.newTestSingBoxInstance(config.config, LocalResolverImpl)
    }
}
