package cz.cartkit.shared.backup

import cz.cartkit.shared.chain.chainsByName
import cz.cartkit.shared.chain.normalizedChainName
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.storeId
import cz.cartkit.shared.flyer.validStoreLabel
import cz.cartkit.shared.watch.DELETED_WATCH_TEXT
import cz.cartkit.shared.watch.validWatchFilter
import cz.cartkit.shared.watch.expressionKey
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.list.PHOTO_GRACE_MS
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.TileStyle
import cz.cartkit.shared.list.cleanValue
import cz.cartkit.shared.list.flyerRef
import cz.cartkit.shared.list.listDate
import cz.cartkit.shared.list.validAmount
import cz.cartkit.shared.model.*
import cz.cartkit.shared.reminder.ReminderRules
import kotlin.time.Clock
import kotlin.uuid.Uuid

enum class ImportIssue { FORMAT, VERSION, LIMIT, ENCRYPTED, PATH, IMAGE, PHOTO_METADATA, HASH, SYNC_RANGE, WATCH_TERM_LIMIT, RELATION, STALE, STORAGE }
open class ImportFailure(val issue: ImportIssue) : Exception(issue.name)
enum class ExportIssue { ENTRY_COUNT, PHOTO_SIZE, ARCHIVE_SIZE, DATA_SIZE, ENTITY_COUNT, MISSING_ITEM_PHOTO }
class ExportFailure(val reason: ExportIssue) :
    ImportFailure(if (reason == ExportIssue.MISSING_ITEM_PHOTO) ImportIssue.STORAGE else ImportIssue.LIMIT)
internal fun verify(ok: Boolean, issue: ImportIssue = ImportIssue.FORMAT) {
    if (!ok) throw ImportFailure(issue)
}

internal const val MAX_REV = 1L shl 53
internal const val MAX_POSITION = 1L shl 31
internal fun latestSyncTime(now: Long): Long {
    val year = 365L * 24 * 60 * 60 * 1000
    return now.coerceAtMost(Long.MAX_VALUE - year) + year
}

internal fun canAdvanceVersion(updatedAt: Long, rev: Long, now: Long) =
    rev in 1 until MAX_REV && updatedAt < latestSyncTime(now)

internal fun successorTime(updatedAt: Long, rev: Long, now: Long): Long {
    verify(canAdvanceVersion(updatedAt, rev, now), ImportIssue.SYNC_RANGE)
    return maxOf(updatedAt + 1, now)
}

object ImportLimits {
    const val MIB = 1024 * 1024
    const val INPUT = 100L * MIB
    const val ENTRIES = 2000
    const val ENTRY = 10 * MIB
    const val TOTAL = 150L * MIB
    const val RATIO = 100L
    const val TEXT = 5 * MIB
    const val DEPTH = 32
    const val ENTITIES = 5000
    const val ITEMS = 20_000
    const val PIXELS = 40_000_000L
    const val NAME = 200
}

