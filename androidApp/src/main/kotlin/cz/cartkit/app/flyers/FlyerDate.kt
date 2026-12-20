package cz.cartkit.app.flyers

import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

internal data class FlyerDateLabels(val short: String, val full: String)

// A quoted literal can contain pattern letters (for example Latvian 'gada').
private val patternFields = Regex("""'(?:''|[^'])*'|d+|M+|L+|y+""")

internal fun flyerDateLabels(date: LocalDate, today: LocalDate, locale: Locale): FlyerDateLabels {
    val full = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(date)
    if (date.year != today.year) return FlyerDateLabels(full, full)

    val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
        FormatStyle.MEDIUM, null, IsoChronology.INSTANCE, locale)
    val fields = patternFields.findAll(pattern).filter { it.value.first() != '\'' }.toList()
    val monthDay = fields.filter { it.value.first() != 'y' }
    val start = monthDay.first().range.first
    val end = monthDay.last().range.last + 1
    val suffix = when {
        fields.last() == monthDay.last() -> pattern.substring(end)
        pattern.startsWith(". ", end) -> "." // Ordinal month in e.g. "d. M. y".
        else -> ""
    }
    val short = DateTimeFormatter.ofPattern(pattern.substring(start, end) + suffix, locale).format(date)
    return FlyerDateLabels(short, full)
}
