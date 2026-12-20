package cz.cartkit.app.flyers

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.ocr.TesseractOcr
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.list.FlyerListDraft
import cz.cartkit.shared.list.FlyerToList
import cz.cartkit.shared.list.ItemPhotos
import cz.cartkit.shared.model.ChainBranch
import cz.cartkit.shared.model.FlyerBranchRefresh
import cz.cartkit.shared.ocr.OcrPort
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private val showKupiKey = booleanPreferencesKey("show_kupi_link")
internal val selectionKey = stringSetPreferencesKey("chains")
internal val flyerCorruption = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }
internal val Context.flyerPreferences by preferencesDataStore("flyer-settings", corruptionHandler = flyerCorruption)

// M5 (09). Both foreground and background read the same DataStore and card fallback.
internal fun selectedFlyerChains(repo: ShoppingRepository, prefs: Preferences): Set<String> {
    val selected = prefs[selectionKey] ?: run {
        val stores = repo.cards().mapTo(mutableSetOf()) { it.storeId }
        repo.stores().filter { it.id in stores }.mapNotNull { it.chainId }.toSet()
    }
    return selected.intersect(IN_APP_FLYER_CHAINS)
}

internal data class FlyerServices(
    val repo: ShoppingRepository,
    val bundles: RecipeBundles,
    val service: FlyerRefresher,
    val preferences: DataStore<Preferences>,
    val check: () -> EndpointCheck,
    val seen: DataStore<Preferences> = preferences,
    val ocr: (Application) -> OcrPort = { TesseractOcr(it) },
)

internal data class ChainView(
    val id: String,
    val name: String,
    val color: Long,
    val stores: ChainStores?,
    val branch: ChainBranch?,
    val rows: List<FlyerMeta>,
    val receipt: FlyerBranchRefresh?,
    val automatic: RefreshDecision,
    val manual: RefreshDecision,
    val failure: FailureKind?,
    val hasReadablePage: Boolean,
    val hasRecipe: Boolean,
    val hasCard: Boolean,
    val storeId: Uuid? = null,
    val newIssues: Set<String> = emptySet(),
)
internal data class FlyerScreenState(
    val selected: Set<String> = emptySet(),
    val chains: List<ChainView> = emptyList(),
    val recipes: ActiveRecipes? = null,
    val check: EndpointCheck? = null,
    val bytes: Long = 0,
    val time: Long = 0,
    val unavailable: Boolean = false,
    val showKupi: Boolean = true,
)

internal data class ViewerActions(
    val visible: Boolean = false,
    val loading: Boolean = false,
    val result: FlyerActions? = null,
)

