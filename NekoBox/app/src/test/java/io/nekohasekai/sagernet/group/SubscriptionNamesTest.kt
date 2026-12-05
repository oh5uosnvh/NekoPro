package io.nekohasekai.sagernet.group

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionNamesTest {
    private val legacyPlaceholder = "Subscription #1700000000000"

    @Test fun localFileTitleRemovesFormatSuffixButKeepsDotsAndExtensionlessNames() {
        assertEquals("宇宙速度", SubscriptionNames.fromLocalFile("宇宙速度.YAML"))
        assertEquals("机场.备用", SubscriptionNames.fromLocalFile("folder/机场.备用.yMl"))
        assertEquals("Provider.v2", SubscriptionNames.fromLocalFile("C:\\Download\\Provider.v2.yaml.ZIP"))
        assertEquals("Provider", SubscriptionNames.fromLocalFile("Provider.custom"))
        assertEquals("Provider", SubscriptionNames.fromLocalFile("Provider"))
        assertNull(SubscriptionNames.fromLocalFile(".json"))
        assertNull(SubscriptionNames.fromLocalFile(null))
    }

    @Test
    fun unnamedSubscriptionsDisplayFallbackWithoutStoringIt() {
        for (unnamed in listOf(null, "", "  ", legacyPlaceholder)) {
            assertTrue(SubscriptionNames.needsTitle(unnamed))
            assertEquals("my group", SubscriptionNames.displayName(unnamed))
            assertEquals(unnamed, SubscriptionNames.afterRefresh(unnamed, null))
            assertEquals("Provider", SubscriptionNames.afterRefresh(unnamed, "Provider"))
        }
        assertNull(SubscriptionNames.explicitTitle(" \t "))
    }

    @Test
    fun refreshPreservesPersistedTitlesIncludingAnExplicitFallback() {
        for (saved in listOf("User title", "my group", "Subscription #2024")) {
            assertFalse(SubscriptionNames.needsTitle(saved))
            assertEquals(saved, SubscriptionNames.explicitTitle(saved))
            assertEquals(saved, SubscriptionNames.displayName(saved))
            assertEquals(saved, SubscriptionNames.afterRefresh(saved, "Provider"))
        }
    }

    @Test
    fun queryNameWinsOverFragmentAndInvalidQueryFallsBackToFragment() {
        assertEquals("Install name", SubscriptionNames.fromLinkHints(" Install name ", "Install fragment"))
        assertEquals("Query + title", SubscriptionNames.fromUrl("https://example.com/sub?name=Query%20%2B%20title#Other"))
        assertEquals("Fragment title", SubscriptionNames.fromUrl("https://example.com/sub?name=%0Ahidden#Fragment%20title"))
        assertNull(SubscriptionNames.fromUrl("https://example.com/sub?token=secret"))
        assertNull(SubscriptionNames.fromUrl("content://example.com/sub?name=File"))
    }

    @Test
    fun rootHttpProxyAndSubscriptionLinksRemainDistinct() {
        assertTrue(SubscriptionNames.isSubscriptionUrl("https://example.com/feed".toHttpUrl()))
        assertTrue(SubscriptionNames.isSubscriptionUrl("https://example.com/?token=secret".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://example.com:8443/#Proxy".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://example.com:8443/?sni=example.org".toHttpUrl()))
        assertFalse(SubscriptionNames.isSubscriptionUrl("https://user:pass@example.com:8443/?name=Proxy".toHttpUrl()))
    }

    @Test
    fun bodyProfileTitleTakesPrecedenceOverHttpMetadata() {
        val body = "\uFEFF# PROFILE-TITLE: base64:5pyN5Yqh\r\nproxies: []"
        val disposition = "attachment; filename=File.yaml"
        assertEquals("服务", SubscriptionNames.fromResponse(body, "Header", disposition))
        assertEquals("Header + title", SubscriptionNames.fromResponse("", "Header%20+%20title", disposition))
        assertEquals("File", SubscriptionNames.fromResponse("", "", disposition))
    }

    @Test
    fun invalidMetadataFallsThroughToTheNextValidSource() {
        val body = "# profile-title: base64:!!!!\n# profile-title: https://example.com/sub"
        val disposition = "attachment; filename=Provider.yml"
        assertEquals("Provider", SubscriptionNames.fromResponse(body, "Bad%0D%0ATitle", disposition))
        assertNull(SubscriptionNames.fromResponse(body, "Bad%0D%0ATitle", "attachment; filename=.."))
    }

    @Test
    fun dispositionPrefersUtf8FilenameAndFallsBackToPlainFilename() {
        val valid = "attachment; filename=Legacy.txt; filename*=UTF-8''dir%2F%E6%9C%8D%E5%8A%A1+Plus.YAML"
        val invalid = "attachment; filename*=UTF-8''Bad%ZZ; filename=\"Local; profile.conf\""
        assertEquals("服务+Plus", SubscriptionNames.fromResponse("", "", valid))
        assertEquals("Local; profile", SubscriptionNames.fromResponse("", "", invalid))
    }
}
