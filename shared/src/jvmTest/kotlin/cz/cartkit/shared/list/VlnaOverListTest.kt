package cz.cartkit.shared.list

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.db.NakupyDatabase
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile
import javax.imageio.ImageIO
import kotlin.test.*
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.Test

/** Regresní testy záloh, retence smazaných dat a mezních hodnot seznamů. */
class VlnaOverListTest : ListDb() {
    private lateinit var dir: File
    private lateinit var root: File
    private val format get() = NativeZipFormat(TestImages, clock)
    private fun scratch() = Files.createTempDirectory(dir.toPath(), "stage-").toFile()

    @BeforeMethod fun openFiles() {
        dir = Files.createTempDirectory("vlna-over-").toFile()
        root = scratch()
    }
    @AfterMethod fun closeFiles() { dir.deleteRecursively() }

    // Export nesmí ohlásit úspěch u archivu, který import odmítne.
    @Test fun exportEitherFailsOrProducesRestorableArchiveWhenPhotoHashDiffers() {
        val image = dir.resolve("image.jpg").also { TestImages.image(it, "jpg") }
        val thumbnail = dir.resolve("thumb.jpg").also { image.copyTo(it) }
        val row = ItemPhotos(root).add(repo, list.id, SharedItem("Mléko"), null, image, thumbnail, PhotoSource.GALLERY)
        // Na disku zůstane jiný platný JPEG pod stejnou cestou (poškození, ruční zásah, chyba zápisu).
        check(ImageIO.write(BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB), "jpg", root.resolve(requireNotNull(row.photoPath))))
        assertNotEquals(row.photoSha256, root.resolve(requireNotNull(row.photoPath)).sha256())
        val zip = dir.resolve("backup.zip")
        assertEquals(1, format.export(repo.snapshot(), root, scratch(), zip, "test", false))
        val read = format.read(zip, scratch())
        assertEquals(row.withPhoto(null), read.snapshot.items.single())
        assertTrue(read.files.isEmpty())
        assertEquals(row, repo.listItem(row.id))
    }

    // Číslo smazané karty se nesmí objevit v exportu ani po uplynutí retence.
    @Test fun deletedCardNumberDoesNotLeakIntoExport() {
        val store = repo.createStore("Obchod", 0xff00ff00)
        val deletedNumber = "9988776655443322"
        val card = repo.createCard(store.id, deletedNumber, "NONE", deletedNumber)
        repo.deleteCard(card.id)
        millis += 400L * 24 * 60 * 60 * 1000
        val zip = dir.resolve("backup.zip")
        format.export(repo.snapshot(), root, scratch(), zip, "test", false)
        val json = ZipFile(zip).use { z -> z.getInputStream(z.getEntry("data.json")).readBytes().decodeToString() }
        assertFalse(deletedNumber in json, "Číslo smazané karty je v data.json exportu")
    }

    // Náhled odmítne nepodporovanou revizi před změnou uložené karty.
    @Test fun importedEdgeRevisionKeepsExportPossibleAfterOpeningCard() {
        val store = repo.createStore("Obchod", 0xff00ff00)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val crafted = repo.snapshot().let { s -> s.copy(cards = s.cards.map { it.copy(rev = Long.MAX_VALUE - 1) }) }
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.preview(crafted, true) }.issue)
        assertEquals(card, repo.cards().single())
    }

    @Test fun revisionAndTimeLimitsAreInclusiveAndAnEditCannotOverflowThem() {
        val store = repo.createStore("Obchod", 42)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val latest = millis + 365L * CLEAN_INTERVAL_MS
        for (edge in listOf(card.copy(rev = 1L shl 53), card.copy(updatedAt = latest))) {
            val snapshot = repo.snapshot().copy(cards = listOf(edge))
            repo.restore(repo.preview(snapshot, true), "edge", true) { }
            assertFailsWith<ImportFailure> { repo.markCardUsed(card.id) }
            assertEquals(snapshot, repo.snapshot())
            format.export(snapshot, root, scratch(), dir.resolve("backup.zip"), "test", false)
        }
        val invalid = repo.snapshot().copy(cards = listOf(card.copy(updatedAt = latest + 1)))
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.preview(invalid, true) }.issue)
    }

    @Test fun exhaustedChildRevisionLeavesTheWholeListDeletionUncommitted() {
        repo.createListItem(list.id, "Čaj")
        val row = repo.createListItem(list.id, "Chléb")
        val incoming = repo.snapshot().let { data ->
            data.copy(items = data.items.map { if (it.id == row.id) it.copy(rev = 1L shl 53) else it })
        }
        repo.restore(repo.preview(incoming, true), "edge", true) { }
        val before = repo.snapshot()
        assertEquals(ImportIssue.SYNC_RANGE, assertFailsWith<ImportFailure> { repo.deleteShoppingList(list.id) }.issue)
        assertEquals(before, repo.snapshot())
    }

    @Test fun importedEdgePositionKeepsListUsable() {
        val row = repo.createListItem(list.id, "Mléko")
        for (deleted in listOf(null, millis)) {
            for (position in listOf(Long.MIN_VALUE, Long.MAX_VALUE)) {
                val incoming = repo.snapshot().copy(items = listOf(row.copy(position = position, deletedAt = deleted)))
                assertFailsWith<ImportFailure> { repo.preview(incoming, true) }
            }
        }
        val incoming = repo.snapshot().copy(items = listOf(row.copy(position = 1L shl 31)))
        repo.restore(repo.preview(incoming, true), "boundary", true) { }
        repo.createListItem(list.id, "Chléb")
        assertEquals(listOf("Mléko", "Chléb"), repo.itemsForList(list.id).map { it.text })
        repo.snapshot().validate(millis)
    }

    @Test fun legacyTombstonesAreScrubbedAndItemUndoLastsUntilCleanup() {
        val store = repo.createStore("Obchod", 42)
        val card = repo.createCard(store.id, "123", "NONE", "123")
        val row = repo.createListItem(list.id, "Mléko") { it.copy(note = "Poznámka") }
        val dead = requireNotNull(repo.deleteListItem(row.id))
        repo.scrubTombstones(requireNotNull(dead.deletedAt) + PHOTO_GRACE_MS - 1)
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        val restored = requireNotNull(repo.listItem(row.id))
        assertEquals("Mléko", restored.text)
        val stamp = restored.updatedAt + 1
        val old = repo.snapshot().copy(cards = listOf(card.copy(rev = card.rev + 1, deletedAt = card.updatedAt)),
            stores = listOf(store.copy(rev = store.rev + 1, deletedAt = store.updatedAt)),
            lists = listOf(list.copy(rev = list.rev + 1, deletedAt = list.updatedAt)),
            items = listOf(restored.copy(rev = restored.rev + 1, updatedAt = stamp, deletedAt = stamp)))
        millis = stamp + PHOTO_GRACE_MS
        for (replace in listOf(false, true)) {
            repo.restore(repo.preview(old, replace), "old", replace) { }
            val cleaned = repo.snapshot()
            assertEquals(old.cards.single().copy(createdAt = 0, number = "", barcodeValue = ""), cleaned.cards.single())
            assertEquals(old.stores.single().copy(createdAt = 0, name = "", colorArgb = 0), cleaned.stores.single())
            assertEquals(old.lists.single().copy(createdAt = 0, name = ""), cleaned.lists.single())
            assertEquals(old.items.single().copy(createdAt = 0, text = "", note = null), cleaned.items.single())
            assertEquals(UndoResult.UNAVAILABLE, repo.undoDelete(cleaned.items.single()) { true })
            cleaned.validate(millis)
        }
    }

    @Test fun retentionStartsAtDeletionEvenForFutureSyncTime() {
        val row = repo.createListItem(list.id, "Citlivý text")
        val incoming = row.copy(updatedAt = millis + 90 * CLEAN_INTERVAL_MS)
        val snapshot = repo.snapshot().copy(items = listOf(incoming))
        repo.restore(repo.preview(snapshot, true), "future", true) { }
        val dead = requireNotNull(repo.deleteListItem(row.id))
        assertEquals(millis, dead.deletedAt)
        assertEquals(incoming.updatedAt + 1, dead.updatedAt)
        assertEquals(incoming.rev + 1, dead.rev)
        repo.scrubTombstones(millis + PHOTO_GRACE_MS)
        assertEquals(dead.copy(createdAt = 0, text = ""), repo.listItem(row.id))
    }

    @Test fun futureDeletionFromOlderBackupGetsOneGracePeriodOnRestore() {
        val row = repo.createListItem(list.id, "Citlivý text")
        val dead = row.copy(updatedAt = millis + 1, deletedAt = Long.MAX_VALUE, rev = row.rev + 1)
        val incoming = repo.snapshot().copy(items = listOf(dead))
        for (replace in listOf(false, true)) {
            val plan = repo.preview(incoming, replace)
            repo.restore(plan, "future", replace) { }
            assertEquals(dead.copy(deletedAt = millis), repo.listItem(row.id))
        }
        millis += PHOTO_GRACE_MS
        repo.scrubTombstones(millis)
        assertEquals("", repo.listItem(row.id)?.text)
    }

    @Test fun exportRedactsExpiredTextWithoutWaitingForDatabaseCleanup() {
        val row = repo.createListItem(list.id, "Citlivý text") { it.copy(note = "Soukromá poznámka") }
        val dead = requireNotNull(repo.deleteListItem(row.id))
        val zip = dir.resolve("backup.zip")
        millis = requireNotNull(dead.deletedAt) + PHOTO_GRACE_MS - 1
        format.export(repo.snapshot(), root, scratch(), zip, "test", false)
        assertEquals(dead, format.read(zip, scratch()).snapshot.items.single())
        millis++
        format.export(repo.snapshot(), root, scratch(), zip, "test", false)
        assertEquals(dead.copy(createdAt = 0, text = "", note = null), format.read(zip, scratch()).snapshot.items.single())
        val json = ZipFile(zip).use { it.getInputStream(it.getEntry("data.json")).bufferedReader().use { r -> r.readText() } }
        assertFalse(row.text in json)
        assertFalse(requireNotNull(row.note) in json)
        assertEquals(dead, repo.listItem(row.id))
    }

    @Test fun repeatedExportsOfStoredFutureDeletionHaveOneGracePeriod() {
        val url = "jdbc:sqlite:" + dir.resolve("legacy.db").absolutePath
        val firstExportTime = millis
        millis += 30 * CLEAN_INTERVAL_MS
        val legacy = JdbcSqliteDriver(url).use { connection ->
            NakupyDatabase.Schema.create(connection)
            val db = ShoppingRepository(connection, clock)
            val parent = db.createShoppingList("Nákup")
            val row = db.createListItem(parent.id, "Citlivý text") { it.copy(note = "Soukromá poznámka") }
            requireNotNull(db.deleteListItem(row.id))
        }
        fun export(name: String): File = JdbcSqliteDriver(url).use { connection ->
            val db = ShoppingRepository(connection, clock)
            dir.resolve(name).also { format.export(db.snapshot(), root, scratch(), it, "test", false) }
        }
        millis = firstExportTime
        val retained = legacy.copy(deletedAt = firstExportTime)
        assertEquals(retained, format.read(export("first.zip"), scratch()).snapshot.items.single())
        millis += PHOTO_GRACE_MS
        val second = export("second.zip")
        val data = ZipFile(second).use { zip ->
            zip.getInputStream(zip.getEntry("data.json")).bufferedReader().use { decodeSnapshot(it.readText()) }
        }
        assertEquals(retained.copy(createdAt = 0, text = "", note = null), data.items.single())
        JdbcSqliteDriver(url).use { connection ->
            assertEquals(firstExportTime, ShoppingRepository(connection, clock).listItem(legacy.id)?.deletedAt)
        }
    }

    @Test fun emptyItemTextIsValidOnlyForTombstonesInV1() {
        val store = repo.createStore("Obchod", 42)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val row = repo.createListItem(list.id, "Čaj")
        val active = repo.snapshot()
        val tombstones = active.copy(
            stores = listOf(store.copy(name = "", deletedAt = millis)),
            cards = listOf(card.copy(number = "", barcodeValue = "", deletedAt = millis)),
            lists = listOf(list.copy(name = "", deletedAt = millis)),
            items = listOf(row.copy(text = "", deletedAt = millis)),
        )
        tombstones.validate(millis)
        val zip = dir.resolve("backup.zip")
        format.export(tombstones, root, scratch(), zip, "test", false)
        assertEquals("", format.read(zip, scratch()).snapshot.items.single().text)
        val invalid = active.copy(items = listOf(row.copy(text = "")))
        assertEquals(ImportIssue.FORMAT, assertFailsWith<ImportFailure> { invalid.validate(millis) }.issue)
    }

    @Test fun dailyCleanupErasesTextOnlyAfterGrace() {
        val row = requireNotNull(repo.deleteListItem(repo.createListItem(list.id, "Citlivý text").id))
        val expires = requireNotNull(row.deletedAt) + PHOTO_GRACE_MS
        repo.scrubTombstones(expires - 1)
        assertEquals(row, repo.listItem(row.id))
        repo.scrubTombstones(expires)
        assertEquals(row.copy(createdAt = 0, text = ""), repo.listItem(row.id))
        assertTrue(repo.itemHistory().isEmpty())
    }

    @Test fun sharedTextOf501ItemsIsRejectedBeforeSending() {
        repeat(501) { repo.createListItem(list.id, "p$it") }
        val rows = repo.itemsForList(list.id)
        assertEquals(TextExport.TooMany, exportText("Nákup", rows, true))
        val text = assertIs<TextExport.Ready>(exportText("Nákup", rows.take(500), true)).text
        assertEquals(500, assertIs<TextImport.Ready>(importText(text)).preview.items.size)
    }
}
