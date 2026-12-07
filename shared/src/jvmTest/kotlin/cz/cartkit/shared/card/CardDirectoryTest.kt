package cz.cartkit.shared.card

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.ShoppingRepository
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.test.assertEquals
import org.testng.annotations.Test

class CardDirectoryTest {
    @Test fun orderingAndAccentInsensitiveSearch() {
        JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).use { driver ->
            NakupyDatabase.Schema.create(driver)
            val clock = object : Clock { override fun now() = Instant.fromEpochMilliseconds(1000) }
            val repo = ShoppingRepository(driver, clock)
            fun row(name: String, number: String): StoreCard {
                val store = repo.createStore(name, 0)
                return StoreCard(repo.createCard(store.id, number, "NONE", number), store)
            }
            val a = row("Lípa", "001")
            val b = row("Žlutý", "002")
            val c = row("A", "003")
            val rows = listOf(a.copy(card = a.card.copy(note = "Žlutý")),
                b.copy(card = b.card.copy(favorite = true)), c.copy(card = c.card.copy(lastUsedAt = 10)),
                c.copy(card = c.card.copy(deletedAt = 12)))
            fun numbers(query: String, order: CardOrder = CardOrder.RECENT) =
                cardDirectory(rows, query, order).map { it.card.number }
            assertEquals(listOf("002","003","001"), numbers(""))
            assertEquals(listOf("001"), numbers("lipa"))
            assertEquals(listOf("002","001"), numbers("ZLUTY"))
            assertEquals(listOf("003"), numbers("003"))
            assertEquals(listOf("003","001","002"), numbers("", CardOrder.NAME))
            val ties = listOf(a, b.copy(store = a.store))
            for (order in CardOrder.entries) {
                assertEquals(ties.map { it.card.id }.sorted(), cardDirectory(ties, "", order).map { it.card.id })
            }
        }
    }

    @Test fun contrastUsesRelativeLuminance() {
        // Black:white contrast ratios (against each background): white 21:1, black 1:21,
        // #777 4.69:4.48, red 5.25:4.00 and blue 2.44:8.59.
        for ((color, dark) in mapOf(0xffffffffL to true, 0xff000000 to false, 0xff777777 to true,
            0xffff0000 to true, 0xff0000ff to false)) assertEquals(dark, darkInk(color))
    }
}
