package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CardLatencyResultsTest {
    @Test fun eachResultPublishesWhileOtherCardsArePending() {
        val queue = ArrayDeque<Runnable>()
        val snapshots = mutableListOf<List<CardLatencyResults.State<String>?>>()
        lateinit var cards: CardLatencyResults<String>
        cards = CardLatencyResults(setOf(3L, 9L), queue::addLast, { queue.remove(it) }) {
            snapshots.add(listOf(cards.state(3L), cards.state(9L)))
        }
        assertTrue(cards.state(3L)!!.pending)
        assertNull(cards.state(7L))
        cards.complete(9L, "23 ms")
        queue.removeFirst().run()
        assertTrue(snapshots.single()[0]!!.pending)
        assertEquals("23 ms", snapshots.single()[1]!!.result)
        assertFalse(snapshots.single()[1]!!.pending)

        cards.complete(3L, "timeout")
        queue.removeFirst().run()
        assertEquals("timeout", snapshots.last()[0]!!.result)
        assertEquals("23 ms", snapshots.last()[1]!!.result)
    }

    @Test fun concurrentWorkerBurstPostsOneCallback() {
        val queue = ArrayDeque<Runnable>()
        val ids = (1L..800L).toSet()
        var renders = 0
        val cards = CardLatencyResults<Int>(ids, queue::addLast, { queue.remove(it) }) { renders++ }
        val pool = Executors.newFixedThreadPool(4)
        try {
            ids.chunked(200).map { chunk ->
                pool.submit { chunk.forEach { cards.complete(it, it.toInt()) } }
            }.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, queue.size)
        queue.removeFirst().run()
        assertEquals(1, renders)
        assertTrue(ids.all { cards.state(it)?.result == it.toInt() })
    }

    @Test fun stoppingClearsPendingAndKeepsCompletedWithoutLateWork() {
        val queue = ArrayDeque<Runnable>()
        var renders = 0
        val cards = CardLatencyResults<Int>(setOf(1L, 2L), queue::addLast, { queue.remove(it) }) { renders++ }
        cards.complete(99L, 1)
        assertTrue(queue.isEmpty())
        cards.complete(1L, 12)
        val staleCallback = queue.single()
        cards.stop()
        assertTrue(queue.isEmpty())
        staleCallback.run()
        cards.complete(2L, 42)
        assertNull(cards.state(2L))
        assertEquals(12, cards.state(1L)!!.result)
        assertEquals(0, renders)
        assertTrue(queue.isEmpty())
    }
}
