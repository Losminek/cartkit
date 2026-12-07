package cz.cartkit.app.cards.widget

import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.card.opaqueStoreColor
import cz.cartkit.shared.card.StoreCard
import kotlin.uuid.Uuid

internal const val MAX_FAVORITES = 4

internal fun parseFavoriteSelection(raw: String?): List<Uuid> = raw.orEmpty().splitToSequence(',')
    .mapNotNull(::canonicalId).distinct().take(MAX_FAVORITES).toList()

// Only the information drawn by the launcher crosses into a widget frame.
internal data class CardTile(val id: Uuid, val name: String, val color: Long)

internal fun List<StoreCard>.tilesById(): Map<Uuid, CardTile> = asSequence()
    .filter { it.card.deletedAt == null && it.store.deletedAt == null }
    .map { CardTile(it.card.id, it.store.name, opaqueStoreColor(it.store.colorArgb)) }.associateBy { it.id }

internal sealed interface CardDrawing {
    data object Choose : CardDrawing
    data class Missing(val firstSelected: Uuid) : CardDrawing
    data class Tiles(val cards: List<CardTile>) : CardDrawing
}

internal fun favoriteCardsDrawing(selected: List<Uuid>, activeCards: Map<Uuid, CardTile>): CardDrawing {
    if (selected.isEmpty()) return CardDrawing.Choose
    val visible = selected.mapNotNull(activeCards::get)
    return if (visible.isEmpty()) CardDrawing.Missing(selected.first()) else CardDrawing.Tiles(visible)
}

internal fun cardWidgetDrawing(repo: ShoppingRepository, selected: Uuid?) =
    favoriteCardsDrawing(listOfNotNull(selected), repo.activeStoreCards().tilesById())

internal fun cardWidgetUri(widget: Int, kind: String, id: Uuid? = null) =
    "cartkit://card-widget/$widget/$kind/${id ?: ""}"

internal fun favoriteWidgetUri(widget: Int, positionOrKind: String, id: Uuid? = null) =
    "cartkit://favorite-cards/$widget/$positionOrKind/${id ?: ""}"
