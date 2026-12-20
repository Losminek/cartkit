package cz.cartkit.shared.list

import cz.cartkit.shared.ListKind
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ListDirectoryTest : ListDb() {
    @Test fun historyCountsDeletedAndCheckedUsesLatestCategoryAndWordStarts() {
        val base = repo.createListItem(list.id, "Rohlíky")
        fun row(text: String, time: Long, category: String? = null) =
            base.copy(id = Uuid.random(), text = text, updatedAt = time, category = category)
        val history = listOf(row("Mléko", 1, "Staré"), row("mléko", 5, "Nové").copy(deletedAt = 5),
            row("Žitné rohlíky", 4).copy(checked = true), base.copy(updatedAt = 3))
        assertEquals(listOf(Suggestion("mléko", "Nové")), suggestions(history, emptyList(), "mlek"))
        assertEquals(listOf("Žitné rohlíky", "Rohlíky"), suggestions(history, emptyList(), "ROHL").map { it.text })
        assertEquals(emptyList(), suggestions(history, emptyList(), "ohl"))
        assertEquals(listOf("mléko", "Žitné rohlíky"), suggestions(history, listOf(base), "").map { it.text })
    }

    @Test fun lastTwoThousandOnlyWithEightAlphabeticalTies() {
        val base = repo.createListItem(list.id, "Čaj")
        val history = List(2000) { i -> base.copy(id = Uuid.random(), text = "P" + i % 10, updatedAt = 10) } +
            base.copy(text = "Staré", updatedAt = 9)
        assertTrue(suggestions(history, emptyList(), "star").isEmpty())
        assertEquals((0..7).map { "P" + it }, suggestions(history, emptyList(), "").map { it.text })
    }

    @Test fun databaseHistoryIncludesCheckedAndDeletedInItsLastTwoThousand() {
        val first = repo.createListItem(list.id, "Čaj")
        val rows = List(2001) { n -> first.copy(id = Uuid.random(), updatedAt = first.updatedAt + n,
            deletedAt = if (n == 2000) first.updatedAt + n else null, checked = n == 1999) }
        val incoming = repo.snapshot().copy(items = rows)
        millis = rows.last().updatedAt
        repo.restore(repo.preview(incoming, true), "history", true) {}
        assertEquals(rows.reversed().take(2000), repo.itemHistory())
    }

    @Test fun storeHistoryPrecedesGlobalEvenWhenFilteredRowsAreNewer() {
        val shop = repo.createStore("U Lípy", 42)
        val current = repo.createShoppingList("Dnes", ListKind.STORE, shop.id)
        val past = repo.createShoppingList("Včera", ListKind.STORE, shop.id)
        val bought = repo.createListItem(past.id, "Čaj") { it.copy(checked = true, category = "Nápoje") }
        val template = repo.saveAsTemplate(past, "Šablona") { _, _ -> null }
        // Also cover a checked item in an imported template and a live child of a tombstoned parent.
        driver.execute(null, "UPDATE listItem SET checked = 1, text = 'Šablonový' WHERE listId = ?", 1) {
            bindString(0, template.id.toString())
        }
        val removed = repo.createShoppingList("Smazaný", ListKind.STORE, shop.id)
        repo.createListItem(removed.id, "Zrušený") { it.copy(checked = true) }
        driver.execute(null, "UPDATE shoppingList SET deletedAt = updatedAt WHERE id = ?", 1) {
            bindString(0, removed.id.toString())
        }
        repo.deleteListItem(repo.createListItem(past.id, "Smazaný") { it.copy(checked = true) }.id)
        repo.createListItem(past.id, "Nezakoupený")
        repo.setArchived(past, true)
        val basket = repo.createListItem(current.id, "Košík") { it.copy(checked = true) }
        repeat(3) { repo.createListItem(list.id, "Globální") }
        val priority = repo.storePurchaseHistory(shop.id)
        assertEquals(setOf(bought.id, basket.id), priority.map { it.id }.toSet())
        val history = repo.itemHistory()
        val chips = suggestions(history, repo.itemsForList(current.id), "", priority)
        assertEquals(setOf("Čaj", "Košík"), chips.take(2).map { it.text }.toSet())
        assertEquals("Globální", chips[2].text)
        assertEquals(7, chips.map { it.text }.distinct().size)
        assertEquals(7, chips.size)
        assertEquals("Globální", suggestions(history, emptyList(), "").first().text)
        assertEquals(listOf(Suggestion("Čaj", "Nápoje")), suggestions(history, emptyList(), "caj", priority))
    }

    @Test fun storePurchaseBeyondTwoThousandOtherStoreRowsIsStillSuggested() {
        val shop = repo.createStore("První", 42)
        val other = repo.createStore("Druhý", 43)
        val target = repo.createShoppingList("Dnes", ListKind.STORE, shop.id)
        val foreign = repo.createShoppingList("Jinde", ListKind.STORE, other.id)
        val bought = repo.createListItem(target.id, "Vzácný čaj") { it.copy(checked = true) }
        val unchecked = List(2000) { i -> bought.copy(id = Uuid.random(), text = "Rýže", checked = false,
            updatedAt = bought.updatedAt + i + 1) }
        val newer = List(2000) { i -> bought.copy(id = Uuid.random(), listId = foreign.id, text = "Med",
            updatedAt = unchecked.last().updatedAt + i + 1) }
        millis = newer.last().updatedAt
        val snapshot = repo.snapshot().copy(items = listOf(bought) + unchecked + newer)
        repo.restore(repo.preview(snapshot, true), "store-history", true) {}
        val global = repo.itemHistory()
        assertFalse(global.any { it.id == bought.id })
        assertEquals(listOf("Vzácný čaj", "Med"), suggestions(global, listOf(bought), "",
            repo.storePurchaseHistory(shop.id)).map { it.text })
    }

    @Test fun overviewUsesLocalDayAndSeparatesArchive() {
        val today = Instant.parse("2026-12-04T23:30:00Z").atZone(ZoneId.of("Europe/Prague")).toLocalDate().toString()
        val shop = repo.createStore("U Lípy", 42)
        val store = repo.createShoppingList("Moje", ListKind.STORE, shop.id)
        val past = repo.createShoppingList("Včera", ListKind.DAY, date = "2026-12-04")
        val now = repo.createShoppingList("Dnes", ListKind.DAY, date = today)
        val next = repo.createShoppingList("Potom", ListKind.DAY, date = "2026-12-06")
        val archived = repo.setArchived(next, true)
        millis += 10
        val new = repo.createShoppingList("Volný")
        repo.createListItem(list.id, "Mléko")
        repo.createListItem(list.id, "Čaj") { it.copy(checked = true) }
        val summaries = listOverview(repo.shoppingLists(), repo.stores(), repo.listItems(), today)
        assertEquals(summaries, repo.overview(today))
        assertEquals(listOf(now, store, new, list, past, archived), summaries.map { it.list })
        assertEquals(listOf(past), summaries.filter { it.past }.map { it.list })
        val free = summaries.single { it.list == list }
        assertEquals(1, free.remaining)
        assertEquals(2, free.total)
    }
}
