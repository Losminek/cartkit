package cz.cartkit.shared.flyer

import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.model.FlyerCache as FlyerRow
import cz.cartkit.shared.model.MatchPages
import cz.cartkit.shared.model.FlyerPageCache
import cz.cartkit.shared.model.FlyerBranchRefresh
import cz.cartkit.shared.model.FlyerRefresh
import cz.cartkit.shared.watch.WatchExpression
import app.cash.sqldelight.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json

data class FlyerKey(val chain: String, val branch: String, val source: String)
internal fun FlyerRow.key() = FlyerKey(chainId, branchId, sourceId)
internal fun FlyerRow.meta() = FlyerMeta(sourceId, name, validFrom, validTo, region, detail, token, pageCount?.toInt(), cover)

data class FlyerSearchHit(val key: FlyerKey, val flyerName: String, val label: String, val page: Int?, val price: Double?,
                          val entryId: String)
data class FlyerSearchResult(val hits: List<FlyerSearchHit>, val searched: Int, val total: Int, val truncated: Boolean)

data class StoredFlyerList(val rows: List<FlyerMeta>, val receipt: FlyerBranchRefresh?)
private data class SearchText(val name: String, val itemsJson: String?, val pages: List<MatchPages>)

interface FlyerImageFiles {
    fun path(chain: String, url: String): String
    fun sizes(): Map<String, Long>
    fun read(path: String): ByteArray?
    fun write(path: String, bytes: ByteArray)
    fun remove(path: String)
}

const val FLYER_CACHE_BYTES = 300_000_000L

/** Metadata, refresh receipts and file publication share SQLite transactions. */
class FlyerCache internal constructor(private val db: NakupyDatabase, private val clock: kotlin.time.Clock) {
    private val q = db.shoppingQueries
    fun state(chain: String) = q.chainRefreshState(chain).executeAsOneOrNull() ?: emptyRefresh(chain)
    fun branchState(chain: String, branch: String) = q.branchRefreshState(chain, branch).executeAsOneOrNull()
    fun lastSuccess(chain: String, branch: String) = branchState(chain, branch)?.succeededAt

    internal fun recordFailure(branch: String, state: FlyerRefresh) = db.transaction {
        record(state)
        recordBranchError(branch, state)
    }

    private fun recordBranchError(branch: String, state: FlyerRefresh) {
        q.setBranchRefresh(FlyerBranchRefresh(state.chainId, branch, lastSuccess(state.chainId, branch),
            state.failure, state.status, state.contacted))
    }
    internal fun record(state: FlyerRefresh) = q.setChainRefresh(state)
    fun listed(chain: String, branch: String, today: String = businessDay(clock.now().toString())) =
        q.listedFlyers(chain, branch, today).executeAsList().map { it.meta() }
    fun storedList(chain: String, branch: String, today: String): StoredFlyerList = db.transactionWithResult {
        StoredFlyerList(listed(chain, branch, today), branchState(chain, branch))
    }

    internal fun flyer(k: FlyerKey) = q.cachedFlyer(k.chain, k.branch, k.source).executeAsOneOrNull()
    internal fun pages(k: FlyerKey) = q.cachedPages(k.chain, k.branch, k.source).executeAsList()
    internal fun page(k: FlyerKey, number: Int) = q.cachedPage(k.chain, k.branch, k.source, number.toLong()).executeAsOneOrNull()
    internal fun refs(k: FlyerKey) = pages(k).map { row ->
        val options = decodePageImages(row.images)
        PageRef(row.pageNumber.toInt(), options.images, row.pageText, options.overlay, options.blocks, options.searchChecked, options.cropVariant, options.cropItems)
    }

