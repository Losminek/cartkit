package cz.cartkit.app.cards

import android.graphics.Bitmap
import androidx.camera.core.ImageProxy
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.compressExpandedUpce
import cz.cartkit.shared.card.nativeFormat
import zxingcpp.BarcodeReader

data class Scan(val value: String, val format: BarcodeFormat?, val encoding: String? = null)

internal fun nativeScan(format: BarcodeFormat?, text: String, encoding: String?): Scan {
    if (format == BarcodeFormat.UPC_E && text.length == 13) {
        val compact = compressExpandedUpce(text) ?: return Scan(text, BarcodeFormat.EAN_13, encoding)
        return Scan(compact, format, encoding)
    }
    // UPC-A may be reported with the EAN-13 padding digit.
    if (format == BarcodeFormat.EAN_13 && text.length == 13 && text[0] == '0' && text.all { it in '0'..'9' }) {
        return Scan(text.drop(1), BarcodeFormat.UPC_A, encoding)
    }
    return Scan(text, format, encoding)
}

interface BarcodeScanner {
    fun scan(image: Bitmap): List<Scan>
    fun scan(frame: ImageProxy): List<Scan>
}

class NativeScanner : BarcodeScanner {
    private val reader = BarcodeReader(BarcodeReader.Options(
        textMode = BarcodeReader.TextMode.PLAIN,
        tryRotate = true,
        tryHarder = true,
        tryInvert = true,
    ))

    private fun results(found: List<BarcodeReader.Result>) = found.mapNotNull { result ->
        val value = result.text ?: return@mapNotNull null
        if (result.error != null || value.isEmpty()) return@mapNotNull null
        val format = nativeFormat(result.format.name)
        val raw = result.bytes
        val encoding = if (raw != null && value.any { it.code > 127 }) {
            listOf(Charsets.UTF_8, Charsets.ISO_8859_1).firstOrNull {
                it.newEncoder().canEncode(value) && value.toByteArray(it).contentEquals(raw)
            }?.name()
        } else null
        nativeScan(format, value, encoding)
    }.distinct()

    override fun scan(image: Bitmap) = results(reader.read(image))
    override fun scan(frame: ImageProxy) = results(reader.read(frame))
}
