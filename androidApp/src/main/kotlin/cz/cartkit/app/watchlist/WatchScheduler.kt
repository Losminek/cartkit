package cz.cartkit.app.watchlist

import android.app.Application
import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.work.*
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.cards.CardStorage
import java.util.concurrent.TimeUnit.HOURS
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val background = booleanPreferencesKey("background")
internal val metered = booleanPreferencesKey("metered")
internal val lastRunAt = longPreferencesKey("lastRunAt")
internal val pendingBackgroundSince = longPreferencesKey("pendingBackgroundSince")
internal fun MutablePreferences.setWatchBackground(enabled: Boolean, now: Long) {
    if (enabled && this[background] != true) this[pendingBackgroundSince] = now
    if (!enabled) remove(pendingBackgroundSince)
    this[background] = enabled
}

internal val promptShown = booleanPreferencesKey("promptShown")
internal val Context.watchStore by preferencesDataStore("watchlist",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() })

internal data class WatchSchedule(val network: NetworkType, val hours: Long = 12, val flex: Long = 4,
    val batteryNotLow: Boolean = true)

internal interface WatchWorkPort {
    fun cancel(name: String)
    fun update(name: String, policy: ExistingPeriodicWorkPolicy, schedule: WatchSchedule)
}

internal object WatchScheduler {
    private val lock = Mutex()

    fun plan(prefs: Preferences, active: Boolean, port: WatchWorkPort) {
        if (prefs[background] != true || !active) port.cancel("watchlist")
        else port.update("watchlist", ExistingPeriodicWorkPolicy.UPDATE,
            WatchSchedule(if (prefs[metered] == true) NetworkType.CONNECTED else NetworkType.UNMETERED))
    }

    suspend fun sync(app: Application) = withContext(Dispatchers.IO) {
        lock.withLock {
            val manager = WorkManager.getInstance(app)
            val prefs = app.watchStore.committedPreferences()
            plan(prefs, CardStorage.repository(app).watch.terms().any { it.enabled }, object : WatchWorkPort {
                override fun cancel(name: String) { manager.cancelUniqueWork(name) }
                override fun update(name: String, policy: ExistingPeriodicWorkPolicy, schedule: WatchSchedule) {
                    val constraints = Constraints.Builder().setRequiredNetworkType(schedule.network)
                        .setRequiresBatteryNotLow(schedule.batteryNotLow).build()
                    val work = PeriodicWorkRequest.Builder(WatchWorker::class.java, schedule.hours, HOURS, schedule.flex, HOURS)
                        .setConstraints(constraints).build()
                    manager.enqueueUniquePeriodicWork(name, policy, work)
                }
            })
        }
    }
}

class WatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as Application
        runWatchWorker {
            if (app.watchStore.committedPreferences()[background] != true ||
                CardStorage.repository(app).watch.terms().none { it.enabled }) WatchScheduler.sync(app)
            else WatchEngine.run(app, worker = true)
        }
        return Result.success()
    }
}
