package cz.cartkit.app.lists

import android.content.Intent
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.StyleSpan
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.Scan
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.model.ShoppingList
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListImportTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var target: ShoppingList
    private val storage = ListStorageRule { target = it.createShoppingList("Výlet") }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private lateinit var model: ListImportViewModel

    @Before fun initModel() {
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[ListImportViewModel::class.java] }
    }

    private fun sendText() {
        val value = SpannableString("Nákup\n- [ ] 2 ks mléko\n- [x] chléb").apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        ui.runOnIdle {
            ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
                .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, value as CharSequence))
        }
    }

    private fun preview(): ImportPage.Preview {
        ui.waitUntil(10_000) { model.page.value is ImportPage.Preview }
        return model.page.value as ImportPage.Preview
    }

    @Test fun styledSingleTopShareRotatesAndCancelsWithoutWriting() {
        val before = storage.repo.snapshot()
        sendText()
        val seen = preview()
        assertEquals("Nákup", seen.list.name)
        assertEquals(listOf("mléko", "chléb"), seen.list.items.map { it.text })
        ui.activityRule.scenario.recreate()
        assertSame(seen, preview())
        ui.onNodeWithText(ui.activity.getString(R.string.card_cancel)).performClick()
        ui.waitUntil(10_000) { model.page.value == null }
        assertEquals(before, storage.repo.snapshot())
        ui.onNode(hasText(ui.activity.getString(R.string.cards)) and hasClickAction()).assertIsSelected()
    }

    @Test fun confirmOnceOpensNewListAndBackRestoresOriginalTab() {
        sendText()
        val seen = preview()
        ui.runOnIdle { model.confirm(seen, null); model.confirm(seen, null) }
        ui.waitUntil(10_000) { model.page.value is ImportPage.Opened }
        val created = storage.repo.shoppingLists().single { it.name == "Nákup" }
        val rows = storage.repo.itemsForList(created.id)
        assertEquals(listOf(false, true), rows.map { it.checked })
        assertEquals("2", rows.first().quantity)
        assertEquals("ks", rows.first().unit)
        ui.waitUntil(10_000) { ui.onAllNodesWithText("chléb").fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.recreate()
        ui.onNode(hasText("chléb") and androidx.compose.ui.test.isToggleable()).assertExists()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        ui.onNode(hasText(ui.activity.getString(R.string.cards)) and hasClickAction()).assertIsSelected()
    }

    @Test fun qrRequiresQrFormatAndUsesSamePreviewToAppend() {
        val code = """{"f":"nakupy-seznam","v":1,"n":"Nákup","i":[{"t":"sýr","c":1}]}"""
        val before = storage.repo.snapshot()
        ui.runOnIdle {
            model.camera()
            model.scanned(listOf(Scan(code, BarcodeFormat.CODE_128)))
            assertEquals(ImportPage.Camera, model.page.value)
            model.scanned(listOf(Scan("123", BarcodeFormat.QR_CODE)))
        }
        ui.waitUntil(10_000) { model.page.value == ImportPage.Notice(R.string.list_qr_invalid) }
        ui.runOnIdle { model.camera(); model.scanned(listOf(Scan(code, BarcodeFormat.QR_CODE))) }
        val seen = preview()
        assertEquals(before, storage.repo.snapshot())
        ui.runOnIdle { model.confirm(seen, target.id) }
        ui.waitUntil(10_000) { model.page.value == ImportPage.Opened(target.id) }
        assertEquals(listOf(target), storage.repo.shoppingLists())
        assertTrue(storage.repo.itemsForList(target.id).single { it.text == "sýr" }.checked)
    }

    @Test fun restoredDatabaseRejectsOldPreview() {
        sendText()
        val seen = preview()
        synchronized(CardStorage) {
            val repo = storage.repo
            repo.restore(repo.preview(repo.snapshot(), true), kotlin.uuid.Uuid.random().toString(), true) {}
            CardStorage.restored()
        }
        val before = storage.repo.snapshot()
        ui.runOnIdle { model.confirm(seen, target.id) }
        ui.waitUntil(10_000) { model.page.value == ImportPage.Notice(R.string.import_stale) }
        assertEquals(before, storage.repo.snapshot())
    }

    @Test fun shareReceivedWhileSavingWaitsForCommittedList() {
        sendText()
        val first = preview()
        ui.runOnIdle {
            model.confirm(first, target.id)
            model.receive(IncomingList.Text("Čaj"), ReturnTo.APP)
            assertEquals(ImportPage.Saving, model.page.value)
        }
        val second = preview()
        assertEquals("Čaj", second.list.items.single().text)
        assertEquals(listOf("mléko", "chléb"), storage.repo.itemsForList(target.id).map { it.text })
    }
}
