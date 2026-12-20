package cz.cartkit.app.watchlist

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.flyers.*
import cz.cartkit.app.ui.components.UndoOffer
import cz.cartkit.app.ui.components.UndoVisits
import cz.cartkit.app.ui.components.undoMessage
import cz.cartkit.shared.DeletionUndo
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.list.FlyerListDraft
import cz.cartkit.shared.list.FlyerToList
import cz.cartkit.shared.model.*
import cz.cartkit.shared.watch.WatchTermDeletion
import cz.cartkit.shared.watch.visibleIn
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.LocalDate


internal data class WatchState(
    val terms: List<WatchTerm> = emptyList(), val hits: List<WatchHit> = emptyList(),
    val eligible: Set<String> = emptySet(), val titles: Map<FlyerKey, String> = emptyMap(),
    val bg: Boolean = false, val mobile: Boolean = false, val last: Long? = null,
    val diagnostic: String = "", val ready: Boolean = false, val firstWindow: Boolean = false,
    val pendingSince: Long? = null, val selected: Set<String> = emptySet(), val missingBranches: Set<String> = emptySet(),
    val offers: Map<String, ChainOffers> = emptyMap(),
) {
    val hitsByTerm = hits.groupBy(WatchHit::termId)
}

internal data class WatchHitId(val term: kotlin.uuid.Uuid, val flyer: FlyerKey, val key: String, val firstSeenAt: Long)
internal fun WatchHit.identity() = WatchHitId(termId, key(), hitKey, firstSeenAt)
internal fun WatchHit.key() = FlyerKey(chainId, branchId, flyerId)
internal fun WatchHit.selection(): OfferSelection {
    val rect = if (x != null && y != null && w != null && h != null)
        NormRect(requireNotNull(x), requireNotNull(y), requireNotNull(w), requireNotNull(h)) else null
    val point = if (rect == null && x != null && y != null) NormPoint(requireNotNull(x), requireNotNull(y)) else null
    return productSelection(FlyerItem(label, price, originalPrice, null, rect, page?.toInt(), point))
}

