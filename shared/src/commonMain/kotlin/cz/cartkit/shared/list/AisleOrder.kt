package cz.cartkit.shared.list

import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.model.ListItem
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

private const val SESSION_GAP_MS = 45 * 60_000L
internal fun aisleSessionEnded(last: Long, now: Long) =
    now < last || (now >= Long.MIN_VALUE + SESSION_GAP_MS && last < now - SESSION_GAP_MS)

internal data class AisleKeys(val name: String, val head: String?, val category: String?) {
    // Separate namespaces keep a category or a common head from overwriting an exact match.
    fun keys() = listOfNotNull(name.takeIf { it.isNotEmpty() }?.let { "n:$it" },
        head?.let { "h:$it" }, category?.let { "c:$it" })
}

private val unitAmount = Regex("""(?<![\p{L}\p{N}])\d+(?:[.,]\d+)?\s*(?:kg|dkg|mg|g|ml|cl|dl|l|ks|bal)\b""")
private val multiplier = Regex("""(?<![\p{L}\p{N}])\d+\s*[x×](?=\s|\d|$)""")
private val separators = Regex("""[^\p{L}\p{N}]+""")

internal fun aisleKeys(text: String, category: String?): AisleKeys {
    val name = separators.replace(unitAmount.replace(multiplier.replace(searchKey(text), " "), " "), " ").trim().take(64).trimEnd()
    val head = name.split(' ').firstOrNull { it.count(Char::isLetter) >= 3 }
    val group = category?.let { separators.replace(searchKey(it), " ").trim().take(64).trimEnd() }
    return AisleKeys(name, head, group?.takeIf { it.isNotEmpty() })
}

internal data class AisleObservation(val at: Long, val keys: AisleKeys)

/** Input is one session in chronological order. Each key gets one vote per shopping trip. */
internal fun sessionRanks(checks: List<AisleObservation>): Map<String, Double>? {
    if (checks.size < 3 || checks.last().at - checks.first().at < 120_000L) return null
    val sums = mutableMapOf<String, Double>()
    val counts = mutableMapOf<String, Int>()
    var clusterStart = 0
    for ((i, check) in checks.withIndex()) {
        if (i > 0 && check.at - checks[i - 1].at >= 3_000) clusterStart = i
        val rank = clusterStart.toDouble() / checks.lastIndex
        for (key in check.keys.keys()) {
            sums[key] = sums.getOrElse(key) { 0.0 } + rank
            counts[key] = counts.getOrElse(key) { 0 } + 1
        }
    }
    return sums.mapValues { (key, sum) -> sum / counts.getValue(key) }
}

internal data class LearnedRank(val rank: Double, val samples: Long)
internal fun learnRank(previous: LearnedRank?, observation: Double): LearnedRank {
    if (previous == null) return LearnedRank(observation, 1)
    val weight = maxOf(0.3, 1.0 / (previous.samples + 1))
    return LearnedRank(previous.rank + weight * (observation - previous.rank), minOf(20, previous.samples + 1))
}

/** A snapshot for detail and widget. An empty map also produces ordinary addition order. */
@Serializable
@ConsistentCopyVisibility
data class AisleOrder internal constructor(val sessions: Long, private val ranks: Map<String, Double>) {
    val available get() = sessions >= 2

    fun encode(): String = Json.encodeToString(this)

    companion object {
        fun decode(snapshot: String): AisleOrder? = try { Json.decodeFromString<AisleOrder>(snapshot) }
            catch (_: SerializationException) { null }
    }

    fun sorted(items: List<ListItem>): List<ListItem> {
        if (!available) return detailOrder(items)
        val rows = items.filter { it.deletedAt == null }
        val rankById = rows.filterNot { it.checked }.associate { row ->
            row.id to aisleKeys(row.text, row.category).keys().firstNotNullOfOrNull(ranks::get)
        }
        // Null sorts first. Checked rows have no rank and retain their usual order.
        return rows.sortedWith(compareBy(ListItem::checked, { rankById[it.id] }, ListItem::position, ListItem::id))
    }
}
