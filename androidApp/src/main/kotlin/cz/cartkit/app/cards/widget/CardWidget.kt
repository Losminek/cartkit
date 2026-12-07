@file:OptIn(androidx.glance.ExperimentalGlanceApi::class)

package cz.cartkit.app.cards.widget

import android.app.Application
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.app.nav.CardLaunch
import cz.cartkit.shared.card.darkInk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class CardWidget : CardTilesWidget(CardWidgetKind.SINGLE)
class FavoriteCardsWidget : CardTilesWidget(CardWidgetKind.FAVORITES)

class CardWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = CardWidget()
}
class FavoriteCardsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget = FavoriteCardsWidget()
}

abstract class CardTilesWidget internal constructor(private val kind: CardWidgetKind) : GlanceAppWidget() {
    override val sizeMode = SizeMode.Single

    override suspend fun onDelete(context: Context, glanceId: GlanceId) {
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(glanceId)
        withContext(Dispatchers.IO) {
            synchronized(CardStorage) { kind.preferences(context).edit().remove(widget.toString()).apply() }
        }
    }

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as Application
        val widget = GlanceAppWidgetManager(context).getAppWidgetId(id)
        val initial = withContext(Dispatchers.IO) {
            synchronized(CardStorage) {
                val selected = kind.selection(app, widget)
                val repo = CardStorage.repository(app)
                val drawing = when (kind) {
                    CardWidgetKind.SINGLE -> cardWidgetDrawing(repo, selected.firstOrNull())
                    CardWidgetKind.FAVORITES -> favoriteCardsDrawing(selected, repo.activeStoreCards().tilesById())
                }
                CardStorage.version.value to drawing
            }
        }
        provideContent {
            CardTiles(context, widget, kind, kind.frames.observe(widget, initial))
        }
    }
}

@Composable
private fun CardTiles(context: Context, widget: Int, kind: CardWidgetKind, drawing: CardDrawing) {
    val panel = GlanceModifier.fillMaxSize().appWidgetBackground().cornerRadius(12.dp)
    if (drawing !is CardDrawing.Tiles) {
        val missing = drawing as? CardDrawing.Missing
        val selected = missing?.firstSelected?.takeIf { kind == CardWidgetKind.SINGLE }
        val configure = Intent(context, kind.config).setAction(AppWidgetManager.ACTION_APPWIDGET_CONFIGURE)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
            .setData(Uri.parse(kind.uri(widget, if (missing == null) "choose" else "missing", selected)))
        val surface = androidx.glance.color.ColorProvider(Color.White, Color(0xFF141E28))
        val ink = androidx.glance.color.ColorProvider(Color(0xFF0B1A24), Color(0xFFE8F1F5))
        Box(panel.background(surface)
            .clickable(actionStartActivity(configure)).padding(4.dp), contentAlignment = Alignment.Center) {
            Text(context.getString(if (missing == null) kind.choose else kind.missing),
                style = TextStyle(color = ink))
        }
        return
    }
    Row(panel) {
        drawing.cards.forEachIndexed { index, tile ->
            if (kind == CardWidgetKind.FAVORITES && index > 0) Spacer(GlanceModifier.width(4.dp))
            val part = if (kind == CardWidgetKind.SINGLE) "open" else index.toString()
            val intent = CardLaunch(tile.id).intent(context).setData(Uri.parse(kind.uri(widget, part, tile.id)))
            val description = context.getString(R.string.m6_show_card, tile.name)
            Box(GlanceModifier.defaultWeight().fillMaxHeight().background(Color(tile.color))
                .clickable(actionStartActivity(intent)).semantics { contentDescription = description }.padding(4.dp),
                contentAlignment = Alignment.Center) {
                Text(tile.name, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold,
                    color = ColorProvider(if (darkInk(tile.color)) Color.Black else Color.White)), maxLines = 2)
            }
        }
    }
}
