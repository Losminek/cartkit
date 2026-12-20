package cz.cartkit.shared.ocr

import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.flyer.NormRect
import kotlin.test.*

class OcrSuggestionTest {
    private fun suggest(vararg rows: Pair<String, Double>) = OcrSuggestion.from(OcrResult(
        rows.mapIndexed { i, (text, height) -> OcrLine(text, NormRect(0.0, i * .12, .5, height), 84, height) }, 123))

    @Test fun suggestsNameAndOnlyAnUnambiguousPrice() {
        val n = "Zlaté křupky" to .1
        val p = "19,90 Kč" to .08
        val cases = listOf(
            suggest(n, "19,90 Kč bez Klubu" to .049) to OcrSuggestion(n.first, null),
            suggest(n, "1299 Kč" to .1) to OcrSuggestion(n.first, null),
            suggest() to OcrSuggestion("", null),
            suggest(p) to OcrSuggestion("", 1990),
            suggest(n) to OcrSuggestion(n.first, null),
            suggest("-30 %" to .3, n, p) to OcrSuggestion(n.first, null),
            suggest("-30 %" to .15, n, p) to OcrSuggestion(n.first, 1990),
            suggest("1 kg 39,80 Kč" to .2, n) to OcrSuggestion(n.first, null),
            suggest(p, n) to OcrSuggestion(n.first, 1990),
            suggest(n, "s medem" to .1, "navíc" to .1) to OcrSuggestion("Zlaté křupky s medem", null),
            suggest("Půlnoční" to .09, n) to OcrSuggestion("Půlnoční Zlaté křupky", null),
            suggest("Popisek" to .08, n) to OcrSuggestion(n.first, null),
            suggest(n, "text" to .04, p) to OcrSuggestion(n.first, 1990),
            suggest(n, p, "20,00" to .2) to OcrSuggestion(n.first, null),
            suggest(n, p, p) to OcrSuggestion(n.first, 1990),
            suggest(n, "12,90  19,90" to .2) to OcrSuggestion(n.first, null),
            suggest(n, "199 Kč + 29,90" to .2) to OcrSuggestion(n.first, null),
            suggest("Kč" to .2, "!" to .3, "A" to .2) to OcrSuggestion("", null)
        )
        for ((actual, expected) in cases) assertEquals(expected, actual)
    }

    @Test fun currencyOnEitherSideUsesTheWholeThousandsGroup() {
        for (space in listOf(" ", "\u00a0", "\u202f")) {
            for ((text, expected) in listOf(
                "Kč 1${space}299" to 129_900L, "1${space}299 Kč" to 129_900L,
                "Kč 1${space}29" to null, "1${space}29 Kč" to null,
                "Kč 100${space}000" to null, "100${space}000 Kč" to null,
                "Kč 99${space}999" to 9_999_900L, "1299 Kč" to null, "Kč 199" to 19_900L,
            )) {
                assertEquals(expected, PriceText.parse(text), text)
                assertEquals(expected, suggest(text to .1).priceMinor, text)
            }
        }
    }

    @Test fun separateBlocksAreNotJoined() {
        val first = OcrLine("Jeden", NormRect(.05, .05, .3, .05), 90, .05)
        for (box in listOf(NormRect(.7, .05, .2, .05), NormRect(.1, .75, .2, .05))) {
            val result = OcrResult(listOf(first, first.copy(text = "Druhý", box = box)), 0)
            assertEquals("Jeden", OcrSuggestion.from(result).name)
        }
    }

    @Test fun sanitizesPlainTextAndBoundsUtf8() {
        assertEquals("<b>Rohlík</b>", flyerText("<b>Rohlík</b>"))
        val hidden = "\u0000\u0085\u200e\u200f\u202a\u202b\u202c\u202d\u202e\u2066\u2067\u2068\u2069\u200b\u200c\u200d\ufeff"
        assertEquals("Zlaté křupky", flyerText("  Zla" + hidden + "té\u00a0 \u202fkřupky  "))
        assertEquals("", flyerText("!?"))
        val text = flyerText("ž".repeat(5000))
        assertEquals(120, text.length)
        assertTrue(FieldLimits.itemText(text))
    }
}
