package cz.cartkit.shared.watch

import cz.cartkit.shared.DeletionUndo
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.backup.canAdvanceVersion
import cz.cartkit.shared.backup.successorTime
import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.flyer.FlyerCache
import cz.cartkit.shared.flyer.FlyerKey
import cz.cartkit.shared.flyer.decodePageImages
import cz.cartkit.shared.model.*
import app.cash.sqldelight.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlin.time.Clock
import kotlin.uuid.Uuid

data class WatchRead(val read: List<WatchHit>, val remaining: Int)

fun WatchHit.visibleIn(branches: Map<String, String>, today: String) =
    validTo >= today && branches[chainId] == branchId

class WatchTermDeletion internal constructor(val term: WatchTerm, internal val tombstone: WatchTerm)

class PendingWatchNotice internal constructor(val notice: WatchNotice, internal val fresh: List<WatchHit>)

class WatchRepository internal constructor(private val db: NakupyDatabase, private val cache: FlyerCache,
                                           private val clock: Clock) {
    private val q = db.watchQueries
    private fun now() = clock.now().toEpochMilliseconds()

    fun terms(includeDeleted: Boolean = false) =
        (if (includeDeleted) q.allTerms() else q.activeTerms()).executeAsList()

    fun hasEnabledTerm(chain: String) = q.enabledFilters().executeAsList().any {
        it.isEmpty() || chain in it.split(',')
    }

    fun createTerm(text: String, chains: Collection<String> = emptyList()): WatchTerm = db.transactionWithResult {
        val stamp = now()
        val row = WatchTerm(Uuid.random(), stamp, stamp, null, 1, text.trim(), encodeChains(chains), true)
        require(validTerms(terms() + row))
        q.insertTerm(row)
        row
    }

    fun editTerm(id: Uuid, expectedRev: Long? = null, change: (WatchTerm) -> WatchTerm): WatchTerm =
        db.transactionWithResult {
            val current = q.readTerm(id).executeAsOne()
            check(current.deletedAt == null && (expectedRev == null || current.rev == expectedRev))
            val draft = change(current)
            check(draft.rev == current.rev && draft.id == current.id)
            val filter = if (draft.chains.isEmpty()) emptyList() else draft.chains.split(',')
            val row = current.copy(text = draft.text.trim(), chains = encodeChains(filter), enabled = draft.enabled)
            if (row == current) return@transactionWithResult current
            require(validTerms(terms().filter { it.id != id } + row))
            writeSuccessor(row)
            q.readTerm(id).executeAsOne()
        }

    private fun writeSuccessor(row: WatchTerm, deleted: Boolean = false) {
        val stamp = successorTime(row.updatedAt, row.rev, now())
        check(q.updateTerm(text = row.text, chains = row.chains, enabled = row.enabled, stamp = stamp,
            deletedAt = stamp.takeIf { deleted }, id = row.id, rev = row.rev).value == 1L)
        forgetMatches(row.id)
    }

    fun setTermEnabled(id: Uuid, enabled: Boolean, expectedRev: Long? = null) =
        editTerm(id, expectedRev) { it.copy(enabled = enabled) }

    fun deleteTerm(id: Uuid, expectedRev: Long? = null) = db.transaction {
        val row = q.readTerm(id).executeAsOneOrNull() ?: return@transaction
        if (row.deletedAt != null) return@transaction
        check(expectedRev == null || row.rev == expectedRev)
        writeSuccessor(row.copy(text = DELETED_WATCH_TEXT), deleted = true)
    }

    /** Deletes the term. Null means that it can no longer have the successor that undo needs. */
    fun deleteTermForUndo(id: Uuid, expectedRev: Long? = null): WatchTermDeletion? = db.transactionWithResult {
        val row = q.readTerm(id).executeAsOne()
        check(row.deletedAt == null)
        deleteTerm(id, expectedRev)
        val tombstone = q.readTerm(id).executeAsOne()
        if (canAdvanceVersion(tombstone.updatedAt, tombstone.rev, now())) WatchTermDeletion(row, tombstone) else null
    }

    /** The caller runs [matchCache] afterwards. Matches are derived and were removed with the term. */
    fun undoTermDeletion(deletion: WatchTermDeletion): DeletionUndo = db.transactionWithResult {
        val tombstone = deletion.tombstone
        if (q.readTerm(tombstone.id).executeAsOneOrNull() != tombstone) return@transactionWithResult DeletionUndo.CHANGED
        val active = terms()
        if (active.size >= FieldLimits.WATCH_TERMS) return@transactionWithResult DeletionUndo.TERM_LIMIT
        if (!validTerms(active + deletion.term)) return@transactionWithResult DeletionUndo.TERM_EXISTS
        writeSuccessor(deletion.term.copy(updatedAt = tombstone.updatedAt, rev = tombstone.rev))
        DeletionUndo.RESTORED
    }

    private fun forgetMatches(id: Uuid) {
        q.removeHits(id)
        q.removeState(id)
    }

    internal fun replace(rows: List<WatchTerm>) {
        q.clearHits()
        q.clearStates()
        q.clearTerms()
        rows.forEach(q::insertTerm)
    }

    internal fun merge(before: List<WatchTerm>, after: List<WatchTerm>, changed: Set<Uuid>) {
        for (old in before.filter { it.id in changed }) {
            forgetMatches(old.id)
            check(q.removeTermVersion(old.id, old.rev).value == 1L)
        }
        after.filter { it.id in changed }.forEach(q::insertTerm)
    }

    /** All eligible branches, including empty ones, form one consistent baseline. No network I/O. */
    fun matchCache(branches: Map<String, String>) = db.transaction {
        val stamp = now()
        val enabled = terms().filter { it.enabled }
        val baseline = enabled.filter { row ->
            val state = q.termState(row.id).executeAsOneOrNull()
            state?.baselineRev != row.rev || state.baselineUpdatedAt != row.updatedAt
        }.mapTo(mutableSetOf()) { it.id }
        for (id in baseline) q.removeHits(id)
        for ((chain, branch) in branches) {
            val selected = enabled.filter { it.acceptsChain(chain) }
            if (selected.isEmpty()) continue
            for (meta in cache.listed(chain, branch)) {
                val key = FlyerKey(chain, branch, meta.id)
                val items = cache.cachedItems(key, meta.token)?.items
                val currentVersion = cache.flyer(key)?.renewPages == 0L
                val pages = q.matchPages(chain, branch, meta.id) { page, text ->
                    cz.cartkit.shared.flyer.PageRef(page.toInt(), emptyMap(), text)
                }.executeAsList().takeIf { currentVersion }.orEmpty()
                val pagesCurrent = currentVersion && (pages.isNotEmpty() || state(key)?.status == "DONE")
                val pennyPageAvailability = mutableMapOf<Long, Boolean>()
                fun pageAvailable(number: Long?): Boolean {
                    if (!currentVersion || number == null) return false
                    if (chain != "penny") return pagesCurrent
                    return pennyPageAvailability.getOrPut(number) {
                        val page = cache.page(key, number.toInt()) ?: return@getOrPut pagesCurrent
                        val layer = decodePageImages(page.images)
                        layer.overlay == null || layer.searchChecked
                    }
                }
                for (term in selected) {
                    val old = q.flyerHits(term.id, chain, branch, meta.id).executeAsList().associateBy { it.hitKey }
                    val matches = matchFlyer(term, key, meta, items.orEmpty(), pages, stamp, term.id in baseline)
                    val found = matches.mapTo(mutableSetOf()) { it.hitKey }
                    for (hit in matches) {
                        val prior = old[hit.hitKey]
                        val merged = prior?.let { hit.copy(firstSeenAt = it.firstSeenAt, baseline = it.baseline,
                            notifiedAt = it.notifiedAt, seenAt = it.seenAt) } ?: hit
                        if (merged != prior) q.insertHit(merged)
                    }
                    for (stale in old.values) {
                        if (stale.hitKey in found) continue
                        val available = if (stale.source == "ITEM") items != null else pageAvailable(stale.page)
                        if (available)
                            q.removePageHit(term.id, chain, branch, meta.id, stale.hitKey)
                    }
                }
            }
        }
        for (term in enabled.filter { it.id in baseline })
            q.setBaseline(WatchTermState(term.id, term.rev, term.updatedAt))
    }

    fun hits() = q.hits().executeAsList()

    /** The screen also observes publications made outside the watch engine, e.g. in the viewer. */
    fun hitChanges() = callbackFlow<Unit> {
        val queries = listOf(q.hits(), db.shoppingQueries.allBranches(), q.activeTerms())
        val listener = object : Query.Listener {
            override fun queryResultsChanged() { trySend(Unit) }
        }
        queries.forEach { it.addListener(listener) }
        trySend(Unit)
        awaitClose { queries.forEach { it.removeListener(listener) } }
    }.conflate()

    /** Resolve the displayed identity and write its list item in the same DB transaction. */
    fun <T : Any> withCurrentHit(displayed: WatchHit, term: WatchTerm, action: (WatchHit) -> T): T =
        db.transactionWithResult {
            check(q.readTerm(term.id).executeAsOneOrNull() == term)
            val current = hits().single { it.termId == term.id && it.chainId == displayed.chainId &&
                it.branchId == displayed.branchId && it.flyerId == displayed.flyerId &&
                it.hitKey == displayed.hitKey && it.firstSeenAt == displayed.firstSeenAt }
            action(current)
        }

    fun markSeen(branches: Map<String, String>, today: String) = markSeen(branches, today, null).read

    fun markSeen(branches: Map<String, String>, today: String, chain: String?): WatchRead = db.transactionWithResult {
        val unread = hits().filter { it.seenAt == null && it.visibleIn(branches, today) }
        val read = unread.filter { chain == null || it.chainId == chain }
        val stamp = now()
        for (hit in read) q.markSeen(stamp, hit.termId, hit.chainId, hit.branchId, hit.flyerId, hit.hitKey)
        WatchRead(read, unread.size - read.size)
    }

    fun pendingNotice(localHour: Int, branches: Map<String, String>): PendingWatchNotice? {
        val visible = hits().filter { branches[it.chainId] == it.branchId }
        val fresh = visible.filter { !it.baseline && it.notifiedAt == null }
        val notice = watchNotice(fresh.count { it.seenAt == null }.toLong(), visible.count { it.seenAt == null }.toLong(), localHour)
            ?: return null
        return PendingWatchNotice(notice, fresh)
    }

    fun markNotified(snapshot: PendingWatchNotice) = db.transaction {
        val stamp = now()
        for (hit in snapshot.fresh) {
            q.markNotified(stamp, hit.termId, hit.chainId, hit.branchId, hit.flyerId, hit.hitKey, hit.firstSeenAt)
        }
    }

    fun clean(today: String) = db.transaction {
        q.expireHits(today)
        q.expireFlyers(today)
        q.expireBudgets(today)
    }

    internal fun used(chain: String, day: String) = q.budgetUsed(chain, day).executeAsOneOrNull() ?: 0L
    internal fun reserve(chain: String, day: String): Boolean = db.transactionWithResult {
        val used = used(chain, day)
        if (used < WATCH_LIMIT) q.setBudget(WatchBudget(chain, day, used + 1))
        used < WATCH_LIMIT
    }

    internal fun progress(key: FlyerKey, phase: String, url: String) =
        q.savedProgress(key.chain, key.branch, key.source, phase, url).executeAsList()

    // Keep each row well below the Android SQLite cursor window. Publish an entire hop atomically.
    internal fun saveProgress(key: FlyerKey, phase: String, url: String, reply: cz.cartkit.shared.flyer.HttpResult) = db.transaction {
        val chunk = 256 * 1024
        for (part in 0 until maxOf(1, (reply.body.size + chunk - 1) / chunk)) {
            val body = reply.body.copyOfRange(part * chunk, minOf((part + 1) * chunk, reply.body.size))
            q.setProgress(WatchProgress(key.chain, key.branch, key.source, phase, url, part.toLong(),
                reply.status.toLong(), body, reply.location))
        }
    }
    internal fun forgetProgress(key: FlyerKey, phase: String) =
        q.forgetProgress(key.chain, key.branch, key.source, phase)

    internal fun catalogDay(key: FlyerKey) = q.catalogDay(key.chain, key.branch).executeAsOneOrNull()
    internal fun finishCatalog(key: FlyerKey, day: String) = q.setCatalogDay(key.chain, key.branch, day)

    internal fun state(key: FlyerKey) = q.flyerState(key.chain, key.branch, key.source).executeAsOneOrNull()
    internal fun record(row: WatchFlyer) = q.setFlyerState(row)
    fun recordContact(chain: String, stamp: Long) = q.setContact(WatchChain(chain, stamp))
    fun contacts() = q.allContacts().executeAsList()

    /** Diagnostics deliberately projects only chain, date, state and counters. */
    fun diagnostics() = buildString {
        for (row in q.allFlyerStates().executeAsList()) appendLine("${row.chainId} ${row.status} ${row.requests}")
        for (row in q.allBudgets().executeAsList()) appendLine("${row.chainId} ${row.day} ${row.requests}")
        for (chain in cz.cartkit.shared.flyer.IN_APP_FLYER_CHAINS.sorted()) {
            val receipt = cache.state(chain)
            if (receipt.lastAttempt != null) {
                val failure = cz.cartkit.shared.flyer.FailureKind.entries.firstOrNull { it.name == receipt.failure }
                appendLine("$chain ${failure?.name ?: "OK"} contacted=${receipt.contacted != 0L} lastAttempt=${receipt.lastAttempt}")
            }
        }
        for (row in contacts()) appendLine("${row.chainId} ${row.lastBackgroundContactAt}")
    }
}
