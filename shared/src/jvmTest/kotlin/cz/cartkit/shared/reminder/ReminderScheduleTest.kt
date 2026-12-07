package cz.cartkit.shared.reminder

import cz.cartkit.shared.model.Reminder
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ReminderScheduleTest {
    private val prague = ZoneId.of("Europe/Prague")
    private val monday = Reminder(Uuid.random(), 0, 0, null, 1, Uuid.random(), 1, 540, true)
    private fun at(utc: String) = Instant.parse(utc)

    @Test fun ruleMaskMinuteAndLocalizedLabels() {
        val mask = ReminderRules.dayBit(1) or ReminderRules.dayBit(3) or ReminderRules.dayBit(6)
        assertEquals(37L, mask)
        assertEquals(540L, ReminderRules.minute(9, 0))
        val days = listOf("po", "út", "st", "čt", "pá", "so", "ne")
        assertEquals("po, st, so 9:00", ReminderRules.format(mask, 540, { days[it - 1] },
            { h, m -> h.toString() + ":" + m.toString().padStart(2, '0') }))
        assertFailsWith<IllegalArgumentException> { ReminderRules.minute(24, 0) }
    }

    @Test fun nearestEligibleRuleStrictlyAfterInstantInDeviceZone() {
        val nine = at("2027-01-04T08:00:00Z")
        val ten = monday.copy(id = Uuid.random(), minuteOfDay = 600)
        val excluded = listOf(monday.copy(enabled = false), monday.copy(deletedAt = 1))
        assertNull(nextFire(emptyList(), nine, prague))
        assertNull(nextFire(excluded, nine, prague))
        assertEquals(nine, nextFire(listOf(ten, monday) + excluded, nine.minusNanos(1), prague))
        assertEquals(nine.plusSeconds(3600), nextFire(listOf(monday, ten), nine, prague))
        assertEquals(nine.plus(Duration.ofDays(7)), nextFire(listOf(monday), nine, prague))
        assertEquals(nine.plusSeconds(3600), nextFire(listOf(monday), nine.minusNanos(1), ZoneId.of("Europe/London")))
    }

    @Test fun pragueSpringGapAndAutumnOverlap() {
        val sunday = listOf(monday.copy(days = 64, minuteOfDay = 150))
        val spring = at("2027-03-28T01:30:00Z") // 03:30 CEST
        assertEquals(spring, nextFire(sunday, spring.minusSeconds(7200), prague))
        assertEquals(listOf(spring), due(sunday, spring.minusSeconds(7200), spring, prague).map { it.time })

        val early = at("2027-10-31T00:30:00Z") // 02:30 CEST
        val late = early.plusSeconds(3600) // 02:30 CET
        assertEquals(early, nextFire(sunday, early.minusSeconds(1), prague))
        assertEquals(at("2027-11-07T01:30:00Z"), nextFire(sunday, early, prague))
        assertEquals(listOf(early), due(sunday, early.minusSeconds(1), late, prague).map { it.time })
        assertTrue(due(sunday, early, late, prague).isEmpty())
    }

    @Test fun weeklyWallTimeAcrossBothPragueTransitions2026() {
        val saturday = listOf(monday.copy(days = 32))
        assertEquals(at("2026-04-04T07:00:00Z"), nextFire(saturday, at("2026-03-28T08:00:00Z"), prague))
        assertEquals(at("2026-10-31T08:00:00Z"), nextFire(saturday, at("2026-10-24T07:00:00Z"), prague))

        val sunday = listOf(monday.copy(days = 64, minuteOfDay = 150))
        for ((start, fire, end) in listOf(
            Triple("2026-03-28T23:00:00Z", "2026-03-29T01:30:00Z", "2026-03-29T03:00:00Z"),
            Triple("2026-10-24T22:00:00Z", "2026-10-25T00:30:00Z", "2026-10-25T01:31:00Z"),
        )) {
            assertEquals(at(fire), nextFire(sunday, at(start), prague))
            assertEquals(listOf(at(fire)), due(sunday, at(start), at(end), prague).map { it.time })
        }
        assertEquals(at("2026-11-01T01:30:00Z"), nextFire(sunday, at("2026-10-25T00:30:00Z"), prague))
    }

    @Test fun windowIsOpenOnLeftAndIncludesExactGraceBoundary() {
        val nine = at("2027-01-04T08:00:00Z")
        val rules = listOf(monday, monday.copy(enabled = false), monday.copy(deletedAt = 2))
        val old = nine.minus(Duration.ofDays(60))
        assertEquals(listOf(ReminderOccurrence(monday, nine)), due(rules, old, nine, prague))
        assertEquals(listOf(ReminderOccurrence(monday, nine)), due(rules, old, nine.plusSeconds(7200), prague))
        assertTrue(due(rules, old, nine.plusSeconds(7200).plusNanos(1), prague).isEmpty())
        assertTrue(due(rules, nine, nine.plusSeconds(1), prague).isEmpty())
        assertTrue(due(rules, nine, old, prague).isEmpty())
    }

    @Test fun skippedFridayInApiaFiresOnSaturdayAfterLocalMidnight() {
        val apia = ZoneId.of("Pacific/Apia")
        val friday = monday.copy(days = ReminderRules.dayBit(5))
        // The date line change skipped 2011-12-30. Friday 09:00 maps to Saturday 09:00 (+14).
        val saturdayMidnight = at("2011-12-30T10:00:00Z")
        val shifted = at("2011-12-30T19:00:00Z")
        assertEquals(shifted, nextFire(listOf(friday), saturdayMidnight, apia))
        assertEquals(listOf(shifted), due(listOf(friday), shifted.minusSeconds(1), shifted, apia).map { it.time })
    }

    @Test fun aNewRevisionCannotFireRetroactively() {
        val nine = at("2027-01-04T08:00:00Z")
        val saved = nine.plusSeconds(300)
        val rules = listOf(monday.copy(createdAt = saved.toEpochMilli(), updatedAt = saved.toEpochMilli()),
            monday.copy(rev = 2, updatedAt = saved.toEpochMilli()),
            monday.copy(rev = 3, updatedAt = nine.toEpochMilli()))
        for (rule in rules) {
            assertTrue(due(listOf(rule), nine.minusSeconds(600), saved, prague).isEmpty())
            assertEquals(nine.plus(Duration.ofDays(7)), nextFire(listOf(rule), saved, prague))
        }
    }
}
