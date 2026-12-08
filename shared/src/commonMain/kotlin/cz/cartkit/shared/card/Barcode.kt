package cz.cartkit.shared.card

import cz.cartkit.shared.FieldLimits

enum class BarcodeFormat {
    AZTEC, CODABAR, CODE_39, CODE_93, CODE_128, DATA_MATRIX, EAN_8, EAN_13, ITF,
    PDF_417, QR_CODE, UPC_A, UPC_E, MAXICODE, RSS_14, RSS_EXPANDED, NONE;

    val writable get() = this !in setOf(MAXICODE, RSS_14, RSS_EXPANDED, NONE)
}

enum class BarcodeError { EMPTY, LENGTH, CHARACTERS, CHECKSUM, ENCODING }

/** Strip grouping only between ASCII digits. Embedded line breaks are barcode content. */
fun normalizeBarcodeValue(raw: String): String {
    val value = raw.trim()
    if (value.isEmpty() || value.first() !in '0'..'9' || value.last() !in '0'..'9') return value
    if (value.any { it !in '0'..'9' && it != '-' && it.category != CharCategory.SPACE_SEPARATOR }) return value
    return value.filter { it in '0'..'9' }
}

fun inferBarcodeFormat(raw: String): BarcodeFormat? {
    val value = normalizeBarcodeValue(raw)
    if (value.isEmpty() || value.length > FieldLimits.CODE) return null
    val gtin = when (value.length) {
        13 -> BarcodeFormat.EAN_13
        12 -> BarcodeFormat.UPC_A
        8 -> BarcodeFormat.EAN_8
        else -> null
    }
    if (gtin != null && validateBarcode(gtin, value) == null) return gtin
    val linear = value.all { it in '0'..'9' } || (value.length <= 80 && value.all { it in ' '..'~' })
    return if (linear && validateBarcode(BarcodeFormat.CODE_128, value) == null) BarcodeFormat.CODE_128
    else BarcodeFormat.QR_CODE
}

/** UPC-E's checksum is computed on its expanded eleven-digit UPC-A payload. */
private fun expandUpce(value: String): String {
    val digits = value.substring(1, 7)
    return value[0] + when (val last = digits.last()) {
        '0', '1', '2' -> digits.take(2) + last + "0000" + digits.substring(2, 5)
        '3' -> digits.take(3) + "00000" + digits.substring(3, 5)
        '4' -> digits.take(4) + "00000" + digits[4]
        else -> digits.take(5) + "0000" + last
    } + value.last()
}

/** Reverse UPC-E zero suppression only when regenerating the candidate reproduces every digit. */
fun compressExpandedUpce(ean: String): String? {
    if (ean.length != 13 || ean[0] != '0' || ean[1] !in "01" || validateBarcode(BarcodeFormat.EAN_13, ean) != null) return null
    val manufacturer = ean.substring(2, 7)
    val product = ean.substring(7, 12)
    val digits = when {
        manufacturer[2] in '0'..'2' && manufacturer.endsWith("00") && product.startsWith("00") ->
            manufacturer.take(2) + product.takeLast(3) + manufacturer[2]
        manufacturer.endsWith("00") && product.startsWith("000") -> manufacturer.take(3) + product.takeLast(2) + "3"
        manufacturer.endsWith("0") && product.startsWith("0000") -> manufacturer.take(4) + product.last() + "4"
        product.startsWith("0000") && product.last() in '5'..'9' -> manufacturer + product.last()
        else -> return null
    }
    val compact = ean[1] + digits + ean.last()
    return compact.takeIf { "0" + expandUpce(it) == ean }
}

private fun gtinLength(format: BarcodeFormat) = when (format) {
    BarcodeFormat.EAN_13 -> 13
    BarcodeFormat.EAN_8, BarcodeFormat.UPC_E -> 8
    BarcodeFormat.UPC_A -> 12
    else -> null
}

private fun checkDigit(payload: String): Char {
    val sum = payload.reversed().mapIndexed { i, c -> c.digitToInt() * if (i % 2 == 0) 3 else 1 }.sum()
    return ((10 - sum % 10) % 10).digitToChar()
}

internal fun completeCatimaCheckDigit(format: BarcodeFormat, value: String): String {
    val length = gtinLength(format) ?: return value
    if (value.length != length - 1 || value.any { it !in '0'..'9' }) return value
    if (format == BarcodeFormat.UPC_E && value.first() !in "01") return value
    val payload = if (format == BarcodeFormat.UPC_E) expandUpce(value + '0').dropLast(1) else value
    return value + checkDigit(payload)
}

