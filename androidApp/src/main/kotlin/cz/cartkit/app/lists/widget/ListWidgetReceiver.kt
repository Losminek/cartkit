package cz.cartkit.app.lists.widget

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cz.cartkit.app.cards.CardStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class ListWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = ListWidget()
}

private val receiverIO = Dispatchers.IO.limitedParallelism(1)

class ListItemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as Application
        val tap = ItemTap.parse(intent.dataString)
        val deadline = SystemClock.elapsedRealtime() + 9_000
        val pending = goAsync()
        // The broadcast budget also bounds waiting for a long-running restore's monitor.
        val work = widgetScope.async(receiverIO) {
            synchronized(CardStorage) {
                if (SystemClock.elapsedRealtime() >= deadline) return@synchronized
                if (tap != null && ownsWidget(app, tap.widget, ListWidgetReceiver::class.java)) {
                    val selected = canonicalId(bindings(app).getString(tap.widget.toString(), null))
                    if (selected == tap.list) {
                        val repo = CardStorage.repository(app)
                        if (SystemClock.elapsedRealtime() < deadline && applyTap(repo, tap, selected)) {
                            CardStorage.changed()
                            return@synchronized
                        }
                    }
                }
                CardStorage.requestWidgetUpdate(app)
            }
        }
        widgetScope.launch(Dispatchers.Default) {
            try { withTimeoutOrNull((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0)) { work.await() } }
            catch (_: Exception) { /* Stale bindings and unavailable storage do not expose user data. */ }
            finally {
                work.cancel()
                pending.finish()
            }
        }
    }
}
