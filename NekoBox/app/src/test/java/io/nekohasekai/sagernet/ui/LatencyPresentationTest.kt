package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class LatencyPresentationTest {
    @Test fun fourWorkersPublishOneSnapshotForABurst() {
        val queued = mutableListOf<Runnable>()
        val rendered = mutableListOf<LatencyProgress.Snapshot>()
        val progress = LatencyProgress({ callback, delay ->
            assertEquals(80L, delay)
            queued.add(callback)
        }, { queued.remove(it) }, rendered::add)

        List(4) { worker -> thread { repeat(250) { progress.record(worker != 0) } } }.forEach { it.join() }
        assertEquals(1, queued.size)
        assertTrue(rendered.isEmpty())
        queued.removeAt(0).run()
        assertEquals(listOf(LatencyProgress.Snapshot(750, 250)), rendered)
        assertEquals(1_000, rendered.single().finished)

        progress.record(false)
        queued.removeAt(0).run()
        assertEquals(LatencyProgress.Snapshot(750, 251), rendered.last())
    }

    @Test fun terminalSnapshotDiscardsPendingRenderAndRejectsLateProgress() {
        val queued = mutableListOf<Runnable>()
        val rendered = mutableListOf<LatencyProgress.Snapshot>()
        val progress = LatencyProgress({ callback, _ -> queued.add(callback) }, { queued.remove(it) }, rendered::add)
        progress.record(true)
        val callback = queued.single()
        progress.close()
        progress.record(false)
        callback.run()
        assertTrue(queued.isEmpty())
        assertTrue(rendered.isEmpty())
        assertEquals(LatencyProgress.Snapshot(1, 0), progress.snapshot())
    }

    @Test fun oldAndNewErrorsUseOnlyStandardLabels() {
        for (message in listOf("超时", "Zaman Aşımı", "context deadline exceeded", "i/o timeout", "ETIMEDOUT")) {
            assertEquals(message, LatencyFailure.TIMEOUT, LatencyFailure.fromSavedError(message))
        }
        for (message in listOf("read: connection reset by peer", "ECONNRESET (Connection reset by peer)")) {
            assertEquals(message, LatencyFailure.CONNECTION_RESET, LatencyFailure.fromSavedError(message))
        }
        for (message in listOf(null, "", "DNS parse failure", "lookup example: NXDOMAIN", "域名不存在", "Connection refused", "plugin missing")) {
            assertEquals(message, LatencyFailure.UNAVAILABLE, LatencyFailure.fromSavedError(message))
        }
    }
}
