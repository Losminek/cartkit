package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect
import kotlin.math.ceil
import kotlin.math.floor

/** The anchor is an incomplete numeric line. Keep the surrounding crop for parser context. */
data class PriceRegion(val anchor: Int, val left: Int, val top: Int, val right: Int, val bottom: Int) {
    fun enlarged(image: OcrImage): OcrImage {
        val width = right - left
        val height = bottom - top
        val data = ByteArray(width * height)
        for (y in 0 until height) {
            val start = (top + y) * image.width + left
            image.gray.copyInto(data, y * width, start, start + width)
        }
        return Preprocessing.resize(OcrImage(width, height, data), 2 * minOf(width, height))
    }

    /** Accept a single explicit price covering the anchor. Preserve all neighbouring lines. */
    fun refined(original: List<OcrLine>, reread: List<OcrLine>, width: Int, height: Int): List<OcrLine>? {
        val line = reread.singleOrNull() ?: return null
        if (line.confidence < 60 || !completePrice.matches(line.text)) return null
        val price = PriceText.parse(line.text) ?: return null
        val digits = PriceText.normalizeDigits(original[anchor].text).filter(Char::isDigit)
        // The first pass already inserts a comma when glyph geometry confirms raised cents.
        // A numeric reread alone cannot split an ordinary string of digits into crowns and cents.
        if (digits != (price / 100).toString()) return null
        val context = original.filter { intersects(it.box, width, height) }
        if (context.any { excludedContext.containsMatchIn(it.text) || calendarDate.containsMatchIn(it.text) }) return null
        if (calendarDate.matches(line.text)) {
            val currencies = context.filter { it.text.trim().equals("Kč", ignoreCase = true) }.map { it.box }
            if (!PriceText.hasAdjacentCurrency(original[anchor].copy(text = digits), currencies)) return null
        }
        val box = line.box
        val mapped = NormRect((left + box.left * (right - left)) / width,
            (top + box.top * (bottom - top)) / height, box.width * (right - left) / width,
            box.height * (bottom - top) / height)
        val old = original[anchor].box
        if (old.left + old.width / 2 !in mapped.left..(mapped.left + mapped.width) ||
            old.top + old.height / 2 !in mapped.top..(mapped.top + mapped.height)) return null
        val collector = OcrLineCollector()
        original.forEachIndexed { index, item ->
            if (index == anchor) collector.add(line.text, mapped, line.confidence)
            else collector.add(item.text, item.box, item.confidence)
        }
        // An expanded price must not displace a neighbouring label at the output byte limit.
        return collector.result(0).lines.takeIf { lines ->
            lines.size == original.size && lines.indices.all { i ->
                lines[i].text == (if (i == anchor) line.text else original[i].text)
            }
        }
    }

    private fun intersects(box: NormRect, width: Int, height: Int): Boolean =
        maxOf(left.toDouble(), box.left * width) < minOf(right.toDouble(), (box.left + box.width) * width) &&
            maxOf(top.toDouble(), box.top * height) < minOf(bottom.toDouble(), (box.top + box.height) * height)

    companion object {
        private val excludedContext = Regex(
            """[%/=]|(?<!\p{L})(?:kg|g|ml|l|ks|od|do|platí)(?!\p{L})""", RegexOption.IGNORE_CASE)
        private val calendarDate = Regex("""(?<![0-9])0*(?:[1-9]|[12][0-9]|3[01])\.\s*(?:0?[1-9]|1[0-2])(?![0-9])""")
        private val completePrice = Regex("""[0-9]{1,5}(?:[.,] *(?:[0-9]{2}|[-–])|-)""")
        private val fragment = Regex("""[0-9]{1,7}["“”°*.,]?""")

        fun select(lines: List<OcrLine>, width: Int, height: Int): PriceRegion? {
            val anchor = lines.indices.filter {
                val line = lines[it]
                line.box.width > 0 && line.box.height > 0 && fragment.matches(PriceText.normalizeDigits(line.text))
            }.maxByOrNull { lines[it].box.height } ?: return null
            val box = lines[anchor].box
            val h = box.height * height
            val left = floor(box.left * width - .25 * h).toInt().coerceIn(0, width)
            val top = floor(box.top * height - .50 * h).toInt().coerceIn(0, height)
            val right = ceil((box.left + box.width) * width + 1.25 * h).toInt().coerceIn(left, width)
            val bottom = ceil((box.top + box.height) * height + .25 * h).toInt().coerceIn(top, height)
            return if (right > left && bottom > top) PriceRegion(anchor, left, top, right, bottom) else null
        }
    }
}
