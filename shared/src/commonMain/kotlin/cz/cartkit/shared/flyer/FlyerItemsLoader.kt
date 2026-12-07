package cz.cartkit.shared.flyer

import cz.cartkit.shared.ocr.flyerText
import kotlinx.serialization.json.Json
import kotlin.math.roundToLong

enum class ItemsTrigger { USER_FLYER_ACTIONS }

sealed interface FlyerActions {
    data class Available(val items: List<FlyerItem>, val truncated: Boolean) : FlyerActions
    data object AreaOnly : FlyerActions
    data object Unavailable : FlyerActions
}

class FlyerItemsLoader(private val refresher: FlyerRefresher) {
    suspend fun load(flyer: FlyerKey, trigger: ItemsTrigger, allowNetwork: suspend () -> Boolean = { true }): FlyerActions = when (trigger) {
        ItemsTrigger.USER_FLYER_ACTIONS -> if (flyer.chain in PRODUCT_CHAINS) refresher.productActions(flyer, allowNetwork)
            else FlyerActions.AreaOnly
    }
}

fun offerPriceMinor(price: Double?): Long? = price?.takeIf { it in 0.0..99_999.99 }?.let { (it * 100).roundToLong() }

internal const val ITEM_REQUEST_LIMIT = 40
internal const val ITEM_CACHE_BYTES = 512 * 1024
internal data class PackedItems(val json: String, val actions: FlyerActions.Available)

/** Count the actual UTF-8 bytes including array separators and escaped strings. */
internal fun packItems(items: List<FlyerItem>): PackedItems {
    val accepted = mutableListOf<FlyerItem>()
    val json = StringBuilder("[")
    var bytes = 2
    for (raw in items) {
        val item = raw.copy(name = flyerText(raw.name), unit = raw.unit?.let { flyerText(it, 64).ifEmpty { null } },
            price = raw.price?.takeIf { offerPriceMinor(it) != null },
            originalPrice = raw.originalPrice?.takeIf { offerPriceMinor(it) != null })
        val encoded = Json.encodeToString(item)
        val additional = encoded.encodeToByteArray().size + if (accepted.isEmpty()) 0 else 1
        if (additional > ITEM_CACHE_BYTES - bytes) break
        if (accepted.isNotEmpty()) json.append(',')
        json.append(encoded)
        bytes += additional
        accepted += item
    }
    return PackedItems(json.append(']').toString(), FlyerActions.Available(accepted, accepted.size < items.size))
}
