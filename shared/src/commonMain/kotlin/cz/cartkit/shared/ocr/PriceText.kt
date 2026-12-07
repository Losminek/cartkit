package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect

/** Printed offer prices, in hundredths of a koruna. No floating-point rounding. */
object PriceText {
    private val grouped = """(?:[0-9]{1,3}(?: [0-9]{3})+|[0-9]+)"""
    private val amount = Regex(
        """(?<![\p{L}\d.,])(?:(?:Kč *)?($grouped)(?:[.,]([0-9]{2}|-)|-)(?: *Kč)?|Kč *([0-9]{1,7})|([0-9]{1,7}) *Kč)(?![\p{L}\d.,])""",
        RegexOption.IGNORE_CASE)
    private val digits = Regex("[0-9]{1,7}")
    private val ineligible = Regex("""[%/=]|(?<![\d.,])[-−–] *(?:Kč *)?\d|\d *(?:k?g|m?l|ks)\s*(?:Kč\s*)?\d""", RegexOption.IGNORE_CASE)

    private val datePrefix = Regex("""\b(?:od|do|platí)\s*$""", RegexOption.IGNORE_CASE)

    private fun prices(text: String, flattened: Boolean = true): List<Long> {
        if (text.length > 64) return emptyList()
        val line = text.replace('\u00a0', ' ').replace('\u202f', ' ').trim()
        if (ineligible.containsMatchIn(line)) return emptyList()
        val normalized = normalizeDigits(line)
        var previousEnd = 0
        return buildList {
            for (match in amount.findAll(normalized)) {
                // Refuse the tail of a malformed thousands group. Two complete adjacent prices are valid.
                val prefix = normalized.substring(previousEnd, match.range.first).trimEnd()
                previousEnd = match.range.last + 1
                if (prefix.lastOrNull()?.isDigit() == true || datePrefix.containsMatchIn(prefix)) continue
                val whole = match.groupValues[1]
                if (whole.isNotEmpty()) {
                    val crowns = whole.replace(" ", "").toLongOrNull() ?: continue
                    if (crowns <= 99_999) add(crowns * 100 + (match.groupValues[2].toIntOrNull() ?: 0))
                } else {
                    val value = match.groupValues[3].ifEmpty { match.groupValues[4] }
                    if (flattened || value.length < 4) add(withCurrency(value))
                }
            }
        }
    }

    private fun normalizeDigits(text: String) = buildString {
        for (c in text) {
            val digit = "⁰¹²³⁴⁵⁶⁷⁸⁹".indexOf(c)
            append(if (digit < 0) c else '0' + digit)
        }
    }

    private fun withCurrency(value: String) = value.toLong() * if (value.length < 4) 100 else 1

    fun parse(text: String): Long? = prices(text).firstOrNull()
    fun parse(lines: List<OcrLine>): Long? = candidates(lines).firstOrNull()
    internal fun candidates(lines: List<OcrLine>, flattened: Boolean = true, minHeight: Double = 0.0): List<Long> {
        val currencies = lines.filter { it.text.trim().equals("Kč", ignoreCase = true) }
        return lines.filter { it.height >= minHeight }.sortedByDescending { it.height }.flatMap { line ->
            val value = normalizeDigits(line.text.trim())
            if (line.text.length <= 64 && digits.matches(value) && currencies.any { adjacent(line.box, it.box) })
                listOfNotNull(withCurrency(value).takeIf { flattened || value.length < 4 })
            else prices(line.text, flattened)
        }
    }

    private fun adjacent(a: NormRect, b: NormRect): Boolean {
        val dy = minOf(a.top + a.height, b.top + b.height) - maxOf(a.top, b.top)
        val dx = maxOf(a.left - (b.left + b.width), b.left - (a.left + a.width))
        return dy > 0 && dx <= maxOf(a.height, b.height)
    }
}
