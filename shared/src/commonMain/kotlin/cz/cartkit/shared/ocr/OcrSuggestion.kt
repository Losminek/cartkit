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
        private val regularPrice = Regex("""běžná\s+cena\s+([0-9]{1,5}(?:[.,](?:[0-9]{2}|[-–])|-)(?:\s*Kč)?)""",
            RegexOption.IGNORE_CASE)

        internal fun regularPriceMinor(text: String): Long? =
            regularPrice.matchEntire(text)?.let { PriceText.parse(it.groupValues[1]) }

        private fun suggestedPrice(lines: List<OcrLine>, minimum: Double): Long? {
            val repeated = PriceText.corroborated(lines)
            val all = PriceText.candidates(lines, repeated = repeated).distinct()
            if (all.isEmpty()) return null
            val references = lines.mapNotNull { line -> regularPriceMinor(line.text)?.let { line to it } }
            val prominent = PriceText.candidates(lines, flattened = false, minHeight = minimum, repeated = repeated)
                .distinct() - references.map { it.second }.toSet()
            val single = all.singleOrNull()
            if (single != null && single in prominent) return single

            val confirmed = repeated.filterKeys { it.height >= minimum }.values.distinct().singleOrNull()
            if (confirmed != null && prominent.singleOrNull() == confirmed &&
                PriceText.candidates(lines, minHeight = minimum, repeated = repeated).all { it == confirmed }) return confirmed

            val (reference, referenceMinor) = references.singleOrNull { (line, _) -> line.confidence >= 80 }
                ?: return null

            // A smaller reference label can sit directly above the current price on the same tag.
            val current = lines.filter { line ->
                val a = reference.box
                val b = line.box
                b.height >= 1.5 * a.height && b.height >= minimum &&
                    b.top - a.top - a.height in -a.height * .25..b.height &&
                    minOf(a.left + a.width, b.left + b.width) - maxOf(a.left, b.left) >= minOf(a.width, b.width) * .5
            }.singleOrNull { PriceText.parse(it.text) != null } ?: return null
            val offer = PriceText.parse(current.text) ?: return null
            return offer.takeIf { current.confidence >= 60 && offer < referenceMinor && offer in prominent &&
                all.all { n -> n == offer || n == referenceMinor } }
        }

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
            val price = suggestedPrice(priceLines, minimum)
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
