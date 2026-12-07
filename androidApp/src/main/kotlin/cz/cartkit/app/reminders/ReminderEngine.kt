package cz.cartkit.app.reminders

import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.reminder.ReminderNotice
import cz.cartkit.shared.reminder.ReminderTargets
import cz.cartkit.shared.reminder.due
import cz.cartkit.shared.reminder.nextFire
import cz.cartkit.shared.reminder.reminderNotice
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal interface ReminderSource {
    fun rules(): List<Reminder>
    fun targets(store: Uuid): ReminderTargets?
}

internal fun interface ReminderNotifier {
    fun send(id: Uuid, storeName: String, notice: ReminderNotice)
}

internal fun interface AlarmPort {
    /** Replace the single pending alarm, or cancel it for null. */
    fun replace(time: Instant?)
}

internal class ReminderScheduler(private val alarm: AlarmPort) {
    fun scheduleRetry(now: Instant) = alarm.replace(now.plus(Duration.ofMinutes(15)))

    fun schedule(rules: List<Reminder>, now: Instant, zone: ZoneId) =
        alarm.replace(nextFire(rules, now, zone))
}

internal data class ReminderCheckpoint(
    val checked: Long? = null,
    // Only clock-skewed versions need an observation-relative deadline.
    val deadlines: Map<String, Long> = emptyMap(),
)

internal interface ReminderState {
    suspend fun read(): ReminderCheckpoint
    suspend fun write(checkpoint: ReminderCheckpoint)
}

private val engineMutex = Mutex()

internal class ReminderEngine(
    private val repo: ReminderSource,
    private val clock: () -> Instant,
    private val zone: () -> ZoneId,
    private val notifier: ReminderNotifier,
    val scheduler: ReminderScheduler,
    private val state: ReminderState,
) {
    suspend fun run(restoredAt: Instant? = null) = engineMutex.withLock {
        val checkpoint = state.read()
        val now = clock()
        val localZone = zone()
        val checked = listOfNotNull(checkpoint.checked, restoredAt?.toEpochMilli()).maxOrNull()
        if (restoredAt != null) {
            // Commit the restore fence before evaluating even the first imported rule.
            state.write(checkpoint.copy(checked = minOf(requireNotNull(checked), now.toEpochMilli())))
        }
        val deadlines = mutableMapOf<String, Long>()
        val limit = now.plus(Duration.ofDays(1)).toEpochMilli()
        val rules = repo.rules().map { rule ->
            val key = "${rule.id}/${rule.rev}/${rule.updatedAt}"
            if (rule.updatedAt <= now.toEpochMilli() && key !in checkpoint.deadlines) return@map rule
            val threshold = minOf(rule.updatedAt, checkpoint.deadlines[key] ?: limit, limit)
            if (threshold == rule.updatedAt) return@map rule
            if (rule.updatedAt > now.toEpochMilli()) deadlines[key] = threshold
            rule.copy(updatedAt = threshold)
        }
        if (checked != null && checked < now.toEpochMilli()) {
            for ((rule) in due(rules, Instant.ofEpochMilli(checked), now, localZone)) {
                currentCoroutineContext().ensureActive()
                val target = repo.targets(rule.storeId) ?: continue
                val notice = reminderNotice(target.store, target.lists, target.counts, target.cards) ?: continue
                try {
                    notifier.send(rule.id, target.store.name, notice)
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    // A failed post for one store must not strand the other reminders.
                }
            }
        }
        try {
            state.write(ReminderCheckpoint(now.toEpochMilli(), deadlines))
        } finally {
            scheduler.schedule(rules, now, localZone)
        }
    }
}
