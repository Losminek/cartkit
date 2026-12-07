package cz.cartkit.shared.watch

import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.model.WatchTerm

fun normalize(s: String): String = buildString {
    var space = false
    for (c in s.lowercase()) {
        val ch = when (c) {
            in '\u0300'..'\u036f' -> continue
            'á', 'ä' -> 'a'
            'č' -> 'c'
            'ď' -> 'd'
            'é', 'ě' -> 'e'
            'í' -> 'i'
            'ľ', 'ĺ', 'ł' -> 'l'
            'ň' -> 'n'
            'ó', 'ô', 'ö' -> 'o'
            'ř', 'ŕ' -> 'r'
            'š' -> 's'
            'ť' -> 't'
            'ú', 'ů', 'ü' -> 'u'
            'ý' -> 'y'
            'ž' -> 'z'
            else -> c
        }
        if (ch.isLetterOrDigit()) {
            if (space) append(' ')
            if (ch == 'ß') append("ss") else append(ch)
            space = false
        } else space = isNotEmpty()
    }
}

fun validExpression(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.length !in 1..60 || trimmed.startsWith('\u0000')) return false
    val tokens = normalize(trimmed).split(' ')
    return tokens.size <= 5 && tokens.any { it.length >= 2 }
}

internal fun encodeChains(ids: Collection<String>): String {
    require(ids.all { id -> ChainCatalog.entries.any { it.id == id } })
    return ids.distinct().sorted().joinToString(",")
}

fun WatchTerm.acceptsChain(chain: String) = deletedAt == null && enabled &&
    (chains.isEmpty() || chain in chains.split(','))

// One non-searchable character also satisfies the v7 database length constraint.
internal const val DELETED_WATCH_TEXT = "-"

internal fun WatchTerm.expressionKey() = normalize(text) to chains

private val chainIds = ChainCatalog.entries.map { it.id }.toSet()
private val maxFilterSize = chainIds.joinToString(",").length

internal fun validWatchFilter(chains: String): Boolean {
    if (chains.isEmpty()) return true
    if (chains.length > maxFilterSize) return false
    val ids = chains.split(',')
    return ids.all { it in chainIds } && ids.distinct().sorted().joinToString(",") == chains
}

internal fun validTerms(rows: List<WatchTerm>): Boolean {
    val active = rows.filter { it.deletedAt == null }
    return active.size <= FieldLimits.WATCH_TERMS &&
        active.all { it.text.length <= 60 && it.text == it.text.trim() && validExpression(it.text) } &&
        active.distinctBy { it.expressionKey() }.size == active.size
}

internal class WatchExpression(text: String) {
    private val tokens = normalize(text).split(' ').filter(String::isNotEmpty)
    fun matches(text: String): Boolean {
        val words = normalize(text).split(' ')
        return tokens.isNotEmpty() && tokens.all { token ->
            if (token.length < 3 || !token.all(Char::isLetter)) token in words
            else {
                val stem = if (token.length >= 4 && token.last() in "aeiouy") token.dropLast(1) else token
                words.any { it.startsWith(stem) }
            }
        }
    }
}
