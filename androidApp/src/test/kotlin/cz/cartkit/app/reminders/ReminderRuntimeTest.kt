package cz.cartkit.app.reminders

import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.model.Reminder
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import org.testng.annotations.Test

class ReminderRuntimeTest {
    private val now = Instant.parse("2026-03-23T09:05:00Z")
    private val rule = Reminder(Uuid.random(), 0, 0, null, 1, Uuid.random(), 1, 540, true)

    @Test fun timeoutWithStorageLockedLeavesFutureAlarm() = runBlocking {
        val pending = AtomicReference<Instant?>()
        val scheduler = ReminderScheduler(AlarmPort(pending::set))
        val finished = CountDownLatch(1)
        val work = synchronized(CardStorage) {
            val worker = ReminderRuntime.dispatch(scheduler, now, finished::countDown, timeoutMillis = 100) {
                scheduler.schedule(listOf(rule), now, ZoneOffset.UTC)
            }
            assertTrue(finished.await(5, TimeUnit.SECONDS), "Receiver must finish while storage is locked")
            assertEquals(now.plusSeconds(900), pending.get())
            worker
        }
        work.join()
        assertEquals(now.plusSeconds(900), pending.get())
    }

    @Test fun successfulDispatchReplacesRetryWithNextOccurrence() {
        val pending = AtomicReference<Instant?>()
        val scheduler = ReminderScheduler(AlarmPort(pending::set))
        val finished = CountDownLatch(1)
        ReminderRuntime.dispatch(scheduler, now, finished::countDown) {
            scheduler.schedule(listOf(rule), now, ZoneOffset.UTC)
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals(Instant.parse("2026-03-30T09:00:00Z"), pending.get())
    }
}
