package io.nekohasekai.sagernet.ui

import org.junit.Assert.*
import org.junit.Test

class PageTransitionTimingTest {
    @Test fun acceptsTenthsWithinRangeOnly() {
        assertEquals(1f, PageTransitionTiming.parse("1.0"))
        assertEquals(10f, PageTransitionTiming.parse("10"))
        assertEquals(5.4f, PageTransitionTiming.parse("5,4"))
        for (invalid in listOf("0.9", "10.1", "1.01", "NaN", "1e1", "")) {
            assertNull(PageTransitionTiming.parse(invalid))
        }
    }

    @Test fun theSettingMakesSmallPredictableChanges() {
        assertEquals(255L, PageTransitionTiming.durationMs(1f))
        assertEquals(300L, PageTransitionTiming.durationMs(PageTransitionTiming.DEFAULT))
        assertEquals(301L, PageTransitionTiming.durationMs(5.6f))
        assertEquals(345L, PageTransitionTiming.durationMs(10f))
        assertEquals(300L, PageTransitionTiming.durationMs(Float.NaN))
    }
}