internal class WatchlistViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repo get() = CardStorage.repository(app)
    private val data = MutableStateFlow(WatchState())
    val state = data.asStateFlow()
    val addedTo = MutableStateFlow<cz.cartkit.shared.list.ItemAddition?>(null)
    val prompt = MutableStateFlow(false)
    val error = MutableStateFlow(false)
    val undo = MutableStateFlow<UndoOffer<WatchTermDeletion>?>(null)
    /** Why the last undo was refused. A newer deletion must not hide it. */
    val refusal = MutableStateFlow<UndoOffer<WatchTermDeletion>?>(null)
    val undoVisits = UndoVisits()
    /** Keeps switches, deletions and their undo in the order of the taps. */
    private val taps = Dispatchers.IO.limitedParallelism(1)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            @OptIn(ExperimentalCoroutinesApi::class)
            val publications = CardStorage.version.flatMapLatest {
                combine(repo.watch.hitChanges(), WatchEngine.flyers(app)?.refreshing ?: flowOf(emptySet<String>()),
                    WatchEngine.recounts) { _, _, _ -> Unit }
            }
            val days = flyerDays(watchClock::millis).map { it.toString() }
            combine(WatchEngine.version, publications, app.watchStore.data, app.flyerPreferences.data, days) {
                _, _, prefs, flyerPrefs, today -> Triple(prefs, flyerPrefs, today)
            }.map { (prefs, flyerPrefs, today) ->
                val selected = selectedFlyerChains(repo, flyerPrefs)
                val service = WatchEngine.flyers(app)
                val allowed = WatchEngine.eligible(service, selected)
                val missingBranches = (selected - allowed.keys).filterTo(mutableSetOf()) {
                    service?.decision(it, selected, false)?.reason in setOf(RefreshReason.CHOOSE_BRANCH, RefreshReason.MISSING_BRANCH)
                }
                fun recounting(): Set<Pair<String, String>> {
                    val refreshing = service?.refreshing?.value.orEmpty()
                    return WatchEngine.recounts.value.keys + allowed.filterKeys(refreshing::contains).toList()
                }
                val beforeRead = recounting()
                val hits = repo.watch.hits().filter { it.visibleIn(allowed, today) }
                val titles = allowed.flatMap { (chain, branch) -> repo.flyers.listed(chain, branch).map {
                    FlyerKey(chain, branch, it.id) to it.name
                } }.toMap()
                val diagnostic = buildString {
                    append(repo.watch.diagnostics())
                    for (id in allowed.keys.sorted()) {
                        val reason = service?.decision(id, allowed.keys, false)?.reason
                        if (reason != null) appendLine("$id ${reason.name}")
                    }
                }
                val terms = repo.watch.terms()
                val offers = detailOffers(data.value.offers, hits, allowed, beforeRead + recounting(), today, terms)
                WatchState(terms, hits, allowed.keys, titles,
                    prefs[background] == true, prefs[metered] == true, prefs[lastRunAt], diagnostic, true,
                    prefs[background] == true && terms.any { it.enabled } &&
                        (prefs[pendingBackgroundSince] != null || prefs[lastRunAt] == null),
                    prefs[pendingBackgroundSince], selected, missingBranches, offers)
            }.catch { error.value = true }.collect { data.value = it }
        }
    }

    private fun change(onSaved: (() -> Unit)? = null, context: CoroutineDispatcher = Dispatchers.IO,
                       action: suspend () -> Unit) = viewModelScope.launch(context) {
        try {
            action()
            publish()
            if (onSaved != null) withContext(Dispatchers.Main.immediate) { onSaved() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error.value = true }
    }

    fun save(term: WatchTerm?, text: String, chains: Set<String>, onSaved: (() -> Unit)? = null) = change(onSaved) {
        if (term == null) {
            val first = repo.watch.terms().isEmpty()
            repo.watch.createTerm(text, chains)
            if (first) app.watchStore.edit {
                if (it[promptShown] != true) {
                    it[promptShown] = true
                    prompt.value = true
                }
            }
        } else repo.watch.editTerm(term.id, term.rev) { it.copy(text = text, chains = chains.sorted().joinToString(",")) }
    }

    fun enable(term: WatchTerm, enabled: Boolean) = change(context = taps) { repo.watch.setTermEnabled(term.id, enabled, term.rev) }
    fun delete(term: WatchTerm) {
        val visit = undoVisits.current
        change(context = taps) {
            synchronized(CardStorage) {
                // The second tap on the same button comes before the row disappears.
                val current = repo.watch.terms().find { it.id == term.id } ?: return@synchronized
                // Its switch may have been tapped just before, which the screen does not show yet.
                check(current.copy(enabled = term.enabled, rev = term.rev, updatedAt = term.updatedAt) == term)
                undo.value = UndoOffer(R.string.watch_deleted, repo.watch.deleteTermForUndo(term.id, current.rev), visit)
            }
        }
    }
    fun finishUndo(offer: UndoOffer<WatchTermDeletion>, restore: Boolean) {
        val deleted = offer.token
        refusal.compareAndSet(offer, null)
        if (!undo.compareAndSet(offer, null) || !restore || deleted == null) return
        val visit = undoVisits.current
        viewModelScope.launch(taps) {
            try {
                val refused = synchronized(CardStorage) {
                    undoMessage(if (offer.current) repo.watch.undoTermDeletion(deleted) else DeletionUndo.CHANGED)
                        ?.let { UndoOffer<WatchTermDeletion>(it, null, visit) }
                }
                if (refused == null) publish() else refusal.value = refused
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error.value = true }
        }
    }
    /** Only matches the cached flyers again. It never asks the network. */
    private suspend fun publish() {
        WatchEngine.matchCache(app)
        WatchScheduler.sync(app)
    }
    fun setBackground(value: Boolean) = change {
        app.watchStore.edit { it.setWatchBackground(value, watchClock.millis()) }
    }
    fun setMetered(value: Boolean) = change { app.watchStore.edit { it[metered] = value } }
    private var visitId: Long? = null
    private var badges = MutableStateFlow(emptySet<WatchHitId>())

    fun badgesForVisit(id: Long): StateFlow<Set<WatchHitId>> {
        if (visitId != id) {
            visitId = id
            badges = MutableStateFlow(emptySet())
        }
        return badges
    }

    suspend fun open(filters: Flow<String?>) {
        val visitBadges = badges
        try {
            withContext(Dispatchers.IO) {
                suspend fun capture(chain: String?) {
                    val unread = WatchEngine.markSeen(app, repo, chain)
                    if (unread.isNotEmpty()) {
                        visitBadges.update { it + unread.map(WatchHit::identity) }
                        WatchEngine.version.update { it + 1 }
                    }
                }
                val changes = state.map { it.hits }.distinctUntilChanged().map { Unit }
                observeWatchVisit(filters, changes, ::capture) { WatchEngine.run(app) }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error.value = true }
    }

    fun add(hit: WatchHit, term: WatchTerm) = change {
        synchronized(CardStorage) {
            val item = repo.watch.withCurrentHit(hit, term) { offer ->
                check(offer.validTo >= LocalDate.now(watchClock).toString())
                val key = offer.key()
                val name = if (offer.source == "PAGE_TEXT") term.text else offer.label
                val chainName = ChainCatalog.entries.single { it.id == key.chain }.name
                val area = offer.selection().area
                val draft = FlyerListDraft(key, ItemSource.WATCHLIST, offer.page?.toInt(), area, name,
                    offerPriceMinor(offer.price), offer.validTo, productPageMissing = area != null)
                val lists = FlyerToList(repo)
                lists.add(lists.defaultList(key.chain)?.id, draft, chainName, name)
            }
            addedTo.value = item.addition
            CardStorage.changed()
        }
    }
}

// Changing the filter replaces the reader within the same STARTED interval.
internal suspend fun observeWatchVisit(filters: Flow<String?>, changes: Flow<Unit>,
                                      capture: suspend (String?) -> Unit, refresh: suspend () -> Unit) = coroutineScope {
    var started = false
    filters.distinctUntilChanged().collectLatest { chain ->
        capture(chain)
        if (!started) {
            started = true
            this@coroutineScope.launch { refresh() }
        }
        changes.collect { capture(chain) }
    }
}
