package cz.cartkit.shared.backup

import cz.cartkit.shared.card.*
import cz.cartkit.shared.chain.*
import cz.cartkit.shared.list.withPhoto
import java.io.*
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.LocalDate
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

interface TransferImages {
    /** Check pixel dimensions from the header before allocating pixels. */
    fun inspect(file: File, maxEdge: Int)
    fun prepare(source: File, image: File, thumbnail: File)
    fun png(source: File, output: File)
}

internal fun imageType(file: File): RasterType? = file.inputStream().use {
    val prefix = ByteArray(12)
    val size = it.read(prefix)
    LogoPolicy.type(prefix.copyOf(size.coerceAtLeast(0)))
}

/** Photos are copied verbatim on restore and share. Check marker boundaries, including
 * between progressive scans, before delegating pixel validation to the platform. */
fun TransferImages.inspectNativeJpeg(file: File, maxEdge: Int) {
    verify(file.length() in 2L..ImportLimits.ENTRY.toLong(), ImportIssue.IMAGE)
    val bytes = file.readBytes()
    var offset = 0
    fun next(): Int {
        verify(offset < bytes.size, ImportIssue.IMAGE)
        return bytes[offset++].toInt() and 0xff
    }
    verify(next() == 0xff && next() == 0xd8, ImportIssue.IMAGE)
    var inScan = false
    while (true) {
        if (inScan) while (offset < bytes.size && bytes[offset] != 0xff.toByte()) offset++
        verify(next() == 0xff, ImportIssue.IMAGE)
        var marker = next()
        while (marker == 0xff) marker = next()
        if (inScan && (marker == 0 || marker in 0xd0..0xd7)) continue
        verify(marker != 0xe1, ImportIssue.PHOTO_METADATA)
        if (marker == 0xd9) {
            verify(offset == bytes.size, ImportIssue.IMAGE)
            break
        }
        verify(marker !in 0xd0..0xd8 && marker != 0, ImportIssue.IMAGE)
        if (marker == 0x01) continue
        val length = (next() shl 8) or next()
        verify(length >= 2 && length - 2 <= bytes.size - offset, ImportIssue.IMAGE)
        offset += length - 2
        inScan = marker == 0xda
    }
    inspect(file, maxEdge)
}

internal val knownChains = ChainCatalog.entries.map { it.id }.toSet()
internal fun logoKey(chain: String) = "logos/$chain.png"

internal fun photoKeys(snapshot: DataSnapshot, root: File): Set<String> {
    val files = PhotoFiles(root)
    val keys = mutableSetOf<String>()
    fun add(group: PhotoGroup, id: Uuid, slot: PhotoSlot, path: String?, active: Boolean): String? {
        if (path == null) return null
        val file = try { files.resolve(group, id, path) } catch (_: IllegalArgumentException) {
            throw ImportFailure(ImportIssue.PATH)
        }
        verify(file.name.startsWith(slot.name.lowercase() + "-"), ImportIssue.PATH)
        val thumb = files.thumbnail(file).relativeTo(root.canonicalFile).invariantSeparatorsPath
        if (active) { keys.add(path); keys.add(thumb) }
        return thumb
    }
    for (card in snapshot.cards) {
        card.validUntil?.let { verify(it.length == 10 && LocalDate.parse(it).toString() == it) }
        add(PhotoGroup.CARD, card.id, PhotoSlot.FRONT, card.frontPhotoPath, card.deletedAt == null)
        add(PhotoGroup.CARD, card.id, PhotoSlot.BACK, card.backPhotoPath, card.deletedAt == null)
        add(PhotoGroup.CARD, card.id, PhotoSlot.CUSTOM, card.customImagePath, card.deletedAt == null)
    }
    for (item in snapshot.items) {
        val thumb = add(PhotoGroup.ITEM, item.id, PhotoSlot.ITEM, item.photoPath, item.deletedAt == null)
        verify(item.thumbnailPath == thumb, ImportIssue.PATH)
    }
    return keys
}

@Serializable
private data class Manifest(val format: String, val version: Int, val createdAt: Long, val appVersion: String,
    val counts: List<Int>, val sha256: Map<String, String>)
