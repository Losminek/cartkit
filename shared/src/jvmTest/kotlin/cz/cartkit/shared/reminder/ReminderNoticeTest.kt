package cz.cartkit.shared.reminder

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.list.ListDb
import cz.cartkit.shared.model.ShoppingList
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ReminderNoticeTest : ListDb() {
    @Test fun requiresPendingStoreListsAndChoosesSingleListOrOverview() {
        val store = repo.createStore("U dubu", 42)
        val first = repo.createShoppingList("Sobota", ListKind.STORE, store.id)
        val second = first.copy(id = Uuid.random(), name = "Neděle")
        val counts = mapOf(first.id to 3L, second.id to 2L)
        fun notice(vararg rows: ShoppingList) = reminderNotice(store, rows.toList(), counts, emptyList())
        assertNull(notice())
        for (invalid in listOf(first.copy(deletedAt = 1), first.copy(archived = true), first.copy(storeId = Uuid.random()),
            first.copy(kind = ListKind.FREE), first.copy(kind = ListKind.DAY))) assertNull(notice(invalid))
        assertNull(reminderNotice(store, listOf(first), mapOf(first.id to 0L), emptyList()))
        assertNull(reminderNotice(store.copy(deletedAt = 1), listOf(first), counts, emptyList()))
        assertEquals(ReminderNotice(first.id, 3, null), notice(first))
        assertEquals(ReminderNotice(null, 5, null), notice(first, second))
    }

    @Test fun cardPriorityIsLastUsePositionThenId() {
        val store = repo.createStore("U dubu", 42)
        val list = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
        val base = repo.createCard(store.id, "1", "NONE", "1")
        val first = base.copy(id = Uuid.parse("00000000-0000-4000-8000-000000000001"), position = 1, lastUsedAt = 12)
        val second = first.copy(id = Uuid.parse("00000000-0000-4000-8000-000000000002"))
        val cards = listOf(second, first.copy(id = Uuid.random(), position = 2),
            base.copy(lastUsedAt = 10), base, first, base.copy(deletedAt = 1, lastUsedAt = 20),
            base.copy(storeId = Uuid.random(), lastUsedAt = 30))
        assertEquals(first.id, reminderNotice(store, listOf(list), mapOf(list.id to 1L), cards)?.cardId)
    }
}
