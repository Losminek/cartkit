package cz.cartkit.shared

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.backup.Changes
import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.backup.ImportFailure
import cz.cartkit.shared.backup.ImportIssue
import cz.cartkit.shared.backup.MAX_REV
import cz.cartkit.shared.backup.latestSyncTime
import cz.cartkit.shared.backup.planRestore
import cz.cartkit.shared.chain.DEFAULT_CUSTOM_STORE_COLOR
import cz.cartkit.shared.chain.exactChain
import cz.cartkit.shared.card.CustomerNumberRepositoryTest
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.Store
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

    @Test fun catalogOffersExactAliasesWithLiveCardsAndUnclaimedChains() {
        val drMax = customCard("Dr. Max")
        val hm = customCard("HM")
        repo.createCard(hm.storeId, "2", "NONE", "2")
        customCard("Klub")
        customCard("MAKRO")
        repo.editStore(repo.createStore("Velkoobchod", 42).id) { it.copy(chainId = "makro") }
        repo.createStore("Sportisimo", 42)
        val deleted = customCard("Decathlon")
        repo.deleteCard(deleted.id)
        assertTrue(repo.stores(true).single { it.id == deleted.storeId }.deletedAt != null)
        val noActiveCard = customCard("JIP")
        repo.createShoppingList("Pondělí", ListKind.STORE, storeId = noActiveCard.storeId)
        repo.deleteCard(noActiveCard.id)
        val before = repo.snapshot()
        val candidates = repo.catalogCandidates()
        assertEquals(2, candidates.size)
        assertEquals(mapOf(drMax.storeId to "drmax", hm.storeId to "hm"),
            candidates.associate { it.store.id to it.chain.id })
        assertEquals(before, repo.snapshot())
    }

    @Test fun linkPreservesReferencesAndOnlyChangesDefaultColorOnce() {
        val store = repo.editStore(repo.createStore("Dr. Max", DEFAULT_CUSTOM_STORE_COLOR).id) {
            it.copy(position = 17, favorite = true, latitude = 49.2, longitude = 16.6)
        }
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val list = repo.createShoppingList("Nákup", ListKind.STORE, storeId = store.id)
        val reminder = repo.createReminder(store.id, 1, 540, false)
        val chain = requireNotNull(exactChain(store.name))
        assertEquals(CatalogLinkResult.LINKED, repo.linkStoreToChain(store.id, chain.id))
        val after = repo.snapshot()
        val linked = after.stores.single()
        assertTrue(linked.updatedAt > store.updatedAt)
        assertEquals(store.copy(chainId = chain.id, colorArgb = chain.color, rev = store.rev + 1,
            updatedAt = linked.updatedAt), linked)
        assertEquals(card, after.cards.single())
        assertEquals(list, after.lists.single())
        assertEquals(reminder, after.reminders.single())
        assertEquals(after, planRestore(DataSnapshot(), after, replace = true, now = millis).after)
        assertEquals(CatalogLinkResult.ALREADY_LINKED, repo.linkStoreToChain(store.id, chain.id))
        assertEquals(after, repo.snapshot())
        val custom = customCard("HM")
        val originalColor = repo.stores().single { it.id == custom.storeId }.colorArgb
        assertEquals(CatalogLinkResult.LINKED, repo.linkStoreToChain(custom.storeId, "hm"))
        assertEquals(originalColor, repo.stores().single { it.id == custom.storeId }.colorArgb)
    }

    @Test fun collisionAndVersionLimitLeaveBothTheStoreAndEditedCardIntact() {
        val card = customCard("HM")
        val shop = repo.stores().single()
        val owner = repo.createStore("Oblečení", 42)
        assertEquals(1, repo.catalogCandidates().size)
        assertEquals(CatalogLinkResult.LINKED, repo.linkStoreToChain(owner.id, "hm"))
        fun tryEdit() = repo.saveCard(card.id, card, shop.id, "hm", "Jiný název", 56,
            "2", "NONE", "2", repo.stores().single { it.id == shop.id }) { it }
        val before = repo.snapshot()
        assertEquals(CatalogLinkResult.CHAIN_TAKEN, repo.linkStoreToChain(shop.id, "hm"))
        assertEquals(CatalogLinkResult.CHAIN_TAKEN, assertFailsWith<CatalogLinkFailure> { tryEdit() }.result)
        assertEquals(before, repo.snapshot())
        repo.deleteStore(owner.id)
        assertEquals(CatalogLinkResult.STORE_GONE, repo.linkStoreToChain(owner.id, "hm"))
        driver.execute(null, "UPDATE store SET rev = ? WHERE id = ?", 2) {
            bindLong(0, MAX_REV)
            bindString(1, shop.id.toString())
        }
        val limited = repo.snapshot()
        assertEquals(CatalogLinkResult.VERSION_LIMIT, repo.linkStoreToChain(shop.id, "hm"))
        assertEquals(CatalogLinkResult.VERSION_LIMIT, assertFailsWith<CatalogLinkFailure> { tryEdit() }.result)
        assertEquals(limited, repo.snapshot())
    }

    @Test fun formUsesOneStoreRevisionForLinkNameAndColorAndHonorsCardLimit() {
        val card = customCard("Moje karta")
        driver.execute(null, "UPDATE card SET rev = $MAX_REV", 0)
        val cappedCard = repo.cards().single()
        val before = repo.snapshot()
        fun save(current: Card, shop: Store) =
            repo.saveCard(current.id, current, shop.id, "hm", "Rodinná karta", 56,
                "02", "NONE", "02", shop) { it }
        assertEquals(CatalogLinkResult.VERSION_LIMIT, assertFailsWith<CatalogLinkFailure> {
            save(cappedCard, repo.stores().single())
        }.result)
        assertEquals(before, repo.snapshot())

        driver.execute(null, "UPDATE store SET rev = ${MAX_REV - 1}", 0)
        val secondCard = repo.createCard(card.storeId, "2", "NONE", "2")
        val edited = save(secondCard, repo.stores().single())
        val linked = repo.stores().single()
        assertEquals(card.storeId, edited.storeId)
        assertEquals(secondCard.id, edited.id)
        assertEquals("02", edited.number)
        assertEquals(card.storeId, linked.id)
        assertEquals("hm", linked.chainId)
        assertEquals(56L, linked.colorArgb)
        assertEquals("Rodinná karta", linked.name)
        assertEquals(MAX_REV, linked.rev)
    }

    @Test fun staleCardRollsBackItsStoreLinkAndExplicitEdits() {
        val card = customCard("Moje karta")
        val shop = repo.stores().single()
        repo.editCard(card.id) { it.copy(note = "nová poznámka") }
        val before = repo.snapshot()
        assertFailsWith<StaleCardDraft> {
            repo.saveCard(card.id, card, shop.id, "hm", "Přejmenováno", 56, "2", "NONE", "2", shop) { it }
        }
        assertEquals(before, repo.snapshot())
    }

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

    @Test fun openingAtSyncLimitRecordsUseAndIncrementsLocalCount() {
        val card = customCard("U studánky")
        val edge = card.copy(rev = MAX_REV, updatedAt = latestSyncTime(millis))
        val before = repo.snapshot().copy(cards = listOf(edge))
        repo.restore(repo.preview(before, true), "limit", true) {}
        assertTrue(repo.usageCounts().isEmpty())
        val expected = edge.copy(lastUsedAt = millis)
        assertEquals(expected, repo.markCardUsed(card.id))
        assertEquals(before.copy(cards = listOf(expected)), repo.snapshot())
        assertEquals(mapOf(card.id.toString() to 1L), repo.usageCounts())
    }

    @Test fun openingOlderCopyPreservesEditedCodeAndMergesUseInBothDirections() {
        val card = customCard("U studánky")
        val common = repo.snapshot()
        val store = common.stores.single()
        fun saveCode(value: String) = repo.saveCard(card.id, repo.cards().single(), store.id, store.chainId,
            store.name, store.colorArgb, value, "CODE_128", value, store) { it }
        millis++
        repo.markCardUsed(card.id)
        millis += 10
        val editA = saveCode("002")
        val a = repo.snapshot()
        repo.restore(repo.preview(common, true), "device-b", true) {}
        millis += 10
        repo.markCardUsed(card.id)
        val b = repo.snapshot()
        val expected = editA.copy(lastUsedAt = millis)
        for ((local, remote) in listOf(a to b, b to a)) {
            assertEquals(expected, planRestore(local, remote, false, millis).after.cards.single())
        }
        assertEquals(a, planRestore(b, a, true, millis).after)
        millis += 10
        val editB = saveCode("003")
        assertEquals(editB, planRestore(a, repo.snapshot(), false, millis).after.cards.single())
        repo.restore(repo.preview(a, true), "device-a", true) {}
        repo.restore(repo.preview(b, false), "merged", false) {}
        assertEquals(expected, repo.cards().single())
        repo.deleteCard(card.id)
        assertEquals(null, repo.preview(b, false).after.cards.single().lastUsedAt)
    }

    @Test fun previewCountsOnlyContentChangesInBothModes() {
        val card = customCard("U studánky")
        val local = repo.snapshot()
        val remote = local.copy(cards = listOf(card.copy(lastUsedAt = millis + 10)))
        for (replace in listOf(false, true)) {
            assertEquals(Changes(0, 0, 0), repo.preview(remote, replace).sections[1])
            val edit = remote.copy(cards = listOf(remote.cards.single().copy(note = "nová", rev = card.rev + 1)))
            assertEquals(Changes(0, 1, 0), repo.preview(edit, replace).sections[1])
        }
    }

    @Test fun restoreWritesOnlyUseChangeAndRejectsPreviewStaleOnlyByUse() {
        val card = customCard("U studánky")
        val incoming = repo.snapshot().copy(cards = listOf(card.copy(lastUsedAt = millis)))
        repo.restore(repo.preview(incoming, false), "use") {}
        assertEquals(incoming, repo.snapshot())
        val stale = repo.preview(incoming, false)
        millis++
        val used = repo.markCardUsed(card.id)
        val failure = assertFailsWith<ImportFailure> { repo.restore(stale, "stale") { error("file switch") } }
        assertEquals(ImportIssue.STALE, failure.issue)
        assertEquals(used, repo.cards().single())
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
        millis++
        val used = repo.markCardUsed(a.id)
        assertEquals(millis, used.lastUsedAt)
        assertEquals(a.rev, used.rev)
        assertEquals(a.updatedAt, used.updatedAt)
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
