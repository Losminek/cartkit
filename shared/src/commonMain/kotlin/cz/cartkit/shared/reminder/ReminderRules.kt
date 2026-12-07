package cz.cartkit.shared.reminder

/** ISO weekday numbering, Monday = 1. SQLite stores both rule fields as integers. */
object ReminderRules {
    fun dayBit(isoDay: Int): Long {
        require(isoDay in 1..7)
        return 1L shl (isoDay - 1)
    }

    fun includes(days: Long, isoDay: Int) = days and dayBit(isoDay) != 0L
    fun valid(days: Long, minuteOfDay: Long) = days in 1L..127L && minuteOfDay in 0L..1439L

    fun minute(hour: Int, minute: Int): Long {
        require(hour in 0..23 && minute in 0..59)
        return hour * 60L + minute
    }

    fun format(days: Long, minuteOfDay: Long, dayLabel: (Int) -> String, timeLabel: (Int, Int) -> String): String {
        require(valid(days, minuteOfDay))
        val labels = (1..7).filter { includes(days, it) }.joinToString(", ", transform = dayLabel)
        return labels + " " + timeLabel((minuteOfDay / 60).toInt(), (minuteOfDay % 60).toInt())
    }
}
