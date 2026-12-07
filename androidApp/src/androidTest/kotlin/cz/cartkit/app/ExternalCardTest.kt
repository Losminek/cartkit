package cz.cartkit.app

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.*
import cz.cartkit.app.lists.*
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.nav.*
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.model.Card
import java.io.File
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExternalCardTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val ui = createEmptyComposeRule()
    private lateinit var card: Card
    private lateinit var second: Card
    private val storage = ListStorageRule { repo ->
        val store = repo.createStore("U Studánky", 0xff317567)
        card = repo.createCard(store.id, "001", "CODE_128", "001")
        second = repo.createCard(store.id, "002", "CODE_128", "002")
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var model: CardsViewModel
    private val boost = booleanPreferencesKey("card_brightness")
    private var originalBoost: Boolean? = null

    @Before fun saveSettings() {
        originalBoost = runBlocking { app.appearanceStore.data.first()[boost] }
        setBoost(true)
    }
    private fun setBoost(value: Boolean) { runBlocking { app.appearanceStore.edit { it[boost] = value } } }
    @After fun close() {
        if (::scenario.isInitialized) scenario.close()
        runBlocking { app.appearanceStore.edit { prefs ->
            originalBoost?.let { prefs[boost] = it } ?: prefs.remove(boost)
        } }
    }

    private fun intent(action: String, raw: String? = null) =
        Intent(app, MainActivity::class.java).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { if (raw != null) putExtra(CARD_ID, raw) }

    private fun launch(input: Intent = intent(Intent.ACTION_MAIN)) {
        scenario = ActivityScenario.launch<MainActivity>(input)
        scenario.onActivity { model = ViewModelProvider(it)[CardsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.rows.isNotEmpty() }
    }

    private fun deliver(input: Intent) {
        scenario.onActivity { instrumentation.callActivityOnNewIntent(it, input) }
    }
    private fun see(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
    private fun brightness(): Float {
        var result = Float.NaN
        scenario.onActivity { result = it.window.attributes.screenBrightness }
        return result
    }
    private fun currentCard() = synchronized(CardStorage) { storage.repo.cards().single { it.id == card.id } }
    private fun snapshot() = synchronized(CardStorage) { storage.repo.snapshot() }
    private fun waitForPage(page: Page) {
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.page == page }
    }

    @Test fun openBoostsAndBackRestoresBrightness() {
        launch()
        see(app.getString(R.string.card_add))
        val before = brightness()
        deliver(CardLaunch(card.id).intent(app))
        see(card.number)
        assertEquals(1f, brightness(), 0f)
        assertNotNull(currentCard().lastUsedAt)
        assertEquals(card.rev + 1, currentCard().rev)
        scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        see(app.getString(R.string.card_add))
        assertEquals(before, brightness(), 0f)
    }

    @Test fun openingCardAtMaximumRevisionShowsItsBarcode() {
        val edge = card.copy(rev = 1L shl 53)
        synchronized(CardStorage) {
            val repo = storage.repo
            val incoming = repo.snapshot().let { data ->
                data.copy(cards = data.cards.map { if (it.id == card.id) edge else it })
            }
            repo.restore(repo.preview(incoming, true), "max-rev", true) { }
        }
        launch(CardLaunch(card.id).intent(app))
        waitForPage(Page.DETAIL)
        see(card.number)
        val barcode = app.getString(R.string.card_barcode)
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(barcode).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription(barcode).assertIsDisplayed()
        assertEquals(edge.id, model.state.value.selected)
        assertEquals(edge, currentCard())
    }

    @Test fun coldCardLaunchIsNotReplayedOnRecreation() {
        launch(CardLaunch(card.id).intent(app))
        see(card.number)
        val before = snapshot()
        scenario.recreate()
        see(card.number)
        assertEquals(before, snapshot())
    }

    @Test fun deletedForeignAndMalformedGoToGridWithoutWrites() {
        synchronized(CardStorage) { storage.repo.deleteCard(second.id) }
        launch()
        for (raw in listOf(second.id.toString(), Uuid.random().toString(), "neplatne-id", null)) {
            deliver(CardLaunch(card.id).intent(app))
            see(card.number)
            val before = snapshot()
            deliver(intent(OPEN_CARD, raw))
            see(app.getString(R.string.card_add))
            assertEquals(before, snapshot())
        }
    }

    @Test fun disabledBoostPreservesWindow() {
        setBoost(false)
        launch()
        see(app.getString(R.string.card_add))
        val before = brightness()
        deliver(CardLaunch(card.id).intent(app))
        see(card.number)
        assertEquals(before, brightness(), 0f)
    }

    @Test fun coldNewListOpensDialogWithoutWriting() {
        val before = snapshot()
        launch(intent(NEW_LIST).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        lateinit var lists: ListsViewModel
        scenario.onActivity { lists = ViewModelProvider(it)[ListsViewModel::class.java] }
        ui.waitUntil(10_000) { lists.state.value.dialog == ListDialog.New() }
        see(app.getString(R.string.list_name))
        assertEquals(before, snapshot())
    }

    @Test fun coldAddCardStartsWithStoreWithoutWriting() {
        val before = snapshot()
        launch(intent(ADD_CARD).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        see(app.getString(R.string.choose_store))
        assertEquals(before, snapshot())
    }

    @Test fun saveDrainsOnlyNewestPendingTargetOnce() {
        launch()
        scenario.onActivity {
            model.begin()
            model.form()
            model.field { it.copy(name = "Za mostem", number = "003", format = BarcodeFormat.CODE_128) }
            model.save()
            assertTrue(model.state.value.busy)
            instrumentation.callActivityOnNewIntent(it, CardLaunch(second.id).intent(app))
            instrumentation.callActivityOnNewIntent(it, CardLaunch(card.id).intent(app))
        }
        see(card.number)
        val cards = synchronized(CardStorage) { storage.repo.cards() }
        assertTrue(cards.any { it.number == "003" })
        assertEquals(second, cards.single { it.id == second.id })
        assertEquals(card.rev + 1, currentCard().rev)
    }

    @Test fun invalidPreservesFormAndValidTargetDiscardsPreparedPhotos() {
        launch()
        val folder = File(storage.root, "prepared").apply { mkdir() }
        val photo = PreparedPhoto(folder).apply { image.writeText("test"); thumb.writeText("test") }
        scenario.onActivity {
            model.begin()
            model.form()
            model.field { it.copy(name = "Rozepsaná", prepared = mapOf(PhotoSlot.FRONT to photo)) }
        }
        val draft = model.state.value.draft
        val before = snapshot()
        deliver(intent(OPEN_CARD, Uuid.random().toString()))
        waitForPage(Page.FORM)
        assertSame(draft, model.state.value.draft)
        assertTrue(photo.image.exists())
        assertEquals(before, snapshot())
        deliver(CardLaunch(card.id).intent(app))
        see(card.number)
        assertNull(model.state.value.draft)
        assertFalse(folder.exists())
    }

    @Test fun cameraDraftSurvivesInvalidTargetAndQuickCardLeavesIt() {
        synchronized(CardStorage) { storage.repo.toggleFavorite(card.id) }
        launch()
        // An invalid intent must leave the visible tab alone, even on a clean install.
        val lists = hasText(app.getString(R.string.lists)) and hasClickAction()
        see(app.getString(R.string.card_add))
        ui.onNode(lists).performClick()
        scenario.onActivity {
            model.begin()
            model.camera(PhotoSlot.BACK)
        }
        deliver(intent(OPEN_CARD, "invalid"))
        waitForPage(Page.CAMERA)
        ui.onNode(lists).assertIsSelected()
        assertNotNull(model.state.value.draft)
        assertEquals(PhotoSlot.BACK, model.state.value.cameraSlot)
        val quick = CardLaunch().intent(app)
        assertEquals(OPEN_QUICK_CARD, quick.action)
        assertEquals(ComponentName(app, MainActivity::class.java), quick.component)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, quick.flags)
        assertNull(quick.extras)
        deliver(quick)
        see(card.number)
        assertNull(model.state.value.cameraSlot)
        assertNull(model.state.value.draft)
    }

    @Test fun previewIsAbandonedButSavingIgnoresCardTargets() {
        launch()
        lateinit var imports: ListImportViewModel
        fun preview(): ImportPage.Preview {
            scenario.onActivity {
                imports = ViewModelProvider(it)[ListImportViewModel::class.java]
                imports.receive(IncomingList.Text("Čaj"), ReturnTo.APP)
            }
            ui.waitUntil(10_000) { imports.page.value is ImportPage.Preview }
            return imports.page.value as ImportPage.Preview
        }
        preview()
        deliver(CardLaunch(card.id).intent(app))
        see(card.number)
        assertNull(imports.page.value)
        val next = preview()
        val before = currentCard()
        scenario.onActivity {
            imports.confirm(next, null)
            assertEquals(ImportPage.Saving, imports.page.value)
            instrumentation.callActivityOnNewIntent(it, CardLaunch(card.id).intent(app))
            instrumentation.callActivityOnNewIntent(it, CardLaunch().intent(app))
        }
        ui.waitUntil(10_000) { imports.page.value is ImportPage.Opened }
        assertEquals(before, currentCard())
    }

    @Test fun photoArrivingDuringInvalidTargetStaysWithDraft() {
        launch()
        see(app.getString(R.string.card_add))
        ui.onNode(hasText(app.getString(R.string.lists)) and hasClickAction()).performClick()
        val file = File(storage.root, "capture.jpg")
        val bitmap = android.graphics.Bitmap.createBitmap(64, 64, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            file.outputStream().use { assertTrue(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally {
            bitmap.recycle()
        }
        scenario.onActivity {
            model.begin()
            model.camera(PhotoSlot.FRONT)
            // Keep the lookup on IO pending until the camera callback has run.
            synchronized(CardStorage) {
                instrumentation.callActivityOnNewIntent(it, intent(OPEN_CARD, Uuid.random().toString()))
                assertTrue(model.state.value.resolvingTarget)
                model.captured(file, PhotoSlot.FRONT)
                assertEquals(Page.CAMERA, model.state.value.page)
                assertTrue(file.isFile)
            }
        }
        waitForPage(Page.FORM)
        val photo = requireNotNull(model.state.value.draft?.prepared?.get(PhotoSlot.FRONT))
        assertTrue(photo.image.isFile)
        assertTrue(photo.thumb.isFile)
        assertFalse(file.exists())
    }

    @Test fun quickCardWithoutCandidateAndWarmAddPreserveDraftWithoutWriting() {
        launch(intent(ADD_CARD).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        see(app.getString(R.string.choose_store))
        scenario.onActivity { model.form(); model.field { it.copy(name = "Rozepsaná") } }
        val draft = model.state.value.draft
        val before = snapshot()
        deliver(CardLaunch().intent(app))
        waitForPage(Page.FORM)
        deliver(intent(ADD_CARD))
        assertSame(draft, model.state.value.draft)
        assertEquals(before, snapshot())
    }

    @Test fun quickCardWithoutCandidateOpensGridWithoutWriting() {
        launch(intent(NEW_LIST).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK))
        see(app.getString(R.string.list_name))
        val before = snapshot()
        deliver(CardLaunch().intent(app))
        see(app.getString(R.string.card_add))
        assertEquals(before, snapshot())
    }

    @Test fun fourOpenedCardsAndDeletionChangeShortcutPlan() {
        val opened = synchronized(CardStorage) {
            val repo = storage.repo
            listOf(card, second, repo.createCard(card.storeId, "003", "CODE_128", "003"),
                repo.createCard(card.storeId, "004", "CODE_128", "004"))
        }
        launch()
        for (next in opened) {
            deliver(CardLaunch(next.id).intent(app))
            see(next.number)
        }
        val dynamic = requireNotNull(planCardShortcuts(model.state.value.rows, emptyList()).dynamic)
        assertEquals(opened.takeLast(3).asReversed().map { it.id }, dynamic.map { it.cardId })
        val installed = dynamic.mapIndexed { rank, shortcut -> PinnedShortcut(shortcut.id,
            shortcut.shortLabel, shortcut.longLabel, pinned = rank == 0, enabled = true, dynamicRank = rank) }
        scenario.onActivity { model.delete(opened.last().id) }
        waitForPage(Page.GRID)
        val after = planCardShortcuts(model.state.value.rows, installed)
        assertEquals(opened.take(3).asReversed().map { it.id }, after.dynamic?.map { it.cardId })
        assertEquals(listOf(dynamic.first().id), after.disable)
    }
}
