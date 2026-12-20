package cz.cartkit.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.cards.dismissedCatalogStoresKey
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.chain.DEFAULT_CUSTOM_STORE_COLOR
import cz.cartkit.shared.chain.exactChain
import cz.cartkit.shared.model.Card
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class CatalogLinkTest {
    private lateinit var card: Card
    private val storage = ListStorageRule { repo ->
        val shop = repo.createStore("Dr. Max", DEFAULT_CUSTOM_STORE_COLOR)
        card = repo.createCard(shop.id, "001", "NONE", "001")
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun text(id: Int) = ui.activity.getString(id)
    private fun model() = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }

    @After fun clearTestDismissal() {
        val store = ui.activity.application.appearanceStore
        runBlocking {
            store.edit { prefs ->
                prefs[dismissedCatalogStoresKey]?.let { prefs[dismissedCatalogStoresKey] = it - card.storeId.toString() }
            }
        }
    }

    private fun showOffers() {
        val label = text(R.string.catalog_show_label)
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(label).performClick()
    }

    @Test fun confirmOfferUpdatesTheExistingTile() {
        val model = model()
        showOffers()
        val chain = requireNotNull(exactChain("Dr. Max"))
        ui.onNodeWithText(ui.activity.getString(R.string.catalog_pair, "Dr. Max", chain.name)).assertIsOn()
        ui.onNodeWithText(text(R.string.catalog_link)).performClick()
        ui.waitUntil(10_000) { model.state.value.rows.singleOrNull()?.store?.chainId == "drmax" }
        val tile = model.state.value.rows.single()
        assertEquals(card.id, tile.card.id)
        assertEquals(card.storeId, tile.store.id)
        assertEquals(chain.color, tile.store.colorArgb)
        ui.onNodeWithTag("card-tile-${card.id}").assertIsDisplayed()
        ui.onNodeWithContentDescription(text(R.string.catalog_show_label)).assertDoesNotExist()
    }

    @Test fun offerIsVisibleAgainAfterClosingSearchAtTheTop() {
        val label = text(R.string.catalog_show_label)
        fun wait(description: String, present: Boolean = true) = ui.waitUntil(10_000) {
            ui.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() == present
        }
        synchronized(CardStorage) {
            val other = storage.repo.createStore("Javor", 0xff317567)
            repeat(30) { storage.repo.createCard(other.id, "J$it", "NONE", "J$it") }
            CardStorage.changed()
        }
        val model = model()
        ui.waitUntil(10_000) { model.state.value.rows.size == 31 }
        wait(label)
        ui.onNodeWithContentDescription(text(R.string.card_search)).performClick()
        wait(label, present = false)
        ui.onNodeWithContentDescription(text(R.string.form_back)).performClick()
        wait(text(R.string.card_search))
        ui.onNodeWithContentDescription(label).assertIsDisplayed()
    }

    @Test fun notNowPersistsForAFreshViewModelAndOnlyHidesTheOfferedStore() {
        val first = model()
        showOffers()
        ui.onNodeWithText(text(R.string.catalog_later)).performClick()
        ui.waitUntil(10_000) { first.state.value.dismissedCatalogStores?.contains(card.storeId.toString()) == true }
        val banner = ui.onNodeWithContentDescription(text(R.string.catalog_show_label))
        banner.assertDoesNotExist()
        // A configuration change alone retains the old ViewModelStore.
        ui.runOnIdle { ui.activity.viewModelStore.clear() }
        ui.activityRule.scenario.recreate()
        val fresh = model()
        assertNotSame(first, fresh)
        ui.waitUntil(10_000) { fresh.state.value.rows.isNotEmpty() && fresh.state.value.dismissedCatalogStores != null }
        banner.assertDoesNotExist()
        assertNull(fresh.state.value.rows.single().store.chainId)
        synchronized(CardStorage) {
            val shop = storage.repo.createStore("HM", DEFAULT_CUSTOM_STORE_COLOR)
            storage.repo.createCard(shop.id, "002", "NONE", "002")
            CardStorage.changed()
        }
        showOffers()
        ui.onNodeWithText(ui.activity.getString(R.string.catalog_pair, "HM", "H&M")).assertIsOn()
        ui.onNodeWithText(ui.activity.getString(R.string.catalog_pair, "Dr. Max", "Dr.Max")).assertDoesNotExist()
    }

    @Test fun editShowsClaimedChainAndLinksTheSameShopOnlyOnSave() {
        synchronized(CardStorage) {
            val owner = storage.repo.createStore("Jiný obchod", 42)
            storage.repo.editStore(owner.id) { it.copy(chainId = "hm") }
            CardStorage.changed()
        }
        val model = model()
        val tag = "card-tile-${card.id}"
        ui.waitUntil(10_000) { ui.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag(tag).performClick()
        val edit = text(R.string.card_edit)
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(edit).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(edit).performClick()
        ui.onNodeWithText(text(R.string.catalog_pick)).performClick()
        val search = ui.onNode(hasSetTextAction() and hasText(text(R.string.store_search)))
        search.performTextReplacement("HM")
        ui.onNodeWithContentDescription(text(R.string.catalog_chain_taken), substring = true).assertIsNotEnabled()
        search.performTextReplacement("Dr. Max")
        val chain = requireNotNull(exactChain("Dr. Max"))
        val label = ui.activity.getString(R.string.store_avatar, chain.name, text(R.string.category_pharmacy))
        ui.onNodeWithContentDescription(label).performClick()
        assertNull(synchronized(CardStorage) { storage.repo.stores().single { it.id == card.storeId }.chainId })
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { model.state.value.draft == null && model.state.value.rows.singleOrNull()?.store?.chainId == chain.id }
        synchronized(CardStorage) {
            assertEquals(2, storage.repo.stores().size)
            assertEquals(card.storeId, storage.repo.cards().single().storeId)
            val linked = storage.repo.stores().single { it.chainId == chain.id }
            assertEquals(card.storeId, linked.id)
            assertEquals(chain.color, linked.colorArgb)
        }
    }
}
