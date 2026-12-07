package cz.cartkit.shared.list

import com.google.zxing.BinaryBitmap
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.BarcodeImage
import cz.cartkit.shared.card.generateBarcode
import kotlin.test.*
import org.testng.annotations.DataProvider
import org.testng.annotations.Test

class ListQrTest : ListDb() {
    private fun payload(item: String) = """{"f":"nakupy-seznam","v":1,"n":"Nákup","i":[$item]}"""

    @Test fun utf8ThroughQrSymbol() {
        val row = repo.createListItem(list.id, "Žluťoučký sýr") { it.copy(quantity = "1.5", unit = "kg", checked = true) }
        val text = assertIs<QrExport.Ready>(encodeListQr(list.name, listOf(row))).payload
        val matrix = assertIs<BarcodeImage.Ready>(generateBarcode(BarcodeFormat.QR_CODE, text, "UTF-8", 480, 480)).matrix
        val pixels = IntArray(matrix.width * matrix.height) { p ->
            if (matrix[p % matrix.width, p / matrix.width]) 0xff000000.toInt() else -1
        }
        val bitmap = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(matrix.width, matrix.height, pixels)))
        val read = MultiFormatReader().decode(bitmap, mapOf(com.google.zxing.DecodeHintType.PURE_BARCODE to true)).text
        assertEquals(text, read)
        assertEquals(ListPreview(list.name, listOf(SharedItem(row.text, "1.5", "kg", true))),
            assertIs<QrImport.Ready>(decodeListQr(read)).preview)
    }

    @Test fun sizeUsesBytesAndVariantsAreIndependent() {
        val row = repo.createListItem(list.id, "ž".repeat(300))
        val checked = row.copy(checked = true)
        val rows = listOf(row, checked)
        assertEquals(QrExport.TooLarge, encodeListQr("A", rows))
        assertIs<QrExport.Ready>(encodeListQr("A", rows, true))
        assertEquals(QrExport.Empty, encodeListQr("A", listOf(checked), true))
        assertEquals(QrExport.Empty, encodeListQr("A", listOf(row.copy(deletedAt = 1))))
    }

    @Test fun includesExactByteAndCharacterLimits() {
        val row = repo.createListItem(list.id, "x")
        val rows = listOf(row, row.copy(text = "y".repeat(300)))
        val short = assertIs<QrExport.Ready>(encodeListQr("A", rows)).payload
        val fill = "x".repeat(1 + ShareLimits.QR_BYTES - short.encodeToByteArray().size)
        val full = listOf(row.copy(text = fill), rows.last())
        val payload = assertIs<QrExport.Ready>(encodeListQr("A", full)).payload
        assertEquals(ShareLimits.QR_BYTES, payload.encodeToByteArray().size)
        assertEquals(QrExport.TooLarge, encodeListQr("AA", full))
        assertIs<QrImport.Ready>(decodeListQr(payload.padEnd(ShareLimits.QR_CHARS)))
    }

    @Test fun ignoresUnknownFieldsAndCleansDecodedStrings() {
        val text = """{"n":"N\u202eá\nkup","f":"nakupy-seznam","i":[{"t":"a\u0000\tb","x":[3]}],"extra":null,"v":1}"""
        assertEquals(ListPreview("Ná kup", listOf(SharedItem("a b"))), assertIs<QrImport.Ready>(decodeListQr(text)).preview)
    }

    @DataProvider(name = "badQr")
    fun badQr(): Array<Array<Any>> {
        val item = """{"t":"a"}"""
        val valid = payload(item)
        val invalid = mutableListOf("https://example.invalid", "1234", "{", valid.replace("nakupy-seznam", "other"),
            valid.replace(""""v":1,""", ""), valid.replace(""""n":"Nákup",""", ""),
            valid.replace(""","i":[$item]""", ""), payload(""), payload("""{"t":""}"""), payload("""{"t":null}"""),
            payload("""{"t":"a","t":"b"}"""), payload("""{"t":"a","\u0074":"b"}"""),
            valid.replace(""""v":1""", """"v":1,"v":1"""), payload("""{"t": "a", "u":"ks"}"""))
        for (q in listOf("1", "\"1,5\"", "\"01\"", "\"0\"", "\"10000\"", "\"1.2345\"", "\"1.0\""))
            invalid += payload("""{"t":"a","q":$q}""")
        invalid += payload("""{"t":"a","q":"1","u":"kusy"}""")
        for (c in listOf("true", "\"1\"", "0", "2", "1.0")) invalid += payload("""{"t":"a","c":$c}""")
        val cases = invalid.map { arrayOf<Any>(it, QrImport.Invalid) }.toMutableList()
        cases += arrayOf<Any>(valid.replace(""""v":1""", """"v":2"""), QrImport.NewerVersion)
        val limits = listOf(payload("""{"t":"a","x":[[1]]}"""), payload(List(201) { item }.joinToString(",")),
            " ".repeat(4097), payload("""{"t":"VALUE"}""".replace("VALUE", "č".repeat(513))),
            valid.replace("Nákup", "a".repeat(257)))
        for (value in limits) cases += arrayOf<Any>(value, QrImport.Limit)
        return cases.toTypedArray()
    }

    @Test(dataProvider = "badQr") fun rejectsMalformedQr(input: String, expected: QrImport) {
        assertEquals(expected, decodeListQr(input))
    }
}
