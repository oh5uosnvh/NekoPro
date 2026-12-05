package io.nekohasekai.sagernet.group

import com.google.gson.JsonParser
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.fmt.KryoConverters
import io.nekohasekai.sagernet.fmt.toUniversalLink
import io.nekohasekai.sagernet.ktx.parseConfigNodeLinks
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.DigestOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import moe.matsuri.nb4a.proxy.config.ConfigBean

/** A local draft derived from persisted rows, with no claim about the original import. */
internal data class RecoveredGroupConfig(val content: String, val profileIds: List<Long>) {
    companion object {
        suspend fun from(profiles: List<ProxyEntity>, preserveNativeGraph: Boolean = false): RecoveredGroupConfig? {
            if (preserveNativeGraph) {
                val profile = profiles.singleOrNull()
                val native = profile?.configBean
                if (native != null) {
                    val exact = attempt {
                        val source = native.config.orEmpty()
                        if (!source.trimStart().startsWith('{')) return@attempt null
                        val parsed = RawUpdater.validateEditableConfig(source, preserveJsonGraph = true).singleOrNull() as? ConfigBean
                            ?: return@attempt null
                        source.takeIf { native.type == parsed.type && native.name == parsed.name &&
                            native.customOutboundJson.isNullOrEmpty() && native.customConfigJson.isNullOrEmpty() &&
                            JsonParser.parseString(source) == JsonParser.parseString(parsed.config.orEmpty()) }
                    }
                    // The older Basic native-graph case still has the exact original JSON.
                    if (exact != null) return RecoveredGroupConfig(exact, listOf(profile.id))
                }
            }
            val ids = mutableListOf<Long>()
            val links = StringBuilder()
            var bytes = 0L
            for (profile in ordered(profiles)) {
                currentCoroutineContext().ensureActive()
                val link = roundTripLink(profile) ?: continue
                if (bytes + link.length + 1L > SubscriptionConfigFileStore.MAX_CONFIG_BYTES) continue
                val utf8Bytes = link.encodeToByteArray().size + 1L
                if (bytes + utf8Bytes > SubscriptionConfigFileStore.MAX_CONFIG_BYTES) continue
                bytes += utf8Bytes
                links.appendLine(link)
                ids.add(profile.id)
            }
            return links.toString().takeIf { ids.isNotEmpty() }?.let { RecoveredGroupConfig(it, ids) }
        }

        private suspend fun roundTripLink(profile: ProxyEntity): String? {
            val bean = profile.requireBeanOrNull() ?: return null
            val bytes = attempt { KryoConverters.serialize(bean) } ?: return null
            suspend fun checked(encode: () -> String?): String? = attempt {
                val link = encode() ?: return@attempt null
                if (link.length >= SubscriptionConfigFileStore.MAX_CONFIG_BYTES) return@attempt null
                val parsed = parseConfigNodeLinks(link).singleOrNull() ?: return@attempt null
                link.takeIf { parsed.javaClass == bean.javaClass && KryoConverters.serialize(parsed).contentEquals(bytes) }
            }
            // Start with the same native conversion as the group's TXT export. Its output is
            // not necessarily lossless (and can be blank), so verify it before falling back to
            // the existing NekoPro editor URI, encoded from the persisted bean rather than a public copy.
            // Chains have no universal type and refer to Row IDs, so they remain unowned.
            return checked { profile.toStdLink(compact = true).takeIf(String::isNotBlank) }
                ?: checked { bean.toUniversalLink() }
        }

        private suspend fun ProxyEntity.requireBeanOrNull(): AbstractBean? = attempt { requireBean() }

        private suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        private fun ordered(profiles: List<ProxyEntity>) = profiles.sortedWith(compareBy({ it.userOrder }, { it.id }))

        /** Fingerprint of the rows behind a recovered draft, independent of the source revision. */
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