    internal fun success(chain: String, branch: String, rows: List<FlyerMeta>, now: Long,
                         previousBranch: FlyerBranchRefresh? = null) = db.transaction {
        q.unlistFlyers(chain, branch)
        for (m in rows) {
            val row = FlyerRow(chain, branch, m.id, m.name, m.from, m.to, m.region, m.detail, m.token,
                m.count?.toLong(), 1, null, 0, itemsAttemptedAt = null, cover = m.cover)
            q.insertFlyer(row)
            q.updateFlyer(m.name, m.from, m.to, m.region, m.detail, m.token, m.count?.toLong(), m.cover, chain, branch, m.id)
        }
        // A successful list clears the chain's backoff. Diagnostics retain the last real
        // branch error, without reporting the provisional crash receipt as a failure.
        q.setBranchRefresh(FlyerBranchRefresh(chain, branch, now, previousBranch?.failure, previousBranch?.status,
            previousBranch?.contacted ?: 1))
        record(emptyRefresh(chain).copy(lastContact = now, lastAttempt = now, contacted = 1))
    }

    private fun searchText(key: FlyerKey, today: String): SearchText? = db.transactionWithResult {
        val row = flyer(key) ?: return@transactionWithResult null
        if (row.listed == 0L || row.validTo < today) return@transactionWithResult null
        val items = q.cachedItems(key.chain, key.branch, key.source).executeAsOneOrNull()
        val pages = if (row.renewPages == 0L)
            db.watchQueries.matchPages(key.chain, key.branch, key.source).executeAsList() else emptyList()
        SearchText(row.name, items?.takeIf { it.token == row.token }?.itemsJson, pages)
    }

    /** Materialize at most one issue's text at a time; JSON decoding and matching do not hold a DB transaction. */
    fun searchDownloaded(branches: Map<String, String>, text: String, today: String, limit: Int = 60,
                         checkActive: () -> Unit = {}): FlyerSearchResult {
        require(limit >= 0)
        val expression = WatchExpression(text)
        val results = mutableListOf<FlyerSearchHit>()
        var searched = 0
        var total = 0
        var truncated = false
        for ((chain, branch) in branches) for (meta in listed(chain, branch, today)) {
            checkActive()
            val key = FlyerKey(chain, branch, meta.id)
            val content = searchText(key, today) ?: continue
            total++
            var readable = false
            val occurrences = mutableMapOf<String, Int>()
            fun consider(label: String, page: Int?, price: Double?, identity: String) {
                checkActive()
                if (label.none(Char::isLetterOrDigit)) return
                readable = true
                if (truncated || text.isBlank() || !expression.matches(label)) return
                if (results.size == limit) truncated = true
                else {
                    val occurrence = occurrences.getOrElse(identity) { 0 }
                    occurrences[identity] = occurrence + 1
                    results += FlyerSearchHit(key, content.name, searchExcerpt(label, expression), page, price, "$occurrence/$identity")
                }
            }
            if (content.itemsJson != null) {
                val items = try { decodeItems(content.itemsJson) } catch (_: IllegalArgumentException) { emptyList() }
                for (item in items) consider(item.name, item.page, item.price, "item/${item.page}/${item.name}")
            }
            for (page in content.pages) {
                consider(page.pageText, page.pageNumber.toInt(), null, "page/${page.pageNumber}")
            }
            if (readable) searched++
        }
        return FlyerSearchResult(results, searched, total, truncated)
    }

    fun observeDownloadedSearch(branches: Map<String, String>, text: String, today: String): Flow<FlyerSearchResult> {
        if (branches.isEmpty()) return flowOf(FlyerSearchResult(emptyList(), 0, 0, false))
        return callbackFlow {
            // SQLDelight invalidates whole tables. Register before reading the initial snapshot.
            // These queries are listener handles only; their bound values are never executed.
            val tables = listOf(q.allFlyers(), q.cachedItems("", "", ""), q.storedImages())
            val listener = object : Query.Listener {
                override fun queryResultsChanged() { trySend(Unit) }
            }
            tables.forEach { it.addListener(listener) }
            trySend(Unit)
            awaitClose { tables.forEach { it.removeListener(listener) } }
        }.conflate().map {
            val context = currentCoroutineContext()
            searchDownloaded(branches, text, today) { context.ensureActive() }
        }.distinctUntilChanged()
    }

