package cz.cartkit.shared.card

import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.Store
import kotlin.math.pow

/** Store pickers and legacy imports choose a store with a live card, then the lowest UUID. */
internal fun preferredStores(stores: List<Store>, withCard: Set<kotlin.uuid.Uuid>): List<Store> =
    stores.filter { it.deletedAt == null }
        .sortedWith(compareByDescending<Store> { it.id in withCard }.thenBy { it.id })

enum class CardOrder { RECENT, NAME, MANUAL }
enum class TileStyle { AUTO, COLOR, PHOTO, CUSTOM }
data class StoreCard(val card: Card, val store: Store)

expect fun searchKey(text: String): String

fun cardDirectory(rows: List<StoreCard>, query: String, order: CardOrder): List<StoreCard> {
    val needle = searchKey(query.trim())
    val byName = compareBy<StoreCard> { searchKey(it.store.name) }
    val comparison = when (order) {
        CardOrder.NAME -> byName
        CardOrder.RECENT -> compareByDescending<StoreCard> { it.card.favorite }
            .thenByDescending { it.card.lastUsedAt }.then(byName)
        CardOrder.MANUAL -> compareBy<StoreCard> { it.card.position }
    }
    return rows.filter { (card, store) ->
        card.deletedAt == null && store.deletedAt == null &&
            listOf(store.name, card.number, card.customerNumber.orEmpty(), card.note.orEmpty()).any { needle in searchKey(it) }
    }.sortedWith(comparison.thenBy { it.card.id })
}

fun opaqueStoreColor(argb: Long): Long = (argb and 0xffffffL) or 0xff000000L

fun darkInk(argb: Long): Boolean {
    fun linear(shift: Int): Double {
        val channel = ((argb shr shift) and 255) / 255.0
        return if (channel <= 0.04045) channel / 12.92 else ((channel + 0.055) / 1.055).pow(2.4)
    }
    val light = 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    return (light + 0.05) / 0.05 >= 1.05 / (light + 0.05)
}
