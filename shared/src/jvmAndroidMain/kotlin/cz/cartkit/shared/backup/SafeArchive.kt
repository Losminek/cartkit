package cz.cartkit.shared.backup

import java.io.*
import cz.cartkit.shared.crypto.sha256
import java.util.zip.*

fun File.sha256(): String = inputStream().use { sha256(it).toHexString() }

internal fun InputStream.copyLimited(out: OutputStream, limit: Long): Long {
    var total = 0L
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer)
        if (n < 0) return total
        total += n
        verify(total <= limit, ImportIssue.LIMIT)
        out.write(buffer, 0, n)
    }
}

private data class Entry(val name: String, val size: Long, val compressed: Long)
private fun RandomAccessFile.u16() = readUnsignedByte() or (readUnsignedByte() shl 8)
private fun RandomAccessFile.u32() = u16().toLong() or (u16().toLong() shl 16)

/** Check the directory before ZipInputStream can interpret encrypted data as another format.
 * ZIP64 and split archives exceed the supported profile. Names are ASCII application keys. */
internal data class ArchiveLimits(val input: Long = ImportLimits.INPUT, val entries: Int = ImportLimits.ENTRIES,
    val entry: Int = ImportLimits.ENTRY, val total: Long = ImportLimits.TOTAL, val text: Int = ImportLimits.TEXT)

private fun directory(file: File, limits: ArchiveLimits, allowed: (String) -> Boolean): Map<String, Entry> = RandomAccessFile(file, "r").use { f ->
    val length = f.length()
    verify(length in 22..limits.input, ImportIssue.LIMIT)
    var end = length - 22
    while (end >= maxOf(0, length - 65557)) {
        f.seek(end)
        if (f.u32() == 0x06054b50L) {
            f.seek(end + 20)
            if (end + 22 + f.u16() == length) break
        }
        end--
    }
    verify(end >= maxOf(0, length - 65557))
    f.seek(end + 4)
    verify(f.u16() == 0 && f.u16() == 0)
    val entries = f.u16()
    verify(f.u16() == entries && entries in 1..limits.entries, ImportIssue.LIMIT)
    val directorySize = f.u32()
    val start = f.u32()
    verify(start + directorySize == end)
    f.seek(start)
    val records = mutableMapOf<String, Entry>()
    repeat(entries) {
        val header = f.filePointer
        verify(f.u32() == 0x02014b50L)
        f.seek(header + 8)
        val flags = f.u16()
        verify(flags and 1 == 0, ImportIssue.ENCRYPTED)
        f.seek(header + 20)
        val compressed = f.u32()
        val size = f.u32()
        val nameSize = f.u16()
        val extra = f.u16()
        val comment = f.u16()
        verify(nameSize in 1..ImportLimits.NAME, ImportIssue.PATH)
        f.seek(header + 42)
        val offset = f.u32()
        val bytes = ByteArray(nameSize).also(f::readFully)
        val name = bytes.toString(Charsets.US_ASCII)
        verify(bytes.all { it.toInt() in 32..126 } && allowed(name) && name !in records, ImportIssue.PATH)
        val next = f.filePointer + extra + comment
        verify(next <= end && offset < start)
        f.seek(offset)
        verify(f.u32() == 0x04034b50L)
        f.seek(offset + 6)
        verify(f.u16() and 1 == 0, ImportIssue.ENCRYPTED)
        records[name] = Entry(name, size, compressed)
        f.seek(next)
    }
    verify(f.filePointer == end)
    records
}

