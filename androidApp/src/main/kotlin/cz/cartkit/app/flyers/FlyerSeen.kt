package cz.cartkit.app.flyers

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import cz.cartkit.shared.flyer.FlyerCache
import cz.cartkit.shared.flyer.FlyerMeta
import kotlinx.coroutines.CancellationException

internal val Context.seenFlyers by preferencesDataStore("flyer-seen", corruptionHandler = flyerCorruption)

// Chain and branch IDs come from the validated catalog. The unrestricted source ID is last.
private fun seenKey(chain: String, branch: String, flyer: FlyerMeta) =
    stringPreferencesKey("seen/$chain/$branch/${flyer.from}/${flyer.id}")

internal suspend fun <T> optionalBadge(fallback: T, read: suspend () -> T): T =
    try { read() } catch (e: CancellationException) { throw e } catch (_: Exception) { fallback }

internal suspend fun DataStore<Preferences>.awaitFirstFlyerList(chain: String, branch: String, lastSuccess: Long?) {
    optionalBadge(Unit) {
        edit {
            it.remove(booleanPreferencesKey("baseline/$chain/$branch"))
            it[longPreferencesKey("waiting/$chain/$branch")] = lastSuccess ?: -1L
        }
        Unit
    }
}

internal suspend fun DataStore<Preferences>.newFlyers(
    chain: String, branch: String, rows: List<FlyerMeta>, succeededAt: Long?, today: String,
): Set<String> = optionalBadge(emptySet()) {
    val baseline = booleanPreferencesKey("baseline/$chain/$branch")
    val waiting = longPreferencesKey("waiting/$chain/$branch")
    val prefs = edit { state ->
        val pending = state[waiting]
        val firstSuccess = succeededAt != null && pending != succeededAt
        val seeding = state[baseline] != true
        for (row in rows) {
            val key = seenKey(chain, branch, row)
            if (row.to >= today && (seeding || state[key] != null)) state[key] = row.to
        }
        if (seeding && (firstSuccess || (pending == null && rows.isNotEmpty()))) {
            state[baseline] = true
            state.remove(waiting)
        }
        for ((key, value) in state.asMap().toList()) {
            if (key.name.startsWith("seen/") && value is String && value < today) state.remove(key)
        }
    }
    rows.filter { it.to >= today && prefs[seenKey(chain, branch, it)] == null }.mapTo(mutableSetOf()) { it.id }
}

/** Watch also publishes lists while the UI is absent. Badge I/O must not interrupt that pass. */
internal suspend fun DataStore<Preferences>.observeWatchList(cache: FlyerCache, chain: String, branch: String,
                                                            today: String) {
    optionalBadge(Unit) {
        val stored = cache.storedList(chain, branch, today)
        newFlyers(chain, branch, stored.rows, stored.receipt?.succeededAt, today)
        Unit
    }
}

internal suspend fun DataStore<Preferences>.markFlyerOpened(chain: String, branch: String, flyer: FlyerMeta) {
    edit { it[seenKey(chain, branch, flyer)] = flyer.to }
}
