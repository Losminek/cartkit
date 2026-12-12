package cz.cartkit.app.lists

import android.content.Intent
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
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

    private fun imageUri(name: String = "small.png"): Uri {
        val testPackage = InstrumentationRegistry.getInstrumentation().context.packageName
        return Uri.parse("content://${testPackage}.images/$name")
    }

    @Test fun listMenuPickerReturnsImageToTheSameList() = checkScreenshotPicker(fromChip = false)

    @Test fun screenshotChipReturnsImageToTheSameList() = checkScreenshotPicker(fromChip = true)

    private fun checkScreenshotPicker(fromChip: Boolean) {
        val uri = imageUri()
        val ctx = ui.activity
        val instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val monitor = object : android.app.Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): android.app.Instrumentation.ActivityResult? {
                if (intent.action != android.provider.MediaStore.ACTION_PICK_IMAGES || intent.type != "image/*") return null
                return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, Intent().setData(uri))
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            ui.onNode(hasText(ctx.getString(R.string.lists)) and hasClickAction()).performClick()
            ui.waitUntil(10_000) { ui.onAllNodesWithText(target.name).fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText(target.name).performClick()
            if (fromChip) {
                ui.onNodeWithText(ctx.getString(R.string.list_from_screenshot)).performScrollTo().performClick()
            } else {
                ui.onNodeWithContentDescription(ctx.getString(R.string.list_more)).performClick()
                ui.onNodeWithText(ctx.getString(R.string.shared_screenshot)).performClick()
            }
            ui.waitUntil(10_000) { model.page.value is ImportPage.Item }
            val form = (model.page.value as ImportPage.Item).form
            assertEquals(target.id, form.target)
            assertNotNull(form.image)
            ui.runOnIdle { model.close() }
            assertTrue(storage.repo.itemsForList(target.id).isEmpty())
        } finally { instrumentation.removeMonitor(monitor) }
    }

    @Test fun sharedContentImageSavesManualPhotoInChosenList() {
        val uri = imageUri()
        val ctx = ui.activity
        val send = Intent(ctx, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/png")
            .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(IncomingList.Image(uri), incomingList(send))
        val local = Intent(send).putExtra(Intent.EXTRA_STREAM, Uri.fromFile(java.io.File(ctx.cacheDir, "local.png")))
        assertEquals(IncomingList.InvalidImage, incomingList(local))
        ui.runOnIdle { ctx.startActivity(send) }
        ui.waitUntil(10_000) { model.page.value is ImportPage.Item }
        ui.onNode(hasSetTextAction() and hasText(ctx.getString(R.string.item_name))).performTextReplacement("Čaj")
        ui.onNode(hasSetTextAction() and hasText(ctx.getString(R.string.fs_price))).performTextReplacement("12,90")
        ui.onNode(hasText(ctx.getString(R.string.list_import_to), substring = true) and hasClickAction())
            .performScrollTo().performClick()
        ui.onNodeWithText(target.name).performClick()
        ui.onNodeWithText(ctx.getString(R.string.card_save)).performScrollTo().performClick()
        ui.waitUntil(10_000) { model.page.value == ImportPage.Opened(target.id) }
        val row = storage.repo.itemsForList(target.id).single()
        assertEquals("Čaj", row.text)
        assertEquals(1290L, row.offerPriceMinor)
        assertNull(row.offerValidTo)
        assertEquals(cz.cartkit.shared.ItemSource.MANUAL, row.source)
        assertEquals(cz.cartkit.shared.PhotoSource.GALLERY, row.photoSource)
        assertTrue(storage.root.resolve(requireNotNull(row.photoPath)).isFile)
        assertTrue(storage.root.resolve(requireNotNull(row.thumbnailPath)).isFile)
    }

    @Test fun ownShareAuthorityIsRejectedByDispatchAndDecoder() = kotlinx.coroutines.runBlocking {
        val ctx = ui.activity
        val directory = java.io.File(ctx.cacheDir, "share").apply { mkdirs() }
        val file = java.io.File.createTempFile("own-", ".png", directory)
        try {
            requireNotNull(ctx.contentResolver.openInputStream(imageUri())).use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            val own = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.share", file)
            for (uri in listOf(own, own.buildUpon().authority("0@${own.authority}").build())) {
                val intent = Intent(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri)
                assertEquals(IncomingList.InvalidImage, incomingList(intent))
                val failure = runCatching { readSharedImage(ctx.application, uri) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
            }
        } finally { file.delete() }
        Unit
    }

    @Test fun ocrKeepsSourceDetailWithinPixelBudgetAndStorageUsesItemProfile() = kotlinx.coroutines.runBlocking {
        val app = ui.activity.application
        val small = readSharedImage(app, imageUri())
        try { assertEquals(100 to 120, small.width to small.height) } finally { small.recycle() }
        val bitmap = readSharedImage(app, imageUri("large.png"))
        try {
            assertTrue(bitmap.width.toLong() * bitmap.height in 3_990_000L..4_000_000L)
            assertTrue(bitmap.width > cz.cartkit.app.media.PhotoProfile.ITEM.edge)
            val photo = prepareSharedPhoto(app, bitmap, cz.cartkit.shared.flyer.NormRect(0.0, 0.0, 1.0, 1.0))
            try {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(photo.image.path, bounds)
                assertEquals(cz.cartkit.app.media.PhotoProfile.ITEM.edge, bounds.outWidth)
            } finally { photo.discard() }
        } finally { bitmap.recycle() }
    }

    @Test fun shortSingleTopTextOffersBothActions() {
        val ctx = ui.activity
        fun send() = ui.runOnIdle { ctx.startActivity(Intent(ctx, MainActivity::class.java)
            .setAction(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Čaj")) }
        send()
        ui.waitUntil(10_000) { model.page.value is ImportPage.TextChoice }
        ui.onNodeWithText(ctx.getString(R.string.shared_as_list)).performClick()
        assertEquals("Čaj", preview().list.items.single().text)
        send()
        ui.waitUntil(10_000) { model.page.value is ImportPage.TextChoice }
        ui.onNodeWithText(ctx.getString(R.string.shared_as_item)).performClick()
        ui.waitUntil(10_000) { model.page.value is ImportPage.Item }
        assertEquals("Čaj", (model.page.value as ImportPage.Item).form.name)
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
