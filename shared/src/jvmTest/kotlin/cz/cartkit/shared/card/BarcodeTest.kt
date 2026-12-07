package cz.cartkit.shared.card

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.BarcodeFormat as ReaderFormat
import kotlin.test.assertEquals
import kotlin.test.assertContains
import kotlin.test.assertNull
import org.testng.annotations.Test

class BarcodeTest {
    @Test fun allWritableFormatsRoundTrip() {
        val samples = mapOf(
        BarcodeFormat.AZTEC to "A1234", BarcodeFormat.CODABAR to "A1234B",
        BarcodeFormat.CODE_39 to "ABC-12", BarcodeFormat.CODE_93 to "ABC-12",
        BarcodeFormat.CODE_128 to "001234", BarcodeFormat.DATA_MATRIX to "C1234",
        BarcodeFormat.EAN_8 to "96385074", BarcodeFormat.EAN_13 to "5901234123457",
        BarcodeFormat.ITF to "123456", BarcodeFormat.PDF_417 to "P12345",
        BarcodeFormat.QR_CODE to "QR-123", BarcodeFormat.UPC_A to "036000291452",
        BarcodeFormat.UPC_E to "04252614"
        )
        assertEquals(BarcodeFormat.entries.filter { it.writable }.toSet(), samples.keys)
        for ((format, value) in samples) {
            val bits = (generateBarcode(format, value, width = 560, height = 320) as BarcodeImage.Ready).matrix
            // Include the quiet zone even for writers that emit modules right up to the edge.
            val width = bits.width + 64
            val height = bits.height + 64
            val pixels = IntArray(width * height) { -1 }
            for (y in 0 until bits.height) for (x in 0 until bits.width) {
                if (bits[x,y]) pixels[(y+32)*width+x+32] = 0xff000000.toInt()
            }
            val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(width, height, pixels)))
            val expected = ReaderFormat.valueOf(format.name)
            val read = MultiFormatReader().decode(bitmap, mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(expected),
                DecodeHintType.RETURN_CODABAR_START_END to true,
                DecodeHintType.TRY_HARDER to true))
            assertEquals(expected, read.barcodeFormat)
            assertEquals(value, read.text, format.name)
        }
    }

    @Test fun invalidInputsReturnTypedErrors() {
        val bad = listOf(Triple(BarcodeFormat.EAN_13, "5901234123458", BarcodeError.CHECKSUM),
            Triple(BarcodeFormat.EAN_13, "590124123457", BarcodeError.LENGTH),
            Triple(BarcodeFormat.EAN_8, "9638507", BarcodeError.LENGTH),
            Triple(BarcodeFormat.UPC_A, "03600029145", BarcodeError.LENGTH),
            Triple(BarcodeFormat.UPC_E, "0425261", BarcodeError.LENGTH),
            Triple(BarcodeFormat.ITF, "123", BarcodeError.LENGTH),
            Triple(BarcodeFormat.CODE_39, "Č", BarcodeError.CHARACTERS),
            Triple(BarcodeFormat.QR_CODE, "", BarcodeError.EMPTY),
            Triple(BarcodeFormat.UPC_E, "04252615", BarcodeError.CHECKSUM))
        for ((format, value, error) in bad) {
            assertEquals(BarcodeImage.Invalid(error), generateBarcode(format, value))
        }
        for (format in BarcodeFormat.entries.filterNot { it.writable }) {
            assertEquals(BarcodeImage.Unavailable, generateBarcode(format, "123"))
        }
    }

    @Test fun supplementaryCharacterNeverEscapesTwoDimensionalWriters() {
        for (format in listOf(BarcodeFormat.DATA_MATRIX, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417, BarcodeFormat.QR_CODE)) {
            val result = generateBarcode(format, "A😀B")
            if (result !is BarcodeImage.Ready) assertEquals(BarcodeImage.Invalid(BarcodeError.ENCODING), result, format.name)
        }
    }

    @Test fun writerDistinguishesInvalidCharactersFromInvalidEncoding() {
        // The Code 128 writer rejects this non-ASCII character after domain validation.
        assertEquals(BarcodeImage.Invalid(BarcodeError.CHARACTERS), generateBarcode(BarcodeFormat.CODE_128, "AČB"))
        assertEquals(BarcodeImage.Invalid(BarcodeError.ENCODING), generateBarcode(BarcodeFormat.QR_CODE, "AB", "invalid charset"))
    }

    @Test fun physicalChecklistAndCardSpecIncludeAllIrreversibleCode39Pairs() {
        val cwd = java.io.File(".").canonicalFile
        val docs = if (cwd.resolve("docs").isDirectory) cwd.resolve("docs") else cwd.resolve("../docs")
        val spec = docs.resolve("funkce/karty.md").readText().substringAfter("## 3.").substringBefore("## 4.")
        val checklist = docs.resolve("testovani.md").readLines().single { it.startsWith("| F1c |") }
        for ((location, text) in mapOf("karty.md §3" to spec, "F1c" to checklist)) {
            val mappings = text.filterNot { it == '`' || it.isWhitespace() }
            for (pair in listOf("/D→$", "/E→%", "/K→+", "/M→-", "/N→.", "/O→/")) {
                assertContains(mappings, pair, message = location)
            }
        }
    }

    @Test fun nativeFormatsKeepIdentity() {
        BarcodeFormat.entries.filter { it.writable }.forEach { assertEquals(it, nativeFormat(it.name)) }
        assertEquals(BarcodeFormat.MAXICODE, nativeFormat("MAXI_CODE"))
        for (name in listOf("MAXICODE", "DATA_BAR_EXPANDED", "RSS_14", "RSS_EXPANDED", "UNKNOWN")) {
            assertNull(nativeFormat(name), name)
        }
    }
}
