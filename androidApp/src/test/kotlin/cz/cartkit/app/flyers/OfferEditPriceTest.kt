package cz.cartkit.app.flyers

import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.testng.annotations.Test

class OfferEditPriceTest {
    @Test fun manualInputKeepsWholeCrownsAndUsesLocaleForDisplay() {
        assertEquals(129900L, manualPrice("1299"))
        assertEquals(1290L, manualPrice("12,9"))
        assertEquals(0L, manualPrice("0"))
        assertEquals(9999999L, manualPrice("99999.99"))
        for (invalid in listOf("", "-12", "12,345", "100000", "1.2,3")) assertNull(manualPrice(invalid))
        assertEquals("12,90", editPrice(1290, Locale.forLanguageTag("cs-CZ")))
        assertEquals("12.90", editPrice(1290, Locale.ENGLISH))
    }
}
