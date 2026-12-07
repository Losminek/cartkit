package cz.cartkit.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.zxing.EncodeHintType
import com.google.zxing.pdf417.PDF417Writer
import cz.cartkit.app.cards.NativeScanner
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.cards.Scan
import cz.cartkit.app.cards.toBitmap
import cz.cartkit.shared.card.*
import cz.cartkit.shared.model.Card
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ImageScannerTest {
    @get:org.junit.Rule val storage: org.junit.rules.TestRule = cz.cartkit.app.lists.ListStorageRule()

    private val scanner = NativeScanner()
    private fun code(format: BarcodeFormat, value: String): Bitmap {
        val matrix = (generateBarcode(format, value, width = 540, height = 300) as BarcodeImage.Ready).matrix
        val image = Bitmap.createBitmap(matrix.width + 64, matrix.height + 64, Bitmap.Config.ARGB_8888)
        Canvas(image).apply { drawColor(Color.WHITE); drawBitmap(matrix.toBitmap(), 32f, 32f, null) }
        return image
    }

    @Test fun readsEveryWritableFormat() {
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
        samples.forEach { (format, value) ->
            assertEquals(format.name, listOf(Scan(value, format)), scanner.scan(code(format, value)))
        }
    }

    @Test fun blankAndTwoCodes() {
        val image = Bitmap.createBitmap(1280, 480, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        canvas.drawColor(Color.WHITE)
        assertEquals(emptyList<Scan>(), scanner.scan(image))
        val format = BarcodeFormat.QR_CODE
        canvas.drawBitmap(code(format, "A001"), 0f, 25f, null)
        canvas.drawBitmap(code(format, "B002"), 620f, 25f, null)
        assertEquals(setOf(Scan("A001",format), Scan("B002",format)), scanner.scan(image).toSet())
    }

    @Test fun upceScanCanBeRenderedAndScannedAgain() {
        val expected = Scan("04252614", BarcodeFormat.UPC_E)
        val first = scanner.scan(code(BarcodeFormat.UPC_E, expected.value)).single()
        assertEquals(expected, first)
        assertEquals(first, scanner.scan(code(requireNotNull(first.format), first.value)).single())
    }

    @Test fun nativeGtinNormalizesUpcaAndPreservesUpceFallback() {
        fun result(format: BarcodeFormat, text: String) = cz.cartkit.app.cards.nativeScan(format, text, null)
        assertEquals(Scan("036000291452", BarcodeFormat.UPC_A), result(BarcodeFormat.EAN_13, "0036000291452"))
        assertEquals(Scan("036000291452", BarcodeFormat.UPC_A), result(BarcodeFormat.UPC_A, "036000291452"))
        assertEquals(Scan("5901234123457", BarcodeFormat.EAN_13), result(BarcodeFormat.EAN_13, "5901234123457"))
        assertEquals(Scan("036000291452", BarcodeFormat.EAN_13), result(BarcodeFormat.EAN_13, "036000291452"))
        assertEquals(Scan("003600029145A", BarcodeFormat.EAN_13), result(BarcodeFormat.EAN_13, "003600029145A"))
        assertEquals(Scan("04252614", BarcodeFormat.UPC_E), result(BarcodeFormat.UPC_E, "0042100005264"))
        assertEquals(Scan("11234538", BarcodeFormat.UPC_E), result(BarcodeFormat.UPC_E, "0112300000458"))
        assertEquals(Scan("11234540", BarcodeFormat.UPC_E), result(BarcodeFormat.UPC_E, "0112340000050"))
        assertEquals(Scan("11234593", BarcodeFormat.UPC_E), result(BarcodeFormat.UPC_E, "0112345000093"))
        assertEquals(Scan("0012345678905", BarcodeFormat.EAN_13), result(BarcodeFormat.UPC_E, "0012345678905"))
        assertEquals(Scan("0042100005265", BarcodeFormat.EAN_13), result(BarcodeFormat.UPC_E, "0042100005265"))
        assertEquals(Scan("5901234123457", BarcodeFormat.EAN_13), result(BarcodeFormat.UPC_E, "5901234123457"))
    }

    @Test fun producesPickerSample() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        java.io.File(context.cacheDir, "picker-sample.png").outputStream().use {
            check(code(BarcodeFormat.EAN_13, "5901234123457").compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun scanAndSave(symbol: Bitmap, expectedFormat: BarcodeFormat): Card {
        val read = scanner.scan(symbol).single()
        assertEquals(expectedFormat, read.format)
        val format = requireNotNull(read.format)
        assertNull(validateBarcode(format, read.value))
        val app = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .targetContext.applicationContext as android.app.Application
        val repo = cz.cartkit.app.cards.CardStorage.repository(app)
        val store = repo.createStore("Test", 42)
        try {
            val card = repo.createCard(store.id, read.value, format.name, read.value)
            try {
                val saved = repo.cards().single { it.id == card.id }
                assertEquals(read.value, saved.number)
                assertEquals(read.value, saved.barcodeValue)
                assertEquals(format.name, saved.barcodeFormat)
                return saved
            } finally { repo.deleteCard(card.id) }
        } finally { repo.deleteStore(store.id) }
    }

    @Test fun extendedCode39LowercaseSurvivesSaveRenderAndRescan() {
        val symbol = code(BarcodeFormat.CODE_39, "AB+A")
        val saved = scanAndSave(symbol, BarcodeFormat.CODE_39)
        assertEquals("ABa", saved.barcodeValue)
        val format = BarcodeFormat.valueOf(saved.barcodeFormat)
        val rendered = code(format, saved.barcodeValue)
        assertTrue(symbol.sameAs(rendered))
        assertEquals(Scan(saved.barcodeValue, format), scanner.scan(rendered).single())
    }

    @Test fun extendedCode39SlashMStoresDecodedHyphen() {
        val saved = scanAndSave(code(BarcodeFormat.CODE_39, "12/M3"), BarcodeFormat.CODE_39)
        assertEquals("12-3", saved.barcodeValue)
    }

    @Test fun isbnAndItf14KeepDigitsAndFormatInDatabase() {
        assertEquals(BarcodeImage.Invalid(BarcodeError.CHECKSUM), generateBarcode(BarcodeFormat.EAN_13, "9788074320001"))
        for ((format, digits) in listOf(BarcodeFormat.EAN_13 to "9788074320002", BarcodeFormat.ITF to "15400141288763")) {
            val saved = scanAndSave(code(format, digits), format)
            assertEquals(digits, saved.number)
            assertEquals(digits, saved.barcodeValue)
            assertEquals(Scan(digits, format), scanner.scan(code(format, saved.barcodeValue)).single())
        }
    }

    @Test fun compactPdf417KeepsTextAfterRenderingAsFullPdf417() {
        val text = "Compact PDF417"
        val compact = PDF417Writer().encode(text, com.google.zxing.BarcodeFormat.PDF_417,
            540, 300, mapOf(EncodeHintType.PDF417_COMPACT to true)).toBitmap()
        val scan = scanner.scan(compact).single()
        assertEquals(Scan(text, BarcodeFormat.PDF_417), scan)
        assertEquals(scan, scanner.scan(code(BarcodeFormat.PDF_417, scan.value)).single())
    }

    @Test fun unsupportedVariantPrefillsNumberOnlyCard() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                for (variant in listOf("CODE_32", "PZN")) {
                    model.select(Scan("0012345", nativeFormat(variant)))
                    val draft = requireNotNull(model.state.value.draft)
                    assertEquals(BarcodeFormat.NONE, draft.format)
                    assertEquals("0012345", draft.number)
                    assertEquals(R.string.card_number_only_scan, model.state.value.error)
                }
            }
        }
    }
}
