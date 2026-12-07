package cz.cartkit.app.reminders

import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.notify.Notifications
import cz.cartkit.shared.ShoppingRepository
import java.time.Instant
import java.time.ZoneId
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeout

internal const val REMINDER_DUE = "cz.cartkit.app.action.REMINDER_DUE"
internal val nearbySuggestions = booleanPreferencesKey("nearby_suggestions")
private val lastChecked = longPreferencesKey("lastCheckedAt")
private val deadlineEntries = stringSetPreferencesKey("future_versions")
internal val Context.reminderStore by preferencesDataStore(
    name = "reminders",
    corruptionHandler = ReplaceFileCorruptionHandler { preferencesOf(nearbySuggestions to false) },
)

private class LocalState(private val app: Application) : ReminderState {
    override suspend fun read(): ReminderCheckpoint {
        val preferences = app.reminderStore.data.first()
        val deadlines = preferences[deadlineEntries].orEmpty().associate {
            it.substringBeforeLast('=') to it.substringAfterLast('=').toLong()
        }
        return ReminderCheckpoint(preferences[lastChecked], deadlines)
    }

    override suspend fun write(checkpoint: ReminderCheckpoint) {
        app.reminderStore.edit {
            it[lastChecked] = requireNotNull(checkpoint.checked)
            it[deadlineEntries] = checkpoint.deadlines.map { (key, value) -> "$key=$value" }.toSet()
        }
    }
}

internal class AndroidAlarm(private val app: Application) : AlarmPort {
    override fun replace(time: Instant?) {
        val manager = requireNotNull(app.getSystemService(AlarmManager::class.java))
        val intent = Intent(app, ReminderReceiver::class.java).setAction(REMINDER_DUE)
        val alarm = PendingIntent.getBroadcast(app, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        if (time == null) manager.cancel(alarm)
        else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time.toEpochMilli(), alarm)
    }
}

internal fun shoppingSource(repo: ShoppingRepository) = object : ReminderSource {
    override fun rules() = repo.reminders()
    override fun targets(store: Uuid) = repo.reminderTargets(store)
}

internal object ReminderRuntime {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var testEngine: ReminderEngine? = null
    internal var clock: () -> Instant = Instant::now
    // Access only under CardStorage. Retain the fence if the local state write needs a retry.
    private var restoredAt: Instant? = null

    private fun engine(app: Application) = testEngine ?: ReminderEngine(
        shoppingSource(CardStorage.repository(app)), clock, ZoneId::systemDefault,
        Notifications(app), ReminderScheduler(AndroidAlarm(app)), LocalState(app),
    )

    // Every production entry takes the storage monitor before the engine mutex. The restore hook
    // already holds the former. It must persist the cursor before another reader sees the new DB.
    private fun register(app: Application) {
        CardStorage.onRestored = {
            restoredAt = clock()
            try {
                evaluate(app)
            } catch (_: Exception) {
                // The DB commit succeeded. Report that accurately and retry the scheduling side effect.
                enqueue(app)
            }
        }
    }

    private fun evaluate(app: Application) {
        runBlocking { engine(app).run(restoredAt) }
        restoredAt = null
    }

    private suspend fun runLocked(evaluate: () -> Unit) = runInterruptible(Dispatchers.IO) {
        synchronized(CardStorage) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            evaluate()
        }
    }

    private fun evaluateCurrent(app: Application) {
        register(app)
        evaluate(app)
    }

    suspend fun run(app: Application) = runLocked { evaluateCurrent(app) }

    fun dispatch(app: Application, finish: () -> Unit) {
        dispatch(testEngine?.scheduler ?: ReminderScheduler(AndroidAlarm(app)), clock(), finish) { evaluateCurrent(app) }
    }

    internal fun dispatch(
        scheduler: ReminderScheduler,
        now: Instant,
        finish: () -> Unit,
        timeoutMillis: Long = 8_000,
        evaluate: () -> Unit,
    ): Job {
        // The delivered one-shot alarm is consumed. Rearm before queuing any work behind CardStorage.
        try {
            scheduler.scheduleRetry(now)
        } catch (_: RuntimeException) {
            // Even if AlarmManager is unavailable now, try the normal evaluation and its final schedule.
        }
        val work = scope.launch { runSafely(evaluate) }
        // Monitor acquisition cannot be interrupted. Finish the broadcast independently of the worker.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withTimeout(timeoutMillis) { work.join() }
            } finally {
                work.cancel()
                finish()
            }
        }
        return work
    }

    fun request(app: Application) {
        register(app)
        enqueue(app)
    }

    private fun enqueue(app: Application) {
        scope.launch { runSafely { evaluateCurrent(app) } }
    }

    private suspend fun runSafely(evaluate: () -> Unit) {
        try {
            runLocked(evaluate)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A subsequent start, system broadcast or edit can retry a storage or service failure.
        }
    }
}
