package cz.cartkit.shared.list

import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.model.ListItem
import kotlinx.serialization.json.*
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.*
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListMediaTest : ListDb() {
    private lateinit var dir: File
    private lateinit var root: File
    private lateinit var photos: ItemPhotos
    private lateinit var image: File
    private lateinit var thumbnail: File
    private val format get() = NativeZipFormat(TestImages, clock)
    private fun scratch() = Files.createTempDirectory(dir.toPath(), "stage-").toFile()
    @BeforeMethod fun openFiles() {
        dir = Files.createTempDirectory("list-media-").toFile()
        root = scratch()
        photos = ItemPhotos(root)
        image = dir.resolve("image.jpg").also { TestImages.image(it, "jpg") }
        thumbnail = dir.resolve("thumb.jpg").also { image.copyTo(it) }
    }
    @AfterMethod fun closeFiles() { dir.deleteRecursively() }

    private fun add(text: String = "Mléko") = photos.add(repo, list.id, SharedItem(text, "1.5", "l"),
        "Mléčné", image, thumbnail, PhotoSource.GALLERY)
    private fun path(row: ListItem) = root.resolve(requireNotNull(row.photoPath))
    private fun hashes() = root.walk().filter { it.isFile }.associate { it.relativeTo(root).path to it.sha256() }
    private fun backup(): ImportedData {
        val zip = dir.resolve("backup.zip")
        format.export(repo.snapshot(), root, scratch(), zip, "test")
        return format.read(zip, scratch())
    }

    @Test fun templatePhotoHasIndependentFilesInBothCopiesAndSurvivesZip() {
        val original = add()
        val template = photos.saveAsTemplate(repo, list, "Kopie", null, { true })
        val target = photos.createFromTemplate(repo, template, { true }).list
        val rows = listOf(original, repo.itemsForList(template.id).single(), repo.itemsForList(target.id).single())
        assertEquals(3, rows.map { it.photoPath }.distinct().size)
        assertTrue(rows.all { photos.exists(it) && it.photoSha256 == original.photoSha256 })
        assertEquals(repo.snapshot(), backup().snapshot)
    }

    @Test fun failedTemplateReplacementRollsBackNewFilesAndRows() {
        add()
        val old = photos.saveAsTemplate(repo, list, "Původní", null, { true })
        val item = repo.itemsForList(old.id).single()
        driver.execute(null, "UPDATE listItem SET rev = ? WHERE id = ?", 2) {
            bindLong(0, MAX_REV)
            bindString(1, item.id.toString())
        }
        val before = repo.snapshot()
        val files = hashes()
        val failure = assertFailsWith<ImportFailure> { photos.saveAsTemplate(repo, list, "Nová", old, { true }) }
        assertEquals(ImportIssue.SYNC_RANGE, failure.issue)
        assertEquals(before, repo.snapshot())
        assertEquals(files, hashes())
    }

    @Test fun sharedImagePriceWithoutValiditySurvivesBackup() {
        val saved = photos.addManual(repo, null, "Čaj", 1290, image, thumbnail) { repo.createShoppingList("Víkend") }.item
        assertEquals(ItemSource.MANUAL, saved.source)
        assertEquals(PhotoSource.GALLERY, saved.photoSource)
        assertEquals(saved, backup().snapshot.items.single())
        val before = repo.snapshot()
        assertFails { photos.addManual(repo, null, "", null, image, thumbnail) { repo.createShoppingList("Neplatný") } }
        assertEquals(before, repo.snapshot())
    }

    @Test fun flyerPhotosRollBackWithListAndSurviveZip() {
        val add = FlyerToList(repo)
        val draft = FlyerListDraft(cz.cartkit.shared.flyer.FlyerKey("penny", "", "f"), ItemSource.FLYER_CROP,
            1, cz.cartkit.shared.flyer.NormRect(.1, .1, .4, .4), "Měsíční křupky", 1290, "2026-12-10")
        val before = repo.snapshot()
        fun crop(missingThumb: Boolean = false): FlyerItemPhoto {
            val folder = scratch()
            val main = image.copyTo(folder.resolve("main.jpg"))
            val thumb = folder.resolve("small.jpg")
            if (!missingThumb) thumbnail.copyTo(thumb)
            return photos.flyerCrop(main, thumb) { assertTrue(folder.deleteRecursively()) }
        }
        val scratchDirs = dir.listFiles()!!.toSet()
        assertFailsWith<java.io.IOException> {
            add.add(null, draft, "Test", "Zboží", crop(missingThumb = true))
        }
        assertEquals(before, repo.snapshot())
        assertTrue(hashes().isEmpty())
        assertEquals(scratchDirs, dir.listFiles()!!.toSet())
        assertFailsWith<IllegalArgumentException> { add.add(null, draft.copy(priceMinor = -1), "Test", "Zboží", crop()) }
        assertEquals(scratchDirs, dir.listFiles()!!.toSet())
        assertEquals(before, repo.snapshot())
        assertTrue(hashes().isEmpty())
        val row = add.add(list.id, draft, "Test", "Zboží", crop()).item
        assertTrue(photos.exists(row))
        assertEquals(PhotoSource.FLYER, row.photoSource)
        assertEquals(row, backup().snapshot.items.single())
    }

    @Test fun replaceAndRemovePublishOnePair() {
        val row = add()
        assertTrue(row.photoPath!!.startsWith("items/" + row.id + "/item-"))
        assertTrue(photos.exists(row))
        assertEquals(image.sha256(), row.photoSha256)
        val next = photos.replace(repo, row, image, thumbnail, PhotoSource.CAMERA)
        assertNotEquals(row.photoPath, next.photoPath)
        assertFalse(path(row).exists())
        assertEquals(PhotoSource.CAMERA, next.photoSource)
        val before = hashes()
        assertFailsWith<StaleListDraft> { photos.replace(repo, row, image, thumbnail, PhotoSource.GALLERY) }
        assertEquals(before, hashes())
        val removed = photos.remove(repo, next)
        assertEquals(next.withPhoto(null).copy(rev = next.rev + 1, updatedAt = next.updatedAt + 1), removed)
        assertTrue(hashes().isEmpty())
    }

    @Test fun failureDeletingOldPairDoesNotMaskCommittedChange() {
        val old = add()
        // A nonempty directory at the old thumbnail path forces DirectoryNotEmptyException.
        fun blockCleanup(row: ListItem) {
            val thumb = root.resolve(requireNotNull(row.thumbnailPath))
            Files.delete(thumb.toPath())
            Files.createDirectory(thumb.toPath())
            thumb.resolve("orphan").writeText("x")
        }
        blockCleanup(old)
        val next = photos.replace(repo, old, image, thumbnail, PhotoSource.GALLERY)
        assertTrue(photos.exists(next))
        blockCleanup(next)
        val removed = photos.remove(repo, next)
        assertEquals(removed, repo.itemsForList(list.id).single())
        assertEquals(removed.withPhoto(null), removed)
        photos.collect(repo.listItems(true), millis)
        assertTrue(hashes().isEmpty())
    }

    @Test fun cleanupProtectsActiveArchivedAndYoungTombstones() {
        val boundary = repo.deleteListItem(add("A").id)!!
        val oldList = repo.createShoppingList("Starý seznam")
        val oldChild = photos.add(repo, oldList.id, SharedItem("Čaj"), null, image, thumbnail, PhotoSource.CAMERA)
        repo.deleteShoppingList(oldList.id)
        millis += 2
        val young = repo.deleteListItem(add("B").id)!!
        val active = add("C")
        repo.setArchived(list, true)
        val other = repo.createShoppingList("Dnes")
        val live = photos.add(repo, other.id, SharedItem("D"), null, image, thumbnail, PhotoSource.CAMERA)
        val orphan = path(live).parentFile.resolve("orphan.jpg").apply { writeText("orphan") }
        val cutoff = requireNotNull(boundary.deletedAt)
        photos.collect(repo.listItems(true), cutoff + PHOTO_GRACE_MS - 1)
        assertTrue(photos.exists(boundary))
        photos.collect(repo.listItems(true), cutoff + PHOTO_GRACE_MS)
        assertFalse(path(boundary).exists())
        assertFalse(path(oldChild).exists())
        assertFalse(orphan.exists())
        assertTrue(listOf(live, active, young).all(photos::exists))
    }

    @Test fun undoWithinGracePreservesFiles() {
        val row = add()
        val dead = repo.deleteListItem(row.id)!!
        photos.collect(repo.listItems(true), millis + CLEAN_INTERVAL_MS)
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead, photos::exists))
        assertTrue(photos.exists(repo.itemsForList(list.id).single()))
    }

    @DataProvider(name = "both") fun both() = arrayOf(arrayOf(true), arrayOf(false))
    @Test(dataProvider = "both") fun undoMissingFileClearsBothReferences(removeMain: Boolean) {
        val row = add()
        val dead = repo.deleteListItem(row.id)!!
        Files.delete(root.resolve(if (removeMain) row.photoPath!! else row.thumbnailPath!!).toPath())
        assertEquals(UndoResult.RESTORED_WITHOUT_PHOTO, repo.undoDelete(dead, photos::exists))
        val restored = repo.itemsForList(list.id).single()
        assertEquals(row.withPhoto(null).copy(rev = dead.rev + 1, updatedAt = dead.updatedAt + 1), restored)
    }

    @Test fun cleanupIntervalIncludesExactDay() {
        assertTrue(itemCleanupDue(null, millis))
        assertFalse(itemCleanupDue(millis, millis - 1))
        assertFalse(itemCleanupDue(millis, millis + CLEAN_INTERVAL_MS - 1))
        assertTrue(itemCleanupDue(millis, millis + CLEAN_INTERVAL_MS))
    }

    @Test fun templateFailureAfterFirstCopyRollsBackFilesAndRows() {
        add()
        add("Máslo")
        val archived = repo.setArchived(list, true)
        val before = repo.snapshot()
        val files = hashes()
        var inspected = 0
        assertFailsWith<IllegalStateException> {
            photos.reuse(repo, archived, "Znovu", null, {
                if (++inspected == 2) error("stop copy")
                true
            })
        }
        assertEquals(2, inspected)
        assertEquals(before, repo.snapshot())
        assertEquals(files, hashes())
    }

    @Test fun archivedTemplateCopiesGoodPhotosAndSkipsMissingOrCorruptPairs() {
        val old = add()
        val broken = add("Máslo")
        val corrupt = add("Čaj")
        val badThumb = add("Sýr")
        val archived = repo.setArchived(list, true)
        val inspect: (File) -> Boolean = {
            try { TestImages.inspect(it, 256); true } catch (_: ImportFailure) { false }
        }
        val copy = photos.reuse(repo, archived, "Znovu", null, inspect)
        val first = repo.itemsForList(copy.id).first()
        assertTrue(photos.exists(first))
        assertNotEquals(old.id, first.id)
        assertNotEquals(old.photoPath, first.photoPath)
        assertEquals(path(old).sha256(), path(first).sha256())
        Files.delete(path(broken).toPath())
        path(corrupt).appendText("corrupt")
        root.resolve(requireNotNull(badThumb.thumbnailPath)).writeBytes(byteArrayOf())
        var skipped = 0
        val partial = photos.reuse(repo, archived, "Další", null, inspect) { skipped++ }
        val copied = repo.itemsForList(partial.id)
        assertEquals(3, skipped)
        assertTrue(photos.exists(copied.first()))
        assertEquals(listOf("Máslo", "Čaj", "Sýr"), copied.drop(1).map { it.text })
        assertTrue(copied.drop(1).all { it == it.withPhoto(null) })
        repo.deleteShoppingList(list.id)
        photos.collect(repo.listItems(true), millis + PHOTO_GRACE_MS + 10)
        assertTrue(photos.exists(first))
    }

    @Test fun mergeRepairsIncompleteItemPairFromVerifiedZip() {
        val row = add()
        val incoming = backup()
        val localList = repo.createShoppingList("Přidaný po exportu")
        val thumb = root.resolve(requireNotNull(row.thumbnailPath))
        Files.delete(thumb.toPath())
        path(row).writeText("damaged local image")
        RestoreFiles(root, repo).apply(repo.preview(incoming.snapshot, false), incoming, false)
        assertContentEquals(image.readBytes(), path(row).readBytes())
        assertContentEquals(thumbnail.readBytes(), thumb.readBytes())
        assertEquals(row, repo.listItem(row.id))
        assertTrue(localList in repo.shoppingLists())
    }

    @Test fun mergeKeepsCompleteLocalItemPairAndFailsAtomicallyWithoutASource() {
        val noPhoto = backup()
        val row = add()
        val withPhoto = backup()
        val thumb = root.resolve(requireNotNull(row.thumbnailPath))
        check(ImageIO.write(BufferedImage(5, 5, BufferedImage.TYPE_INT_RGB), "jpg", thumb))
        val expected = hashes()
        assertNotEquals(withPhoto.files.getValue(requireNotNull(row.thumbnailPath)).sha256(), thumb.sha256())
        val restore = RestoreFiles(root, repo)
        restore.apply(repo.preview(withPhoto.snapshot, false), withPhoto, false)
        assertEquals(expected, hashes())
        Files.delete(thumb.toPath())
        val before = repo.snapshot()
        val files = hashes()
        assertFailsWith<java.nio.file.NoSuchFileException> {
            restore.apply(repo.preview(noPhoto.snapshot, false), noPhoto, false)
        }
        assertEquals(before, repo.snapshot())
        assertEquals(files, hashes())
    }

    @Test fun incompleteItemPairRejectsDifferentVerifiedHashAtSamePath() {
        val row = add()
        val incoming = backup()
        val local = path(row)
        local.writeText("other content")
        repo.editListItem(row.id) { it.copy(photoSha256 = local.sha256()) }
        val thumb = root.resolve(requireNotNull(row.thumbnailPath))
        Files.delete(thumb.toPath())
        val before = repo.snapshot()
        assertFailsWith<java.nio.file.NoSuchFileException> {
            RestoreFiles(root, repo).apply(repo.preview(incoming.snapshot, false), incoming, false)
        }
        assertEquals(before, repo.snapshot())
        assertEquals("other content", local.readText())
        assertFalse(thumb.exists())
    }

    @Test fun zipRoundTripAndFailedDirectorySwitch() {
        val store = repo.createStore("U Lípy", 42)
        repo.createShoppingList("Obchod", ListKind.STORE, store.id)
        val day = repo.createShoppingList("Den", ListKind.DAY, date = "2026-12-05")
        repo.setArchived(day, true)
        val row = add()
        repo.editListItem(row.id) { it.copy(source = ItemSource.FLYER_CROP, flyerId = "leták", flyerPage = 2,
            cropLeft = 0.1, cropTop = 0.2, cropRight = 0.7, cropBottom = 0.8) }
        repo.deleteListItem(repo.createListItem(list.id, "Smazaná").id)
        val expected = repo.snapshot()
        val files = hashes()
        val incoming = backup()
        val restore = RestoreFiles(root, repo)
        val empty = DataSnapshot()
        val clear = repo.preview(empty, true)
        assertFailsWith<IllegalStateException> {
            restore.apply(clear, ImportedData(empty, emptyMap()), true) { error("before commit") }
        }
        assertEquals(expected, repo.snapshot())
        assertEquals(files, hashes())
        restore.apply(clear, ImportedData(empty, emptyMap()), true)
        restore.apply(repo.preview(incoming.snapshot, true), incoming, true)
        assertEquals(expected, repo.snapshot())
        assertEquals(files, hashes())
    }

    @Test(dataProvider = "both") fun nativeBackupRejectsApp1BeforeRestore(inThumbnail: Boolean) {
        val file = if (inThumbnail) thumbnail else image
        val original = file.readBytes()
        val offset = if (inThumbnail) original.size - 2 else 2
        val metadata = (if (inThumbnail) "http://ns.adobe.com/xap/1.0/\u0000" else "Exif\u0000\u0000").encodeToByteArray()
        val app1 = byteArrayOf(0xff.toByte(), 0xe1.toByte(), 0, (metadata.size + 2).toByte()) + metadata
        file.writeBytes(original.copyOfRange(0, offset) + app1 + original.copyOfRange(offset, original.size))
        add()
        val before = repo.snapshot()
        val files = hashes()
        val zip = dir.resolve("export.zip")
        assertEquals(1, format.export(before, root, scratch(), zip, "test"))
        val clean = format.read(zip, scratch())
        assertEquals(before.items.single().withPhoto(null), clean.snapshot.items.single())
        assertTrue(clean.files.isEmpty())

        // An older writer included the tagged bytes. Verify the reader independently.
        val entries = unpack(zip, scratch()) { true }.toMutableMap()
        entries.getValue("data.json").writeText(before.encode())
        for (key in photoKeys(before, root)) entries["files/$key"] = root.resolve(key)
        val manifest = entries.getValue("manifest.json")
        val old = Json.parseToJsonElement(manifest.readText()).jsonObject
        val hashes = JsonObject((entries - "manifest.json").mapValues { JsonPrimitive(it.value.sha256()) })
        manifest.writeText(JsonObject(old + ("sha256" to hashes)).toString())
        val legacy = dir.resolve("legacy.zip")
        writeArchive(legacy, entries)
        assertEquals(ImportIssue.PHOTO_METADATA, assertFailsWith<ImportFailure> { format.read(legacy, scratch()) }.issue)
        assertEquals(before, repo.snapshot())
        assertEquals(files, hashes())
    }

    @DataProvider(name = "invalidJpegMarkers")
    fun invalidJpegMarkers(): Array<Array<Any>> = arrayOf(
        arrayOf("truncated length field", "FF DB 00", ImportIssue.IMAGE),
        arrayOf("truncated segment payload", "FF DB 00 04 01", ImportIssue.IMAGE),
        arrayOf("length below two", "FF C4 00 01 FF D9", ImportIssue.IMAGE),
        arrayOf("SOS length below two", "FF DA 00 01 FF D9", ImportIssue.IMAGE),
        arrayOf("missing EOI", "FF DA 00 02 11 FF 00 22", ImportIssue.IMAGE),
        arrayOf("trailing data after EOI", "FF DA 00 02 11 FF D9 00", ImportIssue.IMAGE),
        arrayOf("APP1 between progressive scans",
            "FF C2 00 02 FF DA 00 02 11 FF 00 22 FF D0 33 FF E1 00 02 FF DA 00 02 44 FF D9",
            ImportIssue.PHOTO_METADATA),
        arrayOf("APP1 after DQT", "FF DB 00 04 01 02 FF E1 00 02 FF D9", ImportIssue.PHOTO_METADATA),
        arrayOf("APP1 after DHT", "FF C4 00 04 01 02 FF E1 00 02 FF D9", ImportIssue.PHOTO_METADATA),
    )

    @Test(dataProvider = "invalidJpegMarkers")
    fun rejectsInvalidMarkersBeforePixelDecoder(case: String, markers: String, issue: ImportIssue) {
        val jpeg = dir.resolve("markers.jpg")
        jpeg.writeBytes(("FF D8 " + markers).split(' ').map { it.toInt(16).toByte() }.toByteArray())
        val decoder = object : TransferImages by TestImages {
            override fun inspect(file: File, maxEdge: Int) {
                fail("Reached pixel decoder for $case")
            }
        }
        assertEquals(issue, assertFailsWith<ImportFailure>(case) { decoder.inspectNativeJpeg(jpeg, 1600) }.issue)
    }

    @Test(dataProvider = "both") fun restoreDropsYoungTombstoneFiles(replace: Boolean) {
        val dead = repo.deleteListItem(add("A").id)!!
        val live = add("B")
        millis += CLEAN_INTERVAL_MS
        photos.collect(repo.listItems(true), millis)
        assertTrue(photos.exists(dead))
        val incoming = backup()
        RestoreFiles(root, repo).apply(repo.preview(incoming.snapshot, replace), incoming, replace)
        assertFalse(path(dead).exists())
        assertFalse(root.resolve(dead.thumbnailPath!!).exists())
        assertTrue(photos.exists(live))
        assertEquals(dead, repo.listItems(true).single { it.id == dead.id })
    }

    @Test fun mergeResurrectsPhotoAndRepairsDeletedParent() {
        val row = add()
        val original = backup()
        val dead = repo.deleteListItem(row.id)!!
        val incomingRow = row.copy(updatedAt = dead.updatedAt + 10)
        val incoming = original.copy(snapshot = original.snapshot.copy(items = listOf(incomingRow)))
        val restore = RestoreFiles(root, repo)
        photos.collect(repo.listItems(true), dead.updatedAt + PHOTO_GRACE_MS)
        restore.apply(repo.preview(incoming.snapshot, false), incoming, false)
        assertEquals(incomingRow, repo.listItems().single())
        assertTrue(photos.exists(incomingRow))
        repo.deleteShoppingList(list.id)
        val newerChild = incoming.copy(snapshot = incoming.snapshot.copy(items = listOf(incomingRow.copy(updatedAt = dead.updatedAt + 50))))
        val plan = repo.preview(newerChild.snapshot, false)
        assertEquals(listOf(RestoreConflict(row.id, ConflictKind.ITEM_OF_DELETED_LIST)), plan.conflicts)
        restore.apply(plan, newerChild, false)
        assertTrue(repo.listItems().isEmpty())
        assertFalse(path(row).exists())
        repo.snapshot().validate()
    }
}
