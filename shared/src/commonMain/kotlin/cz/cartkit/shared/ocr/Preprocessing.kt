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

    /** Two tails of the luminance histogram. Midtones alone give no polarity evidence. */
    fun polarities(image: OcrImage): List<Boolean> {
        var dark = 0
        var light = 0
        for (byte in image.gray) {
            when (byte.toInt() and 255) {
                in 0..95 -> dark++
                in 160..255 -> light++
            }
        }
        return when {
            dark >= image.gray.size * .60 && light > 0 -> listOf(true)
            light >= image.gray.size * .60 && dark > 0 -> listOf(false)
            else -> listOf(false, true)
        }
    }

    fun inverted(image: OcrImage) = image.copy(gray = ByteArray(image.gray.size) {
        image.gray[it].toInt().inv().toByte()
    })

    /** Caller validates the input with OcrImage.failure() before preprocessing. */
    fun apply(image: OcrImage, config: OcrConfig): OcrImage {
        require(image.failure() == null)
        if (config == OcrConfig.RAW) return image
        val resized = resize(image, 900)
        if (config != OcrConfig.PRE_BIN) return resized
        val threshold = otsu(resized.gray)
        return resized.copy(gray = ByteArray(resized.gray.size) {
            if ((resized.gray[it].toInt() and 255) <= threshold) 0 else -1
        })
    }

    /** Same bilinear filter and four-megapixel ceiling for full crops and price regions. */
    fun resize(image: OcrImage, shortSide: Int): OcrImage {
        require(shortSide > 0 && image.width > 0 && image.height > 0 &&
            image.width.toLong() * image.height == image.gray.size.toLong())
        val upscale = (shortSide.toDouble() / min(image.width, image.height)).coerceAtLeast(1.0)
        val scale = min(upscale, sqrt(4_000_000.0 / image.gray.size))
        fun size(side: Int): Int {
            if (scale == upscale && upscale > 1 && side == min(image.width, image.height)) return shortSide
            return (side * scale).toInt().coerceAtLeast(1)
        }
        val width = size(image.width)
        val height = size(image.height)
        return if (width == image.width && height == image.height) image else {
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
