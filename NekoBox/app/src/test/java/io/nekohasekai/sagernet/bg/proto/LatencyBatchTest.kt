package io.nekohasekai.sagernet.bg.proto

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LatencyBatchTest {
    @Test fun fortyFiveBlockingProbesOverlapWithoutAdmittingMore() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val seen = ConcurrentHashMap.newKeySet<Int>()
        val firstWave = CountDownLatch(45)
        val release = CountDownLatch(1)
        withTimeout(15_000) {
            val batch = launch {
                LatencyBatch.run((0 until 90).toList(), 45, { true }) { profile ->
                    latencyBlocking({ release.countDown() }) {
                        check(seen.add(profile))
                        peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                        firstWave.countDown()
                        try {
                            check(release.await(10, TimeUnit.SECONDS))
                        } finally {
                            active.decrementAndGet()
                        }
                    }
                }
            }
            try {
                assertTrue(latencyBlocking({}) { firstWave.await(8, TimeUnit.SECONDS) })
                assertEquals(45, active.get())
                assertEquals(45, seen.size)
            } finally {
                release.countDown()
            }
            batch.join()
        }
        assertEquals(90, seen.size)
        assertEquals(45, peak.get())
        assertEquals(0, active.get())
    }

    @Test fun cancellationStopsDequeuingAndRestartWaitsForCleanup() = runBlocking {
        withTimeout(10_000) {
            val started = CountDownLatch(2)
            val stopped = CountDownLatch(2)
            val startedCount = AtomicInteger()
            val cleaned = AtomicInteger()
            val finishCleanup = CompletableDeferred<Unit>()
            val replacing = CompletableDeferred<Unit>()
            val first = launch {
                LatencyBatch.run((0 until 10).toList(), 2, { true }) {
                    val cancel = CountDownLatch(1)
                    try {
                        latencyBlocking(cancel::countDown) {
                            startedCount.incrementAndGet()
                            started.countDown()
                            check(cancel.await(8, TimeUnit.SECONDS))
                        }
                    } finally {
                        stopped.countDown()
                        withContext(NonCancellable) { finishCleanup.await() }
                        cleaned.incrementAndGet()
                    }
                }
            }
            try {
                assertTrue(latencyBlocking({}) { started.await(3, TimeUnit.SECONDS) })
                first.cancel()
                assertTrue(latencyBlocking({}) { stopped.await(3, TimeUnit.SECONDS) })
                val next = launch {
                    replacing.complete(Unit)
                    LatencyBatch.run(listOf(Unit), 45, { true }) { assertEquals(2, cleaned.get()) }
                }
                replacing.await()
                assertFalse(next.isCompleted)
                finishCleanup.complete(Unit)
                next.join()
            } finally {
                finishCleanup.complete(Unit)
                first.cancelAndJoin()
            }
            assertEquals(2, startedCount.get())
        }
    }
}
