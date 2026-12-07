package cz.cartkit.shared.watch

import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.model.WatchTerm

val WATCH_PAGE_CHAINS = setOf("lidl", "kaufland", "billa", "rossmann", "penny")

internal fun matchFlyer(term: WatchTerm, key: FlyerKey, meta: FlyerMeta, items: List<FlyerItem>,
                        pages: List<PageRef>, now: Long, baseline: Boolean): List<WatchHit> {
    if (!term.acceptsChain(key.chain)) return emptyList()
    val expression = WatchExpression(term.text)
    val result = linkedMapOf<String, WatchHit>()
    val itemPages = mutableSetOf<Int>()
    if (key.chain in PRODUCT_CHAINS) for (item in items) {
        if (!expression.matches(item.name)) continue
        val id = "i:" + normalize(item.name) + "|" + (item.page?.toString() ?: "")
        val area = item.area
        result.getOrPut(id) {
            WatchHit(term.id, key.chain, key.branch, key.source, id, "ITEM", item.page?.toLong(), item.name.take(120),
                item.price, item.originalPrice, area?.left ?: item.point?.x, area?.top ?: item.point?.y,
                area?.width, area?.height, meta.from, meta.to, now, baseline, now.takeIf { baseline }, null, 1)
        }
        item.page?.let(itemPages::add)
    }
    if (key.chain in WATCH_PAGE_CHAINS) for (page in pages) {
        if (page.number in itemPages || page.text?.let(expression::matches) != true) continue
        val id = "p:" + page.number
        result[id] = WatchHit(term.id, key.chain, key.branch, key.source, id, "PAGE_TEXT", page.number.toLong(),
            "strana " + page.number, null, null, null, null, null, null, meta.from, meta.to, now, baseline,
            now.takeIf { baseline }, null, 1)
    }
    return result.values.toList()
}

data class WatchNotice(val count: Long, val silent: Boolean)

fun watchNotice(fresh: Long, unseen: Long, localHour: Int): WatchNotice? =
    if (fresh == 0L) null else WatchNotice(unseen, localHour >= 21 || localHour < 7)
