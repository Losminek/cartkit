package cz.cartkit.shared.card

import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.Card
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** The JVM subclass supplies a fresh SQLite database for each common repository test. */
abstract class CustomerNumberRepositoryTest {
    protected abstract val repo: ShoppingRepository

    private fun save(customer: String, original: Card? = null): Card {
        val store = original?.let { row -> repo.stores().single { it.id == row.storeId } }
        return repo.saveCard(original?.id ?: Uuid.random(), original, store?.id, null, "Sad", 42,
            "0001", "NONE", "0001", store, customerNumber = customer) { it }
    }

    @Test fun savesSearchesEditsAndClearsCustomerNumber() {
        val first = save("  Č-0002  ")
        assertEquals("Č-0002", repo.cards().single().customerNumber)
        val rows = listOf(StoreCard(first, repo.stores().single()))
        assertEquals(rows, cardDirectory(rows, "c-0002", CardOrder.NAME))
        assertTrue(cardDirectory(rows, "c-9999", CardOrder.NAME).isEmpty())

        val edited = save("0".repeat(64), first)
        assertEquals("0".repeat(64), repo.cards().single().customerNumber)
        assertEquals(first.rev + 1, edited.rev)
        assertTrue(edited.updatedAt > first.updatedAt)
        save("  ", edited)
        assertNull(repo.cards().single().customerNumber)
    }

    @Test fun invalidNumberLeavesTheExistingCardUntouched() {
        val card = save("0002")
        for (invalid in listOf("1".repeat(65), "\n1", "12\r\n34", "12\u202834")) {
            assertFailsWith<IllegalArgumentException> { save(invalid, card) }
            assertEquals(card, repo.cards().single())
        }
        repo.deleteCard(card.id)
        assertNull(repo.cards(includeDeleted = true).single().customerNumber)
    }
}
