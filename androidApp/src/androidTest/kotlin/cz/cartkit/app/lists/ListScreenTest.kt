package cz.cartkit.app.lists

import android.content.res.Configuration
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.Appearance
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.shared.ListKind
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListScreenTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val fixture = ListStorageRule { repo ->
        val store = repo.createStore("Obchod U Lípy", 0xff317567)
        repo.createCard(store.id, "001", "NONE", "001")
        val day = repo.createShoppingList("Pátek", ListKind.DAY, date = "2099-12-04")
        repo.createListItem(day.id, "Rýže") { it.copy(category = "Spíž") }
        repo.createShoppingList("U Lípy", ListKind.STORE, storeId = store.id)
        repo.createShoppingList("Spíž")
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(ui)
    private fun str(id: Int) = ui.activity.getString(id)

    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(matcher)[0]
    }

    private fun tap(text: String) = node(hasText(text) and hasClickAction()).performClick()
    private fun archiveLabel(count: Int) = ui.activity.resources.getQuantityString(R.plurals.list_archive_count, count, count)
    private fun lists() = tap(str(R.string.lists))
    private fun field(id: Int) = node(hasText(str(id)) and hasSetTextAction())
    private fun row(name: String) = node(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))

    @Test fun overviewOrderAndCreateFreeList() {
        lists()
        val positions = listOf("Pátek", "U Lípy", "Spíž").map { node(hasText(it)).fetchSemanticsNode().boundsInRoot.top }
        assertTrue(positions.zipWithNext().all { (a, b) -> a < b })
        tap(str(R.string.list_new))
        field(R.string.list_name).performTextInput("Na víkend")
        tap(str(R.string.card_save))
        node(hasContentDescription(str(R.string.item_input))).assertExists()
        assertEquals(ListKind.FREE, fixture.repo.shoppingLists().single { it.name == "Na víkend" }.kind)
    }

    @Test fun summaryWithThreeRemainingOutOfFiveUsesCzechFew() {
        val ctx = ui.activity
        val cs = Configuration(ctx.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("cs")) }
        val localized = ctx.createConfigurationContext(cs)
        val list = fixture.repo.shoppingLists().first()
        ui.runOnIdle {
            ctx.setContent {
                CompositionLocalProvider(LocalConfiguration provides cs, LocalContext provides localized,
                    LocalResources provides localized.resources) {
                    NakupyTheme(Appearance(), false) { SummaryRow(cz.cartkit.shared.list.ListSummary(list, null, 3, 5, false)) { } }
                }
            }
        }
        ui.onNode(hasText(list.name) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Zbývají 3 z 5")).assertIsDisplayed()
    }

    @Test fun detailShowsOneSpokenEstimateAndUpdatesCartWhenChecked() {
        val list = fixture.repo.shoppingLists().single { it.name == "Spíž" }
        fixture.repo.createListItem(list.id, "Čaj") { it.copy(offerPriceMinor = 1990, offerValidTo = "2020-01-01") }
        fixture.repo.createListItem(list.id, "Med")
        cz.cartkit.app.cards.CardStorage.changed()
        val ctx = ui.activity
        val locale = ctx.resources.configuration.locales[0]
        val price = cz.cartkit.app.displayCzk(java.math.BigDecimal("19.90"), locale)
        val zero = cz.cartkit.app.displayCzk(java.math.BigDecimal.ZERO, locale)
        val estimate = ctx.getString(R.string.list_total_approx_spoken, price)
        val missing = ctx.resources.getQuantityString(R.plurals.list_total_missing, 1, 1)
        val expired = ctx.resources.getQuantityString(R.plurals.list_total_expired, 1, 1)
        fun summary(cart: String) = listOf(estimate, ctx.getString(R.string.list_total_cart, cart), missing, expired)
            .joinToString(", ", postfix = ".")

        lists()
        tap("Pátek")
        row("Rýže").assertIsDisplayed()
        val prefix = ctx.getString(R.string.list_total_estimate, "").trim()
        ui.onNodeWithContentDescription(prefix, substring = true).assertDoesNotExist()
        ui.onNodeWithText(prefix, substring = true, useUnmergedTree = true).assertDoesNotExist()
        node(hasContentDescription(str(R.string.form_back))).performClick()
        tap(list.name)
        node(hasContentDescription(summary(zero))).assertIsDisplayed().assertContentDescriptionEquals(summary(zero))
        val visible = listOf(ctx.getString(R.string.list_total_approx, price),
            ctx.getString(R.string.list_total_cart, zero), missing, expired).joinToString(" · ")
        ui.onNodeWithText(visible, useUnmergedTree = true).assertIsDisplayed()
        row("Čaj").performClick()
        node(hasContentDescription(summary(price))).assertIsDisplayed().assertContentDescriptionEquals(summary(price))
    }

    @Test fun englishListAndEditorLocalizeStoredUnits() {
        val ctx = ui.activity
        val list = fixture.repo.shoppingLists().single { it.name == "Spíž" }
        fixture.repo.createListItem(list.id, "Rohlíky") { it.copy(quantity = "2", unit = "ks") }
        val en = Configuration(ctx.resources.configuration).apply { setLocale(java.util.Locale.US) }
        val localized = ctx.createConfigurationContext(en)
        ui.runOnIdle {
            val model = ViewModelProvider(ctx)[ListsViewModel::class.java]
            val imports = ViewModelProvider(ctx)[ListImportViewModel::class.java]
            model.open(list.id)
            ctx.setContent {
                CompositionLocalProvider(LocalConfiguration provides en, LocalResources provides localized.resources) {
                    NakupyTheme(Appearance(), false) { ListsScreen(model, imports) { } }
                }
            }
        }
        node(hasText("2 pcs")).assertIsDisplayed()
        row("Rohlíky").performTouchInput { longClick() }
        tap(localized.getString(R.string.card_edit))
        node(hasAnyAncestor(isDialog()) and hasText("pcs", substring = true) and hasClickAction()).performClick()
        node(hasAnyAncestor(isPopup()) and hasText("pk")).performClick()
        tap(localized.getString(R.string.card_save))
        node(hasText("2 pk")).assertIsDisplayed()
        assertEquals("bal", fixture.repo.itemsForList(list.id).single().unit)
    }

    @Test fun archivedListIsDeletedAtOnceAndUndoReturnsItToTheArchive() {
        val original = fixture.repo.shoppingLists().single { it.name == "Spíž" }
        fixture.repo.setArchived(original, true)
        cz.cartkit.app.cards.CardStorage.changed()
        lists()
        val archive = node(hasClickAction() and hasText(archiveLabel(1)))
        archive.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, str(R.string.collapsed)))
        archive.performClick()
        archive.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, str(R.string.expanded)))
        node(hasText(original.name) and SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, str(R.string.list_empty))).performClick()
        node(hasText(str(R.string.widget_archived))).assertIsDisplayed()
        node(hasContentDescription(str(R.string.list_more))).performClick()
        tap(str(R.string.card_delete))
        ui.onNode(isDialog()).assertDoesNotExist()
        node(hasText(str(R.string.list_new))).assertIsDisplayed()
        node(hasText(str(R.string.list_deleted))).assertIsDisplayed()
        assertNotNull(fixture.repo.shoppingList(original.id)?.deletedAt)
        assertFalse(fixture.repo.shoppingLists().any { it.id == original.id })
        ui.onNodeWithText(original.name).assertDoesNotExist()
        ui.onNodeWithText(archiveLabel(1)).assertDoesNotExist()
        tap(str(R.string.item_undo))
        node(hasText(archiveLabel(1))).assertIsDisplayed()
        val restored = fixture.repo.shoppingLists().single { it.id == original.id }
        assertEquals(original.name, restored.name)
        assertTrue(restored.archived)
    }

    @Test fun archivedItemAnnouncesItsShoppingStateWithoutAToggleAction() {
        val list = fixture.repo.shoppingLists().single { it.name == "Spíž" }
        fixture.repo.createListItem(list.id, "Čaj") { it.copy(checked = true) }
        fixture.repo.setArchived(list, true)
        cz.cartkit.app.cards.CardStorage.changed()
        lists()
        tap(archiveLabel(1))
        tap(list.name)
        node(hasText("Čaj")).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            str(R.string.archived_checked))).assert(!hasClickAction())
    }

    @Test fun quickEntryKeepsFocusAndRestoresPosition() {
        lists()
        tap("Spíž")
        val field = node(hasContentDescription(str(R.string.item_input)) and hasSetTextAction())
        for (text in listOf("2x mléko", "chléb", "1,5 kg brambory")) {
            field.performTextInput(text)
            field.assert(hasContentDescription(str(R.string.item_input)))
            field.performImeAction()
            field.assertIsFocused()
        }
        ui.runOnIdle {
            val window = ui.activity.window
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
                .hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        }
        row("chléb").performClick()
        node(hasText("chléb") and isOn()).assertIsOn()
        node(hasText(ui.activity.resources.getQuantityString(R.plurals.item_cart, 1, 1))).assertExists()
        row("chléb").performClick()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] }
        ui.waitUntil(10_000) {
            model.state.value.items.map { it.text } == listOf("mléko", "chléb", "brambory")
        }
        node(hasText("chléb") and isOff()).assertIsOff()
        tap("Rýže")
        field.assertTextContains("Rýže")
        node(hasContentDescription(str(R.string.quick_add))).performClick()
        ui.onNodeWithContentDescription(str(R.string.quick_add)).assertDoesNotExist()
        ui.waitUntil(10_000) { model.state.value.items.any { it.text == "Rýže" && !it.checked } }
        val items = fixture.repo.itemsForList(fixture.repo.shoppingLists().single { it.name == "Spíž" }.id)
        assertEquals(listOf("2", null, "1.5", null), items.map { it.quantity })
        assertEquals("Spíž", items.last().category)
    }

    @Test fun cardOpensStoreListAndBackRestoresCardDetail() {
        fun open(name: String, label: Int) {
            val tile = node(hasText(name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            assertEquals(str(label), tile.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            tile.performClick()
        }
        open("Obchod U Lípy", R.string.open_card)
        val heading = node(hasText(str(R.string.list_card_section))).performScrollTo().fetchSemanticsNode().boundsInRoot
        val summary = node(hasText("U Lípy") and hasClickAction()).performScrollTo().fetchSemanticsNode().boundsInRoot
        assertEquals(heading.left, summary.left, 1f)
        open("U Lípy", R.string.open_list)
        node(hasContentDescription(str(R.string.item_input))).assertExists()
        node(hasContentDescription(str(R.string.form_back))).performClick()
        node(hasText("001")).assertExists()
        val create = node(hasText(ui.activity.getString(R.string.list_new_for, "Obchod U Lípy")) and hasClickAction()).performScrollTo()
        assertEquals(heading.left, create.fetchSemanticsNode().boundsInRoot.left, 1f)
        create.performClick()
        field(R.string.list_name).assertTextContains("Obchod U Lípy")
        tap(str(R.string.card_save))
        node(hasContentDescription(str(R.string.item_input))).assertExists()
        val newList = fixture.repo.shoppingLists().single { it.name == "Obchod U Lípy" }
        assertEquals(fixture.repo.stores().single().id, newList.storeId)
    }
}