internal class FlyersViewModel(
    services: Lazy<FlyerServices>,
    scope: CoroutineScope,
    val now: () -> Long = System::currentTimeMillis,
    private val markOpened: suspend FlyersViewModel.(FlyerKey) -> Unit = { _ -> },
    private val loadActions: (suspend (FlyerKey) -> FlyerActions)? = null,
) : ViewModel(scope) {
    constructor(now: () -> Long = System::currentTimeMillis, create: () -> FlyerServices) :
        this(lazy(create), CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate), now, markOpened = { recordOpened(it) })

    private val env by services
    val editor = FlyerEditor(this, viewModelScope)
    private val actionState = MutableStateFlow(ViewerActions())
    val actions = actionState.asStateFlow()
    private var actionJob: Job? = null
    private var viewerKey: FlyerKey? = null

    fun bindViewer(key: FlyerKey, initialList: Uuid? = null) {
        if (viewerKey == key) return
        closeViewer()
        viewerKey = key
        viewModelScope.launch(Dispatchers.IO) { optionalBadge(Unit) { markOpened(key) } }
        initialList?.let(editor::chooseTarget)
    }

    fun pauseViewer(key: FlyerKey) {
        if (key != viewerKey) return
        if (actionState.value.loading) {
            actionJob?.cancel()
            actionJob = null
            actionState.update { it.copy(loading = false, result = FlyerActions.Unavailable) }
        }
        editor.stopRecognition()
    }

    fun closeViewer() {
        actionJob?.cancel()
        actionJob = null
        actionState.value = ViewerActions()
        editor.close()
        viewerKey = null
    }

    fun dismissActions() { actionState.update { it.copy(visible = false) } }

    fun openActions(key: FlyerKey) {
        if (key != viewerKey || key.chain !in PRODUCT_CHAINS) return
        if (actionJob?.isActive == true) {
            actionState.update { it.copy(visible = true) }
            return
        }
        actionState.value = ViewerActions(visible = true, loading = true)
        actionJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    loadActions?.invoke(key) ?: FlyerItemsLoader(env.service).load(key, ItemsTrigger.USER_FLYER_ACTIONS) {
                        chainSelected(key.chain)
                    }
                }
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { FlyerActions.Unavailable }
            ensureActive()
            actionState.update { it.copy(loading = false, result = result) }
        }
    }

    override fun onCleared() = closeViewer()
    constructor(app: Application) : this(create = {
        val recipes = CardStorage.recipes(app)
        FlyerServices(CardStorage.repository(app), requireNotNull(recipes.bundles()),
            requireNotNull(recipes.flyers()), app.flyerPreferences,
            { recipes.scheduler()?.state()?.primary ?: EndpointCheck() }, seen = app.seenFlyers)
    })

    private val snapshotLock = Mutex()
    private val mutable = MutableStateFlow(FlyerScreenState())
    val state = mutable.asStateFlow()
    private val progress = MutableStateFlow(emptySet<String>())
    val refreshing = progress.asStateFlow()

    private fun selected(prefs: Preferences) = selectedFlyerChains(env.repo, prefs)

    private suspend fun chainSelected(chain: String) = chain in selected(env.preferences.committedPreferences())

    suspend fun read(settings: Boolean = false) = snapshotLock.withLock {
        val active = requireNotNull((env.bundles.state() as? BundleResult.Ok)?.value)
        val prefs = env.preferences.committedPreferences()
        val localStores = env.repo.stores()
        val ownedStoreIds = env.repo.cards().mapTo(mutableSetOf()) { it.storeId }
        val cardChains = localStores.filter { it.id in ownedStoreIds }.mapNotNull { it.chainId }.toSet()
        val selected = (prefs[selectionKey] ?: cardChains).intersect(IN_APP_FLYER_CHAINS)
        val now = now()
        val today = flyerDay(now).toString()
        val cache = env.repo.flyers
        val rows = ChainCatalog.entries.map { catalog ->
            val id = catalog.id
            val hasRecipe = id in IN_APP_FLYER_CHAINS && active.content.recipe(id) != null
            val stores = active.content.stores(id)
            val branch = if (stores != null) env.repo.branch(id) else null
            val branchId = if (stores == null) "" else branch?.branchId
            val key = branchId.orEmpty()
            val validBranch = stores == null || stores.stores.any { it.id == key }
            val stored = if (hasRecipe && validBranch) cache.storedList(id, key, today) else null
            val receipt = if (hasRecipe && !validBranch) cache.branchState(id, key) else stored?.receipt
            val chain = if (hasRecipe) cache.state(id) else null
            fun decision(manual: Boolean): RefreshDecision {
                if (chain == null) return RefreshDecision(
                    if (id in IN_APP_FLYER_CHAINS) RefreshReason.MISSING_RECIPE else RefreshReason.NOT_SELECTED
                )
                return refreshDecision(id, selected, stores, branchId, manual, now, chain, receipt?.succeededAt)
            }
            val error = chain?.failure?.let { code -> FailureKind.entries.find { it.name == code } }
            val listed = stored?.rows.orEmpty()
            val readable = id in selected && error == FailureKind.NETWORK && listed.any { flyer ->
                env.service.hasReadablePage(FlyerKey(id, key, flyer.id), ::canOpenCachedPage)
            }
            val store = localStores.firstOrNull { it.chainId == id && it.id in ownedStoreIds }
                ?: localStores.firstOrNull { it.chainId == id }
            ChainView(id, store?.name ?: catalog.name, store?.colorArgb ?: catalog.color, stores, branch,
                listed, receipt, decision(false), decision(true), error, readable,
                hasRecipe, id in cardChains, store?.id, if (hasRecipe && validBranch && id in selected)
                    env.seen.newFlyers(id, key, listed, receipt?.succeededAt, today) else emptySet())
        }
        mutable.value = FlyerScreenState(selected, rows, active, if (settings) env.check() else null,
            if (settings) env.service.cacheBytes() else 0, now, showKupi = prefs[showKupiKey] ?: true)
    }

    /** Called only by foreground compositions. UI cancellation propagates into the owned transfers. */
    suspend fun perform(action: suspend () -> Unit) {
        try { withContext(Dispatchers.IO) { action() } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { mutable.update { it.copy(unavailable = true) } }
    }

    suspend fun observeProgress(): Unit = env.service.refreshing.collect { progress.value = it }

    suspend fun open(ids: Set<String>, manualChain: String?, deferred: (String, RefreshDecision) -> Unit) {
        read()
        env.service.onOpen(ids, state.value.selected, manualChain, coverSelected = ::chainSelected, listStored = { read() }) { id, outcome ->
            read()
            if (id == manualChain && outcome is RefreshOutcome.Deferred)
                withContext(Dispatchers.Main.immediate) { deferred(id, outcome.decision) }
        }
        read()
    }

    suspend fun refresh(ids: Set<String>, deferred: (String, RefreshDecision) -> Unit) {
        val selected = selected(env.preferences.committedPreferences())
        for (id in ids.intersect(selected)) {
            val result = env.service.refresh(id, selected, manual = true, coverSelected = ::chainSelected, listStored = { read() })
            if (result is RefreshOutcome.Deferred)
                withContext(Dispatchers.Main.immediate) { deferred(id, result.decision) }
            read()
        }
    }

    suspend fun select(id: String, enabled: Boolean) {
        if (enabled && !chainSelected(id)) {
            val branch = env.repo.branch(id)?.branchId.orEmpty()
            env.seen.awaitFirstFlyerList(id, branch, env.repo.flyers.lastSuccess(id, branch))
        }
        env.preferences.edit { prefs ->
            val prior = selected(prefs)
            prefs[selectionKey] = if (enabled) prior + id else prior - id
        }
        read(settings = true)
    }

    suspend fun showKupi(enabled: Boolean) {
        env.preferences.edit { it[showKupiKey] = enabled }
        read(settings = true)
    }

    suspend fun choose(id: String, store: ChainStore) {
        val active = (env.bundles.state() as? BundleResult.Ok)?.value?.content
        require(active?.stores(id)?.stores?.contains(store) == true)
        if (env.repo.branch(id)?.branchId != store.id)
            env.seen.awaitFirstFlyerList(id, store.id, env.repo.flyers.lastSuccess(id, store.id))
        env.repo.selectBranch(id, store.id, store.name)
    }

    suspend fun clearCache() {
        env.service.clearCache()
        read(settings = true)
    }

    fun observeSearch(branches: Map<String, String>, text: String, today: String): Flow<FlyerSearchResult> = flow {
        emitAll(env.repo.flyers.observeDownloadedSearch(branches, text, today))
    }.flowOn(Dispatchers.IO)

    private suspend fun recordOpened(key: FlyerKey) = snapshotLock.withLock {
        val flyer = env.service.cachedMetadata(key) ?: return@withLock
        env.seen.markFlyerOpened(key.chain, key.branch, flyer)
        mutable.update { state -> state.copy(chains = state.chains.map { row ->
            if (row.id == key.chain && row.branch?.branchId.orEmpty() == key.branch)
                row.copy(newIssues = row.newIssues - key.source) else row
        }) }
    }

    suspend fun locate(key: FlyerKey, page: Int) = env.service.locate(key, page)

    fun cachedMetadata(key: FlyerKey) = env.service.cachedMetadata(key)

    suspend fun cachedCover(key: FlyerKey) = env.service.cachedCover(key)

    suspend fun cachedPage(key: FlyerKey, number: Int) = env.service.cachedPage(key, number)

    fun createOcr(app: Application) = env.ocr(app)

    fun activeLists() = env.repo.shoppingLists().filterNot { it.archived }

    fun listTargets(chain: String): OfferTargets {
        val stores = env.repo.stores()
        val cards = env.repo.cards().map { it.storeId }.toSet()
        val matching = stores.filter { it.chainId == chain }
        val storeIds = matching.map { it.id }.toSet()
        val name = matching.firstOrNull { it.id in cards }?.name ?: ChainCatalog.entries.first { it.id == chain }.name
        return OfferTargets(activeLists().sortedByDescending { it.storeId in storeIds }, FlyerToList(env.repo).defaultList(chain)?.id,
            name, stores.associate { it.id to it.name }, storeIds, stores.associate { it.id to it.colorArgb })
    }

    fun save(app: Application, target: Uuid?, draft: FlyerListDraft,
             chainName: String, fallback: String, prepared: PreparedPhoto?, generation: Long) =
        synchronized(CardStorage) {
            check(CardStorage.restoreGeneration == generation)
            val photo = prepared?.let { files ->
                // The editor owns the scratch pair until success or dismissal, including retries.
                ItemPhotos(CardStorage.mediaRoot(app)).flyerCrop(files.image, files.thumb) {}
            }
            val result = FlyerToList(env.repo).add(target, draft, chainName, fallback, photo).addition
            CardStorage.changed()
            cz.cartkit.app.lists.rememberUsedList(app, result.listId)
            result
        }

    suspend fun view(key: FlyerKey, cachedOnly: Boolean = false, block: suspend FlyerRefresher.Viewer.(FlyerResult<List<PageRef>>) -> Unit) =
        env.service.withViewer(key, cachedOnly, { chainSelected(key.chain) }, block)

    fun webUrl(chain: String): String? =
        (env.bundles.state() as? BundleResult.Ok)?.value?.content?.let { recipeWebUrl(it, chain) }
}
