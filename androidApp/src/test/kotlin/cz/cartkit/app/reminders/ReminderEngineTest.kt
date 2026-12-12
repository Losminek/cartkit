package cz.cartkit.app.reminders

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import cz.cartkit.shared.reminder.ReminderTargets
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import kotlin.test.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.testng.annotations.Test

class ReminderEngineTest {
    private class Fixture {
        val nine = Instant.parse("2026-03-23T09:00:00Z")
        var now = nine.plusSeconds(300)
        val store = Store(Uuid.random(), 0, 0, null, 1, "U dubu", null, 42, 0, false, null, null)
        val list = ShoppingList(Uuid.random(), 0, 0, null, 1, "Nákup", ListKind.STORE, store.id, null, false, null, template = false, budgetMinor = null)
        val rule = Reminder(Uuid.random(), 0, 0, null, 1, store.id, 1, 540, true)
        var rules = listOf(rule)
        var remaining = 1L
        var checkpoint = ReminderCheckpoint(nine.minusSeconds(3600).toEpochMilli())
        val alarms = mutableListOf<Instant?>()
        val sent = mutableListOf<Uuid>()
        var post: (Uuid) -> Unit = { sent.add(it) }
        var afterRead: suspend () -> Unit = {}
        fun engine(readRules: () -> List<Reminder> = { rules }) = ReminderEngine(object : ReminderSource {
            override fun rules() = readRules()
            override fun targets(store: Uuid) = ReminderTargets(this@Fixture.store, listOf(list),
                mapOf(list.id to remaining), emptyList())
        }, { now }, { ZoneOffset.UTC }, ReminderNotifier { id, _, _ -> post(id) },
            ReminderScheduler(AlarmPort { alarms.add(it) }), object : ReminderState {
                override suspend fun read() = checkpoint.also { afterRead() }
                override suspend fun write(checkpoint: ReminderCheckpoint) { this@Fixture.checkpoint = checkpoint }
            })
    }

    @Test fun oneReplacementPerRunAndCancelAfterLastRule() = runBlocking {
        val f = Fixture()
        val second = f.rule.copy(id = Uuid.random())
        f.rules = listOf(f.rule, second, f.rule.copy(id = Uuid.random(), minuteOfDay = 600))
        val engine = f.engine()
        engine.run()
        assertEquals(setOf(f.rule.id, second.id), f.sent.toSet())
        assertEquals(2, f.sent.size)
        assertEquals(listOf(f.nine.plusSeconds(3600)), f.alarms)
        engine.run()
        assertEquals(2, f.sent.size)
        f.rules = emptyList()
        engine.run()
        assertNull(f.alarms.last())
    }

    @Test fun concurrentEntrypointsShareProcessMutex() = runBlocking {
        val f = Fixture()
        val entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        f.afterRead = { entered.complete(Unit); resume.await() }
        val first = async { f.engine().run() }
        entered.await()
        val second = async { f.engine().run() }
        yield()
        resume.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf(f.rule.id), f.sent)
    }

    @Test fun lateSaveRollbackFirstRunAndEmptyBasket() = runBlocking {
        val f = Fixture()
        val engine = f.engine()
        f.rules = listOf(f.rule.copy(updatedAt = f.now.toEpochMilli()))
        engine.run()
        assertEquals(f.nine.plus(Duration.ofDays(7)), f.alarms.single())
        f.rules = listOf(f.rule)
        for (cursor in listOf(null, f.now.plusSeconds(3600).toEpochMilli())) {
            f.checkpoint = ReminderCheckpoint(cursor)
            engine.run()
            assertEquals(f.now.toEpochMilli(), f.checkpoint.checked)
        }
        f.checkpoint = ReminderCheckpoint(f.nine.minusSeconds(10).toEpochMilli())
        f.remaining = 0
        engine.run()
        assertTrue(f.sent.isEmpty())
    }

    @Test fun restoreSuppressesPastOccurrenceButNormalCatchupDelivers() = runBlocking {
        val f = Fixture()
        f.engine().run(restoredAt = f.now)
        assertTrue(f.sent.isEmpty())
        assertEquals(f.now.toEpochMilli(), f.checkpoint.checked)
        assertEquals(f.nine.plus(Duration.ofDays(7)), f.alarms.single())
        f.checkpoint = ReminderCheckpoint(f.nine.minusSeconds(3600).toEpochMilli())
        f.engine().run()
        assertEquals(listOf(f.rule.id), f.sent)
    }

    @Test fun distantRevisionGetsOneFixedLocalDeadlineEvenAcrossEngineRecreation() = runBlocking {
        val f = Fixture()
        f.now = f.nine.minusSeconds(60)
        val ahead = f.now.plus(Duration.ofDays(5)).toEpochMilli()
        f.rules = listOf(f.rule.copy(updatedAt = ahead, days = 127))
        f.engine().run()
        val next = f.nine.plus(Duration.ofDays(1))
        assertEquals(next, f.alarms.single())
        f.now = f.nine.plusSeconds(30)
        f.engine().run()
        assertTrue(f.sent.isEmpty())
        assertEquals(next, f.alarms.last())
        f.now = next
        f.engine().run()
        assertEquals(listOf(f.rule.id), f.sent)
        assertEquals(ahead, f.rules.single().updatedAt)
    }

    @Test fun restoreCursorSurvivesCancellationBeforeFinalWrite() = runBlocking {
        val f = Fixture()
        val interrupted = f.engine { throw CancellationException() }
        assertFailsWith<CancellationException> { interrupted.run(restoredAt = f.now) }
        assertEquals(f.now.toEpochMilli(), f.checkpoint.checked)
        f.engine().run()
        assertTrue(f.sent.isEmpty())
    }

    @Test fun postingFailureStillAdvancesButCancellationPropagates() = runBlocking {
        val f = Fixture()
        f.post = { throw java.io.IOException() }
        f.engine().run()
        assertEquals(f.now.toEpochMilli(), f.checkpoint.checked)
        assertEquals(f.nine.plus(Duration.ofDays(7)), f.alarms.single())
        val original = ReminderCheckpoint(f.nine.minusSeconds(60).toEpochMilli())
        f.checkpoint = original
        f.post = { throw CancellationException() }
        assertFailsWith<CancellationException> { f.engine().run() }
        assertEquals(original, f.checkpoint)
    }
}