data class DataSnapshot(val stores: List<Store> = emptyList(), val cards: List<Card> = emptyList(),
    val lists: List<ShoppingList> = emptyList(), val items: List<ListItem> = emptyList(),
    val chainBranches: List<ChainBranch> = emptyList(),
    // M7 (11)
    val reminders: List<Reminder> = emptyList(),
    // M5 (09)
    val watchTerms: List<WatchTerm> = emptyList()) {
    internal fun countsFit() = stores.size <= ImportLimits.ENTITIES && cards.size <= ImportLimits.ENTITIES &&
        lists.size <= ImportLimits.ENTITIES && items.size <= ImportLimits.ITEMS && chainBranches.size <= ImportLimits.ENTITIES &&
        reminders.size <= ImportLimits.ENTITIES && watchTerms.size <= ImportLimits.ENTITIES

    fun validate(now: Long = Clock.System.now().toEpochMilliseconds()) {
        verify(countsFit(), ImportIssue.LIMIT)
        val storeIds = stores.associateBy { it.id }
        val listIds = lists.associateBy { it.id }
        verify(storeIds.size == stores.size && listIds.size == lists.size &&
            cards.distinctBy { it.id }.size == cards.size && items.distinctBy { it.id }.size == items.size)
        val latest = latestSyncTime(now)
        fun sync(rev: Long, updated: Long) =
            verify(rev in 1..MAX_REV && updated <= latest, ImportIssue.SYNC_RANGE)
        verify(chainBranches.distinctBy { it.id }.size == chainBranches.size)
        val activeChains = mutableSetOf<String>()
        for (b in chainBranches) {
            sync(b.rev, b.updatedAt)
            verify(ChainCatalog.entries.any { it.id == b.chainId } && storeId.matches(b.branchId) && validStoreLabel(b.branchName))
            verify(b.deletedAt != null || activeChains.add(b.chainId))
        }
        for (s in stores) {
            verify(FieldLimits.accepts(s), ImportIssue.LIMIT)
            sync(s.rev, s.updatedAt)
            verify(s.position in -MAX_POSITION..MAX_POSITION, ImportIssue.LIMIT)
            // M7 (11)
            verify(s.colorArgb in 0..0xffffffffL && FieldLimits.validCoordinates(s))
        }
        fun reference(id: Uuid, active: Boolean) {
            val store = storeIds[id]
            verify(store != null && (!active || store.deletedAt == null), ImportIssue.RELATION)
        }
        // M7 (11)
        verify(reminders.distinctBy { it.id }.size == reminders.size)
        for (row in reminders) {
            sync(row.rev, row.updatedAt)
            verify(ReminderRules.valid(row.days, row.minuteOfDay))
            reference(row.storeId, row.deletedAt == null)
        }
        // M5 (09)
        verify(cz.cartkit.shared.watch.validTerms(watchTerms))
        verify(watchTerms.distinctBy { it.id }.size == watchTerms.size)
        for (row in watchTerms) {
            sync(row.rev, row.updatedAt)
            verify(validWatchFilter(row.chains))
        }
        for (c in cards) {
            verify(FieldLimits.accepts(c), ImportIssue.LIMIT)
            sync(c.rev, c.updatedAt)
            verify(c.position in -MAX_POSITION..MAX_POSITION, ImportIssue.LIMIT)
            reference(c.storeId, c.deletedAt == null)
            verify(BarcodeFormat.entries.any { it.name == c.barcodeFormat } && TileStyle.entries.any { it.name == c.tileStyle })
        }
        for (l in lists) {
            verify(FieldLimits.accepts(l), ImportIssue.LIMIT)
            sync(l.rev, l.updatedAt)
            l.date?.let { verify(listDate(it) != null) }
            verify((l.kind == ListKind.STORE) == (l.storeId != null) && (l.kind == ListKind.DAY) == (l.date != null))
            l.storeId?.let { reference(it, l.deletedAt == null) }
        }
        for (i in items) {
            verify(FieldLimits.accepts(i), ImportIssue.LIMIT)
            sync(i.rev, i.updatedAt)
            verify(i.position in -MAX_POSITION..MAX_POSITION, ImportIssue.LIMIT)
            verify((cleanValue(i.text).isNotBlank() || (i.deletedAt != null && i.text.isEmpty())) && validAmount(i.quantity, i.unit) && i.flyerRef().valid(i.source))
            val parent = listIds[i.listId]
            verify(parent != null && (i.deletedAt != null || parent.deletedAt == null), ImportIssue.RELATION)
            verify(listOf(i.photoPath, i.thumbnailPath, i.photoSha256, i.photoSource).count { it != null } in setOf(0, 4))
        }
    }
}

data class Changes(val added: Int, val changed: Int, val deleted: Int)
// M7 (11)
enum class ConflictKind { STORE_IN_USE, ITEM_OF_DELETED_LIST, DUPLICATE_WATCH_TERM }
data class RestoreConflict(val id: Uuid, val kind: ConflictKind)
data class RestorePlan(val before: DataSnapshot, val after: DataSnapshot, val sections: List<Changes>,
    val conflicts: List<RestoreConflict>)

internal fun Card.sameContentAs(other: Card) =
    if (lastUsedAt == other.lastUsedAt) this == other else this == other.copy(lastUsedAt = lastUsedAt)

private fun <T> winners(local: List<T>, remote: List<T>, id: (T) -> Uuid, order: Comparator<T>,
                        merge: (T, T) -> T = { winner, _ -> winner }): List<T> {
    val result = local.associateByTo(linkedMapOf(), id)
    for (row in remote) {
        val key = id(row)
        val prior = result[key]
        result[key] = when {
            prior == null -> row
            order.compare(row, prior) > 0 -> merge(row, prior)
            else -> merge(prior, row)
        }
    }
    return result.values.toList()
}

