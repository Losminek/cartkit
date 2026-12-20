package cz.cartkit.app.lists

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.CardReturn
import cz.cartkit.app.HomeNavigation
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.Tab
import cz.cartkit.app.displayDate
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.Page
import cz.cartkit.app.cards.CardsViewModel
import kotlin.uuid.Uuid
import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ShoppingList
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class ListCardNavigationTest {
    private lateinit var recent: Card
    private lateinit var list: ShoppingList
    private val storage = ListStorageRule { repo ->
        val store = repo.createStore("U dubu", 0xff317567)
        repo.createCard(store.id, "Old", "NONE", "Old")
        recent = repo.createCard(store.id, "Recent", "NONE", "Recent")
        repo.markCardUsed(recent.id)
        list = repo.createShoppingList("Na pátek", ListKind.STORE, storeId = store.id)
        repo.createShoppingList("Na sobotu", ListKind.STORE, storeId = store.id)
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun text(id: Int) = ui.activity.getString(id)
    private val icon get() = hasContentDescription(ui.activity.getString(R.string.list_open_store_card, "U dubu"))
    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNode(matcher)
    }
    private fun tap(text: String) = node(hasClickAction() and hasText(text)).performClick()
    private fun openList() {
        tap(text(R.string.lists))
        tap(list.name)
        node(icon)
    }
    private fun assertList() {
        node(icon).assertIsDisplayed()
        node(hasText(list.name) and !hasClickAction()).assertIsDisplayed()
    }
    private fun awaitRecentDetail() {
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { cards.state.value.selected == recent.id && !cards.state.value.busy }
    }
    private fun systemBack() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }

    @Test fun listReturnsThroughSystemBackAndToolbarAfterRecreation() {
        openList()
        repeat(2) { pass ->
            node(icon).performClick()
            node(hasText(recent.number)).assertExists()
            awaitRecentDetail()
            if (pass == 0) systemBack() else {
                // Keep the detail VMs across rotation, but exercise the Bundle return path.
                ui.activityRule.scenario.onActivity { activity ->
                    val nav = ViewModelProvider(activity)[HomeNavigation::class.java]
                    activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                        override fun onDestroy(owner: LifecycleOwner) {
                            nav.fromList.value = null
                            nav.initialized = false
                        }
                    })
                }
                ui.activityRule.scenario.recreate()
                node(hasContentDescription(text(R.string.form_back))).performClick()
            }
            assertList()
        }
        systemBack()
        node(hasText(text(R.string.list_new)) and hasClickAction()).assertExists()
    }

    @Test fun cardToListToCardUnwindsToOverview() {
        node(hasTestTag("card-tile-${recent.id}")).performClick()
        node(hasText(list.name) and hasClickAction()).performScrollTo().performClick()
        node(icon).performClick()
        node(hasText(recent.number))
        awaitRecentDetail()
        systemBack()
        assertList()
        systemBack()
        node(hasText(text(R.string.list_new)) and hasClickAction()).assertExists()
    }

    @Test fun busyOrMissingCardCannotSetAReturnDestination() {
        openList()
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        val nav = ui.runOnIdle { ViewModelProvider(ui.activity)[HomeNavigation::class.java] }
        val click = requireNotNull(node(icon).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        // The same main-thread event holds the storage lock until both requests have been made.
        ui.runOnIdle {
            synchronized(CardStorage) {
                cards.favorite(recent.id)
                assertTrue(cards.state.value.busy)
                click()
            }
        }
        ui.waitUntil(10_000) { !cards.state.value.busy }
        ui.runOnIdle { assertEquals(Tab.LISTS, nav.tab.value); assertNull(nav.fromList.value) }
        assertList()

        // Delete without a refresh to exercise the still-visible action with an obsolete ID.
        synchronized(CardStorage) { storage.repo.deleteCard(recent.id) }
        ui.runOnIdle { click() }
        ui.waitUntil(10_000) { !cards.state.value.busy && cards.state.value.error != null }
        ui.runOnIdle {
            assertEquals(Tab.LISTS, nav.tab.value)
            assertNull(nav.fromList.value)
        }
    }

    @Test fun openCallsBackOnceOnlyForALiveCard() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        val opened = mutableListOf<Uuid>()
        val missing = Uuid.random()
        ui.runOnIdle {
            synchronized(CardStorage) {
                model.open(recent.id) { opened += requireNotNull(model.state.value.selected) }
                model.open(missing) { opened += missing }
            }
        }
        ui.waitUntil(10_000) { !model.state.value.busy }
        ui.runOnIdle { model.open(missing) { opened += missing } }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.error != null }
        ui.runOnIdle { assertEquals(listOf(recent.id), opened) }
    }

    @Test fun disappearingListInvalidatesReturnEvenWithAnotherListOfTheSameStore() {
        openList()
        node(icon).performClick()
        node(hasText(recent.number))
        awaitRecentDetail()
        val nav = ui.runOnIdle { ViewModelProvider(ui.activity)[HomeNavigation::class.java] }
        ui.runOnIdle { assertEquals(CardReturn(list.id, recent.id), nav.fromList.value) }
        val lists = ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] }
        val other = synchronized(CardStorage) { storage.repo.shoppingLists().single { it.id != list.id } }
        ui.runOnIdle { lists.open(other.id) }
        ui.waitUntil(10_000) { lists.state.value.selected == other.id }
        ui.runOnIdle { assertNull(nav.fromList.value) }
        systemBack()
        node(hasTestTag("cards-grid")).assertIsDisplayed()

        // Return to the original detail and remove the destination entirely.
        ui.runOnIdle { lists.open(null) }
        ui.waitUntil(10_000) { lists.state.value.selected == null }
        openList()
        node(icon).performClick()
        node(hasText(recent.number))
        awaitRecentDetail()
        synchronized(CardStorage) { storage.repo.deleteShoppingList(list.id); CardStorage.changed() }
        ui.waitUntil(10_000) { lists.state.value.current == null }
        ui.runOnIdle { assertNull(nav.fromList.value) }
        systemBack()
        node(hasTestTag("cards-grid")).assertIsDisplayed()
    }

    @Test fun hiddenForArchiveTemplateMissingCardAndImportedDetail() {
        openList()
        val rows = synchronized(CardStorage) { storage.repo.activeStoreCards() }
        assertNull(listStoreCard(list.copy(template = true), rows))
        assertNull(listStoreCard(list, emptyList()))
        val imports = ui.runOnIdle { ViewModelProvider(ui.activity)[ListImportViewModel::class.java] }
        ui.runOnIdle { imports.receive(IncomingList.Text("Čaj"), ReturnTo.APP) }
        ui.waitUntil(10_000) { imports.page.value is ImportPage.Preview }
        ui.runOnIdle { imports.confirm(imports.page.value as ImportPage.Preview, list.id) }
        ui.waitUntil(10_000) { imports.page.value == ImportPage.Opened(list.id) }
        node(hasText("Čaj")).assertExists()
        ui.onNode(icon).assertDoesNotExist()
        systemBack()
        assertList()
        synchronized(CardStorage) { storage.repo.setArchived(requireNotNull(storage.repo.shoppingList(list.id)), true); CardStorage.changed() }
        node(hasText(text(R.string.widget_archived))).assertExists()
        ui.onNode(icon).assertDoesNotExist()
        synchronized(CardStorage) {
            storage.repo.setArchived(requireNotNull(storage.repo.shoppingList(list.id)), false)
            storage.repo.cards().forEach { storage.repo.deleteCard(it.id) }
            CardStorage.changed()
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.rows.isEmpty() }
        node(hasContentDescription(text(R.string.item_input))).assertExists()
        ui.onNode(icon).assertDoesNotExist()
    }

    @Test fun backBeforeCardCallbackKeepsListOverview() {
        val priorDate = LocalDate.of(2020, 6, 10)
        val priorUse = priorDate.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        synchronized(CardStorage) {
            storage.repo.editCard(recent.id) { it.copy(lastUsedAt = priorUse) }
            val store = storage.repo.createStore("U buku", 0xff225544)
            val ahead = storage.repo.createCard(store.id, "Ahead", "NONE", "Ahead")
            storage.repo.markCardUsed(ahead.id)
            storage.repo.editCard(ahead.id) { it.copy(lastUsedAt = priorUse + 1000) }
            CardStorage.changed()
        }
        val before = storage.walletUsage()
        assertEquals(1, before.recentOrder.indexOf(recent.id))
        openList()
        val activity = ui.activity
        val models = ui.runOnIdle { ViewModelProvider(activity) }
        val cards = ui.runOnIdle { models[CardsViewModel::class.java] }
        val lists = ui.runOnIdle { models[ListsViewModel::class.java] }
        val nav = ui.runOnIdle { models[HomeNavigation::class.java] }
        val click = requireNotNull(node(icon).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            synchronized(CardStorage) {
                val request = nav.cardOpenRequest(Tab.LISTS)
                click()
                assertTrue(cards.state.value.busy)
                activity.onBackPressedDispatcher.onBackPressed()
                // The list worker cannot clear the old selection until the lock is released.
                assertEquals(list.id, lists.state.value.selected)
                assertFalse(request())
            }
        }
        ui.waitUntil(10_000) { !cards.state.value.busy }
        ui.runOnIdle {
            assertEquals(Page.GRID, cards.state.value.page)
            assertNull(cards.state.value.selected)
            assertEquals(Tab.LISTS, nav.tab.value)
            assertNull(nav.fromList.value)
        }
        assertEquals(before, storage.walletUsage())
        node(hasText(text(R.string.list_new)) and hasClickAction()).assertIsDisplayed()
        systemBack()
        node(hasTestTag("cards-grid")).assertIsDisplayed()

        openList()
        node(icon).performClick()
        awaitRecentDetail()
        assertEquals(priorUse, cards.state.value.previousUse)
        val dateLabel = displayDate(priorDate.toString(), activity.resources.configuration.locales[0])
        node(hasText(activity.getString(R.string.card_last_used, dateLabel))).assertIsDisplayed()
        val after = storage.walletUsage()
        val key = recent.id.toString()
        assertEquals(before.openings + (key to before.openings.getValue(key) + 1), after.openings)
        assertTrue(requireNotNull(after.lastUsedAt.getValue(recent.id)) > priorUse)
        assertEquals(recent.id, after.recentOrder.first())
    }

    @Test fun pickingScreenshotInvalidatesPendingCardOpen() {
        withCancelledPhotoPicker { launches ->
            assertActionKeepsList(R.string.list_from_screenshot)
            assertEquals(1, launches.get())
        }
        assertList()
    }

    @Test fun openingRecentInvalidatesPendingCardOpen() {
        assertActionKeepsList(R.string.list_recent)
        node(hasText(text(R.string.list_no_recent))).assertIsDisplayed()
    }

    private fun assertActionKeepsList(label: Int) {
        openList()
        val before = storage.walletUsage()
        val open = requireNotNull(node(icon).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val action = requireNotNull(node(hasText(text(label)) and hasClickAction())
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        val nav = ui.runOnIdle { ViewModelProvider(ui.activity)[HomeNavigation::class.java] }
        ui.runOnIdle {
            synchronized(CardStorage) {
                open()
                assertTrue(cards.state.value.busy)
                action()
            }
        }
        ui.waitUntil(10_000) { !cards.state.value.busy }
        ui.runOnIdle {
            assertEquals(Tab.LISTS, nav.tab.value)
            assertEquals(Page.GRID, cards.state.value.page)
            assertNull(cards.state.value.selected)
            assertNull(nav.fromList.value)
        }
        assertEquals(before, storage.walletUsage())
    }

    @Test fun reselectingListsInvalidatesPendingCardOpen() {
        val original = synchronized(CardStorage) {
            val store = storage.repo.createStore("U jasanu", 0xff225544)
            storage.repo.createCard(store.id, "Original", "NONE", "Original").also { CardStorage.changed() }
        }
        node(hasTestTag("card-tile-${original.id}")).performClick()
        node(hasText(original.number))
        openList()
        val before = storage.walletUsage()
        val open = requireNotNull(node(icon).fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val listsTab = node(hasClickAction() and hasText(text(R.string.lists)))
        val select = requireNotNull(listsTab.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        val nav = ui.runOnIdle { ViewModelProvider(ui.activity)[HomeNavigation::class.java] }
        ui.runOnIdle {
            synchronized(CardStorage) {
                open()
                assertTrue(cards.state.value.busy)
                select()
            }
        }
        ui.waitUntil(10_000) { !cards.state.value.busy }
        ui.runOnIdle {
            assertEquals(Page.DETAIL, cards.state.value.page)
            assertEquals(original.id, cards.state.value.selected)
            assertEquals(Tab.LISTS, nav.tab.value)
            assertNull(nav.fromList.value)
        }
        assertEquals(before, storage.walletUsage())
        assertList()
        tap(text(R.string.cards))
        node(hasText(original.number)).performScrollTo().assertIsDisplayed()
    }
}
