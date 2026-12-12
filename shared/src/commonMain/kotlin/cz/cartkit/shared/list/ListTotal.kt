package cz.cartkit.shared.list

import cz.cartkit.shared.model.ListItem

data class ListTotal(
    val totalMinor: Long,
    val cartMinor: Long,
    val priced: Int,
    val missing: Int,
    val expired: Int,
    val approximate: Boolean,
)

/** [today] is the current Prague business day. */
fun listTotal(items: List<ListItem>, today: String): ListTotal {
    var totalMinor = 0L
    var cartMinor = 0L
    var priced = 0
    var missing = 0
    var expired = 0
    var approximate = false
    for (item in items) {
        if (item.deletedAt != null) continue
        val price = item.offerPriceMinor
        if (price == null) {
            missing++
            continue
        }
        val exactAmount = when (item.unit) {
            null, "", "ks", "bal" -> quantityPrice(price, item.quantity)
            else -> null
        }
        if (exactAmount == null) approximate = true
        val amount = exactAmount ?: price
        totalMinor += amount
        if (item.checked) cartMinor += amount
        priced++
        val validTo = item.offerValidTo
        if (validTo != null && offerState(validTo, today) == OfferState.EXPIRED) expired++
    }
    return ListTotal(totalMinor, cartMinor, priced, missing, expired, approximate)
}

private fun quantityPrice(price: Long, quantity: String?): Long? {
    if (quantity == null) return price
    if (!validAmount(quantity, null)) return null
    val whole = quantity.substringBefore('.').toLongOrNull() ?: return null
    val fraction = quantity.substringAfter('.', "")
    if (fraction.isEmpty()) return price * whole
    // Stored quantities have at most three decimal places. Round each line to the nearest haléř.
    val thousandths = fraction.padEnd(3, '0').toLongOrNull() ?: return null
    return price * whole + (price * thousandths + 500) / 1000
}
