package io.nekohasekai.sagernet.utils

import org.junit.Assert.*
import org.junit.Test

class CrashReportSelectionTest {
    @Test fun notificationCannotNameAnyFileOutsideTheReportSet() {
        assertNotNull(CrashReportSelection.parse("crash-14502-27-java.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-java-system.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-native.log"))
        assertNotNull(CrashReportSelection.parse("crash-14502-27-anr.log"))
        for (invalid in listOf("../crash-14502-27-java.log", "/crash-14502-27-java.log",
            "crash-14502-27-java.log.new", "crash-14502-27-java.log.shown", "crash-1-999999999999-java.log")) {
            assertNull(invalid, CrashReportSelection.parse(invalid))
        }
    }

    @Test fun aVpnCrashNeverMasksThePendingUiReport() {
        val ordered = listOf("vpn-newest", "ui-latest", "ui-older")
        assertEquals("ui-latest", CrashReportSelection.pending(ordered, { it.startsWith("ui") }, { false }))
        assertNull(CrashReportSelection.pending(ordered, { it.startsWith("ui") }, { it == "ui-latest" }))
        assertNull(CrashReportSelection.pending(listOf("vpn"), { it.startsWith("ui") }, { false }))
    }

    @Test fun pruningKeepsTheNewestUiReportEvenAfterMultipleVpnCrashes() {
        val ordered = listOf("vpn-newest", "vpn-2", "vpn-3", "ui-latest", "ui-older")
        assertEquals(listOf("vpn-3", "ui-older"), CrashReportSelection.excess(ordered, 3, "ui-latest"))
        assertEquals(listOf("ui-latest", "ui-older"), CrashReportSelection.excess(ordered, 3, null))
    }

    @Test fun synchronousJavaReportWinsOverCorrespondingExitHistoryOnly() {
        val now = 145_002L
        val java = CrashReportSelection.parse("crash-$now-27-java.log")!!
        assertTrue(CrashReportSelection.matchesJavaExit(java, 27, now + 2_000L))
        assertFalse(CrashReportSelection.matchesJavaExit(java, 28, now + 2_000L))
        assertFalse(CrashReportSelection.matchesJavaExit(java, 27, now + 60_001L))
        val native = CrashReportSelection.parse("crash-$now-27-native.log")!!
        assertFalse(CrashReportSelection.matchesJavaExit(native, 27, now + 2_000L))
    }
}
