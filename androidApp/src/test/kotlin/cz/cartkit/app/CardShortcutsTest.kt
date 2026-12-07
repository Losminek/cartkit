package cz.cartkit.app

import cz.cartkit.app.nav.*
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.model.Store
import kotlin.test.*
import org.testng.annotations.Test

class CardShortcutsTest {
    private fun row(index: Int, name: String = "Obchod $index") = testCard(index, index.toLong()).let {
        StoreCard(it, Store(it.storeId, 1, 1, null, 1, name, null, 0xff317567, 0, false, null, null))
    }

    private fun CardShortcut.installed(rank: Int? = null, enabled: Boolean = true) =
        PinnedShortcut(id, shortLabel, longLabel, pinned = true, enabled = enabled, dynamicRank = rank)

    @Test fun threeLatestActiveUsedCardsWithBoundedLabels() {
        val long = row(4, "A".repeat(26))
        val unused = row(5)
        val deleted = row(6)
        val active = listOf(row(1), row(2), row(3), long, unused.copy(card = unused.card.copy(lastUsedAt = null)),
            deleted.copy(card = deleted.card.copy(deletedAt = 7)))
        val dynamic = assertNotNull(planCardShortcuts(active, emptyList()).dynamic)
        assertEquals(listOf(long, row(3), row(2)).map { "card/" + it.card.id }, dynamic.map { it.id })
        assertEquals("A".repeat(10), dynamic.first().shortLabel)
        assertEquals("A".repeat(25), dynamic.first().longLabel)
    }

    @Test fun removeDisableRestoreAndRenamePinnedCards() {
        val removed = row(4)
        val restored = row(1)
        val renamed = row(2, "Nový název")
        val actual = listOf(removed.shortcut().installed(0), restored.shortcut().installed(enabled = false),
            row(2).shortcut().installed(), removed.shortcut().installed().copy(id = "foreign"),
            removed.shortcut().installed().copy(id = "card/broken"))
        val active = listOf(restored, renamed).map { it.copy(card = it.card.copy(lastUsedAt = null)) }
        val plan = planCardShortcuts(active, actual)
        assertEquals(emptyList(), plan.dynamic)
        assertEquals(listOf(removed.shortcut().id), plan.disable)
        assertEquals(listOf(restored.shortcut()), plan.enable)
        assertEquals(listOf(renamed.shortcut()), plan.rename)
        assertTrue(planCardShortcuts(emptyList(), listOf(removed.shortcut().installed(enabled = false))).disable.isEmpty())
    }

    @Test fun unchangedPassesMakeZeroWrites() {
        val active = listOf(row(1), row(2))
        var installed = emptyList<PinnedShortcut>()
        var writes = 0
        val api = object : CardShortcutApi {
            override fun read() = installed
            override fun replace(cards: List<CardShortcut>): Boolean {
                writes++
                installed = cards.mapIndexed { i, card -> card.installed(i).copy(pinned = false) }
                return true
            }
            override fun update(cards: List<CardShortcut>): Boolean = error("unexpected update")
            override fun disable(ids: List<String>) = error("unexpected disable")
            override fun enable(cards: List<CardShortcut>) = error("unexpected enable")
        }
        syncCardShortcuts(active, api)
        assertEquals(1, writes)
        writes = 0
        repeat(2) { syncCardShortcuts(active, api) }
        assertEquals(0, writes)
        installed = installed.map { it.copy(pinned = true) } + row(3).shortcut().installed(enabled = false)
        repeat(2) { syncCardShortcuts(active, api) }
        assertEquals(0, writes)
    }

    @Test fun identicalIdsWithNewRanksOrLabelsReplaceDynamicSet() {
        val first = row(1)
        val second = row(2)
        val actual = listOf(first.shortcut().installed(0), second.shortcut().installed(1))
        val expected = listOf(second.shortcut(), first.shortcut())
        assertEquals(expected, planCardShortcuts(listOf(first, second), actual).dynamic)
        val renamed = row(2, "Po přejmenování")
        val reordered = listOf(second.shortcut().installed(0), first.shortcut().installed(1))
        val plan = planCardShortcuts(listOf(first, renamed), reordered)
        assertEquals(listOf(renamed.shortcut(), first.shortcut()), plan.dynamic)
        assertTrue(plan.rename.isEmpty())
    }
}