/** Apply the same retention to restore winners and to the snapshot written to a backup. */
internal fun DataSnapshot.redactTombstones(now: Long) = copy(
    stores = stores.map { if (it.deletedAt == null) it else it.copy(createdAt = 0, name = "", chainId = null, colorArgb = 0,
        position = 0, favorite = false, latitude = null, longitude = null) },
    cards = cards.map { if (it.deletedAt == null) it else it.copy(createdAt = 0, number = "", barcodeValue = "", barcodeFormat = "NONE",
        customerNumber = null, note = null, frontPhotoPath = null, backPhotoPath = null, customImagePath = null, lastUsedAt = null,
        validUntil = null, favorite = false, position = 0, barcodeEncoding = null, tileStyle = "AUTO") },
    lists = lists.map { if (it.deletedAt == null) it else it.copy(createdAt = 0, name = "", kind = ListKind.FREE, storeId = null,
        date = null, archived = false, branchId = null, template = false, budgetMinor = null) },
    watchTerms = watchTerms.map { if (it.deletedAt == null) it else it.copy(text = DELETED_WATCH_TEXT) },
    items = items.map {
        val deleted = it.deletedAt ?: return@map it
        if (deleted > now) it.copy(deletedAt = now)
        else if (now < Long.MIN_VALUE + PHOTO_GRACE_MS || deleted > now - PHOTO_GRACE_MS) it
        else it.copy(createdAt = 0, text = "", quantity = null, unit = null, category = null, note = null, checked = false,
            position = 0, source = ItemSource.MANUAL, flyerId = null, flyerPage = null, cropLeft = null, cropTop = null,
            cropRight = null, cropBottom = null, photoPath = null, thumbnailPath = null, photoSha256 = null,
            photoSource = null, flyerChainId = null, flyerBranchId = null, offerPriceMinor = null, offerValidTo = null)
    },
)

// A repeat import must derive the same successor from the same store revision.
internal fun Store.identifyChain(chainId: String, now: Long): Store? = when {
    rev < MAX_REV -> copy(chainId = chainId, rev = rev + 1)
    updatedAt < latestSyncTime(now) -> copy(chainId = chainId, updatedAt = updatedAt + 1)
    else -> null
}

