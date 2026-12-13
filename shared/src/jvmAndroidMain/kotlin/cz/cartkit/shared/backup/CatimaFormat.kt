package cz.cartkit.shared.backup

import cz.cartkit.shared.card.*
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.chain.*
import cz.cartkit.shared.model.*
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.*
import kotlin.time.Clock
import kotlin.uuid.Uuid

private val sideKey = Regex("""card_([0-9]{1,19})_(front|back|icon)\.png""")

internal fun catimaMillis(value: String): Long? {
    if (value.isBlank()) return null
    val time = value.toLong()
    return if (time in -99_999_999_999L..99_999_999_999L) time * 1000 else time
}

class CatimaFormat(private val images: TransferImages, private val clock: Clock,
    private val zone: ZoneId) : BackupFormat<File, ImportedData> {

    override fun read(input: File, scratch: File, local: DataSnapshot): ImportedData = readInput {
        val zip = input.inputStream().use { it.read() == 80 && it.read() == 75 }
        val entries = if (zip) unpack(input, scratch) { it == "catima.csv" || sideKey.matches(it) }
            else mapOf("catima.csv" to input)
        val rows = csvSections(entries.getValue("catima.csv").strictText())[2]
        val header = rows.first()
        verify(header.distinct().size == header.size && header.containsAll(listOf("_id", "store", "cardid")))
        val columns = header.withIndex().associate { it.value to it.index }
        fun List<String>.column(key: String) = columns[key]?.let(::getOrNull).orEmpty()
        val ids = mutableSetOf<String>()
        val skipped = mutableListOf<String>()
        val unreadable = mutableSetOf<String>()
        val invalidCodes = mutableListOf<String>()
        val stores = mutableMapOf<Uuid, Store>()
        val withCard = local.cards.filter { it.deletedAt == null }.mapTo(mutableSetOf()) { it.storeId }
        val preferred = preferredStores(local.stores, withCard)
        // Resolve all spellings before assigning cards, even when an alias appears first in the CSV.
        val cardRows = rows.drop(1)
        val importedNames = cardRows.asSequence().filter { row ->
            val type = row.column("barcodetype").ifBlank { "NONE" }
            BarcodeFormat.entries.any { it.name == type }
        }.map { normalizedChainName(it.column("store")) }.toSet()
        val matchingCustom = preferred.filter { it.chainId == null && normalizedChainName(it.name) in importedNames }
            .groupBy { exactChain(it.name)?.id }
        val byChain = mutableMapOf<String, Store>()
        val byName = mutableMapOf<String, Store>()
        for (store in preferred) {
            val canonical = store.chainId?.let { byChain.getOrPut(it) { store } } ?: store
            byName.putIfAbsent(searchKey(store.name.trim()), canonical)
        }
        val cards = mutableListOf<Card>()
        val media = mutableMapOf<String, File>()
        val converted = mutableSetOf<File>()
        var preparedBytes = 0L
        val paths = PhotoFiles(scratch)
        val now = clock.now().toEpochMilliseconds()
        for ((index, row) in cardRows.withIndex()) {
            verify(row.size <= header.size)
            fun col(key: String) = row.column(key)
            val oldId = col("_id")
            verify(oldId.matches(Regex("[0-9]{1,19}")) && ids.add(oldId))
            val type = col("barcodetype").ifBlank { "NONE" }
            val format = BarcodeFormat.entries.find { it.name == type }
            if (format == null) { skipped += oldId + " (" + type.take(48) + ")"; continue }
            if (!format.writable && format != BarcodeFormat.NONE) unreadable += type
            val name = col("store").trim()
            val number = col("cardid")
            verify(name.length <= FieldLimits.NAME && FieldLimits.cardFields(number, col("barcodeid"),
                col("note"), col("barcodeencoding"), null), ImportIssue.LIMIT)
            verify(name.isNotEmpty() && number.isNotEmpty())
            val value = completeCatimaCheckDigit(format, col("barcodeid").ifEmpty { number })
            val encoding = col("barcodeencoding").ifBlank { null }
            if (format.writable && barcodeEditError(null, format, value, encoding) != null) invalidCodes += "$oldId ($type)"
            val key = searchKey(name)
            val chain = exactChain(name)
            val existing = if (chain == null) byName[key] else byChain[chain.id]
                ?: matchingCustom[chain.id]?.singleOrNull()?.let { custom ->
                    custom.identifyChain(chain.id, now) ?: throw ImportFailure(ImportIssue.SYNC_RANGE)
                }
            val store = existing ?: Store(id = Uuid.random(), createdAt = now, updatedAt = now, deletedAt = null, rev = 1,
                    name = name, chainId = chain?.id, colorArgb = col("headercolor").takeIf { it.isNotBlank() }?.let {
                        it.toInt().toLong() and 0xffffffffL
                    } ?: chain?.color ?: DEFAULT_CUSTOM_STORE_COLOR, position = 0, favorite = false, latitude = null, longitude = null)
            if (chain != null) byChain[chain.id] = store else byName[key] = store
            stores[store.id] = store
            val id = Uuid.random()
            fun photo(side: String, slot: PhotoSlot): String? {
                val file = entries["card_" + oldId + "_" + side + ".png"] ?: return null
                verify(imageType(file) == RasterType.PNG, ImportIssue.IMAGE)
                val path = paths.newPath(PhotoGroup.CARD, id, slot)
                val large = File.createTempFile("photo-", ".jpg", scratch)
                val small = File.createTempFile("thumb-", ".jpg", scratch)
                images.prepare(file, large, small)
                converted += file
                preparedBytes += large.length() + small.length()
                verify(large.length() <= ImportLimits.ENTRY && small.length() <= ImportLimits.ENTRY &&
                    preparedBytes <= ImportLimits.TOTAL, ImportIssue.LIMIT)
                media[path] = large
                media[path.removeSuffix(".jpg") + "-thumb.jpg"] = small
                return path
            }
            catimaMillis(col("validfrom"))
            val expiry = catimaMillis(col("expiry"))?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate().toString() }
            verify(expiry == null || expiry.length == 10)
            val custom = photo("icon", PhotoSlot.CUSTOM)
            cards += Card(id = id, createdAt = now, updatedAt = now, rev = 1, deletedAt = null,
                storeId = store.id, number = number, barcodeValue = value,
                barcodeFormat = format.name, barcodeEncoding = encoding,
                note = col("note").ifEmpty { null }, validUntil = expiry, lastUsedAt = catimaMillis(col("lastused")),
                favorite = col("starstatus") == "1", position = index.toLong(), frontPhotoPath = photo("front", PhotoSlot.FRONT),
                backPhotoPath = photo("back", PhotoSlot.BACK), tileStyle = if (custom == null) "AUTO" else "CUSTOM",
                customImagePath = custom, customerNumber = null)
        }
        entries.forEach { (name, file) ->
            if (name != "catima.csv") {
                val oldId = sideKey.matchEntire(name)?.groupValues?.get(1) ?: throw ImportFailure(ImportIssue.PATH)
                verify(oldId in ids, ImportIssue.PATH)
                if (file !in converted) {
                    verify(imageType(file) == RasterType.PNG, ImportIssue.IMAGE)
                    images.inspect(file, Int.MAX_VALUE)
                }
            }
        }
        ImportedData(DataSnapshot(stores.values.toList(), cards).also { it.validate(clock.now().toEpochMilliseconds()) }, media, skipped, unreadable, invalidCodes)
    }

    override fun export(snapshot: DataSnapshot, root: File, scratch: File, output: File, appVersion: String): Int {
        val stores = snapshot.stores.associateBy { it.id }
        val cards = snapshot.cards.filter { it.deletedAt == null }
        val count = cards.sumOf { listOfNotNull(it.frontPhotoPath, it.backPhotoPath, it.customImagePath).size }
        verify(count + 1 <= ImportLimits.ENTRIES, ImportIssue.LIMIT)
        val work = Files.createTempDirectory(scratch.toPath(), "catima-").toFile()
        try {
            val csv = work.resolve("catima.csv")
            var csvBytes = 0
            csv.outputStream().buffered().use { out ->
                fun write(text: String) {
                    val bytes = text.encodeToByteArray()
                    csvBytes += bytes.size
                    verify(csvBytes <= ImportLimits.TEXT, ImportIssue.LIMIT)
                    out.write(bytes)
                }
                write("2\r\n\r\n_id\r\n\r\n")
                write(csvRow(cardColumns))
                cards.forEachIndexed { index, c ->
                    val store = stores.getValue(c.storeId)
                    val expiry = c.validUntil?.let { LocalDate.parse(it).atStartOfDay(zone).toInstant().toEpochMilli().toString() }
                    write(csvRow(listOf((index + 1).toString(), store.name, c.note.orEmpty(), "", expiry.orEmpty(), "0", "",
                        c.number, c.barcodeValue.takeUnless { it == c.number }.orEmpty(), c.barcodeFormat.takeUnless { it == "NONE" }.orEmpty(),
                        c.barcodeEncoding.orEmpty(), store.colorArgb.toInt().toString(), if (c.favorite) "1" else "0",
                        c.lastUsedAt?.let { Instant.ofEpochMilli(it).epochSecond.toString() }.orEmpty(), "0")))
                }
                write("\r\ncardId,groupId\r\n")
            }
            val archive = work.resolve("export.zip")
            writeArchive(archive, sequence {
                yield("catima.csv" to csv)
                val png = work.resolve("photo.png")
                val paths = PhotoFiles(root)
                cards.forEachIndexed { index, card ->
                    for ((side, path) in listOf("front" to card.frontPhotoPath, "back" to card.backPhotoPath, "icon" to card.customImagePath)) {
                        if (path == null) continue
                        images.png(paths.resolve(PhotoGroup.CARD, card.id, path), png)
                        yield("card_${index + 1}_$side.png" to png)
                    }
                }
            })
            Files.move(archive.toPath(), output.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return 0
        } finally { work.deleteRecursively() }
    }
}
