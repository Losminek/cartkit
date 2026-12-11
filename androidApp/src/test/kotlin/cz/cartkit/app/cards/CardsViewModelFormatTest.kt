package cz.cartkit.app.cards

import android.app.Application
import cz.cartkit.app.testCard
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.card.barcodeEditError
import cz.cartkit.shared.model.Store
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.testng.annotations.Test

class CardsViewModelFormatTest {
    private fun newCard() = CardsViewModel(Application(), changes = null).apply { begin() }
    private val CardsViewModel.draft get() = requireNotNull(state.value.draft)

    @Test fun editingAndWritingDraftKeepsTheCustomerNumberSeparateFromTheBarcode() {
        val card = testCard(1).copy(customerNumber = "C-001")
        val store = Store(card.storeId, 1, 1, null, 1, "Sad", null, 42, 0, false, null, null)
        val model = newCard()
        model.edit(StoreCard(card, store))
        model.field { it.copy(note = "upraveno") }
        val saved = model.draft.writeFields(card.copy(customerNumber = null), emptyMap())
        assertEquals("C-001", saved.customerNumber)
        model.field { it.copy(customerNumber = "C-002") }
        assertEquals("C-002", model.draft.writeFields(saved, emptyMap()).customerNumber)
        assertEquals(card.barcodeValue, model.draft.effectiveBarcodeValue)
    }

    @Test fun manualInputTracksTheEffectiveValueUntilCleared() {
        val model = newCard()
        assertTrue(model.draft.autoFormat)
        for (number in listOf("1234567890", "Ab-12")) {
            model.field { it.copy(number = number) }
            assertEquals(BarcodeFormat.CODE_128, model.draft.format)
            assertNull(barcodeEditError(null, model.draft.format, model.draft.effectiveBarcodeValue, null))
        }
        model.field { it.copy(number = "1234 5678 9012 8") }
        assertEquals(BarcodeFormat.EAN_13, model.draft.format)
        assertEquals("1234 5678 9012 8", model.draft.number)
        assertEquals("1234567890128", model.draft.effectiveBarcodeValue)
        model.field { it.copy(value = "Číslo") }
        model.field { it.copy(number = "036000291452") }
        assertEquals(BarcodeFormat.QR_CODE, model.draft.format)
        model.field { it.copy(value = "") }
        assertEquals(BarcodeFormat.UPC_A, model.draft.format)
        model.field { it.copy(number = "") }
        assertEquals(BarcodeFormat.UPC_A, model.draft.format)
    }

    @Test fun choosingEvenTheCurrentFormatStopsInferenceAndKeepsThePayload() {
        val model = newCard()
        model.field { it.copy(number = "1234 5678 9012 8") }
        model.chooseFormat(BarcodeFormat.EAN_13)
        assertFalse(model.draft.autoFormat)
        assertEquals("1234567890128", model.draft.effectiveBarcodeValue)
        model.field { it.copy(number = "0360-0029 1452") }
        assertEquals(BarcodeFormat.EAN_13, model.draft.format)
        assertEquals("036000291452", model.draft.effectiveBarcodeValue)
        model.field { it.copy(value = "12-34") }
        assertEquals("12-34", model.draft.effectiveBarcodeValue)
    }

    @Test fun editingAnExistingCardPreservesItsFormatAndLiteralPayload() {
        val card = testCard(1).copy(number = "12 34", barcodeValue = "12 34", barcodeFormat = "QR_CODE")
        val store = Store(card.storeId, 1, 1, null, 1, "Test", null, 42, 0, false, null, null)
        val model = newCard()
        model.edit(StoreCard(card, store))
        assertFalse(model.draft.autoFormat)
        assertEquals("12 34", model.draft.effectiveBarcodeValue)
        model.field { it.copy(number = "96385074") }
        assertEquals(BarcodeFormat.QR_CODE, model.draft.format)
    }

    @Test fun manualChoiceKeepsExplicitTextUnlessGroupingAloneMakesItInvalid() {
        val model = newCard()
        model.field { it.copy(value = "12-34") }
        model.chooseFormat(BarcodeFormat.CODE_39)
        assertEquals("12-34", model.draft.effectiveBarcodeValue)
        val grouped = newCard()
        grouped.field { it.copy(value = "1234 5678 9012 8") }
        grouped.chooseFormat(BarcodeFormat.EAN_13)
        assertEquals("1234567890128", grouped.draft.effectiveBarcodeValue)
        val nbsp = newCard()
        nbsp.field { it.copy(value = "1234\u00A05678") }
        nbsp.chooseFormat(BarcodeFormat.CODE_128)
        assertEquals("12345678", nbsp.draft.effectiveBarcodeValue)
        val qr = newCard()
        qr.field { it.copy(value = "1234\u00A05678") }
        qr.chooseFormat(BarcodeFormat.QR_CODE)
        assertEquals("1234\u00A05678", qr.draft.effectiveBarcodeValue)
        val spaced = newCard()
        spaced.field { it.copy(value = "AB 12") }
        spaced.chooseFormat(BarcodeFormat.CODE_128)
        assertEquals("AB 12", spaced.draft.effectiveBarcodeValue)
    }

    @Test fun savedSeparateCodeStaysExplicitWhenEditing() {
        val card = testCard(1).copy(number = "12-34", barcodeValue = "1234", barcodeFormat = "CODE_39")
        val store = Store(card.storeId, 1, 1, null, 1, "Test", null, 42, 0, false, null, null)
        val model = newCard()
        model.edit(StoreCard(card, store))
        assertEquals("1234", model.draft.value)
        model.field { it.copy(number = "12-35") }
        assertEquals("1234", model.draft.effectiveBarcodeValue)
    }

    @Test fun selectedScanPreservesItsFormatEvenForNumberOnlyResults() {
        for (format in listOf(BarcodeFormat.QR_CODE, null)) {
            val model = newCard()
            model.scanned(listOf(Scan("12-34", format)))
            assertFalse(model.draft.autoFormat)
            assertEquals("12-34", model.draft.effectiveBarcodeValue)
            model.field { it.copy(number = "036000291452") }
            assertEquals(format ?: BarcodeFormat.NONE, model.draft.format)
        }
    }
}
