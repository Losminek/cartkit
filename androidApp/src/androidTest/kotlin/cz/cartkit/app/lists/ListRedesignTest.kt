package cz.cartkit.app.lists

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.Appearance
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.SettingSwitch
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.list.ListSummary
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListRedesignTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val name = "Velký sobotní nákup na celý týden"
    private val product = "Celozrnný chléb se slunečnicovými semínky"
    private val fixture = ListStorageRule { repo ->
        val shop = repo.createStore("U Dvou javorů", 0xff317567)
        val list = repo.createShoppingList(name, ListKind.STORE, storeId = shop.id)
        repo.createListItem(list.id, product) { it.copy(quantity = "2", unit = "ks", offerPriceMinor = 3590, offerValidTo = "2099-12-24") }
        repo.createListItem(list.id, "Čaj") { it.copy(checked = true) }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(fixture).around(ui)

    private fun sample(large: Boolean = false, content: @Composable () -> Unit) {
        ui.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                NakupyTheme(Appearance(), false) {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, if (large) 2f else 1f)) {
                        Box(Modifier.width(320.dp)) { content() }
                    }
                }
            }
        }
    }

    private fun assertWrapped(text: String) {
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val result = layouts.single()
        assertTrue(result.lineCount > 1)
        assertFalse(result.hasVisualOverflow)
        assertFalse((0 until result.lineCount).any(result::isLineEllipsized))
    }

    @Test fun listCardAtDoubleFontShowsWrappedNameAndHalfProgress() {
        val summary = ListSummary(fixture.repo.shoppingLists().single(), fixture.repo.stores().single(), 1, 2, false)
        var opened = false
        sample(large = true) { SummaryRow(summary) { opened = true } }
        assertWrapped(name)
        ui.onNodeWithText(ui.activity.getString(R.string.list_cart_subtitle, summary.store!!.name, 1)).assertIsDisplayed()
        val bar = ui.onNode(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(.5f, 0f..1f)),
            useUnmergedTree = true).assertHeightIsEqualTo(3.dp).fetchSemanticsNode().boundsInRoot
        val card = ui.onNodeWithText(name).fetchSemanticsNode().boundsInRoot
        assertTrue(bar.left > card.left && bar.right < card.right && bar.bottom < card.bottom)
        val title = ui.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        assertEquals(title.left, bar.left, 0.5f)
        ui.onNodeWithText(name).performClick()
        ui.runOnIdle { assertTrue(opened) }
    }

    @Test fun listNamedAfterItsStoreShowsOnlyTheCartCountInSubtitle() {
        val store = fixture.repo.stores().single().copy(name = " U Dvou javorů")
        val list = fixture.repo.shoppingLists().single().copy(name = "u dvou JAVORŮ  ")
        sample { SummaryRow(ListSummary(list, store, 1, 2, false)) {} }
        ui.onNodeWithText(list.name, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.list_cart_count, 1)).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.list_cart_subtitle, store.name, 1)).assertDoesNotExist()
    }

    private fun detail(large: Boolean = false, feedback: ListCheckHaptic? = null) {
        val list = fixture.repo.shoppingLists().single()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] }
        val imports = ui.runOnIdle { ViewModelProvider(ui.activity)[ListImportViewModel::class.java] }
        ui.runOnIdle { model.open(list.id) }
        sample(large) {
            CompositionLocalProvider(LocalListCheckHaptic provides feedback) { ListsScreen(model, imports) {} }
        }
        ui.waitUntil(10_000) { ui.onAllNodes(hasContentDescription(ui.activity.getString(R.string.item_input))).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun itemAtDoubleFontWrapsAndCanStillBeChecked() {
        detail(large = true)
        val scroll = ui.onNode(hasScrollToIndexAction())
        scroll.performScrollToNode(hasText(product) and isToggleable())
        ui.onNode(hasSetTextAction()).assertIsDisplayed().assert(!hasAnyAncestor(hasScrollToIndexAction()))
        assertWrapped(product)
        val row = ui.onNode(hasText(product) and isToggleable())
        row.assertIsOff().performClick()
        ui.waitUntil(10_000) { fixture.repo.itemsForList(fixture.repo.shoppingLists().single().id).all { it.checked } }
        scroll.performScrollToNode(hasText(product) and isToggleable())
        row.assertIsOn()
    }

    @Test fun checkingGivesOneConfirmationAndReturningGivesNone() {
        var count = 0
        detail(feedback = ListCheckHaptic { count++ })
        val match = hasText(product) and isToggleable()
        val scroll = ui.onNode(hasScrollToIndexAction())
        scroll.performScrollToNode(match)
        ui.onNode(match).assertIsOff().performClick()
        ui.runOnIdle { assertEquals(1, count) }
        ui.waitUntil(10_000) { fixture.repo.listItems().single { it.text == product }.checked }
        scroll.performScrollToNode(match and isOn())
        ui.onNode(match).assertIsOn().performClick()
        ui.waitUntil(10_000) { !fixture.repo.listItems().single { it.text == product }.checked }
        ui.runOnIdle { assertEquals(1, count) }
    }

    @Test fun checkedNameUsesOpaqueVariantInkInRenderedRow() {
        detail()
        val row = hasText("Čaj") and isToggleable()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(row)
        ui.onNode(row).assertIsOn()
        val name = hasText("Čaj") and hasAnyAncestor(isToggleable())
        val pixels = ui.onNode(name, useUnmergedTree = true).captureToImage().toPixelMap()
        val expected = cz.cartkit.app.ui.theme.fixedScheme(cz.cartkit.app.Palette.NETKIT, false).onSurfaceVariant.toArgb()
        assertTrue("No opaque text pixel in the checked name",
            (0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y].toArgb() == expected } })
    }

    @Test fun cartCollapsesWithoutChangingChecks() {
        detail()
        val group = ui.activity.resources.getQuantityString(R.plurals.item_cart, 1, 1)
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(group))
        ui.onNodeWithText(group).performClick()
        ui.onNodeWithText(group).assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription,
            ui.activity.getString(R.string.collapsed)))
        ui.onNode(hasText("Čaj") and isToggleable()).assertDoesNotExist()
        ui.onNodeWithText(group).performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("Čaj") and isToggleable())
        ui.onNode(hasText("Čaj") and isToggleable()).assertIsOn()
    }

    @Test fun recentPurchaseFillsTheDraftWithoutChangingTheBasket() {
        detail()
        ui.onNodeWithText(ui.activity.getString(R.string.list_recent)).performScrollTo().performClick()
        ui.onNode(hasText("Čaj") and hasAnyAncestor(isDialog())).performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("Čaj")
        assertEquals(2, fixture.repo.listItems().size)
        assertTrue(fixture.repo.listItems().single { it.text == "Čaj" }.checked)
    }

    @Test fun allQuickActionsScrollIntoViewAndDispatchOnce() {
        val taps = mutableListOf<Int>()
        sample { QuickActions({ taps.add(0) }, { taps.add(1) }, { taps.add(2) }) }
        val order = listOf(R.string.list_recent, R.string.list_from_flyer, R.string.list_from_screenshot)
        val chips = ui.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertEquals(order.map { ui.activity.getString(it) }, chips.flatMap {
            it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { label -> label.text }
        })
        listOf(R.string.list_from_screenshot, R.string.list_from_flyer, R.string.list_recent).forEach { label ->
            ui.onNodeWithText(ui.activity.getString(label)).performScrollTo().assertIsDisplayed().performClick()
        }
        ui.runOnIdle { assertEquals(listOf(0, 1, 2), taps) }
    }

    @Test fun pureBlackKeepsItsValueWhileExplicitLightModeDisablesTheRow() {
        val settings = ui.runOnIdle { ViewModelProvider(ui.activity)[cz.cartkit.app.AppearanceViewModel::class.java] }
        val mode = mutableStateOf(cz.cartkit.app.Mode.LIGHT)
        sample {
            cz.cartkit.app.AppearanceSettings(Appearance(mode = mode.value, pureBlack = true), settings, {}, {}, false, {})
        }
        val switch = ui.onNode(isToggleable() and hasText(ui.activity.getString(R.string.pure_black)))
        switch.performScrollTo().assertIsOn().assertIsNotEnabled()
        switch.assertTextContains(ui.activity.getString(R.string.pure_black_dark_only))
        ui.runOnIdle { mode.value = cz.cartkit.app.Mode.SYSTEM }
        switch.assertIsOn().assertIsEnabled()
        ui.runOnIdle { mode.value = cz.cartkit.app.Mode.DARK }
        switch.assertIsOn().assertIsEnabled()
    }

    @Test fun settingsSwitchCanBeToggledFromTheIconEndOfTheRow() {
        sample {
            var checked by remember { mutableStateOf(false) }
            SettingSwitch(R.string.web_logos, R.drawable.ic_cards, checked, onChange = { checked = it })
        }
        val switch = ui.onNode(isToggleable() and hasText(ui.activity.getString(R.string.web_logos)))
        switch.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assertWidthIsEqualTo(320.dp).assertHeightIsAtLeast(64.dp).assertIsOff()
        switch.performTouchInput { click(Offset(20.dp.toPx(), center.y)) }
        switch.assertIsOn()
        ui.onAllNodes(isToggleable(), useUnmergedTree = true).assertCountEquals(1)
    }
}
