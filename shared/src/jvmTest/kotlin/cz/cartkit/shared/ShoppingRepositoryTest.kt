package cz.cartkit.shared

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.card.CustomerNumberRepositoryTest
import cz.cartkit.shared.db.NakupyDatabase
import java.nio.file.Files
import java.sql.SQLException
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.Test

class ShoppingRepositoryTest : CustomerNumberRepositoryTest() {
    private var millis = 0L
    private val clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(millis)
    }
    private lateinit var driver: JdbcSqliteDriver
    protected override lateinit var repo: ShoppingRepository

    private fun connect(url: String) = JdbcSqliteDriver(
        url, Properties().apply { setProperty("foreign_keys", "true") },
    )

    @BeforeMethod fun open() {
        millis = 1_000
        driver = connect(JdbcSqliteDriver.IN_MEMORY)
        NakupyDatabase.Schema.create(driver)
        repo = ShoppingRepository(driver, clock)
    }

    @AfterMethod fun close() = driver.close()

    @Test fun addingTwoCardsReusesActiveChainStore() {
        fun save() = repo.saveCard(Uuid.random(), null, null, "testmarket", "Testmarket", 42,
            "001", "NONE", "001", null) { it }
        val first = save()
        val second = save()
        assertEquals(first.storeId, second.storeId)
        assertEquals(1, repo.stores().size)
        repo.deleteCard(first.id)
        repo.deleteCard(second.id)
        repo.deleteStore(first.storeId)
        assertTrue(save().storeId != first.storeId)
    }

    private fun customCard(name: String) = repo.saveCard(Uuid.random(), null, null, null, name,
        0xff225544, "1", "NONE", "1", null) { it }

    @Test fun lastCustomCardTombstonesOnlyItsUnreferencedStore() {
        val first = customCard("U dubu")
        val second = repo.createCard(first.storeId, "2", "NONE", "2")
        repo.deleteCard(first.id)
        assertEquals(second.storeId, repo.stores().single().id)
        repo.deleteCard(second.id)
        val deleted = repo.stores(true).single()
        assertTrue(deleted.deletedAt != null && deleted.updatedAt == deleted.deletedAt && deleted.rev > 1)
        val next = customCard("U dubu")
        assertEquals(next.storeId, repo.stores().single().id)
        assertTrue(next.storeId != deleted.id)
    }

    @Test fun undoRestoresScrubbedCardAndStoreAsSuccessorsWithLocalUsage() {
        val store = repo.createStore("U dubu", 42)
        val card = repo.createCard(store.id, "0001", "CODE_128", "001")
        repo.editCard(card.id) { it.copy(customerNumber = "C9", note = "zimní") }
        repo.markCardUsed(card.id)
        val original = repo.markCardUsed(card.id)
        val deleted = requireNotNull(repo.deleteCardForUndo(card.id))
        assertTrue(repo.cards().isEmpty())
        assertTrue(repo.stores().isEmpty())
        assertEquals("", repo.cards(true).single().number)
        assertTrue(repo.usageCounts().isEmpty())
        repo.undoCardDeletion(deleted)
        val restored = repo.cards().single()
        assertTrue(restored.updatedAt > original.updatedAt)
        assertEquals(original.copy(rev = original.rev + 2, updatedAt = restored.updatedAt), restored)
        val restoredStore = repo.stores().single()
        assertEquals(store.copy(rev = store.rev + 2, updatedAt = restoredStore.updatedAt), restoredStore)
        assertEquals(2L, repo.usageCounts()[card.id.toString()])
        assertFailsWith<StaleCardDraft> { repo.undoCardDeletion(deleted) }
    }

    @Test fun deleteCommitsWithoutUndoWhenTombstoneCannotHaveASuccessor() {
        val card = customCard("U studánky")
        driver.execute(null, "UPDATE card SET rev = 9007199254740991", 0)
        kotlin.test.assertNull(repo.deleteCardForUndo(card.id))
        assertTrue(repo.cards().isEmpty())
        val tombstone = repo.cards(true).single()
        assertEquals(1L shl 53, tombstone.rev)
        assertEquals("", tombstone.number)
        assertTrue(tombstone.deletedAt != null)
    }

    @Test fun openingAtSyncLimitOnlyIncrementsLocalCount() {
        val card = customCard("U studánky")
        driver.execute(null, "UPDATE card SET rev = 9007199254740992", 0)
        val before = repo.snapshot()
        assertFailsWith<cz.cartkit.shared.backup.ImportFailure> { repo.markCardUsed(card.id) }
        assertTrue(repo.usageCounts().isEmpty())
        assertEquals(before.cards.single(), repo.markCardUsed(card.id, allowReadAtSyncLimit = true))
        assertEquals(before, repo.snapshot())
        assertEquals(mapOf(card.id.toString() to 1L), repo.usageCounts())
    }

    @Test fun customCardReusesItsListStoreAfterDeletion() {
        val first = customCard("U lípy")
        val list = repo.createShoppingList("Pátek", ListKind.STORE, storeId = first.storeId)
        repo.deleteCard(first.id)
        assertEquals(list.storeId, customCard(" U LIPY ").storeId)
        assertEquals(first.storeId, repo.stores().single().id)
    }

    @Test fun customCardReusesStoreWithDisabledReminder() {
        val first = customCard("Dub")
        val rule = repo.createReminder(first.storeId, 1, 540, false)
        repo.deleteCard(first.id)
        assertEquals(rule.storeId, customCard("DUB").storeId)
        assertEquals(rule, repo.reminders().single())
    }

    @Test fun allEntitiesStartWithDistinctV4IdsAndCreationTime() {
        val store = repo.createStore("Obchod", 42)
        val card = repo.createCard(store.id, "001", "EAN_13", "001")
        val list = repo.createShoppingList("Pátek", ListKind.DAY, date = "2026-12-04")
        val item = repo.createListItem(list.id, "Mléko")
        val ids = setOf(store.id, card.id, list.id, item.id)
        assertEquals(4, ids.size)
        val v4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
        assertTrue(ids.all { v4.matches(it.toString()) })
        for ((created, updated) in listOf(store.createdAt to store.updatedAt, card.createdAt to card.updatedAt,
            list.createdAt to list.updatedAt, item.createdAt to item.updatedAt)) {
            assertEquals(millis, created)
            assertEquals(created, updated)
        }
    }

    @Test fun editsAdvanceTimeAndRevisionEvenIfClockMovesBack() {
        val store = repo.createStore("A", 42)
        millis += 500
        val updated = repo.editStore(store.id) { it.copy(name = "B") }
        assertEquals(millis, updated.updatedAt)
        assertEquals(store.createdAt, updated.createdAt)
        assertEquals(store.rev + 1, updated.rev)
        millis -= 800
        val again = repo.editStore(store.id) { it.copy(favorite = true) }
        assertTrue(again.updatedAt > updated.updatedAt)
        assertEquals(updated.rev + 1, again.rev)
        assertEquals(again, repo.stores().single())
    }

    @Test fun nestedEditOnSameRowRollsBackBothEdits() {
        val store = repo.createStore("A", 42)
        assertFailsWith<IllegalStateException> {
            repo.editStore(store.id) { original ->
                repo.editStore(store.id) { it.copy(name = "B") }
                original.copy(favorite = true)
            }
        }
        assertEquals(store, repo.stores(includeDeleted = true).single())
    }

    @Test fun nestedListDeletionRollsBackListAndItems() {
        val list = repo.createShoppingList("Pátek")
        val item = repo.createListItem(list.id, "Sýr")
        assertFailsWith<IllegalStateException> {
            repo.editShoppingList(list.id) {
                repo.deleteShoppingList(list.id)
                it.copy(archived = true)
            }
        }
        assertEquals(list, repo.shoppingLists(includeDeleted = true).single())
        assertEquals(item, repo.listItems(includeDeleted = true).single())
    }

    @Test fun deletionHidesTombstonesAndRepeatingItPreservesRevision() {
        val store = repo.createStore("A", 42)
        val card = repo.createCard(store.id, "0002", "CODE_128", "0002")
        val list = repo.createShoppingList("V obchodě", ListKind.STORE, storeId = store.id)
        val item = repo.createListItem(list.id, "Sýr")
        assertFailsWith<IllegalArgumentException> { repo.deleteStore(store.id) }
        millis += 300
        repo.deleteShoppingList(list.id)
        repo.deleteCard(card.id)
        repo.deleteStore(store.id)
        repo.deleteShoppingList(list.id)
        assertTrue(repo.stores().isEmpty() && repo.cards().isEmpty())
        assertTrue(repo.shoppingLists().isEmpty() && repo.listItems().isEmpty())
        assertEquals(millis, repo.cards(true).single().deletedAt)
        assertEquals(millis, repo.stores(true).single().deletedAt)
        assertEquals(list.rev + 1, repo.shoppingLists(true).single().rev)
        val deleted = repo.listItems(true).single()
        assertEquals(item.id, deleted.id)
        assertEquals(millis, deleted.deletedAt)
        assertEquals(deleted.deletedAt, deleted.updatedAt)
    }

    @Test fun cascadeAdvancesNewerItemTimeWhenClockMovesBack() {
        val list = repo.createShoppingList("Pátek")
        val item = repo.createListItem(list.id, "Čaj")
        millis += 500
        val updated = repo.editListItem(item.id) { it.copy(checked = true) }
        millis -= 800
        repo.deleteShoppingList(list.id)

        val parent = repo.shoppingLists(includeDeleted = true).single()
        val child = repo.listItems(includeDeleted = true).single()
        assertEquals(list.updatedAt + 1, parent.deletedAt)
        assertTrue(updated.updatedAt > parent.updatedAt)
        assertEquals(updated.updatedAt + 1, child.updatedAt)
        assertEquals(millis, child.deletedAt)
        assertEquals(updated.rev + 1, child.rev)
    }

    @Test fun tombstonesRejectEditsBeforeInvokingChange() {
        val store = repo.createStore("A", 42)
        val card = repo.createCard(store.id, "001", "CODE_128", "001")
        val list = repo.createShoppingList("Pátek")
        val item = repo.createListItem(list.id, "Čaj")
        repo.deleteCard(card.id)
        repo.deleteStore(store.id)
        repo.deleteShoppingList(list.id)

        assertFailsWith<IllegalArgumentException> { repo.editStore(store.id) { error("editing deleted store") } }
        assertFailsWith<IllegalArgumentException> { repo.editCard(card.id) { error("editing deleted card") } }
        assertFailsWith<IllegalArgumentException> { repo.editShoppingList(list.id) { error("editing deleted list") } }
        assertFailsWith<IllegalArgumentException> { repo.editListItem(item.id) { error("editing deleted item") } }
    }

    @Test fun storeAndDayListsRequireStoreIdAndDateRespectively() {
        assertFailsWith<IllegalArgumentException> { repo.createShoppingList("A", ListKind.STORE) }
        assertFailsWith<IllegalArgumentException> { repo.createShoppingList("Pátek", ListKind.DAY) }
        assertTrue(repo.shoppingLists(includeDeleted = true).isEmpty())
    }

    @Test fun staleFormRollsBackStoreAndCardChanges() {
        val store = repo.createStore("U Lípy", 42)
        val card = repo.createCard(store.id, "001", "NONE", "001")
        val favorite = repo.toggleFavorite(card.id)
        assertFailsWith<IllegalStateException> {
            repo.saveCard(card.id, card, store.id, null, "Jiný název", 64, "02", "NONE", "02", store) { it }
        }
        assertEquals(store, repo.stores().single())
        assertEquals(favorite, repo.cards().single())
    }

    @Test fun openingAndMovingCardsUsesTheirOwnRevisions() {
        val store = repo.createStore("U Lípy", 42)
        val a = repo.createCard(store.id, "1", "NONE", "1")
        val b = repo.createCard(store.id, "2", "NONE", "2")
        val used = repo.markCardUsed(a.id)
        assertEquals(millis, used.lastUsedAt)
        assertEquals(a.rev + 1, used.rev)
        val ordered = listOf(a,b).sortedBy { it.id }
        repo.moveCard(ordered.last().id, -1)
        assertEquals(ordered.reversed().map { it.id }, repo.cards().sortedBy { it.position }.map { it.id })
        assertEquals(store, repo.stores().single())
    }

    @Test fun invalidListEditsPreserveOriginalRow() {
        val list = repo.createShoppingList("Pátek")
        val store = repo.createStore("U Lípy", 42)
        repo.deleteStore(store.id)
        val invalid = listOf(list.copy(kind = ListKind.STORE), list.copy(kind = ListKind.DAY),
            list.copy(kind = ListKind.STORE, storeId = store.id))
        for (replacement in invalid) {
            assertFailsWith<IllegalArgumentException> { repo.editShoppingList(list.id) { replacement } }
            assertEquals(list, repo.shoppingLists(true).single())
        }
    }

    @Test fun invalidCardMovePreservesOriginalRow() {
        val store = repo.createStore("A", 42)
        val card = repo.createCard(store.id, "001", "CODE_128", "001")
        val other = repo.createStore("B", 42)
        repo.deleteStore(other.id)
        for (missing in listOf(other.id, Uuid.random())) {
            assertFailsWith<IllegalArgumentException> { repo.editCard(card.id) { it.copy(storeId = missing) } }
            assertEquals(card, repo.cards(true).single())
        }
    }

    @Test fun barcodeFieldsSurviveFileDatabaseReopen() {
        val file = Files.createTempFile("card-", ".db")
        val url = "jdbc:sqlite:" + file.toAbsolutePath()
        val formats = listOf("QR_CODE", "MAXICODE", "RSS_14", "RSS_EXPANDED")
        try {
            connect(url).use { first ->
                NakupyDatabase.Schema.create(first)
                val db = ShoppingRepository(first, clock)
                val store = db.createStore("U Lípy", 42)
                formats.forEach { format ->
                    val card = db.createCard(store.id, "01", format, "02")
                    db.editCard(card.id) { it.copy(barcodeEncoding = "UTF-8") }
                }
            }
            connect(url).use { second ->
                val cards = ShoppingRepository(second, clock).cards()
                assertEquals(formats.sorted(), cards.map { it.barcodeFormat }.sorted())
                assertTrue(cards.all { it.number == "01" && it.barcodeValue == "02" && it.barcodeEncoding == "UTF-8" })
            }
        } finally { Files.deleteIfExists(file) }
    }

    @Test fun cardRequiresActiveStore() {
        val store = repo.createStore("A", 42)
        repo.deleteStore(store.id)
        assertFailsWith<IllegalArgumentException> { repo.createCard(store.id, "001", "CODE_128", "001") }
        assertTrue(repo.cards(includeDeleted = true).isEmpty())
    }

    @Test fun itemRequiresExistingActiveShoppingList() {
        assertFailsWith<IllegalArgumentException> { repo.createListItem(Uuid.random(), "Sůl") }
        val list = repo.createShoppingList("Volný")
        repo.deleteShoppingList(list.id)
        assertFailsWith<IllegalArgumentException> { repo.createListItem(list.id, "Sůl") }
        assertTrue(repo.listItems(true).isEmpty())
    }

    @Test fun incompletePhotoFailsDatabaseCheckAndPreservesItem() {
        val list = repo.createShoppingList("Dnes")
        val item = repo.createListItem(list.id, "Čaj")
        val photo = item.copy(
            photoPath = "photos/tea.jpg", thumbnailPath = "photos/tea-small.jpg",
            photoSha256 = "ab".repeat(32), photoSource = PhotoSource.GALLERY,
        )
        val incompletePhotos = listOf(
            photo.copy(photoPath = null),
            photo.copy(thumbnailPath = null),
            photo.copy(photoSha256 = null),
            photo.copy(photoSource = null),
        )
        for (incomplete in incompletePhotos) {
            val failure = assertFailsWith<SQLException> { repo.editListItem(item.id) { incomplete } }
            assertTrue(failure.message.orEmpty().contains("CHECK", ignoreCase = true), failure.message)
            assertEquals(item, repo.listItems(includeDeleted = true).single())
        }
    }

    @Test fun photoFieldsAndTombstoneSurviveDatabaseReopen() {
        val file = Files.createTempFile("nakupy-", ".db")
        val url = "jdbc:sqlite:" + file.toAbsolutePath()
        val hash = "ab".repeat(32)
        try {
            connect(url).use { first ->
                NakupyDatabase.Schema.create(first)
                val db = ShoppingRepository(first, clock)
                val list = db.createShoppingList("Dnes")
                val item = db.createListItem(list.id, "Čaj")
                db.editListItem(item.id) { it.copy(
                    photoPath = "photos/tea.jpg", thumbnailPath = "photos/tea-small.jpg",
                    photoSha256 = hash, photoSource = PhotoSource.GALLERY,
                ) }
                db.deleteListItem(item.id)
            }
            connect(url).use { second ->
                val db = ShoppingRepository(second, clock)
                assertTrue(db.listItems().isEmpty())
                val row = db.listItems(true).single()
                assertEquals("photos/tea.jpg", row.photoPath)
                assertEquals("photos/tea-small.jpg", row.thumbnailPath)
                assertEquals(hash, row.photoSha256)
                assertEquals(PhotoSource.GALLERY, row.photoSource)
                assertEquals(millis, row.deletedAt)
                assertEquals(millis + 2, row.updatedAt)
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
