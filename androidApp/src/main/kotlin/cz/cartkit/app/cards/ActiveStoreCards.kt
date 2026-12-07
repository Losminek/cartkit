package cz.cartkit.app.cards

import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.card.StoreCard

/** Callers hold the storage lock so both reads describe the same set of active cards. */
internal fun ShoppingRepository.activeStoreCards(): List<StoreCard> {
    val stores = stores().associateBy { it.id }
    return cards().map { StoreCard(it, stores.getValue(it.storeId)) }
}
