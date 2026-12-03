package io.nekohasekai.sagernet.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LatencyPresentationTest {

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
