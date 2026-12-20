package cz.cartkit.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.DatePicker
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.cards.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.card.StoreCard
import java.time.LocalDate
import kotlin.uuid.Uuid
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class CardDiscardTest {
    private val storage = ListStorageRule { repo ->
        val store = repo.createStore("U Studánky", 0xff317567)
        repo.createCard(store.id, "001", "CODE_128", "001")
        val other = repo.createStore("Za Mostem", 0xff225a95)
        repo.createCard(other.id, "002", "CODE_128", "002")
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private val app: Application get() = ui.activity.application
    private val model by lazy { ui.runOnUiThread { ViewModelProvider(ui.activity)[CardsViewModel::class.java] } }
    private val draftFile get() = storage.root.resolve("card-draft/draft.bin")
    private val draftPhotos get() = storage.root.resolve("card-draft/photos").list().orEmpty().toList()
    private fun text(id: Int) = ui.activity.getString(id)
    private fun state() = model.state.value
    private fun flush() = runBlocking { withTimeout(10_000) { CardStorage.drafts(app).flush() } }
    private fun row(number: String): StoreCard {
        ui.waitUntil(10_000) { !state().busy && state().rows.any { it.card.number == number } }
        return state().rows.single { it.card.number == number }
    }
    private fun main(block: () -> Unit) = ui.runOnUiThread(block)
    private fun back() = main { ui.activity.onBackPressedDispatcher.onBackPressed() }
    private val asked get() = ui.onNodeWithText(text(R.string.card_discard_title))
    private fun choose(id: Int) = ui.onNode(hasText(text(id)) and hasAnyAncestor(isDialog())).performClick()
    private fun addPhoto(slot: PhotoSlot) {
        val file = storage.root.resolve("input.png")
        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
        finally { bitmap.recycle() }
        main { model.photo(Uri.fromFile(file), slot) }
        ui.waitUntil(10_000) { !state().busy && state().draft?.prepared?.containsKey(slot) == true }
    }
    private fun edit(note: String? = "rozepsaná"): StoreCard = row("001").also { row ->
        main {
            model.edit(row)
            if (note != null) model.field { it.copy(note = note) }
        }
        ui.waitForIdle()
    }

    @Test fun untouchedFormClosesWithoutAQuestion() {
        edit(note = null)
        back()
        ui.waitForIdle()
        asked.assertDoesNotExist()
        assertEquals(Page.DETAIL, state().page)

        // Typing and deleting a number only moves the inferred format.
        main { model.back(); model.begin(); model.form() }
        val number = ui.onNode(hasSetTextAction() and hasText(text(R.string.card_number)))
        number.performScrollTo().performTextReplacement("Ab-12")
        number.performTextReplacement("")
        ui.onNodeWithText(text(R.string.card_cancel)).performScrollTo().performClick()
        ui.waitForIdle()
        asked.assertDoesNotExist()
        assertEquals(Page.GRID, state().page)
    }

    @Test fun changedTextSurvivesRotationAndIsDiscardedOnlyOnRequest() {
        edit()
        back()
        asked.assertIsDisplayed()
        ui.activityRule.scenario.recreate()
        asked.assertIsDisplayed()
        choose(R.string.card_keep_editing)
        asked.assertDoesNotExist()
        assertEquals("rozepsaná", state().draft?.note)
        assertEquals(Page.FORM, state().page)

        ui.onNodeWithText(text(R.string.card_cancel)).performScrollTo().performClick()
        choose(R.string.card_discard)
        ui.waitUntil(10_000) { state().draft == null }
        assertEquals(Page.DETAIL, state().page)
        flush()
        assertFalse(draftFile.exists())
        assertNull(row("001").card.note)
    }

    @Test fun preparedPhotoAloneIsAChangeAndDiscardDeletesIt() {
        edit(note = null)
        addPhoto(PhotoSlot.FRONT)
        flush()
        assertEquals(1, draftPhotos.size)
        back()
        asked.assertIsDisplayed()
        choose(R.string.card_discard)
        ui.waitUntil(10_000) { state().draft == null }
        flush()
        assertEquals(emptyList<String>(), draftPhotos)
        assertFalse(draftFile.exists())
    }

    @Test fun removedStoredPhotoIsAChange() {
        val card = row("001").card
        synchronized(CardStorage) {
            storage.repo.editCard(card.id) { it.copy(frontPhotoPath = "cards/stored.jpg") }
            CardStorage.changed()
        }
        ui.waitUntil(10_000) { row("001").card.frontPhotoPath != null }
        edit(note = null)
        main { model.removePhoto(PhotoSlot.FRONT) }
        back()
        asked.assertIsDisplayed()
    }

    @Test fun anotherCardOpensOnlyAfterDiscardAndTheDraftGoesAfterItIsOpen() {
        edit()
        val opened = mutableListOf<String>()
        val target = row("002").card.id
        ui.onNode(hasText(text(R.string.lists)) and hasClickAction()).performClick()
        main { model.open(target) { opened += "open" } }
        // The question covers the tab the card was opened from.
        asked.assertIsDisplayed()
        choose(R.string.card_keep_editing)
        ui.waitForIdle()
        assertEquals(emptyList<String>(), opened)
        assertEquals("rozepsaná", state().draft?.note)

        main { model.open(Uuid.random()) { opened += "missing" } }
        choose(R.string.card_discard)
        ui.waitUntil(10_000) { !state().busy }
        flush()
        assertEquals(emptyList<String>(), opened)
        assertEquals("rozepsaná", state().draft?.note)
        assertTrue(draftFile.exists())

        main { model.open(target) { opened += "open" } }
        choose(R.string.card_discard)
        ui.waitUntil(10_000) { !state().busy && state().selected == target }
        assertEquals(listOf("open"), opened)
        assertNull(state().draft)
        flush()
        assertFalse(draftFile.exists())
    }

    @Test fun cameraOpensOnlyForTheAcceptedEdit() {
        edit()
        val draft = state().draft
        val other = row("002")
        main { model.edit(other, PhotoSlot.BACK) }
        asked.assertIsDisplayed()
        assertEquals(Page.FORM, state().page)
        choose(R.string.card_keep_editing)
        ui.waitForIdle()
        assertEquals(draft, state().draft)
        assertEquals(Page.FORM, state().page)
        assertNull(state().cameraSlot)

        main {
            model.edit(other, PhotoSlot.BACK)
            model.discardChanges()
            assertEquals(Page.CAMERA, model.state.value.page)
            assertEquals(PhotoSlot.BACK, model.state.value.cameraSlot)
            assertEquals(other.card, model.state.value.draft?.original)
            model.form()
        }
    }

    @Test fun newCardAsksBeforeReplacingAnOfferedDraft() {
        edit()
        main { model.requestTarget(cz.cartkit.app.nav.AppTarget.Card(row("002").card.id)) {} }
        ui.waitUntil(10_000) { !state().busy && state().page == Page.DETAIL }
        back()
        ui.waitUntil(10_000) { state().offeredDraft != null }
        ui.onNode(hasText(text(R.string.card_add)) and hasClickAction()).performClick()
        asked.assertIsDisplayed()
        choose(R.string.card_keep_editing)
        ui.waitUntil(10_000) { !state().busy && state().page == Page.FORM }
        assertEquals("rozepsaná", state().draft?.note)

        main { model.begin(); model.discardChanges() }
        assertEquals(Page.STORES, state().page)
        assertNull(state().draft?.original)
        flush()
        assertFalse(draftFile.exists())
    }

    private fun views(root: View): Sequence<View> = sequence {
        yield(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) yieldAll(views(root.getChildAt(i)))
    }
    private fun pickDay(day: LocalDate) {
        fun picker() = WindowInspector.getGlobalWindowViews().firstNotNullOfOrNull { root ->
            views(root).filterIsInstance<DatePicker>().firstOrNull()?.let { root to it }
        }
        ui.waitUntil(10_000) { ui.runOnUiThread { picker() != null } }
        main {
            val (root, picker) = picker()!!
            picker.updateDate(day.year, day.monthValue - 1, day.dayOfMonth)
            root.findViewById<View>(android.R.id.button1).performClick()
        }
    }

    @Test fun pickedDayIsStoredAsAnIsoDateAndCanBeCleared() {
        edit(note = null)
        fun dateButton() = ui.onNode(hasText(text(R.string.card_date), substring = true) and hasClickAction())
        ui.onNodeWithContentDescription(text(R.string.card_date_clear_label)).assertDoesNotExist()
        dateButton().performScrollTo().assertHeightIsAtLeast(48.dp).performClick()
        pickDay(LocalDate.of(2028, 2, 29))
        ui.waitUntil(10_000) { state().draft?.date == "2028-02-29" }
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !state().busy && state().draft == null }
        assertEquals("2028-02-29", row("001").card.validUntil)

        edit(note = null)
        ui.onNodeWithContentDescription(text(R.string.card_date_clear_label)).performScrollTo().performClick()
        dateButton().assert(hasText(text(R.string.card_date_none), substring = true))
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !state().busy && state().draft == null }
        assertNull(row("001").card.validUntil)
    }

    @Test fun unreadableDateLooksEmptyAndSurvivesSavingAnotherField() {
        val card = row("001").card
        synchronized(CardStorage) {
            storage.repo.editCard(card.id) { it.copy(validUntil = "konec roku") }
            CardStorage.changed()
        }
        ui.waitUntil(10_000) { row("001").card.validUntil != null }
        edit()
        ui.onNode(hasText(text(R.string.card_date), substring = true) and hasClickAction()).performScrollTo()
            .assert(hasText(text(R.string.card_date_none), substring = true))
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !state().busy && state().draft == null }
        assertEquals("konec roku", row("001").card.validUntil)
        assertEquals("rozepsaná", row("001").card.note)

        edit(note = null)
        ui.onNodeWithContentDescription(text(R.string.card_date_clear_label)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !state().busy && state().draft == null }
        assertNull(row("001").card.validUntil)
    }

    @Test fun blankStoredDateSurvivesUntilItIsCleared() {
        val card = row("001").card
        synchronized(CardStorage) {
            storage.repo.editCard(card.id) { it.copy(validUntil = " ") }
            CardStorage.changed()
        }
        ui.waitUntil(10_000) { row("001").card.validUntil != null }
        for ((clear, expected) in listOf(false to " ", true to null)) {
            edit()
            if (clear) ui.onNodeWithContentDescription(text(R.string.card_date_clear_label)).performScrollTo().performClick()
            ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
            ui.waitUntil(10_000) { !state().busy && state().draft == null }
            assertEquals(expected, row("001").card.validUntil)
        }
    }

    @Test fun cardUsedElsewhereDuringEditingIsStillSaved() {
        edit()
        val used = synchronized(CardStorage) { storage.repo.markCardUsed(row("001").card.id).also { CardStorage.changed() } }
        ui.onNodeWithText(text(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { !state().busy && state().draft == null }
        assertNull(state().error)
        assertEquals("rozepsaná", row("001").card.note)
        assertEquals(used.lastUsedAt, row("001").card.lastUsedAt)
    }

    @Test fun codeSourcesMatchOnTheFirstStepAndNextToTheNumber() {
        val sources = listOf(R.string.card_scan, R.string.card_gallery, R.string.card_manual)
        fun check() = sources.forEach { id ->
            ui.onNode(hasText(text(id)) and hasClickAction()).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        row("001")
        main { model.begin(); model.choose(null, "Sad") }
        ui.waitUntil(10_000) { !state().busy && state().page == Page.METHOD }
        check()
        ui.onNode(hasText(text(R.string.card_manual)) and hasClickAction()).performScrollTo().performClick()
        assertEquals(Page.FORM, state().page)
        check()
        fun top(matcher: SemanticsMatcher) = ui.onNode(matcher).fetchSemanticsNode().positionInRoot.y
        val scan = top(hasText(text(R.string.card_scan)) and hasClickAction())
        assertTrue(top(hasSetTextAction() and hasText(text(R.string.card_number))) < scan)
        assertTrue(scan < top(hasSetTextAction() and hasText(text(R.string.customer_number_optional))))
        ui.onNode(hasText(text(R.string.card_manual)) and hasClickAction()).performClick()
        ui.onNode(hasSetTextAction() and hasText(text(R.string.card_number))).assertIsFocused()
    }
}
