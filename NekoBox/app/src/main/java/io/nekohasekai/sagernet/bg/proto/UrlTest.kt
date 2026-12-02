package io.nekohasekai.sagernet.bg.proto

import io.nekohasekai.sagernet.database.DataStore
import io.nekohasekai.sagernet.database.ProxyEntity

class UrlTest(
    private val link: String = DataStore.connectionTestURL,
    private val timeout: Int = DataStore.connectionTestTimeoutMs,
) {
    suspend fun doTest(profile: ProxyEntity): Int {
        return TestInstance(profile, link, timeout).doTest()
    }

}
