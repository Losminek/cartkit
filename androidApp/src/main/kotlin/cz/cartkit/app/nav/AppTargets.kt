package cz.cartkit.app.nav

import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.shared.model.Card
import kotlin.uuid.Uuid

// M5 (09)
internal const val OPEN_WATCHLIST = "cz.cartkit.app.action.OPEN_WATCHLIST"
internal const val OPEN_CARD = "cz.cartkit.app.action.OPEN_CARD"
internal const val OPEN_QUICK_CARD = "cz.cartkit.app.action.OPEN_QUICK_CARD"
internal const val NEW_LIST = "cz.cartkit.app.action.NEW_LIST"
internal const val ADD_CARD = "cz.cartkit.app.action.ADD_CARD"
internal const val CARD_ID = "cardId"

internal sealed interface AppTarget {
    data object Watchlist : AppTarget
    data object List : AppTarget
    data object NewList : AppTarget
    sealed interface CardTarget : AppTarget
    data class Card(val id: Uuid?) : CardTarget
    data object QuickCard : CardTarget
    data object AddCard : CardTarget
}

internal fun appTarget(action: String?, extra: (String) -> Any?): AppTarget? = when (action) {
    OPEN_WATCHLIST -> AppTarget.Watchlist
    OPEN_LIST -> AppTarget.List
    OPEN_CARD -> AppTarget.Card(try { canonicalId(extra(CARD_ID)) } catch (_: RuntimeException) { null })
    OPEN_QUICK_CARD -> AppTarget.QuickCard
    NEW_LIST -> AppTarget.NewList
    ADD_CARD -> AppTarget.AddCard
    else -> null
}

internal val recentCardOrder = compareByDescending<Card> { it.lastUsedAt }
    .thenBy { it.position }.thenBy { it.id }

internal fun quickCard(cards: List<Card>): Uuid? = cards.asSequence()
    .filter { it.deletedAt == null && (it.favorite || it.lastUsedAt != null) }
    .minWithOrNull(compareByDescending<Card> { it.favorite }.then(recentCardOrder))?.id
