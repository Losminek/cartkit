package cz.cartkit.app.cards.widget

import android.content.Context
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import cz.cartkit.app.R
import cz.cartkit.app.lists.widget.WidgetFrames
import cz.cartkit.app.lists.widget.canonicalId
import kotlin.uuid.Uuid

internal enum class CardWidgetKind(val file: String, val limit: Int, val choose: Int, val missing: Int) {
    SINGLE("card-widgets", 1, R.string.m6_choose_card, R.string.m6_missing_card),
    FAVORITES("favorite-card-widgets", MAX_FAVORITES, R.string.m6_choose_cards, R.string.m6_missing_cards);

    val frames = WidgetFrames<CardDrawing>(CardDrawing.Choose)
    val receiver: Class<out GlanceAppWidgetReceiver> get() = when (this) {
        SINGLE -> CardWidgetReceiver::class.java
        FAVORITES -> FavoriteCardsWidgetReceiver::class.java
    }
    val config: Class<out CardSelectionActivity> get() = when (this) {
        SINGLE -> CardWidgetConfigActivity::class.java
        FAVORITES -> FavoriteCardsConfigActivity::class.java
    }

    fun preferences(context: Context) = context.getSharedPreferences(file, Context.MODE_PRIVATE)

    fun selection(context: Context, widget: Int) = parse(preferences(context).all[widget.toString()] as? String)

    fun parse(raw: String?) = when (this) {
        SINGLE -> listOfNotNull(canonicalId(raw))
        FAVORITES -> parseFavoriteSelection(raw)
    }

    fun uri(widget: Int, kind: String, id: Uuid? = null) = when (this) {
        SINGLE -> cardWidgetUri(widget, kind, id)
        FAVORITES -> favoriteWidgetUri(widget, kind, id)
    }
}
