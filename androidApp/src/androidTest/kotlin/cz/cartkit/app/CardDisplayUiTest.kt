package cz.cartkit.app

import android.graphics.Bitmap
import android.graphics.Color
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import cz.cartkit.app.ui.theme.NakupyTheme
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.nav.CardLaunch
import cz.cartkit.shared.model.Card
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class CardDisplayUiTest {
    private lateinit var ean: Card
    private lateinit var code128: Card
    private lateinit var numberOnly: Card
    private val storage = ListStorageRule { repo ->
        val first = repo.createStore("Javor", 0xff317567)
        val second = repo.createStore("Dub", 0xff415569)
        ean = repo.createCard(first.id, "E-1", "EAN_13", "5901234123457")
        code128 = repo.createCard(second.id, "C-2", "CODE_128", "ABCDEFGHIJKLMNOPQRSTUVWXYZ")
        numberOnly = repo.createCard(repo.createStore("Klen", 0xff315678).id, "N-3", "NONE", "N-3")
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun text(id: Int) = ui.activity.getString(id)
    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }
    private fun tile(card: Card) = node(hasTestTag("card-tile-${card.id}"))
    private fun external(card: Card) {
        ui.activityRule.scenario.onActivity { activity ->
            InstrumentationRegistry.getInstrumentation().callActivityOnNewIntent(activity, CardLaunch(card.id).intent(activity))
        }
        node(hasText(card.number))
    }
    private fun openCheckout() {
        val image = node(hasContentDescription(text(R.string.card_barcode)) and hasClickAction())
        assertEquals(text(R.string.card_full_code), image.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        image.performScrollTo().performClick()
        node(hasTestTag("checkout-bars")).assertIsDisplayed()
    }
    private fun dialogClosed() {
        ui.waitUntil(10_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    @Test fun eanAndCode128ScanFromTheWindowWithExactBarsAndQuietZones() {
        for (card in listOf(ean, code128)) {
            external(card)
            openCheckout()
            val captured = node(hasTestTag("checkout-bars")).captureToImage().asAndroidBitmap()
            val image = requireNotNull(captured.copy(Bitmap.Config.ARGB_8888, false))
            val decoded = NativeScanner().scan(image).single()
            assertEquals(card.barcodeValue, decoded.value)
            assertEquals(card.barcodeFormat, decoded.format?.name)

            val area = node(hasTestTag("checkout-area")).fetchSemanticsNode().boundsInRoot
            val symbol = requireNotNull(checkoutSymbol(BarcodeInput(card)))
            val fit = checkoutFit(symbol, area.width.roundToInt(), area.height.roundToInt(), ui.density.density)
            assertTrue(fit.modulePx > 0)
            val length = if (fit.rotated) image.height else image.width
            assertEquals(symbol.width * fit.modulePx, length)
            val line = (0 until length).map { i ->
                if (fit.rotated) image.getPixel(image.width / 2, i) else image.getPixel(i, image.height / 2)
            }
            val left = line.indexOfFirst { it == Color.BLACK }
            val right = line.size - 1 - line.indexOfLast { it == Color.BLACK }
            assertEquals((if (card == ean) 11 else 10) * fit.modulePx, left)
            assertEquals((if (card == ean) 7 else 10) * fit.modulePx, right)
            var run = 0
            for (i in line.indices) {
                assertTrue(line[i] == Color.BLACK || line[i] == Color.WHITE)
                run++
                if (i == line.lastIndex || line[i] != line[i + 1]) {
                    assertEquals("run ending at pixel $i", 0, run % fit.modulePx)
                    run = 0
                }
            }
            ui.onNodeWithText(text(R.string.item_photo_close)).performClick()
            dialogClosed()
        }
    }

    @Test fun receiptOpensAwakeDialogAndNavigationOrRestoreClosesIt() {
        tile(ean).performClick()
        openCheckout()
        ui.runOnIdle {
            val root = WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() }
            assertNotSame(ui.activity.window.decorView, root)
            val flags = (root.layoutParams as WindowManager.LayoutParams).flags
            assertTrue(flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0)
        }
        external(code128)
        dialogClosed()
        openCheckout()
        synchronized(CardStorage) { CardStorage.restored() }
        dialogClosed()
        openCheckout()
        node(hasTestTag("checkout-area")).performTouchInput { click(Offset(1f, 1f)) }
        dialogClosed()
        openCheckout()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        dialogClosed()
        openCheckout()
        synchronized(CardStorage) { storage.repo.deleteCard(code128.id); CardStorage.changed() }
        dialogClosed()
        external(numberOnly)
        node(hasText(text(R.string.no_barcode)))
        ui.onNode(hasContentDescription(text(R.string.card_barcode)) and hasClickAction()).assertDoesNotExist()
    }

    @Test fun tooSmallAreaShowsFullBarcodeValueForManualEntry() {
        val symbol = requireNotNull(checkoutSymbol(BarcodeInput(code128)))
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                NakupyTheme(Appearance(), false) {
                    Box(with(LocalDensity.current) { Modifier.size(120.toDp(), 250.toDp()) }) { CheckoutContent(symbol, code128.barcodeValue) }
                }
            }
        }
        node(hasText(text(R.string.card_manual_checkout)))
        node(hasText(code128.barcodeValue)).performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("checkout-bars").assertDoesNotExist()
    }

    @Test fun addActionCollapsesForwardAndExpandsOnReverseScroll() {
        synchronized(CardStorage) {
            repeat(60) { index -> storage.repo.createCard(ean.storeId, "K$index", "NONE", "K$index") }
            CardStorage.changed()
        }
        val add = text(R.string.card_add)
        node(hasClickAction() and hasText(add)).assertIsDisplayed()
        val grid = node(hasTestTag("cards-grid"))
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.rows.size == 63 }
        val count = ui.activity.getString(R.string.cards_count, 63)
        node(hasText(count) and hasAnyAncestor(hasTestTag("cards-grid"))).assertIsDisplayed()
        assertTrue(grid.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].maxValue() > 0f)
        grid.performTouchInput { swipeUp() }
        node(hasClickAction() and hasContentDescription(add)).assertIsDisplayed()
        val last = cz.cartkit.shared.card.cardDirectory(model.state.value.rows, "", cz.cartkit.shared.card.CardOrder.RECENT).last()
        grid.performScrollToIndex(63) // sort heading and 63 tiles
        grid.performTouchInput { swipeUp() }
        val tileBottom = node(hasTestTag("card-tile-${last.card.id}")).fetchSemanticsNode().boundsInRoot.bottom
        val buttonTop = node(hasClickAction() and hasContentDescription(add)).fetchSemanticsNode().boundsInRoot.top
        assertTrue(tileBottom <= buttonTop)
        grid.performTouchInput { swipeDown() }
        node(hasClickAction() and hasText(add)).assertIsDisplayed()
    }

    @Test fun previousUseComesFromBeforeBothKindsOfOpening() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        tile(ean).performClick()
        node(hasText(ean.number))
        ui.onNodeWithText(text(R.string.card_used_today)).assertDoesNotExist()
        assertNull(model.state.value.previousUse)
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        val yesterday = LocalDate.now().minusDays(1).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        synchronized(CardStorage) {
            for (id in listOf(ean.id, code128.id)) storage.repo.editCard(id) { it.copy(lastUsedAt = yesterday) }
            CardStorage.changed()
        }
        tile(ean).performClick()
        node(hasText(text(R.string.card_used_yesterday))).assertIsDisplayed()
        assertEquals(yesterday, model.state.value.previousUse)
        external(code128)
        node(hasText(text(R.string.card_used_yesterday))).assertIsDisplayed()
        assertEquals(yesterday, model.state.value.previousUse)
    }

    @Test fun frequentStripCountsDistinctUsedStores() {
        synchronized(CardStorage) {
            storage.repo.markCardUsed(ean.id)
            repeat(2) { storage.repo.markCardUsed(storage.repo.createCard(ean.storeId, "S$it", "NONE", "S$it").id) }
            storage.repo.markCardUsed(code128.id)
            CardStorage.changed()
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.openings.size == 4 }
        node(hasTestTag("cards-grid"))
        ui.onNodeWithTag("frequent-cards").assertDoesNotExist()
        synchronized(CardStorage) { storage.repo.markCardUsed(numberOnly.id); CardStorage.changed() }
        node(hasTestTag("frequent-cards")).assertIsDisplayed()
    }

    @Test fun frequentStripIsVisibleAfterTheThirdStoreCardWasEdited() {
        synchronized(CardStorage) {
            for (card in listOf(ean, code128)) storage.repo.markCardUsed(card.id)
            // Enough tiles to overflow the viewport, otherwise the grid reveals the strip on its own.
            val unused = storage.repo.createStore("Vrba", 0xff425a33)
            repeat(20) { storage.repo.createCard(unused.id, "V$it", "NONE", "V$it") }
            CardStorage.changed()
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.run { openings.size == 2 && rows.size == 23 } }
        tile(numberOnly).performClick()
        node(hasContentDescription(text(R.string.card_edit)) and hasClickAction()).performClick()
        node(hasText(text(R.string.card_save)) and hasClickAction()).performScrollTo().performClick()
        ui.waitUntil(10_000) { model.state.value.run { draft == null && !busy && openings.size == 3 } }
        if (model.state.value.page == Page.DETAIL) {
            ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        }
        node(hasTestTag("cards-grid"))
        node(hasTestTag("frequent-cards")).assertIsDisplayed()
    }

    @Test fun reverseScrollEndingWithoutMovementKeepsAddActionExpanded() {
        synchronized(CardStorage) {
            repeat(60) { index -> storage.repo.createCard(ean.storeId, "K$index", "NONE", "K$index") }
            CardStorage.changed()
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.rows.size == 63 }
        val add = text(R.string.card_add)
        val grid = node(hasTestTag("cards-grid"))
        grid.performScrollToIndex(40)
        grid.performTouchInput { swipeUp() }
        node(hasClickAction() and hasContentDescription(add)).assertIsDisplayed()
        // Finish the reverse drag sideways: the vertical grid receives steps of zero distance.
        grid.performTouchInput {
            down(center)
            repeat(4) { moveBy(Offset(0f, 60f)) }
            repeat(4) { moveBy(Offset(20f, 0f)) }
            // Without a pause the velocity estimate overshoots and flings the grid forward again.
            advanceEventTime(100)
            up()
        }
        node(hasClickAction() and hasText(add)).assertIsDisplayed()
        assertTrue(grid.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f)
    }

    @Test fun expiryBadgeKeepsTileHeightAndFavoriteState() {
        val tile = tile(ean)
        val height = tile.fetchSemanticsNode().boundsInRoot.height
        synchronized(CardStorage) {
            storage.repo.editCard(ean.id) { it.copy(validUntil = LocalDate.now().toString(), favorite = true) }
            CardStorage.changed()
        }
        val warning = text(R.string.validity_ends_today)
        node(hasTestTag("card-tile-${ean.id}") and hasText(warning)).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, text(R.string.card_favorite)))
        assertEquals(height, tile.fetchSemanticsNode().boundsInRoot.height, 1f)
        tile.performClick()
        node(hasText(ean.number))
        node(hasText(warning) and !hasClickAction()).performScrollTo().assertIsDisplayed()
    }
}
