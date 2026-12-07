package cz.cartkit.shared.flyer

import cz.cartkit.shared.model.FlyerRefresh
import kotlin.time.Instant

internal const val MINUTE = 60_000L
internal const val OFFLINE_INTERVAL = 5 * MINUTE
internal const val DAY = 1440 * MINUTE
internal const val CONTACT_INTERVAL = 15 * MINUTE

enum class RefreshReason { NOT_SELECTED, MISSING_RECIPE, CHOOSE_BRANCH, MISSING_BRANCH, DAILY, CONTACT, OFFLINE, BACKOFF, RETRY_AFTER }

data class RefreshDecision(val reason: RefreshReason? = null, val earliest: Long? = null) {
    val allowed get() = reason == null
}

internal fun windowEnd(stamp: Long?, duration: Long, now: Long): Long {
    if (stamp == null || stamp - now > DAY) return now
    return (stamp + duration).coerceAtLeast(now)
}

internal fun emptyRefresh(chain: String) = FlyerRefresh(chain, null, null, 0, null, null, null, 0)

/** Media may continue in an open viewer. Server throttling applies to every endpoint. */
internal fun serverRestriction(state: FlyerRefresh, now: Long): RefreshDecision {
    if (state.lastContact != null && state.lastContact - now > DAY) return RefreshDecision()
    if (state.retryUntil != null && state.retryUntil > now) return RefreshDecision(RefreshReason.RETRY_AFTER, state.retryUntil)
    if (state.retryUntil == null && state.status in setOf(429L, 503L) && state.failures > 0) {
        val until = windowEnd(state.lastContact, backoff(state.failures), now)
        if (until > now) return RefreshDecision(RefreshReason.BACKOFF, until)
    }
    return RefreshDecision()
}

private fun backoff(failures: Long) = when (failures) {
    0L -> 0L
    1L -> 60 * MINUTE
    2L -> 240 * MINUTE
    else -> DAY
}

fun refreshDecision(chain: String, selected: Set<String>, stores: ChainStores?, branchId: String?,
                    manual: Boolean, now: Long, state: FlyerRefresh, success: Long?): RefreshDecision {
    if (chain !in IN_APP_FLYER_CHAINS || chain !in selected) return RefreshDecision(RefreshReason.NOT_SELECTED)
    if (stores != null && branchId == null) return RefreshDecision(RefreshReason.CHOOSE_BRANCH)
    if (stores != null && stores.stores.none { it.id == branchId }) return RefreshDecision(RefreshReason.MISSING_BRANCH)
    val windows = buildList {
        add(RefreshReason.CONTACT to windowEnd(state.lastContact, CONTACT_INTERVAL, now))
        if (state.contacted == 0L) add(RefreshReason.OFFLINE to windowEnd(state.lastAttempt, OFFLINE_INTERVAL, now))
        if (!manual) {
            add(RefreshReason.DAILY to windowEnd(success, DAY, now))
            add(RefreshReason.BACKOFF to windowEnd(state.lastContact, backoff(state.failures), now))
        }
        val server = serverRestriction(state, now)
        if (server.reason != null) add(server.reason to requireNotNull(server.earliest))
    }
    val (reason, until) = windows.maxBy { it.second }
    return if (until > now) RefreshDecision(reason, until) else RefreshDecision()
}

private val httpDate = Regex("""(?:Mon|Tue|Wed|Thu|Fri|Sat|Sun), (\d{2}) ([A-Z][a-z]{2}) (\d{4}) (\d{2}:\d{2}:\d{2}) GMT""")
private val months = "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec".split(' ')
internal fun retryDeadline(value: String?, now: Long): Long? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if (text.all { it in '0'..'9' }) {
        val seconds = text.trimStart('0').ifEmpty { "0" }.toLongOrNull() ?: Long.MAX_VALUE
        return now + seconds.coerceAtMost(DAY / 1000) * 1000
    }
    val (_, day, month, year, time) = httpDate.matchEntire(text)?.groupValues ?: return null
    val number = months.indexOf(month) + 1
    if (number == 0) return null
    val instant = try { Instant.parse("$year-${number.toString().padStart(2, '0')}-$day" + "T${time}Z") }
        catch (_: IllegalArgumentException) { return null }
    return instant.toEpochMilliseconds().coerceIn(now, now + DAY)
}

// Stored separately from FailureKind so an interrupted reservation is never a network error.
const val INTERRUPTED_REFRESH = "INTERRUPTED"

internal fun FlyerRefresh.reserved(now: Long) = contactedAttempt(now, INTERRUPTED_REFRESH, null, null)

internal fun FlyerRefresh.failed(now: Long, error: FlyerResult.Failure): FlyerRefresh {
    if (!error.contacted) return copy(lastAttempt = now, failure = error.kind.name, status = error.status?.toLong(), contacted = 0)
    val deadline = if (error.status == 429 || error.status == 503) retryDeadline(error.retryAfter, now) else null
    return contactedAttempt(now, error.kind.name, error.status?.toLong(), deadline)
}

private fun FlyerRefresh.contactedAttempt(now: Long, outcome: String, status: Long?, deadline: Long?): FlyerRefresh {
    return copy(lastContact = now, lastAttempt = now, failures = (failures + 1).coerceAtMost(3),
        retryUntil = listOfNotNull(retryUntil?.takeIf { it > now && lastContact != null && lastContact - now <= DAY }, deadline).maxOrNull(),
        failure = outcome, status = status, contacted = 1)
}
