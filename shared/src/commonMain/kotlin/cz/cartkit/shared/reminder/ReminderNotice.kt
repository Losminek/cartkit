package cz.cartkit.shared.reminder

import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.model.Store
import kotlin.uuid.Uuid

data class ReminderTargets(val store: Store, val lists: List<ShoppingList>, val counts: Map<Uuid, Long>, val cards: List<Card>)
data class ReminderNotice(val listId: Uuid?, val remaining: Long, val cardId: Uuid?)

fun reminderNotice(store: Store, lists: List<ShoppingList>, counts: Map<Uuid, Long>, cards: List<Card>): ReminderNotice? {
    if (store.deletedAt != null) return null
    val pending = lists.filter {
        it.storeId == store.id && it.kind == ListKind.STORE && it.deletedAt == null && !it.archived &&
            counts.getOrElse(it.id) { 0L } > 0
    }
    if (pending.isEmpty()) return null
    val card = preferredCard(store, cards)
    return ReminderNotice(pending.singleOrNull()?.id, pending.sumOf { counts.getValue(it.id) }, card?.id)
}

internal fun preferredCard(store: Store, cards: List<Card>) = cards.asSequence()
    .filter { it.storeId == store.id && it.deletedAt == null }
    .minWithOrNull(compareByDescending<Card> { it.lastUsedAt }.thenBy { it.position }.thenBy { it.id })
