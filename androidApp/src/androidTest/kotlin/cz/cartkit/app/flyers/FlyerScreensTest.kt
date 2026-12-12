package cz.cartkit.app.flyers

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Process
import androidx.compose.ui.geometry.Offset
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.appearanceStore
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.ItemSource
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.ocr.OcrFailure
import cz.cartkit.shared.ocr.OcrOutcome
import cz.cartkit.shared.ocr.OcrPort
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FlyerScreensTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val storage = ListStorageRule()
    private val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private lateinit var env: FlyerTestEnvironment
    private lateinit var model: FlyersViewModel
    private lateinit var lidl: Uuid
    private lateinit var globus: Uuid
    private lateinit var custom: Uuid
    private val quietLogos = object : ExternalResource() {
        private val pref = booleanPreferencesKey("web_logos")
        private var previous: Boolean? = null
        override fun before() { runBlocking {
            previous = app.appearanceStore.data.first()[pref]
            app.appearanceStore.edit { it[pref] = false }
        } }
        override fun after() { runBlocking {
            app.appearanceStore.edit { prefs -> previous?.let { prefs[pref] = it } ?: prefs.remove(pref) }
        } }
    }
    private fun card(name: String, chain: String?): Uuid {
        val store = storage.repo.createStore(name, 0xff225544)
        if (chain != null) storage.repo.editStore(store.id) { it.copy(chainId = chain) }
        return storage.repo.createCard(store.id, "123456", "CODE_128", "123456").id
    }

    private val environment = object : ExternalResource() {
        override fun before() {
            env = FlyerTestEnvironment(app, storage.repo, storage.root)
            lidl = card("Sadová", "lidl")
            globus = card("U mostu", "globus")
            custom = card("U studny", null)
        }
        override fun after() { env.close() }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(quietLogos).around(storage).around(environment).around(ui)

    @Before fun inject() {
        model = ui.runOnIdle {
            val f = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = FlyersViewModel(env.now::get) { env.services } as T
            }
            ViewModelProvider(ui.activity, f)[FlyersViewModel::class.java]
        }
    }

    private fun label(id: Int, vararg args: Any) = ui.activity.getString(id, *args)
    private fun click(id: Int) {
        val matcher = when (id) {
            R.string.form_back, R.string.fl_jump -> hasContentDescription(label(id))
            R.string.fs_add -> hasTestTag("save-flyer-item") and hasText(label(id))
            else -> hasText(label(id))
        }
        val button = ui.onNode(matcher and hasClickAction())
        if (!button.isDisplayed()) button.performScrollTo()
        button.performClick()
    }
    private fun tab(id: Int) {
        val matcher = hasText(label(id)) and hasClickAction()
        waitFor { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(matcher).performClick()
    }
    private fun waitFor(condition: () -> Boolean) = ui.waitUntil(10_000, condition)
    private fun expect(text: String) = waitFor { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun openCard(id: Uuid) = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].open(id) }
    private fun leaveCard() = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].back() }
    private fun pull() {
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("flyer-list").performTouchInput { swipeDown() }
    }
    private fun listCalls() = env.requests.count { "/overview?" in it }

    @Test fun expiredFlyerDisappearsAtPragueMidnightWithoutAnotherRequest() {
        val midnight = env.end.plusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Prague")).toInstant().toEpochMilli()
        env.now.set(midnight - 60_000)
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        tab(R.string.flyers)
        expect(env.title)
        expect(label(R.string.validity_ends_today))
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        val requests = env.requests.toList()
        val checks = env.recipeChecks.get()

        env.now.set(midnight)
        ui.mainClock.advanceTimeBy(60_000)
        expect(label(R.string.fl_empty))
        ui.onNodeWithText(env.title).assertDoesNotExist()
        assertEquals(requests, env.requests.toList())
        assertEquals(checks, env.recipeChecks.get())
    }

    private fun openSyntheticPage(): SemanticsNodeInteraction {
        env.largePage = true
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val description = label(R.string.fl_page_desc, 1, 4)
        waitFor { ui.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        return ui.onNodeWithContentDescription(description)
    }

    private fun area(page: SemanticsNodeInteraction, longPress: Boolean = false) = page.performTouchInput {
        val a = Offset(width * .20f, height * .38f)
        val b = Offset(width * .80f, height * .62f)
        down(a)
        if (longPress) advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
        moveTo(b, 80)
        up()
    }

    private fun wholePage(page: SemanticsNodeInteraction) {
        val action = page.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.CustomActions]
            .single { it.label == label(R.string.fs_whole) }
        ui.runOnIdle { assertTrue(action.action()) }
    }

    private fun assertScratchEmpty() = waitFor {
        cz.cartkit.app.cards.CardStorage.photoScratch(app).listFiles()?.isEmpty() == true
    }

    @Test fun pennyDragUsesPositionedNameAndPrice() {
        env.largePage = true
        env.testOcr = OcrPort { throw AssertionError("Unexpected OCR fallback") }
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("penny") } }
        tab(R.string.flyers)
        waitFor { storage.repo.flyers.listed("penny", "").isNotEmpty() }
        val title = storage.repo.flyers.listed("penny", "").single().name
        expect(title)
        ui.onNodeWithText(title).performClick()
        val description = label(R.string.fl_page_desc, 1, 1)
        waitFor { ui.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        area(ui.onNodeWithContentDescription(description), longPress = true)
        expect(label(R.string.fs_add))
        val draft = requireNotNull(model.editor.preview.value)
        assertEquals("Hruška", draft.name)
        assertEquals(2350L, manualPrice(draft.price))
    }

    @Test fun cropUsesProductNameAndPrintedPriceWithoutOpeningActions() {
        val printed = cz.cartkit.shared.ocr.OcrLine("12,90", cz.cartkit.shared.flyer.NormRect(.1, .1, .3, .2), 95, .2)
        env.testOcr = OcrPort { OcrOutcome.Success(cz.cartkit.shared.ocr.OcrResult(listOf(printed), 1)) }
        val page = openSyntheticPage()
        val before = env.requests.toList()
        wholePage(page)
        waitFor { model.editor.preview.value?.let { manualPrice(it.price) == 1290L } == true }
        val result = requireNotNull(model.editor.preview.value)
        assertEquals(env.productName, result.name)
        assertFalse(result.shopPrice)
        assertEquals(before, env.requests.toList())
        click(R.string.card_cancel)
    }

    @Test fun cropMarksCatalogPriceWhenPrintedPriceIsUnreadable() {
        env.testOcr = OcrPort { OcrOutcome.Failure(OcrFailure.TIMEOUT) }
        wholePage(openSyntheticPage())
        expect(label(R.string.fs_shop_price))
        val result = requireNotNull(model.editor.preview.value)
        assertEquals(env.productName, result.name)
        assertEquals(2350L, manualPrice(result.price))
    }

    @Test fun dragUsesLocalTextAndCancelDiscardsPreparedPhoto() {
        env.productPage = 4
        val page = openSyntheticPage()
        val requests = env.requests.toList()
        val logStart = "local-recognition-" + System.nanoTime()
        android.util.Log.i("CartKitTest", logStart)
        area(page, longPress = true)
        expect(label(R.string.fs_add))
        waitFor { model.editor.preview.value?.name?.contains("sušenka", ignoreCase = true) == true }
        val recognized = model.editor.preview.value?.name.orEmpty()
        assertTrue("Expected synthetic product in the OCR preview", recognized.contains("sušenka", ignoreCase = true))
        assertPrivateLog(logStart, listOf(recognized, env.productName, "imgproxy.leaflets.schwarz"))
        val original = requireNotNull(model.editor.preview.value?.photo).image.readBytes()
        click(R.string.card_cancel)
        assertScratchEmpty()
        val files = DiskFlyerImages(storage.root.resolve("flyers").toPath())
        // A pinned cache can still contain the base while the viewer displays the composite.
        val oldBase = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            oldBase.eraseColor(android.graphics.Color.BLUE)
            val out = java.io.ByteArrayOutputStream()
            assertTrue(oldBase.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out))
            files.write(files.path("lidl", "https://imgproxy.leaflets.schwarz/test/1"), out.toByteArray())
        } finally { oldBase.recycle() }
        area(page)
        expect(label(R.string.fs_add))
        assertArrayEquals(original, requireNotNull(model.editor.preview.value?.photo).image.readBytes())
        click(R.string.card_cancel)
        assertScratchEmpty()
        assertEquals(requests, env.requests.toList())
    }

    @Test fun secondDragCancelsFirstAndZoomMapsToSourcePixels() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val cancelled = CompletableDeferred<Unit>()
        env.testOcr = OcrPort {
            if (calls.incrementAndGet() == 1) {
                try { awaitCancellation() } catch (_: CancellationException) {
                    cancelled.complete(Unit)
                    OcrOutcome.Failure(OcrFailure.CANCELLED)
                }
            } else OcrOutcome.Failure(OcrFailure.TIMEOUT)
        }
        env.productPage = 4 // Exercise the OCR-only page.
        val page = openSyntheticPage()
        ui.onNodeWithContentDescription(label(R.string.fs_select)).performClick()
        page.performTouchInput {
            val delta = Offset(width / 12f, 0f)
            pinch(center - delta, center - delta * 2f, center + delta, center + delta * 2f)
        }
        page.performTouchInput { down(center); moveTo(center + Offset(1f, 1f)); up() }
        expect(label(R.string.fs_small))
        assertEquals(0, calls.get())
        area(page)
        waitFor { calls.get() == 1 }
        expect(label(R.string.fs_add))
        assertFalse(cancelled.isCompleted)
        area(page)
        expect(label(R.string.fs_manual))
        assertTrue(cancelled.isCompleted)
        assertEquals(2, calls.get())
        val bounds = page.fetchSemanticsNode().size
        val g = PageGeometry(bounds.width, bounds.height, 2000, 3000, 2.0)
        val expected = (g.crop(bounds.width * .20, bounds.height * .38, bounds.width * .80,
            bounds.height * .62) as PageGeometry.Crop.Selected).rect
        val actual = requireNotNull(model.editor.preview.value?.selection?.area)
        assertEquals(expected.left, actual.left, .002)
        assertEquals(expected.top, actual.top, .002)
        assertEquals(expected.width, actual.width, .002)
        assertEquals(expected.height, actual.height, .002)
        click(R.string.fs_add)
        waitFor { storage.repo.listItems().isNotEmpty() }
        val row = storage.repo.listItems().single()
        assertEquals(label(R.string.fs_fallback, cz.cartkit.shared.chain.ChainCatalog.entries.single { it.id == "lidl" }.name), row.text)
        assertEquals(PhotoSource.FLYER, row.photoSource)
        assertNull(row.offerPriceMinor)
    }

    @Test fun failedCropSaveRetainsEditablePreviewAndRetriesOnce() {
        val target = storage.repo.createShoppingList("Zkušební seznam", cz.cartkit.shared.ListKind.STORE,
            storeId = storage.repo.stores().single { it.name == "Sadová" }.id)
        env.testOcr = OcrPort { OcrOutcome.Failure(OcrFailure.TIMEOUT) }
        wholePage(openSyntheticPage())
        expect(label(R.string.fs_add))
        fun field(id: Int) = ui.onNode(hasSetTextAction() and hasText(label(id)))
        field(R.string.item_name).performTextReplacement("Zachovaný výřez")
        field(R.string.fs_price).performTextReplacement("23,50")
        field(R.string.item_quantity).performTextReplacement("2,5")
        expect(label(R.string.fs_target, "Sadová", target.name))
        val photo = requireNotNull(model.editor.preview.value?.photo)
        storage.repo.deleteShoppingList(target.id)
        val replacement = storage.repo.createShoppingList("Náhradní seznam")
        val add = ui.onNode(hasTestTag("save-flyer-item") and hasText(label(R.string.fs_add)) and hasClickAction())
        add.performScrollTo().performClick()
        val choose = hasText("Vybrat cílový seznam") or hasText("Choose a destination list")
        waitFor { ui.onAllNodes(choose).fetchSemanticsNodes().isNotEmpty() }
        val error = hasText("Vybraný seznam už není aktivní. Vyberte nový cíl.") or
            hasText("The selected list is no longer active. Choose a new destination.")
        ui.onNode(error).assertExists()
        add.assertIsNotEnabled()
        field(R.string.item_name).assertTextContains("Zachovaný výřez")
        field(R.string.fs_price).assertTextContains("23,50")
        assertTrue(photo.image.isFile && photo.thumb.isFile)
        assertEquals(photo, model.editor.preview.value?.photo)
        assertTrue(storage.repo.listItems().isEmpty())
        ui.onNode(choose).performScrollTo().performClick()
        ui.onNodeWithText(target.name).assertDoesNotExist()
        ui.onNodeWithText(replacement.name).performClick()
        expect(replacement.name)
        ui.onNodeWithText(label(R.string.fs_target, "Sadová", replacement.name)).assertDoesNotExist()
        add.performScrollTo().assertIsEnabled().performClick()
        expect(label(R.string.fs_added, replacement.name))
        val item = storage.repo.listItems().single()
        assertEquals(replacement.id, item.listId)
        assertEquals("Zachovaný výřez", item.text)
        assertEquals(2350L, item.offerPriceMinor)
        assertEquals("2.5", item.quantity)
        assertTrue(storage.root.resolve(requireNotNull(item.photoPath)).isFile)
        assertTrue(storage.root.resolve(requireNotNull(item.thumbnailPath)).isFile)
        assertScratchEmpty()
    }

    @Test fun openingFlyersFromAListUsesThatListAndShowReturnsToIt() {
        val target = storage.repo.createShoppingList("Výlet do kopců")
        env.largePage = true
        env.testOcr = OcrPort { OcrOutcome.Failure(OcrFailure.TIMEOUT) }
        tab(R.string.lists)
        expect(target.name)
        ui.onNodeWithText(target.name).performClick()
        ui.onNodeWithText(label(R.string.list_from_flyer)).performScrollTo().performClick()
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val page = label(R.string.fl_page_desc, 1, 4)
        waitFor { ui.onAllNodesWithContentDescription(page).fetchSemanticsNodes().isNotEmpty() }
        wholePage(ui.onNodeWithContentDescription(page))
        waitFor { model.editor.preview.value?.target == target.id }
        ui.onNode(hasSetTextAction() and hasText(label(R.string.item_name))).performTextReplacement("Ovesné vločky")
        click(R.string.fs_add)
        expect(label(R.string.fs_added, target.name))
        click(R.string.fs_show)
        expect(label(R.string.item_input))
        expect("Ovesné vločky")
        assertEquals(target.id, storage.repo.listItems().single().listId)
    }

    @Test fun accessibleCropCanBeEditedRotatedSavedAndReopenedOffline() {
        val target = storage.repo.createShoppingList("Košík")
        storage.repo.createShoppingList("Druhý seznam")
        val template = storage.repo.saveAsTemplate(target, "Šablona na víkend") { _, _ -> null }
        env.testOcr = OcrPort {
            OcrOutcome.Failure(OcrFailure.TIMEOUT)
        }
        openSyntheticPage().performTouchInput { swipeLeft() }
        val second = label(R.string.fl_page_desc, 2, 4)
        waitFor { ui.onAllNodesWithContentDescription(second).fetchSemanticsNodes().isNotEmpty() }
        val page = ui.onNodeWithContentDescription(second)
        val before = env.requests.toList()
        val logStart = "local-crop-" + System.nanoTime()
        android.util.Log.i("CartKitTest", logStart)
        wholePage(page)
        expect(label(R.string.fs_manual))
        val itemName = "Fialové preclíky"
        fun field(id: Int) = ui.onNode(hasSetTextAction() and hasText(label(id)))
        field(R.string.item_name).performTextReplacement(itemName)
        field(R.string.fs_price).performTextReplacement("19,90")
        val current = requireNotNull(model.editor.preview.value)
        assertNull(current.target)
        ui.onNodeWithText(label(R.string.list_new_for, "Sadová")).performScrollTo().performClick()
        expect(target.name)
        ui.onNodeWithText(template.name).assertDoesNotExist()
        ui.onNodeWithText(target.name).performClick()
        ui.activityRule.scenario.recreate()
        expect(target.name)
        field(R.string.item_name).assertTextContains(itemName)
        field(R.string.fs_price).assertTextContains("19,90")
        // Two activation callbacks before recomposition exercise the synchronous write guard.
        val action = ui.onNode(hasTestTag("save-flyer-item") and hasText(label(R.string.fs_add))).fetchSemanticsNode()
            .config[androidx.compose.ui.semantics.SemanticsActions.OnClick].action!!
        ui.runOnIdle { action(); action() }
        expect(label(R.string.fs_added, target.name))
        assertEquals(1, storage.repo.listItems().size)
        val saved = storage.repo.listItems().single()
        assertEquals(target.id, saved.listId)
        assertEquals(2L, saved.flyerPage)
        assertEquals(1990L, saved.offerPriceMinor)
        assertNotNull(saved.thumbnailPath)
        assertPrivateLog(logStart, listOf(itemName, "19,90", "endpoints.leaflets.schwarz", env.productName))
        assertEquals(before, env.requests.toList())
        click(R.string.fs_show)
        expect(itemName)
        val photo = ui.onNodeWithContentDescription(label(R.string.item_photo_desc, itemName))
        assertEquals(label(R.string.open_photo), photo.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
        photo.performClick()
        val inViewer = hasContentDescription(label(R.string.item_photo_desc, itemName)) and hasAnyAncestor(isDialog())
        waitFor { ui.onAllNodes(inViewer).fetchSemanticsNodes().isNotEmpty() }
        val image = ui.onNode(inViewer)
        val origin = image.fetchSemanticsNode().positionInRoot
        image.performTouchInput { doubleClick(center / 2f) }
        waitFor { image.fetchSemanticsNode().positionInRoot.x < origin.x }
        click(R.string.fs_backlink)
        waitFor { ui.onAllNodesWithContentDescription(second).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(before, env.requests.toList())
        // The list toolbar behind the photo dialog has its own Back action.
        // Since 1.1 the viewer toolbar has a Back icon; the "page gone" dialog keeps its Back text button.
        val back = label(R.string.form_back)
        val dialogBack = ui.onNode(hasAnyAncestor(isDialog()) and (hasContentDescription(back) or hasText(back)) and hasClickAction())
        dialogBack.performClick()
        val cache = storage.root.resolve("flyers")
        val pageFile = cache.resolve(DiskFlyerImages(cache.toPath()).path("lidl", "https://imgproxy.leaflets.schwarz/test/2"))
        assertTrue(pageFile.delete())
        click(R.string.fs_backlink)
        expect(label(R.string.fs_page_gone))
        ui.onNodeWithText(label(R.string.fs_open)).assertExists()
        dialogBack.performClick()
        runBlocking { env.service.clearCache() }
        click(R.string.fs_backlink)
        expect(label(R.string.fs_flyer_gone))
        assertEquals(before, env.requests.toList())
        dialogBack.performClick()
        click(R.string.item_photo_close)
        ui.onNodeWithContentDescription(label(R.string.list_more)).performClick()
        click(R.string.list_share_photos)
        expect(label(R.string.fs_share_notice))
        assertScratchEmpty()
    }

    @Test fun disabledChainInBookmarkedViewerUsesLivePreferences() = runBlocking {
        val key = FlyerKey("lidl", "", "test-one")
        env.service.refresh(key.chain, setOf(key.chain), true)
        model.view(key) { assertTrue(image(1, 720) is FlyerResult.Success) }
        val before = env.requests.toList()
        model.view(key, cachedOnly = true) {
            model.select(key.chain, false)
            assertTrue(image(1, 720) is FlyerResult.Success)
            assertTrue(image(2, 720) is FlyerResult.Failure)
            ui.runOnIdle { model.bindViewer(key); model.openActions(key) }
            val result = withTimeout(5_000) { model.actions.first { !it.loading && it.visible }.result }
            assertEquals(FlyerActions.Unavailable, result)
        }
        assertEquals(before, env.requests.toList())
    }

    @Test fun actionsAreExplicitAndProductCanBeAddedFromListAndPage() {
        val page = openSyntheticPage()
        val before = env.requests.toList()
        page.performTouchInput { click(center) }
        assertEquals(before, env.requests.toList())
        ui.onNodeWithContentDescription(label(R.string.fs_actions)).performClick()
        expect(env.productName)
        val amount = java.text.NumberFormat.getCurrencyInstance(ui.activity.resources.configuration.locales[0])
            .apply { currency = java.util.Currency.getInstance("CZK") }.format(23.50)
        ui.onNode(hasText(env.productName) and hasText(amount)).assertExists()
        ui.onNodeWithText(label(R.string.fs_filter)).performTextInput("suš")
        ui.onNodeWithText(env.productName).performClick()
        expect(label(R.string.fs_add))
        click(R.string.fs_add)
        waitFor { storage.repo.listItems().size == 1 }
        page.performTouchInput { click(center) }
        expect(label(R.string.fs_add))
        click(R.string.fs_add)
        waitFor { storage.repo.listItems().size == 2 }
        assertTrue(storage.repo.listItems().all { it.source == ItemSource.FLYER_ITEM && it.offerPriceMinor == 2350L })
        assertEquals(before.size + 1, env.requests.size)
    }

    @Test fun uncachedProductSavesWithPageLinkAndNoImageRequest() {
        env.productPage = 3
        openSyntheticPage()
        ui.onNodeWithContentDescription(label(R.string.fs_actions)).performClick()
        expect(env.productName)
        val before = env.requests.toList()
        ui.onNodeWithText(env.productName).performClick()
        expect(label(R.string.fs_add))
        click(R.string.fs_add)
        waitFor { storage.repo.listItems().size == 1 }
        val row = storage.repo.listItems().single()
        assertEquals(ItemSource.FLYER_ITEM, row.source)
        assertEquals("lidl", row.flyerChainId)
        assertEquals("test-one", row.flyerId)
        assertEquals(3L, row.flyerPage)
        assertEquals(.25, requireNotNull(row.cropLeft), 0.000001)
        assertNull(row.photoPath)
        expect(label(R.string.fs_show))
        click(R.string.fs_show)
        expect(label(R.string.fs_backlink))
        click(R.string.fs_backlink)
        expect(label(R.string.fs_page_gone))
        expect(label(R.string.fs_open))
        assertEquals(before, env.requests.toList())
    }

    @Test fun rotationDuringActionsDeliversTheSameRequestToTheNewScreen() {
        openSyntheticPage()
        val before = env.requests.size
        val release = CompletableDeferred<Unit>()
        env.holdActions = release
        try {
            ui.onNodeWithContentDescription(label(R.string.fs_actions)).performClick()
            waitFor { env.requests.size > before }
            ui.activityRule.scenario.recreate()
        } finally { release.complete(Unit) }
        expect(env.productName)
        assertEquals(before + 1, env.requests.size)
    }

    @Test fun backgroundingStopsPendingActions() {
        openSyntheticPage()
        val before = env.requests.size
        val release = CompletableDeferred<Unit>()
        env.holdActions = release
        try {
            ui.onNodeWithContentDescription(label(R.string.fs_actions)).performClick()
            waitFor { env.requests.size > before }
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            runBlocking {
                withTimeout(5_000) { model.actions.first { !it.loading && it.result == FlyerActions.Unavailable } }
            }
        } finally { release.complete(Unit) }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        expect(label(R.string.fs_unavailable))
        assertEquals(before + 1, env.requests.size)
    }

    @Test fun rotationDuringRecognitionKeepsTheCropAndOneCalculation() {
        env.productPage = 4
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        env.testOcr = OcrPort {
            calls.incrementAndGet()
            started.complete(Unit)
            release.await()
            OcrOutcome.Failure(OcrFailure.TIMEOUT)
        }
        val page = openSyntheticPage()
        try {
            wholePage(page)
            waitFor { started.isCompleted }
            ui.activityRule.scenario.recreate()
        } finally { release.complete(Unit) }
        expect(label(R.string.fs_manual))
        assertEquals(1, calls.get())
        assertNotNull(model.editor.preview.value?.photo)
        click(R.string.card_cancel)
        assertScratchEmpty()
    }

    @Test fun emptyOffersExplainAreaSelection() {
        env.productPage = 0
        openSyntheticPage()
        ui.onNodeWithContentDescription(label(R.string.fs_actions)).performClick()
        expect(label(R.string.fs_no_products))
        click(R.string.fs_select)
        ui.onNodeWithContentDescription(label(R.string.card_cancel)).assertExists()
    }

    @Test fun globusProductWithoutAreaCanBeSavedWhenThePageListIsEmpty() {
        storage.repo.selectBranch("globus", "9001", "Testov Sever")
        openCard(globus)
        expect(env.title)
        ui.onNodeWithText(env.title).performScrollTo().performClick()
        val actions = label(R.string.fs_actions)
        waitFor { ui.onAllNodesWithContentDescription(actions).fetchSemanticsNodes().isNotEmpty() }
        assertFalse(env.requests.any { "/actionProducts?" in it })
        ui.onNodeWithContentDescription(actions).performClick()
        expect(env.productName)
        ui.onNodeWithText(env.productName).performClick()
        expect(label(R.string.fs_add))
        click(R.string.fs_add)
        waitFor { storage.repo.listItems().isNotEmpty() }
        val row = storage.repo.listItems().single()
        assertEquals(ItemSource.FLYER_ITEM, row.source)
        assertNull(row.photoPath)
        assertEquals(1, env.requests.count { "/actionProducts?" in it })
    }

    @Test fun billaViewerOffersOnlyAreaSelection() {
        val billa = card("Testová prodejna", "billa")
        openCard(billa)
        expect("Testová louka")
        ui.onNodeWithText("Testová louka").performScrollTo().performClick()
        val first = label(R.string.fl_page_desc, 1, 1)
        waitFor { ui.onAllNodesWithContentDescription(first).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(label(R.string.fs_actions)).assertDoesNotExist()
        val before = env.requests.toList()
        ui.onNodeWithContentDescription(first).performTouchInput { click(center) }
        ui.onNodeWithContentDescription(label(R.string.fs_select)).performClick()
        assertEquals(before, env.requests.toList())
        assertFalse(env.requests.any { "hotspots_data" in it })
    }

    @Test fun noSelectedChainsLinksDirectlyToExpandedSettings() {
        runBlocking { env.services.preferences.edit { it[selectionKey] = emptySet() } }
        tab(R.string.flyers)
        expect(label(R.string.fl_none_selected))
        expect(label(R.string.fl_none_selected_title))
        click(R.string.fl_settings)
        waitFor { ui.onAllNodes(hasText("Sadová") and isToggleable()).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText("Sadová") and isToggleable()).assertIsOff()
        assertTrue(env.requests.isEmpty())
    }

    @Test fun offlineBeforeFirstDownloadDoesNotPromiseCachedFlyers() {
        env.offline = true
        tab(R.string.flyers)
        expect(label(R.string.fl_web))
        ui.onNodeWithText(label(R.string.fl_offline)).assertDoesNotExist()
        val message = hasText("Připojení se nezdařilo. Pro tento řetězec nejsou uložené žádné letáky.") or
            hasText("Connection failed. There are no saved flyers for this retailer.")
        ui.onNode(message).assertExists()
    }

    @Test fun tabRefreshCacheAndOfflineError() {
        val noon = java.time.ZonedDateTime.now().withHour(12).withMinute(0).withSecond(0).withNano(0)
        env.now.set(noon.toInstant().toEpochMilli())
        tab(R.string.flyers)
        expect(env.title)
        assertEquals(1, listCalls())
        val refresh = hasText(label(R.string.fl_refresh)) and hasClickAction() and isEnabled()
        waitFor { ui.onAllNodes(refresh).fetchSemanticsNodes().isNotEmpty() }
        pull()
        val deadline = noon.plusMinutes(15).format(java.time.format.DateTimeFormatter
            .ofLocalizedTime(java.time.format.FormatStyle.SHORT).withLocale(ui.activity.resources.configuration.locales[0]))
        val waitLabel = label(R.string.fl_wait, deadline)
        expect(waitLabel)
        fun tapRefresh() {
            waitFor { ui.onAllNodes(refresh).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(refresh).performScrollTo().performClick()
        }
        tapRefresh()
        expect(waitLabel)
        assertEquals(1, listCalls())
        env.now.addAndGet(16 * 60_000L)
        tapRefresh()
        waitFor { model.refreshing.value.isEmpty() && storage.repo.flyers.lastSuccess("lidl", "") == env.now.get() }
        assertEquals(2, listCalls())
        env.offline = true
        env.now.addAndGet(25 * 3_600_000L)
        tab(R.string.lists)
        tab(R.string.flyers)
        expectOnlyOverview()
        expect(label(R.string.fl_web))
        expect(env.title)
        assertEquals(3, listCalls())
    }

    @Test fun cardBarcodeAndCachedFlyerPrecedeNetworkAndCustomCardStaysLocal() {
        // Seed yesterday's cache through the actual list interpreter.
        runBlocking { env.service.refresh("lidl", setOf("lidl"), false) }
        env.now.addAndGet(25 * 3_600_000L)
        val latch = CompletableDeferred<Unit>()
        env.holdList = latch
        try {
            openCard(lidl)
            waitFor { listCalls() == 2 }
            waitFor { ui.onAllNodesWithContentDescription(label(R.string.card_barcode)).fetchSemanticsNodes().isNotEmpty() }
            expect(env.title)
        } finally { latch.complete(Unit) }
        waitFor { model.refreshing.value.isEmpty() && storage.repo.flyers.lastSuccess("lidl", "") == env.now.get() }
        leaveCard()
        waitFor { ui.onAllNodesWithText(label(R.string.fl_all)).fetchSemanticsNodes().isEmpty() }
        openCard(lidl)
        expect(env.title)
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2, listCalls())
        leaveCard()
        openCard(custom)
        expect("U studny")
        ui.onNodeWithText(label(R.string.fl_all)).assertDoesNotExist()
        assertEquals(2, listCalls())
        assertEquals(2, env.requests.size)
    }

    private fun expectOnlyOverview() {
        val message = hasText("Připojení se nezdařilo. K dispozici je jen uložený přehled letáků.") or
            hasText("Connection failed. Only the saved flyer overview is available.")
        waitFor { ui.onAllNodes(message).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun offlineListingTracksReadablePagesOverviewAndEmptyCache() {
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val firstPage = label(R.string.fl_page_desc, 1, 4)
        waitFor { ui.onAllNodesWithContentDescription(firstPage).fetchSemanticsNodes().isNotEmpty() }
        click(R.string.form_back)
        tab(R.string.lists)
        env.offline = true
        env.now.addAndGet(25 * 3_600_000L)
        tab(R.string.flyers)
        val saved = hasText("Připojení se nezdařilo. Uložené stránky letáků můžete otevřít offline.") or
            hasText("Connection failed. You can open saved flyer pages offline.")
        waitFor { ui.onAllNodes(saved).fetchSemanticsNodes().isNotEmpty() }
        tab(R.string.lists)
        val files = DiskFlyerImages(storage.root.resolve("flyers").toPath())
        // A DB path and a PNG signature still do not make a damaged file openable.
        files.write(files.path("lidl", "https://imgproxy.leaflets.schwarz/test/1"),
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 13, 10, 26, 10))
        tab(R.string.flyers)
        expectOnlyOverview()
        expect(env.title)
        ui.onNode(saved).assertDoesNotExist()
        tab(R.string.lists)
        runBlocking { env.service.clearCache() }
        tab(R.string.flyers)
        expect(label(R.string.fl_offline_empty))
        ui.onNodeWithText(env.title).assertDoesNotExist()
        assertEquals(2, listCalls())
    }

    @Test fun storeSearchPersistsAndSecondBranchSharesThrottle() {
        openCard(globus)
        expect(label(R.string.fl_choose))
        ui.onNode(hasText(label(R.string.fl_choose)) and hasClickAction()).performScrollTo().performClick()
        ui.onNodeWithText("Testov Sever").performClick()
        waitFor { env.requests.any { "/houses/9001/" in it } }
        expect(env.title)
        ui.onNode(hasText(label(R.string.fl_change)) and hasContentDescription("Globus", substring = true))
            .performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.fl_search)).performTextInput("ukazkov")
        // The chosen branch stays visible on the card behind the dialog.
        ui.onNode(hasText("Testov Sever") and hasAnyAncestor(isDialog())).assertDoesNotExist()
        ui.onNodeWithText("Ukázkov").performClick()
        waitFor { ui.onAllNodesWithText(label(R.string.fl_wait, "").trim(), substring = true).fetchSemanticsNodes().isNotEmpty() }
        expect(label(R.string.fl_branch_not_loaded))
        ui.onNodeWithText(label(R.string.fl_empty)).assertDoesNotExist()
        assertEquals("9002", storage.repo.branch("globus")?.branchId)
        ui.activityRule.scenario.recreate()
        expect("Ukázkov")
        assertEquals(1, env.requests.size)
    }

    @Test fun missingStoreKeepsSelectionAndOffersReplacementWithoutContact() {
        storage.repo.selectBranch("globus", "old-store", "Bývalá prodejna")
        openCard(globus)
        expect(label(R.string.fl_branch_gone))
        expect("Bývalá prodejna")
        expect(label(R.string.fl_change))
        assertEquals("old-store", storage.repo.branch("globus")?.branchId)
        assertTrue(env.requests.isEmpty())
    }

    @Test fun cachedPageOpensOfflineAndMissingPageShowsWebAction() {
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val firstPage = label(R.string.fl_page_desc, 1, 4)
        fun waitForPage() = waitFor { ui.onAllNodesWithContentDescription(firstPage).fetchSemanticsNodes().isNotEmpty() }
        waitForPage()
        click(R.string.form_back)
        val before = env.requests.size
        env.offline = true
        ui.onNodeWithText(env.title).performClick()
        waitForPage()
        assertEquals(before, env.requests.size)
        ui.onNodeWithContentDescription(firstPage).performTouchInput { swipeLeft() }
        expect(label(R.string.fl_offline))
        ui.onNodeWithContentDescription(label(R.string.fl_web)).assertHasClickAction()
        assertEquals(before + 1, env.requests.size)
    }

    @Test fun viewerSwipeJumpBadImagesRetryAndRotation() {
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        fun page(n: Int) = label(R.string.fl_page_desc, n, 4)
        fun waitPage(n: Int) = waitFor { ui.onAllNodesWithContentDescription(page(n)).fetchSemanticsNodes().isNotEmpty() }
        fun assertCounter(n: Int) {
            val position = ui.activity.resources.getQuantityString(R.plurals.fl_page_position, 4, n, 4)
            ui.onNodeWithContentDescription(label(R.string.fl_jump)).assertHasClickAction()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, position))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        }
        waitPage(1)
        assertCounter(1)
        assertEquals(1, env.requests.count { "/test/" in it })
        ui.onNodeWithContentDescription(page(1)).performTouchInput { swipeLeft() }
        waitPage(2)
        assertCounter(2)
        env.badPage = 4
        val viewerWindow = ui.runOnIdle { WindowInspector.getGlobalWindowViews().single { it.hasWindowFocus() } }
        click(R.string.fl_jump)
        ui.onNodeWithText(label(R.string.fl_page_number, 4)).performTextInput("4")
        click(R.string.fl_go)
        val retry = hasText(label(R.string.fl_retry)) and hasClickAction() and hasAnyAncestor(isDialog())
        fun pageFourRequests() = env.requests.count { it.endsWith("/test/4") }
        fun retryPage() {
            waitFor { ui.runOnUiThread { viewerWindow.hasWindowFocus() } }
            ui.onNode(retry).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
        }
        expect(label(R.string.fl_invalid))
        assertEquals(1, pageFourRequests())
        env.oversized = true
        env.now.addAndGet(31_000)
        // Hold the response so the second error cannot be mistaken for the first.
        val response = CompletableDeferred<Unit>()
        env.holdImage = response
        try {
            retryPage()
            waitFor { pageFourRequests() >= 2 && ui.onAllNodes(retry).fetchSemanticsNodes().isEmpty() }
            assertEquals(2, pageFourRequests())
        } finally {
            response.complete(Unit)
            env.holdImage = null
        }
        expect(label(R.string.fl_invalid))
        // After the decoder rejects the oversized image, retry must fetch fresh bytes.
        env.badPage = 0
        env.now.addAndGet(31_000)
        retryPage()
        waitPage(4)
        assertCounter(4)
        assertEquals(3, pageFourRequests())
        ui.activityRule.scenario.recreate()
        waitPage(4)
        assertEquals(3, pageFourRequests())
    }

    @Test fun viewerKeepsPageAcrossStopAndResetsOnNewOpen() {
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val first = label(R.string.fl_page_desc, 1, 4)
        val second = label(R.string.fl_page_desc, 2, 4)
        fun waitPage(desc: String) = waitFor { ui.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().isNotEmpty() }

        waitPage(first)
        ui.onNodeWithContentDescription(first).performTouchInput { swipeLeft() }
        waitPage(second)
        val requests = env.requests.toList()
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        // Advance the Compose test clock while stopped, as a Custom Tab would, so the stopped
        // content is really disposed. waitForIdleSync alone never recomposes it.
        ui.mainClock.advanceTimeBy(1_000)
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        waitPage(second)
        assertEquals(requests, env.requests.toList())

        click(R.string.form_back)
        ui.onNodeWithText(env.title).performClick()
        waitPage(first)
    }

    @Test fun pinchPreventsPagingUntilZoomIsReset() {
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(env.title).performClick()
        val first = label(R.string.fl_page_desc, 1, 4)
        waitFor { ui.onAllNodesWithContentDescription(first).fetchSemanticsNodes().isNotEmpty() }
        val page = ui.onNodeWithContentDescription(first)
        page.performTouchInput {
            val focus = Offset(centerX, centerY / 2)
            val delta = Offset(width / 12f, 0f)
            pinch(focus - delta, focus - delta * 3f, focus + delta, focus + delta * 3f)
        }
        page.performTouchInput { swipeLeft() }
        ui.onNodeWithText(label(R.string.fl_counter, 1, 4)).assertExists()
        page.performTouchInput { doubleClick() }
        page.performTouchInput { swipeLeft() }
        expect(label(R.string.fl_counter, 2, 4))
    }

    @Test fun settingsStayLocalAndExposeVerifiedDownloadedEdition() {
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect(label(R.string.fl_unconfigured))
        assertTrue(env.requests.isEmpty())
        env.enableSignedUpdate()
        tab(R.string.flyers)
        expect(env.title)
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect(label(R.string.fl_check_ok))
        val downloaded = label(R.string.fl_downloaded)
        waitFor { ui.onAllNodesWithText(downloaded, substring = true).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(2L, model.state.value.recipes?.release?.sequence)
        val count = env.requests.size
        ui.onNodeWithText(label(R.string.fl_clear)).performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.fl_clear_confirm)).assertExists()
        ui.onNode(hasText(label(R.string.fl_clear)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        waitFor { storage.repo.flyers.listed("lidl", "").isEmpty() }
        assertNotNull(storage.repo.flyers.lastSuccess("lidl", ""))
        assertEquals(count, env.requests.size)
    }

    @Test fun flyerSettingsAnnounceExpandedAndCollapsedStates() {
        tab(R.string.settings)
        val button = ui.onNode(hasText(label(R.string.fl_settings)) and hasClickAction())
        val collapsed = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Sbaleno") or
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed")
        val expanded = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Rozbaleno") or
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded")
        button.performScrollTo().assert(collapsed).performClick()
        button.assert(expanded)
        expect(label(R.string.fl_unconfigured))
        button.performScrollTo().performClick()
        button.assert(collapsed)
        ui.onNodeWithTag("flyer-store-globus").assertDoesNotExist()
    }

    @Test fun stoppedActivityCancelsItsListBeforeTheNextChain() {
        storage.repo.selectBranch("globus", "9001", "Testov Sever")
        env.holdList = CompletableDeferred()
        tab(R.string.flyers)
        waitFor { listCalls() == 1 }
        ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        runBlocking { withTimeout(5_000) { env.service.refreshing.first { it.isEmpty() } } }
        assertEquals(1, env.requests.size)
        env.holdList?.complete(Unit)
    }

    @Test fun settingsSelectionControlsRefreshAndStoreChangeOpensFilteredTab() {
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect("Sadová")
        ui.onNode(hasText("Sadová") and hasClickAction()).performScrollTo().performClick()
        waitFor { "lidl" !in model.state.value.selected }
        assertTrue(env.requests.isEmpty())
        val choose = hasText(label(R.string.fl_choose)) and hasClickAction()
        ui.onNode(choose and hasContentDescription("Kaufland", substring = true)).assertExists()
        ui.onNode(choose and hasContentDescription("Globus", substring = true)).performScrollTo().performClick()
        ui.onNodeWithText("Testov Sever").performClick()
        expect(env.title)
        expect(label(R.string.fl_all_chains))
        assertEquals(0, listCalls())
        assertEquals(1, env.requests.count { "/houses/9001/" in it })
    }

    @Test fun kauflandChoiceUsesCardBranchAndSearch() {
        openCard(card("U lípy", "kaufland"))
        expect(label(R.string.fl_choose))
        ui.onNodeWithTag("flyer-store-kaufland").performScrollTo().performClick()
        ui.onNodeWithText(label(R.string.fl_search)).performTextInput("ukazkov")
        ui.onNode(hasText("Ukázkov") and hasClickAction()).assertExists()
        ui.onNode(hasText("Testov Jih") and hasClickAction()).assertDoesNotExist()
        ui.onNode(hasSetTextAction()).performTextClearance()
        ui.onNodeWithText("Testov Jih").performClick()
        waitFor { env.requests.any { it.endsWith("store_id=9101") } }
        assertEquals("9101", storage.repo.branch("kaufland")?.branchId)
        expect(env.title + " – Jih")
    }

    private fun withBrowser(missing: Boolean = false, test: (List<Intent>) -> Unit) {
        val seen = CopyOnWriteArrayList<Intent>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_VIEW) return null
                seen += Intent(intent)
                if (missing) throw ActivityNotFoundException()
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try { test(seen) } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun cardAndTabShowOnlyOwnedWebChainsAndMissingEdition() {
        val ids = listOf("albert", "tesco", "dm", "teta")
        val cards = ids.associateWith { card("Testov $it", it) }
        env.activateWithoutTeta()
        runBlocking { for (id in IN_APP_FLYER_CHAINS) model.select(id, false) }
        withBrowser { intents ->
            for ((index, id) in ids.withIndex()) {
                openCard(cards.getValue(id))
                val button = if (id == "dm") R.string.fl_dm_web else R.string.fl_web
                expect(label(button))
                if (id == "teta") expect(label(R.string.fl_missing_recipe, 3))
                ui.onNodeWithContentDescription(label(button)).performScrollTo().performClick()
                waitFor { intents.size == index + 1 }
                assertEquals(Intent.ACTION_VIEW, intents.last().action)
                assertEquals(runBlocking { withContext(Dispatchers.IO) { model.webUrl(id) } }, intents.last().dataString)
                if (id == "dm") assertEquals("https://www.dm.cz/vyprodej", intents.last().dataString)
                leaveCard()
            }
        }
        openCard(custom)
        expect("U studny")
        ui.onNodeWithText(label(R.string.fl_web)).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.fl_kupi_open)).assertDoesNotExist()
        leaveCard()
        tab(R.string.flyers)
        expect(label(R.string.fl_web_only))
        for (id in ids) expect("Testov $id")
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect(label(R.string.fl_diagnostics))
        expect(label(R.string.fl_missing_recipe, 3))
        val missing = model.state.value.chains.single { it.id == "teta" }
        assertEquals(RefreshReason.MISSING_RECIPE, missing.automatic.reason)
        assertEquals(RefreshReason.MISSING_RECIPE, missing.manual.reason)
        assertTrue(env.requests.isEmpty())
    }

    @Test fun webTabFiltersByCardAndSettingsOfferSevenChoices() {
        card("U kašny", "albert")
        tab(R.string.flyers)
        expect(label(R.string.fl_web_only))
        expect("U kašny")
        ui.onNodeWithText("Tesco").assertDoesNotExist()
        ui.onNodeWithText(label(R.string.fl_dm_web)).assertDoesNotExist()
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect(label(R.string.fl_dm_web))
        val choices = model.state.value.chains.filter { it.hasRecipe }
        assertEquals(7, choices.size)
        for (row in choices) ui.onNode(hasText(row.name) and hasClickAction()).assertExists()
        ui.onNodeWithTag("flyer-store-kaufland").assertExists()
        expect("Tesco")
        expect(label(R.string.fl_web_only))
    }

    @Test fun kupiUsesExternalViewAndRespectsPersistentSetting() {
        runBlocking { model.select("lidl", false) }
        openCard(lidl)
        expect(label(R.string.fl_kupi_open))
        fun tap() = ui.onNodeWithContentDescription(label(R.string.fl_kupi_open)).performScrollTo().performClick()
        withBrowser { intents ->
            tap()
            waitFor { intents.size == 1 }
            assertEquals(Intent.ACTION_VIEW, intents.single().action)
            assertEquals("https://www.kupi.cz/slevy/lidl", intents.single().dataString)
            assertNull(intents.single().extras)
        }
        withBrowser(missing = true) { intents ->
            tap()
            expect(label(R.string.fl_no_browser))
            assertEquals(1, intents.size)
        }
        leaveCard()
        tab(R.string.settings)
        ui.onNodeWithText(label(R.string.fl_settings)).performScrollTo().performClick()
        expect(label(R.string.fl_kupi_setting))
        ui.onNodeWithContentDescription(label(R.string.fl_kupi_setting)).performScrollTo().performClick()
        waitFor { !model.state.value.showKupi }
        tab(R.string.cards)
        openCard(lidl)
        expect(label(R.string.fl_disabled))
        ui.onNodeWithText(label(R.string.fl_kupi_open)).assertDoesNotExist()
        assertTrue(env.requests.isEmpty())
    }

    @Test fun refreshAndTransportFailureKeepProcessLogPrivate() {
        storage.repo.selectBranch("globus", env.privateBranch, "Testov Západ")
        runBlocking {
            val loaded = env.service.refresh("globus", setOf("globus"), false) as RefreshOutcome.Finished
            assertEquals(env.title, (loaded.result as FlyerResult.Success).value.single().name)
            env.now.addAndGet(16 * 60_000L)
            env.offline = true
            val rejected = env.service.refresh("globus", setOf("globus"), true) as RefreshOutcome.Finished
            val error = rejected.result as FlyerResult.Failure
            assertEquals(FailureKind.NETWORK, error.kind)
            assertFalse(error.contacted)
        }
        val start = "kaufland-log-" + System.nanoTime()
        android.util.Log.i("CartKitTest", start)
        storage.repo.selectBranch("kaufland", "9101", "Testov Jih")
        runBlocking {
            env.offline = false
            val loaded = env.service.refresh("kaufland", setOf("kaufland"), false) as RefreshOutcome.Finished
            assertEquals(env.title + " – Jih", (loaded.result as FlyerResult.Success).value.single().name)
            env.offline = true
            env.now.addAndGet(16 * 60_000L)
            val failed = env.service.refresh("kaufland", setOf("kaufland"), true) as RefreshOutcome.Finished
            assertEquals(FailureKind.NETWORK, (failed.result as FlyerResult.Failure).kind)
        }
        assertEquals(2, env.requests.count { "/houses/" in it })
        assertEquals(2, env.requests.count { it.endsWith("store_id=9101") })
        assertPrivateLog(start, listOf("www.globus.cz", env.title, "Testov Západ", env.privateBranch,
            "endpoints.leaflets.schwarz", "Testov Jih", "store_id=9101"), checkBranch = true)
    }

    private fun assertPrivateLog(start: String, forbidden: List<String>, checkBranch: Boolean = false) {
        val witness = "process-log-" + System.nanoTime()
        android.util.Log.i("CartKitTest", witness)
        val proc = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "raw", "--pid=" + Process.myPid()))
        try {
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, proc.waitFor())
            assertTrue(witness in output)
            assertTrue(start in output)
            val interval = output.substringAfter(start).substringBefore(witness)
            if (checkBranch) assertFalse(Regex("""(?<![0-9])9101(?![0-9])""").containsMatchIn(interval))
            for (marker in forbidden)
                assertFalse("Unexpected flyer data in process log", marker in if (checkBranch) output else interval)
        } finally { proc.destroy() }
    }
}
