package cz.cartkit.shared.reminder

import cz.cartkit.shared.model.Reminder
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

data class ReminderOccurrence(val reminder: Reminder, val time: Instant)

private fun Reminder.onDate(date: LocalDate, zone: ZoneId): Instant? {
    if (!ReminderRules.includes(days, date.dayOfWeek.value)) return null
    // atZone shifts by the gap duration and selects the earlier offset in an overlap.
    return date.atTime(LocalTime.ofSecondOfDay(minuteOfDay * 60)).atZone(zone).toInstant()
}

private fun Reminder.active() = enabled && deletedAt == null

fun nextFire(reminders: List<Reminder>, after: Instant, zone: ZoneId): Instant? =
    reminders.asSequence().filter { it.active() }.mapNotNull { rule ->
        val threshold = maxOf(after, Instant.ofEpochMilli(rule.updatedAt))
        val date = threshold.atZone(zone).toLocalDate()
        // Include yesterday for gaps that displace a late-night time into the next date.
        (-1L..7L).mapNotNull { rule.onDate(date.plusDays(it), zone) }.filter { it > threshold }.minOrNull()
    }.minOrNull()

fun due(reminders: List<Reminder>, from: Instant, to: Instant, zone: ZoneId,
        grace: Duration = Duration.ofHours(2)): List<ReminderOccurrence> {
    require(!grace.isNegative)
    if (to <= from) return emptyList()
    val earliest = to.minus(grace)
    val first = maxOf(from, earliest).atZone(zone).toLocalDate().minusDays(1)
    val last = to.atZone(zone).toLocalDate()
    val occurrences = mutableListOf<ReminderOccurrence>()
    for (rule in reminders.filter { it.active() }) {
        val threshold = maxOf(from, Instant.ofEpochMilli(rule.updatedAt))
        var date = first
        while (date <= last) {
            val time = rule.onDate(date, zone)
            if (time != null && time > threshold && time >= earliest && time <= to) {
                occurrences += ReminderOccurrence(rule, time)
            }
            date = date.plusDays(1)
        }
    }
    return occurrences.distinct().sortedWith(compareBy({ it.time }, { it.reminder.id }))
}
