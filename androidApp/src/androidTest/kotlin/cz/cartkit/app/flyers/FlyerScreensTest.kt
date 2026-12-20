package cz.cartkit.app.flyers

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Process
import androidx.activity.compose.setContent
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.appearanceStore
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.Page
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
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.flow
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
    /** Closing a viewer needs the test thread to keep Compose running while the block waits for its lock. */
    private fun awaitIo(block: suspend () -> Unit) {
        val job = CoroutineScope(Dispatchers.IO).async { block() }
        try { waitFor { job.isCompleted } } finally { job.cancel() }
        runBlocking { job.await() }
    }
    private fun expect(text: String) = waitFor { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun openCard(id: Uuid) = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].open(id) }
    private fun leaveCard() = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java].back() }
    private fun pull() {
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("flyer-list").performTouchInput { swipeDown() }
    }
    private fun listCalls() = env.requests.count { "/overview?" in it }

    @Test fun downloadedSearchResolvesSparsePagesWithoutBookmarkMode() {
        env.pageNumbers = listOf(2, 7)
        env.productPage = 7
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        tab(R.string.flyers)
        expect(env.title)
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        val key = FlyerKey("lidl", "", "test-one")
        runBlocking {
            env.service.withViewer(key) { /* Cache only the page descriptions. */ }
            env.unnumberedProduct = true
            val result = FlyerItemsLoader(env.service).load(key, ItemsTrigger.USER_FLYER_ACTIONS) as FlyerActions.Available
            assertNull(result.items.single().page)
            env.unnumberedProduct = false
        }
        val requests = env.requests.toList()
        ui.onNodeWithContentDescription(label(R.string.fl_search_downloaded)).performClick()
        expect(label(R.string.fl_search_help))
        expect(label(R.string.fl_search_coverage, 1, 1))
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("sedma")
        expect("Sedmá zahrada")
        expect("Lidl · ${env.title}")
        assertEquals(requests, env.requests.toList())
        ui.onNode(hasText("Sedmá zahrada") and hasClickAction()).performClick()
        val second = label(R.string.fl_page_desc, 2, 2)
        waitFor { ui.onAllNodesWithContentDescription(second).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(env.requests.any { it.endsWith("/test/7") })
        ui.onNode(hasClickAction() and hasContentDescription(label(R.string.form_back)) and
            hasAnyAncestor(hasAnyDescendant(hasContentDescription(label(R.string.fl_jump))))).performClick()
        field.performTextReplacement("susenka")
        expect(env.productName)
        ui.onNode(hasText(env.productName) and hasClickAction()).performClick()
        val first = label(R.string.fl_page_desc, 1, 2)
        waitFor { ui.onAllNodesWithContentDescription(first).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(env.requests.any { it.endsWith("/test/2") })
    }

    @Test fun emptyCacheFailureAndFirstSuccessfulEmptyResponseHaveDifferentBaselines() = runBlocking {
        val prefs = env.services.seen
        val row = FlyerMeta("shared/id", env.title, "2026-12-01", "2026-12-10", null)
        val day = "2026-12-04"
        suspend fun inspect(chain: String, branch: String, rows: List<FlyerMeta>, success: Boolean) =
            prefs.newFlyers(chain, branch, rows, 2L.takeIf { success }, day)
        // Neither the initial read nor a failure receipt contains a success timestamp.
        env.offline = true
        model.read()
        model.refresh(setOf("lidl")) { _, _ -> }
        assertNull(storage.repo.flyers.lastSuccess("lidl", ""))
        assertTrue(inspect("lidl", "", listOf(row), true).isEmpty())
        // Now try a previously unseen branch through the real foreground publication path.
        model.choose("kaufland", model.state.value.chains.single { it.id == "kaufland" }.stores!!.stores.first())
        model.select("kaufland", true)
        env.offline = false
        env.sourceIds = emptyList()
        model.refresh(setOf("kaufland")) { _, _ -> }
        assertNotNull(storage.repo.flyers.lastSuccess("kaufland", "9101"))
        env.sourceIds = listOf("test-one")
        env.now.addAndGet(86_400_000)
        model.refresh(setOf("kaufland")) { _, _ -> }
        assertEquals(setOf("test-one"), model.state.value.chains.single { it.id == "kaufland" }.newIssues)
        assertTrue(inspect("globus", "north", emptyList(), true).isEmpty())
        assertEquals(setOf(row.id), inspect("globus", "north", listOf(row), true))
        prefs.markFlyerOpened("globus", "north", row)
        val renewed = row.copy(token = "new", cover = "https://example.invalid/cover")
        assertTrue(inspect("globus", "north", listOf(renewed), true).isEmpty())
        assertEquals(setOf(row.id), inspect("globus", "north", listOf(renewed.copy(from = day)), true))
        assertTrue(inspect("globus", "south", listOf(row), true).isEmpty())
        assertTrue(inspect("rossmann", "", listOf(row), true).isEmpty())
        prefs.awaitFirstFlyerList("rossmann", "", 2L)
        assertTrue(inspect("rossmann", "", listOf(row), true).isEmpty())
        val firstDownload = row.copy(id = "fresh")
        assertTrue(prefs.newFlyers("rossmann", "", listOf(firstDownload), 3L, day).isEmpty())
        assertEquals(setOf("later"), prefs.newFlyers("rossmann", "", listOf(row.copy(id = "later")), 4L, day))
        prefs.newFlyers("globus", "north", emptyList(), null, "2026-12-11")
        assertFalse(prefs.data.first().asMap().containsValue(row.to))
        assertEquals(setOf(row.id), inspect("globus", "north", listOf(row), true))
    }

    @Test fun unreadableBadgeStoreLeavesTheOverviewAndViewerUsable() = runBlocking {
        env.service.refresh("lidl", setOf("lidl"), manual = false)
        val key = FlyerKey("lidl", "", "test-one")
        env.service.withViewer(key) {}
        val store = object : DataStore<Preferences> by env.services.seen {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences =
                throw java.io.IOException("badge")
        }
        val model = FlyersViewModel(env.now::get) { env.services.copy(seen = store) }
        model.read()
        val row = model.state.value.chains.single { it.id == "lidl" }
        assertEquals(env.title, row.rows.single().name)
        assertTrue(row.newIssues.isEmpty())
        ui.runOnIdle { model.bindViewer(key) }
        model.view(key, cachedOnly = true) { pages ->
            assertEquals(listOf(1, 2, 3, 4), (pages as FlyerResult.Success).value.map { it.number })
        }
        ui.runOnIdle { model.closeViewer() }
    }

    @Test fun newCoverIsAnnouncedOnCardAndTabUntilTheViewerOpens() {
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        tab(R.string.flyers)
        expect(env.title)
        ui.onNodeWithText(label(R.string.fl_new)).assertDoesNotExist()
        waitFor { ui.onAllNodesWithTag("flyer-list").fetchSemanticsNodes().isNotEmpty() }
        env.sourceIds = listOf("second")
        env.now.addAndGet(86_400_000)
        runBlocking { model.refresh(setOf("lidl")) { _, _ -> } }
        val badge = hasClickAction() and hasText(env.title) and hasText(label(R.string.fl_new))
        waitFor { ui.onAllNodes(badge).fetchSemanticsNodes().isNotEmpty() }
        tab(R.string.cards)
        openCard(lidl)
        ui.onNode(badge).performScrollTo().performClick()
        waitFor { model.state.value.chains.single { it.id == "lidl" }.newIssues.isEmpty() }
        ui.onNode(hasContentDescription(label(R.string.form_back)) and hasAnyAncestor(isDialog())).performClick()
        awaitIo {
            model.clearCache()
            env.sourceIds = listOf("second", "third")
            env.now.addAndGet(86_400_000)
            model.refresh(setOf("lidl")) { _, _ -> }
        }
        val reloaded = model.state.value.chains.single { it.id == "lidl" }
        assertEquals(setOf("second", "third"), reloaded.rows.map { it.id }.toSet())
        assertEquals(setOf("third"), reloaded.newIssues)
    }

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
        waitFor { ui.onAllNodesWithContentDescription(label(R.string.item_input)).fetchSemanticsNodes().isNotEmpty() }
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
        val radio = SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.Role,
            androidx.compose.ui.semantics.Role.RadioButton)
        ui.onNode(hasText(label(R.string.list_new_for, "Sadová")) and radio).assertIsSelected()
        ui.onNode(hasText(target.name) and radio).assertIsNotSelected()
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
        // A restored item can link to an issue that this phone has not opened yet.
        runBlocking {
            env.services.seen.edit { prefs ->
                prefs.asMap().keys.filter { it.name.startsWith("seen/") }.forEach { prefs.remove(it) }
            }
            model.read()
        }
        assertEquals(setOf("test-one"), model.state.value.chains.single { it.id == "lidl" }.newIssues)
        click(R.string.fs_backlink)
        waitFor { ui.onAllNodesWithContentDescription(second).fetchSemanticsNodes().isNotEmpty() }
        waitFor { model.state.value.chains.single { it.id == "lidl" }.newIssues.isEmpty() }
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
        val targetId = storage.repo.listItems().map { it.listId }.distinct().single()
        expect(label(R.string.list_added_duplicate, requireNotNull(storage.repo.shoppingList(targetId)).name))
        expect(label(R.string.fs_show))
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
                val button = if (id == "teta") R.string.fl_web else R.string.fl_short_web
                expect(label(button))
                if (id == "teta") expect(label(R.string.fl_missing_recipe, 3))
                val description = if (id == "teta") label(button) else label(R.string.fl_web_for, label(button), "Testov $id")
                ui.onNodeWithContentDescription(description).performScrollTo().performClick()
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
        ui.onNodeWithText(label(R.string.fl_short_web)).assertDoesNotExist()
        ui.onNodeWithText(label(R.string.fl_short_screenshot)).assertDoesNotExist()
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

    @Test fun compactWebActionsWrapAtDoubleFontScaleAndOpenTheCard() {
        val store = "Zkušební samoobsluha"
        val id = card(store, "albert")
        cz.cartkit.app.cards.CardStorage.changed()
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        waitFor { cards.state.value.rows.any { it.card.id == id } }
        runBlocking { env.services.preferences.edit { it[selectionKey] = emptySet() } }
        tab(R.string.flyers)
        expect(store)
        ui.onNodeWithContentDescription(label(R.string.open_card)).performScrollTo().performClick()
        waitFor { cards.state.value.page == cz.cartkit.app.cards.Page.DETAIL && cards.state.value.selected == id }
        ui.onNodeWithContentDescription(label(R.string.fl_web_for, label(R.string.fl_short_web), store))
            .performScrollTo().assertIsDisplayed()

        val opened = java.util.concurrent.atomic.AtomicReference<String>()
        val picked = java.util.concurrent.atomic.AtomicInteger()
        ui.runOnIdle {
            ui.activity.setContent {
                val density = Density(LocalDensity.current.density, fontScale = 2f)
                CompositionLocalProvider(LocalDensity provides density) {
                    var detail by remember { mutableStateOf(false) }
                    cz.cartkit.app.ui.theme.NakupyTheme(cz.cartkit.app.Appearance(), false) {
                        Column(Modifier.width(270.dp).then(if (detail) Modifier.verticalScroll(rememberScrollState()) else Modifier)) {
                            FlyerListing("albert", false, all = if (detail) ({ _: String -> }) else null,
                                screenshot = { picked.incrementAndGet() }, openCard = {
                                    opened.set(it)
                                    detail = true
                                })
                        }
                    }
                }
            }
        }
        val web = label(R.string.fl_short_web)
        val screenshot = label(R.string.fl_short_screenshot)
        val webButton = ui.onNodeWithContentDescription(label(R.string.fl_web_for, web, store))
        val pickButton = ui.onNodeWithContentDescription(label(R.string.fl_web_for, screenshot, store))
        expect(store)
        ui.onAllNodesWithText(store).assertCountEquals(1)
        for (detail in listOf(false, true)) {
            if (detail) {
                ui.onNodeWithContentDescription(label(R.string.open_card)).performScrollTo().performClick()
                assertEquals("albert", opened.get())
                ui.onNodeWithText(store).assertDoesNotExist()
            }
            webButton.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            pickButton.performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            val first = webButton.fetchSemanticsNode().boundsInRoot
            val second = pickButton.fetchSemanticsNode().boundsInRoot
            assertTrue(first.bottom <= second.top || first.right <= second.left)
            pickButton.performClick()
        }
        assertEquals(2, picked.get())
    }

    @Test fun webTabFiltersByCardAndSettingsOfferSevenChoices() {
        card("U kašny", "albert")
        tab(R.string.flyers)
        expect(label(R.string.fl_web_only))
        expect("U kašny")
        ui.onNodeWithText("Tesco").assertDoesNotExist()
        val dm = cz.cartkit.shared.chain.ChainCatalog.entries.single { it.id == "dm" }.name
        for (action in listOf(R.string.fl_short_web, R.string.fl_short_screenshot))
            ui.onNodeWithContentDescription(label(R.string.fl_web_for, label(action), dm)).assertDoesNotExist()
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

    @Test fun backFromFlyersDuringCardOpenLeavesWalletOnGrid() {
        val cards = ui.runOnIdle { ViewModelProvider(ui.activity)[CardsViewModel::class.java] }
        synchronized(CardStorage) {
            for (id in listOf(globus, custom)) {
                storage.repo.markCardUsed(id)
                storage.repo.editCard(id) { it.copy(lastUsedAt = 1_000L) }
            }
            CardStorage.changed()
        }
        val before = storage.walletUsage()
        assertNull(before.lastUsedAt.getValue(lidl))
        assertNull(before.openings[lidl.toString()])
        assertEquals(lidl, before.recentOrder.last())
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        waitFor { ui.onAllNodesWithTag("cards-grid").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("cards-grid").assertIsDisplayed()
        tab(R.string.flyers)
        expect(env.title)
        val button = ui.onNode(hasContentDescription(label(R.string.open_card)) and hasClickAction())
        val open = requireNotNull(button.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        ui.runOnIdle {
            synchronized(CardStorage) {
                open()
                assertTrue(cards.state.value.busy)
                ui.activity.onBackPressedDispatcher.onBackPressed()
            }
        }
        waitFor { !cards.state.value.busy }
        ui.runOnIdle {
            assertEquals(Page.GRID, cards.state.value.page)
            assertNull(cards.state.value.selected)
        }
        ui.onNodeWithTag("cards-grid").assertIsDisplayed()
        assertEquals(before, storage.walletUsage())
        ui.onNodeWithTag("frequent-cards").assertDoesNotExist()

        // This is the first accepted use of the third store.
        tab(R.string.flyers)
        expect(env.title)
        button.performScrollTo().performClick()
        waitFor { cards.state.value.selected == lidl && !cards.state.value.busy }
        ui.onNode(hasText(label(R.string.cards)) and hasClickAction()).assertIsSelected()
        assertEquals(Page.DETAIL, cards.state.value.page)
        ui.onNodeWithContentDescription(label(R.string.card_more_actions)).assertIsDisplayed()
        assertNull(cards.state.value.previousUse)
        ui.onNodeWithText(label(R.string.card_used_today)).assertDoesNotExist()
        val after = storage.walletUsage()
        assertEquals(before.openings + (lidl.toString() to 1L), after.openings)
        assertNotNull(after.lastUsedAt.getValue(lidl))
        assertEquals(lidl, after.recentOrder.first())
        ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor { ui.onAllNodesWithTag("frequent-cards").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithTag("frequent-cards").assertIsDisplayed()
    }

    @Test fun openingSearchCancelsPendingCardOpen() {
        val models = ui.runOnIdle { ViewModelProvider(ui.activity) }
        val cards = ui.runOnIdle { models[CardsViewModel::class.java] }
        val nav = ui.runOnIdle { models[cz.cartkit.app.HomeNavigation::class.java] }
        runBlocking { env.services.preferences.edit { it[selectionKey] = setOf("lidl") } }
        tab(R.string.flyers)
        expect(env.title)
        val before = storage.walletUsage()
        fun click(description: Int) = requireNotNull(ui.onNode(hasContentDescription(label(description)) and hasClickAction())
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val open = click(R.string.open_card)
        val search = click(R.string.fl_search_downloaded)
        ui.runOnIdle {
            synchronized(CardStorage) {
                open()
                assertTrue(cards.state.value.busy)
                search()
            }
        }
        waitFor { !cards.state.value.busy }
        ui.runOnIdle {
            assertEquals(cz.cartkit.app.Tab.FLYERS, nav.tab.value)
            assertEquals(Page.GRID, cards.state.value.page)
            assertNull(cards.state.value.selected)
        }
        ui.onNode(hasSetTextAction()).assertIsDisplayed()
        assertEquals(before, storage.walletUsage())
    }

    @Test fun pickingScreenshotCancelsPendingCardOpen() {
        synchronized(CardStorage) { card("U kašny", "albert"); CardStorage.changed() }
        runBlocking { for (id in IN_APP_FLYER_CHAINS) model.select(id, false) }
        val models = ui.runOnIdle { ViewModelProvider(ui.activity) }
        val cards = ui.runOnIdle { models[CardsViewModel::class.java] }
        val nav = ui.runOnIdle { models[cz.cartkit.app.HomeNavigation::class.java] }
        waitFor { cards.state.value.rows.any { it.store.chainId == "albert" } }
        tab(R.string.flyers)
        val description = label(R.string.fl_web_for, label(R.string.fl_short_screenshot), "U kašny")
        waitFor { ui.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }
        val before = storage.walletUsage()
        fun click(description: String) = requireNotNull(ui.onNode(hasContentDescription(description) and hasClickAction())
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        val open = click(label(R.string.open_card))
        val pick = click(description)
        cz.cartkit.app.lists.withCancelledPhotoPicker { launches ->
            ui.runOnIdle {
                synchronized(CardStorage) {
                    open()
                    assertTrue(cards.state.value.busy)
                    pick()
                }
            }
            waitFor { !cards.state.value.busy }
            assertEquals(1, launches.get())
        }
        ui.runOnIdle {
            assertEquals(cz.cartkit.app.Tab.FLYERS, nav.tab.value)
            assertEquals(Page.GRID, cards.state.value.page)
            assertNull(cards.state.value.selected)
        }
        assertEquals(before, storage.walletUsage())
    }

    @Test fun searchKeepsItsVisibleRowDuringReplacementAndHidesHitsFromAnotherQuery() {
        runBlocking {
            env.services.preferences.edit { it[selectionKey] = setOf("lidl") }
            model.read()
        }
        val meta = FlyerMeta("issue", "Původní", "2026-12-01", "2099-12-31", null)
        val state = model.state.value
        val screen = mutableStateOf(state.copy(chains = state.chains.map {
            if (it.id == "lidl") it.copy(rows = listOf(meta)) else it
        }))
        val day = mutableStateOf("2026-12-10")
        data class Request(val branches: Map<String, String>, val query: String,
                           val replies: Channel<FlyerSearchResult> = Channel(Channel.UNLIMITED))
        val requests = CopyOnWriteArrayList<Request>()
        ui.runOnIdle {
            ui.activity.setContent {
                cz.cartkit.app.ui.theme.NakupyTheme(cz.cartkit.app.Appearance(), false) {
                    SearchContent(model, screen.value, day.value, observe = { branches, query, _ -> flow {
                        val call = Request(branches, query)
                        requests += call
                        try { for (result in call.replies) emit(result) }
                        finally { call.replies.cancel() }
                    } }) {}
                }
            }
        }
        fun request(query: String, chains: Set<String>): Request {
            waitFor { requests.any { it.query == query && it.branches.keys == chains } }
            return requests.last { it.query == query && it.branches.keys == chains }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performTextReplacement("máslo")
        val call = request("máslo", setOf("lidl"))
        val key = FlyerKey("lidl", "", "issue")
        val hits = (1..40).map { FlyerSearchHit(key, "Původní", "Máslo $it", it, null, "page/$it") }
        call.replies.trySend(FlyerSearchResult(hits, 1, 1, false)).getOrThrow()
        expect("Máslo 1")
        val scroll = ui.onNode(hasScrollToIndexAction())
        scroll.performScrollToIndex(20)
        val anchor = ui.onNodeWithText("Máslo 20")
        val top = anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        ui.runOnIdle { screen.value = screen.value.copy(bytes = screen.value.bytes + 1) }
        ui.waitForIdle()
        assertEquals(1, requests.count { it.query == "máslo" })
        ui.runOnIdle { screen.value = screen.value.copy(selected = setOf("lidl", "teta")) }
        val replacement = request("máslo", setOf("lidl", "teta"))
        assertEquals(top, anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        val inserted = hits.first().copy(label = "Máslo nové", entryId = "new")
        replacement.replies.trySend(FlyerSearchResult((listOf(inserted) + hits).map {
            it.copy(flyerName = "Doplněno")
        }, 1, 1, false)).getOrThrow()
        expect("Lidl · Doplněno")
        assertEquals(top, anchor.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top, 1f)
        scroll.performScrollToIndex(0)
        expect("Máslo nové")
        ui.runOnIdle { day.value = "2026-12-11" }
        waitFor { requests.count { it.query == "máslo" && "teta" in it.branches } == 2 }
        ui.onNodeWithText("Máslo nové").assertDoesNotExist()
        val nextDay = requests.last()
        nextDay.replies.trySend(FlyerSearchResult(hits, 1, 1, false)).getOrThrow()
        expect("Máslo 1")
        ui.runOnIdle { screen.value = screen.value.copy(selected = setOf("teta")) }
        request("máslo", setOf("teta"))
        ui.onNodeWithText("Máslo 1").assertDoesNotExist()
        ui.runOnIdle { screen.value = screen.value.copy(selected = setOf("lidl", "teta")) }
        waitFor { requests.count { it.query == "máslo" && it.branches.keys == setOf("lidl", "teta") } == 3 }
        requests.last().replies.trySend(FlyerSearchResult(hits, 1, 1, false)).getOrThrow()
        expect("Máslo 1")
        field.performTextReplacement("čaj")
        request("čaj", setOf("lidl", "teta"))
        ui.onNodeWithText("Máslo 1").assertDoesNotExist()

        fun selectStore(id: String) {
            val branch = storage.repo.selectBranch("globus", id, "Testov")
            ui.runOnIdle {
                screen.value = screen.value.copy(selected = setOf("globus"), chains = screen.value.chains.map {
                    if (it.id == "globus") it.copy(branch = branch, rows = listOf(meta)) else it
                })
            }
        }
        selectStore("9001")
        val north = request("čaj", setOf("globus"))
        val tea = FlyerSearchHit(FlyerKey("globus", "9001", meta.id), meta.name, "Čaj Sever", 2, null, "page/2")
        north.replies.trySend(FlyerSearchResult(listOf(tea), 1, 1, false)).getOrThrow()
        expect("Čaj Sever")
        selectStore("9002")
        waitFor { requests.any { it.branches == mapOf("globus" to "9002") } }
        ui.onNodeWithText("Čaj Sever").assertDoesNotExist()
    }

}
