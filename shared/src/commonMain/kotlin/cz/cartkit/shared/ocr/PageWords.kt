package cz.cartkit.shared.ocr

import cz.cartkit.shared.watch.normalize
import kotlin.math.abs

private val token = Regex("""[\p{L}\p{M}\p{N}]+""")

/** Bound both vocabulary and edit-distance work on untrusted page text. */
fun correctPageWords(input: String, page: String): String {
    val words = token.findAll(page.take(16_384)).map { it.value }
        .filter { it.length in 3..34 && it.all(Char::isLetter) }
        .take(1024).distinctBy { it.lowercase() }.groupBy(::normalize)
    return flyerText(token.replace(flyerText(input.take(512))) { match ->
        val word = match.value
        if (word.length !in 4..32 || !word.all(Char::isLetter)) return@replace word
        val key = normalize(word)
        words[key]?.let { matches ->
            val original = matches.singleOrNull() ?: return@replace word
            if (original.length != word.length) return@replace word
            return@replace buildString {
                original.forEachIndexed { index, c -> append(if (word[index].isUpperCase()) c.uppercaseChar() else c.lowercaseChar()) }
            }
        }
        val limit = if (word.length <= 6) 1 else 2
        var best = limit + 1
        var candidate: String? = null
        for ((other, matches) in words) {
            val cutoff = minOf(best, limit)
            if (abs(other.length - key.length) > cutoff) continue
            val distance = distanceWithin(key, other, cutoff)
            if (distance > cutoff) continue
            if (distance < best) {
                candidate = matches.singleOrNull()
                best = distance
            } else {
                candidate = null
            }
        }
        candidate ?: word
    })
}

private fun distanceWithin(a: String, b: String, limit: Int): Int {
    var previous = IntArray(b.length + 1) { it }
    var next = IntArray(previous.size)
    for (i in a.indices) {
        next[0] = i + 1
        for (j in b.indices) {
            next[j + 1] = minOf(next[j] + 1, previous[j + 1] + 1, previous[j] + if (a[i] == b[j]) 0 else 1)
        }
        if (next.min() > limit) return limit + 1
        val swap = previous
        previous = next
        next = swap
    }
    return previous.last()
}
