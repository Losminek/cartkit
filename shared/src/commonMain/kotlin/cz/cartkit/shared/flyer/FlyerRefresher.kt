package cz.cartkit.shared.flyer

import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.chain.RasterType
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
// M5 (09)
import cz.cartkit.shared.model.FlyerRefresh
import cz.cartkit.shared.model.WatchFlyer
import cz.cartkit.shared.watch.*
import kotlin.time.Instant
import kotlin.concurrent.Volatile

/** Identifies the list and the flyer tokens that a single indexing pass may continue. */
class WatchBatch internal constructor(internal val chain: String, internal val branch: String,
                                      internal val tokens: Map<String, String?>, internal val generation: Long)

sealed interface RefreshOutcome {
    data class Deferred(val decision: RefreshDecision) : RefreshOutcome
    data class Finished(val result: FlyerResult<List<FlyerMeta>>, val batch: WatchBatch? = null) : RefreshOutcome
}

sealed interface CachedFlyerPlace {
    data object MissingFlyer : CachedFlyerPlace
    data object MissingPage : CachedFlyerPlace
    data object Found : CachedFlyerPlace
}

/** One application instance, invoked on an IO dispatcher by the visible screen. The recipe
 * scheduler, list requests and page manifests all receive the same requestGate. */
class FlyerRefresher(
    private val repo: ShoppingRepository,
    private val active: () -> RecipeSet,
    private val checkRecipes: suspend () -> Unit,
    private val requestGate: Mutex,
    private val api: (onContact: () -> Unit) -> HttpPort,
    private val images: HttpPort,
    private val files: FlyerImageFiles,
    private val now: () -> Long,
    private val composer: PageComposer? = null,
) {
    // M5 (09)
    @Volatile var onRefreshed: ((String, String, WatchBatch) -> Unit)? = null
    private data class Contact(val generation: Long, val batch: WatchBatch?)
    private val contacts = MutableStateFlow(emptyMap<String, Contact>())

    private val cache = repo.flyers
    private val transfers = Semaphore(2)
    private val flightLock = Mutex()
    private data class Flight(val branch: String?, val result: CompletableDeferred<RefreshOutcome> = CompletableDeferred())
    private val flights = mutableMapOf<String, Flight>()
    private val running = MutableStateFlow(emptySet<String>())
    val refreshing = running.asStateFlow()
    private val cacheLock = Mutex()
    private val viewerLock = Mutex()
    private var viewer: Viewer? = null

    private fun today() = businessDay(Instant.fromEpochMilliseconds(now()).toString())

    private fun branch(chain: String, stores: ChainStores?) =
        if (stores == null) "" else repo.branch(chain)?.branchId

    // M5 (09). Use the active recipe's branch requirement for watch selection too.
    fun watchBranch(chain: String, selected: Set<String>): String? {
        val set = active()
        if (chain !in selected || !watchesChain(chain) || set.recipe(chain) == null) return null
        val stores = set.stores(chain)
        val id = branch(chain, stores) ?: return null
        return id.takeIf { stores == null || stores.stores.any { store -> store.id == id } }
    }

    fun decision(chain: String, selected: Set<String>, manual: Boolean): RefreshDecision {
        val set = active()
        if (chain in IN_APP_FLYER_CHAINS && set.recipe(chain) == null)
            return RefreshDecision(RefreshReason.MISSING_RECIPE)
        val stores = set.stores(chain)
        val branch = branch(chain, stores)
        return refreshDecision(chain, selected, stores, branch, manual, now(), cache.state(chain),
            branch?.let { cache.lastSuccess(chain, it) })
    }

    suspend fun onOpen(chains: Set<String>, selected: Set<String>, manualChain: String? = null,
                       coverSelected: suspend (String) -> Boolean = { it in selected },
                       listStored: suspend () -> Unit = {},
                       completed: suspend (String, RefreshOutcome) -> Unit = { _, _ -> }): Map<String, RefreshOutcome> {
        val supported = chains.intersect(IN_APP_FLYER_CHAINS)
        if (supported.isEmpty()) return emptyMap()
        val eligible = supported.intersect(selected)
        try { checkRecipes() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* The active local recipe set remains usable. */ }
        return eligible.associateWith { chain ->
            refresh(chain, selected, manual = chain == manualChain, coverSelected = coverSelected, listStored = listStored)
                .also { completed(chain, it) }
        }
    }

    suspend fun refresh(chain: String, selected: Set<String>, manual: Boolean,
                        coverSelected: suspend (String) -> Boolean = { it in selected },
                        listStored: suspend () -> Unit = {}): RefreshOutcome {
        if (chain !in selected || chain !in IN_APP_FLYER_CHAINS)
            return RefreshOutcome.Deferred(RefreshDecision(RefreshReason.NOT_SELECTED))
        while (true) {
            val mine = Flight(branch(chain, active().stores(chain)))
            val pending = flightLock.withLock {
                flights[chain] ?: mine.also { flights[chain] = it; running.value = flights.keys.toSet() }
            }
            if (pending !== mine) {
                val result = try { pending.result.await() }
                    catch (_: CancellationException) {
                        currentCoroutineContext().ensureActive()
                        continue // Its owner stopped. Re-evaluate the branch and all D33 receipts.
                    }
                if (pending.branch == mine.branch) return result
                continue
            }
            try {
                val result = exclusive { refreshList(chain, selected, manual) }
                if (result is RefreshOutcome.Finished && result.result is FlyerResult.Success &&
                    result.batch != null && currentCoroutineContext()[WatchTransfer] == null) {
                    listStored()
                    refreshCovers(result.batch, result.result.value, coverSelected)
                }
                finishFlight(chain, mine)
                mine.result.complete(result)
                return result
            } catch (e: Throwable) {
                finishFlight(chain, mine)
                mine.result.completeExceptionally(e)
                throw e
            }
        }
    }

    private suspend fun finishFlight(chain: String, owner: Flight) = withContext(NonCancellable) {
        flightLock.withLock {
            if (flights[chain] === owner) flights.remove(chain)
            running.value = flights.keys.toSet()
        }
    }

    // Only the gate owner takes both permits. Images never wait for the gate holding a permit.
    private suspend fun <T> exclusive(block: suspend () -> T): T = requestGate.withLock {
        transfers.withPermit { transfers.withPermit { block() } }
    }

    private suspend fun refreshList(chain: String, selected: Set<String>, manual: Boolean): RefreshOutcome {
        val set = active()
        if (set.recipe(chain) == null) return RefreshOutcome.Deferred(RefreshDecision(RefreshReason.MISSING_RECIPE))
        val stores = set.stores(chain)
        val branch = branch(chain, stores)
        val prior = cache.state(chain)
        val decision = refreshDecision(chain, selected, stores, branch, manual, now(), prior,
            branch?.let { cache.lastSuccess(chain, it) })
        if (!decision.allowed) return RefreshOutcome.Deferred(decision)
        val key = FlyerKey(chain, requireNotNull(branch), "")
        val previousBranch = cache.branchState(chain, key.branch)
        val result = phase(set, key, listPrior = prior) { listCurrent() }
        currentCoroutineContext().ensureActive()
        var batch: WatchBatch? = null
        when (result) {
            is FlyerResult.Success -> {
                cache.success(chain, branch, result.value, now(), previousBranch)
                // Watch-owned refreshes continue inline under the caller's timeout and constraints.
                val generation = contacts.value[chain]?.generation ?: 0L
                val continuation = WatchBatch(chain, branch, result.value.associate { it.id to it.token }, generation)
                contacts.update { it + (chain to Contact(generation, continuation)) }
                batch = continuation
                if (currentCoroutineContext()[WatchTransfer] == null) onRefreshed?.invoke(chain, branch, continuation)
            }
            is FlyerResult.Failure -> if (!result.isThrottle()) cache.recordFailure(key.branch, prior.failed(now(), result))
        }
        clean(chain)
        return RefreshOutcome.Finished(result, batch)
    }

    /** D45 serializes each cover with both metadata and other media. Releasing the gate
     * between covers lets a queued page request proceed before the next thumbnail. */
    private suspend fun refreshCovers(batch: WatchBatch, rows: List<FlyerMeta>, selected: suspend (String) -> Boolean) {
        val chain = batch.chain
        for (row in rows.filter { it.cover != null }.distinctBy { it.cover }.take(8)) {
            currentCoroutineContext().ensureActive()
            val key = FlyerKey(chain, batch.branch, row.id)
            val url = requireNotNull(row.cover)
            try {
                val continueBatch = exclusive {
                    if (!branchAllowed(active(), key) || !serverRestriction(cache.state(chain), now()).allowed) return@exclusive false
                    val path = files.path(chain, url)
                    val needsDownload = cacheLock.withLock { cache.flyer(key)?.cover == url && files.read(path) == null }
                    if (!selected(chain)) return@exclusive false
                    if (!needsDownload) return@exclusive true
                    // This flight still owns the list. An intervening page contact only
                    // invalidates the watch continuation; later covers must not revive it.
                    val continuation = batch.takeIf { contacts.value[chain]?.batch === it }
                    val port = policyPort(key, images, before = {}, batch = continuation,
                        contact = { cache.recordContact(chain, now()) },
                        throttle = { cache.mediaFailure(key, it, now(), image = true, reportBranch = false) })
                    val bytes = pageImage(port, chain, url, redirects = 0, maxBytes = COVER_IMAGE_BYTES)
                    cacheLock.withLock {
                        if (cache.flyer(key)?.cover != url || row.to < today()) return@withLock
                        val room = FLYER_CACHE_BYTES - bytes.size
                        if (files.sizes().values.sum() > room) cache.clean(files, today(), viewer?.key, chain, room)
                        if (files.sizes().values.sum() <= room) files.write(path, bytes)
                    }
                    true
                }
                if (!continueBatch) return
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* Keep the list and its successful branch receipt. */ }
        }
    }

    internal suspend fun productActions(key: FlyerKey, allowNetwork: suspend () -> Boolean): FlyerActions = exclusive {
        if (!allowNetwork()) return@exclusive FlyerActions.Unavailable
        val row = cache.flyer(key) ?: return@exclusive FlyerActions.Unavailable
        cache.cachedItems(key, row.token)?.let { return@exclusive it }
        if (cache.limitedDay(key, row.token, today()) != null) return@exclusive FlyerActions.AreaOnly
        val set = active()
        if (!branchAllowed(set, key) || !serverRestriction(cache.state(key.chain), now()).allowed ||
            windowEnd(row.itemsAttemptedAt, CONTACT_INTERVAL, now()) > now()) return@exclusive FlyerActions.Unavailable
        cache.markItemsAttempt(key, now())
        var requests = 0
        val result = phase(set, key, allowNetwork = allowNetwork, beforeItemRequest = {
            budget(++requests <= ITEM_REQUEST_LIMIT, "Limit požadavků na akce letáku")
        }, onRequestContact = {
            if (requests == ITEM_REQUEST_LIMIT) cache.recordItemLimit(key, row.token, today())
        }) { items(row.meta()) }
        currentCoroutineContext().ensureActive()
        when (result) {
            is FlyerResult.Success -> {
                val packed = packItems(result.value)
                if (cache.publishItems(key, row.token, now(), packed)) packed.actions else FlyerActions.Unavailable
            }
            is FlyerResult.Failure -> {
                cache.markItemsAttempt(key, now())
                if (!result.isThrottle()) cache.mediaFailure(key, result, now(), image = true)
                if (requests > ITEM_REQUEST_LIMIT) FlyerActions.AreaOnly else FlyerActions.Unavailable
            }
        }
    }

    // M5 (09). Each decision is made after taking the same gate as the viewer and item actions.
    // The caller supplies live eligibility so a queued request cannot outlive an opt-out.
    fun watchBatch(chain: String, branch: String): WatchBatch {
        val generation = contacts.value[chain]?.generation ?: 0L
        return WatchBatch(chain, branch, cache.listed(chain, branch).associate { it.id to it.token }, generation)
    }

    suspend fun indexWatchFlyer(key: FlyerKey, selected: Set<String>, beforeRequest: suspend () -> Boolean = { true },
                                onContact: () -> Unit = {}, batch: WatchBatch? = null): WatchIndexResult = exclusive {
        val set = active()
        if (!watchesChain(key.chain) || key.chain !in selected || !branchAllowed(set, key)) return@exclusive WatchIndexResult.SKIPPED
        val row = cache.flyer(key) ?: return@exclusive WatchIndexResult.SKIPPED
        val day = today()
        val ledger = repo.watch
        val previous = ledger.state(key)
        val start = ledger.used(key.chain, day)
        if (row.listed == 0L || !ledger.hasEnabledTerm(key.chain)) return@exclusive WatchIndexResult.SKIPPED
        if (!canStart(start, previous?.status, row.validTo, day)) {
            if (previous == null && row.validTo >= day)
                ledger.record(WatchFlyer(key.chain, key.branch, key.source, row.validTo, "PENDING", 0, null))
            return@exclusive WatchIndexResult.SKIPPED
        }
        val stores = set.stores(key.chain)
        val state = cache.state(key.chain)
        // Exclude the successful list's DAILY window, which could otherwise hide a shorter backoff.
        if (state.contacted == 0L && windowEnd(state.lastAttempt, OFFLINE_INTERVAL, now()) > now()) return@exclusive WatchIndexResult.SKIPPED
        val policy = refreshDecision(key.chain, selected, stores, key.branch, false, now(), state, null)
        val contact = contacts.value[key.chain]
        val validBatch = batch?.takeIf {
            it.chain == key.chain && it.branch == key.branch && key.source in it.tokens &&
                it.tokens[key.source] == row.token &&
                (it === contact?.batch || it.generation == (contact?.generation ?: 0L))
        }
        val continuation = validBatch != null && validBatch === contact?.batch
        if (!serverRestriction(state, now()).allowed ||
            !(policy.allowed || (policy.reason == RefreshReason.CONTACT && continuation))) return@exclusive WatchIndexResult.SKIPPED
        var limited = false
        var interrupted = false
        var requests = 0L
        suspend fun eligible(): Boolean {
            val allowed = beforeRequest() && branchAllowed(set, key) && day == today() &&
                ledger.hasEnabledTerm(key.chain)
            if (!allowed) throw WatchConditionsChanged()
            return allowed
        }
        fun reserve() {
            if (!ledger.reserve(key.chain, day)) {
                limited = true
                budget(false, "Denní limit indexace")
            }
            requests++
        }
        suspend fun <T> read(name: String, run: suspend FlyerFacade.() -> FlyerResult<T>): FlyerResult<T> {
            val result = try {
                phase(set, key, beforeItemRequest = ::reserve, onRequestContact = {
                    if (name == "items" && key.chain == "globus" && ledger.catalogDay(key) != day)
                        ledger.finishCatalog(key, day)
                    onContact()
                }, allowNetwork = ::eligible, watchPhase = name, batch = validBatch, run = run)
            } catch (_: WatchConditionsChanged) {
                currentCoroutineContext().ensureActive()
                interrupted = true
                return FlyerResult.Failure(key.chain, "", FailureKind.VALIDATION, "")
            }
            val keep = result is FlyerResult.Failure && when {
                limited -> start > 0L
                result.kind == FailureKind.NETWORK -> true
                result.kind == FailureKind.HTTP_STATUS -> (result.status ?: 0) in 400..599 && result.status != 404
                else -> false
            }
            if (result is FlyerResult.Failure && !keep) ledger.forgetProgress(key, name)
            return result
        }
        fun failed(error: FlyerResult.Failure) {
            if (!limited && !interrupted && !error.isThrottle()) cache.mediaFailure(key, error, now())
        }

        val meta = row.meta()
        var complete = true
        if (key.chain in PRODUCT_CHAINS && cache.cachedItems(key, row.token) == null) {
            val catalog = key.chain == "globus"
            if (catalog && ledger.catalogDay(key) == day) return@exclusive WatchIndexResult.SKIPPED
            val candidates = if (catalog) cache.listed(key.chain, key.branch).sortedBy { it.id } else listOf(meta)
            val result = read("items") {
                // All publications of the branch use the same Interpreter productGroups.
                val outcome: FlyerResult<List<FlyerItem>> = items(meta)
                if (outcome is FlyerResult.Success && catalog) {
                    for (candidate in candidates.filter { it.id != meta.id }) {
                        val sibling = key.copy(source = candidate.id)
                        if (ledger.state(sibling)?.status in setOf("DONE", "TOO_LARGE") ||
                            cache.cachedItems(sibling, candidate.token) != null) continue
                        val group = items(candidate)
                        if (group is FlyerResult.Failure) return@read group
                        if (group is FlyerResult.Success) {
                            currentCoroutineContext().ensureActive()
                            cache.publishItems(sibling, candidate.token, now(), packItems(group.value))
                        }
                    }
                }
                outcome
            }
            when (result) {
                is FlyerResult.Success -> {
                    currentCoroutineContext().ensureActive()
                    complete = cache.publishItems(key, row.token, now(), packItems(result.value))
                    if (complete) ledger.forgetProgress(key, "items")
                }
                is FlyerResult.Failure -> { failed(result); complete = false }
            }
        }
        val storedPages = if (complete && key.chain in WATCH_PAGE_CHAINS) cache.refs(key) else emptyList()
        if (complete && key.chain in WATCH_PAGE_CHAINS &&
            (row.renewPages != 0L || (key.chain == "penny" && storedPages.any { it.overlay != null && !it.searchChecked }) ||
                storedPages.none { it.searchChecked || !it.text.isNullOrBlank() })) {
            val reader = ReadPennyText(storedPages.takeIf { row.renewPages == 0L }.orEmpty(),
                partial = { cache.publishPages(key, it, files, now()) })
            when (val result = read("pages") { withContext(reader) { pages(meta) } }) {
                is FlyerResult.Success -> {
                    currentCoroutineContext().ensureActive()
                    cache.publishPages(key, result.value, files, now())
                    ledger.forgetProgress(key, "pages")
                }
                is FlyerResult.Failure -> { failed(result); complete = false }
            }
        }
        currentCoroutineContext().ensureActive()
        val status = when {
            complete -> WatchIndexResult.DONE
            limited -> interruptedStatus(start)
            else -> WatchIndexResult.PENDING
        }
        ledger.record(WatchFlyer(key.chain, key.branch, key.source, row.validTo, status.name,
            (previous?.requests ?: 0L) + requests, now().takeIf { complete }))
        if (interrupted) WatchIndexResult.INTERRUPTED else status
    }

    private fun FlyerResult.Failure.isThrottle() = status == 429 || status == 503

    /** One receipt per real HTTP hop, even if cancellation wins delivery of the response body. */
    private fun policyPort(key: FlyerKey, transport: HttpPort, before: suspend () -> Unit,
                           contact: () -> Unit, batch: WatchBatch? = null, throttle: (FlyerResult.Failure) -> Unit): HttpPort = object : HttpPort {
        override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int) =
            get(FlyerHttpRequest(url, headers, maxBytes))

        override suspend fun get(request: FlyerHttpRequest): HttpResult {
            before()
            val recorded = MutableStateFlow(false)
            return transport.get(request.copy(onContact = {
                if (recorded.compareAndSet(false, true)) {
                    contacts.update { prior ->
                        val generation = (prior[key.chain]?.generation ?: 0L) + 1
                        prior + (key.chain to Contact(generation, batch))
                    }
                    contact()
                }
            }, onHeaders = { status, retry ->
                if (status == 429 || status == 503)
                    throttle(FlyerResult.Failure(key.chain, "", FailureKind.HTTP_STATUS, "", status,
                        contacted = true, retryAfter = retry))
            }))
        }
    }

    private suspend fun <T> phase(set: RecipeSet, key: FlyerKey,
                                  beforeItemRequest: (() -> Unit)? = null,
                                  onRequestContact: () -> Unit = {},
                                  allowNetwork: suspend () -> Boolean = { true },
                                  watchPhase: String? = null, batch: WatchBatch? = null,
                                  listPrior: FlyerRefresh? = null,
                                  run: suspend FlyerFacade.() -> FlyerResult<T>): FlyerResult<T> {
        // M5 (09). The worker observes only its own real contacts through this same port.
        val watch = currentCoroutineContext()[WatchTransfer]
        val contacted = MutableStateFlow(false)
        val throttle = MutableStateFlow<FlyerResult.Failure?>(null)
        var listDispatched = false
        val transport = api { contacted.value = true }
        val port = policyPort(key, transport, before = {
            try {
                watch?.before?.invoke(key.chain)
            } catch (e: WatchConditionsChanged) {
                // A completed hop still owns CONTACT. Stopping before the next hop is no new failure.
                if (listPrior != null && listDispatched) {
                    val state = cache.state(key.chain)
                    if (state.failure == INTERRUPTED_REFRESH)
                        cache.record(listPrior.copy(lastContact = state.lastContact, contacted = 1))
                }
                throw e
            }
            validate(allowNetwork(), "Řetězec není vybraný")
            currentCoroutineContext().ensureActive()
            beforeItemRequest?.invoke()
            if (listPrior != null) {
                // Commit before handing each hop to the transport. A crash can precede onContact.
                cache.recordFailure(key.branch, listPrior.reserved(now()))
                listDispatched = true
            }
        }, contact = {
            contacted.value = true
            watch?.contact?.invoke(key.chain)
            onRequestContact()
            cache.recordContact(key.chain, now())
        }, batch = batch, throttle = { error ->
            val receipt = error.copy(webUrl = set.webUrl(key.chain))
            if (listPrior != null) cache.recordFailure(key.branch, listPrior.failed(now(), receipt))
            else cache.mediaFailure(key, receipt, now())
            throttle.value = receipt
        })
        val params = set.stores(key.chain)?.let { mapOf(it.param to key.branch) }.orEmpty()
        val result = withTimeoutOrNull(60_000) {
            val input = if (watchPhase == null) port else WatchProgressPort(repo.watch, key, watchPhase, port)
            set.facade(key.chain, input, today(), params, includeUpcoming = true).run()
        }
        if (listPrior != null) {
            throttle.value?.let { return it }
            if (result is FlyerResult.Failure && contacted.value) return result.copy(contacted = true)
        }
        if (watchPhase != null && result is FlyerResult.Failure) return result.copy(contacted = contacted.value)
        return result ?: throttle.value ?:
            FlyerResult.Failure(key.chain, set.webUrl(key.chain), FailureKind.NETWORK, "", contacted = contacted.value || listDispatched)
    }

    suspend fun cacheBytes(): Long = cacheLock.withLock { files.sizes().values.sum() }
    suspend fun clearCache() = viewerLock.withLock { exclusive { cacheLock.withLock { cache.clear(files) } } }
    suspend fun clean(preferred: String? = null) = cacheLock.withLock {
        cache.clean(files, today(), viewer?.key, preferred)
    }

    private fun cachedImage(key: FlyerKey, number: Int): ByteArray? {
        val page = cache.page(key, number) ?: return null
        return cachedBytes(key, page.imagePath, decodePageImages(page.images))
    }

    /** Reads a cached page file only when the row still identifies it: one of the current image
     * variants, or the composite of a current variant and layer (D39, only with a composer). */
    private fun cachedBytes(key: FlyerKey, path: String?, options: PageImages): ByteArray? {
        if (path == null) return null
        val composite = composer != null && files.isComposite(key.chain, path, options)
        if (!composite && files.storedBase(key.chain, path, options) == null) return null
        return files.read(path)?.takeIf { it.size <= PAGE_IMAGE_BYTES && LogoPolicy.type(it) != null }
    }

    fun cachedMetadata(key: FlyerKey): FlyerMeta? = cache.flyer(key)?.meta()

    suspend fun cachedCover(key: FlyerKey): ByteArray? = cacheLock.withLock {
        cache.flyer(key)?.cover?.let { files.read(files.path(key.chain, it)) } ?: cachedImage(key, 1)
    }

    suspend fun cachedPage(key: FlyerKey, number: Int): ByteArray? = cacheLock.withLock {
        cachedImage(key, number)
    }

    suspend fun hasReadablePage(key: FlyerKey, canDecode: (ByteArray) -> Boolean): Boolean = cacheLock.withLock {
        cache.pages(key).any { row ->
            row.imagePath != null && cachedBytes(key, row.imagePath, decodePageImages(row.images))?.let(canDecode) == true
        }
    }

    suspend fun locate(key: FlyerKey, number: Int) = cacheLock.withLock {
        if (cache.flyer(key) == null) return@withLock CachedFlyerPlace.MissingFlyer
        if (cachedImage(key, number) == null) return@withLock CachedFlyerPlace.MissingPage
        CachedFlyerPlace.Found
    }

    /** The caller scopes this block to the full-screen viewer. Cancelling it releases the pin.
     * Each call to image() belongs to a visible page and its scoped coroutine. */
    suspend fun <T> withViewer(key: FlyerKey, block: suspend Viewer.(FlyerResult<List<PageRef>>) -> T): T =
        withViewer(key, cachedOnly = false, block = block)

    suspend fun <T> withViewer(key: FlyerKey, cachedOnly: Boolean, block: suspend Viewer.(FlyerResult<List<PageRef>>) -> T): T =
        withViewer(key, cachedOnly, { true }, block)

    suspend fun <T> withViewer(key: FlyerKey, cachedOnly: Boolean, allowNetwork: suspend () -> Boolean, block: suspend Viewer.(FlyerResult<List<PageRef>>) -> T): T =
        viewerLock.withLock {
            supervisorScope {
                val session = Viewer(key, this, allowNetwork, cachedOnly)
                cacheLock.withLock { viewer = session }
                try {
                    val pages = if (cachedOnly) cacheLock.withLock {
                        FlyerResult.Success(key.chain, "", cache.refs(key), FlyerDiagnostics())
                    } else loadPages(key, allowNetwork)
                    session.block(pages)
                }
                finally {
                    coroutineContext.cancelChildren()
                    withContext(NonCancellable) {
                        cacheLock.withLock { viewer = null; cache.clean(files, today(), null, key.chain) }
                    }
                }
            }
        }

    private fun failure(key: FlyerKey, kind: FailureKind, status: Int? = null) =
        FlyerResult.Failure(key.chain, active().chain(key.chain)?.webUrl.orEmpty(), kind, "", status)

    private suspend fun loadPages(key: FlyerKey, allowNetwork: suspend () -> Boolean): FlyerResult<List<PageRef>> = exclusive {
        val set = active()
        val row = cache.flyer(key) ?: return@exclusive failure(key, FailureKind.DATA)
        val stored = cache.refs(key)
        // D40. Old Penny cache rows predate the optional search files.
        val needsText = key.chain == "penny" && row.detail != null && stored.any { it.overlay != null && !it.searchChecked } &&
            set.recipe(key.chain)?.programs?.get("pages")?.any { "searchLayer" in it } == true
        val stale = (stored.isEmpty() || row.renewPages != 0L || needsText) && windowEnd(row.pagesAt, CONTACT_INTERVAL, now()) <= now()
        val state = cache.state(key.chain)
        val offlineUntil = if (state.contacted == 0L) windowEnd(state.lastAttempt, OFFLINE_INTERVAL, now()) else now()
        val allowed = branchAllowed(set, key) && offlineUntil <= now() && allowNetwork()
        if (!allowed || (row.pagesAt != null && !stale) || !serverRestriction(state, now()).allowed)
            return@exclusive if (stored.isNotEmpty()) FlyerResult.Success(key.chain, set.webUrl(key.chain), stored, FlyerDiagnostics())
                else failure(key, FailureKind.NETWORK)
        cache.startPages(key, now())
        val textReader = ReadPennyText(stored.takeIf { row.renewPages == 0L }.orEmpty(),
            partial = { cache.publishPages(key, it, files) },
            manifest = { if (stored.isEmpty()) cache.publishPages(key, it, files) })
        // Reuse the indexer's per-publication responses so only unfinished layers spend a network hop.
        val progress = "pages".takeIf { key.chain == "penny" }
        val result = phase(set, key, allowNetwork = allowNetwork, watchPhase = progress) {
            withContext(textReader) { pages(row.meta()) }
        }
        currentCoroutineContext().ensureActive()
        when (result) {
            is FlyerResult.Success -> {
                cache.publishPages(key, result.value, files)
                if (progress != null) repo.watch.forgetProgress(key, progress)
            }
            is FlyerResult.Failure -> {
                if (progress != null && result.kind != FailureKind.NETWORK &&
                    !(result.kind == FailureKind.HTTP_STATUS && (result.status == 429 || result.status in 500..599)))
                    repo.watch.forgetProgress(key, progress)
                if (!result.isThrottle()) cache.mediaFailure(key, result, now(), missingPages = stored.isEmpty())
                val fallback = cache.refs(key)
                if (fallback.isNotEmpty())
                    return@exclusive FlyerResult.Success(key.chain, set.webUrl(key.chain), fallback, result.diagnostics)
            }
        }
        result
    }

    private fun branchAllowed(set: RecipeSet, key: FlyerKey): Boolean {
        if (key.chain !in IN_APP_FLYER_CHAINS || set.recipe(key.chain) == null) return false
        val stores = set.stores(key.chain) ?: return key.branch.isEmpty()
        return repo.branch(key.chain)?.branchId == key.branch && stores.stores.any { it.id == key.branch }
    }

    inner class Viewer internal constructor(val key: FlyerKey, private val scope: CoroutineScope,
                                            internal val allowNetwork: suspend () -> Boolean, private val cachedOnly: Boolean) {
        private val cropLock = Mutex()
        // Only accessed under cacheLock. A displayed image need not have fitted on disk.
        internal val displayedUrls = mutableMapOf<Int, String>()

        /** One contact at most. Cache hits and layered pages need no network access. */
        suspend fun cropImage(number: Int): ByteArray? {
            val job = scope.async { cropLock.withLock { transfers.withPermit { fetchCrop(number) } } }
            return try { job.await() } finally { withContext(NonCancellable) { job.cancelAndJoin() } }
        }

        private suspend fun fetchCrop(number: Int): ByteArray? {
            val url = cacheLock.withLock {
                if (viewer !== this) return null
                val row = cache.page(key, number) ?: return null
                val options = decodePageImages(row.images)
                val target = options.cropUrl() ?: return null
                val path = files.path(key.chain, target)
                if (path == row.imagePath || displayedUrls[number] == target) return null
                // Compare against the actual displayed base, including cached variants.
                val base = displayedUrls[number] ?: row.imagePath?.let { files.storedBase(key.chain, it, options) } ?: return null
                if (target.substringAfter("://").substringBefore('/') != base.substringAfter("://").substringBefore('/')) return null
                files.read(path)?.let { return it }
                if (cachedOnly) return null
                target
            }
            val port = policyPort(key, images, before = {
                validate(allowNetwork() && branchAllowed(active(), key) && serverRestriction(cache.state(key.chain), now()).allowed,
                    "Stažení výřezu není povoleno")
            }, contact = { cache.recordContact(key.chain, now()) },
                throttle = { cache.mediaFailure(key, it, now(), image = true, reportBranch = false) })
            val bytes = try { pageImage(port, key.chain, url, redirects = 0) }
            catch (_: RecipeError) { return null }
            cacheLock.withLock {
                if (viewer !== this) return null
                val room = FLYER_CACHE_BYTES - bytes.size
                if (files.sizes().values.sum() > room) cache.clean(files, today(), key, key.chain, limit = room)
                if (files.sizes().values.sum() <= room) files.write(files.path(key.chain, url), bytes)
            }
            return bytes
        }

        suspend fun discardCrop(number: Int, bytes: ByteArray) = cacheLock.withLock {
            if (viewer !== this) return@withLock
            val row = cache.page(key, number) ?: return@withLock
            val url = decodePageImages(row.images).cropUrl() ?: return@withLock
            val path = files.path(key.chain, url)
            if (files.read(path)?.contentEquals(bytes) == true) {
                files.remove(path)
                cache.forgetImage(path)
            }
        }

        fun cachedProducts(): List<FlyerItem> = metadata()?.let { cache.cachedItems(key, it.token)?.items }.orEmpty()

        fun metadata(): FlyerMeta? = cachedMetadata(key)

        suspend fun cachedPage(number: Int): ByteArray? = cacheLock.withLock {
            if (viewer === this) cachedImage(key, number) else null
        }

        /** Decoder rejected bytes which passed the header check. Keep the retry receipt, and
         * invalidate every reference to that file only if it still contains those bytes. */
        suspend fun discardUndecodable(number: Int, bytes: ByteArray) = cacheLock.withLock {
            if (viewer !== this) return@withLock
            val path = cache.page(key, number)?.imagePath ?: return@withLock
            if (files.read(path)?.contentEquals(bytes) == true) {
                files.remove(path)
                cache.forgetImage(path)
            }
        }

        suspend fun image(number: Int, width: Int, retry: Boolean = false): FlyerResult<ByteArray> {
            val job = scope.async { fetch(number, width, retry) }
            return try { job.await() } finally {
                withContext(NonCancellable) { job.cancelAndJoin() }
            }
        }

        private suspend fun fetch(number: Int, width: Int, retry: Boolean): FlyerResult<ByteArray> {
            val result = try { transfers.withPermit { getImage(this, number, width) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { failure(key, FailureKind.DATA) }
            if (!retry && result is FlyerResult.Failure && result.contacted && result.status in setOf(403, 404)) loadPages(key, allowNetwork)
            return result
        }
    }

    private suspend fun getImage(session: Viewer, number: Int, width: Int): FlyerResult<ByteArray> {
        val key = session.key
        val set = active()
        val link = set.webUrl(key.chain)
        fun success(bytes: ByteArray) = FlyerResult.Success(key.chain, link, bytes, FlyerDiagnostics())
        data class Transfer(val baseUrl: String, val cachedBase: ByteArray?, val overlayUrl: String?, val overlayPath: String?)
        val transfer = cacheLock.withLock {
            if (viewer !== session) return failure(key, FailureKind.DATA)
            val row = cache.page(key, number) ?: return failure(key, FailureKind.DATA)
            val options = decodePageImages(row.images)
            val stored = row.imagePath
            val cached = cachedBytes(key, stored, options)
            val storedBase = if (cached == null || stored == null) null else files.storedBase(key.chain, stored, options)
            // A cached base may have been downloaded at a different viewport width.
            val baseUrl = storedBase ?: imageVariant(options.images, width) ?: return failure(key, FailureKind.DATA)
            session.displayedUrls[number] = baseUrl
            val overlayPath = if (composer == null) null else files.compositePath(key.chain, baseUrl, options.overlay)
            val isComposite = cached != null && storedBase == null
            val time = now()
            if (cached != null) {
                val supplement = overlayPath != null && !isComposite &&
                    windowEnd(row.attemptedAt, CONTACT_INTERVAL, time) <= time &&
                    session.allowNetwork() && branchAllowed(set, key) && serverRestriction(cache.state(key.chain), time).allowed
                cache.setPage(row.copy(viewedAt = time, attemptedAt = if (supplement) time else row.attemptedAt))
                if (!supplement) return success(cached)
            } else {
                if (!session.allowNetwork() || !branchAllowed(set, key)) return failure(key, FailureKind.VALIDATION)
                val state = cache.state(key.chain)
                if (!serverRestriction(state, time).allowed) return failure(key, FailureKind.HTTP_STATUS, state.status?.toInt())
                if (windowEnd(row.attemptedAt, 30_000, time) > time) return failure(key, FailureKind.NETWORK)
                cache.setPage(row.copy(attemptedAt = time))
            }
            Transfer(baseUrl, cached, options.overlay, overlayPath)
        }
        val guarded = policyPort(key, images, before = {
            validate(session.allowNetwork(), "Řetězec není vybraný")
            if (!serverRestriction(cache.state(key.chain), now()).allowed)
                throw RecipeError("Řetězec dočasně pozastaven", FailureKind.HTTP_STATUS)
        }, contact = { cache.recordContact(key.chain, now()) },
            throttle = { cache.mediaFailure(key, it, now(), image = true) })
        fun recordFailure(error: RecipeError): FlyerResult.Failure {
            val result = FlyerResult.Failure(key.chain, link, error.kind, "", error.status,
                contacted = error.contacted, retryAfter = error.retryAfter)
            if (!result.isThrottle()) cache.mediaFailure(key, result, now(), image = true)
            return result
        }
        val base = transfer.cachedBase ?: try {
            pageImage(guarded, key.chain, transfer.baseUrl)
        } catch (e: RecipeError) {
            val result = recordFailure(e)
            if (e.status in setOf(403, 404)) cache.expiredImage(key)
            return result
        }
        currentCoroutineContext().ensureActive()
        val layer = if (composer != null && transfer.overlayPath != null && transfer.overlayUrl != null) {
            try { pageImage(guarded, key.chain, transfer.overlayUrl) }
            catch (e: RecipeError) {
                currentCoroutineContext().ensureActive()
                recordFailure(e)
                null
            }
        } else null
        val composite = if (composer != null && layer != null) {
            try {
                checkRecipe(LogoPolicy.type(layer) == RasterType.PNG, "Vrstva vyžaduje PNG")
                composer.compose(base, layer).also {
                    checkRecipe(it.size <= PAGE_IMAGE_BYTES && LogoPolicy.type(it) == RasterType.JPEG, "Vadná složenina")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RecipeError) {
                if (e.kind != FailureKind.DATA) throw e
                null
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                return recordFailure(RecipeError("Složená stránka není dostupná"))
            }
        } else null
        currentCoroutineContext().ensureActive()
        if (composite == null && transfer.cachedBase != null) return success(base)
        suspend fun publish(path: String, bytes: ByteArray): FlyerResult<ByteArray> = cacheLock.withLock {
            if (viewer !== session) return@withLock failure(key, FailureKind.DATA)
            val row = cache.page(key, number) ?: return@withLock failure(key, FailureKind.DATA)
            val room = FLYER_CACHE_BYTES - bytes.size
            fun otherBytes(): Long = files.sizes().let { it.values.sum() - (it[path] ?: 0) }
            var fits = otherBytes() <= room
            if (!fits) {
                cache.clean(files, today(), key, key.chain, limit = room)
                fits = otherBytes() <= room
            }
            // Pinned pages alone can fill the budget. Display new bytes without storing them.
            if (fits) {
                files.write(path, bytes)
                cache.setPage(row.copy(imagePath = path, viewedAt = now(), byteSize = bytes.size.toLong(), attemptedAt = now()))
            }
            success(bytes)
        }

        if (composite != null) {
            try { return publish(requireNotNull(transfer.overlayPath), composite) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                // A failed composite write must leave an already cached base usable.
                currentCoroutineContext().ensureActive()
                if (transfer.cachedBase != null) return success(base)
            }
        }
        return publish(files.path(key.chain, transfer.baseUrl), base)
    }
}
