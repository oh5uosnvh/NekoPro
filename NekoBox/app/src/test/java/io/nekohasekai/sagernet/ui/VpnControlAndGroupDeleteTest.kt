package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.widget.formatVpnRate
import io.nekohasekai.sagernet.widget.vpnLatencyBand
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class VpnControlAndGroupDeleteTest {
    @Test fun ratesPromoteUnitsWithoutShowingOneThousand() {
        assertEquals(listOf("-- kB/s", "0.0 kB/s", "0.5 kB/s", "128.4 kB/s", "999.9 kB/s", "1.0 MB/s", "19.7 MB/s", "2.5 GB/s", "9.2 EB/s"),
            listOf(null, -1L, 512L, 128400L, 999949L, 999950L, 19711600L, 2500000000L, Long.MAX_VALUE)
                .map { formatVpnRate(it, Locale.US).toString() })
        assertEquals("19,7 MB/s", formatVpnRate(19711600L, Locale.FRANCE).toString())
    }

    @Test fun delayThresholdsMatchTheControlBarDesign() {
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 3),
            listOf(null, -1, 0, 300, 301, 800, 801).map(::vpnLatencyBand))
    }

    @Test fun deletionUsesVisibleOrderAndPreservesAnUnaffectedSelection() {
        val groups = listOf(23L, 11L, 75L)
        assertEquals(23L, groupAfterRemoval(groups, 11L, 11L))
        assertEquals(11L, groupAfterRemoval(groups, 23L, 23L))
        assertEquals(75L, groupAfterRemoval(groups, 11L, 75L))
        assertEquals(null, groupAfterRemoval(listOf(11L), 11L, 11L))
    }
}
