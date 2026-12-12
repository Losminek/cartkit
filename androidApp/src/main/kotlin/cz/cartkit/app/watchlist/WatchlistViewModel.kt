package cz.cartkit.app.watchlist

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.flyers.*
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.list.FlyerListDraft
import cz.cartkit.shared.list.FlyerToList
import cz.cartkit.shared.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.time.LocalDate


internal data class WatchState(
    val terms: List<WatchTerm> = emptyList(), val hits: List<WatchHit> = emptyList(),
    val eligible: Set<String> = emptySet(), val titles: Map<FlyerKey, String> = emptyMap(),
    val bg: Boolean = false, val mobile: Boolean = false, val last: Long? = null,
    val diagnostic: String = "", val ready: Boolean = false, val firstWindow: Boolean = false,
    val pendingSince: Long? = null, val selected: Set<String> = emptySet(), val missingBranches: Set<String> = emptySet(),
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
    val addedTo = MutableStateFlow<String?>(null)
    val prompt = MutableStateFlow(false)
    val error = MutableStateFlow(false)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            @OptIn(ExperimentalCoroutinesApi::class)
            val publications = CardStorage.version.flatMapLatest { repo.watch.hitChanges() }
            combine(WatchEngine.version, publications, app.watchStore.data, app.flyerPreferences.data) {
                _, _, prefs, flyerPrefs -> prefs to flyerPrefs
            }.map { (prefs, flyerPrefs) ->
                val selected = selectedFlyerChains(repo, flyerPrefs)
                val service = WatchEngine.flyers(app)
                val allowed = WatchEngine.eligible(service, selected)
                val missingBranches = (selected - allowed.keys).filterTo(mutableSetOf()) {
                    service?.decision(it, selected, false)?.reason in setOf(RefreshReason.CHOOSE_BRANCH, RefreshReason.MISSING_BRANCH)
                }
                val today = LocalDate.now(watchClock).toString()
                val hits = repo.watch.hits().filter { it.validTo >= today && allowed[it.chainId] == it.branchId }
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
                WatchState(terms, hits, allowed.keys, titles,
                    prefs[background] == true, prefs[metered] == true, prefs[lastRunAt], diagnostic, true,
                    prefs[background] == true && terms.any { it.enabled } &&
                        (prefs[pendingBackgroundSince] != null || prefs[lastRunAt] == null),
                    prefs[pendingBackgroundSince], selected, missingBranches)
            }.catch { error.value = true }.collect { data.value = it }
        }
    }

    private fun change(action: suspend () -> Unit) = viewModelScope.launch(Dispatchers.IO) {
        try {
            action()
            WatchEngine.matchCache(app)
            WatchScheduler.sync(app)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error.value = true }
    }

    fun save(term: WatchTerm?, text: String, chains: Set<String>) = change {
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

    fun enable(term: WatchTerm, enabled: Boolean) = change { repo.watch.setTermEnabled(term.id, enabled, term.rev) }
    fun delete(term: WatchTerm) = change { repo.watch.deleteTerm(term.id, term.rev) }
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

    suspend fun open() {
        val visitBadges = badges
        try {
            withContext(Dispatchers.IO) {
                suspend fun capture() {
                    val unread = WatchEngine.markSeen(app, repo)
                    if (unread.isNotEmpty()) {
                        visitBadges.update { it + unread.map(WatchHit::identity) }
                        WatchEngine.version.update { it + 1 }
                    }
                }
                capture()
                launch { WatchEngine.run(app) }
                WatchEngine.version.collect { capture() }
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
            addedTo.value = repo.shoppingLists().first { it.id == item.listId }.name
            CardStorage.changed()
        }
    }
}
