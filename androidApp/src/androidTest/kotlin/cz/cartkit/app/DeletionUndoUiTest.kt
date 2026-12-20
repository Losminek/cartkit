package cz.cartkit.app

import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.lists.ListsViewModel
import cz.cartkit.app.reminders.AlarmPort
import cz.cartkit.app.reminders.ReminderCheckpoint
import cz.cartkit.app.reminders.ReminderEngine
import cz.cartkit.app.reminders.ReminderNotifier
import cz.cartkit.app.reminders.ReminderRuntime
import cz.cartkit.app.reminders.ReminderScheduler
import cz.cartkit.app.reminders.ReminderState
import cz.cartkit.app.reminders.ReminderViewModel
import cz.cartkit.app.reminders.shoppingSource
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.model.ShoppingList
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.uuid.Uuid
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

/** D60: deletion without a question, then Undo. Watched terms are covered by WatchlistScreenTest. */
class DeletionUndoUiTest {
    private lateinit var list: ShoppingList
    private lateinit var other: ShoppingList
    private lateinit var template: ShoppingList
    private lateinit var card: Card
    private lateinit var second: Card
    private lateinit var reminder: Reminder
    private lateinit var later: Reminder
    private val storage = ListStorageRule { repo ->
        val shop = repo.createStore("U Modřínu", 0xff317567)
        card = repo.createCard(shop.id, "001", "NONE", "001")
        val sad = repo.createStore("Bílý sad", 0xff235678)
        second = repo.createCard(sad.id, "002", "NONE", "002")
        list = repo.createShoppingList("Páteční nákup", ListKind.STORE, shop.id)
        repo.createListItem(list.id, "Sýr")
        other = repo.createShoppingList("Víkend")
        template = repo.saveAsTemplate(list, "Základ") { _, _ -> null }
        reminder = repo.createReminder(shop.id, 1, 540, true)
        later = repo.createReminder(sad.id, 2, 600, false)
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    private fun text(id: Int, vararg args: Any) = ui.activity.getString(id, *args)
    private fun node(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        ui.waitUntil(matcher.description, 10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
        return ui.onAllNodes(matcher)[0]
    }
    private fun tap(id: Int) = node(hasText(text(id)) and hasClickAction()).performClick()
    private fun shown(id: Int) { node(hasText(text(id))).assertIsDisplayed() }
    private fun <T> db(read: () -> T): T = synchronized(CardStorage) { read() }
    private inline fun <reified T : ViewModel> model(): T = ui.runOnIdle { ViewModelProvider(ui.activity)[T::class.java] }
    private fun noOffer() {
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.item_undo)).fetchSemanticsNodes().isEmpty() }
        assertNull(model<ListsViewModel>().state.value.undo)
        assertNull(model<CardsViewModel>().state.value.undo)
        assertNull(model<ReminderViewModel>().state.value.undo)
    }

    private fun deleteList() {
        node(hasText(list.name) and hasClickAction()).performClick()
        node(hasContentDescription(text(R.string.list_more))).performClick()
        tap(R.string.card_delete)
    }
    private fun deleteTemplate() {
        node(hasText(template.name)).performTouchInput { longClick() }
        tap(R.string.card_delete)
    }
    private fun deleteCard() {
        node(hasTestTag("card-tile-${card.id}")).performClick()
        node(hasContentDescription(text(R.string.card_more_actions))).performClick()
        tap(R.string.card_delete)
    }
    private fun openReminders() {
        tap(R.string.settings)
        node(hasText(text(R.string.reminder_manage)) and hasClickAction()).performScrollTo().performClick()
    }
    private fun deleteReminder() {
        node(hasContentDescription(text(R.string.reminder_delete_for, "U Modřínu"))).performScrollTo().performClick()
    }

    /** [leave] goes to another screen and back. */
    private fun check(message: Int, alive: () -> Boolean, delete: () -> Unit, leave: () -> Unit) {
        delete()
        shown(message)
        ui.onNode(isDialog()).assertDoesNotExist()
        assertFalse(db(alive))
        tap(R.string.item_undo)
        ui.waitUntil("Undo", 10_000) { db(alive) }

        delete()
        shown(message)
        ui.mainClock.advanceTimeBy(11_000)
        noOffer()
        leave()
        noOffer()
        assertFalse(db(alive))
    }

    @Test fun listIsDeletedAtOnceAndReturns() {
        tap(R.string.lists)
        check(R.string.list_deleted, { storage.repo.shoppingList(list.id)?.name == list.name }, ::deleteList) {
            tap(R.string.settings)
            tap(R.string.lists)
        }
    }
    @Test fun templateIsDeletedAtOnceAndReturns() {
        tap(R.string.lists)
        check(R.string.template_deleted, { storage.repo.templates().any { it.name == template.name } }, ::deleteTemplate) {
            tap(R.string.settings)
            tap(R.string.lists)
        }
    }
    @Test fun cardIsDeletedAtOnceAndReturns() =
        check(R.string.card_deleted_message, { storage.repo.cards().any { it.id == card.id } }, ::deleteCard) {
            tap(R.string.settings)
            tap(R.string.cards)
        }
    @Test fun reminderIsDeletedAtOnceAndReturns() {
        openReminders()
        check(R.string.reminder_deleted, { storage.repo.reminders().any { it.id == reminder.id } }, ::deleteReminder) {
            val section = hasText(text(R.string.reminder_manage)) and hasClickAction()
            node(section).performScrollTo().performClick()
            node(section).performScrollTo().performClick()
        }
    }

    @Test fun leavingTheScreenGivesTheOfferUpButRotationKeepsIt() {
        tap(R.string.lists)
        deleteList()
        shown(R.string.list_deleted)
        ui.activityRule.scenario.recreate()
        shown(R.string.list_deleted)
        tap(R.string.settings)
        noOffer()
        tap(R.string.lists)
        node(hasText(other.name))
        noOffer()

        openReminders()
        deleteReminder()
        shown(R.string.reminder_deleted)
        node(hasText(text(R.string.reminder_manage)) and hasClickAction()).performScrollTo().performClick()
        noOffer()
        assertEquals(listOf(later.id), db { storage.repo.reminders() }.map { it.id })

        tap(R.string.cards)
        deleteCard()
        shown(R.string.card_deleted_message)
        tap(R.string.settings)
        noOffer()
        assertNull(db { storage.repo.cards() }.find { it.id == card.id })
    }

    @Test fun quickDeletionsOfListsAllRunDuringAnotherWrite() {
        tap(R.string.lists)
        node(hasText(template.name))
        val model = model<ListsViewModel>()
        ui.runOnIdle {
            model.rename(other, "Víkend venku")
            assertTrue(model.state.value.busy)
            model.delete(list)
            model.delete(template)
            model.delete(template)
        }
        shown(R.string.template_deleted)
        ui.waitUntil(10_000) { db { storage.repo.templates().isEmpty() && storage.repo.shoppingLists().map { it.name } == listOf("Víkend venku") } }
        assertNull(model.state.value.message)
        tap(R.string.item_undo)
        node(hasText(template.name)).assertIsDisplayed()
        assertNotNull(db { storage.repo.shoppingList(list.id) }?.deletedAt)
    }

    @Test fun quickDeletionsOfRemindersAllRunDuringAnotherWrite() {
        openReminders()
        node(hasContentDescription(text(R.string.reminder_delete_for, "Bílý sad")))
        val model = model<ReminderViewModel>()
        val third = db { storage.repo.createReminder(later.storeId, 4, 660, true).also { CardStorage.changed() } }
        ui.runOnIdle {
            // Turning a rule on would ask for a permission and cover the application.
            model.toggle(third)
            assertTrue(model.state.value.busy)
            model.delete(later)
            model.delete(reminder)
            model.delete(reminder)
        }
        shown(R.string.reminder_deleted)
        ui.waitUntil(10_000) { db { storage.repo.reminders() }.singleOrNull()?.let { it.id == third.id && !it.enabled } == true }
        ui.waitUntil(10_000) { model.state.value.undo?.token?.reminder == reminder }
        tap(R.string.item_undo)
        ui.waitUntil(10_000) { db { storage.repo.reminders() }.map { it.id }.toSet() == setOf(third.id, reminder.id) }
        assertFalse(model.state.value.failed)
    }

    private fun photo(card: Card): File = db {
        val files = PhotoFiles(storage.root)
        val jpeg = storage.root.resolve("fixture.jpg")
        val bitmap = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
        try { jpeg.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) } } finally { bitmap.recycle() }
        val path = files.publish(PhotoGroup.CARD, card.id, PhotoSlot.FRONT, jpeg, jpeg)
        storage.repo.editCard(card.id) { it.copy(frontPhotoPath = path) }
        CardStorage.changed()
        files.resolve(PhotoGroup.CARD, card.id, path)
    }

    @Test fun quickDeletionsOfCardsAllRunAndKeepOnlyThePhotosOfTheLastOne() {
        val (gone, kept) = listOf(photo(card), photo(second))
        val model = model<CardsViewModel>()
        ui.waitUntil(10_000) { model.state.value.rows.count { it.card.frontPhotoPath != null } == 2 && !model.state.value.busy }
        ui.runOnIdle {
            model.favorite(second.id)
            assertTrue(model.state.value.busy)
            model.delete(card.id)
            model.delete(second.id)
            model.delete(second.id)
        }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.undo?.token?.card?.id == second.id }
        assertTrue(db { storage.repo.cards() }.isEmpty())
        assertNull(model.state.value.error)
        assertEquals(1, CardStorage.retainedPhotoPaths().size)
        assertFalse(gone.exists())
        assertTrue(kept.isFile)
        tap(R.string.item_undo)
        node(hasTestTag("card-tile-${second.id}")).assertIsDisplayed()
        ui.waitUntil(10_000) { CardStorage.retainedPhotoPaths().isEmpty() }
        assertTrue(kept.isFile)

        ui.runOnIdle { model.delete(second.id) }
        shown(R.string.card_deleted_message)
        assertTrue(kept.isFile)
        ui.mainClock.advanceTimeBy(11_000)
        ui.waitUntil("The photo is not kept longer than the offer", 10_000) { !kept.exists() }
        assertTrue(CardStorage.retainedPhotoPaths().isEmpty())
    }

    /** The backup has the same identities and versions, so only the generation tells the old offer apart. */
    private fun restoreSameDataAfter(undo: () -> Unit) {
        val before = db { storage.repo.snapshot() }
        db {
            undo()
            storage.repo.restore(storage.repo.preview(storage.repo.snapshot(), true), Uuid.random().toString(), true) {}
            CardStorage.restored()
        }
        assertEquals(before, db { storage.repo.snapshot() })
    }

    @Test fun undoFromBeforeARestoredBackupIsRefused() {
        tap(R.string.lists)
        node(hasText(list.name))
        val lists = model<ListsViewModel>()
        ui.runOnIdle { lists.delete(list) }
        ui.waitUntil(10_000) { lists.state.value.undo != null }
        restoreSameDataAfter { lists.finishUndo(requireNotNull(lists.state.value.undo), true) }
        shown(R.string.undo_changed)
        assertNotNull(db { storage.repo.shoppingList(list.id) }?.deletedAt)

        val cards = model<CardsViewModel>()
        ui.runOnIdle { cards.delete(card.id) }
        ui.waitUntil(10_000) { cards.state.value.undo != null && !cards.state.value.busy }
        restoreSameDataAfter { cards.finishDeletion(requireNotNull(cards.state.value.undo), true) }
        ui.waitUntil(10_000) { cards.state.value.error == R.string.undo_changed }
        assertEquals(listOf(second.id), db { storage.repo.cards() }.map { it.id })

        openReminders()
        val reminders = model<ReminderViewModel>()
        ui.waitUntil(10_000) { reminders.state.value.loaded }
        ui.runOnIdle { reminders.delete(reminder) }
        ui.waitUntil(10_000) { reminders.state.value.undo?.token != null }
        restoreSameDataAfter { reminders.finishUndo(requireNotNull(reminders.state.value.undo), true) }
        shown(R.string.undo_changed)
        assertEquals(listOf(later.id), db { storage.repo.reminders() }.map { it.id })
    }

    /** Everything that needs the storage waits until [block] ends. */
    private fun whileStorageWaits(block: () -> Unit) {
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = thread { synchronized(CardStorage) { held.countDown(); release.await(20, TimeUnit.SECONDS) } }
        try {
            assertTrue(held.await(10, TimeUnit.SECONDS))
            block()
        } finally {
            release.countDown()
            holder.join(10_000)
        }
    }

    @Test fun undoTappedBeforeTheNextDeletionRestoresTheCardWithItsPhoto() {
        val (first, next) = listOf(photo(card), photo(second))
        val model = model<CardsViewModel>()
        ui.waitUntil(10_000) { model.state.value.rows.count { it.card.frontPhotoPath != null } == 2 && !model.state.value.busy }
        ui.runOnIdle { model.delete(card.id) }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.undo != null }
        whileStorageWaits {
            ui.runOnUiThread {
                model.finishDeletion(requireNotNull(model.state.value.undo), true)
                model.delete(second.id)
            }
        }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.undo?.token?.card?.id == second.id }
        assertEquals(listOf(card.id), db { storage.repo.cards() }.map { it.id })
        assertTrue(first.isFile && next.isFile)
        assertNull(model.state.value.error)
    }

    @Test fun undoTappedAfterTheNextDeletionIsRefusedRatherThanRestoredWithoutPhotos() {
        val (first, next) = listOf(photo(card), photo(second))
        val model = model<CardsViewModel>()
        ui.waitUntil(10_000) { model.state.value.rows.count { it.card.frontPhotoPath != null } == 2 && !model.state.value.busy }
        ui.runOnIdle { model.delete(card.id) }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.undo != null }
        whileStorageWaits {
            ui.runOnUiThread {
                model.delete(second.id)
                model.finishDeletion(requireNotNull(model.state.value.undo), true)
            }
        }
        ui.waitUntil(10_000) { !model.state.value.busy && model.state.value.undo?.token?.card?.id == second.id }
        ui.waitUntil(10_000) { model.state.value.error == R.string.undo_changed }
        assertTrue(db { storage.repo.cards() }.isEmpty())
        assertFalse(first.exists())
        assertTrue(next.isFile)
    }

    @Test fun offerThatComesAfterLeavingTheScreenIsNeverShown() {
        val kept = photo(card)
        val cards = model<CardsViewModel>()
        ui.waitUntil(10_000) { !cards.state.value.busy && cards.state.value.rows.any { it.card.frontPhotoPath != null } }
        whileStorageWaits {
            ui.runOnUiThread { cards.delete(card.id) }
            tap(R.string.settings)
            ui.waitForIdle()
        }
        ui.waitUntil("The photo of an offer nobody sees is released", 10_000) { !kept.exists() }
        tap(R.string.cards)
        node(hasTestTag("card-tile-${second.id}"))
        noOffer()

        openReminders()
        val section = hasText(text(R.string.reminder_manage)) and hasClickAction()
        node(hasContentDescription(text(R.string.reminder_delete_for, "U Modřínu")))
        val reminders = model<ReminderViewModel>()
        whileStorageWaits {
            ui.runOnUiThread { reminders.delete(reminder) }
            node(section).performScrollTo().performClick()
            ui.waitForIdle()
        }
        ui.waitUntil(10_000) { db { storage.repo.reminders() }.none { it.id == reminder.id } }
        node(section).performScrollTo().performClick()
        node(hasContentDescription(text(R.string.reminder_delete_for, "Bílý sad")))
        noOffer()

        tap(R.string.lists)
        node(hasText(other.name))
        val lists = model<ListsViewModel>()
        whileStorageWaits {
            ui.runOnUiThread { lists.delete(other) }
            tap(R.string.settings)
            ui.waitForIdle()
        }
        ui.waitUntil(10_000) { db { storage.repo.shoppingList(other.id) }?.deletedAt != null }
        tap(R.string.lists)
        node(hasText(list.name))
        noOffer()
    }

    @Test fun reminderSwitchedJustBeforeIsDeletedAndReturnsSwitched() {
        openReminders()
        node(hasContentDescription(text(R.string.reminder_delete_for, "U Modřínu")))
        val model = model<ReminderViewModel>()
        ui.runOnIdle {
            model.toggle(reminder)
            model.delete(reminder)
        }
        shown(R.string.reminder_deleted)
        assertFalse(model.state.value.failed)
        tap(R.string.item_undo)
        ui.waitUntil(10_000) { db { storage.repo.reminders() }.any { it.id == reminder.id && !it.enabled } }
    }

    /** Alarms set by the engine, the last one wins. */
    private fun withAlarms(block: (List<Instant?>) -> Unit) {
        val alarms = CopyOnWriteArrayList<Instant?>()
        val cursor = AtomicReference(ReminderCheckpoint())
        val engine = ReminderEngine(shoppingSource(storage.repo), Instant::now, { ZoneOffset.UTC }, ReminderNotifier { _, _, _ -> },
            ReminderScheduler(AlarmPort { alarms.add(it) }), object : ReminderState {
                override suspend fun read() = cursor.get()
                override suspend fun write(checkpoint: ReminderCheckpoint) = cursor.set(checkpoint)
            })
        db { ReminderRuntime.testEngine = engine }
        try { block(alarms) } finally { db { ReminderRuntime.testEngine = null } }
    }

    @Test fun deletedReminderLosesItsAlarmAndUndoSetsItAgain() = withAlarms { alarms ->
        openReminders()
        deleteReminder()
        shown(R.string.reminder_deleted)
        ui.waitUntil("No rule is left", 10_000) { alarms.isNotEmpty() && alarms.last() == null }
        tap(R.string.item_undo)
        ui.waitUntil("The returned rule has an alarm", 10_000) { alarms.last() != null }
    }

    @Test fun reminderOfADeletedStoreSaysWhyAndIsNotScheduled() = withAlarms { alarms ->
        openReminders()
        val store = db {
            storage.repo.createStore("Zelený trh", 0xff225a95).also {
                storage.repo.createReminder(it.id, 4, 660, true)
                CardStorage.changed()
            }
        }
        node(hasContentDescription(text(R.string.reminder_delete_for, store.name))).performScrollTo().performClick()
        shown(R.string.reminder_deleted)
        ui.waitUntil("The deletion has been scheduled", 10_000) { alarms.isNotEmpty() }
        val sentinel = {}
        val previous = db {
            storage.repo.deleteStore(store.id)
            CardStorage.onRestored.also { CardStorage.onRestored = sentinel }
        }
        try {
            tap(R.string.item_undo)
            shown(R.string.undo_store_gone)
            ui.onNodeWithText(text(R.string.item_undo)).assertDoesNotExist()
            assertSame("A request for a new schedule registers its own listener first", sentinel, CardStorage.onRestored)
        } finally { CardStorage.onRestored = previous }
        assertEquals(2, db { storage.repo.reminders() }.size)
    }

    @Test fun undoRefusedAfterANewerDeletionStillSaysWhy() {
        openReminders()
        val store = db {
            storage.repo.createStore("Zelený trh", 0xff225a95).also {
                storage.repo.createReminder(it.id, 4, 660, true)
                CardStorage.changed()
            }
        }
        node(hasContentDescription(text(R.string.reminder_delete_for, store.name))).performScrollTo().performClick()
        shown(R.string.reminder_deleted)
        val model = model<ReminderViewModel>()
        db {
            storage.repo.deleteStore(store.id)
            // The older offer is still on the screen while the newer deletion waits for the storage.
            ui.runOnUiThread {
                val offer = requireNotNull(model.state.value.undo)
                model.delete(later)
                model.finishUndo(offer, true)
            }
        }
        ui.waitUntil(10_000) { model.state.value.run { refusal != null && undo?.token?.reminder == later } }
        ui.waitForIdle()
        if (ui.onAllNodesWithText(text(R.string.undo_store_gone)).fetchSemanticsNodes().isEmpty()) ui.mainClock.advanceTimeBy(11_000)
        shown(R.string.undo_store_gone)
    }

    @Test fun newerDeletionDoesNotHideWhyTheUndoWasRefused() {
        openReminders()
        val store = db {
            storage.repo.createStore("Zelený trh", 0xff225a95).also {
                storage.repo.createReminder(it.id, 4, 660, true)
                CardStorage.changed()
            }
        }
        node(hasContentDescription(text(R.string.reminder_delete_for, store.name))).performScrollTo().performClick()
        shown(R.string.reminder_deleted)
        db { storage.repo.deleteStore(store.id) }
        val model = model<ReminderViewModel>()
        ui.runOnIdle {
            model.finishUndo(requireNotNull(model.state.value.undo), true)
            model.delete(later)
        }
        // The reason and the newer offer are shown one after the other.
        shown(R.string.undo_store_gone)
        ui.mainClock.advanceTimeBy(11_000)
        shown(R.string.reminder_deleted)
        tap(R.string.item_undo)
        ui.waitUntil(10_000) { db { storage.repo.reminders() }.any { it.id == later.id } }
    }
}
