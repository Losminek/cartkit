@file:OptIn(androidx.glance.ExperimentalGlanceApi::class)

package cz.cartkit.app.lists.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.LocalSize
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.CheckBox
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionSendBroadcast
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
import androidx.glance.layout.*
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import cz.cartkit.app.Palette
import cz.cartkit.app.ui.theme.fixedScheme
import cz.cartkit.app.MainActivity
import cz.cartkit.app.lists.OpenAisleOrders
import cz.cartkit.app.lists.additionOrderStores
import cz.cartkit.app.displayUnit
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.text.DecimalFormatSymbols
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

private val day = fixedScheme(Palette.NETKIT, dark = false)
private val night = fixedScheme(Palette.NETKIT, dark = true)
private val surface = ColorProvider(day.surfaceContainer, night.surfaceContainer)
private val ink = ColorProvider(day.onSurface, night.onSurface)
private val accent = ColorProvider(day.primary, night.primary)
private val muted = ColorProvider(day.onSurfaceVariant, night.onSurfaceVariant)

internal data class WidgetDrawing(val selected: Uuid?, val list: ShoppingList?, val remaining: Int, val rows: List<ListItem>)

internal fun widgetDrawing(context: Context, repo: ShoppingRepository, selected: Uuid?, byAddition: Set<String> = emptySet()): WidgetDrawing {
    val list = selected?.let(repo::shoppingList)?.takeIf { it.deletedAt == null && !it.template }
    if (list == null || list.archived) return WidgetDrawing(selected, list, 0, emptyList())
    val order = OpenAisleOrders.widget(context, repo, list)
    val count = repo.remainingItemCount(list.id)
    val rows = if (order?.available == true && list.storeId?.toString() !in byAddition) {
        order.sorted(repo.firstRemainingItems(list.id, count)).take(100)
    } else repo.firstRemainingItems(list.id, 100)
    return WidgetDrawing(selected, list, count.toInt(), rows)
}

internal fun cleanListPhotos(app: Application) {
    try { CardStorage.collectItemPhotosIfDue(app, System.currentTimeMillis()) }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* Render the list and retry cleanup on the next visit. */ }
}

// Do not suspend while holding the storage monitor. A redraw must not publish old preferences
// with the version of a newer toggle. The initial frame and subsequent publications use this path.
internal suspend fun <T> withWidgetOrder(app: Application, draw: (Set<String>) -> T): T {
    while (true) {
        val version = CardStorage.version.value
        val stores = try { app.additionOrderStores.first() } catch (_: java.io.IOException) { emptySet() }
        synchronized(CardStorage) {
            if (version == CardStorage.version.value) return draw(stores)
        }
    }
}

private suspend fun load(app: Application, widget: Int) = withContext(Dispatchers.IO) {
    withWidgetOrder(app) { byAddition ->
        val repo = CardStorage.repository(app)
        cleanListPhotos(app)
        val selected = canonicalId(bindings(app).getString(widget.toString(), null))
        nextListFrameVersion() to widgetDrawing(app, repo, selected, byAddition)
    }
}

class ListWidget : GlanceAppWidget() {
    // Two header layouts cover all launcher sizes.
    override val sizeMode = SizeMode.Responsive(setOf(DpSize(64.dp, 1.dp), DpSize(110.dp, 1.dp)))

    // Glance dispatches the provider's onDeleted here for each removed widget.
    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        withContext(Dispatchers.IO) {
            synchronized(CardStorage) {
                bindings(context).edit().remove(widget.toString()).apply()
                CardStorage.requestWidgetUpdate(context.applicationContext as Application)
            }
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as Application
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = load(app, widget)
        provideContent {
            WidgetBody(context, widget, listFrames.observe(widget, initial))
        }
    }
}

private fun link(context: Context, widget: Int, list: Uuid?, kind: WidgetLink): Intent {
    val intent = when (kind) {
        WidgetLink.CHOOSE, WidgetLink.MISSING -> Intent(context, ListWidgetConfigActivity::class.java)
            .setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        WidgetLink.OPEN, WidgetLink.ADD -> Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .setAction(OPEN_LIST).putExtra("listId", requireNotNull(list).toString())
            .apply { if (kind == WidgetLink.ADD) putExtra("quickAdd", true) }
    }
    return intent.setData(Uri.parse(widgetLink(widget, list, kind)))
}

@Composable
private fun WidgetBody(context: Context, widget: Int, drawing: WidgetDrawing) {
    val list = drawing.list
    val kind = when {
        drawing.selected == null -> WidgetLink.CHOOSE
        list == null -> WidgetLink.MISSING
        else -> WidgetLink.OPEN
    }
    val open = actionStartActivity(link(context, widget, drawing.selected, kind))
    val panel = GlanceModifier.fillMaxSize().appWidgetBackground().background(surface).cornerRadius(20.dp)
    if (list == null || list.archived) {
        val notice = when {
            list != null -> R.string.widget_archived
            drawing.selected != null -> R.string.widget_missing
            else -> R.string.widget_select
        }
        Column(panel.clickable(open).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (list != null) Text(list.name, style = TextStyle(color = ink, fontWeight = FontWeight.Bold), maxLines = 1)
            Text(context.getString(notice), style = TextStyle(color = ink))
        }
        return
    }
    Column(panel.padding(6.dp)) {
        val title: @Composable (GlanceModifier) -> Unit = { modifier ->
            Column(modifier.height(48.dp).clickable(open), verticalAlignment = Alignment.CenterVertically) {
                Text(list.name, style = TextStyle(color = ink, fontSize = 16.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                val count = drawing.remaining
                Text(context.resources.getQuantityString(R.plurals.widget_remaining, count, count),
                    style = TextStyle(color = muted, fontSize = 12.sp), maxLines = 1)
            }
        }
        val add: @Composable () -> Unit = {
            Image(ImageProvider(R.drawable.ic_widget_add), context.getString(R.string.widget_add),
                GlanceModifier.size(48.dp).clickable(actionStartActivity(link(context, widget, list.id, WidgetLink.ADD)))
                    .padding(12.dp), colorFilter = ColorFilter.tint(accent))
        }
        val narrow = LocalSize.current.width < 110.dp
        if (narrow) {
            title(GlanceModifier.fillMaxWidth())
        } else Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            title(GlanceModifier.defaultWeight())
            add()
        }
        val decimal = DecimalFormatSymbols.getInstance(context.resources.configuration.locales[0]).decimalSeparator
        LazyColumn(GlanceModifier.fillMaxWidth().defaultWeight()) {
            // At the minimum height only one row fits below the title. Let Add scroll with the items.
            if (narrow) item { add() }
            items(drawing.rows.size) { index ->
                val row = drawing.rows[index]
                val tap = ItemTap(widget, list.id, row.id, true)
                val broadcast = Intent(context, ListItemReceiver::class.java).setData(Uri.parse(tap.uri()))
                val label = listOfNotNull(row.text, row.quantity?.replace('.', decimal), context.resources.displayUnit(row.unit)).joinToString(" ")
                Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    CheckBox(false, actionSendBroadcast(broadcast), GlanceModifier.defaultWeight().height(48.dp),
                        text = label, style = TextStyle(color = ink), maxLines = 2)
                    if (row.photoPath != null) Image(ImageProvider(R.drawable.ic_item_camera),
                        context.getString(R.string.item_photo_action), GlanceModifier.size(18.dp), colorFilter = ColorFilter.tint(muted))
                }
            }
        }
    }
}
