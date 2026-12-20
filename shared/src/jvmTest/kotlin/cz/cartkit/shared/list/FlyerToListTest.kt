package cz.cartkit.shared.list

import cz.cartkit.shared.*
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.flyer.FlyerKey
import cz.cartkit.shared.flyer.NormRect
import kotlinx.serialization.json.*
import kotlin.test.*

class FlyerToListTest : ListDb() {
    private val draft = FlyerListDraft(FlyerKey("lidl", "01", "f"), ItemSource.FLYER_ITEM, null,
        null, "Křupky", 1990, "2026-12-10")
    private val useCase get() = FlyerToList(repo)

    @Test fun uncachedProductKeepsItsPageAndAreaWithoutAPhoto() {
        val product = draft.copy(page = 2, area = NormRect(.25, .25, .5, .5), productPageMissing = true)
        val row = useCase.add(list.id, product, "Lípa", "Zboží").item
        assertNull(row.photoPath)
        assertEquals(FlyerRef("f", 2, .25, .25, .75, .75, "lidl", "01"), row.flyerRef())
        assertFailsWith<IllegalArgumentException> {
            useCase.add(list.id, product.copy(source = ItemSource.FLYER_CROP), "Lípa", "Zboží")
        }
        assertEquals(listOf(row), repo.itemsForList(list.id))
    }

    @Test fun defaultsAndNewLists() {
        assertNull(useCase.defaultList("lidl"))
        val free = useCase.add(null, draft, "Lípa", "Zboží").item
        assertEquals("Lípa", repo.shoppingList(free.listId)?.name)
        assertEquals(ListKind.FREE, repo.shoppingList(free.listId)?.kind)
        val store = repo.createStore("U Lípy", 42).let { repo.editStore(it.id) { row -> row.copy(chainId = "lidl") } }
        millis++
        val older = repo.createShoppingList("Menší", ListKind.STORE, storeId = store.id)
        millis++
        val fresh = repo.shoppingList(useCase.add(null, draft, "Lípa", "Zboží").item.listId)!!
        assertEquals(store.id, fresh.storeId)
        millis++
        repo.createShoppingList("Poslední")
        val other = repo.createStore("Jiný obchod", 43)
        repo.createShoppingList("Cizí seznam", ListKind.STORE, storeId = other.id)
        assertEquals(fresh, useCase.defaultList("lidl"))
        repo.setArchived(fresh, true)
        assertEquals(older, useCase.defaultList("lidl"))
        repo.deleteShoppingList(older.id)
        assertNull(useCase.defaultList("lidl"))
        repo.shoppingLists().filterNot { it.archived }.forEach { repo.setArchived(it, true) }
        assertNull(useCase.defaultList("lidl"))
    }

    @Test fun emptyStoreListKeepsItsBranchAcrossChangesAndBackup() {
        val store = repo.createStore("U Lípy", 42).let { repo.editStore(it.id) { row -> row.copy(chainId = "kaufland") } }
        repo.selectBranch("kaufland", "3300", "Sever")
        val north = repo.createShoppingList("Víkend", ListKind.STORE, storeId = store.id)
        repo.selectBranch("kaufland", "3301", "Jih")
        millis++
        val south = repo.createShoppingList("Zítra", ListKind.STORE, storeId = store.id)
        assertEquals(south, useCase.defaultList("kaufland"))
        repo.selectBranch("kaufland", "3300", "Sever")
        assertEquals(north, useCase.defaultList("kaufland"))
        assertEquals(repo.snapshot(), decodeSnapshot(repo.snapshot().encode()))
        repo.setArchived(north, true)
        assertEquals(south, useCase.defaultList("kaufland"))
    }

