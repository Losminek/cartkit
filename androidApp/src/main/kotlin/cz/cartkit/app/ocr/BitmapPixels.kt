package cz.cartkit.app.ocr

import android.graphics.Bitmap
import cz.cartkit.shared.ocr.OcrImage
import cz.cartkit.shared.ocr.Preprocessing

fun Bitmap.toOcrImage(): OcrImage {
    // Preserve dimensions for the port's typed error without allocating oversized buffers.
    if (width.toLong() * height > 16_000_000L || minOf(width, height) < 32)
        return OcrImage(width, height, byteArrayOf())
    val row = IntArray(width)
    val pixels = ByteArray(width * height)
    for (y in 0 until height) {
        getPixels(row, 0, width, 0, y, width, 1)
        for (x in row.indices) pixels[y * width + x] = Preprocessing.grayscale(row[x])
    }
    return OcrImage(width, height, pixels)
}
