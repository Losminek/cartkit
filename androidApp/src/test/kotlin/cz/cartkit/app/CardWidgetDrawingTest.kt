package cz.cartkit.app

import cz.cartkit.app.cards.widget.*
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.model.Store
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class CardWidgetDrawingTest {
    private val ids = (1..5).map { testCard(it).id }
    private val tiles = ids.associateWith { CardTile(it, "Pod Dubem", 0xff317567) }

    @Test fun parseOnlyCanonicalDistinctIdsInSelectionOrderUpToFour() {
        val (a, b, c, d, e) = ids
        assertEquals(listOf(c, a, b, e), parseFavoriteSelection("broken,$c,$a,$a,,$b,$e,$d"))
        assertTrue(parseFavoriteSelection(null).isEmpty())
        assertTrue(parseFavoriteSelection("").isEmpty())
        assertTrue(parseFavoriteSelection("FFFFFFFF-FFFF-4000-8000-000000000000").isEmpty())
    }

    @Test fun choiceMissingAndPartialDrawingsKeepSelectionOrder() {
        val selected = listOf(ids[3], ids[0], ids[2])
        assertEquals(CardDrawing.Choose, favoriteCardsDrawing(emptyList(), tiles))
        assertEquals(CardDrawing.Missing(selected.first()), favoriteCardsDrawing(selected, emptyMap()))
        assertEquals(CardDrawing.Tiles(listOf(tiles.getValue(ids[3]), tiles.getValue(ids[2]))),
            favoriteCardsDrawing(selected, tiles - ids[0]))
    }

    @Test fun transparentImportedStoreUsesItsOpaqueRgbInLauncher() {
        val card = testCard(1)
        val store = Store(card.storeId, 1, 1, null, 1, "Pod Dubem", null, 0x12317567, 0, false, null, null)
        assertEquals(0xff317567L, listOf(StoreCard(card, store)).tilesById().getValue(card.id).color)
    }

    @Test fun tombstonesNeverReachTheLauncher() {
        val card = testCard(1)
        val store = Store(card.storeId, 1, 1, null, 1, "Pod Dubem", null, 0xff317567, 0, false, null, null)
        assertTrue(listOf(StoreCard(card.copy(deletedAt = 2), store),
            StoreCard(card, store.copy(deletedAt = 2))).tilesById().isEmpty())
    }

    @Test fun eachDrawingHasItsOwnIntentData() {
        val uris = mutableSetOf<String>()
        for (widget in 1..2) {
            for (id: Uuid in ids) {
                for (kind in listOf("open", "missing", "choose")) assertTrue(uris.add(cardWidgetUri(widget, kind, id)))
                for (pos in 0..3) assertTrue(uris.add(favoriteWidgetUri(widget, pos.toString(), id)))
            }
            for (kind in listOf("choose", "missing")) {
                assertTrue(uris.add(favoriteWidgetUri(widget, kind)))
                assertTrue(uris.add(cardWidgetUri(widget, kind)))
            }
        }
        assertEquals("cartkit://card-widget/3/open/${ids[0]}", cardWidgetUri(3, "open", ids[0]))
        assertEquals("cartkit://favorite-cards/3/2/${ids[0]}", favoriteWidgetUri(3, "2", ids[0]))
    }
}
