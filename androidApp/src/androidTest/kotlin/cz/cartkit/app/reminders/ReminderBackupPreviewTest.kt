package cz.cartkit.app.reminders

import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.backup.BackupViewModel
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.shared.backup.NativeZipFormat
import kotlin.time.Clock
import kotlin.uuid.Uuid
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderBackupPreviewTest {
    private val storage = ListStorageRule { repo ->
        val store = repo.createStore("U dubu", 42)
        repo.createReminder(store.id, 33, 540)
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    @Test fun mergePreviewKeepsReferencedStoreAndBothReminders() {
        val local = storage.repo.snapshot()
        val store = local.stores.single()
        val stamp = store.updatedAt + 1
        val removed = store.copy(deletedAt = stamp, updatedAt = stamp, rev = store.rev + 1)
        val newStore = store.copy(id = Uuid.random(), name = "U javoru")
        val incoming = local.copy(stores = listOf(removed, newStore), reminders = listOf(
            local.reminders.single().copy(id = Uuid.random(), storeId = newStore.id)))
        val file = storage.root.resolve("reminders.zip")
        NativeZipFormat(TransferPhotoCodec, Clock.System).export(incoming, storage.root, storage.root, file, "test", false)
        val settings = hasClickAction() and hasText(ui.activity.getString(R.string.settings))
        ui.waitUntil(10_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(settings).performClick()
        ui.runOnIdle {
            ViewModelProvider(ui.activity)[BackupViewModel::class.java].read(Uri.fromFile(file), false)
        }
        val activity = ui.activity
        val counts = activity.getString(R.string.preview_counts, activity.getString(R.string.section_reminders), 1, 0, 0, 1)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(counts).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(counts).performScrollTo().assertIsDisplayed()
        val conflict = activity.getString(R.string.preview_conflicts, 1, 0)
        ui.onNodeWithText(conflict).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(activity.getString(R.string.preview_conflicts, 0, 1)).assertDoesNotExist()
    }
}
