package cz.cartkit.shared.card

import kotlin.math.pow
import kotlin.math.roundToInt

private fun luminance(argb: Long): Double {
    fun linear(shift: Int): Double {
        val channel = ((argb shr shift) and 255) / 255.0
        return if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
    }
    return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
}

/** WCAG contrast of two opaque sRGB colors. Composite translucent layers over their backdrop first. */
fun contrastRatio(a: Long, b: Long): Double {
    val first = luminance(a)
    val second = luminance(b)
    return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
}

private const val WHITE = 0xffffffffL
private const val BLACK = 0xff000000L
private const val WARM_INK = 0xff17130aL

fun storeInk(argb: Long): Long = when {
    contrastRatio(WHITE, argb) >= 4.5 -> WHITE
    contrastRatio(WARM_INK, argb) >= 4.5 -> WARM_INK
    else -> BLACK // Only the narrow mid-tone gap, e.g. #777777.
}

data class StoreHeader(val background: Long, val ink: Long)

fun storeHeader(argb: Long): StoreHeader {
    for (tenths in 8 downTo 0) {
        fun channel(shift: Int) = (((argb shr shift) and 255) * tenths / 10.0).roundToInt().toLong() shl shift
        val background = BLACK or channel(16) or channel(8) or channel(0)
        val ink = if (contrastRatio(WHITE, background) >= contrastRatio(WARM_INK, background)) WHITE else WARM_INK
        if (contrastRatio(ink, background) >= 4.5) return StoreHeader(background, ink)
    }
    error("Black always meets the white ink threshold")
}
