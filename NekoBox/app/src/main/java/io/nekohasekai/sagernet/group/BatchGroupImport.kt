package io.nekohasekai.sagernet.group

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import io.nekohasekai.sagernet.GroupType
import io.nekohasekai.sagernet.database.ProfileBulkImport
import io.nekohasekai.sagernet.database.ProxyEntity
import io.nekohasekai.sagernet.database.ProxyGroup
import io.nekohasekai.sagernet.database.SagerDatabase
import io.nekohasekai.sagernet.database.SubscriptionBean
import io.nekohasekai.sagernet.fmt.AbstractBean
import io.nekohasekai.sagernet.ktx.SubscriptionFoundException
import io.nekohasekai.sagernet.ktx.app
import io.nekohasekai.sagernet.ktx.applyDefaultValues
import io.nekohasekai.sagernet.template.BuiltInTemplates
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipInputStream

internal object BatchGroupImport {
    const val MAX_GROUPS = 64
    private const val MAX_URL_LENGTH = 4096
    private const val MAX_FILE_BYTES = SubscriptionConfigFileStore.MAX_CONFIG_BYTES
    private const val MAX_BATCH_BYTES = 32 * 1024 * 1024
    private const val MAX_ZIP_ENTRY_BYTES = 2 * 1024 * 1024
    private const val MAX_ZIP_BYTES = 16 * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 256
    private const val MAX_BATCH_NODES = 20_000

    enum class Problem { INVALID_URL, UNREADABLE_FILE, INVALID_FILE, NO_NODES, SIZE_LIMIT }

    /** Index is one-based; avoid including credential-bearing URLs, paths, or parser output. */
    class InvalidInput(val index: Int, val problem: Problem) : IllegalArgumentException("$problem ($index)")

    internal data class LocalFile(val name: String?, val bytes: ByteArray)

    private data class Draft(
        val group: ProxyGroup,
        val nodes: List<AbstractBean> = emptyList(),
        val source: String? = null,
    )

    /** Returns committed groups in input order; no notification, scheduling or network refresh. */
    suspend fun create(template: ProxyGroup, links: List<String>, files: List<Uri>): List<ProxyGroup> = create(
        template, links, files, SagerDatabase.instance,
        readFile = { uri, limit -> readLocalFile(app.contentResolver, uri, limit) },
        formatNodes = { BuiltInTemplates.formatImported(app, it) },
        saveSource = { id, text, ids -> SubscriptionConfigStore.save(id, text, SubscriptionConfigStore.IMPORT_USER_AGENT, ids) },
        removeSource = { id ->
            SubscriptionConfigStore.delete(id)
            check(!SubscriptionConfigStore.hasSourceFiles(id)) { "Unable to clean up an imported source" }
        },
    )

