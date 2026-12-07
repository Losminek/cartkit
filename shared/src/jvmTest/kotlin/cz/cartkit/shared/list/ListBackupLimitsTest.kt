package cz.cartkit.shared.list

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.card.*
import cz.cartkit.shared.model.ListItem
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListBackupLimitsTest : ListDb() {
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var work: File
    private lateinit var row: ListItem
    private val format get() = NativeZipFormat(TestImages, clock)
    @BeforeMethod fun openWork() {
        dir = Files.createTempDirectory("list-limits-").toFile()
        root = dir.resolve("live").apply { mkdir() }
        work = dir.resolve("scratch").apply { mkdir() }
        row = repo.createListItem(list.id, "Mléko polotučné") { it.copy(quantity = "1.5", unit = "l", category = "Mléčné") }
    }
    @AfterMethod fun closeWork() { dir.deleteRecursively() }

    private fun photo(): ListItem {
        val id = Uuid.random()
        val path = PhotoFiles(root).newPath(PhotoGroup.ITEM, id, PhotoSlot.ITEM)
        return row.copy(id = id).withPhoto(ItemPhoto(path, path.removeSuffix(".jpg") + "-thumb.jpg",
            "ab".repeat(32), PhotoSource.CAMERA))
    }

    private fun photos(count: Int, large: Boolean = false): List<ListItem> {
        val jpeg = dir.resolve("sample.jpg").also { TestImages.image(it, "jpg") }
        val main = dir.resolve("main.jpg")
        val bytes = jpeg.readBytes()
        main.outputStream().buffered().use { out ->
            out.write(bytes, 0, 2)
            if (large) {
                // Legal JPEG comments fill the main image exactly to the accepted entry limit.
                val padding = ByteArray(60_000)
                var left = ImportLimits.ENTRY - bytes.size
                while (left > 0) {
                    val size = minOf(left, padding.size + 4)
                    out.write(byteArrayOf(0xff.toByte(), 0xfe.toByte(), ((size - 2) shr 8).toByte(), (size - 2).toByte()))
                    out.write(padding, 0, size - 4)
                    left -= size
                }
            }
            out.write(bytes, 2, bytes.size - 2)
        }
        val hash = main.sha256()
        return List(count) {
            val item = photo().copy(photoSha256 = hash)
            val path = root.resolve(requireNotNull(item.photoPath))
            path.parentFile.mkdirs()
            main.copyTo(path)
            jpeg.copyTo(root.resolve(requireNotNull(item.thumbnailPath)))
            item
        }
    }

    private fun exportFails(reason: ExportIssue, snapshot: DataSnapshot) {
        val output = dir.resolve("archive.zip")
        val failure = assertFailsWith<ExportFailure> { format.export(snapshot, root, work, output, "test", false) }
        assertEquals(reason, failure.reason)
        assertTrue(work.listFiles()!!.isEmpty())
        assertFalse(output.exists())
    }

    @Test fun exportEntityLimit() = exportFails(ExportIssue.ENTITY_COUNT,
        repo.snapshot().copy(lists = List(5001) { list.copy(id = Uuid.random()) }))

    @Test fun exportEntryCount() = exportFails(ExportIssue.ENTRY_COUNT,
        repo.snapshot().copy(items = photos(1000)))

    @Test fun exportPhotoSize() {
        val store = repo.createStore("Obchod", 42)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val path = PhotoFiles(root).newPath(PhotoGroup.CARD, card.id, PhotoSlot.FRONT)
        val file = root.resolve(path)
        file.parentFile.mkdirs()
        RandomAccessFile(file, "rw").use { it.setLength(ImportLimits.ENTRY + 1L) }
        TestImages.image(PhotoFiles(root).thumbnail(file), "jpg")
        val output = dir.resolve("archive.zip")
        val data = repo.snapshot().copy(cards = listOf(card.copy(frontPhotoPath = path)))
        assertEquals(1, format.export(data, root, work, output, "test", false))
        val restored = format.read(output, work)
        assertEquals(card, restored.snapshot.cards.single())
        assertTrue(restored.files.isEmpty())
    }

    @Test fun exportAggregateSize() = exportFails(ExportIssue.ARCHIVE_SIZE,
        repo.snapshot().copy(items = photos(10, large = true)))

    @Test fun oversizedItemPhotoIsOmitted() {
        val items = photos(1)
        RandomAccessFile(root.resolve(requireNotNull(items.single().photoPath)), "rw").use {
            it.setLength(ImportLimits.ENTRY + 1L)
        }
        assertOneOmission(items)
    }

    @Test fun invalidPairDoesNotConsumeEntryCount() {
        val items = photos(1000)
        root.resolve(requireNotNull(items.last().thumbnailPath)).writeText("broken")
        assertOneOmission(items)
    }

    @Test fun invalidPairDoesNotConsumeAggregateSize() {
        val items = photos(10, large = true)
        root.resolve(requireNotNull(items.last().thumbnailPath)).writeText("broken")
        assertOneOmission(items)
    }

    private fun assertOneOmission(items: List<ListItem>) {
        val zip = dir.resolve("archive.zip")
        val snapshot = repo.snapshot().copy(items = items)
        assertEquals(1, format.export(snapshot, root, work, zip, "test", false))
        val read = format.read(zip, work)
        assertEquals(snapshot.copy(items = items.dropLast(1) + items.last().withPhoto(null)), read.snapshot)
        assertEquals(2 * (items.size - 1), read.files.size)
    }

    @Test fun exportMissingPhoto() = exportFails(ExportIssue.MISSING_ITEM_PHOTO,
        repo.snapshot().copy(items = listOf(photo())))

    @Test fun exportJsonSize() = exportFails(ExportIssue.DATA_SIZE,
        repo.snapshot().copy(items = List(1500) { row.copy(id = Uuid.random(), note = "x".repeat(4096)) }))

    @DataProvider(name = "badDates") fun dates() = arrayOf(arrayOf("2026-13-40"), arrayOf("2026-2-5"))
    @Test(dataProvider = "badDates") fun validateRejectsIncorrectDates(date: String) {
        val before = repo.snapshot()
        val badList = list.copy(kind = ListKind.DAY, date = date)
        assertFailsWith<ImportFailure> { before.copy(lists = listOf(badList)).validate() }
        assertFailsWith<IllegalArgumentException> { repo.createShoppingList("Den", ListKind.DAY, date = date) }
        assertEquals(before, repo.snapshot())
    }

    @Test fun importRejectsBlankText() {
        val before = repo.snapshot()
        assertFailsWith<ImportFailure> { repo.preview(before.copy(items = listOf(row.copy(text = "  "))), true) }
        assertEquals(before, repo.snapshot())
    }

    @DataProvider(name = "counts") fun counts() = arrayOf(arrayOf<Any>("lists", 5001), arrayOf<Any>("items", 20001))
    @Test(dataProvider = "counts") fun countLimitsBeforeDecodingAndDuringValidation(key: String, count: Int) {
        val before = repo.snapshot()
        val oversize = if (key == "lists") before.copy(lists = List(count) { list }) else before.copy(items = List(count) { row })
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> { oversize.validate() }.issue)
        val json = work.resolve("short.json")
        json.writeText("{\"" + key + "\":[" + List(count) { "{}" }.joinToString(",") + "]}")
        assertEquals(ImportIssue.LIMIT, assertFailsWith<ImportFailure> { json.jsonText() }.issue)
        assertEquals(before, repo.snapshot())
    }

    @Test fun measuresFiveThousandItemsInV1Json() {
        val snapshot = repo.snapshot().copy(items = List(5000) { row.copy(id = Uuid.random(), position = it.toLong()) })
        val data = snapshot.encode()
        assertEquals(data, buildString { snapshot.writeJson { append(it) } })
        val bytes = data.encodeToByteArray().size
        assertEquals(2_429_131, bytes)
        assertEquals(10_791, (ImportLimits.TEXT / (bytes / 5000.0)).toInt())
    }
}
