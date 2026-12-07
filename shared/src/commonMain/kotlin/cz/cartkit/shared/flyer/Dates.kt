package cz.cartkit.shared.flyer

import kotlin.math.abs
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

private fun leap(year: Int) = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
private fun monthLength(year: Int, month: Int) = when (month) {
    2 -> if (leap(year)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

private data class Day(val year: Int, val month: Int, val day: Int) {
    init { checkRecipe(year in 1..9999 && month in 1..12 && day in 1..monthLength(year, month), "Neplatné datum") }
    val ordinal: Int get() {
        val y = year - 1
        return 365 * y + y / 4 - y / 100 + y / 400 + (1 until month).sumOf { monthLength(year, it) } + day
    }
    fun iso() = listOf(year.toString().padStart(4, '0'), month.toString().padStart(2, '0'),
        day.toString().padStart(2, '0')).joinToString("-")
}

private val isoPattern = Regex("""(\d{4})-(\d{2})-(\d{2})""")
private fun isoDay(value: String): Day {
    val g = isoPattern.matchEntire(value)?.groupValues ?: reject("Očekáváno datum ISO")
    return Day(g[1].toInt(), g[2].toInt(), g[3].toInt())
}
internal fun daysBetween(from: String, to: String) = isoDay(to).ordinal - isoDay(from).ordinal
internal fun iso(value: String) = isoDay(value).iso()

private val czech = Regex("""\s*(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4})?\s*(?:[-–—]|až)\s*(\d{1,2})\.\s*(\d{1,2})\.\s*(\d{4})?\s*""")
private val labelled = Regex("""(?:[^\p{Nd}]*\s)?od\s+(\d{1,2}\.\s*\d{1,2}\.)\s+do\s+(\d{1,2}\.\s*\d{1,2}\.(?:\s*\d{4})?)\s*""")

/** K4: celý krátký rozsah „[popisek bez číslic] od D. M. do D. M. [RRRR]“ sdílí výběr roku a mez 62 dnů. */
internal fun dateRange(text: String, today: String): Pair<String, String> {
    val now = isoDay(today)
    checkRecipe(text.length <= MAX_DATE_TEXT, "Dlouhé datum")
    val normalized = text.replace('\u00a0', ' ')
    val matched = czech.matchEntire(normalized) ?: labelled.matchEntire(normalized)?.let { range ->
        czech.matchEntire(range.groupValues[1] + " - " + range.groupValues[2])
    }
    val g = matched?.groupValues ?: reject("Neznámý rozsah dat")
    val d1 = g[1].toInt()
    val m1 = g[2].toInt()
    val d2 = g[4].toInt()
    val m2 = g[5].toInt()
    val rollover = if (m2 < m1 || (m2 == m1 && d2 < d1)) 1 else 0
    val fixedEnd = g[6].toIntOrNull()
    val fixedStart = g[3].toIntOrNull() ?: fixedEnd?.minus(rollover)
    val years = fixedStart?.let { it..it } ?: (now.year - 1..now.year + 1)
    val candidates = years.mapNotNull { year ->
        val end = fixedEnd ?: year + rollover
        if (year !in 1..9999 || end !in 1..9999 || d1 !in 1..monthLength(year, m1) || d2 !in 1..monthLength(end, m2)) null
        else Day(year, m1, d1) to Day(end, m2, d2)
    }.filter { (a, b) -> b.ordinal - a.ordinal in 0 until MAX_RANGE_DAYS }
    val (a, b) = candidates.minByOrNull { (a, b) ->
        abs(now.ordinal - now.ordinal.coerceIn(a.ordinal, b.ordinal))
    } ?: reject("Neplatný rozsah dat")
    return a.iso() to b.iso()
}

// Czech stores use CET/CEST. Since 1996 both transitions are at 01:00 UTC
// on the last Sunday of March / October. Plain ISO dates are already store days.
@OptIn(kotlin.time.ExperimentalTime::class)
internal fun businessDay(value: String): String {
    if ('T' !in value) return iso(value)
    val instant = try { Instant.parse(value) } catch (_: IllegalArgumentException) { reject("Chybný čas s offsetem") }
    val utc = instant.toString()
    val day = isoDay(utc.substringBefore('T'))
    checkRecipe(day.year >= 1996, "Nepodporovaný rok obchodního dne")
    fun transition(month: Int): String {
        val last = Day(day.year, month, 31)
        return Day(day.year, month, 31 - last.ordinal % 7).iso() + "T01:00:00Z"
    }
    val summer = instant >= Instant.parse(transition(3)) && instant < Instant.parse(transition(10))
    return (instant + (if (summer) 2 else 1).hours).toString().substringBefore('T')
}
