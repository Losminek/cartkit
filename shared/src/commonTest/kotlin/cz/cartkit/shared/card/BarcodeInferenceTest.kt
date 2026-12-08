package cz.cartkit.shared.card

import cz.cartkit.shared.FieldLimits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BarcodeInferenceTest {
    private fun expect(raw: String, format: BarcodeFormat?, normalized: String = raw) {
        assertEquals(normalized, normalizeBarcodeValue(raw))
        val inferred = inferBarcodeFormat(raw)
        assertEquals(format, inferred, raw)
        if (inferred != null) assertNull(validateBarcode(inferred, normalized), raw)
    }

    @Test fun retailFormatsRequireMatchingLengthAndChecksum() {
        expect("1234 5678 9012 8", BarcodeFormat.EAN_13, "1234567890128")
        expect("\n 0360-0029 1452\t", BarcodeFormat.UPC_A, "036000291452")
        expect("9638\u00a05074", BarcodeFormat.EAN_8, "96385074")
        for (invalid in listOf("1234567890129", "036000291453", "96385075", "1234567890")) {
            expect(invalid, BarcodeFormat.CODE_128)
        }
    }

    @Test fun textIsOnlyTrimmedAndUsesAnEncodableFormat() {
        expect("  AB-12 34  ", BarcodeFormat.CODE_128, "AB-12 34")
        expect("-123", BarcodeFormat.CODE_128)
        expect("12-34-", BarcodeFormat.CODE_128)
        expect("---", BarcodeFormat.CODE_128)
        expect("A".repeat(79) + "~", BarcodeFormat.CODE_128)
        expect("A".repeat(81), BarcodeFormat.QR_CODE)
        expect("Číslo-42", BarcodeFormat.QR_CODE)
        expect("１２３４", BarcodeFormat.QR_CODE)
        expect("12\n34", BarcodeFormat.QR_CODE)
        expect("12\t34", BarcodeFormat.QR_CODE)
        expect("A\u007fB", BarcodeFormat.QR_CODE)
        expect("", null)
        expect(" \r\n ", null, "")
    }

    @Test fun longNumericPayloadUsesCode128WhileValidationAllowsIt() {
        expect("0".repeat(81), BarcodeFormat.CODE_128)
        expect("0".repeat(256), BarcodeFormat.CODE_128)
        expect("0".repeat(257), BarcodeFormat.QR_CODE)
        expect("x".repeat(FieldLimits.CODE), BarcodeFormat.QR_CODE)
        expect("x".repeat(FieldLimits.CODE + 1), null)
    }
}
