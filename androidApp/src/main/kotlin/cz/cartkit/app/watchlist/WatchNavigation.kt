package cz.cartkit.app.watchlist

import android.os.Bundle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import cz.cartkit.app.lists.widget.canonicalId
import kotlin.uuid.Uuid

internal enum class WatchSource { CARD, LIST, IMPORTED_LIST }
internal data class WatchReturn(val source: WatchSource, val id: Uuid)

internal class WatchNavigation {
    var open by mutableStateOf(false)
        private set
    var origin by mutableStateOf<WatchReturn?>(null)
        private set
    private var filter by mutableStateOf<String?>(null)
    private var entry by mutableStateOf(0L)

    fun enter(chain: String? = null, from: WatchReturn? = null) {
        entry++
        origin = from
        filter = chain
        open = true
    }

    fun close() {
        open = false
        origin = null
        filter = null
    }

    fun save(out: Bundle) {
        out.putBoolean("watch", open)
        out.putLong("watchEntry", entry)
        out.putString("watchFilter", filter)
        out.putString("watchSource", origin?.source?.name)
        out.putString("watchSourceId", origin?.id?.toString())
    }

    fun restore(saved: Bundle?) {
        close()
        if (saved?.getBoolean("watch") != true) return
        open = true
        entry = saved.getLong("watchEntry")
        filter = saved.getString("watchFilter")
        val source = WatchSource.entries.find { it.name == saved.getString("watchSource") }
        val id = canonicalId(saved.getString("watchSourceId"))
        if (source != null && id != null) origin = WatchReturn(source, id)
    }

    @Composable
    fun Screen() = key(entry) { WatchlistScreen(entry, filter) { filter = null } }
}
