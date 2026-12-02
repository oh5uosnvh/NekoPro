package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.matsuri.nb4a.proxy.config.ConfigBean

/** A draft derived from today's Basic-group rows, with no claim about the original import. */
internal data class RecoveredGroupConfig(val content: String, val profileIds: List<Long>) {
    companion object {
        suspend fun from(profiles: List<ProxyEntity>): RecoveredGroupConfig? {
            val native = profiles.singleOrNull()?.configBean
            if (native != null) {
                val source = native.config.orEmpty()
                if (!source.trimStart().startsWith('{')) return null
                val parsed = parse(source) as? ConfigBean ?: return null
                if (native.type != parsed.type || native.name != parsed.name ||
                    JsonParser.parseString(source) != JsonParser.parseString(parsed.config.orEmpty())
                ) return null
                return RecoveredGroupConfig(source, listOf(profiles.single().id))
            }

            val ids = mutableListOf<Long>()
            val links = StringBuilder()
            var bytes = 0L
            for (profile in ordered(profiles)) {
                currentCoroutineContext().ensureActive()
                val link = roundTripLink(profile) ?: continue
                bytes += link.encodeToByteArray().size + 1L
                if (bytes > SubscriptionConfigFileStore.MAX_CONFIG_BYTES) return null
                links.appendLine(link)
                ids.add(profile.id)
            }
            return links.toString().takeIf { ids.isNotEmpty() }?.let { RecoveredGroupConfig(it, ids) }
        }

        private suspend fun parse(source: String): AbstractBean? = try {
            RawUpdater.validateEditableConfig(source, preserveJsonGraph = true).singleOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        private suspend fun roundTripLink(profile: ProxyEntity): String? {
            return try {
                if (!profile.haveLink() || !profile.haveStandardLink()) return null
                val bean = GroupHostMapping.forPublicExport(profile.requireBean())
                val link = profile.toStdLink()
                if (link.isBlank() || '\r' in link || '\n' in link || !link.contains("://") ||
                    link.startsWith("sn://", ignoreCase = true)
                ) return null
                val parsed = parse(link) ?: return null
                // Reconciliation preserves these two local overlays when it updates the same row.
                parsed.customOutboundJson = bean.customOutboundJson
                parsed.customConfigJson = bean.customConfigJson
                if (bean == parsed && bean.name == parsed.name) link else null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }

        private fun ordered(profiles: List<ProxyEntity>) = profiles.sortedWith(compareBy({ it.userOrder }, { it.id }))

        /** Negative tokens are recovered drafts. Stored sources use a positive wall clock revision. */
        fun revision(group: ProxyGroup, profiles: List<ProxyEntity>): Long {
            val digest = MessageDigest.getInstance("SHA-256")
            val sink = object : OutputStream() {
                override fun write(b: Int) = Unit
                override fun write(b: ByteArray, off: Int, len: Int) = Unit
            }
            DataOutputStream(DigestOutputStream(sink, digest)).use { out ->
                fun writeBean(bytes: ByteArray) {
                    out.writeInt(bytes.size)
                    out.write(bytes)
                }
                writeBean(KryoConverters.serialize(group))
                for (profile in ordered(profiles)) {
                    out.writeLong(profile.id)
                    out.writeLong(profile.userOrder)
                    out.writeInt(profile.type)
                    writeBean(KryoConverters.serialize(runCatching { profile.requireBean() }.getOrNull()))
                }
            }
            return ByteBuffer.wrap(digest.digest()).long or Long.MIN_VALUE
        }
    }
}
