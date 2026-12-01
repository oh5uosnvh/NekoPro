package io.nekohasekai.sagernet.backup

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** The pre26 wire format: version-1 JSON, optionally a ZIP containing one JSON file. */
object BackupArchive {
    const val MAX_BYTES = 32 * 1024 * 1024

    fun readLimited(input: InputStream, limit: Int = MAX_BYTES): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= limit) { "Backup exceeds size limit" }
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): String {
        require(bytes.isNotEmpty() && bytes.size <= MAX_BYTES) { "Empty or oversized backup" }
        val json = if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4b.toByte()) {
            ZipInputStream(bytes.inputStream()).use { zip ->
                val entry = requireNotNull(zip.nextEntry) { "Empty ZIP" }
                require(!entry.isDirectory && entry.name.endsWith(".json", true)) { "ZIP must contain one JSON file" }
                val body = readLimited(zip)
                zip.closeEntry() // verifies CRC, including on truncated archives
                require(zip.nextEntry == null) { "ZIP must contain exactly one JSON file" }
                body
            }
        } else bytes
        return Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(json)).toString().removePrefix("\uFEFF")
    }

    fun zip(json: String): ByteArray {
        val bytes = json.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_BYTES) { "Backup exceeds size limit" }
        return ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("nekobox_backup.json"))
                zip.write(bytes)
                zip.closeEntry()
            }
        }.toByteArray()
    }
}
