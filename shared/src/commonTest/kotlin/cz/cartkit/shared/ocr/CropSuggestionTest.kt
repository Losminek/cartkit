package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.*
import kotlin.test.*

class CropSuggestionTest {
    private val crop = NormRect(.25, .25, .50, .50)
    private fun item(area: NormRect?, point: NormPoint? = null) = FlyerItem("Zboží", null, null, null, area, 1, point)

    @Test fun matchingAreaAndPointArePageLocal() {
        val half = item(NormRect(0.0, .25, .50, .50))
        val inside = item(NormRect(.3, .3, .15, .20))
        val point = item(null, NormPoint(.5, .5))
        assertEquals(half, PageGeometry.inCrop(listOf(half), 1, crop))
        assertEquals(inside, PageGeometry.inCrop(listOf(half, point, inside), 1, crop))
        assertEquals(point, PageGeometry.inCrop(listOf(point), 1, crop))
        assertNull(PageGeometry.inCrop(listOf(inside.copy(page = 2), item(null, NormPoint(.5, .76)),
            item(NormRect(.72, .72, .20, .20))), 1, crop))
    }

    @Test fun equalCoverageUsesIouAndExactTiesStayEmpty() {
        val smaller = item(NormRect(.3, .3, .1, .1))
        val larger = item(NormRect(.3, .3, .2, .2))
        for (pair in listOf(listOf(smaller, larger), listOf(larger, smaller))) {
            assertEquals(larger, PageGeometry.inCrop(pair, 1, crop))
            assertNull(PageGeometry.inCrop(pair + larger.copy(name = "Jiný"), 1, crop))
        }
        val point = item(null, NormPoint(.5, .5))
        assertNull(PageGeometry.inCrop(listOf(point, point.copy(name = "Druhý")), 1, crop))
    }

    @Test fun dictionaryPreservesCaseAndRejectsEquidistantCorrections() {
        assertEquals("TVAROH tučný", correctPageWords("TVAROH tucny", "Tvaroh TUČNÝ"))
        for (page in listOf("pila pole", "pole pila")) assertEquals("pola", correctPageWords("pola", page))
        assertEquals("cela", correctPageWords("cela", "čela celá"))
        assertEquals("celx", correctPageWords("celx", "čela celá"))
        assertEquals("pole", correctPageWords("pola", "pole"))
    }

    @Test fun dictionaryHonorsDistanceWordBoundariesAndCaps() {
        val page = "Tučný tvaroh čokoládový sýr 250"
        assertEquals("Tučný tvaroh čokoládový sy 251", correctPageWords("Tucny tvarxh čokoladovzz sy 251", page))
        assertEquals("tvaXXh tvar0h", correctPageWords("tvaXXh tvar0h", page))
        assertEquals("zzzz", correctPageWords("zzzz", " ".repeat(16384) + "zzzx"))
        assertTrue(correctPageWords("č".repeat(250), page).length <= 120)
        assertEquals("", correctPageWords(" ".repeat(512) + "tvarxh", page))
    }

    @Test fun lowConfidenceAndShortLinesDoNotBecomeNames() {
        fun suggestion(text: String, confidence: Int) = OcrSuggestion.from(
            OcrResult(listOf(OcrLine(text, crop, confidence, crop.height)), 1)).name
        assertEquals("", suggestion("Tvaroh", 59))
        assertEquals("Tvaroh", suggestion("Tvaroh", 60))
        assertEquals("", suggestion("sa:", 100))
    }

    @Test fun histogramChoosesDarkLightOrBoth() {
        fun choices(dark: Int) = Preprocessing.polarities(OcrImage(100, 100,
            ByteArray(10000) { if (it < dark) 12 else 205.toByte() }))
        assertEquals(listOf(true), choices(8000))
        assertEquals(listOf(false), choices(2000))
        assertEquals(listOf(false, true), choices(5000))
    }

    @Test fun centsRequireRaisedGeometryAndExcludeUnitPrice() {
        fun line(text: String, x: Double, y: Double, h: Double) = OcrLine(text, NormRect(x, y, .20, h), 90, h)
        val whole = line("79", .1, .2, .40)
        val cents = line("90", .31, .2, .18)
        fun price(vararg lines: OcrLine) = OcrSuggestion.from(OcrResult(lines.toList(), 0)).priceMinor
        assertEquals(7990L, price(whole, cents))
        assertEquals(7990L, price(whole, cents.copy(text = "⁹⁰"), line("Kč", .52, .21, .18)))
        for (text in listOf("7990", "79 90", "79⁹⁰", "-27%")) assertNull(price(whole.copy(text = text)))
        assertNull(price(whole, cents.copy(box = cents.box.copy(height = .4), height = .4)))
        assertEquals(7990L, price(whole.copy(text = "79,90")))
        assertEquals(1290L, price(whole.copy(text = "12.90")))
        assertEquals(1290L, price(whole.copy(text = "12"), cents, line("1 kg = 51,60 Kč", .4, .8, .10)))
    }

    @Test fun explicitCropKeyMustBeInImagesAndOldRecipesUseLargestNumericLabel() {
        val images = mapOf("320" to "small", "at2400" to "large", "original" to "other")
        assertEquals("large", PageImages(images, null).cropUrl())
        assertNull(PageImages(mapOf("original" to "other"), null).cropUrl())
        val ref = PageRef(1, images, null, cropVariant = "320")
        assertEquals("small", decodePageImages(encodePageImages(ref)).cropUrl())
        fun recipe(key: String) = Recipe.load("""{"schemaVersion":1,"chain":"lidl","vars":[],"params":{},"list":[],
            "pages":[{"op":"emit","number":"1","images":{"2400":"{detail}"},"cropVariant":"$key"}],"items":[]}""".encodeToByteArray())
        recipe("2400")
        assertEquals(FailureKind.VALIDATION, assertFailsWith<RecipeError> { recipe("zoom") }.kind)
    }
}
