package cz.cartkit.shared

import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.backup.MAX_REV
import cz.cartkit.shared.backup.latestSyncTime
import cz.cartkit.shared.list.ItemPhoto
import cz.cartkit.shared.list.ListDb
import cz.cartkit.shared.list.withPhoto
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class DeletionUndoTest : ListDb() {
    private val photo = ItemPhoto("image", "thumb", "ab".repeat(32), PhotoSource.CAMERA)
    private fun replaceWith(change: (DataSnapshot) -> DataSnapshot) =
        repo.restore(repo.preview(change(repo.snapshot()), true), "edge", true) { }
    private fun delete(target: ShoppingList) = requireNotNull(repo.deleteShoppingListForUndo(target.id))
    /** A refused undo must leave every row as it was. */
    private fun assertRefused(expected: DeletionUndo, deletion: ListDeletion) {
        val before = repo.snapshot()
        assertEquals(expected, repo.undoListDeletion(deletion) { true })
        assertEquals(before, repo.snapshot())
    }
    private fun storeList(): ShoppingList {
        val store = repo.createStore("U dubu", 42)
        return repo.createShoppingList("Na pátek", ListKind.STORE, store.id, budgetMinor = 50_000)
    }
    private fun template(name: String = "Základ") = repo.saveAsTemplate(list, name) { _, _ -> null }

    @DataProvider(name = "kind") fun kinds() = arrayOf(arrayOf("active"), arrayOf("archived"), arrayOf("template"))

    @Test(dataProvider = "kind") fun listReturnsWithEveryFieldAndOnlyItsOwnItems(kind: String) {
        val source = storeList()
        repo.createListItem(source.id, "Čaj") { it.withPhoto(photo).copy(quantity = "2", unit = "ks", note = "zelený") }
        repo.createListItem(source.id, "Voda") { it.copy(checked = kind != "template") }
        val target = if (kind == "template") repo.saveAsTemplate(source, "Základ") { _, _ -> photo } else source
        val gone = if (kind == "template") null else repo.deleteListItem(repo.createListItem(source.id, "Dřívější").id)
        if (kind == "archived") repo.editShoppingList(target.id) { it.copy(archived = true) }
        val list = requireNotNull(repo.shoppingList(target.id))
        val items = repo.itemsForList(target.id)
        millis += 1000

        val deletion = delete(list)
        assertTrue(repo.itemsForList(list.id).isEmpty())
        assertEquals("", repo.shoppingList(list.id)?.name)
        assertEquals(DeletionUndo.RESTORED, repo.undoListDeletion(deletion) { true })

        val restored = requireNotNull(repo.shoppingList(list.id))
        assertTrue(restored.updatedAt > list.updatedAt)
        assertEquals(list.copy(rev = list.rev + 2, updatedAt = restored.updatedAt), restored)
        val rows = repo.itemsForList(list.id)
        assertEquals(items.map { it.copy(rev = it.rev + 2, updatedAt = 0) }, rows.map { it.copy(updatedAt = 0) })
        assertTrue(rows.zip(items).all { (new, old) -> new.updatedAt > old.updatedAt })
        if (gone != null) assertEquals(gone, repo.listItem(gone.id))
        assertRefused(DeletionUndo.CHANGED, deletion)
    }

    @Test fun missingPhotoIsClearedAndReported() {
        val row = repo.createListItem(list.id, "Sůl") { it.withPhoto(photo) }
        val deletion = delete(list)
        assertEquals(DeletionUndo.RESTORED_WITHOUT_PHOTO, repo.undoListDeletion(deletion) { false })
        assertNull(repo.listItem(row.id)?.photoPath)
    }

    @Test fun listOfAVanishedStoreIsRefused() {
        val list = storeList()
        repo.createListItem(list.id, "Čaj")
        val deletion = delete(list)
        repo.deleteStore(requireNotNull(list.storeId))
        assertRefused(DeletionUndo.STORE_GONE, deletion)
    }

    @Test fun templateRespectsTheLimitAgain() {
        repo.createListItem(list.id, "Čaj")
        val first = template()
        val deletion = delete(first)
        repeat(FieldLimits.TEMPLATES) { template("Šablona $it") }
        assertRefused(DeletionUndo.TEMPLATE_LIMIT, deletion)
        repo.deleteShoppingList(repo.templates().first().id)
        assertEquals(DeletionUndo.RESTORED, repo.undoListDeletion(deletion) { true })
        assertEquals(FieldLimits.TEMPLATES, repo.templates().size)
    }

    @DataProvider(name = "childChange") fun childChanges() = arrayOf<Array<Any>>(
        arrayOf("revision", { row: ListItem -> row.copy(rev = row.rev + 1) }),
        arrayOf("text", { row: ListItem -> row.copy(text = "Jiné") }),
        arrayOf("position", { row: ListItem -> row.copy(position = row.position + 5) }),
    )

    @Test(dataProvider = "childChange") fun oneChangedItemRefusesTheWholeList(name: String, change: (ListItem) -> ListItem) {
        repo.createListItem(list.id, "Čaj")
        val changed = repo.createListItem(list.id, "Voda")
        val deletion = delete(list)
        replaceWith { data -> data.copy(items = data.items.map { if (it.id == changed.id) change(it) else it }) }
        assertNotNull(repo.listItem(changed.id)?.deletedAt, name)
        assertRefused(DeletionUndo.CHANGED, deletion)
    }

    @Test fun expiredItemsRefuseTheWholeList() {
        repo.createListItem(list.id, "Čaj")
        val deletion = delete(list)
        millis += 8L * 24 * 60 * 60 * 1000
        repo.scrubTombstones(millis)
        assertRefused(DeletionUndo.CHANGED, deletion)
    }

    @Test fun snapshotAfterTheClockMovesBackDoesNotBlockUndo() {
        repo.createListItem(list.id, "Čaj")
        val deletion = delete(list)
        millis -= 1000
        assertEquals(millis, repo.snapshot().items.single().deletedAt)
        assertEquals(DeletionUndo.RESTORED, repo.undoListDeletion(deletion) { true })
    }

    @Test fun failureAtAnItemRollsBackTheRestoredList() {
        val year = latestSyncTime(0)
        repo.createListItem(list.id, "Čaj")
        val late = repo.createListItem(list.id, "Voda")
        replaceWith { data -> data.copy(items = data.items.map { if (it.id == late.id) it.copy(updatedAt = millis + year - 10) else it }) }
        val deletion = delete(list)
        // The clock moves back after the deletion, so only the later item has no valid successor any more.
        millis -= 1000
        val before = repo.shoppingLists(true) to repo.listItems(true)
        assertFailsWith<cz.cartkit.shared.backup.ImportFailure> { repo.undoListDeletion(deletion) { true } }
        assertEquals(before, repo.shoppingLists(true) to repo.listItems(true))
    }

    @Test fun lastRevisionIsDeletedWithoutAnUndo() {
        val store = repo.createStore("U dubu", 42)
        val item = repo.createListItem(list.id, "Čaj")
        val parent = repo.createShoppingList("Hrana")
        val reminder = repo.createReminder(store.id, 1, 540)
        val term = repo.watch.createTerm("máslo")
        val last = MAX_REV - 1
        replaceWith { data -> data.copy(
            lists = data.lists.map { if (it.id == parent.id) it.copy(rev = last) else it },
            items = data.items.map { if (it.id == item.id) it.copy(rev = last) else it },
            reminders = data.reminders.map { it.copy(rev = last) }, watchTerms = data.watchTerms.map { it.copy(rev = last) }) }
        assertNull(repo.deleteShoppingListForUndo(parent.id))
        assertNull(repo.deleteShoppingListForUndo(list.id))
        assertNull(repo.deleteReminderForUndo(reminder.id, last))
        assertNull(repo.watch.deleteTermForUndo(term.id, last))
        assertTrue(repo.shoppingLists().isEmpty() && repo.reminders().isEmpty() && repo.watch.terms().isEmpty())
    }

    @Test fun reminderReturnsWithItsRuleUnlessItsStoreIsGone() {
        val store = repo.createStore("U dubu", 42)
        for (enabled in listOf(true, false)) {
            val rule = repo.createReminder(store.id, 33, 540, enabled)
            val deletion = requireNotNull(repo.deleteReminderForUndo(rule.id, rule.rev))
            assertTrue(repo.reminders().isEmpty())
            assertEquals(DeletionUndo.RESTORED, repo.undoReminderDeletion(deletion))
            val restored = repo.reminders().single()
            assertTrue(restored.updatedAt > rule.updatedAt)
            assertEquals(rule.copy(rev = rule.rev + 2, updatedAt = restored.updatedAt), restored)
            assertEquals(DeletionUndo.CHANGED, repo.undoReminderDeletion(deletion))
            repo.deleteReminder(rule.id)
        }
        val rule = repo.createReminder(store.id, 33, 540)
        assertFailsWith<IllegalStateException> { repo.deleteReminderForUndo(rule.id, rule.rev + 1) }
        val deletion = requireNotNull(repo.deleteReminderForUndo(rule.id))
        repo.deleteStore(store.id)
        val before = repo.snapshot()
        assertEquals(DeletionUndo.STORE_GONE, repo.undoReminderDeletion(deletion))
        assertEquals(before, repo.snapshot())
    }

    @Test fun termReturnsWithItsFilterUnlessLimitOrDuplicateForbidsIt() {
        val watch = repo.watch
        for (enabled in listOf(true, false)) {
            val created = watch.createTerm("Máslo", listOf("penny", "lidl"))
            val term = if (enabled) created else watch.setTermEnabled(created.id, false)
            val deletion = requireNotNull(watch.deleteTermForUndo(term.id, term.rev))
            assertTrue(watch.terms().isEmpty())
            assertEquals(DeletionUndo.RESTORED, watch.undoTermDeletion(deletion))
            val restored = watch.terms().single()
            assertTrue(restored.updatedAt > term.updatedAt)
            assertEquals(term.copy(rev = term.rev + 2, updatedAt = restored.updatedAt), restored)
            assertEquals(DeletionUndo.CHANGED, watch.undoTermDeletion(deletion))
            watch.deleteTerm(term.id)
        }
        val term = watch.createTerm("Máslo")
        val deletion = requireNotNull(watch.deleteTermForUndo(term.id))
        val same = watch.createTerm("maslo")
        fun refused(expected: DeletionUndo) {
            val before = repo.snapshot()
            assertEquals(expected, watch.undoTermDeletion(deletion))
            assertEquals(before, repo.snapshot())
        }
        refused(DeletionUndo.TERM_EXISTS)
        watch.deleteTerm(same.id)
        repeat(FieldLimits.WATCH_TERMS) { watch.createTerm("výraz $it") }
        refused(DeletionUndo.TERM_LIMIT)
    }
}
