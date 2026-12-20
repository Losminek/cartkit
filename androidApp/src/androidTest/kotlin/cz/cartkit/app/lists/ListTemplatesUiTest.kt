package cz.cartkit.app.lists

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.displayCzk
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.ShoppingList
import java.math.BigDecimal
import kotlin.uuid.Uuid
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListTemplatesUiTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var source: ShoppingList
    private val fixture = ListStorageRule { repo ->
        val shop = repo.createStore("U Modřínu", 0xff317567)
        source = repo.createShoppingList("Páteční nákup", ListKind.STORE, shop.id)
        repo.createListItem(source.id, "Sýr")
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(ui)
    private fun text(id: Int, vararg args: Any) = ui.activity.getString(id, *args)
    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        return ui.onNode(matcher)
    }
    private fun tap(id: Int) = node(hasClickAction() and hasText(text(id))).performClick()
    private fun field(id: Int) = node(hasSetTextAction() and hasText(text(id)))
    private fun back() = node(hasContentDescription(text(R.string.form_back))).performClick()
    private fun menu(id: Int) {
        node(hasContentDescription(text(R.string.list_more))).performClick()
        node(hasText(text(id)) and hasAnyAncestor(isPopup())).performScrollTo().performClick()
    }
    private fun openSource() {
        tap(R.string.lists)
        node(hasText(source.name) and hasClickAction()).performClick()
    }
    private fun waitForDialogToClose() {
        ui.waitUntil(10_000) { ui.onAllNodes(isDialog()).fetchSemanticsNodes().isEmpty() }
    }

    private fun storeTemplate(name: String) {
        menu(R.string.template_save)
        field(R.string.template_name).assertTextContains(source.name).performTextReplacement(name)
        tap(R.string.card_save)
        waitForDialogToClose()
    }
    private fun replaceTemplate(name: String) {
        val replace = hasText(text(R.string.template_replace, name))
        node(hasScrollToIndexAction() and hasAnyAncestor(isDialog())).performScrollToNode(replace)
        node(replace).performClick()
        waitForDialogToClose()
    }

    private fun createButton(name: String) = node(hasClickAction() and
        hasContentDescription(text(R.string.template_create_from, name)) and hasText(text(R.string.template_create)))

    private fun create(name: String, added: Int, skipped: Int) {
        createButton(name).assertHeightIsAtLeast(48.dp).performClick()
        val resources = ui.activity.resources
        val message = if (skipped == 0) resources.getQuantityString(R.plurals.template_added, added, added)
            else resources.getQuantityString(R.plurals.template_created, skipped, added, skipped)
        node(hasText(message)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.item_undo)).assertDoesNotExist()
    }

    @Test fun saveReplaceRenameAndDeleteFromOverview() {
        tap(R.string.lists)
        node(hasText(source.name)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.templates)).assertDoesNotExist()
        node(hasText(source.name)).performClick()
        storeTemplate("Základ")
        val first = fixture.repo.templates().single()
        menu(R.string.template_save)
        field(R.string.template_name).performTextReplacement("Další")
        tap(R.string.template_save_new)
        waitForDialogToClose()
        assertEquals(2, fixture.repo.templates().size)
        menu(R.string.template_save)
        field(R.string.template_name).performTextReplacement("Víkendový")
        ui.onNodeWithText(text(R.string.template_save_new)).assertIsEnabled()
        replaceTemplate(first.name)
        ui.waitUntil(10_000) { fixture.repo.shoppingList(first.id)?.deletedAt != null }
        back()
        node(hasText(text(R.string.templates))).assertIsDisplayed()
        val template = fixture.repo.templates().single { it.name == "Víkendový" }
        assertTrue(fixture.repo.templates().any { it.name == "Další" })
        createButton("Další").assertIsEnabled()
        createButton(template.name).assertIsEnabled()
        node(hasText(template.name)).performTouchInput { longClick() }
        tap(R.string.list_rename)
        field(R.string.template_name).performTextReplacement("Sobota")
        tap(R.string.card_save)
        node(hasText("Sobota")).performTouchInput { longClick() }
        tap(R.string.card_delete)
        node(hasText(text(R.string.template_deleted))).assertIsDisplayed()
        ui.onNode(isDialog()).assertDoesNotExist()
        assertNotNull(fixture.repo.shoppingList(template.id)?.deletedAt)
        tap(R.string.item_undo)
        node(hasText("Sobota")).assertIsDisplayed()
        assertEquals(listOf("Sýr"), fixture.repo.itemsForList(template.id).map { it.text })
        node(hasText("Sobota")).performTouchInput { longClick() }
        tap(R.string.card_delete)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("Sobota").fetchSemanticsNodes().isEmpty() }
        ui.onNodeWithText("Další").assertExists()
        assertNotNull(fixture.repo.shoppingList(template.id)?.deletedAt)
    }

    @Test fun createMergesIntoOpenStoreListThenCreatesNewAfterArchiving() {
        openSource()
        menu(R.string.list_budget_menu)
        field(R.string.list_budget_amount).performTextReplacement("500,50")
        tap(R.string.card_save)
        waitForDialogToClose()
        storeTemplate("Na sobotu")
        synchronized(CardStorage) {
            val cheese = fixture.repo.itemsForList(source.id).single()
            fixture.repo.editListItem(cheese.id, cheese) { it.copy(text = "Chléb") }
            CardStorage.changed()
        }
        back()
        create("Na sobotu", 1, 0)
        node(hasText(source.name)).assertIsDisplayed()
        back()
        create("Na sobotu", 0, 1)
        menu(R.string.list_archive_action)
        tap(R.string.archive_keep)
        node(hasText(text(R.string.widget_archived))).assertExists()
        back()
        val archive = ui.activity.resources.getQuantityString(R.plurals.list_archive_count, 1, 1)
        node(hasText(archive)).performClick()
        node(hasText(source.name)).assertExists()
        ui.onAllNodesWithText("Na sobotu").assertCountEquals(1)
        create("Na sobotu", 1, 0)
        node(hasText("Na sobotu")).assertIsDisplayed()
        val copy = fixture.repo.shoppingLists().single { !it.archived }
        assertNotEquals(source.id, copy.id)
        assertEquals(50050L, copy.budgetMinor)
        assertEquals("Sýr", fixture.repo.itemsForList(copy.id).single().text)
    }

    @Test fun cancelArchiveKeepsRowsThenMoveArchivesOnlyTheSource() {
        val destination = synchronized(CardStorage) {
            fixture.repo.createShoppingList("Další nákup").also { CardStorage.changed() }
        }
        val before = fixture.repo.snapshot()
        val item = fixture.repo.itemsForList(source.id).single()
        openSource()
        menu(R.string.list_archive_action)
        node(hasText(text(R.string.archive_remaining))).assertIsDisplayed()
        tap(R.string.card_cancel)
        waitForDialogToClose()
        assertEquals(before, fixture.repo.snapshot())
        menu(R.string.list_archive_action)
        tap(R.string.archive_move)
        node(hasText(destination.name, substring = true) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        tap(R.string.card_save)
        node(hasText(text(R.string.widget_archived))).assertIsDisplayed()
        assertEquals(item.id, fixture.repo.itemsForList(destination.id).single().id)
        assertTrue(fixture.repo.itemsForList(source.id).isEmpty())
        assertFalse(requireNotNull(fixture.repo.shoppingList(destination.id)).archived)
    }

    @Test fun importedTemplatesAboveLimitCanStillReplace() {
        val template = synchronized(CardStorage) {
            val repo = fixture.repo
            val original = repo.saveAsTemplate(source, "Ábel") { _, _ -> null }
            val snapshot = repo.snapshot()
            val additional = (1..50).map { original.copy(id = Uuid.random(), name = "Zbytek $it") }
            repo.restore(repo.preview(snapshot.copy(lists = snapshot.lists + additional), false), "ui-limit") {}
            CardStorage.changed()
            original
        }
        tap(R.string.lists)
        node(hasText(template.name)).assertIsDisplayed()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(source.name))
        node(hasText(source.name)).performClick()
        menu(R.string.template_save)
        node(hasText(text(R.string.template_limit))).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(text(R.string.template_save_new)).assertIsNotEnabled()
        replaceTemplate(template.name)
        ui.waitUntil(10_000) { fixture.repo.shoppingList(template.id)?.deletedAt != null }
        assertEquals(51, fixture.repo.templates().size)
    }

    private fun editPrice(item: String, price: String) {
        val row = hasText(item) and isToggleable()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        node(row).performTouchInput { longClick() }
        tap(R.string.card_edit)
        field(R.string.fs_price).performTextReplacement(price)
        tap(R.string.card_save)
        waitForDialogToClose()
    }

    @Test fun budgetAndManualPriceUpdateOneSpokenSummary() {
        openSource()
        menu(R.string.list_budget_menu)
        field(R.string.list_budget_amount).performTextReplacement("0")
        ui.onNodeWithText(text(R.string.card_save)).assertIsNotEnabled()
        field(R.string.list_budget_amount).performTextReplacement("30,00")
        tap(R.string.card_save)
        waitForDialogToClose()
        val locale = ui.activity.resources.configuration.locales[0]
        fun money(minor: Long) = displayCzk(BigDecimal.valueOf(minor, 2), locale)
        fun summary(minor: Long, status: Int, difference: Long) =
            listOf(text(R.string.list_total_estimate, money(minor)), text(R.string.list_total_cart, money(0)),
                text(status, money(difference))).joinToString(", ", postfix = ".")
        editPrice("Sýr", "19,90")
        val remaining = summary(1990, R.string.list_budget_remaining, 1010)
        node(hasContentDescription(remaining)).assertContentDescriptionEquals(remaining)
        assertNull(fixture.repo.itemsForList(source.id).single().offerValidTo)
        editPrice("Sýr", "40.50")
        val over = summary(4050, R.string.list_budget_over, 1050)
        node(hasContentDescription(over)).assertContentDescriptionEquals(over)
        menu(R.string.list_budget_menu)
        tap(R.string.list_budget_remove)
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(over).fetchSemanticsNodes().isEmpty() }
        assertNull(fixture.repo.shoppingList(source.id)?.budgetMinor)
        editPrice("Sýr", "")
        assertNull(fixture.repo.itemsForList(source.id).single().offerPriceMinor)
    }

    @Test fun flyerWithoutExpiryStillAllowsEditingTheItemWithoutAPrice() {
        val offer = synchronized(CardStorage) {
            fixture.repo.createListItem(source.id, "Čočka", ItemSource.FLYER_CROP) {
                it.copy(flyerId = "test")
            }.also { CardStorage.changed() }
        }
        openSource()
        val row = hasText(offer.text) and isToggleable()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        node(row).performTouchInput { longClick() }
        tap(R.string.card_edit)
        field(R.string.fs_price).performTextReplacement("20,50")
        ui.onNodeWithText(text(R.string.card_save)).assertIsNotEnabled()
        field(R.string.fs_price).performTextClearance()
        field(R.string.item_name).performTextReplacement("Červená čočka")
        tap(R.string.card_save)
        waitForDialogToClose()
        val updated = requireNotNull(fixture.repo.listItem(offer.id))
        assertEquals("Červená čočka", updated.text)
        assertNull(updated.offerPriceMinor)
        assertNull(updated.offerValidTo)
    }

    @Test fun flyerPriceCanBeChangedAndClearedWithOriginalExpiry() {
        val offer = synchronized(CardStorage) {
            fixture.repo.createListItem(source.id, "Meruňky", ItemSource.FLYER_ITEM) {
                it.copy(flyerId = "test", offerValidTo = "2099-12-11", offerPriceMinor = 1000)
            }.also { CardStorage.changed() }
        }
        openSource()
        editPrice(offer.text, "24,90")
        assertEquals(2490L, fixture.repo.listItem(offer.id)?.offerPriceMinor)
        assertEquals(offer.offerValidTo, fixture.repo.listItem(offer.id)?.offerValidTo)
        editPrice(offer.text, "")
        val cleared = requireNotNull(fixture.repo.listItem(offer.id))
        assertNull(cleared.offerPriceMinor)
        assertEquals(offer.offerValidTo, cleared.offerValidTo)
        assertEquals(ItemSource.FLYER_ITEM, cleared.source)
    }
}
