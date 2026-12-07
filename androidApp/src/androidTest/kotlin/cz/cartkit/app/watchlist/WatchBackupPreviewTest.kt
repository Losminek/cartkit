package cz.cartkit.app.watchlist

import android.net.Uri
import androidx.compose.ui.unit.dp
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatchBackupPreviewTest {
    private val storage = ListStorageRule { repo ->
        repo.watch.createTerm("Máslo")
        repo.selectBranch("globus", "9001", "Testov")
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    @Test fun previewShowsWatchTermsAndBranchChoicesInBothModes() {
        val local = storage.repo.snapshot()
        val term = local.watchTerms.single()
        val deletedTerm = term.copy(id = kotlin.uuid.Uuid.random(), deletedAt = term.updatedAt)
        val incoming = local.copy(chainBranches = emptyList(), watchTerms = listOf(term.copy(rev = 2, text = "Čaj"), deletedTerm))
        openPreview(incoming)
        val activity = ui.activity
        val counts = activity.getString(R.string.preview_counts, activity.getString(R.string.section_watch_terms), 1, 1, 0, 1)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(counts).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(counts).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(activity.getString(R.string.merge_data)).performScrollTo().assertHeightIsAtLeast(48.dp)
        val branches = activity.getString(R.string.section_branches)
        val kept = activity.getString(R.string.preview_counts, branches, 0, 0, 0, 0)
        ui.onNodeWithText(kept).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(activity.getString(R.string.replace_all)).performScrollTo().performClick()
        ui.onNodeWithText(activity.getString(R.string.replace_all)).assertHeightIsAtLeast(48.dp)
        val removed = activity.getString(R.string.preview_counts, branches, 0, 0, 1, 0)
        ui.onNodeWithText(removed).performScrollTo().assertIsDisplayed()
    }

    @Test fun completedRestoreMessageExpiresWhenLeavingSettings() {
        openPreview(storage.repo.snapshot())
        val ctx = ui.activity
        val confirm = hasClickAction() and hasText(ctx.getString(R.string.confirm_restore))
        ui.waitUntil(10_000) { ui.onAllNodes(confirm).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(confirm).performClick()
        val message = ctx.getString(R.string.import_complete)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(message).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(hasText(ctx.getString(R.string.lists)) and hasClickAction()).performClick()
        ui.onNode(hasText(ctx.getString(R.string.settings)) and hasClickAction()).performClick()
        ui.onNodeWithText(message).assertDoesNotExist()
    }

    @Test fun tooManyMergedTermsStillOfferReplacement() {
        repeat(29) { storage.repo.watch.createTerm("místní $it") }
        val local = storage.repo.snapshot()
        val incoming = local.copy(watchTerms = local.watchTerms.mapIndexed { i, term ->
            term.copy(id = kotlin.uuid.Uuid.random(), text = "vzdálený $i")
        })
        openPreview(incoming)
        val reason = hasAnyAncestor(isDialog()) and hasText("50", substring = true)
        ui.waitUntil(10_000) { ui.onAllNodes(reason).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(reason).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.merge_data)).assertIsNotEnabled()
        ui.onNodeWithText(ui.activity.getString(R.string.replace_all)).performScrollTo().performClick()
        ui.onNodeWithText(ui.activity.getString(R.string.confirm_replace)).assertIsEnabled()
    }

    private fun openPreview(incoming: cz.cartkit.shared.backup.DataSnapshot) {
        val file = storage.root.resolve("terms.zip")
        NativeZipFormat(TransferPhotoCodec, Clock.System).export(incoming, storage.root, storage.root, file, "test", false)
        val settings = hasClickAction() and hasText(ui.activity.getString(R.string.settings))
        ui.waitUntil(10_000) { ui.onAllNodes(settings).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(settings).performClick()
        ui.runOnIdle {
            ViewModelProvider(ui.activity)[BackupViewModel::class.java].read(Uri.fromFile(file), false)
        }
    }
}
