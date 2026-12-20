package cz.cartkit.app

import android.app.Application
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.nav.CardLaunch
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.Card
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

@RunWith(AndroidJUnit4::class)
class CardBrightnessTest {
    private val storage = ListStorageRule()
    private val ui = createAndroidComposeRule<MainActivity>()
    private val name = "Obchod U Lípy " + java.util.UUID.randomUUID().toString().take(6)
    private lateinit var shortcutCard: Card
    private val fixture = TestRule { next, description -> object : Statement() {
        override fun evaluate() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            val key = booleanPreferencesKey("card_brightness")
            val original = runBlocking { app.appearanceStore.data.first()[key] }
            val repo = storage.repo
            val store = repo.createStore(name, 0xff317567)
            repo.createCard(store.id, "001", "CODE_128", "001")
            if (description.methodName == "landscapeShowsEntireBarcodeAndNumberBesideNavigableRail") {
                repo.createShoppingList("Víkend", ListKind.STORE, storeId = store.id)
                val otherStore = repo.createStore("U dubu", 0xff317567)
                shortcutCard = repo.createCard(otherStore.id, "002", "QR_CODE", "002")
            }
            try {
                runBlocking { app.appearanceStore.edit { it[key] = description.methodName == "boostRestoresOnPauseTabAndBack" } }
                next.evaluate()
            } finally {
                runBlocking { app.appearanceStore.edit { prefs ->
                    if (original == null) prefs.remove(key) else prefs[key] = original
                } }
            }
        }
    } }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(fixture).around(ui)
    private fun brightness() = ui.runOnIdle { ui.activity.window.attributes.screenBrightness }
    private fun open() {
        ui.waitUntil(10000) { ui.onAllNodes(androidx.compose.ui.test.hasText(name)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(name).performClick()
        ui.waitUntil(10000) { ui.onAllNodes(androidx.compose.ui.test.hasText("001")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun boostRestoresOnPauseTabAndBack() {
        val before = brightness()
        open()
        assertEquals(1f, brightness(), 0f)
        val activity = ui.activity
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        var background = 1f
        InstrumentationRegistry.getInstrumentation().runOnMainSync { background = activity.window.attributes.screenBrightness }
        assertEquals(before, background, 0f)
        scenario.moveToState(Lifecycle.State.RESUMED)
        assertEquals(1f, brightness(), 0f)
        ui.onNodeWithText(activity.getString(R.string.settings)).performClick()
        assertEquals(before, brightness(), 0f)
        ui.onNode(hasText(activity.getString(R.string.cards)) and hasClickAction()).performClick()
        ui.runOnUiThread { activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(before, brightness(), 0f)
    }

    private fun rotate(request: Int, expected: Int) {
        // Compose synchronization can wait for a frame on the window being destroyed.
        // Observe native lifecycle/layout until the replacement window has drawn in the target orientation.
        val ready = CountDownLatch(1)
        ui.activityRule.scenario.onActivity { before ->
            val replacingWindow = before.resources.configuration.orientation != expected
            before.requestedOrientation = request
            val frames = Choreographer.getInstance()
            val deadline = SystemClock.uptimeMillis() + 10_000
            frames.postFrameCallback(object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    val current = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<MainActivity>().singleOrNull()
                    val decor = current?.window?.decorView
                    if (current != null && (!replacingWindow || current !== before) &&
                        current.resources.configuration.orientation == expected && decor != null &&
                        decor.hasWindowFocus() && decor.isLaidOut && decor.drawingTime > 0 &&
                        (decor.width > decor.height) == (expected == Configuration.ORIENTATION_LANDSCAPE)) {
                        ready.countDown()
                    } else if (SystemClock.uptimeMillis() < deadline) {
                        frames.postFrameCallback(this)
                    }
                }
            })
        }
        assertTrue("No resumed window drawn for orientation $expected", ready.await(10, TimeUnit.SECONDS))
    }

    @OptIn(ExperimentalTestApi::class)
    @Test(timeout = 30_000) fun navigationChangesAtWidthAndLandscapeHeightThresholds() {
        val ctx = ui.activity
        val cards = hasText(ctx.getString(R.string.cards)) and hasClickAction()
        val settings = hasText(ctx.getString(R.string.settings)) and hasClickAction()
        val windows = listOf(
            DpSize(599.dp, 960.dp) to false,
            DpSize(600.dp, 960.dp) to true,
            DpSize(599.dp, 479.dp) to true,
            DpSize(599.dp, 480.dp) to false,
        )
        for ((size, expectRail) in windows) {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                        cz.cartkit.app.ui.theme.NakupyTheme(Appearance(), false) {
                            HomeScaffold(Tab.CARDS, landscape = size.width > size.height, select = {}) {}
                        }
                    }
                }
            }
            val first = ui.onNode(cards).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val last = ui.onNode(settings).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            if (!expectRail) {
                assertEquals(first.center.y, last.center.y, 1f)
                assertTrue(last.left >= first.right)
            } else {
                assertEquals(first.center.x, last.center.x, 1f)
                assertTrue(last.top >= first.bottom)
            }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun navigationLabelsFitOnOneLineAtDoubleFontScale() {
        val cs = Configuration(ui.activity.resources.configuration).apply { setLocale(java.util.Locale.forLanguageTag("cs")) }
        val strings = ui.activity.createConfigurationContext(cs).resources
        for (size in listOf(DpSize(360.dp, 720.dp), DpSize(720.dp, 360.dp))) {
            ui.activityRule.scenario.onActivity { activity ->
                activity.setContent {
                    DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size)) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f),
                            LocalResources provides strings) {
                            cz.cartkit.app.ui.theme.NakupyTheme(Appearance(), false) {
                                HomeScaffold(Tab.CARDS, landscape = size.width > size.height, select = {}) {}
                            }
                        }
                    }
                }
            }
            for (tab in Tab.entries) {
                val label = strings.getString(tab.title)
                val layouts = mutableListOf<TextLayoutResult>()
                ui.onNodeWithText(label, useUnmergedTree = true)
                    .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
                val layout = layouts.single()
                assertEquals(label, 1, layout.lineCount)
                assertFalse(label, layout.hasVisualOverflow)
                assertFalse(label, layout.isLineEllipsized(0))
            }
        }
    }

    @Test(timeout = 60_000) fun landscapeShowsEntireBarcodeAndNumberBesideNavigableRail() {
        open()
        val activity = ui.activity
        val initialRequest = activity.requestedOrientation
        val initialOrientation = activity.resources.configuration.orientation
        val cards = hasText(activity.getString(R.string.cards)) and hasClickAction()
        val settings = hasText(activity.getString(R.string.settings)) and hasClickAction()
        val lists = hasText(activity.getString(R.string.lists)) and hasClickAction()
        val barcode = hasContentDescription(activity.getString(R.string.card_barcode))
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        fun awaitNode(matcher: SemanticsMatcher) {
            ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        }
        try {
            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            awaitNode(barcode)
            val cardsBounds = ui.onNode(cards).fetchSemanticsNode().boundsInRoot
            assertTrue(ui.onNode(settings).fetchSemanticsNode().positionInRoot.y >= cardsBounds.bottom)
            fun assertCheckoutVisible(number: String) {
                for (item in listOf(ui.onNode(barcode), ui.onNodeWithText(number))) {
                    val node = item.assertIsDisplayed().fetchSemanticsNode()
                    assertTrue(node.boundsInRoot.left >= cardsBounds.right)
                    assertEquals(node.size.width.toFloat(), node.boundsInRoot.width, 1f)
                    assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
                }
            }
            assertCheckoutVisible("001")
            ui.onNode(barcode).assertHeightIsEqualTo(92.dp)
            val linearHeight = ui.onNode(barcode).fetchSemanticsNode().size.height
            awaitNode(hasText("Víkend"))
            ui.onNodeWithText("Víkend").performScrollTo().performClick()
            awaitNode(hasContentDescription(activity.getString(R.string.item_input)))
            ui.onNode(lists).assertIsSelected()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitNode(hasText("001"))
            ui.onNode(cards).assertIsSelected()

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            awaitNode(hasText(activity.getString(R.string.card_add)))
            ui.onNode(settings).performScrollTo().performClick().assertIsSelected()
            val context = activity.applicationContext
            context.startActivity(CardLaunch(shortcutCard.id).intent(context))
            awaitNode(hasText(shortcutCard.number))
            awaitNode(barcode)
            ui.onNode(cards).assertIsSelected()
            assertCheckoutVisible(shortcutCard.number)
            val qr = ui.onNode(barcode).fetchSemanticsNode().size
            assertEquals(qr.width, qr.height)
            assertTrue(qr.height > linearHeight)
        } finally {
            rotate(initialRequest, initialOrientation)
        }
    }

    @Test fun cardExpiryUsesTheDisplayLocale() {
        val card = storage.repo.cards().single()
        storage.repo.editCard(card.id) { it.copy(validUntil = "2028-04-19") }
        cz.cartkit.app.cards.CardStorage.changed()
        open()
        val activity = ui.activity
        val date = java.time.LocalDate.of(2028, 4, 19).format(java.time.format.DateTimeFormatter
            .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(activity.resources.configuration.locales[0]))
        ui.onNodeWithText(activity.getString(R.string.valid_until, date)).assertExists()
    }

    @Test fun disabledPreservesWindowBrightness() {
        val before = brightness()
        open()
        assertEquals(before, brightness(), 0f)
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(before, brightness(), 0f)
    }
}
