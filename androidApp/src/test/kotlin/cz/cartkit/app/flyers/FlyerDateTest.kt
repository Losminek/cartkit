package cz.cartkit.app.flyers

import java.time.LocalDate
import java.util.Locale
import kotlin.test.assertEquals
import org.testng.annotations.Test

class FlyerDateTest {
    private val today = LocalDate.of(2026, 12, 18)
    private val date = LocalDate.of(2026, 12, 20)

    @Test fun czechMonthKeepsItsDot() {
        val locale = Locale.forLanguageTag("cs-CZ")
        assertEquals(FlyerDateLabels("20. 12.", "20. 12. 2026"), flyerDateLabels(date, today, locale))
        assertEquals(FlyerDateLabels("20. 12. 2027", "20. 12. 2027"), flyerDateLabels(date.plusYears(1), today, locale))
    }

    @Test fun englishMonthPrecedesDayAndYearSeparatorIsOptional() {
        assertEquals(FlyerDateLabels("Dec 20", "Dec 20, 2026"), flyerDateLabels(date, today, Locale.US))
        assertEquals(FlyerDateLabels("Dec 20, 2027", "Dec 20, 2027"), flyerDateLabels(date.plusYears(1), today, Locale.US))
    }
    @Test fun englishRegionalPatternKeepsOnlyTheDayMonthSeparator() {
        val locale = Locale.forLanguageTag("en-IN")
        assertEquals("20-Dec", flyerDateLabels(date, today, locale).short)
    }

}
