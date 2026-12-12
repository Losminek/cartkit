package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect
import kotlin.test.*

class PriceRegionTest {
    private fun line(text: String, box: NormRect) = OcrLine(text, box, 80, box.height)

    @Test fun productionAndBaselineUseTheSameFullCropPixels() {
        val image = OcrImage(80, 64, ByteArray(80 * 64) { (it % 251).toByte() })
        val baseline = Preprocessing.apply(image, OcrConfig.PRE_SPARSE)
        val production = Preprocessing.apply(image, OcrConfig.production)
        assertEquals(OcrConfig.PRICE_LINE, OcrConfig.production)
        assertEquals(900, production.height)
        assertEquals(baseline.width, production.width)
        assertContentEquals(baseline.gray, production.gray)
    }

    @Test fun enlargementSharesFullCropPixelCeiling() {
        val image = OcrImage(2000, 1000, ByteArray(2_000_000))
        val patch = PriceRegion(0, 0, 0, image.width, image.height).enlarged(image)
        assertTrue(patch.width > image.width && patch.height > image.height)
        assertTrue(patch.gray.size <= 4_000_000)
    }

    @Test fun largestFragmentGetsClampedMarginForRaisedCents() {
        val lines = listOf(line("balení 500 g", NormRect(.0, .0, .8, .4)),
            line("77", NormRect(.1, .6, .08, .1)), line("52°", NormRect(.7, .05, .25, .2)))
        assertNull(PriceRegion.select(lines.take(1), 200, 100))
        val region = assertNotNull(PriceRegion.select(lines, 200, 100))
        assertEquals(PriceRegion(2, 135, 0, 200, 30), region)
        val img = OcrImage(200, 100, ByteArray(20000) { (it % 251).toByte() })
        val enlarged = region.enlarged(img)
        assertEquals(130, enlarged.width)
        assertEquals(60, enlarged.height)
        assertEquals(img.gray[135], enlarged.gray.first())
        assertEquals(img.gray[29 * 200 + 199], enlarged.gray.last())
    }

    @Test fun patchReplacesOnlyMatchingAnchorInFullCropCoordinates() {
        val heading = line("Produkt", NormRect(.0, .0, .4, .10))
        val anchor = line("52", NormRect(.25, .4, .2, .2))
        val base = listOf(heading, anchor)
        val region = PriceRegion(1, 20, 30, 70, 70)
        val price = line("52,70", NormRect(.1, .25, .6, .5))
        val refined = assertNotNull(region.refined(base, listOf(price), 100, 100))
        assertEquals(heading, refined.first())
        assertEquals(NormRect(.25, .4, .3, .2), refined.last().box)
        assertEquals(5270L, OcrSuggestion.from(OcrResult(refined, 0)).priceMinor)
        assertNull(region.refined(base, listOf(price.copy(text = "52")), 100, 100))
        assertNull(region.refined(base, listOf(price.copy(text = "62,70")), 100, 100))
        assertNull(region.refined(base, listOf(price.copy(text = "52,70 13,99")), 100, 100))
        assertNull(region.refined(base, listOf(price, price), 100, 100))
        assertNull(region.refined(base, listOf(line("52,70", NormRect(.8, .8, .1, .1))), 100, 100))
    }

    private val window = PriceRegion(0, 20, 30, 70, 70)
    private val crownBox = NormRect(.25, .4, .2, .2)
    private val labelBox = NormRect(.46, .42, .1, .08)

    private fun refinedPrice(anchor: String, reread: String, vararg context: OcrLine, confidence: Int = 80): Long? {
        val full = listOf(line(anchor, crownBox), *context)
        val patch = line(reread, NormRect(.0, .0, 1.0, 1.0)).copy(confidence = confidence)
        val refined = window.refined(full, listOf(patch), 100, 100) ?: return null
        return assertNotNull(PriceText.parse(refined[window.anchor].text))
    }

    @Test fun numericRereadNeedsConfidenceAndCannotInventADecimalPoint() {
        assertNull(refinedPrice("52", "52,70", confidence = 59))
        assertEquals(5270L, refinedPrice("52", "52,70", confidence = 60))
        assertNull(refinedPrice("1990", "19.90"))
        assertNull(refinedPrice("1990", "19,90"))
        assertEquals(1990L, refinedPrice("19", "19.90"))
    }

    @Test fun rejectsDateShapedRereadUnlessCurrencyIsAdjacent() {
        assertNull(refinedPrice("14.", "14.12"))
        assertNull(refinedPrice("31", "31. 01"))
        assertNull(refinedPrice("14.", "14.12", line("Kč", NormRect(.65, .64, .04, .03))))
        assertEquals(1412L, refinedPrice("14.", "14.12", line("Kč", labelBox)))
        assertEquals(1412L, refinedPrice("14", "14,12"))
        assertEquals(3113L, refinedPrice("31", "31.13"))
    }

    @Test fun originalMarkingsAnywhereInTheWindowVetoTheNumericReread() {
        // This label extends past the right edge. Its centre is outside the window.
        val overlap = NormRect(.69, .4, .16, .08)
        for (marker in listOf("-30 %", "%", "/", "=", "1kg", "500 G", "1l", "250ml", "2ks",
            "Platí do", "od", "do", "platí", "14. 12.", "7.2.2026")) {
            for (reread in listOf("30-", "30.-"))
                assertNull(refinedPrice("30", reread, line(marker, overlap)), "$marker / $reread")
        }
        assertNull(refinedPrice("14.", "14.12", line("Platí do", overlap), line("Kč", labelBox)))
        assertEquals(3000L, refinedPrice("30", "30.-", line("%", overlap.copy(left = .70))))
        assertEquals(3000L, refinedPrice("30", "30-", line("mléko", labelBox)))
    }
}
