package cz.cartkit.shared.card

import cz.cartkit.shared.list.ListDb
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ManualBarcodeStorageTest : ListDb() {
    @Test fun savedPayloadRendersTheExpectedBarcodeAndKeepsTheDisplayNumber() {
        for ((number, expected) in listOf(
            "1234 5678 9012 8" to "1234567890128", "0123456789" to "0123456789", "Ab-12" to "Ab-12",
        )) {
            val id = Uuid.random()
            val format = assertNotNull(inferBarcodeFormat(number))
            repo.saveCard(id, null, null, null, "Zahrada", 42, number, format.name,
                normalizeBarcodeValue(number), null) { it }
            val card = repo.cards().single { it.id == id }
            assertEquals(number, card.number)
            assertEquals(expected, card.barcodeValue)
            val rendered = generateBarcode(BarcodeFormat.valueOf(card.barcodeFormat), card.barcodeValue, card.barcodeEncoding)
            val expectedImage = assertIs<BarcodeImage.Ready>(generateBarcode(format, expected))
            assertEquals(expectedImage, rendered)
        }
    }
}
