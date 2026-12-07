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