// M7 (11) v1 uses positional counts. Older four- and five-section archives keep their shape.
private fun DataSnapshot.counts() = buildList {
    addAll(listOf(stores.size, cards.size, lists.size, items.size))
    // M5 (09) Preserve the positional slots in archives containing only terms.
    if (chainBranches.isNotEmpty() || reminders.isNotEmpty() || watchTerms.isNotEmpty()) add(chainBranches.size)
    if (reminders.isNotEmpty() || watchTerms.isNotEmpty()) add(reminders.size)
    if (watchTerms.isNotEmpty()) add(watchTerms.size)
}
data class ImportedData(val snapshot: DataSnapshot, val files: Map<String, File>,
    val skipped: List<String> = emptyList(), val unreadable: Set<String> = emptySet(), val invalidCodes: List<String> = emptyList())

private val fileKey = Regex("""files/(?:cards|items)/[a-f0-9-]{36}/(?:front|back|custom|item)-[a-f0-9-]{36}(?:-thumb)?\.jpg""")
private val logoKeys = knownChains.map { "files/" + logoKey(it) }.toSet()

class NativeZipFormat(private val images: TransferImages, private val clock: Clock) : BackupFormat<File, ImportedData> {
    override fun export(snapshot: DataSnapshot, root: File, scratch: File, output: File, appVersion: String, logos: Boolean): Int {
        if (!snapshot.countsFit()) throw ExportFailure(ExportIssue.ENTITY_COUNT)
        val now = clock.now().toEpochMilliseconds()
        snapshot.validate(now)
        val retained = snapshot.redactTombstones(now)
        val contents = linkedMapOf<String, File>()
        var binaryBytes = 0L
        fun include(key: String, file: File) {
            val size = file.length()
            if (size > ImportLimits.ENTRY) throw ExportFailure(ExportIssue.PHOTO_SIZE)
            binaryBytes += size
            if (binaryBytes > ImportLimits.INPUT) throw ExportFailure(ExportIssue.ARCHIVE_SIZE)
            contents[key] = file
            if (contents.size + 2 > ImportLimits.ENTRIES) throw ExportFailure(ExportIssue.ENTRY_COUNT)
        }
        // Also validate references retained during the deleted-item grace period.
        photoKeys(retained, root)
        val photoFiles = PhotoFiles(root)
        val work = Files.createTempDirectory(scratch.toPath(), "native-").toFile()
        try {
            var omitted = 0
            fun stagePair(path: String?, hash: String? = null): String? {
                if (path == null) return null
                val mainSource = root.resolve(path)
                val thumbSource = photoFiles.thumbnail(mainSource)
                val thumbPath = thumbSource.relativeTo(root).invariantSeparatorsPath
                if (hash != null && (!mainSource.isFile || !thumbSource.isFile))
                    throw ExportFailure(ExportIssue.MISSING_ITEM_PHOTO)
                val main = work.resolve(path)
                val thumb = work.resolve(thumbPath)
                if (stageImage(mainSource, main, path, hash) && stageImage(thumbSource, thumb, thumbPath)) {
                    include("files/$path", main)
                    include("files/$thumbPath", thumb)
                    return path
                }
                Files.deleteIfExists(main.toPath())
                Files.deleteIfExists(thumb.toPath())
                omitted++
                return null
            }
            val exportData = retained.copy(
                cards = retained.cards.map { card ->
                    card.copy(frontPhotoPath = stagePair(card.frontPhotoPath), backPhotoPath = stagePair(card.backPhotoPath),
                        customImagePath = stagePair(card.customImagePath))
                },
                items = retained.items.map { item ->
                    if (item.deletedAt != null || item.photoPath == null || stagePair(item.photoPath, item.photoSha256) != null)
                        item else item.withPhoto(null)
                },
            )
            if (logos) for (chain in knownChains) {
                val key = logoKey(chain)
                val source = root.resolve(key)
                if (!source.isFile) continue
                val staged = work.resolve(key)
                if (stageImage(source, staged, key)) include("files/$key", staged) else omitted++
            }
            val data = work.resolve("data.json")
            var bytes = 0
            data.outputStream().buffered().use { out ->
                exportData.writeJson { chunk ->
                    val encoded = chunk.encodeToByteArray()
                    bytes += encoded.size
                    if (bytes > ImportLimits.TEXT) throw ExportFailure(ExportIssue.DATA_SIZE)
                    out.write(encoded)
                }
            }
            contents["data.json"] = data
            val manifest = Manifest("nakupy", 1, clock.now().toEpochMilliseconds(), appVersion, snapshot.counts(),
                contents.mapValues { it.value.sha256() })
            contents["manifest.json"] = work.resolve("manifest.json").apply { writeText(Json.encodeToString(manifest)) }
            val archive = work.resolve("export.zip")
            writeArchive(archive, contents)
            Files.move(archive.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return omitted
        } finally {
            work.deleteRecursively()
        }
    }

    private fun stageImage(source: File, target: File, key: String, expectedHash: String? = null): Boolean {
        if (!source.isFile || source.length() > ImportLimits.ENTRY) return false
        Files.createDirectories(target.toPath().parent)
        return try {
            source.inputStream().use { input ->
                target.outputStream().use { input.copyLimited(it, ImportLimits.ENTRY.toLong()) }
            }
            if (expectedHash != null && target.sha256() != expectedHash) return false
            inspectImage(target, key)
            true
        } catch (failure: ImportFailure) {
            when (failure.issue) {
                ImportIssue.LIMIT, ImportIssue.IMAGE, ImportIssue.PHOTO_METADATA -> false
                else -> throw failure
            }
        }
    }

    private fun inspectImage(file: File, key: String) {
        val logo = key.startsWith("logos/")
        val type = imageType(file)
        val edge = if (logo || key.endsWith("-thumb.jpg")) 512 else 1600
        verify(type != null && (!logo || file.length() <= LogoPolicy.MAX_BYTES), ImportIssue.IMAGE)
        if (!logo || type == RasterType.JPEG) images.inspectNativeJpeg(file, edge)
        else images.inspect(file, edge)
    }

    override fun read(input: File, scratch: File, local: DataSnapshot): ImportedData = readInput {
        val entries = unpack(input, scratch) { name ->
            name in setOf("manifest.json", "data.json") || name in logoKeys || fileKey.matches(name)
        }
        val manifest = Json.decodeFromString<Manifest>(entries["manifest.json"]?.jsonText() ?: throw ImportFailure(ImportIssue.FORMAT))
        verify(manifest.format == "nakupy" && manifest.version == 1, ImportIssue.VERSION)
        val payload = entries - "manifest.json"
        verify(manifest.sha256.keys == payload.keys && payload.all { (key, file) -> manifest.sha256[key] == file.sha256() }, ImportIssue.HASH)
        val snapshot = decodeSnapshot(payload.getValue("data.json").jsonText())
        snapshot.validate(clock.now().toEpochMilliseconds())
        verify(manifest.counts == snapshot.counts())
        val allowed = photoKeys(snapshot, scratch)
        val files = mutableMapOf<String, File>()
        for (key in allowed + knownChains.map(::logoKey)) {
            val file = payload["files/$key"]
            if (file == null) { verify(key !in allowed); continue }
            inspectImage(file, key)
            files[key] = file
        }
        verify(files.size + 1 == payload.size, ImportIssue.PATH)
        for (item in snapshot.items.filter { it.deletedAt == null }) item.photoPath?.let {
            verify(files.getValue(it).sha256() == item.photoSha256, ImportIssue.HASH)
        }
        ImportedData(snapshot, files)
    }
}

internal inline fun <T> readInput(block: () -> T): T = try { block() }
catch (e: ImportFailure) { throw e }
catch (e: java.util.concurrent.CancellationException) { throw e }
catch (_: java.util.zip.ZipException) { throw ImportFailure(ImportIssue.FORMAT) }
catch (_: EOFException) { throw ImportFailure(ImportIssue.FORMAT) }
catch (_: java.nio.charset.CharacterCodingException) { throw ImportFailure(ImportIssue.FORMAT) }
catch (_: IOException) { throw ImportFailure(ImportIssue.STORAGE) }
catch (_: Exception) { throw ImportFailure(ImportIssue.FORMAT) }
