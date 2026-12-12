package cz.cartkit.app.lists.widget

import android.app.Application
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import cz.cartkit.app.lists.OpenAisleOrders
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.app.cards.widget.CardDrawing
import cz.cartkit.app.cards.widget.CardTile
import cz.cartkit.app.cards.widget.CardWidgetKind
import cz.cartkit.app.cards.widget.favoriteCardsDrawing
import cz.cartkit.app.cards.widget.tilesById
import cz.cartkit.shared.card.StoreCard
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow

/** An already-running Glance composition needs new data even when provideGlance isn't restarted. */
internal class WidgetFrames<T>(private val unbound: T) {
    private val latest = MutableStateFlow<Pair<Long, Map<Int, T>>?>(null)

    fun publish(version: Long, drawings: Map<Int, T>) {
        latest.value = version to drawings
    }

    @Composable
    fun observe(id: Int, initial: Pair<Long, T>): T {
        val frame = latest.collectAsState().value
        if (frame == null || frame.first <= initial.first) return initial.second
        return frame.second[id] ?: unbound
    }
}

internal val listFrames = WidgetFrames(WidgetDrawing(null, null, 0, emptyList()))

// Assigned under CardStorage for initial reads and publications, including redraws
// caused only by a released detail snapshot or a completed trip.
private var listFrameVersion = 0L
internal fun nextListFrameVersion() = ++listFrameVersion

internal data class WidgetSnapshot(
    val listVersion: Long,
    val version: Long,
    val lists: Result<Map<Int, WidgetDrawing>>,
    val single: Result<Map<Int, CardDrawing>>,
    val favorites: Result<Map<Int, CardDrawing>>,
    val shortcuts: Result<List<StoreCard>>,
)

private inline fun <T> readKind(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (cancel: CancellationException) {
    throw cancel
} catch (failure: Exception) {
    Result.failure(failure)
}

private fun CardWidgetKind.drawings(context: Context, tiles: Map<Uuid, CardTile>): Map<Int, CardDrawing> =
    buildMap {
        for ((key, raw) in preferences(context).all) {
            val widget = key.toIntOrNull() ?: continue
            put(widget, favoriteCardsDrawing(parse(raw as? String), tiles))
        }
    }

internal fun widgetSnapshot(app: Application, byAddition: Set<String> = emptySet()): WidgetSnapshot = synchronized(CardStorage) {
    val repo = CardStorage.repository(app)
    val lists = readKind {
        val saved = bindings(app).all
        if (saved.isNotEmpty()) cleanListPhotos(app)
        val drawings = buildMap {
            for ((key, raw) in saved) {
                val id = key.toIntOrNull() ?: continue
                put(id, widgetDrawing(app, repo, canonicalId(raw), byAddition))
            }
        }
        OpenAisleOrders.retainWidgets(app, drawings.values.mapNotNull { it.list })
        drawings
    }
    val rows = readKind { repo.activeStoreCards() }
    val tiles = readKind { rows.getOrThrow().tilesById() }
    WidgetSnapshot(nextListFrameVersion(), CardStorage.version.value, lists,
        readKind { CardWidgetKind.SINGLE.drawings(app, tiles.getOrThrow()) },
        readKind { CardWidgetKind.FAVORITES.drawings(app, tiles.getOrThrow()) }, rows)
}
