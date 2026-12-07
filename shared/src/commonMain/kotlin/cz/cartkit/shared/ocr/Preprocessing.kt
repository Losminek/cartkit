package cz.cartkit.shared.ocr

import kotlin.math.min
import kotlin.math.sqrt

object Preprocessing {
    fun grayscale(argb: Int): Byte {
        val r = argb ushr 16 and 255
        val g = argb ushr 8 and 255
        val b = argb and 255
        return ((77 * r + 150 * g + 29 * b + 128) ushr 8).toByte()
    }

    /** Caller validates the input with OcrImage.failure() before preprocessing. */
    fun apply(image: OcrImage, config: OcrConfig): OcrImage {
        require(image.failure() == null)
        if (config == OcrConfig.RAW) return image
        val upscale = (400.0 / min(image.width, image.height)).coerceIn(1.0, 3.0)
        val scale = min(upscale, sqrt(4_000_000.0 / image.gray.size))
        val width = (image.width * scale).toInt().coerceAtLeast(1)
        val height = (image.height * scale).toInt().coerceAtLeast(1)
        val resized = if (width == image.width && height == image.height) image else {
            // Centre-to-centre bilinear interpolation keeps antialiased glyph edges.
            val pixels = ByteArray(width * height)
            val columns = DoubleArray(width) { coordinate(it, image.width, width) }
            for (y in 0 until height) {
                val sy = coordinate(y, image.height, height)
                val top = sy.toInt() * image.width
                val bottom = min(sy.toInt() + 1, image.height - 1) * image.width
                val fy = sy - sy.toInt()
                for (x in columns.indices) {
                    val sx = columns[x]
                    val left = sx.toInt()
                    val right = min(left + 1, image.width - 1)
                    val fx = sx - left
                    fun mix(row: Int): Double {
                        val a = image.gray[row + left].toInt() and 255
                        val b = image.gray[row + right].toInt() and 255
                        return a + (b - a) * fx
                    }
                    pixels[y * width + x] = (mix(top) * (1 - fy) + mix(bottom) * fy + 0.5).toInt().toByte()
                }
            }
            OcrImage(width, height, pixels)
        }
        if (config != OcrConfig.PRE_BIN) return resized
        val threshold = otsu(resized.gray)
        return resized.copy(gray = ByteArray(resized.gray.size) {
            if ((resized.gray[it].toInt() and 255) <= threshold) 0 else -1
        })
    }

    private fun coordinate(index: Int, source: Int, target: Int) =
        ((index + 0.5) * source / target - 0.5).coerceIn(0.0, source - 1.0)

    private fun otsu(pixels: ByteArray): Int {
        val histogram = IntArray(256)
        for (pixel in pixels) histogram[pixel.toInt() and 255]++
        val total = histogram.indices.sumOf { it.toLong() * histogram[it] }
        var count = 0
        var sum = 0L
        var best = -1.0
        var threshold = 127
        for (i in histogram.indices) {
            count += histogram[i]
            sum += i.toLong() * histogram[i]
            if (count == 0) continue
            val rest = pixels.size - count
            if (rest == 0) break
            val difference = sum.toDouble() / count - (total - sum).toDouble() / rest
            val variance = count.toDouble() * rest * difference * difference
            if (variance > best) {
                best = variance
                threshold = i
            }
        }
        return threshold
    }
}