fun validateBarcode(format: BarcodeFormat, value: String): BarcodeError? {
    if (format == BarcodeFormat.NONE) return null
    if (value.isEmpty()) return BarcodeError.EMPTY
    if (value.length > FieldLimits.CODE) return BarcodeError.LENGTH
    val length = gtinLength(format)
    if (length != null) {
        if (value.length != length) return BarcodeError.LENGTH
        if (value.any { it !in '0'..'9' }) return BarcodeError.CHARACTERS
        if (format == BarcodeFormat.UPC_E && value.first() !in "01") return BarcodeError.CHARACTERS
        val expanded = if (format == BarcodeFormat.UPC_E) expandUpce(value) else value
        return if (checkDigit(expanded.dropLast(1)) == expanded.last()) null else BarcodeError.CHECKSUM
    }
    return when (format) {
        BarcodeFormat.ITF -> when {
            value.length % 2 != 0 || value.length > 80 -> BarcodeError.LENGTH
            value.any { it !in '0'..'9' } -> BarcodeError.CHARACTERS
            else -> null
        }
        BarcodeFormat.CODE_39 -> when {
            value.length > 80 -> BarcodeError.LENGTH
            value.any { it.code > 127 } -> BarcodeError.CHARACTERS
            else -> null
        }
        BarcodeFormat.CODABAR -> {
            val guarded = value.first() in 'A'..'D' && value.last() in 'A'..'D' && value.length >= 2
            val body = if (guarded) value.substring(1, value.lastIndex) else value
            when {
                body.isEmpty() || value.length > 128 -> BarcodeError.LENGTH
                body.any { it !in "0123456789-$:/.+" } -> BarcodeError.CHARACTERS
                else -> null
            }
        }
        BarcodeFormat.CODE_93 -> if (value.length > 80) BarcodeError.LENGTH else null
        BarcodeFormat.CODE_128 -> if (value.length > 256) BarcodeError.LENGTH else null
        else -> null
    }
}

/** Names from zxing-cpp Android 3.1.1. Unknown or unsupported symbols can still supply a card number. */
fun nativeFormat(name: String): BarcodeFormat? = when (name) {
    "CODABAR" -> BarcodeFormat.CODABAR
    "CODE_39", "CODE_39_STD", "CODE_39_EXT" -> BarcodeFormat.CODE_39
    "CODE_93" -> BarcodeFormat.CODE_93
    "CODE_128" -> BarcodeFormat.CODE_128
    "ITF", "ITF_14" -> BarcodeFormat.ITF
    "EAN_13", "ISBN" -> BarcodeFormat.EAN_13
    "EAN_8" -> BarcodeFormat.EAN_8
    "UPC_A" -> BarcodeFormat.UPC_A
    "UPC_E" -> BarcodeFormat.UPC_E
    "PDF_417", "COMPACT_PDF_417" -> BarcodeFormat.PDF_417
    "AZTEC", "AZTEC_CODE" -> BarcodeFormat.AZTEC
    "QR_CODE", "QR_CODE_MODEL_2" -> BarcodeFormat.QR_CODE
    "DATA_MATRIX" -> BarcodeFormat.DATA_MATRIX
    "MAXI_CODE" -> BarcodeFormat.MAXICODE // Exact identity, displayed as a number/photo.
    "CODE_32", "PZN" -> null
    "DATA_BAR", "DATA_BAR_OMNI" -> BarcodeFormat.RSS_14
    "DATA_BAR_EXP" -> BarcodeFormat.RSS_EXPANDED
    "DATA_BAR_STK", "DATA_BAR_STK_OMNI", "DATA_BAR_LTD", "DATA_BAR_EXP_STK" -> null
    "MICRO_PDF_417", "AZTEC_RUNE", "QR_CODE_MODEL_1", "MICRO_QR_CODE", "RMQR_CODE",
    "EAN_2", "EAN_5", "TELEPEN", "TELEPEN_ALPHA", "TELEPEN_NUMERIC", "DX_FILM_EDGE", "OTHER_BARCODE" -> null
    "NONE", "EAN_UPC", "ALL", "ALL_READABLE", "ALL_CREATABLE", "ALL_LINEAR", "ALL_MATRIX",
    "ALL_GS1", "ALL_RETAIL", "ALL_INDUSTRIAL" -> null
    else -> null
}
