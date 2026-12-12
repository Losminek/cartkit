package cz.cartkit.app.lists

import android.app.Application
import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import cz.cartkit.app.R
import cz.cartkit.app.appearanceStore
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.list.AisleOrder
import cz.cartkit.shared.model.ShoppingList
import java.util.WeakHashMap
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.flow.map

private val byAddition = stringSetPreferencesKey("list_order_by_addition")
internal val Context.additionOrderStores get() = appearanceStore.data.withIndex()
    .map { (index, snapshot) ->
        val prefs = if (index == 0) appearanceStore.updateData { it } else snapshot
        prefs[byAddition].orEmpty()
    }.distinctUntilChanged()

internal suspend fun Context.setAisleOrderEnabled(store: Uuid, enabled: Boolean) {
    appearanceStore.edit {
        val stores = it[byAddition].orEmpty()
        it[byAddition] = if (enabled) stores - store.toString() else stores + store.toString()
    }
    CardStorage.changed()
}

// Access under CardStorage on IO. An open detail pins its snapshot for widget redraws too.
internal object OpenAisleOrders {
    private data class Scope(val list: Uuid, val store: Uuid, val branch: String?, val generation: Long) {
        val widgetKey get() = "$list/$store/${branch.orEmpty()}"
    }
    private data class Entry(val scope: Scope, val order: AisleOrder)
    private val widgetOrders = mutableMapOf<String, AisleOrder>()
    private val open = WeakHashMap<ListsViewModel, Entry>()

    private fun scope(list: ShoppingList?) = list?.storeId?.takeUnless { list.archived || list.template }?.let {
        Scope(list.id, it, list.branchId, CardStorage.restoreGeneration)
    }

    fun detail(app: Application, owner: ListsViewModel, repo: ShoppingRepository, list: ShoppingList?): AisleOrder? {
        val key = scope(list)
        if (open[owner]?.scope != key) close(app, owner)
        if (key == null) return null
        val entry = open.values.firstOrNull { it.scope == key } ?: Entry(key, orderForNewView(app, repo, key))
        open[owner] = entry
        return entry.order
    }

    fun widget(context: Context, repo: ShoppingRepository, list: ShoppingList): AisleOrder? {
        val scope = scope(list) ?: return null
        // RemoteViews can outlive the app process, including the days between two trips.
        val prefs = widgetSnapshots(context)
        val key = scope.widgetKey
        val previous = storedOrder(context, key)
        val order = open.values.firstOrNull { it.scope == scope }?.order ?: repo.aisleOrder(list.id) { previous }
        if (previous != order) {
            prefs.edit().putString(key, order.encode()).apply()
            widgetOrders[key] = order
        }
        return order
    }

    private fun orderForNewView(context: Context, repo: ShoppingRepository, scope: Scope) =
        repo.aisleOrder(scope.list) { storedOrder(context, scope.widgetKey) }

    private fun storedOrder(context: Context, key: String): AisleOrder? =
        widgetOrders[key] ?: widgetSnapshots(context).getString(key, null)?.let(AisleOrder::decode)
            ?.also { widgetOrders[key] = it }

    private fun widgetSnapshots(context: Context) =
        context.getSharedPreferences("widget-aisle-orders", Context.MODE_PRIVATE)

    fun retainWidgets(context: Context, lists: Collection<ShoppingList>) {
        val prefs = widgetSnapshots(context)
        val active = lists.mapNotNullTo(mutableSetOf()) { scope(it)?.widgetKey }
        widgetOrders.keys.retainAll(active)
        val stale = prefs.all.keys - active
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach(::remove) }.apply()
    }

    fun close(app: Application, owner: ListsViewModel) {
        val old = open.remove(owner) ?: return
        if (open.values.none { it.scope == old.scope }) CardStorage.requestWidgetUpdate(app)
    }

    fun reset(context: Context, stores: Set<Uuid>?) {
        val prefs = widgetSnapshots(context)
        if (stores == null) {
            widgetOrders.clear()
            open.clear()
            prefs.edit().clear().apply()
        } else {
            open.entries.removeAll { it.value.scope.store in stores }
            val ids = stores.mapTo(mutableSetOf()) { it.toString() }
            val stale = prefs.all.keys.filter { it.substringAfter('/').substringBefore('/') in ids }
            widgetOrders.keys.removeAll(stale.toSet())
            prefs.edit().apply { stale.forEach(::remove) }.apply()
        }
    }
}

@Composable
internal fun AisleResetDialog(prompt: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(onDismissRequest = dismiss, text = { Text(prompt) },
        confirmButton = { TextButton(onClick = confirm) { Text(stringResource(R.string.card_delete)) } },
        dismissButton = { TextButton(onClick = dismiss) { Text(stringResource(R.string.card_cancel)) } })
}
