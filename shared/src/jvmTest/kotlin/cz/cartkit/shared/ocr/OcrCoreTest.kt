package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect
import kotlin.test.*

class OcrCoreTest {
    @Test fun dimensionsAndPixelLayout() {
        assertEquals(OcrFailure.TOO_LARGE, OcrImage(4100, 4000, byteArrayOf()).failure())
        assertEquals(OcrFailure.TOO_SMALL, OcrImage(20, 200, byteArrayOf()).failure())
        assertEquals(OcrFailure.ENGINE, OcrImage(32, 32, byteArrayOf()).failure())
        val big = Preprocessing.apply(OcrImage(3000, 3000, ByteArray(9_000_000)), OcrConfig.PRE)
        assertEquals(2000, big.width)
        assertEquals(2000, big.height)
        val small = Preprocessing.apply(OcrImage(100, 40, ByteArray(4000)), OcrConfig.PRE)
        assertEquals(2250, small.width)
        assertEquals(900, small.height)
    }

    @Test fun luminanceAndOtsu() {
        assertEquals(77, Preprocessing.grayscale(0xffff0000.toInt()).toInt())
        val input = OcrImage(900, 900, ByteArray(810000) { if (it % 2 == 0) 30 else 190.toByte() })
        assertSame(input, Preprocessing.apply(input, OcrConfig.RAW))
        val output = Preprocessing.apply(input, OcrConfig.PRE_BIN)
        assertTrue(output.gray.indices.all { output.gray[it].toInt() == if (it % 2 == 0) 0 else -1 })
        assertEquals(30, input.gray[0].toInt())
    }

    @Test fun lineAndByteLimits() {
        val box = NormRect(0.0, 0.0, 1.0, 0.1)
        val lines = OcrLineCollector()
        repeat(70) { lines.add("ABC", box, 80) }
        assertEquals(64, lines.result(0).lines.size)
        val unicode = OcrLineCollector()
        repeat(70) { unicode.add("🛒".repeat(150), box, 80) }
        val result = unicode.result(0).lines
        assertTrue(result.all { it.text.length <= 200 })
        assertEquals(4096, result.sumOf { it.text.encodeToByteArray().size })
    }

    @Test fun priceFormsAndRejections() {
        val cases = listOf(
            "1299 Kč" to null, "do 10.12" to null, "10.12." to null, "od 3. 12." to null, "platí 12.09" to null,
            "19,90" to 1990L, "19,90 Kč" to 1990L, "19.90" to 1990L, "19,-" to 1900L,
            "19.-" to 1900L, "1 299,90" to 129990L, "1\u00a0299,90" to 129990L,
            "1\u202f299,90" to 129990L, "Kč 19,90" to 1990L, "1990 Kč" to null,
            "Kč1990" to null, "1990" to null, "−19,90" to null, "- 19,90" to null,
            "19⁹⁰ Kč" to 1990L, "Kč1⁹⁰" to 190L, "19⁹⁰" to null,
            "-Kč 19,90" to null, "99 999,99" to 9999999L, "100 000,00" to null, "100000.00" to null,
            "1 kg = 39,80" to null, "39,80/kg" to null, "30 %" to null, "19,90 %" to null,
            "1000 000,00" to null, "12 34,90" to null, "12345 678,90" to null,
            "199-" to 19900L, "-199-" to null, "199 Kč" to 19900L, "199" to null,
            "1990-" to 199000L, "19 Kč" to 1900L, "1 kg 39,80 Kč" to null, "100 g 12,34 Kč" to null,
            "19,900" to null, "0,00" to 0L, "19,9" to null, "" to null,
            " ".repeat(60) + "19,90" to null
        )
        for ((text, expected) in cases) assertEquals(expected, PriceText.parse(text), text)
    }

    @Test fun tallestPriceThenReadingOrder() {
        fun line(text: String, height: Double) = OcrLine(text, NormRect(0.0, 0.0, 1.0, height), 90, height)
        assertEquals(1290L, PriceText.parse(listOf(line("30,00", 0.1), line("12,90", 0.2),
            line("10,50", 0.2), line("-30 %", 0.3))))
    }

    @Test fun flattenedPriceRequiresGeometryEvenBesideCurrency() {
        val digits = OcrLine("1990", NormRect(0.1, 0.2, 0.2, 0.1), 90, 0.1)
        val currency = OcrLine("Kč", NormRect(0.32, 0.21, 0.08, 0.08), 90, 0.08)
        assertNull(PriceText.parse(listOf(digits, currency)))
        val raised = digits.copy(text = "19⁹⁰")
        assertEquals(1990L, PriceText.parse(listOf(raised, currency)))
        assertNull(PriceText.parse(listOf(raised, currency.copy(box = currency.box.copy(top = 0.7)))))
        assertEquals(1990L, OcrSuggestion.from(OcrResult(listOf(raised, currency), 1)).priceMinor)
        assertEquals(1990L, OcrSuggestion.from(OcrResult(listOf(raised.copy(text = "19⁹⁰ Kč")), 1)).priceMinor)
        assertEquals(19900L, PriceText.parse(listOf(digits.copy(text = "199"), currency)))
        assertNull(PriceText.parse(listOf(digits, currency.copy(box = currency.box.copy(top = 0.7)))))
    }
}
