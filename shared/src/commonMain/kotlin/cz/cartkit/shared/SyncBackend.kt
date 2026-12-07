package cz.cartkit.shared

import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ChainBranch
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import cz.cartkit.shared.model.Reminder

data class ChangeSet(
    val stores: List<Store>,
    val cards: List<Card>,
    val shoppingLists: List<ShoppingList>,
    val items: List<ListItem>,
    // M7 (11)
    val reminders: List<Reminder> = emptyList(),
    // M5 (09)
    val watchTerms: List<cz.cartkit.shared.model.WatchTerm> = emptyList(),
    val chainBranches: List<ChainBranch> = emptyList(),
)

/** D7 reserves the contract. Batches can contain tombstones. */
interface SyncBackend {
    suspend fun pull(since: Long): ChangeSet
    suspend fun push(changes: ChangeSet)
}
