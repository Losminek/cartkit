package cz.cartkit.app.lists

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.widget.ItemTap
import cz.cartkit.app.lists.widget.applyTap
import cz.cartkit.app.lists.widget.withWidgetOrder
import cz.cartkit.app.lists.widget.widgetDrawing
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.ShoppingList
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AisleDisplayTest {
    private var millis = 1_798_000_000_000L
    private val clock = object : Clock { override fun now() = Instant.fromEpochMilliseconds(millis) }
    private lateinit var list: ShoppingList
    private lateinit var training: ShoppingList
    private val learned = listOf("Sýr", "Máslo", "Čaj")
    private val storage = ListStorageRule(clock = clock) { repo ->
        val store = repo.createStore("U Lípy", 42)
        list = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
        training = repo.createShoppingList("Trénink", ListKind.STORE, store.id)
        learned.reversed().forEach { repo.createListItem(list.id, it) }
        trip(repo)
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    private fun trip(repo: ShoppingRepository) {
        learned.forEach {
            repo.setItemChecked(training.id, repo.createListItem(training.id, it).id, true)
            millis += 60_000
        }
        millis += 45 * 60_000
        repo.overview("2026-12-11")
    }

    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(matcher)[0]
    }

    private fun click(label: Int) = node(hasText(ui.activity.getString(label)) and hasClickAction()).performClick()
    private fun openList() = node(hasText(list.name) and hasClickAction()).performClick()
    private fun back() = node(hasContentDescription(ui.activity.getString(R.string.form_back))).performClick()
    private val switch get() = hasText(ui.activity.getString(R.string.list_aisle_order, 2)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)

    private fun assertOrder(expected: List<String>) {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] }
        ui.waitUntil(10_000) {
            model.state.value.selected == list.id && model.state.value.items.map { it.text } == expected
        }
        val app = ui.activity.application
        val drawing = runBlocking {
            withWidgetOrder(app) { stores -> widgetDrawing(app, storage.repo, list.id, stores) }
        }
        assertEquals(expected, drawing.rows.map { it.text })
        val keys = drawing.rows.map { it.id.toString() }
        ui.waitUntil(10_000) {
            val lazy = ui.onAllNodes(hasScrollToIndexAction()).fetchSemanticsNodes().singleOrNull()
            val indexForKey = lazy?.config?.getOrNull(SemanticsProperties.IndexForKey) ?: return@waitUntil false
            val indices = ui.runOnUiThread { keys.map(indexForKey) }
            indices.first() >= 0 && indices.zipWithNext().all { (first, next) -> next == first + 1 }
        }
    }

    private fun orderSwitch(): SemanticsNodeInteraction {
        node(hasContentDescription(ui.activity.getString(R.string.item_input)) and hasSetTextAction())
        node(hasScrollToIndexAction()).performScrollToNode(switch)
        return node(switch)
    }

    @Test fun widgetKeepsItsRowsWhenFirstTapAfterDaysClosesThePreviousTrip() {
        val app = ui.activity.application
        synchronized(CardStorage) {
            val repo = storage.repo
            fun rows() = widgetDrawing(app, repo, list.id).rows
            // One completed trip was seeded. The second can enable aisle sorting,
            // but stays pending until the next tap. The detail is never opened.
            learned.forEach {
                val item = repo.createListItem(list.id, it)
                assertTrue(applyTap(repo, ItemTap(1, list.id, item.id, true), list.id))
                millis += 60_000
            }
            val before = rows()
            assertEquals(learned.reversed(), before.map { it.text })
            millis += 3 * 24 * 60 * 60_000L
            val tapped = before[1]
            assertTrue(applyTap(repo, ItemTap(1, list.id, tapped.id, true), list.id))
            val remaining = before.filterNot { it.id == tapped.id }
            assertEquals(2L, repo.aisleOrder(list.id).sessions)
            assertEquals(remaining, rows())
            millis += 46 * 60_000
            assertEquals(remaining.reversed(), rows())
        }
    }

    @Test fun widgetRanksAllRowsBeforeTakingItsFirstHundred() {
        val late = synchronized(CardStorage) {
            trip(storage.repo)
            repeat(100) { storage.repo.createListItem(list.id, "Čaj") }
            storage.repo.createListItem(list.id, "Sýr")
        }
        val app = ui.activity.application
        val drawing = runBlocking {
            withWidgetOrder(app) { stores -> widgetDrawing(app, storage.repo, list.id, stores) }
        }
        assertEquals(104, drawing.remaining)
        assertEquals(100, drawing.rows.size)
        assertEquals(late.id, drawing.rows[1].id)
    }

    @Test fun detailAndWidgetPinLearningUntilReopenAndShareTheStoreSwitch() {
        click(R.string.lists)
        openList()
        assertOrder(learned.reversed())
        synchronized(CardStorage) {
            trip(storage.repo)
            CardStorage.changed()
        }
        assertOrder(learned.reversed())
        ui.onNode(switch).assertDoesNotExist()
        back()
        openList()
        orderSwitch().assertIsOn()
        assertOrder(learned)
        try {
            orderSwitch().performClick()
            node(hasText(ui.activity.getString(R.string.list_by_addition)) and switch).assertIsOff()
            assertOrder(learned.reversed())
            back()
            openList()
            orderSwitch().assertIsOff()
            assertOrder(learned.reversed())
        } finally {
            runBlocking { ui.activity.setAisleOrderEnabled(requireNotNull(list.storeId), true) }
        }
    }

    @Test fun storeMenuAndSettingsConfirmThenRemoveLearning() {
        synchronized(CardStorage) { trip(storage.repo); CardStorage.changed() }
        click(R.string.lists)
        openList()
        orderSwitch().assertIsOn()
        fun forget() {
            node(hasContentDescription(ui.activity.getString(R.string.list_more))).performClick()
            click(R.string.list_aisle_forget)
        }
        forget()
        click(R.string.card_cancel)
        orderSwitch().assertIsOn()
        forget()
        click(R.string.card_delete)
        ui.waitUntil(10_000) { ui.onAllNodes(switch).fetchSemanticsNodes().isEmpty() }
        assertOrder(learned.reversed())
        back()
        synchronized(CardStorage) { trip(storage.repo); trip(storage.repo); CardStorage.changed() }
        openList()
        orderSwitch().assertIsOn()
        click(R.string.settings)
        node(hasText(ui.activity.getString(R.string.list_aisle_reset_all)) and hasClickAction()).performScrollTo().performClick()
        click(R.string.card_delete)
        ui.waitUntil(10_000) { synchronized(CardStorage) { storage.repo.aisleOrder(list.id).sessions == 0L } }
        click(R.string.lists)
        openList()
        assertOrder(learned.reversed())
        ui.onNode(switch).assertDoesNotExist()
    }
}