fun planRestore(local: DataSnapshot, remote: DataSnapshot, replace: Boolean, now: Long): RestorePlan {
    remote.validate(now)
    val conflicts = mutableListOf<RestoreConflict>()
    val merged = if (replace) remote else {
        val storeOrder = compareBy<Store>({ it.updatedAt }, { it.rev })
        val cards = winners(local.cards, remote.cards, Card::id, compareBy({ it.updatedAt }, { it.rev })) { winner, other ->
            if (winner.deletedAt == null && other.deletedAt == null && compareValues(other.lastUsedAt, winner.lastUsedAt) > 0)
                winner.copy(lastUsedAt = other.lastUsedAt)
            else winner
        }
        val lists = winners(local.lists, remote.lists, ShoppingList::id, compareBy({ it.updatedAt }, { it.rev }))
        val reminders = winners(local.reminders, remote.reminders, Reminder::id, compareBy({ it.updatedAt }, { it.rev }))
        val required = cards.filter { it.deletedAt == null }.map { it.storeId }.toSet() +
            lists.filter { it.deletedAt == null }.mapNotNull { it.storeId } +
            reminders.filter { it.deletedAt == null }.map { it.storeId }
        val versions = (local.stores + remote.stores).groupBy { it.id }
        // A tied deletion of a required store goes through the same conflict repair in either direction.
        val deletionOnTie = storeOrder.thenBy { it.id in required && it.deletedAt != null }
        val stores = winners(local.stores, remote.stores, Store::id, deletionOnTie).map { store ->
            if (store.deletedAt == null || store.id !in required) store else {
                val both = versions.getValue(store.id)
                val active = both.filter { it.deletedAt == null }.maxWithOrNull(storeOrder)
                    ?: throw ImportFailure(ImportIssue.RELATION)
                conflicts += RestoreConflict(store.id, ConflictKind.STORE_IN_USE)
                val lastTime = both.maxOf { it.updatedAt }
                val lastRev = both.maxOf { it.rev }
                // Imported tombstones may already be at MAX_REV. The timestamp is the primary version key.
                // A repaired store can tie the tombstone at both limits. Reimport keeps that version
                // even if the clock now permits a later timestamp.
                if (active.rev == MAX_REV && storeOrder.compare(active, store) == 0) return@map active
                val time = if (lastTime < latestSyncTime(now)) maxOf(lastTime + 1, now) else lastTime
                active.copy(updatedAt = time, rev = minOf(lastRev + 1, MAX_REV))
            }
        }
        val deletedLists = lists.filter { it.deletedAt != null }.map { it.id }.toSet()
        val items = winners(local.items, remote.items, ListItem::id, compareBy({ it.updatedAt }, { it.rev })).map {
            if (it.listId in deletedLists && it.deletedAt == null) {
                val time = successorTime(it.updatedAt, it.rev, now)
                conflicts += RestoreConflict(it.id, ConflictKind.ITEM_OF_DELETED_LIST)
                it.copy(deletedAt = now, updatedAt = time, rev = it.rev + 1)
            } else it
        }
        val order = compareBy<ChainBranch>({ it.updatedAt }, { it.rev }, { it.id.toString() })
        val branches = winners(local.chainBranches, remote.chainBranches, ChainBranch::id, order)
        val selected = branches.filter { it.deletedAt == null }.groupBy { it.chainId }
            .mapValues { (_, rows) -> rows.maxWith(order).id }
        val termOrder = compareBy<WatchTerm>({ it.updatedAt }, { it.rev }, { it.id.toString() })
        val terms = winners(local.watchTerms, remote.watchTerms, WatchTerm::id, termOrder)
        val activeTerms = terms.filter { it.deletedAt == null }.groupBy { it.expressionKey() }
            .mapValues { (_, rows) -> rows.maxWith(termOrder).id }
        verify(activeTerms.size <= FieldLimits.WATCH_TERMS, ImportIssue.WATCH_TERM_LIMIT)
        val resolvedTerms = terms.map { row ->
            if (row.deletedAt != null || activeTerms[row.expressionKey()] == row.id) row else {
                val time = successorTime(row.updatedAt, row.rev, now)
                conflicts += RestoreConflict(row.id, ConflictKind.DUPLICATE_WATCH_TERM)
                row.copy(deletedAt = time, updatedAt = time, rev = row.rev + 1)
            }
        }
        DataSnapshot(stores, cards, lists, items, branches.map { row ->
            if (row.deletedAt != null || selected[row.chainId] == row.id) row
            else {
                val time = successorTime(row.updatedAt, row.rev, now)
                row.copy(deletedAt = time, updatedAt = time, rev = row.rev + 1)
            }
        }, reminders, resolvedTerms)
    }
    val incomingStores = remote.stores.associateBy { it.id }
    val identified = merged.stores.map { store ->
        if (store.chainId != null || store.deletedAt != null || store != incomingStores[store.id]) return@map store
        val chain = chainsByName[normalizedChainName(store.name)] ?: return@map store
        store.identifyChain(chain.id, now) ?: store
    }
    val after = merged.copy(stores = identified).redactTombstones(now)
    after.validate(now)
    fun <T> changes(before: List<T>, end: List<T>, id: (T) -> Uuid, deleted: (T) -> Long?,
                    sameContent: (T, T) -> Boolean = { a, b -> a == b }): Changes {
        val left = before.associateBy(id)
        val right = end.associateBy(id)
        val removed = before.count { id(it) !in right || (deleted(it) == null && right[id(it)]?.let(deleted) != null) }
        return Changes(end.count { id(it) !in left }, end.count { row ->
            left[id(row)]?.let { !sameContent(row, it) && (deleted(row) == null || deleted(it) != null) } == true
        }, removed)
    }
    return RestorePlan(local, after, listOf(changes(local.stores, after.stores, Store::id, Store::deletedAt),
        changes(local.cards, after.cards, Card::id, Card::deletedAt, Card::sameContentAs),
        changes(local.lists, after.lists, ShoppingList::id, ShoppingList::deletedAt),
        changes(local.items, after.items, ListItem::id, ListItem::deletedAt),
        // M7 (11)
        changes(local.reminders, after.reminders, Reminder::id, Reminder::deletedAt),
        // M5 (09)
        changes(local.watchTerms, after.watchTerms, WatchTerm::id, WatchTerm::deletedAt),
        changes(local.chainBranches, after.chainBranches, ChainBranch::id, ChainBranch::deletedAt)), conflicts)
}
