package cz.cartkit.shared.card

import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatWriter
import com.google.zxing.WriterException
import com.google.zxing.common.BitMatrix
import cz.cartkit.shared.model.Card
import java.nio.charset.Charset
import com.google.zxing.BarcodeFormat as WriterFormat

sealed interface BarcodeImage {
    data class Ready(val matrix: BitMatrix) : BarcodeImage
    data class Invalid(val reason: BarcodeError) : BarcodeImage
    data object Unavailable : BarcodeImage
}

fun barcodeEditError(original: Card?, format: BarcodeFormat, value: String, encoding: String?): BarcodeError? {
    if (original != null && original.barcodeFormat == format.name && original.barcodeValue == value &&
        original.barcodeEncoding == encoding) return null
    return (generateBarcode(format, value, encoding, 1, 1) as? BarcodeImage.Invalid)?.reason
}

fun generateBarcode(format: BarcodeFormat?, value: String, encoding: String? = null,
                    width: Int = 640, height: Int = 240): BarcodeImage {
    if (format == null) return BarcodeImage.Unavailable
    validateBarcode(format, value)?.let { return BarcodeImage.Invalid(it) }
    if (!format.writable) return BarcodeImage.Unavailable
    return try {
        val hints = mutableMapOf<EncodeHintType, Any>()
        if (format in setOf(BarcodeFormat.QR_CODE, BarcodeFormat.AZTEC, BarcodeFormat.PDF_417, BarcodeFormat.DATA_MATRIX)) {
            val charset = encoding?.let(Charset::forName)
                ?: if (Charsets.ISO_8859_1.newEncoder().canEncode(value)) Charsets.ISO_8859_1 else Charsets.UTF_8
            if (!charset.canEncode() || !charset.newEncoder().canEncode(value)) return BarcodeImage.Invalid(BarcodeError.ENCODING)
            hints[EncodeHintType.CHARACTER_SET] = charset.name()
            if (format == BarcodeFormat.DATA_MATRIX) hints[EncodeHintType.DATA_MATRIX_COMPACT] = true
        }
        val matrix = try {
            MultiFormatWriter().encode(value, WriterFormat.valueOf(format.name), width, height, hints)
        } catch (_: IllegalArgumentException) {
            return BarcodeImage.Invalid(BarcodeError.CHARACTERS)
        }
        BarcodeImage.Ready(matrix)
    } catch (_: RuntimeException) {
        BarcodeImage.Invalid(BarcodeError.ENCODING)
    } catch (_: WriterException) {
        BarcodeImage.Invalid(BarcodeError.ENCODING)
    }
}
