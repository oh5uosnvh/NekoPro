package io.nekohasekai.sagernet.ui

import io.nekohasekai.sagernet.group.GroupHosts

/** Old cache files can hold only an extracted DNS/Hosts section. */
internal object GroupConfigSource {
    private val dnsOrHostsKey = Regex("""(?m)(?:^[\t ]*(?:---[\t ]+)?|[{,][\t ]*)['"]?(?:dns|hosts)['"]?[\t ]*:""")
    private val nodeListAtRoot = Regex("""(?m)^(?:proxies|proxy-providers|outbounds|endpoints)[\t ]*:""")
    private val surgeDns = Regex("""(?i)(?:doh-server|dns-server|encrypted-dns-server)\s*=.*""")

    fun isDnsFragment(source: String): Boolean {
        val text = source.removePrefix("\uFEFF")
        // Most full YAMLs contain an unindented node section. Avoid loading those again.
        if (nodeListAtRoot.containsMatchIn(text)) return false
        if (dnsOrHostsKey.containsMatchIn(text)) {
            try {
                val keys = GroupHosts.loadDocument(text).keys
                return keys.isNotEmpty() && keys.all { it == "dns" || it == "hosts" }
            } catch (_: IllegalArgumentException) {
                // This may be a Surge document rather than YAML.
            } catch (_: StackOverflowError) {
                return false
            }
        }
        val lines = text.lineSequence().map(String::trim).filter { it.isNotEmpty() && !it.startsWith('#') && !it.startsWith(';') }
        var foundDnsLine = false
        for (line in lines) {
            if (line.equals("[General]", ignoreCase = true)) continue
            if (!surgeDns.matches(line)) return false
            foundDnsLine = true
        }
        return foundDnsLine
    }
}
