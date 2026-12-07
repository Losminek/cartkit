package cz.cartkit.app

import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.nativeFormat
import kotlin.test.assertEquals
import org.testng.annotations.Test
import zxingcpp.BarcodeReader

class NativeFormatTest {
    @Test fun everyInstalledReaderFormatHasAnExpectedMapping() {
        val expected = buildMap<String, BarcodeFormat?> {
            for (format in BarcodeFormat.entries.filter { it.writable }) put(format.name, format)
            put("CODE_39_STD", BarcodeFormat.CODE_39)
            put("CODE_39_EXT", BarcodeFormat.CODE_39)
            put("ISBN", BarcodeFormat.EAN_13)
            put("ITF_14", BarcodeFormat.ITF)
            put("QR_CODE_MODEL_2", BarcodeFormat.QR_CODE)
            put("AZTEC_CODE", BarcodeFormat.AZTEC)
            put("COMPACT_PDF_417", BarcodeFormat.PDF_417)
            put("MAXI_CODE", BarcodeFormat.MAXICODE)
            put("DATA_BAR", BarcodeFormat.RSS_14)
            put("DATA_BAR_OMNI", BarcodeFormat.RSS_14)
            put("DATA_BAR_EXP", BarcodeFormat.RSS_EXPANDED)
            for (name in listOf(
                "NONE", "ALL", "ALL_READABLE", "ALL_CREATABLE", "ALL_LINEAR", "ALL_MATRIX",
                "ALL_GS1", "ALL_RETAIL", "ALL_INDUSTRIAL", "CODE_32", "PZN",
                "DATA_BAR_STK", "DATA_BAR_STK_OMNI", "DATA_BAR_LTD",
                "DATA_BAR_EXP_STK", "EAN_UPC", "EAN_5", "EAN_2", "TELEPEN",
                "TELEPEN_ALPHA", "TELEPEN_NUMERIC", "OTHER_BARCODE", "DX_FILM_EDGE",
                "MICRO_PDF_417", "AZTEC_RUNE", "QR_CODE_MODEL_1", "MICRO_QR_CODE", "RMQR_CODE",
            )) put(name, null)
        }
        val actual = BarcodeReader.Format.entries.associate { it.name to nativeFormat(it.name) }
        assertEquals(expected, actual)
    }
}
