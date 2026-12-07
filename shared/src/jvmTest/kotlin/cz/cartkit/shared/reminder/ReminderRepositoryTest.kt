package cz.cartkit.shared.reminder

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.list.ListDb
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ReminderRepositoryTest : ListDb() {
    @Test fun revisionsAndReferencedStoreProtectionWithClockRollback() {
        val store = repo.createStore("U dubu", 42)
        val rule = repo.createReminder(store.id, 33, 540)
        assertEquals(1L, rule.rev)
        assertEquals(millis, rule.createdAt)
        assertEquals(millis, rule.updatedAt)
        millis += 5000
        val edited = repo.editReminder(rule.id, rule.rev) { it.copy(minuteOfDay = 550) }
        assertEquals(rule.copy(minuteOfDay = 550, updatedAt = millis, rev = 2), edited)
        assertFailsWith<IllegalStateException> { repo.editReminder(rule.id, rule.rev) { it } }
        assertFailsWith<IllegalStateException> { repo.editReminder(rule.id) { rule } }
        millis -= 10000
        val disabled = repo.setReminderEnabled(rule.id, false, edited.rev)
        assertEquals(edited.copy(enabled = false, updatedAt = edited.updatedAt + 1, rev = 3), disabled)
        repo.deleteReminder(rule.id, disabled.rev)
        val stamp = disabled.updatedAt + 1
        val dead = disabled.copy(deletedAt = stamp, updatedAt = stamp, rev = 4)
        assertEquals(dead, repo.reminders(true).single())
        assertTrue(repo.reminders().isEmpty())

        val second = repo.createReminder(store.id, 1, 0)
        val third = repo.createReminder(store.id, 64, 1439, enabled = false)
        val other = repo.createStore("U javoru", 24)
        val surviving = repo.createReminder(other.id, 1, 0)
        assertNotEquals(rule.id, second.id)
        assertFailsWith<IllegalArgumentException> { repo.deleteStore(store.id) }
        assertEquals(setOf(second, third, surviving), repo.reminders().toSet())
        repo.deleteReminder(second.id, second.rev)
        assertFailsWith<IllegalArgumentException> { repo.deleteStore(store.id) }
        repo.deleteReminder(third.id, third.rev)
        repo.deleteStore(store.id)
        assertEquals(listOf(surviving), repo.reminders())
        val rows = repo.reminders(true).associateBy { it.id }
        assertEquals(dead, rows[rule.id])
        for (row in listOf(second, third)) {
            val deleted = rows.getValue(row.id)
            assertNotNull(deleted.deletedAt)
            assertEquals(deleted.deletedAt, deleted.updatedAt)
            assertTrue(deleted.updatedAt > row.updatedAt)
            assertEquals(row.rev + 1, deleted.rev)
        }
        for (invalid in listOf(store.id, Uuid.random())) {
            assertFailsWith<IllegalArgumentException> { repo.createReminder(invalid, 1, 0) }
            assertFailsWith<IllegalArgumentException> { repo.editReminder(surviving.id) { it.copy(storeId = invalid) } }
            assertNull(repo.reminderTargets(invalid))
        }
    }

    @Test fun targetsReadOnlyThisStoresCurrentListsCardsAndUncheckedCounts() {
        val store = repo.createStore("U dubu", 42)
        val other = repo.createStore("U javoru", 24)
        val active = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
        repo.createListItem(active.id, "Čaj")
        repo.createListItem(active.id, "Voda") { it.copy(checked = true) }
        repo.deleteListItem(repo.createListItem(active.id, "Máslo").id)
        val archived = repo.createShoppingList("Archiv", ListKind.STORE, store.id)
        repo.createListItem(archived.id, "Čaj")
        repo.editShoppingList(archived.id) { it.copy(archived = true) }
        repo.deleteShoppingList(repo.createShoppingList("Původní", ListKind.STORE, store.id).id)
        repo.createShoppingList("Jiný", ListKind.STORE, other.id)
        val card = repo.createCard(store.id, "1", "NONE", "1")
        repo.createCard(other.id, "2", "NONE", "2")
        repo.deleteCard(repo.createCard(store.id, "3", "NONE", "3").id)
        assertEquals(ReminderTargets(store, listOf(active), mapOf(active.id to 1L), listOf(card)),
            repo.reminderTargets(store.id))
    }
}
