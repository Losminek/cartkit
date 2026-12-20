package cz.cartkit.app.reminders

import android.Manifest
import android.os.Build
import android.text.format.DateFormat
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.model.Reminder
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderSettingsTest {
    private val storage = ListStorageRule()
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun str(id: Int) = ui.activity.getString(id)
    private fun button(id: Int) = ui.onNode(hasText(str(id)) and hasClickAction())
    private fun rows() = synchronized(CardStorage) { storage.repo.reminders() }

    @Test fun manualCoordinatesRejectInvalidInputAndCanBeRemoved() {
        val store = synchronized(CardStorage) {
            storage.repo.createStore("U dubu", 42).also { CardStorage.changed() }
        }
        val tab = hasClickAction() and hasText(str(R.string.settings))
        ui.waitUntil(10_000) { ui.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(tab).performClick()
        button(R.string.reminder_manage).performScrollTo().performClick()
        ui.waitUntil(10_000) {
            ui.onAllNodes(hasText(str(R.string.nearby_enter)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty()
        }
        button(R.string.nearby_enter).performScrollTo().performClick()
        val coordinates = ui.onNode(hasSetTextAction() and hasAnyAncestor(isDialog()))
        coordinates.performTextReplacement("91, 14")
        button(R.string.card_save).assertIsNotEnabled()
        ui.activityRule.scenario.recreate()
        coordinates.assertTextContains("91, 14")
        button(R.string.card_save).assertIsNotEnabled()
        coordinates.performTextReplacement("50,081234 14,412346")
        button(R.string.card_save).performClick()
        fun stored() = synchronized(CardStorage) { storage.repo.snapshot().stores.single() }
        ui.waitUntil(10_000) { stored().rev == store.rev + 1 }
        assertEquals(50.08123, requireNotNull(stored().latitude), 0.0)
        assertEquals(14.41235, requireNotNull(stored().longitude), 0.0)
        button(R.string.nearby_remove).performScrollTo().performClick()
        ui.onNode(hasText(str(R.string.card_delete)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10_000) { stored().rev == store.rev + 2 }
        assertNull(stored().latitude)
        assertNull(stored().longitude)
    }

    @Test fun duplicateCustomStorePickersPreferTheCardAndKeepExistingLinks() {
        val (original, current) = synchronized(CardStorage) {
            val original = storage.repo.createStore("U dubu", 42)
            val current = storage.repo.createStore("U dubu", 43)
            storage.repo.createCard(current.id, "1", "NONE", "1")
            storage.repo.createReminder(original.id, 1, 540, false)
            storage.repo.createShoppingList("Původní seznam", cz.cartkit.shared.ListKind.STORE, storeId = original.id)
            CardStorage.changed()
            original to current
        }
        val model = ui.runOnIdle { androidx.lifecycle.ViewModelProvider(ui.activity)[cz.cartkit.app.lists.ListsViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.overview.any { it.list.storeId == original.id } }
        assertEquals(listOf(current.id), model.state.value.stores.map { it.id })
        button(R.string.settings).performClick()
        button(R.string.reminder_manage).performScrollTo().performClick()
        val edit = ui.activity.getString(R.string.reminder_edit_for, original.name)
        ui.waitUntil(10_000) { ui.onAllNodesWithContentDescription(edit).fetchSemanticsNodes().isNotEmpty() }
        button(R.string.reminder_add).performScrollTo().performClick()
        button(R.string.choose_store).performClick()
        ui.onAllNodes(hasText(current.name) and hasAnyAncestor(isPopup())).assertCountEquals(1)
        ui.onNode(hasText(current.name) and hasAnyAncestor(isPopup())).performClick()
        val weekday = DayOfWeek.MONDAY.getDisplayName(TextStyle.SHORT, ui.activity.resources.configuration.locales[0])
        ui.onNodeWithText(weekday).performClick()
        button(R.string.card_save).performClick()
        ui.waitUntil(10_000) { rows().any { it.storeId == current.id } }
        assertTrue(rows().any { it.storeId == original.id })
    }

    @Test fun locationPickerDefaultsToCardStoreAndKeepsOlderLocationEditable() {
        val (older, current) = synchronized(CardStorage) {
            val a = storage.repo.createStore("U dubu", 42)
            val b = storage.repo.createStore(a.name, 43)
            val cardStore = maxOf(a, b, compareBy { it.id })
            val oldStore = minOf(a, b, compareBy { it.id })
            storage.repo.createCard(cardStore.id, "1", "NONE", "1")
            storage.repo.editStore(oldStore.id) { it.copy(latitude = 50.0, longitude = 14.0) }
            CardStorage.changed()
            oldStore to cardStore
        }
        button(R.string.settings).performClick()
        button(R.string.reminder_manage).performScrollTo().performClick()
        val picker = hasText(current.name) and hasClickAction()
        ui.waitUntil(10_000) { ui.onAllNodes(picker).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(picker).performScrollTo().performClick()
        val popup = hasAnyAncestor(isPopup())
        ui.onAllNodes(popup and hasText(current.name)).assertCountEquals(1)
        val olderLabel = hasText(older.name, substring = true) and !hasText(older.name)
        ui.onNode(popup and olderLabel).performClick()
        button(R.string.nearby_remove).performScrollTo().performClick()
        ui.onNode(hasText(str(R.string.card_delete)) and hasAnyAncestor(isDialog())).performClick()
        ui.waitUntil(10_000) { synchronized(CardStorage) {
            storage.repo.stores().single { it.id == older.id }.latitude == null
        } }
    }

    @Test fun createEditDisableDeleteAndUndo() {
        val app = ui.activity
        if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(app.packageName, Manifest.permission.POST_NOTIFICATIONS)
        val settings = hasClickAction() and hasText(str(R.string.settings))
        ui.waitUntil(10_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(settings).performClick()
        button(R.string.reminder_manage).performScrollTo().performClick()
        ui.onNodeWithText(str(R.string.reminder_notifications_off)).assertDoesNotExist()
        ui.onNodeWithText(str(R.string.reminder_no_stores)).performScrollTo().assertIsDisplayed()
        button(R.string.reminder_add).assertIsNotEnabled()

        val store = synchronized(CardStorage) {
            storage.repo.createStore("U dubu", 42).also { CardStorage.changed() }
        }
        val add = hasText(str(R.string.reminder_add)) and isEnabled()
        ui.waitUntil(10_000) { ui.onAllNodes(add).fetchSemanticsNodes().isNotEmpty() }
        button(R.string.reminder_add).performScrollTo().performClick()
        button(R.string.card_save).assertIsNotEnabled()
        val locale = app.resources.configuration.locales[0]
        fun day(d: Int) = ui.onNodeWithText(DayOfWeek.of(d).getDisplayName(TextStyle.SHORT, locale))
        day(1).performClick()
        button(R.string.card_save).assertIsNotEnabled()
        button(R.string.choose_store).performClick()
        ui.onNode(hasText(store.name) and hasAnyAncestor(isPopup())).performClick()
        day(1).performClick()
        button(R.string.card_save).assertIsNotEnabled()
        day(1).performClick()
        day(6).performClick()
        button(R.string.card_save).performClick()
        fun awaitRule(predicate: (Reminder) -> Boolean) =
            ui.waitUntil(10_000) { rows().singleOrNull()?.let(predicate) == true }
        awaitRule { it.storeId == store.id && it.days == 33L && it.minuteOfDay == 540L && it.enabled }

        ui.onNodeWithContentDescription(app.getString(R.string.reminder_edit_for, store.name)).performScrollTo().performClick()
        val pattern = DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(app)) "Hm" else "hm")
        val nine = LocalTime.of(9, 0).format(DateTimeFormatter.ofPattern(pattern, locale))
        ui.onNode(hasText(nine) and hasClickAction()).performClick()
        button(R.string.reminder_keyboard).performScrollTo().performClick()
        ui.onAllNodes(hasSetTextAction())[1].performTextReplacement("15")
        button(R.string.reminder_use_time).performClick()
        button(R.string.card_save).performClick()
        awaitRule { it.minuteOfDay == 555L && it.rev == 2L }

        val switch = hasText(store.name) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch)
        ui.onNode(switch).performScrollTo().assertIsOn().performClick()
        awaitRule { !it.enabled }
        ui.onNodeWithContentDescription(app.getString(R.string.reminder_delete_for, store.name)).performScrollTo().performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(str(R.string.reminder_deleted)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(isDialog()).assertDoesNotExist()
        assertNotNull(storage.repo.reminders(includeDeleted = true).single().deletedAt)
        button(R.string.item_undo).assertIsDisplayed().performClick()
        awaitRule { !it.enabled && it.storeId == store.id && it.days == 33L && it.minuteOfDay == 555L }
    }
}
