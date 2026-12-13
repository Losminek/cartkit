package cz.cartkit.app.watchlist

import android.app.Application
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.flyers.flyerPreferences
import cz.cartkit.app.flyers.selectedFlyerChains
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.watch.*
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal val watchClock: java.time.Clock = java.time.Clock.system(ZoneId.of("Europe/Prague"))

internal object WatchEngine {
    private val lock = Mutex()
    private val notices = Mutex()

    suspend fun markSeen(app: Application, repo: ShoppingRepository): List<WatchHit> {
        val branches = eligible(app, repo)
        return notices.withLock {
            repo.watch.markSeen(branches, LocalDate.now(watchClock).toString()).also {
                if (it.isNotEmpty()) WatchNotifications(app).cancel()
            }
        }
    }
    // Instrumentation substitutes the existing fixture-backed service before activity creation.
    internal var flyers: (Application) -> FlyerRefresher? = { app -> CardStorage.recipes(app).flyers() }
    val version = MutableStateFlow(0L)
    private val localScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val observers = mutableSetOf<CoroutineScope>()

    internal suspend fun localTask(action: suspend () -> Unit) {
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* A later foreground entry retries local storage and scheduling. */ }
    }

    // Installed while an activity is STARTED. Foreground transfers inherit its cancellable scope.
    suspend fun attach(app: Application): Unit = withContext(Dispatchers.IO) {
        val scope = this
        val service = flyers(app) ?: return@withContext
        synchronized(observers) {
            observers.add(scope)
            service.onRefreshed = { chain, branch, batch ->
                synchronized(observers) { observers.lastOrNull() }?.launch { localTask { run(app, only = chain to branch, refreshed = batch) } }
            }
        }
        try {
            CardStorage.onRestore("watchlist") {
                localScope.launch {
                    localTask { matchCache(app) }
                    localTask { WatchScheduler.sync(app) }
                }
            }
            WatchScheduler.sync(app)
            awaitCancellation()
        } finally {
            synchronized(observers) {
                observers.remove(scope)
                if (observers.isEmpty()) service.onRefreshed = null
            }
        }
    }

    suspend fun eligible(app: Application, repo: ShoppingRepository): Map<String, String> {
        val selected = selectedFlyerChains(repo, app.flyerPreferences.committedPreferences())
        return eligible(flyers(app), selected)
    }

    fun eligible(service: FlyerRefresher?, selected: Set<String>): Map<String, String> {
        if (service == null) return emptyMap()
        return selected.mapNotNull { chain -> service.watchBranch(chain, selected)?.let { chain to it } }.toMap()
    }

    private suspend fun branches(app: Application, repo: ShoppingRepository): Map<String, String> {
        val terms = repo.watch.terms().filter { it.enabled }
        if (terms.isEmpty()) return emptyMap()
        return eligible(app, repo).filterKeys { chain -> terms.any { it.acceptsChain(chain) } }
    }

    private fun clean(repo: ShoppingRepository) =
        repo.watch.clean(LocalDate.now(watchClock).toString())

    suspend fun matchCache(app: Application) = withContext(Dispatchers.IO) {
        lock.withLock {
            val repo = CardStorage.repository(app)
            clean(repo)
            repo.watch.matchCache(branches(app, repo))
            finish(app, repo)
        }
    }

    private suspend fun finish(app: Application, repo: ShoppingRepository) {
        val branches = branches(app, repo)
        val enabled = app.watchStore.committedPreferences()[background] == true
        notices.withLock {
            val pending = repo.watch.pendingNotice(LocalTime.now(watchClock).hour, branches) ?: return@withLock
            if (enabled) WatchNotifications(app).send(pending.notice)
            repo.watch.markNotified(pending)
        }
        version.update { it + 1 }
    }

    suspend fun run(app: Application, worker: Boolean = false, only: Pair<String, String>? = null,
                    refreshed: WatchBatch? = null) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val settings = app.watchStore.committedPreferences()
                if (worker && settings[background] != true) return@withLock
                val repo = CardStorage.repository(app)
                val available = branches(app, repo)
                if (only != null && available[only.first] != only.second) return@withLock
                clean(repo)
                repo.watch.matchCache(available)
                val service = flyers(app) ?: return@withLock
                val targets = available.filter { (chain, branch) -> only == null || only == (chain to branch) }
                suspend fun allowed(chain: String, branch: String): Boolean {
                    if (worker) {
                        val prefs = app.watchStore.committedPreferences()
                        if (prefs[background] != true) return false
                        // UPDATE preserves the constraints of an already running period.
                        val network = app.getSystemService(android.net.ConnectivityManager::class.java)
                        if (prefs[metered] != true && network?.activeNetwork != null && network.isActiveNetworkMetered)
                            return false
                    }
                    return repo.watch.hasEnabledTerm(chain) &&
                        service.watchBranch(chain, selectedFlyerChains(repo, app.flyerPreferences.committedPreferences())) == branch
                }
                val run = WatchRun(System::currentTimeMillis, SystemClock::elapsedRealtime)
                var checked = only != null
                val checkedEligible = run.visit(targets, worker, { chain ->
                    repo.watch.contacts().firstOrNull { it.chainId == chain }?.lastBackgroundContactAt
                }, { chain, stamp -> repo.watch.recordContact(chain, stamp) }, ::allowed) { chain, branch ->
                    var batch = refreshed
                    if (only == null) {
                        val result = service.refresh(chain, available.keys, manual = false)
                        if (result is RefreshOutcome.Finished) {
                            val failure = result.result as? FlyerResult.Failure
                            if (failure != null) {
                                if (failure.contacted) checked = true
                                return@visit
                            }
                            checked = true
                            batch = result.batch
                        }
                    }
                    val pass = batch ?: service.watchBatch(chain, branch)
                    for (meta in repo.flyers.listed(chain, branch).sortedBy { it.id }) {
                        val indexed = service.indexWatchFlyer(FlyerKey(chain, branch, meta.id), available.keys,
                            onContact = { checked = true }, batch = pass)
                        if (indexed == WatchIndexResult.INTERRUPTED) break
                    }
                }
                repo.watch.matchCache(branches(app, repo))
                if (checked || (worker && checkedEligible)) app.watchStore.edit { prefs ->
                    prefs[lastRunAt] = watchClock.millis()
                    if (worker && prefs[pendingBackgroundSince] == settings[pendingBackgroundSince])
                        prefs.remove(pendingBackgroundSince)
                }
                finish(app, repo)
            }
        }
}
