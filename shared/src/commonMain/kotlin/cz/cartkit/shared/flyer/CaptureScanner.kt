package cz.cartkit.shared.flyer

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal data class CaptureHit(val value: JsonElement, val nextOffset: Int)

/** Jeden skener na fázi. Sourozenecké větve mohou sdílet stejný dokument i výchozí pozici. */
internal class CaptureScanner {
    private var remaining = SCAN_CHARS
    private var document: String? = null
    private val lastByStep = mutableMapOf<Int, Pair<Int, CaptureHit>>()

    fun charge(chars: Int) {
        budget(chars <= remaining, "Rozpočet hledání v dokumentu")
        remaining -= chars
    }

    fun read(text: String, index: Int, step: JsonObject, from: Int, inMainCard: Boolean = false): CaptureHit {
        if (document !== text) {
            lastByStep.clear()
            document = text
        }
        lastByStep[index]?.let { (offset, hit) -> if (offset == from) return hit }

        // Před hledáním rezervujeme horní mez práce i pro neúspěšný nález.
        val available = text.length - from
        if (step["pattern"].string() == "json") {
            charge(available)
            val marker = step["after"].string()
            val found = text.indexOf(marker, from)
            checkRecipe(found >= 0, "Značka v HTML nenalezena")
            return jsonLiteral(text, found + marker.length)
        }
        charge(available + minOf(available, MAX_CAPTURE + 1))
        var start = from
        var end = text.length
        val tag = step["tag"]?.string()
        if (tag != null) charge(2 * minOf(available, MAX_TAG))
        if (inMainCard) {
            charge(available)
            end = mainCardEnd(text, from)
        }
        if (tag != null) {
            start = text.indexOf("<" + tag + " ", from)
            checkRecipe(start in from until end, "Tag v HTML nenalezen")
            val fragment = text.substring(start, minOf(end, start + MAX_TAG))
            val close = fragment.indexOf('>')
            checkRecipe(close >= 0, "Tag je příliš dlouhý")
            end = start + close
        }
        val marker = step["after"].string()
        val found = if (tag == null && !inMainCard) text.indexOf(marker, start) else {
            val relative = text.substring(start, end).indexOf(marker)
            if (relative < 0) -1 else start + relative
        }
        checkRecipe(found >= 0, "Značka v HTML nenalezena")
        val begin = found + marker.length
        val window = text.substring(begin, minOf(end, begin + MAX_CAPTURE + 1))
        val pattern = step["pattern"].string()
        val match = capturePatterns.getValue(pattern).matchAt(window, 0) ?: reject("Prázdný záchyt")
        val stop = if (pattern == "[^<]+") '<' else '"'
        checkRecipe(window.getOrNull(match.value.length) == stop, "Neukončený nebo dlouhý záchyt")
        val hit = CaptureHit(JsonPrimitive(match.value), begin + match.value.length)
        lastByStep[index] = from to hit
        return hit
    }
}

// Kurzor je za href uvnitř otevíracího div hlavní karty Rossmannu. Neúplný blok odmítneme.
private fun mainCardEnd(text: String, from: Int): Int {
    var depth = 1
    var index = text.indexOf('<', from)
    while (index >= 0) {
        if (text.startsWith("</div>", index)) {
            if (--depth == 0) return index
        } else if (text.startsWith("<div", index) && text.getOrNull(index + 4)?.let { it == '>' || it.isWhitespace() } == true) {
            depth++
        }
        index = text.indexOf('<', index + 1)
    }
    reject("Neúplný hlavní blok letáku")
}
