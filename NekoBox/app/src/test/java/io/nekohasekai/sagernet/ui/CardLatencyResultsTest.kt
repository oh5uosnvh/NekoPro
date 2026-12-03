package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CardLatencyResultsTest {
    @Test fun sparseBurstsDeliverOnlyNewIdsAndKeepWaitingCardsPending() {
        val frames = ArrayDeque<Runnable>()
        val updates = mutableListOf<CardLatencyResults.Frame<Int>>()
        val ids = (1L..42L).toSet()
        val cards = CardLatencyResults(ids, frames::addLast, { frames.remove(it) }, updates::add)
        for (id in 1L..41L) {
            cards.complete(id, id.toInt(), id % 2L != 0L)
            assertEquals(1, frames.size)
            frames.removeFirst().run()
            assertEquals(setOf(id), updates.last().changes.keys)
            assertEquals(id.toInt(), updates.last().counts.finished)
            assertTrue(cards.isPending(42L))
            assertFalse(cards.isPending(id))
        }
        assertEquals(41, updates.sumOf { it.changes.size })
        assertEquals(CardLatencyResults.Counts(21, 20), updates.last().counts)
    }

    @Test fun concurrentWorkerBurstPostsOneCoherentFrameForCardsAndCounter() {
        val queue = ArrayDeque<Runnable>()
        val ids = (1L..1000L).toSet()
        val rendered = mutableListOf<CardLatencyResults.Frame<Int>>()
        val cards = CardLatencyResults(ids, queue::addLast, { queue.remove(it) }, rendered::add)
        val pool = Executors.newFixedThreadPool(4)
        try {
            ids.chunked(250).mapIndexed { worker, chunk ->
                pool.submit { chunk.forEach { cards.complete(it, it.toInt(), worker != 0) } }
            }.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, queue.size)
        queue.removeFirst().run()
        assertEquals(ids, rendered.single().changes.keys)
        assertEquals(CardLatencyResults.Counts(750, 250), rendered.single().counts)
        assertEquals(1000, cards.measurements().size)
    }

    @Test fun completionDuringRenderQueuesExactlyOneFollowingFrame() {
        val queue = ArrayDeque<Runnable>()
        val frames = mutableListOf<CardLatencyResults.Frame<Int>>()
        lateinit var cards: CardLatencyResults<Int>
        cards = CardLatencyResults(setOf(1L, 2L, 3L), queue::addLast, { queue.remove(it) }) { frame ->
            frames.add(frame)
            if (frame.counts.finished == 1) {
                cards.complete(2L, 22, true)
                cards.complete(3L, 33, false)
            }
        }
        cards.complete(1L, 11, true)
        queue.removeFirst().run()
        assertEquals(1, queue.size)
        queue.removeFirst().run()
        assertEquals(listOf(setOf(1L), setOf(2L, 3L)), frames.map { it.changes.keys })
        assertEquals(CardLatencyResults.Counts(2, 1), frames.last().counts)
        assertTrue(queue.isEmpty())
    }

    @Test fun stoppingClearsPendingAndRetainsCompletedWithoutLateWork() {
        val queue = ArrayDeque<Runnable>()
        val frames = mutableListOf<CardLatencyResults.Frame<Int>>()
        val cards = CardLatencyResults(setOf(1L, 2L), queue::addLast, { queue.remove(it) }, frames::add)
        cards.complete(99L, 1, true)
        assertTrue(queue.isEmpty())
        cards.complete(1L, 12, true)
        cards.complete(1L, 999, false)
        val staleCallback = queue.single()
        cards.stop()
        staleCallback.run()
        cards.complete(2L, 42, false)
        assertFalse(cards.isPending(2L))
        assertNull(cards.result(2L))
        assertEquals(12, cards.result(1L))
        assertEquals(CardLatencyResults.Counts(1, 0), cards.counts())
        assertTrue(frames.isEmpty())
        assertTrue(queue.isEmpty())
    }
}
