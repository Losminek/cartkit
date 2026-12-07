package cz.cartkit.shared.watch

import kotlin.test.*

class WatchTextTest {
    @Test fun normalization() {
        for ((input, expected) in mapOf("Máslo" to "maslo", "ma\u0301slo" to "maslo",
            "PLZEŇ" to "plzen", "Krönung" to "kronung", "Straße" to "strasse", "0,5 l" to "0 5 l",
            "pivo\u00a0Plzeň" to "pivo plzen", "  " to "", "a\u0003\u202eb" to "a b",
            "áčďéěíňóřšťúůýžäľĺôŕüł" to "acdeeinorstuuyzallorul")) {
            assertEquals(expected, normalize(input))
            assertEquals(expected, normalize(input.uppercase()))
        }
    }
}
