package cz.cartkit.shared.watch

import cz.cartkit.shared.flyer.PRODUCT_CHAINS

enum class WatchIndexResult { SKIPPED, DONE, PENDING, TOO_LARGE, INTERRUPTED }

internal const val WATCH_LIMIT = 60L
internal fun canStart(used: Long, status: String?, validTo: String, today: String) =
    used <= WATCH_LIMIT - 30 && status != "DONE" && status != "TOO_LARGE" && validTo >= today

internal fun interruptedStatus(initialUsed: Long) =
    if (initialUsed == 0L) WatchIndexResult.TOO_LARGE else WatchIndexResult.PENDING

fun watchesChain(chain: String) = chain in PRODUCT_CHAINS || chain in WATCH_PAGE_CHAINS
