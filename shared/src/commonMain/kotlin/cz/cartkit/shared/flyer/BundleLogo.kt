package cz.cartkit.shared.flyer

import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.chain.RasterType

private const val MAX_EDGE = 1024
private fun ByteArray.u(i: Int) = this[i].toInt() and 255
private fun ByteArray.tag(i: Int, text: String) = text.indices.all { u(i + it) == text[it].code }
private fun ByteArray.little(i: Int, count: Int) =
    (0 until count).fold(0L) { value, n -> value or (u(i + n).toLong() shl (8 * n)) }

internal fun validBundleLogo(path: String, data: ByteArray): Boolean {
    if (data.size !in 1..LOGO_BYTES) return false
    return when (LogoPolicy.type(data)) {
        RasterType.PNG -> {
            fun number(i: Int) = (0..3).fold(0L) { value, n -> value * 256 + data.u(i + n) }
            path.endsWith(".png") && data.size >= 33 && number(8) == 13L && data.tag(12, "IHDR") &&
                number(16) in 1..MAX_EDGE.toLong() && number(20) in 1..MAX_EDGE.toLong()
        }
        RasterType.WEBP -> path.endsWith(".webp") && data.size >= 20 && data.little(4, 4) == data.size - 8L &&
            data.webpImage(12, data.size)
        else -> false
    }
}

private data class Dimensions(val width: Int, val height: Int) {
    fun bounded() = width in 1..MAX_EDGE && height in 1..MAX_EDGE
}

// Check both the canvas and actual encoded frame headers. ANMF may contain image chunks only.
private fun ByteArray.webpImage(from: Int, end: Int, frame: Dimensions? = null): Boolean {
    var offset = from
    var canvas: Dimensions? = frame
    var still = false
    var animated = false
    var animationHeader = false
    fun extendedSize(i: Int) = Dimensions(1 + little(i, 3).toInt(), 1 + little(i + 3, 3).toInt())
    while (offset + 8 <= end) {
        val length = little(offset + 4, 4)
        val start = offset + 8
        if (length > end - start) return false
        val size = length.toInt()
        val encoded = when {
            tag(offset, "VP8 ") -> {
                if (size < 10 || u(start) and 1 != 0 || !tag(start + 3, "\u009d\u0001*")) return false
                Dimensions(little(start + 6, 2).toInt() and 0x3fff, little(start + 8, 2).toInt() and 0x3fff)
            }
            tag(offset, "VP8L") -> {
                if (size < 5 || u(start) != 0x2f) return false
                val bits = little(start + 1, 4)
                Dimensions(1 + (bits and 0x3fff).toInt(), 1 + ((bits shr 14) and 0x3fff).toInt())
            }
            else -> null
        }
        when {
            encoded != null -> {
                if (still || animationHeader || !encoded.bounded() || (canvas != null && encoded != canvas)) return false
                still = true
            }
            tag(offset, "VP8X") -> {
                if (frame != null || offset != from || size != 10) return false
                canvas = extendedSize(start + 4)
                if (!canvas.bounded()) return false
            }
            tag(offset, "ANIM") -> {
                if (frame != null || canvas == null || still || animationHeader || size != 6) return false
                animationHeader = true
            }
            tag(offset, "ANMF") -> {
                if (!animationHeader || canvas == null || size < 16) return false
                val dims = extendedSize(start + 6)
                if (2 * little(start, 3) + dims.width > canvas.width ||
                    2 * little(start + 3, 3) + dims.height > canvas.height) return false
                if (!webpImage(start + 16, start + size, dims)) return false
                animated = true
            }
        }
        offset = start + size + (size and 1)
    }
    return offset == end && (still || animated)
}
