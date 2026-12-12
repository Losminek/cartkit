package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect

data class OcrLine(val text: String, val box: NormRect, val confidence: Int, val height: Double)
data class OcrResult(val lines: List<OcrLine>, val millis: Long, val inverted: Boolean = false)
enum class OcrFailure { TOO_SMALL, TOO_LARGE, TIMEOUT, CANCELLED, ENGINE }

sealed interface OcrOutcome {
    data class Success(val result: OcrResult) : OcrOutcome
    data class Failure(val kind: OcrFailure) : OcrOutcome
}

/** Caller cancellation returns CANCELLED promptly. The UI discards the cancelled call. */
fun interface OcrPort {
    suspend fun recognize(image: OcrImage): OcrOutcome
}

/** One luminance byte per pixel, in row-major order. */
data class OcrImage(val width: Int, val height: Int, val gray: ByteArray) {
    fun failure(): OcrFailure? = when {
        width.toLong() * height > 16_000_000L -> OcrFailure.TOO_LARGE
        minOf(width, height) < 32 -> OcrFailure.TOO_SMALL
        width.toLong() * height != gray.size.toLong() -> OcrFailure.ENGINE
        else -> null
    }
}

enum class OcrConfig(val id: String) {
    RAW("raw"), PRE("pre"), PRE_BIN("pre-bin"), PRE_SPARSE("pre-sparse"), PRICE_LINE("price-line");

    companion object { val production = PRICE_LINE }
}

/** Caps apply to UTF-8 output. Keep surrogate pairs intact at both boundaries. */
class OcrLineCollector {
    private val lines = mutableListOf<OcrLine>()
    private var bytesLeft = 4096
    val full: Boolean get() = lines.size >= 64 || bytesLeft == 0

    fun add(text: String, box: NormRect, confidence: Int) {
        if (full || text.isBlank()) return
        var end = 0
        while (end < minOf(200, text.length)) {
            val c = text[end]
            val pair = c.isHighSurrogate() && text.getOrNull(end + 1)?.isLowSurrogate() == true
            val bytes = when {
                pair -> 4
                c.code < 128 -> 1
                c.code < 2048 -> 2
                else -> 3
            }
            if (pair && end == 199 || bytes > bytesLeft) break
            bytesLeft -= bytes
            end += if (pair) 2 else 1
        }
        if (end > 0) lines += OcrLine(text.substring(0, end), box, confidence.coerceIn(0, 100), box.height)
    }

    fun result(millis: Long) = OcrResult(lines.toList(), millis)
}