internal fun unpack(file: File, scratch: File, limits: ArchiveLimits = ArchiveLimits(), allowed: (String) -> Boolean): Map<String, File> {
    val entries = directory(file, limits, allowed)
    val result = mutableMapOf<String, File>()
    var total = 0L
    ZipInputStream(file.inputStream().buffered()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val record = entries[entry.name] ?: throw ImportFailure(ImportIssue.PATH)
            verify(entry.name !in result && !entry.isDirectory, ImportIssue.PATH)
            val limit = if (entry.name.endsWith(".json") || entry.name.endsWith(".csv")) limits.text else limits.entry
            val output = File.createTempFile("entry-", ".tmp", scratch)
            val size = output.outputStream().use { zip.copyLimited(it, minOf(limit.toLong(), limits.total - total)) }
            total += size
            verify(size == record.size && entry.compressedSize == record.compressed)
            verify(size <= entry.compressedSize * ImportLimits.RATIO, ImportIssue.LIMIT)
            result[entry.name] = output
        }
    }
    verify(result.keys == entries.keys)
    return result
}

/** STORED keeps our own archives within the per-entry compression ratio even for repetitive JSON. */
internal fun writeArchive(output: File, entries: Map<String, File>) =
    writeArchive(output, entries.asSequence().map { it.toPair() })

internal fun writeArchive(output: File, entries: Sequence<Pair<String, File>>) {
    var zipBytes = 22L // End of central directory for a classic ZIP without a comment.
    var count = 0
    ZipOutputStream(output.outputStream().buffered()).use { zip ->
        for ((key, file) in entries) {
            val byteCount = file.length()
            val limit = if (key.endsWith(".json") || key.endsWith(".csv")) ImportLimits.TEXT else ImportLimits.ENTRY
            // Each stored entry has a local and central header, both containing the UTF-8 name.
            zipBytes += byteCount + 30 + 46 + 2 * key.encodeToByteArray().size
            if (++count > ImportLimits.ENTRIES) throw ExportFailure(ExportIssue.ENTRY_COUNT)
            if (byteCount > limit) throw ExportFailure(
                if (limit == ImportLimits.TEXT) ExportIssue.DATA_SIZE else ExportIssue.PHOTO_SIZE)
            if (zipBytes > ImportLimits.INPUT) throw ExportFailure(ExportIssue.ARCHIVE_SIZE)
            val checksum = CRC32()
            file.inputStream().use { CheckedInputStream(it, checksum).copyTo(DiscardOutput) }
            val entry = ZipEntry(key).apply {
                method = ZipEntry.STORED
                size = byteCount
                compressedSize = byteCount
                this.crc = checksum.value
            }
            zip.putNextEntry(entry)
            file.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
    if (output.length() > ImportLimits.INPUT) throw ExportFailure(ExportIssue.ARCHIVE_SIZE)
}

private object DiscardOutput : OutputStream() {
    override fun write(b: Int) = Unit
    override fun write(b: ByteArray, off: Int, len: Int) = Unit
}

internal fun File.strictText(): String {
    verify(length() <= ImportLimits.TEXT, ImportIssue.LIMIT)
    return readBytes().decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
}

internal fun File.jsonText(): String {
    val text = strictText()
    var quoted = false
    var escaped = false
    var depth = 0
    var keyStart = 0
    var key = ""
    var limit = Int.MAX_VALUE
    var separators = 0
    for ((index, c) in text.withIndex()) {
        if (quoted) {
            if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') {
                quoted = false
                if (depth == 1) {
                    // Field names can contain JSON escapes. Recognize them before allocating arrays/maps.
                    key = if (index - keyStart <= 64)
                        kotlinx.serialization.json.Json.decodeFromString<String>(text.substring(keyStart, index + 1)) else ""
                }
            }
        } else when (c) {
            '"' -> { quoted = true; keyStart = index }
            '[', '{' -> {
                if (depth == 1) {
                    limit = when (key) {
                        "cards", "stores", "lists", "chainBranches", "reminders", "watchTerms" -> ImportLimits.ENTITIES
                        "items" -> ImportLimits.ITEMS
                        "sha256" -> ImportLimits.ENTRIES
                        else -> Int.MAX_VALUE
                    }
                    separators = 0
                }
                verify(++depth <= ImportLimits.DEPTH, ImportIssue.LIMIT)
            }
            ',' -> if (depth == 2) verify(++separators < limit, ImportIssue.LIMIT)
            ']', '}' -> verify(--depth >= 0)
        }
    }
    verify(!quoted && depth == 0)
    return text
}
