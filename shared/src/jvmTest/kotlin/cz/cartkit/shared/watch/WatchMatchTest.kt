package cz.cartkit.shared.watch

import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.model.WatchTerm
import kotlin.test.*
import kotlin.uuid.Uuid

class WatchMatchTest {
    @Test fun tokensAndStems() {
        fun check(expression: String, yes: List<String>, no: List<String>) {
            val term = WatchExpression(expression)
            yes.forEach { assertTrue(term.matches(it), it) }
            no.forEach { assertFalse(term.matches(it), it) }
        }
        check("máslo", listOf("MÁSLO 250 g", "Tatranské máslo", "Másla", "Máslový croissant"), listOf("Pomazánka"))
        check("pivo Plzeň", listOf("Plzeňské pivo 0,5 l"), listOf("Pivo Radegast"))
        check("Jacobs", listOf("JACOBS Krönung 250g"), emptyList())
        check("sýr", listOf("Sýry", "Sýrový"), emptyList())
        check("ml", listOf("500 ml"), listOf("mléko"))
        check("Coca 1,5", listOf("Coca-Cola 1,5 l"), listOf("Coca-Cola 0,5 l"))
    }

    @Test fun sourcePreferenceIsPerPageAndTerm() {
        val term = WatchTerm(Uuid.random(), 1, 1, null, 1, "Máslo", "lidl", true)
        val meta = FlyerMeta("f", "Test", "2026-01-01", "2026-01-02", null)
        val item = FlyerItem("máslo", 45.0, null, null, null, 2)
        val pages = (1..2).map { PageRef(it, emptyMap(), "máslo") }
        fun match(t: WatchTerm, chain: String) = matchFlyer(t, FlyerKey(chain, "", "f"), meta, listOf(item), pages, 1, false)
        val hits = match(term, "lidl")
        assertEquals(setOf("p:1", "i:maslo|2"), hits.map { it.hitKey }.toSet())
        val page = hits.single { it.source == "PAGE_TEXT" }
        assertEquals("strana 1", page.label)
        assertTrue(listOf(page.x, page.y, page.w, page.h, page.price, page.originalPrice).all { it == null })
        assertTrue(match(term, "billa").isEmpty())
        assertTrue(match(term.copy(enabled = false), "lidl").isEmpty())
        assertTrue(match(term.copy(deletedAt = 2), "lidl").isEmpty())
    }
}
