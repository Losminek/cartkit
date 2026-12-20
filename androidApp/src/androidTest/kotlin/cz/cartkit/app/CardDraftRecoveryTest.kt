package cz.cartkit.app

import android.app.Activity
import android.app.Application
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.card.TileStyle
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

/** The process ends without onCleared: only what reached the disk before that may come back. */
class CardDraftRecoveryTest {
    private val storage = ListStorageRule()
    private val ui = createEmptyComposeRule()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var model: CardsViewModel
    private val draftFile get() = storage.root.resolve("card-draft/draft.bin")
    private val draftPhotos get() = storage.root.resolve("card-draft/photos").list().orEmpty().toList()

    @Before fun launch() {
        scenario = ActivityScenario.launch(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        attach()
    }
    @After fun close() = scenario.close()
    private fun attach() {
        scenario.onActivity { model = ViewModelProvider(it)[CardsViewModel::class.java] }
        idle()
    }
    private fun main(block: (MainActivity) -> Unit) { scenario.onActivity(block) }
    private fun text(id: Int, vararg args: Any) = app.getString(id, *args)
    private fun flush() = runBlocking { withTimeout(10_000) { CardStorage.drafts(app).flush() } }
    private fun idle(model: CardsViewModel = this.model) = ui.waitUntil(10_000) { !model.state.value.busy }
    private fun see(text: String) = try {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    } catch (timeout: ComposeTimeoutException) {
        throw AssertionError("No “$text” in ${model.state.value.copy(rows = emptyList(), candidates = emptyList())}, " +
            "stored ${CardStorage.drafts(app).stored.value}, file ${draftFile.exists()}", timeout)
    }

    /** onStop is the last moment the process can rely on. */
    private fun endProcess() {
        main { model.flushDraft() }
        flush()
        storage.restartProcess()
    }
    private fun killAndRestore() {
        // The activity takes its model with the first content, which waits for the settings. Before that it would take
        // an empty one from the cleared store and save a state without the draft.
        see(text(R.string.card_save))
        endProcess()
        main { it.viewModelStore.clear() }
        scenario.recreate()
        attach()
    }
    private fun killAndStartAgain() {
        endProcess()
        scenario.close()
        launch()
    }

    private fun image(width: Int = 64): File = storage.root.resolve("input-$width.png").also { file ->
        val bitmap = Bitmap.createBitmap(width, 48, Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
    }
    private fun addPhoto(slot: PhotoSlot, model: CardsViewModel = this.model): PreparedPhoto {
        val file = image()
        main { model.photo(Uri.fromFile(file), slot) }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft?.prepared?.containsKey(slot) == true }
        return model.state.value.draft!!.prepared.getValue(slot)
    }
    private fun createCard(): StoreCard = synchronized(CardStorage) {
        val store = storage.repo.createStore("U Studánky", 0xff317567)
        val card = storage.repo.createCard(store.id, "001", "CODE_128", "001")
        CardStorage.changed()
        storage.repo.activeStoreCards().single { it.card.id == card.id }
    }.also { row -> ui.waitUntil(10_000) { model.state.value.rows.any { it.card.id == row.card.id } } }
    private fun startNew() = main {
        model.begin()
        model.form()
        model.field { it.copy(name = "Sad", number = "0007") }
    }
    private fun startEdit(row: StoreCard) = main {
        model.edit(row)
        model.field { it.copy(note = "rozepsaná") }
    }
    private fun continueOffered() {
        see(text(R.string.card_draft_continue))
        ui.onNodeWithText(text(R.string.card_draft_continue)).performClick()
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft != null }
    }
    private fun save() {
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft == null }
    }

    @Test fun nextProcessReturnsEveryFieldAndThePhotoBytes() {
        fun create(store: ViewModelStore): CardsViewModel {
            lateinit var created: CardsViewModel
            main {
                created = ViewModelProvider.create(store, viewModelFactory { initializer { CardsViewModel(app) } })[CardsViewModel::class]
            }
            idle(created)
            return created
        }
        val old = ViewModelStore()
        val first = create(old)
        main { first.begin(); first.choose(null, "Za Mostem") }
        idle(first)
        main {
            first.form()
            first.field { it.copy(number = "1234 5678 9012 8", customerNumber = "0007", note = "řádek\ndruhý", date = "2027-03-31",
                tile = TileStyle.PHOTO, color = 0xff225a95L) }
            first.chooseFormat(BarcodeFormat.QR_CODE)
            first.field { it.copy(encoding = "UTF-8") }
        }
        val photo = addPhoto(PhotoSlot.FRONT, first)
        val image = photo.image.readBytes()
        val thumb = photo.thumb.readBytes()
        val draft = first.state.value.draft!!
        main { first.flushDraft() }
        flush()
        storage.restartProcess()
        main { old.clear() }
        CardStorage.photoScratch(app)

        val next = ViewModelStore()
        try {
            val second = create(next)
            main { second.resume(draft.id) }
            idle(second)
            val state = second.state.value
            assertEquals(draft, state.draft)
            assertEquals(Page.FORM, state.page)
            assertNull(state.error)
            assertTrue(state.unsaved)
            val restored = state.draft!!.prepared.getValue(PhotoSlot.FRONT)
            assertArrayEquals(image, restored.image.readBytes())
            assertArrayEquals(thumb, restored.thumb.readBytes())
        } finally { main { next.clear() } }
    }

    @Test fun savedInstanceStateReturnsSilentlyToTheForm() {
        startNew()
        killAndRestore()
        see(text(R.string.card_save))
        assertEquals(Page.FORM, model.state.value.page)
        assertNull(model.state.value.error)
        ui.onNode(hasSetTextAction() and hasText("Sad")).assertExists()
        ui.onNodeWithText(text(R.string.card_draft_continue)).assertDoesNotExist()
    }

    @Test fun coldStartOffersTheDraftAboveTheEmptyWalletAndTheGrid() {
        startNew()
        killAndStartAgain()
        val banner = text(R.string.card_draft_banner, "Sad")
        see(banner)
        assertEquals(Page.GRID, model.state.value.page)
        ui.onNodeWithTag("cards-grid").assertDoesNotExist()
        createCard()
        ui.onNodeWithTag("cards-grid").assertIsDisplayed()
        ui.onNodeWithText(banner).assertIsDisplayed()
        ui.onNode(hasText(banner) and hasAnyAncestor(hasTestTag("cards-grid"))).assertDoesNotExist()
        continueOffered()
        assertEquals("0007", model.state.value.draft?.number)
        see(text(R.string.card_save))
        ui.onNodeWithText(banner).assertDoesNotExist()
    }

    @Test fun discardingTheOfferRemovesTheFileAndPhotos() {
        startNew()
        addPhoto(PhotoSlot.BACK)
        killAndStartAgain()
        see(text(R.string.card_draft_banner, "Sad"))
        assertEquals(1, draftPhotos.size)
        ui.onNodeWithText(text(R.string.card_discard)).performClick()
        ui.waitUntil(10_000) { model.state.value.offeredDraft == null }
        flush()
        assertFalse(draftFile.exists())
        assertEquals(emptyList<String>(), draftPhotos)
        ui.onNodeWithText(text(R.string.card_draft_banner, "Sad")).assertDoesNotExist()
    }

    @Test fun unchangedCardIsStillSavedAsTheSameCard() {
        val row = createCard()
        startEdit(row)
        killAndStartAgain()
        // Opening the card records its use. That is not a new version of its content (D56).
        synchronized(CardStorage) { storage.repo.markCardUsed(row.card.id) }
        continueOffered()
        assertNull(model.state.value.error)
        save()
        val saved = synchronized(CardStorage) { storage.repo.cards() }.single()
        assertEquals(row.card.id, saved.id)
        assertEquals("rozepsaná", saved.note)
        assertEquals(Page.DETAIL, model.state.value.page)
        flush()
        assertFalse(draftFile.exists())
    }

    @Test fun changedCardKeepsItsDataAndTheDraftBecomesANewCard() {
        val row = createCard()
        val changed = checkDetached(row) { storage.repo.editCard(row.card.id) { it.copy(note = "z jiného telefonu") } }
        val cards = synchronized(CardStorage) { storage.repo.cards() }
        assertEquals(2, cards.size)
        assertEquals(changed, cards.single { it.id == row.card.id })
    }

    @Test fun deletedCardIsOfferedAsANewOne() {
        val row = createCard()
        checkDetached(row) { storage.repo.deleteCard(row.card.id) }
        assertNotEquals(row.card.id, synchronized(CardStorage) { storage.repo.cards() }.single().id)
    }

    private fun <T> checkDetached(row: StoreCard, change: () -> T): T {
        synchronized(CardStorage) { storage.repo.editCard(row.card.id) { it.copy(frontPhotoPath = "cards/stored.jpg") }; CardStorage.changed() }
        ui.waitUntil(10_000) { model.state.value.rows.singleOrNull()?.card?.frontPhotoPath != null }
        startEdit(model.state.value.rows.single())
        addPhoto(PhotoSlot.BACK)
        endProcess()
        val result = synchronized(CardStorage) { change() }
        scenario.close()
        launch()
        continueOffered()
        see(text(R.string.card_draft_detached))
        val draft = model.state.value.draft!!
        assertNull(draft.original)
        assertNotEquals(row.card.id, draft.id)
        assertEquals(emptyMap<PhotoSlot, String>(), draft.paths)
        assertEquals(setOf(PhotoSlot.BACK), draft.prepared.keys)
        save()
        assertEquals("rozepsaná", synchronized(CardStorage) { storage.repo.cards() }.single { it.id == draft.id }.note)
        return result
    }

    @Test fun damagedPhotoIsReportedAndTheTextStays() {
        startNew()
        addPhoto(PhotoSlot.FRONT)
        addPhoto(PhotoSlot.BACK).image.writeText("poškozeno")
        killAndStartAgain()
        continueOffered()
        see(text(R.string.card_draft_photo_missing))
        assertEquals("0007", model.state.value.draft?.number)
        assertEquals(setOf(PhotoSlot.FRONT), model.state.value.draft?.prepared?.keys)
    }

    @Test fun damagedFileIsRemovedWithoutAMessage() {
        startNew()
        endProcess()
        draftFile.writeText("poškozeno")
        scenario.close()
        launch()
        see(text(R.string.card_add))
        ui.waitUntil("The unreadable file is removed", 10_000) { !draftFile.exists() }
        assertNull(model.state.value.error)
        ui.onNodeWithText(text(R.string.card_draft_continue)).assertDoesNotExist()
    }

    @Test fun changedStoreKeepsItsColorWhenItsCardWasDeleted() {
        val row = createCard()
        // Another card keeps the store in use, so saving would not find it again by its name.
        val neighbor = synchronized(CardStorage) { storage.repo.createCard(row.store.id, "002", "NONE", "002") }
        main {
            model.edit(row)
            model.field { it.copy(color = 0xff112233) }
        }
        endProcess()
        val store = synchronized(CardStorage) {
            storage.repo.deleteCard(row.card.id)
            storage.repo.editStore(row.store.id) { it.copy(colorArgb = 0xff445566) }
        }
        scenario.close()
        launch()
        continueOffered()
        see(text(R.string.card_draft_detached))
        save()
        synchronized(CardStorage) {
            assertEquals(store, storage.repo.stores().single())
            assertEquals(store.id, storage.repo.cards().single { it.id != neighbor.id }.storeId)
        }
    }

    private fun withSecondModel(block: (CardsViewModel) -> Unit) {
        val owner = ViewModelStore()
        lateinit var second: CardsViewModel
        main { second = ViewModelProvider.create(owner, viewModelFactory { initializer { CardsViewModel(app) } })[CardsViewModel::class] }
        idle(second)
        try { block(second) } finally { main { owner.clear() } }
    }

    @Test fun continuedDraftClosesInTheOtherActivityAndOnlyTheNewerTextIsSaved() = withSecondModel { second ->
        startNew()
        flush()
        main { second.continueDraft() }
        ui.waitUntil(10_000) { !second.state.value.busy && second.state.value.draft != null }
        ui.waitUntil("The first activity closes its copy", 10_000) { model.state.value.draft == null }
        main {
            model.save()
            second.field { it.copy(number = "0008") }
        }
        idle()
        assertNull(model.state.value.error)
        assertEquals(0, synchronized(CardStorage) { storage.repo.cards() }.size)
        main { second.save() }
        ui.waitUntil(10_000) { !second.state.value.busy && second.state.value.draft == null }
        assertEquals("0008", synchronized(CardStorage) { storage.repo.cards() }.single().number)
        main { model.flushDraft() }
        flush()
        assertFalse(draftFile.exists())
    }

    @Test fun storeChosenTooLateDoesNotReplaceANewerDraft() = withSecondModel { second ->
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(CardStorage) { held.countDown(); release.await(30, TimeUnit.SECONDS) } }
        try {
            assertTrue(held.await(10, TimeUnit.SECONDS))
            main {
                model.begin()
                model.choose(cz.cartkit.shared.chain.ChainCatalog.entries.first())
                second.begin()
                second.form()
                second.field { it.copy(name = "Novější", number = "0008") }
            }
            assertTrue(model.state.value.busy)
        } finally {
            release.countDown()
            holder.join()
        }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft == null }
        assertEquals("0008", second.state.value.draft?.number)
        assertEquals("0008", CardStorage.drafts(app).saved?.draft?.number)
    }

    /** Every database read and write waits while [block] runs. */
    private fun whileStorageWaits(block: () -> Unit) {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(CardStorage) { held.countDown(); release.await(30, TimeUnit.SECONDS) } }
        try {
            assertTrue(held.await(10, TimeUnit.SECONDS))
            block()
        } finally {
            release.countDown()
            holder.join()
        }
    }
    private fun cards() = synchronized(CardStorage) { storage.repo.cards() }

    private fun checkSaveAgainst(act: CardsViewModel.() -> Unit, done: (CardsState) -> Boolean) = withSecondModel { second ->
        startNew()
        val id = model.state.value.draft!!.id
        ui.waitUntil(10_000) { second.state.value.offeredDraft?.id == id }
        whileStorageWaits {
            main {
                // Stops between the reservation of the draft and the write to the database.
                model.save()
                second.act()
            }
            assertTrue(model.state.value.busy)
            assertEquals(id, CardStorage.drafts(app).saved?.draft?.id)
        }
        ui.waitUntil(10_000) { !model.state.value.busy && !second.state.value.busy }
        assertNull(model.state.value.draft)
        assertNull(model.state.value.error)
        assertEquals(id, model.state.value.selected)
        assertEquals("0007", cards().single { it.id == id }.number)
        assertFalse(second.state.value.confirmDiscard)
        assertTrue("${second.state.value}", done(second.state.value))
    }
    @Test fun discardWaitsForASaveInTheOtherActivity() =
        checkSaveAgainst({ discardStoredDraft(state.value.storedLineage) }) { it.draft == null && it.storedDraft == null }
    @Test fun newCardWaitsForASaveInTheOtherActivity() =
        checkSaveAgainst({ begin(); discardChanges() }) { it.page == Page.STORES && it.draft != null }
    @Test fun editWaitsForASaveInTheOtherActivity() {
        val row = createCard()
        checkSaveAgainst({ edit(row); discardChanges() }) { it.page == Page.FORM && it.draft?.id == row.card.id }
    }

    @Test fun consentToDiscardOneDraftDoesNotRemoveANewerOne() = withSecondModel { second ->
        startNew()
        ui.waitUntil(10_000) { second.state.value.offeredDraft != null }
        main { second.begin() }
        assertTrue(second.state.value.confirmDiscard)
        main { model.save() }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft == null }
        main {
            model.begin()
            model.form()
            model.field { it.copy(name = "Novější", number = "0008") }
            second.discardChanges()
        }
        ui.waitUntil("The new draft needs its own question", 10_000) { !second.state.value.busy && second.state.value.confirmDiscard }
        assertNull(second.state.value.draft)
        assertEquals("0008", model.state.value.draft?.number)
        assertEquals("0008", CardStorage.drafts(app).saved?.draft?.number)
    }

    @Test fun firstChangeInOneActivityWinsOverAnExternalNewCardInTheOther() = withSecondModel { second ->
        val row = createCard()
        main { second.requestTarget(AppTarget.Card(row.card.id)) {} }
        ui.waitUntil(10_000) { !second.state.value.busy && second.state.value.page == Page.DETAIL }
        main {
            model.begin()
            model.form()
        }
        // The wallet replaces the detail after the request has read the unchanged draft and before it starts another one.
        val typing = CoroutineScope(Dispatchers.Unconfined)
        try {
            main {
                typing.launch {
                    second.state.first { it.page == Page.GRID }
                    model.field { it.copy(name = "Sad", number = "0007") }
                }
                second.requestTarget(AppTarget.AddCard) {}
            }
            ui.waitUntil(10_000) { !second.state.value.busy && second.state.value.draft != null }
        } finally { typing.cancel() }
        assertEquals("0007", second.state.value.draft?.number)
        assertEquals("0007", CardStorage.drafts(app).saved?.draft?.number)
    }

    @Test fun discardBelongsToTheOfferOnTheScreen() = withSecondModel { second ->
        fun write(name: String) = main {
            second.begin()
            if (second.state.value.confirmDiscard) second.discardChanges()
            second.form()
            second.field { it.copy(name = name, number = "0007") }
        }
        write("Sad")
        see(text(R.string.card_draft_banner, "Sad"))
        ui.mainClock.autoAdvance = false
        try {
            write("Novější")
            ui.waitUntil(10_000) { model.state.value.offeredDraft?.name == "Novější" }
            // No frame has been drawn since, so this is still the button of the older offer.
            ui.onNodeWithText(text(R.string.card_draft_banner, "Sad")).assertExists()
            ui.onNodeWithText(text(R.string.card_discard)).performSemanticsAction(SemanticsActions.OnClick)
        } finally { ui.mainClock.autoAdvance = true }
        idle()
        assertEquals("Novější", CardStorage.drafts(app).saved?.draft?.name)
        see(text(R.string.card_draft_banner, "Novější"))
    }

    @Test fun draftThatHasNotBeenReadYetIsAskedAbout() {
        endProcess()
        // Long enough for the request to come before the end of the first read.
        val saved = SavedDraft(Draft(name = "Sad", note = "x".repeat(2_000_000)), Draft(), Page.FORM)
        draftFile.parentFile!!.mkdirs()
        draftFile.writeBytes(encodeDraft(saved, draftFile.resolveSibling("photos")))
        val owner = ViewModelStore()
        lateinit var created: CardsViewModel
        try {
            main {
                created = ViewModelProvider.create(owner, viewModelFactory { initializer { CardsViewModel(app) } })[CardsViewModel::class]
                created.begin()
            }
            ui.waitUntil(10_000) { !created.state.value.busy && created.state.value.confirmDiscard }
            assertNull(created.state.value.draft)
            assertEquals(saved.draft.id, CardStorage.drafts(app).saved?.draft?.id)
        } finally { main { owner.clear() } }
    }

    @Test fun lostStoreDoesNotRecolorAnotherOneOfTheSameName() {
        val row = createCard()
        main {
            model.edit(row)
            model.field { it.copy(color = 0xff112233) }
        }
        endProcess()
        val other = synchronized(CardStorage) {
            storage.repo.deleteCard(row.card.id)
            assertTrue(storage.repo.stores().none { it.id == row.store.id })
            storage.repo.createStore(row.store.name, 0xff445566).also {
                storage.repo.createStoreList("Na pátek", it.id, null, it.name, it.colorArgb)
            }
        }
        scenario.close()
        launch()
        continueOffered()
        see(text(R.string.card_draft_detached))
        save()
        assertEquals(other, synchronized(CardStorage) { storage.repo.stores() }.single())
        assertEquals(other.id, cards().single().storeId)
    }

    @Test fun refusedEditIsOfferedAsANewCardWithItsPhoto() {
        val row = createCard()
        startEdit(row)
        val photo = addPhoto(PhotoSlot.BACK).image.readBytes()
        val changed = synchronized(CardStorage) { storage.repo.editCard(row.card.id) { it.copy(note = "ze zálohy") } }
        save()
        assertEquals(Page.DETAIL, model.state.value.page)
        assertEquals(R.string.card_draft_conflict_kept, model.state.value.error)
        main { model.back() }
        continueOffered()
        see(text(R.string.card_draft_detached))
        assertArrayEquals(photo, model.state.value.draft!!.prepared.getValue(PhotoSlot.BACK).image.readBytes())
        save()
        assertNull(model.state.value.error)
        assertEquals(changed, cards().single { it.id == row.card.id })
        assertEquals("rozepsaná", cards().single { it.id != row.card.id }.note)
    }

    /** A photo picked for an edit of [row] that is only in the store and then discarded there. */
    private fun discardEditWithPickedPhoto(row: StoreCard) {
        val other = createCard()
        startEdit(row)
        main { model.requestTarget(AppTarget.Card(other.card.id)) {} }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.page == Page.DETAIL }
        val file = image()
        main {
            model.picked(Uri.fromFile(file), PhotoSlot.FRONT, row.card.id)
            model.discardStoredDraft(model.state.value.storedLineage)
        }
        idle()
        assertNull(CardStorage.drafts(app).saved)
    }

    @Test fun photoOfADiscardedEditNeverReplacesTheOnePickedForTheNextEdit() {
        val row = createCard()
        discardEditWithPickedPhoto(row)
        startEdit(row)
        val file = image(width = 32)
        main { model.photo(Uri.fromFile(file), PhotoSlot.FRONT) }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft?.prepared?.containsKey(PhotoSlot.FRONT) == true }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(model.state.value.draft!!.prepared.getValue(PhotoSlot.FRONT).image.path, bounds)
        assertEquals("The photo of the new edit stays", 32, bounds.outWidth)
    }

    @Test fun photoOfADiscardedEditIsNotUsedForAnEditFromTheOtherActivity() = withSecondModel { second ->
        val row = createCard()
        discardEditWithPickedPhoto(row)
        main {
            second.edit(row)
            second.field { it.copy(note = "z druhé") }
        }
        main { model.continueDraft() }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.draft?.note == "z druhé" }
        idle()
        assertEquals(emptyMap<PhotoSlot, PreparedPhoto>(), model.state.value.draft?.prepared)
    }

    @Test fun photoPickedWhileAnExternalCardIsShownWaitsForItsDraft() {
        val row = createCard()
        startNew()
        val id = model.state.value.draft!!.id
        main { model.requestTarget(AppTarget.Card(row.card.id)) {} }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.page == Page.DETAIL }
        val file = image()
        main { model.picked(Uri.fromFile(file), PhotoSlot.FRONT, id) }
        idle()
        assertEquals(Page.DETAIL, model.state.value.page)
        main { model.continueDraft() }
        ui.waitUntil("The photo belongs to the continued draft", 10_000) {
            !model.state.value.busy && model.state.value.draft?.prepared?.containsKey(PhotoSlot.FRONT) == true
        }
        assertEquals(id, model.state.value.draft?.id)
    }

    @Test fun pickedPhotoWaitsWithTheDraftLeftForAnExternalCard() {
        val row = createCard()
        val other = createCard()
        startNew()
        val id = model.state.value.draft!!.id
        val file = image()
        endProcess()
        val owner = ViewModelStore()
        lateinit var created: CardsViewModel
        main { created = ViewModelProvider.create(owner, viewModelFactory { initializer { CardsViewModel(app) } })[CardsViewModel::class] }
        idle(created)
        try {
            whileStorageWaits {
                main {
                    created.resume(id)
                    created.picked(Uri.fromFile(file), PhotoSlot.FRONT, id)
                    created.requestTarget(AppTarget.Card(row.card.id)) {}
                }
                assertTrue(created.state.value.busy)
            }
            ui.waitUntil(10_000) { !created.state.value.busy && created.state.value.page == Page.DETAIL }
            assertEquals(row.card.id, created.state.value.selected)
            assertNull(created.state.value.draft)
            // Another external card does not take the photo away from the waiting draft.
            main { created.requestTarget(AppTarget.Card(other.card.id)) {} }
            ui.waitUntil(10_000) { !created.state.value.busy && created.state.value.selected == other.card.id }
            main { created.continueDraft() }
            ui.waitUntil("The photo does not have to be picked again", 10_000) {
                !created.state.value.busy && created.state.value.draft?.prepared?.containsKey(PhotoSlot.FRONT) == true
            }
            assertEquals("0007", created.state.value.draft?.number)
        } finally { main { owner.clear() } }
    }

    /** Answers with one image and counts how many times it was read. */
    private class ImageProvider(private val file: File) : ContentProvider() {
        val reads = AtomicInteger()
        override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: Bundle?, signal: CancellationSignal?) =
            openAssetFile(uri, "r", signal)
        override fun openAssetFile(uri: Uri, mode: String, signal: CancellationSignal?): AssetFileDescriptor {
            reads.incrementAndGet()
            return AssetFileDescriptor(ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY), 0, file.length())
        }
        override fun onCreate() = true
        override fun getType(uri: Uri) = "image/png"
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
            selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = error("read only")
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = error("read only")
    }
    private class Registry : ActivityResultRegistry(), ActivityResultRegistryOwner {
        val codes = mutableListOf<Int>()
        override val activityResultRegistry get() = this
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            codes += requestCode
        }
    }
    private class Session(val model: CardsViewModel, val registry: Registry, val saved: SaveableStateRegistry)

    @Test fun pickerResultWaitsForTheLoadedDraftAndIsUsedOnce() {
        val provider = ImageProvider(image())
        val resolver = ContentResolver.wrap(provider)
        val picking = object : Application() {
            init { attachBaseContext(app) }
            override fun getContentResolver() = resolver
        }
        fun create(store: ViewModelStore): CardsViewModel {
            lateinit var created: CardsViewModel
            main {
                created = ViewModelProvider.create(store, viewModelFactory { initializer { CardsViewModel(picking) } })[CardsViewModel::class]
            }
            return created
        }
        fun registry(values: Map<String, List<Any?>>?) = SaveableStateRegistry(values) { true }
        val old = ViewModelStore()
        val next = ViewModelStore()
        val first = create(old).also(::idle)
        var session = Session(first, Registry(), registry(null))
        // Both compositions come from the same place in the code, like an activity recreated by the system.
        // Only then do the saved values and the launcher keep their keys.
        fun show(activity: MainActivity, shown: Session) = activity.setContent {
            NakupyTheme(Appearance(), false) {
                CompositionLocalProvider(LocalSaveableStateRegistry provides shown.saved,
                    LocalActivityResultRegistryOwner provides shown.registry) {
                    CardsScreen(shown.model, boost = false, webLogos = false, onRestore = {})
                }
            }
        }
        try {
            main {
                first.begin()
                first.form()
                first.field { it.copy(name = "Sad") }
                show(it, session)
            }
            ui.onNodeWithText(text(R.string.photo_back)).performScrollTo().performClick()
            ui.onNode(hasText(text(R.string.card_gallery)) and hasAnyAncestor(isDialog())).performClick()
            ui.waitUntil(10_000) { session.registry.codes.isNotEmpty() }
            val draft = first.state.value.draft!!
            val pending = Bundle()
            lateinit var values: Map<String, List<Any?>>
            main {
                session.registry.onSaveInstanceState(pending)
                values = session.saved.performSave()
                first.flushDraft()
                it.setContent { }
            }
            ui.waitForIdle()
            flush()
            storage.restartProcess()
            val request = session.registry.codes.single()

            val second = create(next).also(::idle)
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            val holder = thread { synchronized(CardStorage) { held.countDown(); release.await(30, TimeUnit.SECONDS) } }
            try {
                assertTrue(held.await(10, TimeUnit.SECONDS))
                main {
                    second.resume(draft.id)
                    session = Session(second, Registry().apply { onRestoreInstanceState(pending) }, registry(values))
                    show(it, session)
                }
                ui.waitForIdle()
                val delivered = Intent().setData(Uri.parse("content://cartkit.test/photo"))
                main { session.registry.dispatchResult(request, Activity.RESULT_OK, delivered) }
                ui.waitForIdle()
                assertNull("The draft must still be loading", second.state.value.draft)
                assertEquals(0, provider.reads.get())
            } finally {
                release.countDown()
                holder.join()
            }
            ui.waitUntil(10_000) { !second.state.value.busy && second.state.value.draft?.prepared?.isNotEmpty() == true }
            ui.waitForIdle()
            assertEquals(setOf(PhotoSlot.BACK), second.state.value.draft?.prepared?.keys)
            assertEquals("Sad", second.state.value.draft?.name)
            assertEquals(1, provider.reads.get())
        } finally {
            main { it.setContent { } }
            main { old.clear(); next.clear() }
        }
    }
}
