package cz.cartkit.app.cards

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import org.testng.annotations.Test

class CardDisplayTest {
    @Test fun checkoutUsesWholeModulesAndOnlyRotatesNarrowLinearCodes() {
        val ean = requireNotNull(checkoutSymbol(BarcodeInput("EAN_13", "5901234123457", null)))
        assertEquals(11, ean.leftQuiet)
        assertEquals(11 + 95 + 7, ean.width)
        assertEquals(CheckoutFit(false, 6), checkoutFit(ean, 720, 1440, 2f))

        val long = requireNotNull(checkoutSymbol(BarcodeInput("CODE_128", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", null)))
        assertEquals(10, long.leftQuiet)
        assertEquals(10 + 11 * (26 + 2) + 13 + 10, long.width)
        assertEquals(CheckoutFit(true, 1440 / long.width), checkoutFit(long, 720, 1440, 2f))
        assertEquals(0, checkoutFit(long, 120, long.width - 1, 2f).modulePx)

        val qr = requireNotNull(checkoutSymbol(BarcodeInput("QR_CODE", "123", null)))
        assertFalse(qr.linear)
        assertEquals(29, qr.width) // 21 data modules and four white modules on each side.
        assertEquals(CheckoutFit(false, 1), checkoutFit(qr, 35, 720, 2f))
        assertEquals(CheckoutFit(false, 0), checkoutFit(qr, 720, 28, 2f))
    }

    @Test fun validityUsesCalendarDaysAndIncludesBothWarningBoundaries() {
        val today = LocalDate.of(2028, 2, 28)
        val cases = mapOf(-1 to Expiry.Expired, 0 to Expiry.Today, 1 to Expiry.Soon(1),
            2 to Expiry.Soon(2), 5 to Expiry.Soon(5), 30 to Expiry.Soon(30), 31 to null)
        for ((days, warning) in cases) {
            val delta = daysUntil(today.plusDays(days.toLong()).toString(), today)
            assertEquals(days.toLong(), delta)
            assertEquals(warning, expiry(delta))
        }
        assertNull(daysUntil("2026-02-29", today))
        assertNull(daysUntil(null, today))
    }

    @Test fun previousUseChangesAtLocalMidnightAndSwitchesToDateAtThirtyDays() {
        val day = CardDay(LocalDate.of(2026, 3, 30), ZoneId.of("Europe/Prague"))
        fun at(iso: String) = previousUse(Instant.parse(iso).toEpochMilli(), day)
        assertNull(previousUse(null, day))
        assertEquals(PreviousUse.Today, at("2026-03-29T22:00:00Z"))
        assertEquals(PreviousUse.Yesterday, at("2026-03-29T21:59:59Z"))
        assertEquals(PreviousUse.Days(2), at("2026-03-28T15:00:00Z"))
        assertEquals(PreviousUse.Days(29), at("2026-03-01T15:00:00Z"))
        assertEquals(PreviousUse.Date(LocalDate.of(2026, 2, 28)), at("2026-02-28T15:00:00Z"))
    }
}
