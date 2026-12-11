package cz.cartkit.shared.ocr

/** Flyer-derived display strings. Even 120 UTF-16 units fit the 1024-byte item limit. */
fun flyerText(input: String, maxLength: Int = 120): String {
    require(maxLength in 1..120)
    val clean = buildString {
        var space = false
        for (c in input) {
            when {
                c.category == CharCategory.CONTROL || c.category == CharCategory.FORMAT ||
                    c == '\u034f' || c in '\ufe00'..'\ufe0f' -> continue
                c.isWhitespace() || c == '\u00a0' || c == '\u202f' -> space = isNotEmpty()
                else -> {
                    if (space) append(' ')
                    space = false
                    append(c)
                    if (length >= maxLength) break
                }
            }
        }
    }.take(maxLength).trimEnd().dropLastWhile { it.isHighSurrogate() }
    return clean.takeIf { it.any(Char::isLetterOrDigit) }.orEmpty()
}

data class OcrSuggestion(val name: String, val priceMinor: Long?) {
    companion object {
        private val priceUnit = Regex("""\b(?:kč|kg|g|ks|ml|l)\b""", RegexOption.IGNORE_CASE)

        fun from(result: OcrResult, pageText: String? = null, textLayer: Boolean = false): OcrSuggestion {
            val lines = result.lines.map { it.copy(text = flyerText(it.text)) }
                .sortedWith(compareBy({ it.box.top }, { it.box.left }))
            val priceLines = result.lines.filter { it.text.length <= 64 }.map {
                // A standalone superscript pair needs digits to survive flyerText's word filter.
                val raw = it.text.trim()
                val text = if (raw.isNotEmpty() && raw.all { c -> c in "⁰¹²³⁴⁵⁶⁷⁸⁹" }) PriceText.normalizeDigits(raw) else raw
                it.copy(text = flyerText(text))
            }
            val minimum = (lines.filter { it.height.isFinite() }.maxOfOrNull { it.height } ?: 0.0) * .5
            val unique = PriceText.candidates(priceLines).distinct().singleOrNull()
            val price = unique?.takeIf { it in PriceText.candidates(priceLines, flattened = false, minHeight = minimum) }
            fun name(line: OcrLine) = (textLayer || line.confidence >= 60) && line.height.isFinite() && line.height > 0 &&
                line.text.replace("Kč", "", ignoreCase = true).replace(priceUnit, "").count(Char::isLetter) >= (if (textLayer) 2 else 3)
            val tallest = lines.filter(::name).maxOfOrNull { it.height }
                ?: return OcrSuggestion("", price)
            val index = lines.indexOfFirst { name(it) && it.height >= tallest * .85 }
            val first = lines[index]
            val next = lines.getOrNull(index + 1)?.takeIf {
                name(it) && it.height in first.height * .85..first.height / .85 &&
                    it.box.top >= first.box.top + first.box.height * .5 &&
                    it.box.top <= first.box.top + first.box.height * 2.5 &&
                    minOf(first.box.left + first.box.width, it.box.left + it.box.width) >
                        maxOf(first.box.left, it.box.left)
            }
            val name = flyerText(listOfNotNull(first.text, next?.text).joinToString(" "))
            return OcrSuggestion(if (pageText == null) name else correctPageWords(name, pageText), price)
        }
    }
}
