package cz.cartkit.shared.list

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.backup.*
import cz.cartkit.shared.model.ListItem
import kotlin.test.*
import kotlin.time.Instant
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ListTemplatesTest : ListDb() {
    private val noPhoto: (ListItem, Uuid) -> ItemPhoto? = { _, _ -> error("unexpected photo") }

    @Test fun storeTemplateMergesOnlyMissingUncheckedNamesAndKeepsTargetBudget() {
        val store = repo.createStore("U Lípy", 42)
        val source = repo.createShoppingList("Víkend", ListKind.STORE, store.id, budgetMinor = 120_00L)
        val cheese = repo.createListItem(source.id, "Sýr") { it.copy(offerPriceMinor = 4990) }
        val tea = repo.createListItem(source.id, "Čaj") { it.copy(quantity = "2", unit = "ks") }
        repo.setItemChecked(source.id, tea.id, true)
        val template = repo.saveAsTemplate(source, "Týden", copyPhoto = noPhoto)
        assertTrue(template.template && template.archived)
        assertNotEquals(source.id, template.id)
        assertEquals(120_00L, template.budgetMinor)
        val items = repo.itemsForList(template.id)
        assertTrue(items.none { it.checked || it.id == tea.id || it.id == cheese.id || it.offerPriceMinor != null })
        repo.editListItem(cheese.id) { it.copy(text = " SYR ") }
        repo.editShoppingList(source.id) { it.copy(budgetMinor = 5000) }
        val result = repo.createFromTemplate(template, noPhoto)
        assertEquals(source.id, result.list.id)
        assertEquals(5000L, result.list.budgetMinor)
        assertEquals(1, result.added)
        assertEquals(1, result.skipped)
        assertEquals("2", repo.itemsForList(source.id).single { it.text == "Čaj" && !it.checked }.quantity)
        assertEquals(0, repo.createFromTemplate(template, noPhoto).added)
        val archived = repo.setArchived(result.list, true)
        assertEquals(5000L, repo.reuseList(archived, "Kopie", null, noPhoto).budgetMinor)
    }

    @Test fun templateIsExcludedFromTargetsAndArchiveAndKeepsStoreInUse() {
        val store = repo.createStore("Vlastní", 1)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        val source = repo.createShoppingList("Obchod", ListKind.STORE, store.id)
        repo.createListItem(source.id, "Čaj")
        val template = repo.saveAsTemplate(source, "Šablona", copyPhoto = noPhoto)
        repo.deleteShoppingList(source.id)
        val item = repo.itemsForList(template.id).single()
        assertFalse(repo.setItemChecked(template.id, item.id, true))
        assertTrue(repo.overview("2026-12-11").none { it.list.id == template.id })
        val summary = repo.overview("2026-12-11", includeTemplates = true).single { it.list.template }
        assertEquals(template, summary.list)
        assertEquals(store.id, summary.store?.id)
        assertEquals(1, summary.total)
        assertEquals(listOf(template), repo.templates())
        assertNull(defaultFlyerTarget(repo.shoppingLists(), setOf(store.id), null))
        assertTrue(repo.reminderTargets(store.id)!!.lists.isEmpty())
        assertTrue(repo.reminderTargets(store.id)!!.counts.isEmpty())
        assertFailsWith<IllegalArgumentException> { repo.setArchived(template, false) }
        assertFailsWith<IllegalArgumentException> { repo.reuseList(template, "Archiv", null, noPhoto) }
        assertFailsWith<IllegalArgumentException> { repo.importList(ListPreview(null, listOf(SharedItem("Sůl")), 0), template.id, "X") }
        val otherRow = repo.createListItem(list.id, "Čaj")
        assertFailsWith<IllegalArgumentException> { repo.moveItem(otherRow, template.id) }
        repo.deleteCard(card.id)
        assertTrue(repo.stores().any { it.id == store.id })
        val newList = repo.createFromTemplate(template, noPhoto).list
        assertEquals(store.id, newList.storeId)
        assertFalse(newList.archived || newList.template)
        assertEquals(listOf("Čaj"), repo.itemsForList(newList.id).map { it.text })
    }

    @Test fun replacementUsesNewIdsAndScrubsOldListAndTombstonesChildren() {
        repo.createListItem(list.id, "A")
        val source = repo.editShoppingList(list.id) { it.copy(budgetMinor = 1) }
        val old = repo.saveAsTemplate(source, "A", copyPhoto = noPhoto)
        val item = repo.itemsForList(old.id).single()
        repo.createListItem(source.id, "B")
        val renamed = repo.editShoppingList(old.id, old) { it.copy(name = "Původní") }
        assertFailsWith<StaleListDraft> { repo.saveAsTemplate(source, "B", old, noPhoto) }
        val next = repo.saveAsTemplate(source, "B", renamed, noPhoto)
        assertNotEquals(old.id, next.id)
        assertEquals(listOf(next), repo.templates())
        assertEquals(2, repo.itemsForList(next.id).size)
        val deleted = assertNotNull(repo.shoppingList(old.id))
        assertNotNull(deleted.deletedAt)
        assertFalse(deleted.template)
        assertNull(deleted.budgetMinor)
        assertNotNull(repo.listItem(item.id)?.deletedAt)
        repo.deleteShoppingList(next.id)
        assertTrue(repo.templates().isEmpty())
    }

    @Test fun replacingAtTheTemplateLimitKeepsFiftyLiveTemplates() {
        val first = repo.saveAsTemplate(list, "První", copyPhoto = noPhoto)
        repeat(49) { repo.saveAsTemplate(list, "Další $it", copyPhoto = noPhoto) }
        assertFailsWith<IllegalArgumentException> { repo.saveAsTemplate(list, "Navíc", copyPhoto = noPhoto) }
        repo.saveAsTemplate(list, "Náhrada", first, noPhoto)
        assertEquals(50, repo.templates().size)
    }

    @Test fun restoreAndMergeKeepAllTemplatesAboveTheCreationLimit() {
        val first = repo.saveAsTemplate(list, "První", copyPhoto = noPhoto)
        val incoming = (1..51).map { first.copy(id = Uuid.random(), name = "Šablona $it") }
        val backup = DataSnapshot(lists = incoming)
        for (replace in listOf(false, true)) {
            repo.restore(repo.preview(backup, replace), "templates-$replace", replace) {}
            val expected = if (replace) incoming else incoming + first
            assertEquals(expected.toSet(), repo.templates().toSet())
            val source = repo.createShoppingList("Zdroj")
            assertFailsWith<IllegalArgumentException> { repo.saveAsTemplate(source, "Navíc", copyPhoto = noPhoto) }
        }
    }

    @Test fun dayUsesPragueDateAndStoreUsesCurrentBranch() {
        millis = Instant.parse("2026-12-11T23:30:00Z").toEpochMilliseconds()
        val day = repo.createShoppingList("Den", ListKind.DAY, date = "2026-12-01", budgetMinor = 1)
        val dayTemplate = repo.saveAsTemplate(day, "Šablona", copyPhoto = noPhoto)
        val newDay = repo.createFromTemplate(dayTemplate, noPhoto).list
        assertEquals("2026-12-12", newDay.date)
        assertEquals(1L, newDay.budgetMinor)
        repo.selectBranch("kaufland", "001", "Sever")
        val source = repo.createStoreList("Nákup", null, "kaufland", "Obchod", 42)
        repo.selectBranch("kaufland", "002", "Jih")
        val template = repo.saveAsTemplate(source, "Stejný obchod", copyPhoto = noPhoto)
        assertEquals("001", template.branchId)
        repo.setArchived(source, true)
        assertEquals("002", repo.createFromTemplate(template, noPhoto).list.branchId)
    }

    @Test fun backupDefaultsMatchTheExactLegacyDocumentAndNewFieldsRoundTrip() {
        val snapshot = repo.snapshot()
        val legacy = """{"stores":[],"cards":[],"lists":[{"id":"${list.id}","createdAt":$millis,"updatedAt":$millis,"deletedAt":null,"rev":1,"name":"Nákup","kind":"FREE","storeId":null,"date":null,"archived":false}],"items":[]}"""
        assertEquals(legacy, snapshot.encode())
        assertEquals(legacy, buildString { snapshot.writeJson { append(it) } })
        assertEquals(snapshot, decodeSnapshot(legacy))
        for (invalid in listOf(0L, -1L, 10_000_000L)) {
            assertFailsWith<IllegalArgumentException> { repo.editShoppingList(list.id) { it.copy(budgetMinor = invalid) } }
            assertFailsWith<ImportFailure> { snapshot.copy(lists = listOf(list.copy(budgetMinor = invalid))).validate() }
        }
        assertFailsWith<ImportFailure> { snapshot.copy(lists = listOf(list.copy(template = true))).validate() }
        val source = repo.editShoppingList(list.id) { it.copy(budgetMinor = 9_999_999) }
        repo.saveAsTemplate(source, "Rozpočet", copyPhoto = noPhoto)
        val expected = repo.snapshot()
        val encoded = buildString { expected.writeJson { append(it) } }
        assertTrue("\"template\":true" in encoded)
        assertTrue("\"budgetMinor\":9999999" in encoded)
        assertEquals(expected, decodeSnapshot(encoded))
        repo.editShoppingList(list.id) { it.copy(budgetMinor = null) }
        assertNull(repo.shoppingList(list.id)?.budgetMinor)
    }
}
