package io.nekohasekai.sagernet.ipinfo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs without Android: exercises the same display gate used by cards and the current-node header. */
class TopologyDisplayPolicyTest {
    @Test fun timestampAndMeasuredCacheAreBothRequiredForGreen() {
        assertFalse(TopologyDisplayPolicy.hasTestedCache(0, true, "", false))
        assertFalse(TopologyDisplayPolicy.hasTestedCache(0, true, "AS64500", true))
        assertFalse(TopologyDisplayPolicy.hasTestedCache(123, false, "AS64500", false))
        assertFalse(TopologyDisplayPolicy.hasTestedCache(123, true, " ", false))
        assertTrue(TopologyDisplayPolicy.hasTestedCache(123, true, "AS64500", false))
        assertTrue(TopologyDisplayPolicy.hasTestedCache(123, false, "", true))
        assertFalse(TopologyDisplayPolicy.hasTestedCache(-1, true, "AS64500", true))
    }

    @Test fun literalOnlyFailureAndCancellationCannotManufactureSuccess() {
        val initial = TopologyDisplayPolicy.hasTestedCache(0, true, "", false)
        assertFalse(TopologyDisplayPolicy.testedButton(initial, false))
        assertFalse(TopologyDisplayPolicy.testedButton(initial, true))
        // Failed/cancelled probes do not write a timestamp or attribution.
        assertFalse(TopologyDisplayPolicy.testedButton(initial, false))
        val success = TopologyDisplayPolicy.hasTestedCache(123, true, "ISP", true)
        assertTrue(TopologyDisplayPolicy.testedButton(success, false))
        assertFalse(TopologyDisplayPolicy.testedButton(success, true))
        // Cancelling a retest may retain the genuinely successful previous cache.
        assertTrue(TopologyDisplayPolicy.testedButton(success, false))
    }

    @Test fun dualColumnNeverShowsInlineEvenAfterTestCompletion() {
        for (hidden in listOf(false, true)) assertFalse(TopologyDisplayPolicy.showInline(hidden, true))
        assertFalse(TopologyDisplayPolicy.showInline(true, false))
        assertTrue(TopologyDisplayPolicy.showInline(false, false))
        val cached = "entry + exit"
        for (dual in listOf(false, true)) {
            assertNull(TopologyDisplayPolicy.visibleText(!TopologyDisplayPolicy.showInline(true, dual)) { cached })
            // Explicit cache dialog is independent of inline visibility.
            assertEquals(cached, TopologyDisplayPolicy.visibleText(false) { cached })
        }
    }

    @Test fun explicitNewPreferenceWinsOverLegacyMaskDuringOneTimeMigration() {
        assertFalse(TopologyDisplayPolicy.migratedHidden(null, false))
        assertTrue(TopologyDisplayPolicy.migratedHidden(null, true))
        for (legacy in listOf(false, true)) {
            assertFalse(TopologyDisplayPolicy.migratedHidden(false, legacy))
            assertTrue(TopologyDisplayPolicy.migratedHidden(true, legacy))
        }
    }

    private val topology = "入口 192.0.2.19 · CN · AS64500 Example ISP\n" +
        "出口 2001:db8::19 · HK · AS64501 Exit ISP 中转"

    @Test
    fun openEyePreservesTheCompleteCachedResult() {
        val styledText: CharSequence = StringBuilder(topology)
        assertSame(styledText, TopologyDisplayPolicy.visibleText(false) { styledText })
    }

    @Test
    fun closedEyeSuppressesEverythingWithoutFormattingIt() {
        var formatted = false
        assertNull(TopologyDisplayPolicy.visibleText(true) {
            formatted = true
            topology
        })
        assertFalse(formatted)
    }

    @Test
    fun closedEyeSuppressesHeaderProbeStatusAndEmptyCacheHintToo() {
        for (text in listOf(topology, "正在检测出入口", "点击检测拓扑", "入口 192.0.2.19")) {
            assertNull(TopologyDisplayPolicy.visibleText(true) { text })
        }
    }

    @Test
    fun emptyResultsNeverCreateAnEmptyPanel() {
        for (hidden in listOf(false, true)) {
            for (text in listOf(null, "", " \n\t")) {
                assertNull(TopologyDisplayPolicy.visibleText(hidden) { text })
            }
        }
    }

    @Test
    fun singleProbeWhileHiddenCachesWithoutShowingAndReopensWithoutAnotherProbe() {
        var hidden = true
        var cached: CharSequence? = null
        var probes = 0
        fun render() = TopologyDisplayPolicy.visibleText(hidden) { cached }
        assertNull(render())
        // Completion changes the cache, not the display policy.
        cached = topology
        probes++
        assertNull(render())
        assertTrue(hidden)
        hidden = false
        assertEquals(topology, render())
        assertEquals(1, probes)
        hidden = true
        assertNull(render())
        assertEquals(topology, cached)
    }

    @Test
    fun batchCompletionsAndRepeatedTrafficRebindsStayHidden() {
        var hidden = true
        val cached = mutableMapOf<Long, CharSequence>()
        fun render(id: Long) = TopologyDisplayPolicy.visibleText(hidden) { cached[id] }
        for (id in 1L..3L) {
            cached[id] = "$topology [$id]"
            repeat(3) {
                for (boundId in 1L..3L) assertNull(render(boundId))
            }
            assertTrue(hidden)
        }
        hidden = false
        for (id in 1L..3L) assertSame(cached[id], render(id))
    }

    @Test
    fun closingDuringProbeAndFailureDoNotRestoreOldText() {
        var hidden = false
        var cached: CharSequence = topology
        fun render() = TopologyDisplayPolicy.visibleText(hidden) { cached }
        assertEquals(topology, render())
        hidden = true
        cached = "入口 192.0.2.20 · SG · AS64502 New ISP" // entry-only completion
        assertNull(render())
        // Failure/cancellation leaves the existing cache in place; it cannot reveal that cache.
        repeat(3) { assertNull(render()) }
        hidden = false
        assertEquals(cached, render())
    }
}