    private fun searchExcerpt(label: String, expression: WatchExpression): String {
        val text = label.trim()
        if (text.length <= 160) return text
        for (start in 0 until text.length step 80) {
            val part = text.substring(start, minOf(start + 160, text.length))
            if (expression.matches(part)) return part.trim()
        }
        // The words of a multiword expression can be farther apart than one excerpt.
        return text.take(160)
    }

    private fun decodeItems(json: String): List<FlyerItem> {
        require(json.length <= ITEM_CACHE_BYTES)
        return Json.decodeFromString(json)
    }

    internal fun cachedItems(k: FlyerKey, token: String?): FlyerActions.Available? =
        q.cachedItems(k.chain, k.branch, k.source).executeAsOneOrNull()?.takeIf { it.token == token }?.let {
            try {
                FlyerActions.Available(decodeItems(it.itemsJson), it.truncated != 0L)
            } catch (_: IllegalArgumentException) {
                q.removeCachedItems(k.chain, k.branch, k.source)
                null
            }
        }

    internal fun recordContact(chain: String, time: Long) = updateState(chain) { prior ->
        // Preserve the implicit deadline when another in-flight image advances lastContact.
        val deadline = prior.retryUntil ?: if (prior.status in setOf(429L, 503L))
            serverRestriction(prior, time).earliest ?: time else null
        prior.copy(lastContact = time, contacted = 1, retryUntil = deadline)
    }

    internal fun markItemsAttempt(k: FlyerKey, time: Long) =
        q.markItemsAttempt(time, k.chain, k.branch, k.source)

    // SQLite primary keys must distinguish a missing token from an empty token.
    private fun tokenKey(token: String?) = token?.let { "1$it" } ?: "0"

    internal fun limitedDay(k: FlyerKey, token: String?, day: String) =
        q.limitedItemDay(k.chain, k.branch, k.source, tokenKey(token), day).executeAsOneOrNull()

    internal fun recordItemLimit(k: FlyerKey, token: String?, day: String) =
        q.recordItemLimit(k.chain, k.branch, k.source, tokenKey(token), day)

    internal fun publishItems(k: FlyerKey, token: String?, time: Long, packed: PackedItems) = db.transactionWithResult {
        val parent = flyer(k) ?: return@transactionWithResult false
        if (parent.token != token) return@transactionWithResult false
        val prior = state(k.chain)
        if (prior.status in setOf(429L, 503L) && serverRestriction(prior, time).allowed)
            record(prior.copy(status = null, failure = null, failures = 0, retryUntil = null))
        q.publishItems(cz.cartkit.shared.model.FlyerItemCache(k.chain, k.branch, k.source, token, time,
            if (packed.actions.truncated) 1L else 0L, packed.json))
        true
    }

    internal fun startPages(k: FlyerKey, now: Long) = q.markPagesAttempt(now, k.chain, k.branch, k.source)
    internal fun updateState(chain: String, edit: (FlyerRefresh) -> FlyerRefresh) = db.transaction {
        record(edit(state(chain)))
    }
    internal fun mediaFailure(key: FlyerKey, error: FlyerResult.Failure, now: Long,
                              image: Boolean = false, missingPages: Boolean = false, reportBranch: Boolean = true) = db.transaction {
        if (missingPages && !error.contacted) {
            // Shorten the provisional 15-minute reservation to five minutes from this failure.
            startPages(key, now + OFFLINE_INTERVAL - CONTACT_INTERVAL)
        }
        val prior = state(key.chain)
        val next = prior.failed(now, error)
        if (reportBranch) recordBranchError(key.branch, next)
        if (image && error.status != 429 && error.status != 503) return@transaction
        // A second in-flight image must not clear a throttle imposed by the first one.
        if (error.status == 429 || error.status == 503 || serverRestriction(prior, now).allowed) {
            val existingBlock = serverRestriction(prior, now).earliest
            record(if (existingBlock == null) next else next.copy(retryUntil = maxOf(existingBlock, next.retryUntil ?: 0L,
                serverRestriction(next, now).earliest ?: 0L)))
        }
    }

