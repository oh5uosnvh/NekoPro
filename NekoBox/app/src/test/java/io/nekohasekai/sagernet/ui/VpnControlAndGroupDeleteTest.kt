package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.database.groupAfterRemoval
import io.nekohasekai.sagernet.widget.formatVpnRate
import io.nekohasekai.sagernet.widget.vpnLatencyBand
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class VpnControlAndGroupDeleteTest {
    @Test fun ratesUseTheControlBarsFixedUnit() {
        assertEquals(listOf("--", "0.0", "0.5", "1.0", "128.4"),
            listOf(null, -1L, 512L, 1024L, 128400L).map { formatVpnRate(it, Locale.US) })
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