    /** Separates actual Room transaction from document and private storage I/O for testing. */
    internal suspend fun create(
        template: ProxyGroup,
        links: List<String>,
        files: List<Uri>,
        db: SagerDatabase,
        readFile: suspend (Uri, Int) -> LocalFile,
        formatNodes: (List<AbstractBean>) -> Unit,
        saveSource: (Long, String, List<Long>) -> Unit,
        removeSource: (Long) -> Unit,
    ): List<ProxyGroup> = withContext(Dispatchers.IO) {
        require(links.isEmpty() != files.isEmpty()) { "Choose one nonempty batch source" }
        require(links.size <= MAX_GROUPS && files.size <= MAX_GROUPS) { "Too many groups in one batch" }
        val job = currentCoroutineContext()
        var remainingBytes = MAX_BATCH_BYTES
        var remainingNodes = MAX_BATCH_NODES
        val drafts = if (links.isNotEmpty()) links.mapIndexed { index, raw ->
            job.ensureActive()
            val link = raw.trim()
            if (!validUrl(link)) throw InvalidInput(index + 1, Problem.INVALID_URL)
            Draft(template.newGroup(
                GroupType.SUBSCRIPTION, groupName(template.name, SubscriptionNames.fromUrl(link), index + 1),
            ).apply { subscription = template.subscription.settingsFor(link) })
        } else files.mapIndexed { index, uri ->
            job.ensureActive()
            val item = index + 1
            val limit = minOf(remainingBytes, MAX_FILE_BYTES)
            val file = try {
                readFile(uri, limit)
            } catch (e: CancellationException) {
                throw e
            } catch (_: InputLimit) {
                throw InvalidInput(item, Problem.SIZE_LIMIT)
            } catch (_: Exception) {
                job.ensureActive()
                throw InvalidInput(item, Problem.UNREADABLE_FILE)
            }
            val group = template.newGroup(GroupType.BASIC,
                groupName(template.name, SubscriptionNames.fromLocalFile(file.name) ?: "$item", item))
            try {
                if (file.bytes.size > limit) throw InputLimit()
                remainingBytes -= file.bytes.size
                val (nodes, sidebands, source, expandedBytes) = parseFile(file, remainingBytes, remainingNodes)
                if (nodes.isEmpty()) throw InvalidInput(item, Problem.NO_NODES)
                remainingBytes -= expandedBytes
                remainingNodes -= nodes.size
                formatNodes(nodes)
                // These are new groups: there are no previous snapshots or inherited sidebands to merge.
                group.importedDnsYaml = GroupYamlSidebands.serialize(sidebands.dns)
                group.importedHostsYaml = GroupYamlSidebands.serialize(sidebands.hosts)
                val hosts = if (group.rewriteHosts) {
                    group.hostsOverride?.let(GroupHosts::parseHosts) ?: sidebands.hostsProjection(forRuntime = true)
                } else emptyMap()
                for (node in nodes) {
                    job.ensureActive()
                    if (hosts.isNotEmpty()) GroupHostMapping.rewrite(node, hosts, true)
                    node.applyDefaultValues()
                }
                Draft(group, nodes, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: InvalidInput) {
                throw e
            } catch (_: InputLimit) {
                throw InvalidInput(item, Problem.SIZE_LIMIT)
            } catch (_: Exception) {
                job.ensureActive()
                throw InvalidInput(item, Problem.INVALID_FILE)
            }
        }
        job.ensureActive()
        commit(db, drafts, saveSource, removeSource) { job.ensureActive() }
    }

    private fun commit(
        db: SagerDatabase,
        drafts: List<Draft>,
        saveSource: (Long, String, List<Long>) -> Unit,
        removeSource: (Long) -> Unit,
        checkpoint: () -> Unit,
    ): List<ProxyGroup> {
        val written = mutableListOf<Long>()
        fun cleanup(failure: Throwable) {
            val iterator = written.listIterator(written.size)
            while (iterator.hasPrevious()) {
                try {
                    removeSource(iterator.previous())
                    iterator.remove()
                } catch (cleanupFailure: Exception) {
                    if (failure !== cleanupFailure) failure.addSuppressed(cleanupFailure)
                }
            }
        }
        val groups = db.groupDao()
        val profiles = db.proxyDao()
        try {
            db.runInTransaction {
                try {
                    var order = groups.nextOrder() ?: 1L
                    for ((group, nodes, source) in drafts) {
                        checkpoint()
                        group.userOrder = order++
                        group.id = groups.createGroup(group.applyDefaultValues())
                        val ids = ArrayList<Long>(nodes.size)
                        for (start in nodes.indices step ProfileBulkImport.BATCH_SIZE) {
                            checkpoint()
                            val end = minOf(start + ProfileBulkImport.BATCH_SIZE, nodes.size)
                            val rows = (start until end).map { index ->
                                ProxyEntity(groupId = group.id, userOrder = index + 1L).putBean(nodes[index])
                            }
                            ids.addAll(profiles.insertAndGetIds(rows))
                        }
                        if (source != null) {
                            checkpoint()
                            // Record before saving, including failures after an atomic rename.
                            written.add(group.id)
                            saveSource(group.id, source, ids)
                        }
                    }
                    checkpoint()
                } catch (failure: Throwable) {
                    // Clean up while the transaction still owns the new group IDs.
                    cleanup(failure)
                    throw failure
                }
            }
        } catch (failure: Throwable) {
            // Also covers a database failure finishing the transaction itself.
            cleanup(failure)
            throw failure
        }
        return drafts.map { it.group }
    }

    private fun validUrl(link: String): Boolean {
        if (link.length > MAX_URL_LENGTH || link.any { it.isWhitespace() || it.isISOControl() || it == '\\' } ||
            !(link.startsWith("https://", true) || link.startsWith("http://", true))
        ) return false
        val uri = try {
            URI(link)
        } catch (_: URISyntaxException) {
            return false
        }
        return !uri.rawAuthority.isNullOrEmpty() && link.toHttpUrlOrNull() != null
    }

    private fun groupName(prefix: String?, hint: String?, index: Int): String? =
        SubscriptionNames.explicitTitle(prefix)?.trim()?.let { "$it · ${hint ?: index}" } ?: hint

    private fun ProxyGroup.newGroup(type: Int, name: String?) = copy(
        id = 0L, userOrder = 0L, ungrouped = false, name = name, type = type,
        subscription = null, importedDnsYaml = null, importedHostsYaml = null,
    )

    private fun SubscriptionBean?.settingsFor(url: String) = SubscriptionBean().apply {
        link = url
        val template = this@settingsFor ?: return@apply
        type = template.type
        forceResolve = template.forceResolve
        deduplication = template.deduplication
        updateWhenConnectedOnly = template.updateWhenConnectedOnly
        customUserAgent = template.customUserAgent
        userAgentPresetMask = template.userAgentPresetMask
        autoUpdate = template.autoUpdate
        autoUpdateDelay = template.autoUpdateDelay
        nodeDns = template.nodeDns
        autoAdoptNodeDns = template.autoAdoptNodeDns
        legacyFilterMode = template.legacyFilterMode
        legacyFilterRegex = template.legacyFilterRegex
    }

    private data class ParsedFile(
        val nodes: List<AbstractBean>,
        val sidebands: GroupYamlSidebands,
        val source: String?,
        val expandedBytes: Int = 0,
    )

    private suspend fun parseFile(file: LocalFile, expansionLimit: Int, nodeLimit: Int): ParsedFile {
        val job = currentCoroutineContext()
        val nodes = mutableListOf<AbstractBean>()
        var sidebands = GroupYamlSidebands.Empty
        suspend fun parse(text: String, name: String) {
            job.ensureActive()
            val found = try {
                RawUpdater.parseRaw(text, name).orEmpty()
            } catch (_: SubscriptionFoundException) {
                // A subscription pointer is not a local node document. Never dereference it here.
                throw IOException("Expected a local node document")
            }
            job.ensureActive()
            if (found.size > nodeLimit - nodes.size) throw InputLimit()
            if (found.isNotEmpty()) {
                nodes.addAll(found)
                sidebands = sidebands.merged(GroupYamlSidebands.read(text))
            }
        }
        val isZip = file.name?.endsWith(".zip", ignoreCase = true) == true ||
            file.bytes.let { it.size >= 4 && it[0] == 0x50.toByte() && it[1] == 0x4b.toByte() &&
                (it[2] == 3.toByte() && it[3] == 4.toByte() || it[2] == 5.toByte() && it[3] == 6.toByte()) }
        if (!isZip) {
            val text = file.bytes.decodeToString(throwOnInvalidSequence = true)
            parse(text, file.name.orEmpty())
            return ParsedFile(nodes, sidebands, text)
        }
        var total = 0
        val maxExpanded = minOf(expansionLimit, MAX_ZIP_BYTES)
        ZipInputStream(file.bytes.inputStream()).use { zip ->
            var entries = 0
            while (true) {
                job.ensureActive()
                val entry = zip.nextEntry ?: break
                if (++entries > MAX_ZIP_ENTRIES) throw InputLimit()
                // Bound even directory records because getNextEntry would otherwise drain them.
                val bytes = readBoundedBytes(zip, minOf(maxExpanded - total, MAX_ZIP_ENTRY_BYTES)) { job.ensureActive() }
                total += bytes.size
                if (!entry.isDirectory) parse(bytes.decodeToString(throwOnInvalidSequence = true), entry.name)
            }
        }
        // An archive may contain multiple independent configurations: as in single-file import,
        // there is no single editable source for the whole archive. Retain sidebands and nodes.
        return ParsedFile(nodes, sidebands, null, total)
    }

    private suspend fun readLocalFile(resolver: ContentResolver, uri: Uri, limit: Int): LocalFile =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val ownedStream = AtomicReference<InputStream?>()
            continuation.invokeOnCancellation {
                runCatching { signal.cancel() }
                runCatching { ownedStream.getAndSet(null)?.close() }
            }
            continuation.resumeWith(runCatching {
                val checkpoint = { continuation.context.ensureActive() }
                checkpoint()
                require(uri.scheme == ContentResolver.SCHEME_CONTENT) { "Expected a document URI" }
                val name = try {
                    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
                    }
                } catch (_: UnsupportedOperationException) {
                    null // A readable stream does not require display-name metadata.
                }
                checkpoint()
                val descriptor = resolver.openAssetFileDescriptor(uri, "r", signal)
                    ?: throw IOException("Cannot open document")
                val stream = try {
                    descriptor.createInputStream()
                } catch (failure: Throwable) {
                    runCatching { descriptor.close() }
                    throw failure
                }
                ownedStream.set(stream)
                try {
                    LocalFile(name, readBoundedBytes(stream, limit, checkpoint))
                } finally {
                    ownedStream.getAndSet(null)?.close()
                }
            })
        }

    private class InputLimit : IOException()

    internal fun readBoundedBytes(input: InputStream, limit: Int, checkpoint: () -> Unit): ByteArray {
        val output = ByteArrayOutputStream(minOf(limit, DEFAULT_BUFFER_SIZE))
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (true) {
            checkpoint()
            val count = input.read(buffer, 0, minOf(buffer.size, limit - output.size() + 1))
            checkpoint()
            if (count < 0) return output.toByteArray()
            if (count == 0) throw IOException("Document stream made no progress")
            if (count > limit - output.size()) throw InputLimit()
            output.write(buffer, 0, count)
        }
    }
}
