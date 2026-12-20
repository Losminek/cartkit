package cz.cartkit.shared.list

import cz.cartkit.shared.db.NakupyDatabase
import cz.cartkit.shared.model.AisleCheck
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import kotlin.uuid.Uuid

// Real item IDs are UUIDs. One empty ID per list keeps its last undo as activity only.
private const val UNDO_ACTIVITY = ""

/** All calls run inside the owning repository transaction. */
internal class AisleLearning(private val db: NakupyDatabase, private val onTripFinished: () -> Unit) {
    private val q = db.aisleQueries

    private fun branchScope(list: ShoppingList, chain: String?): String? =
        if (chain == null || list.branchId == null) null else "$chain/${list.branchId}"

    fun checked(list: ShoppingList, item: ListItem, checked: Boolean, chain: String?, now: Long) {
        val scope = list.storeId?.toString() ?: return
        val listKey = list.id.toString()
        val last = q.lastStoreCheck(scope).executeAsOneOrNull()
        val active = last != null && !aisleSessionEnded(last, now)
        if (!checked) {
            if (forgetItem(list.id, item.id).value > 0 && active) {
                q.recordCheck(listKey, UNDO_ACTIVITY, scope, null, "", null, null, now)
            }
            return
        }
        if (last != null && !active) finishStore(scope)
        val keys = aisleKeys(item.text, item.category)
        q.recordCheck(listKey, item.id.toString(), scope, branchScope(list, chain),
            keys.name, keys.head, keys.category, now)
    }

    fun forgetItem(list: Uuid, item: Uuid) = q.forgetCheck(list.toString(), item.toString())

    fun finishExpired(now: Long) {
        for (row in q.pendingStores().executeAsList()) {
            if (aisleSessionEnded(row.lastAt, now)) finishStore(row.scope)
        }
    }

    fun finishBeforeReassignment(listId: String) {
        q.storesForList(listId).executeAsList().forEach(::finishStore)
    }

    fun finishIfLastList(listId: String) {
        q.storesEndingWithList(listId).executeAsList().forEach(::finishStore)
    }

    private fun finishStore(store: String) = db.transaction {
        val checks = q.storeChecks(store).executeAsList()
        learn(store, checks)
        val byBranch = checks.groupBy { it.branchScope }
        val undos = byBranch[null].orEmpty().filter { it.itemId == UNDO_ACTIVITY }
        for ((branch, rows) in byBranch) {
            if (branch != null) learn(branch, if (undos.isEmpty()) rows else (rows + undos).sortedBy { it.checkedAt })
        }
        q.forgetStoreChecks(store)
        afterCommit(onTripFinished)
    }

    private fun learn(scope: String, checks: List<AisleCheck>) {
        // Old pending rows and visits to different branches may span more than one trip.
        var start = 0
        for (end in 1..checks.size) {
            if (end < checks.size && !aisleSessionEnded(checks[end - 1].checkedAt, checks[end].checkedAt)) continue
            val rows = checks.subList(start, end)
            start = end
            val observations = rows.filter { it.itemId != UNDO_ACTIVITY }.map {
                AisleObservation(it.checkedAt, AisleKeys(it.nameKey, it.headKey, it.categoryKey))
            }
            val ranks = sessionRanks(observations) ?: continue
            val last = observations.last().at
            val previous = q.ranks(scope).executeAsList().associateBy { it.key }
            // Eviction follows observation order even after the device clock moves backwards.
            val newest = previous.values.maxOfOrNull { it.seenAt }
            val seenAt = if (newest == null || last > newest) last else newest.coerceAtMost(Long.MAX_VALUE - 1) + 1
            for ((key, value) in ranks) {
                val rank = learnRank(previous[key]?.let { LearnedRank(it.rank, it.samples) }, value)
                q.saveRank(scope, key, rank.rank, rank.samples, seenAt)
            }
            q.trimRanks(scope)
            // Archiving one list can close the first part of a visit before the next list is checked.
            val learned = q.learnedScope(scope).executeAsOneOrNull()
            val sessions = when {
                learned == null -> 1L
                aisleSessionEnded(learned.lastAt, rows.first().checkedAt) -> learned.sessions + 1
                else -> learned.sessions
            }
            q.saveScope(scope, sessions, rows.last().checkedAt)
        }
    }

    private fun sessions(scope: String) = q.learnedScope(scope).executeAsOneOrNull()?.sessions ?: 0L

    fun hasPending(store: Uuid) = q.lastStoreCheck(store.toString()).executeAsOneOrNull() != null

    fun order(list: ShoppingList, chain: String?): AisleOrder {
        val store = list.storeId?.toString() ?: return AisleOrder(0, emptyMap())
        val scope = branchScope(list, chain)?.takeIf { sessions(it) >= 2 } ?: store
        val count = sessions(scope)
        val ranks = if (count >= 2) q.ranks(scope).executeAsList().associate { it.key to it.rank } else emptyMap()
        return AisleOrder(count, ranks)
    }

    fun reset(store: Store, includeBranches: Boolean) {
        val id = store.id.toString()
        q.forgetStoreChecks(id)
        forgetScope(id)
        if (includeBranches && store.chainId != null) {
            val prefix = "${store.chainId}/"
            q.scopeNames().executeAsList().filter { it.startsWith(prefix) }.forEach(::forgetScope)
        }
    }

    private fun forgetScope(scope: String) {
        q.forgetRanks(scope)
        q.forgetScope(scope)
    }

    fun discardPending() = q.clearChecks()

    fun resetAll() {
        discardPending()
        q.clearRanks()
        q.clearScopes()
    }
}
