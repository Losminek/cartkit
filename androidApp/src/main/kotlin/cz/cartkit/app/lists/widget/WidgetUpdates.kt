package cz.cartkit.app.lists.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import androidx.glance.appwidget.updateAll
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cz.cartkit.app.cards.widget.CardWidget
import cz.cartkit.app.cards.widget.CardWidgetKind
import cz.cartkit.app.cards.widget.FavoriteCardsWidget
import cz.cartkit.app.nav.syncLauncher
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

internal val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

internal class WidgetUpdates(
    private val scope: CoroutineScope,
    private val timeoutMillis: Long = 10_000,
    private val redraw: suspend () -> Unit,
) {
    private val pending = AtomicBoolean(false)
    private val drawing = Mutex()

    fun request() {
        if (!pending.compareAndSet(false, true)) return
        scope.launch {
            drawing.withLock {
                pending.set(false)
                try { withTimeout(timeoutMillis) { redraw() } }
                catch (_: CancellationException) { currentCoroutineContext().ensureActive() }
                catch (_: Exception) { /* A later launcher or app update retries. */ }
            }
        }
    }
}

internal fun widgetUpdates(app: Application) = WidgetUpdates(widgetScope, timeoutMillis = 5 * KIND_TIMEOUT_MS) {
    val snapshot = withWidgetOrder(app) { byAddition -> widgetSnapshot(app, byAddition) }
    fun installed(provider: Class<out GlanceAppWidgetReceiver>) =
        AppWidgetManager.getInstance(app).getAppWidgetIds(ComponentName(app, provider)).isNotEmpty()

    redrawPass(KIND_TIMEOUT_MS, lists = {
        if (installed(ListWidgetReceiver::class.java)) {
            listFrames.publish(snapshot.listVersion, snapshot.lists.getOrThrow())
            ListWidget().updateAll(app)
        }
    }, card = {
        val kind = CardWidgetKind.SINGLE
        if (installed(kind.receiver)) {
            kind.frames.publish(snapshot.version, snapshot.single.getOrThrow())
            CardWidget().updateAll(app)
        }
    }, favorites = {
        val kind = CardWidgetKind.FAVORITES
        if (installed(kind.receiver)) {
            kind.frames.publish(snapshot.version, snapshot.favorites.getOrThrow())
            FavoriteCardsWidget().updateAll(app)
        }
    }, shortcuts = { syncLauncher(app, snapshot.shortcuts.getOrThrow()) })
}

internal fun ownsWidget(context: Context, id: Int, provider: Class<out GlanceAppWidgetReceiver>): Boolean =
    id > 0 && AppWidgetManager.getInstance(context).getAppWidgetInfo(id)?.provider ==
        ComponentName(context, provider)

internal fun bindings(context: Context) = context.getSharedPreferences("list-widgets", Context.MODE_PRIVATE)
