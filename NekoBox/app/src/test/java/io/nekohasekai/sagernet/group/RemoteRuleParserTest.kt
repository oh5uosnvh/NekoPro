package io.nekohasekai.sagernet.group

import io.nekohasekai.sagernet.database.RemoteRuleParser
import io.nekohasekai.sagernet.database.RuleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteRuleParserTest {
    @Test fun parsesUrlPayloadFormatsAndDeduplicatesWithoutBroadeningInvalidRecords() {
        val result = RemoteRuleParser.parse("""
            payload:
              - '+.Example.org'
              - '*.example.org'
              - 'DOMAIN,EXAMPLE.COM.'
              - 'DOMAIN-KEYWORD,video'
              - 'IP-CIDR6,2001:db8::/32,no-resolve'
              - '192.0.2.0/24'
              - 'IP-CIDR,192.0.2.0/99'
              - 'DOMAIN-SUFFIX,*'
              - 'DOMAIN,extra.example,unsupported'
              - 'DOMAIN,<html>'
        """.trimIndent())
        assertEquals(5, result.count)
        assertEquals(4, result.skipped)
        assertEquals(listOf("domain:example.org", "full:example.com", "keyword:video"), result.domains)
        assertEquals(listOf("2001:db8::/32", "192.0.2.0/24"), result.ips)
    }

    @Test
    fun parsesValidRulesAndReportsSkippedCount() {
        val result = RemoteRuleParser.parse("""
            payload:
              - DOMAIN,example.com
              - DOMAIN-SUFFIX,example.org
              - IP-CIDR,192.0.2.0/24
              - PROCESS-NAME,ignored
              - DOMAIN,bad/name
        """.trimIndent())
        assertEquals(3, result.count)
        assertEquals(2, result.skipped)
        assertTrue(result.domains.contains("full:example.com"))
        assertTrue(result.ips.contains("192.0.2.0/24"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyPayloadWithoutOverwritingCache() {
        RemoteRuleParser.parse("payload: []")
    }

    @Test
    fun clashDomainAndIpRecordsCompileAsAlternativesAndEmptyCacheNeverMatchesAll() {
        val rule = RuleEntity(builtinKey = "remote_google", cachedRuleCount = 2,
            domains = "domain:example.com", ip = "192.0.2.0/24")
        val alternatives = rule.compiledAlternatives()
        assertEquals(2, alternatives.size)
        assertTrue(alternatives.any { it.domains.isNotBlank() && it.ip.isBlank() })
        assertTrue(alternatives.any { it.ip.isNotBlank() && it.domains.isBlank() })
        assertTrue(rule.copy(cachedRuleCount = 0).compiledAlternatives().isEmpty())
        assertEquals(1, rule.copy(builtinKey = "").compiledAlternatives().size)
    }

    @Test
    fun emptyRemoteRuleHasNoEffectiveCriteria() {
        val rule = RuleEntity(builtinKey = "remote_google", cachedRuleCount = 0)
        assertFalse(rule.hasEffectiveCriteria())
        assertTrue(rule.copy(domains = "full:example.com", cachedRuleCount = 1).hasEffectiveCriteria())
    }
}
