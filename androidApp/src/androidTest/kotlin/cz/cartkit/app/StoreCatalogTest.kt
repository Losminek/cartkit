package cz.cartkit.app

import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.cards.*
import cz.cartkit.app.flyers.FlyerTestEnvironment
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.StoreCard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class StoreCatalogTest {
    private val storage = ListStorageRule()
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun text(id: Int) = ui.activity.getString(id)

    private fun addCard(): StoreCard = synchronized(CardStorage) {
        val store = storage.repo.createStore("Decathlon", 0xff3643ba)
        storage.repo.editStore(store.id) { it.copy(chainId = "decathlon") }
        storage.repo.createCard(store.id, "001", "NONE", "001")
        CardStorage.changed()
        storage.repo.activeStoreCards().single()
    }

    @Test fun pickerFindsMyStoreAndPrefillsCustomName() {
        addCard()
        ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].begin() }
        val search = ui.onNode(hasSetTextAction() and hasText(text(R.string.store_search)))
        search.performTextReplacement("decathlon")
        ui.onNodeWithText(text(R.string.cards_picker_favorites)).assertIsDisplayed()
        val avatar = ui.activity.getString(R.string.store_avatar, "Decathlon", text(R.string.category_sport))
        ui.onNodeWithContentDescription(avatar).assertIsDisplayed()
        search.performTextReplacement("h&m")
        ui.onNodeWithText("H&M", useUnmergedTree = true).assertIsDisplayed()
        search.performTextReplacement("U Javoru")
        ui.onNodeWithText(ui.activity.getString(R.string.store_add_custom, "U Javoru")).performClick()
        ui.onNode(hasSetTextAction() and hasText("U Javoru")).assertIsDisplayed()
    }

    @Test fun catalogEntryExposesOneButtonLabelAndOpensTheStore() {
        ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].begin() }
        ui.onNode(hasSetTextAction()).performTextReplacement("decathlon")
        val label = ui.activity.getString(R.string.store_avatar, "Decathlon", text(R.string.category_sport))
        ui.onNodeWithContentDescription(label)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(label)))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Text))
            .assertHasClickAction().performClick()
        ui.onNodeWithText(text(R.string.card_manual)).assertExists()
        ui.onNodeWithText("Decathlon").assertIsDisplayed()
    }

    @Test fun disabledLogosSkipFirstKnownCardUntilEnabled() {
        val enabled = mutableStateOf(false)
        var calls = 0
        val logos = CardLogos(null, Dispatchers.Unconfined) { calls++ }
        try {
            val model = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
            ui.runOnIdle {
                ui.activity.setContent { CardRecipeCheckEffect(logos, model, webLogos = enabled.value) }
            }
            val row = addCard()
            ui.waitUntil(10_000) { model.state.value.rows.any { it.card.id == row.card.id } }
            ui.runOnIdle {
                assertEquals(0, calls)
                enabled.value = true
            }
            ui.runOnIdle { assertEquals(1, calls) }
        } finally { logos.close() }
    }

    @Test fun activeBundleSuppliesTileAndDisabledPreferenceShowsInitial() {
        val row = addCard()
        val app = ui.activity.application
        val fixture = FlyerTestEnvironment(app, storage.repo, storage.root.resolve("fixture").apply { mkdirs() })
        val logos = CardLogos(fixture.bundles) { fixture.activateWithTestLogo() }
        val preference = booleanPreferencesKey("web_logos")
        val enabled = mutableStateOf(preferencesOf(preference to true))
        try {
            ui.runOnIdle {
                ui.activity.setContent {
                    cz.cartkit.app.ui.theme.NakupyTheme(Appearance(), false) {
                        StoreTile(row, PhotoFiles(storage.root), logos, readAppearance(enabled.value).logos) {}
                    }
                }
            }
            ui.onNodeWithText("D", useUnmergedTree = true).assertExists()
            runBlocking { logos.checkWhileCardsOpen(flowOf(listOf(row))) }
            ui.waitUntil(10_000) {
                ui.onAllNodesWithText("D", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            ui.runOnIdle { enabled.value = preferencesOf(preference to false) }
            ui.onNodeWithText("D", useUnmergedTree = true).assertExists()
        } finally { logos.close(); fixture.close() }
    }
}