    internal fun expiredImage(k: FlyerKey) = db.transaction {
        q.allowPageRenewal(k.chain, k.branch, k.source)
        db.watchQueries.forgetProgress(k.chain, k.branch, k.source, "pages")
    }
    internal fun publishPages(k: FlyerKey, refs: List<PageRef>, files: FlyerImageFiles, stamp: Long? = null) = db.transaction {
        // M5 (09). Make pages indexed outside the viewer available offline in the same commit.
        if (stamp != null) startPages(k, stamp)
        q.finishPageRenewal(k.chain, k.branch, k.source)
        val old = pages(k).associateBy { it.pageNumber }
        q.removePages(k.chain, k.branch, k.source)
        for (ref in refs) {
            val n = ref.number.toLong()
            val prior = old[n]
            fun matches(path: String, options: PageImages) =
                files.storedBase(k.chain, path, options) != null || files.isComposite(k.chain, path, options)
            val keep = prior?.imagePath != null && matches(prior.imagePath, decodePageImages(prior.images)) &&
                matches(prior.imagePath, PageImages(ref.images, ref.overlay))
            val text = ref.text?.let {
                val bytes = it.encodeToByteArray()
                if (bytes.size <= 65_536) it else {
                    var end = 65_536
                    while ((bytes[end].toInt() and 0xc0) == 0x80) end--
                    bytes.decodeToString(endIndex = end)
                }
            }
            q.setFlyerPage(FlyerPageCache(k.chain, k.branch, k.source, n, encodePageImages(ref), text,
                if (keep) prior.imagePath else null, if (keep) prior.byteSize else 0,
                prior?.viewedAt ?: 0, prior?.attemptedAt))
        }
    }

    internal fun forgetImage(path: String) = q.forgetImage(path)

    internal fun setPage(row: FlyerPageCache) = q.setFlyerPage(row)

    /** Caller holds the viewer's cache mutex across image publication and cleanup. Shared files
     * are counted once and protected if any page of the open flyer still references them. */
    internal fun clean(files: FlyerImageFiles, today: String, open: FlyerKey?, preferred: String?,
                       limit: Long = FLYER_CACHE_BYTES) = db.transaction {
        q.expireItemLimits(today)
        val sizes = files.sizes()
        val covers = mutableSetOf<String>()
        for (row in q.allFlyers().executeAsList()) {
            if (row.key() != open && (row.listed == 0L || daysBetween(row.validTo, today) >= 1))
                q.removeFlyer(row.chainId, row.branchId, row.sourceId)
            else if (sizes.isNotEmpty() && row.cover != null && row.validTo >= today) covers += files.path(row.chainId, row.cover)
        }
        val refs = q.storedImages().executeAsList().flatMap { row ->
            val display = requireNotNull(row.imagePath)
            val hd = decodePageImages(row.images, includeText = false).cropUrl()?.let { files.path(row.chainId, it) }?.takeIf { it in sizes }
            listOfNotNull(display, hd).distinct().map { it to row }
        }.groupBy({ it.first }, { it.second })
        for (missing in refs.keys - sizes.keys) q.forgetImage(missing)
        var bytes = sizes.values.sum()
        val byAge = compareBy<String>({ refs[it]?.any { row -> row.chainId == preferred } == true },
            { refs[it]?.maxOfOrNull { row -> row.viewedAt } ?: Long.MIN_VALUE }, { it })
        val retained = refs.keys + covers
        for (path in sizes.keys.sortedWith(compareBy<String> { it in retained }.then(byAge))) {
            if (path in retained && bytes <= limit) break
            if (open != null && refs[path]?.any { it.chainId == open.chain && it.branchId == open.branch && it.sourceId == open.source } == true) continue
            files.remove(path)
            q.forgetImage(path)
            bytes -= sizes.getValue(path)
        }
    }

    internal fun clear(files: FlyerImageFiles) = db.transaction {
        for (row in q.allFlyers().executeAsList()) q.removeFlyer(row.chainId, row.branchId, row.sourceId)
        for (path in files.sizes().keys) files.remove(path)
    }
}
