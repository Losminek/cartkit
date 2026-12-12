package cz.cartkit.shared.list

import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.model.ListItem
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class AisleOrderTest {
    @Test fun normalizesQuantitiesPunctuationAndKeyNamespaces() {
        assertEquals(AisleKeys("rajcata cherry", "rajcata", "zelenina"),
            aisleKeys("2× Rajčata, cherry (250 g)", " Zelenina "))
        assertEquals("mleko", aisleKeys("Mléko 0,5 l", null).name)
        assertEquals("mleko", aisleKeys("2x250 ml Mléko", null).name)
        assertEquals(64, aisleKeys("Č".repeat(90), null).name.length)
        assertNull(aisleKeys("12 B", " ").head)
        assertTrue(aisleKeys("2x", null).keys().isEmpty())
    }

    private fun ranks(vararg times: Long): Map<String, Double>? = sessionRanks(times.mapIndexed { i, t ->
        AisleObservation(t, aisleKeys(listOf("Sýr", "Máslo", "Čaj")[i], "Spíž"))
    })

    @Test fun rejectsNoiseAndClustersOnlyBelowThreeSeconds() {
        assertNull(ranks(0, 120_000))
        assertNull(ranks(0, 60_000, 119_999))
        val cluster = assertNotNull(ranks(0, 2_999, 120_000))
        assertEquals(0.0, cluster["n:maslo"])
        assertEquals(1.0, cluster["n:caj"])
        assertEquals(1.0 / 3, cluster["c:spiz"])
        assertEquals(0.5, assertNotNull(ranks(0, 3_000, 120_000))["n:maslo"])
    }

    @Test fun usableTripWithOnlyQuantitiesStillCounts() {
        val checks = listOf(0L, 70_000L, 120_000L).map { AisleObservation(it, aisleKeys("2x", null)) }
        assertEquals(emptyMap(), sessionRanks(checks))
    }

    @Test fun clockRollbackAndIdleThreshold() {
        assertFalse(aisleSessionEnded(100, 100 + 45 * 60_000))
        assertTrue(aisleSessionEnded(100, 101 + 45 * 60_000))
        assertTrue(aisleSessionEnded(100, 99))
        assertTrue(aisleSessionEnded(Long.MIN_VALUE, Long.MAX_VALUE))
    }

    @Test fun repeatedTripsAdaptToAnOutOfOrderPurchase() {
        var rank = learnRank(null, 0.0)
        rank = learnRank(rank, 1.0)
        assertEquals(LearnedRank(0.5, 2), rank)
        repeat(30) { rank = learnRank(rank, 0.0) }
        assertEquals(20L, rank.samples)
        assertEquals(rank.rank + 0.3 * (1.0 - rank.rank), learnRank(rank, 1.0).rank)
    }

    @Test fun widgetSnapshotEqualityIncludesSessionsAndRanks() {
        val saved = """{"sessions":2,"ranks":{"n:syr":0.0,"n:caj":1.0}}"""
        val same = AisleOrder(2, mapOf("n:caj" to 1.0, "n:syr" to 0.0))
        assertEquals(same, AisleOrder.decode(saved))
        assertEquals(same, AisleOrder.decode(same.encode()))
        assertNotEquals(same, AisleOrder(3, mapOf("n:caj" to 1.0, "n:syr" to 0.0)))
        assertNotEquals(same, AisleOrder(2, mapOf("n:caj" to 0.5, "n:syr" to 0.0)))
    }

    @Test fun resolvesExactThenHeadThenCategoryAndLeavesCartOrderedByPosition() {
        fun row(text: String, position: Long, category: String? = null, checked: Boolean = false) =
            ListItem(id = Uuid.random(), createdAt = 0, updatedAt = 0, deletedAt = null, rev = 1,
                listId = Uuid.random(), text = text, quantity = null, unit = null, category = category,
                note = null, checked = checked, position = position, source = ItemSource.MANUAL,
                flyerId = null, flyerPage = null, cropLeft = null, cropTop = null, cropRight = null,
                cropBottom = null, photoPath = null, thumbnailPath = null, photoSha256 = null,
                photoSource = null, flyerChainId = null, flyerBranchId = null, offerPriceMinor = null, offerValidTo = null)
        val exact = row("Máslo slané", 0, "Chlazené")
        val head = row("Máslo jiné", 1, "Chlazené")
        val category = row("Jogurt", 2, "Chlazené")
        val unknown = row("Chléb", 3)
        val basket = listOf(exact.copy(checked = true, id = Uuid.random()), unknown.copy(checked = true, id = Uuid.random()))
        val tied = unknown.copy(id = Uuid.random())
        val rows = basket.reversed() + listOf(exact, head, category, unknown, tied, exact.copy(deletedAt = 4))
        val ranks = mapOf("n:maslo slane" to 0.9, "h:maslo" to 0.2, "c:chlazene" to 0.5)
        assertEquals(detailOrder(rows), AisleOrder(1, ranks).sorted(rows))
        assertEquals(listOf(unknown, tied).sortedBy { it.id } + listOf(head, category, exact) + basket,
            AisleOrder(2, ranks).sorted(rows))
    }
}
