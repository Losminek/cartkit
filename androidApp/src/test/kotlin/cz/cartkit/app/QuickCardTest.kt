package cz.cartkit.app

import cz.cartkit.app.nav.quickCard
import cz.cartkit.shared.model.Card
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid
import org.testng.annotations.Test

internal fun testCard(index: Int, used: Long? = null, favorite: Boolean = false, position: Long = 0): Card {
    val id = Uuid.parse("00000000-0000-4000-8000-" + index.toString().padStart(12, '0'))
    return Card(id = id, createdAt = 1, updatedAt = 1, deletedAt = null, rev = 1, storeId = id,
        number = "001", barcodeFormat = "CODE_128", barcodeValue = "001", note = null,
        frontPhotoPath = null, backPhotoPath = null, lastUsedAt = used, validUntil = null,
        favorite = favorite, position = position, barcodeEncoding = null, tileStyle = "AUTO", customImagePath = null, customerNumber = null)
}

class QuickCardTest {
    @Test fun favoriteWinsEvenIfUnusedAndMostRecentFavoriteWinsFirst() {
        val unused = testCard(1, favorite = true)
        val used = testCard(2, 1, true)
        val newer = testCard(3, 10, true)
        val normal = testCard(4, 20)
        assertEquals(unused.id, quickCard(listOf(normal, unused)))
        assertEquals(newer.id, quickCard(listOf(normal, used, unused, newer)))
    }

    @Test fun latestUsedUnlessDeleted() {
        val recent = testCard(2, 5)
        assertEquals(recent.id, quickCard(listOf(testCard(1, 4), recent, testCard(3),
            testCard(4, 7, true).copy(deletedAt = 8))))
    }

    @Test fun tiesUsePositionThenUuid() {
        val winner = testCard(2, 4, position = 1)
        assertEquals(winner.id, quickCard(listOf(testCard(3, 4, position = 1), testCard(1, 4, position = 2), winner)))
    }

    @Test fun emptyOrUnusedOpensGrid() {
        assertNull(quickCard(emptyList()))
        assertNull(quickCard(listOf(testCard(1))))
    }
}
