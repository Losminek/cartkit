package cz.cartkit.shared.watch

import cz.cartkit.shared.list.ListDb
import kotlin.test.*

class WatchRepositoryTest : ListDb() {
    @Test fun revisionsLimitsAndCanonicalFilters() {
        val watch = repo.watch
        val row = watch.createTerm(" Máslo ", listOf("penny", "lidl", "lidl"))
        assertEquals("lidl,penny", row.chains)
        assertEquals(millis, row.createdAt)
        assertEquals(millis, row.updatedAt)
        assertEquals(1L, row.rev)
        assertFailsWith<IllegalArgumentException> { watch.createTerm(" maslo ", listOf("lidl", "penny")) }
        millis -= 100
        val edit = watch.editTerm(row.id, row.rev) { it.copy(text = "Máslo české") }
        val off = watch.setTermEnabled(row.id, false, edit.rev)
        assertFailsWith<IllegalStateException> { watch.editTerm(row.id, edit.rev) { it } }
        assertFailsWith<IllegalStateException> { watch.editTerm(row.id) { row } }
        watch.deleteTerm(row.id, off.rev)
        val dead = watch.terms(true).single()
        assertEquals(4L, dead.rev)
        assertEquals(row.updatedAt + 3, dead.updatedAt)
        assertEquals(dead.updatedAt, dead.deletedAt)
        assertTrue(watch.terms().isEmpty())
        for (invalid in listOf("", "a", "1 5", "aa b c d e f", "x".repeat(61)))
            assertFailsWith<IllegalArgumentException> { watch.createTerm(invalid) }
        assertFailsWith<IllegalArgumentException> { watch.createTerm("Máslo", listOf("invalid")) }
        repeat(50) { watch.createTerm("výraz " + it) }
        assertFailsWith<IllegalArgumentException> { watch.createTerm("navíc") }
    }
}