    @Test fun fieldsSurviveEditsUndoAndBackup() {
        val added = useCase.add(list.id, draft.copy(name = "?!", quantity = "2.5"), "Lípa", "Položka z letáku Lípa").item
        assertEquals("Položka z letáku Lípa", added.text)
        val other = repo.createShoppingList("Další")
        val edited = repo.editListItem(added.id) { it.copy(text = "Upraveno") }
        val moved = repo.moveItem(edited, other.id)
        assertTrue(repo.setItemChecked(other.id, moved.id, true))
        assertTrue(repo.setItemChecked(other.id, moved.id, false))
        val dead = repo.deleteListItem(moved.id)!!
        assertEquals(UndoResult.RESTORED, repo.undoDelete(dead) { true })
        val stored = repo.listItem(moved.id)!!
        assertEquals(draft.key.chain, stored.flyerChainId)
        assertEquals(draft.key.branch, stored.flyerBranchId)
        assertEquals(draft.priceMinor, stored.offerPriceMinor)
        assertEquals(draft.validTo, stored.offerValidTo)
        assertEquals("2.5", stored.quantity)
        assertEquals(added.flyerRef(), stored.flyerRef())
        val original = repo.snapshot()
        val json = original.encode()
        assertEquals(original, decodeSnapshot(json).also { it.validate() })
        // Recreate a v1 pre-M4 record, including the old FLYER_CROP source without a chain.
        val doc = Json.parseToJsonElement(json).jsonObject
        val old = doc.getValue("items").jsonArray.single().jsonObject.toMutableMap()
        for (key in listOf("flyerChainId", "flyerBranchId", "offerPriceMinor", "offerValidTo")) old.remove(key)
        old["source"] = JsonPrimitive("FLYER_CROP")
        val oldDoc = JsonObject(doc + ("items" to JsonArray(listOf(JsonObject(old)))))
        val legacy = decodeSnapshot(oldDoc.toString()).also { it.validate() }.items.single()
        assertNull(legacy.flyerChainId)
        assertNull(legacy.flyerBranchId)
        assertNull(legacy.offerPriceMinor)
        assertNull(legacy.offerValidTo)
        val archived = repo.setArchived(other, true)
        val copy = repo.reuseList(archived, "Znovu", null) { _, _ -> null }
        val manual = repo.itemsForList(copy.id).single()
        assertEquals(ItemSource.MANUAL, manual.source)
        assertNull(manual.flyerChainId)
        assertNull(manual.flyerBranchId)
        assertNull(manual.offerPriceMinor)
        assertNull(manual.offerValidTo)
    }

    @Test fun shapeValidationAndRejectedTargets() {
        assertFailsWith<IllegalArgumentException> {
            useCase.add(list.id, draft.copy(area = NormRect(.1, .2, .3, .4), page = 2), "Test", "Zboží")
        }
        val row = useCase.add(list.id, draft, "Test", "Zboží").item
        val snapshot = repo.snapshot()
        for (invalid in listOf(row.copy(flyerChainId = "X"), row.copy(flyerChainId = "x".repeat(65)),
            row.copy(flyerBranchId = "a".repeat(65)), row.copy(offerValidTo = "2026-02-29"),
            row.copy(offerValidTo = null), row.copy(offerPriceMinor = -1), row.copy(offerPriceMinor = 10_000_000))) {
            assertFailsWith<IllegalArgumentException> { repo.editListItem(row.id) { invalid } }
            assertFailsWith<ImportFailure> { snapshot.copy(items = listOf(invalid)).validate() }
        }
        snapshot.copy(items = listOf(row.copy(flyerChainId = "future-1", offerPriceMinor = null))).validate()
        assertFailsWith<IllegalArgumentException> { useCase.add(null, draft.copy(key = draft.key.copy(chain = "future-1")), "X", "X") }
        assertEquals(snapshot, repo.snapshot())
        repo.setArchived(list, true)
        assertFailsWith<IllegalArgumentException> { useCase.add(list.id, draft, "X", "X") }
        repo.deleteShoppingList(list.id)
        assertFailsWith<IllegalArgumentException> { useCase.add(list.id, draft, "X", "X") }
        assertEquals(1, repo.listItems(true).size)
    }

    @Test fun offerEndsAtPragueMidnightAcrossClockChanges() {
        for ((last, valid, expired) in listOf(
            Triple("2026-03-28", "2026-03-28T22:59:59Z", "2026-03-28T23:00:00Z"),
            Triple("2026-03-29", "2026-03-29T21:59:59Z", "2026-03-29T22:00:00Z"),
            Triple("2026-10-25", "2026-10-25T22:59:59Z", "2026-10-25T23:00:00Z")
        )) {
            assertEquals(OfferState.VALID, offerState(last, valid))
            assertEquals(OfferState.EXPIRED, offerState(last, expired))
        }
    }
}
