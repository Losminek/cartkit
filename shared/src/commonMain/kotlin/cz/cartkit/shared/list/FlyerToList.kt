package cz.cartkit.shared.list

import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.flyer.FlyerKey
import cz.cartkit.shared.flyer.IN_APP_FLYER_CHAINS
import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.flyer.businessDay
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.ocr.flyerText
import kotlin.uuid.Uuid

enum class OfferState { VALID, EXPIRED }

fun offerState(validTo: String, today: String) =
    if (businessDay(today) > businessDay(validTo)) OfferState.EXPIRED else OfferState.VALID

data class FlyerListDraft(val key: FlyerKey, val source: ItemSource, val page: Int?, val area: NormRect?,
                         val name: String, val priceMinor: Long?, val validTo: String,
                         val productPageMissing: Boolean = false, val quantity: String? = null)

interface FlyerItemPhoto {
    fun publish(owner: Uuid): ItemPhoto
    fun discard(owner: Uuid, photo: ItemPhoto)
    fun releasePrepared()
}

fun defaultFlyerTarget(lists: List<ShoppingList>, stores: Set<Uuid>, branch: String?,
                       legacyLists: Set<Uuid> = emptySet()): ShoppingList? {
    return lists.filter { !it.archived && it.deletedAt == null && it.kind == ListKind.STORE && it.storeId in stores }
        .maxWithOrNull(compareBy<ShoppingList> {
            when {
                branch == null -> 0
                it.branchId == branch -> 2
                it.branchId == null && it.id in legacyLists -> 1
                else -> 0
            }
        }.thenBy { it.updatedAt }.thenBy { it.id })
}

class FlyerToList(private val repo: ShoppingRepository) {
    fun defaultList(chain: String): ShoppingList? {
        val branch = repo.branch(chain)?.branchId
        val legacyLists = branch?.let { repo.listsWithBranchItems(chain, it) }.orEmpty()
        val stores = repo.stores().filter { it.chainId == chain }.map { it.id }.toSet()
        return defaultFlyerTarget(repo.shoppingLists(), stores, branch, legacyLists)
    }

    /** Null target is the explicit New list choice. Products without a cached image can retain their page reference. */
    fun add(target: Uuid?, draft: FlyerListDraft, chainName: String, fallbackName: String,
            photo: FlyerItemPhoto? = null): ListItem {
        var published: Pair<Uuid, ItemPhoto>? = null
        try {
            require(draft.key.chain in IN_APP_FLYER_CHAINS)
            // M5 (09)
            val product = draft.source == ItemSource.FLYER_ITEM || draft.source == ItemSource.WATCHLIST
            require(product || draft.source == ItemSource.FLYER_CROP)
            require(draft.source != ItemSource.FLYER_CROP || (draft.area != null && photo != null))
            require(draft.page == null || draft.page >= 1)
            require(!draft.productPageMissing || (product && draft.page != null && photo == null))
            require(draft.area == null || (draft.page != null && (photo != null || draft.productPageMissing)))
            val name = flyerText(draft.name).ifEmpty { flyerText(fallbackName) }
            val area = draft.area
            val ref = FlyerRef(draft.key.source, draft.page?.toLong(), area?.left, area?.top,
                area?.let { it.left + it.width }, area?.let { it.top + it.height }, draft.key.chain, draft.key.branch)
            return repo.listTransaction {
                val listId = target ?: newList(draft.key.chain, chainName).id
                repo.createListItem(listId, name, draft.source) { row ->
                    val attachment = photo?.publish(row.id)?.also {
                        published = row.id to it
                        require(it.source == PhotoSource.FLYER)
                    }
                    row.withFlyerRef(ref).withPhoto(attachment).copy(offerPriceMinor = draft.priceMinor,
                        offerValidTo = draft.validTo, quantity = draft.quantity)
                }
            }
        } catch (failure: Exception) {
            published?.let { (id, attachment) -> photo?.discard(id, attachment) }
            throw failure
        } finally {
            photo?.releasePrepared()
        }
    }

    private fun newList(chain: String, name: String): ShoppingList {
        val store = repo.selectableStores().firstOrNull { it.chainId == chain } ?: return repo.createShoppingList(name)
        return repo.createShoppingList(store.name, ListKind.STORE, storeId = store.id)
    }
}
