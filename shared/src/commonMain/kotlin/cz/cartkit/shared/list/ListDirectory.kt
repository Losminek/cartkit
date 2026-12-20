package cz.cartkit.shared.list

import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.flyer.RecipeError
import cz.cartkit.shared.flyer.iso
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import kotlin.uuid.Uuid

fun listDate(value: String): String? = try { iso(value) } catch (_: RecipeError) { null }

data class FlyerRef(val flyerId: String?, val page: Long?, val left: Double?, val top: Double?,
                    val right: Double?, val bottom: Double?, val chainId: String? = null, val branchId: String? = null) {
    fun valid(source: ItemSource): Boolean {
        if (flyerId != null && flyerId.isBlank()) return false
        if (flyerId == null && (page != null || source == ItemSource.FLYER_CROP || source == ItemSource.FLYER_ITEM)) return false
        if (page != null && page < 0) return false
        if (left == null && top == null && right == null && bottom == null) return true
        return left != null && top != null && right != null && bottom != null &&
            left in 0.0..1.0 && right in 0.0..1.0 && top in 0.0..1.0 && bottom in 0.0..1.0 &&
            left < right && top < bottom
    }
}

fun ListItem.flyerRef() = FlyerRef(flyerId, flyerPage, cropLeft, cropTop, cropRight, cropBottom, flyerChainId, flyerBranchId)

fun ListItem.withFlyerRef(ref: FlyerRef) = copy(flyerId = ref.flyerId, flyerPage = ref.page,
    cropLeft = ref.left, cropTop = ref.top, cropRight = ref.right, cropBottom = ref.bottom,
    flyerChainId = ref.chainId, flyerBranchId = ref.branchId)

fun detailOrder(items: List<ListItem>) = items.filter { it.deletedAt == null }
    .sortedWith(compareBy(ListItem::checked, ListItem::position, ListItem::id))

data class ListSummary(val list: ShoppingList, val store: Store?, val remaining: Int, val total: Int, val past: Boolean)
data class TemplateResult(val list: ShoppingList, val added: Int, val skipped: Int)
internal data class ItemCounts(val remaining: Int, val total: Int)

fun listOverview(lists: List<ShoppingList>, stores: List<Store>, items: List<ListItem>, today: String): List<ListSummary> {
    val counts = items.filter { it.deletedAt == null }.groupBy { it.listId }.mapValues { (_, rows) ->
        ItemCounts(rows.count { !it.checked }, rows.size)
    }
    return listOverview(lists, stores, counts, today)
}

internal fun listOverview(lists: List<ShoppingList>, stores: List<Store>, counts: Map<Uuid, ItemCounts>, today: String,
                          includeTemplates: Boolean = false): List<ListSummary> {
    require(listDate(today) != null)
    val byStore = stores.associateBy { it.id }
    val summaries = lists.filter { it.deletedAt == null && (includeTemplates || !it.template) }.map { list ->
        val count = counts[list.id]
        ListSummary(list, byStore[list.storeId], count?.remaining ?: 0, count?.total ?: 0,
            list.date?.let { it < today } == true)
    }
    return summaries.sortedWith(compareBy<ListSummary> { it.list.archived }.thenBy {
        when (it.list.kind) {
            ListKind.DAY -> if (it.past) 3 else 0
            ListKind.STORE -> 1
            ListKind.FREE -> 2
        }
    }.thenBy { it.list.date }.thenBy { it.store?.let { store -> searchKey(store.name) } }
        .thenByDescending { if (it.list.kind == ListKind.FREE) it.list.createdAt else 0L }.thenBy { it.list.id })
}

const val HISTORY_LIMIT = 2000
data class Suggestion(val text: String, val category: String?)

fun itemNameKey(text: String) = searchKey(cleanValue(text))

data class ItemAddition(val listId: Uuid, val listName: String, val duplicate: Boolean)
data class AddedItem(val item: ListItem, val addition: ItemAddition)
class DuplicateListItem : IllegalStateException()

sealed interface ArchiveChoice {
    data object Ask : ArchiveChoice
    data object Keep : ArchiveChoice
    data class Move(val id: Uuid) : ArchiveChoice
    data class Create(val name: String) : ArchiveChoice
}

fun suggestions(history: List<ListItem>, current: List<ListItem>, input: String,
                storeHistory: List<ListItem> = emptyList()): List<Suggestion> {
    val exclude = current.filter { it.deletedAt == null && !it.checked }.mapTo(mutableSetOf()) { searchKey(it.text) }
    val prefix = searchKey(input.trim())
    fun ranked(rows: List<ListItem>): List<Suggestion> {
        val groups = rows.sortedWith(compareByDescending<ListItem> { it.updatedAt }.thenBy { it.id })
            .take(HISTORY_LIMIT).groupBy { searchKey(it.text) }
        return groups.entries.filter { (key, _) ->
            key !in exclude && (prefix.isEmpty() || wordStart.findAll(key).any { key.startsWith(prefix, it.range.first) })
        }.sortedWith(compareByDescending<Map.Entry<String, List<ListItem>>> { it.value.size }
            .thenByDescending { it.value.first().updatedAt }.thenBy { it.key })
            .take(8).map { (_, rows) -> Suggestion(rows.first().text, rows.first().category) }
    }
    return (ranked(storeHistory) + ranked(history)).distinctBy { searchKey(it.text) }.take(8)
}

private val wordStart = Regex("""[\p{L}\p{N}]+""")

data class RetentionPlan(val items: List<Uuid>, val lists: List<Uuid>)

/** Dry plan only. A parent stays until all its child rows also qualify. */
fun planTombstoneRetention(snapshot: DataSnapshot, now: Long, retentionMillis: Long): RetentionPlan {
    require(retentionMillis >= 0)
    if (now < Long.MIN_VALUE + retentionMillis) return RetentionPlan(emptyList(), emptyList())
    val cutoff = now - retentionMillis
    val items = snapshot.items.filter { it.deletedAt?.let { time -> time <= cutoff } == true }
    val itemIds = items.mapTo(mutableSetOf()) { it.id }
    val retainedParents = snapshot.items.filter { it.id !in itemIds }.mapTo(mutableSetOf()) { it.listId }
    return RetentionPlan(items.map { it.id }, snapshot.lists.filter {
        it.id !in retainedParents && it.deletedAt?.let { time -> time <= cutoff } == true
    }.map { it.id })
}
