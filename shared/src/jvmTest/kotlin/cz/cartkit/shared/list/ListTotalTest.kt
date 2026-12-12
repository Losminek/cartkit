package cz.cartkit.shared.list

import kotlin.test.assertEquals
import org.testng.annotations.Test

class ListTotalTest : ListDb() {
    private val today = "2026-12-11"
    private fun item(price: Long?) = repo.createListItem(list.id, "Čaj") { it.copy(offerPriceMinor = price) }

    @Test fun piecesPacksAndUnitlessQuantitiesContributeToTheListAndCart() {
        val base = item(125)
        val rows = listOf(base, base.copy(quantity = "2"),
            base.copy(quantity = "3", unit = "ks", checked = true),
            base.copy(quantity = "4", unit = "bal"))
        assertEquals(ListTotal(1250, 375, 4, 0, 0, false), listTotal(rows, today))
    }

    @Test fun fractionalAmountsRoundHalfUpPerItemInMinorUnits() {
        val base = item(1005).copy(quantity = "0.1", unit = "bal", checked = true)
        val rows = listOf(base, base, base.copy(quantity = "1.001"), base.copy(quantity = "1.05"))
        assertEquals(ListTotal(2263, 2263, 4, 0, 0, false), listTotal(rows, today))
    }

    @Test fun noncanonicalQuantitiesCountOnePriceAndMarkTheEstimateApproximate() {
        val base = item(125).copy(unit = "ks", checked = true)
        for (quantity in listOf("x", "2.x", "2,5", "2.", "02", "2.50", "-2", "0", "9999.1",
                "0.0001", "9223372036854775808")) {
            assertEquals(ListTotal(125, 125, 1, 0, 0, true),
                listTotal(listOf(base.copy(quantity = quantity)), today), quantity)
        }
    }

    @Test fun everyWeightAndVolumeUnitCountsOnePrice() {
        val base = item(1990).copy(quantity = "2.5")
        for (unit in listOf("g", "dkg", "kg", "ml", "dl", "l")) {
            assertEquals(ListTotal(1990, 1990, 1, 0, 0, true),
                listTotal(listOf(base.copy(unit = unit, checked = true)), today), unit)
        }
    }

    @Test fun expiryCountsOnlyIncludedPricesAfterTheirLastValidDay() {
        val base = item(3990)
        val expired = base.copy(offerValidTo = "2026-12-10", checked = true)
        val missing = expired.copy(offerPriceMinor = null)
        val rows = listOf(expired, base.copy(offerValidTo = today), base.copy(offerValidTo = "2026-12-12"),
            missing, expired.copy(deletedAt = 1, unit = "kg"), missing.copy(deletedAt = 1))
        assertEquals(ListTotal(11970, 3990, 3, 1, 1, false), listTotal(rows, today))
    }

    @Test fun expiryUsesThePragueDayWhenAnOfferEndsAroundMidnight() {
        val base = item(125)
        val rows = listOf(base.copy(offerValidTo = "2026-12-10T22:59:59Z"),
            base.copy(offerValidTo = "2026-12-10T23:00:00Z"))
        assertEquals(ListTotal(250, 0, 2, 0, 1, false), listTotal(rows, today))
    }

    @Test fun distinguishesEmptyMissingAndZeroPrices() {
        val base = item(null)
        assertEquals(ListTotal(0, 0, 0, 0, 0, false), listTotal(emptyList(), today))
        assertEquals(ListTotal(0, 0, 0, 1, 0, false), listTotal(listOf(base), today))
        assertEquals(ListTotal(0, 0, 1, 0, 0, false), listTotal(listOf(base.copy(offerPriceMinor = 0)), today))
    }

    @Test fun maximumListWithMaximumPricesAndQuantitiesFitsInLong() {
        val row = item(9_999_999).copy(quantity = "9999", checked = true)
        val maximum = 9_999_999L * 9999 * 20_000
        assertEquals(ListTotal(maximum, maximum, 20_000, 0, 0, false), listTotal(List(20_000) { row }, today))
    }
}
