package cz.cartkit.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.platform.app.InstrumentationRegistry
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import cz.cartkit.app.cards.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.shared.chain.Chain
import cz.cartkit.shared.chain.ChainCategory
import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.backup.NativeZipFormat
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.card.storeHeader
import cz.cartkit.shared.model.Card
import cz.cartkit.app.media.TransferPhotoCodec
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class CardRedesignTest {
    private lateinit var first: Card
    private lateinit var other: Card
    private val storage = ListStorageRule { repo ->
        val shop = repo.createStore("Žitný dvůr", 0xff317567)
        first = repo.createCard(shop.id, "001", "CODE_128", "001")
        repo.editCard(first.id) { it.copy(customerNumber = "C-017") }
        repeat(3) { repo.markCardUsed(first.id) }
        val secondShop = repo.createStore("Bílý sad", 0xff235678)
        other = repo.createCard(secondShop.id, "002", "CODE_128", "002")
        repo.markCardUsed(other.id)
    }
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private fun text(id: Int) = ui.activity.getString(id)
    private fun tag(value: String) = ui.onNodeWithTag(value)
    private fun awaitTag(value: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithTag(value).fetchSemanticsNodes().isNotEmpty()
    }

    private fun awaitText(value: String) = ui.waitUntil(10_000) {
        ui.onAllNodesWithText(value).fetchSemanticsNodes().isNotEmpty()
    }

    @Test fun selectedFavoriteUsesToolbarInk() {
        synchronized(CardStorage) {
            storage.repo.editCard(first.id) { it.copy(favorite = true) }
            CardStorage.changed()
        }
        awaitTag("card-tile-${first.id}")
        tag("card-tile-${first.id}").performClick()
        awaitText("C-017")
        val star = ui.onNodeWithContentDescription(text(R.string.favorite_remove)).assertIsOn()
        val pixels = star.captureToImage().toPixelMap()
        val store = storage.repo.stores().single { it.id == first.storeId }
        assertEquals(storeHeader(store.colorArgb).ink.toInt(), pixels[pixels.width / 2, pixels.height / 2].toArgb())
    }

    @Test fun frequencyOrderDiffersFromNameOrderAndSearchIgnoresAccents() {
        awaitTag("frequent-cards")
        val inStrip = hasAnyAncestor(hasTestTag("frequent-cards"))
        fun avatar(label: String) = ui.onNode(hasText(label) and inStrip)
        assertTrue(avatar("Žitný dvůr").fetchSemanticsNode().boundsInRoot.left < avatar("Bílý sad").fetchSemanticsNode().boundsInRoot.left)
        tag("card-sort").performClick()
        ui.onNode(hasAnyAncestor(isPopup()) and hasText(text(R.string.order_name))).performClick()
        assertTrue(tag("card-tile-${other.id}").fetchSemanticsNode().boundsInRoot.left < tag("card-tile-${first.id}").fetchSemanticsNode().boundsInRoot.left)
        ui.onNodeWithContentDescription(text(R.string.card_search)).performClick()
        ui.onNode(hasSetTextAction()).performTextInput("zitny")
        tag("card-tile-${first.id}").assertIsDisplayed()
        tag("card-tile-${other.id}").assertDoesNotExist()
    }

    @Test fun stripEndsAtEighthStoreAndTappingItOpensItsCard() {
        synchronized(CardStorage) {
            for (index in 1..8) {
                val store = storage.repo.createStore("Louka $index", 0xff317567)
                val card = storage.repo.createCard(store.id, "L$index", "NONE", "L$index")
                repeat(index + 3) { storage.repo.markCardUsed(card.id) }
            }
            CardStorage.changed()
        }
        val strip = tag("frequent-cards")
        val inStrip = hasAnyAncestor(hasTestTag("frequent-cards"))
        ui.waitUntil(10_000) { ui.onAllNodes(inStrip and hasText("Louka 8")).fetchSemanticsNodes().isNotEmpty() }
        strip.performScrollToIndex(7)
        ui.onNode(inStrip and hasText("Žitný dvůr")).assertDoesNotExist()
        ui.onNode(inStrip and hasText("Bílý sad")).assertDoesNotExist()
        ui.onNode(inStrip and hasText("Louka 1")).assertIsDisplayed().performClick()
        awaitText("L1")
        ui.onNodeWithText("L1").assertIsDisplayed()
    }

    @Test fun deleteFromMenuRequiresConfirmationAndUndoRestoresTheSameCard() {
        val files = PhotoFiles(storage.root)
        val path = synchronized(CardStorage) {
            val jpeg = storage.root.resolve("fixture.jpg")
            val bitmap = Bitmap.createBitmap(24, 16, Bitmap.Config.ARGB_8888)
            try {
                jpeg.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            val path = files.publish(PhotoGroup.CARD, first.id, PhotoSlot.FRONT, jpeg, jpeg)
            storage.repo.editCard(first.id) { it.copy(frontPhotoPath = path) }
            CardStorage.changed()
            path
        }
        awaitTag("card-tile-${first.id}")
        tag("card-tile-${first.id}").performClick()
        awaitText("C-017")
        ui.onNodeWithText("C-017").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription(text(R.string.card_more_actions)).performScrollTo().performClick()
        ui.onNodeWithText(text(R.string.card_delete)).performClick()
        ui.onNodeWithText(text(R.string.card_confirm_delete)).assertIsDisplayed()
        assertTrue(synchronized(CardStorage) { storage.repo.cards().any { it.id == first.id } })
        ui.onNode(hasText(text(R.string.card_delete)) and hasAnyAncestor(isDialog())).performClick()
        val undo = text(R.string.item_undo)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(undo).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(synchronized(CardStorage) { storage.repo.cards(true).single { it.id == first.id }.deletedAt != null })
        val undoBounds = ui.onNodeWithText(undo).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val addBounds = ui.onNode(hasText(text(R.string.card_add)) and hasClickAction())
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(undoBounds.bottom <= addBounds.top)
        ui.onNodeWithText(undo).performClick()
        awaitTag("card-tile-${first.id}")
        val restored = synchronized(CardStorage) { storage.repo.cards().single { it.id == first.id } }
        assertEquals("C-017", restored.customerNumber)
        assertEquals(path, restored.frontPhotoPath)
        val photo = files.resolve(PhotoGroup.CARD, first.id, path)
        assertArrayEquals(photo.readBytes(), files.thumbnail(photo).readBytes())
        tag("card-tile-${other.id}").performClick()
        awaitText("002")
        ui.onNodeWithText("002").assertExists()
        ui.onNodeWithContentDescription(text(R.string.copy_customer_number)).assertDoesNotExist()
        ui.onNodeWithText(text(R.string.customer_number)).assertDoesNotExist()
    }

    private fun openShareDialog() {
        ui.onNodeWithContentDescription(text(R.string.card_more_actions)).performClick()
        ui.onNodeWithText(text(R.string.card_share)).performClick()
        awaitText(text(R.string.card_share_contents))
    }

    private fun openFirstCard() {
        awaitTag("card-tile-${first.id}")
        tag("card-tile-${first.id}").performClick()
        awaitText("C-017")
    }

    private val shareRoot get() = ui.activity.application.cacheDir.resolve("card-share")
    private val shareDrafts get() = storage.root.resolve("card-drafts").listFiles().orEmpty()
        .filter { it.name.startsWith("share-") }

    @Suppress("DEPRECATION")
    @Test fun sharedZipContainsOnlySelectedCardAndOmitsStoreCoordinates() {
        val app = ui.activity.application
        val before = shareRoot.listFiles().orEmpty().toSet()
        synchronized(CardStorage) {
            storage.repo.editStore(first.storeId) { it.copy(latitude = 49.0, longitude = 15.0, favorite = true, position = 3) }
            val missing = PhotoFiles(storage.root).newPath(PhotoGroup.CARD, first.id, PhotoSlot.FRONT)
            storage.repo.editCard(first.id) { it.copy(favorite = true, position = 7, note = "Zimní karta", frontPhotoPath = missing) }
            CardStorage.changed()
        }
        openFirstCard()
        openShareDialog()
        val row = synchronized(CardStorage) { storage.repo.activeStoreCards().single { it.card.id == first.id } }
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())
        // Simulate a dialog left open longer than the receiver's retention window.
        val yesterday = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        assertTrue(shareDrafts.single().resolve("card.zip").setLastModified(yesterday - 1000))
        val choosers = CopyOnWriteArrayList<Intent>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action != Intent.ACTION_CHOOSER) return null
                choosers += Intent(intent)
                return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try {
            ui.onNode(hasText(text(R.string.card_share)) and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
            ui.waitUntil(10_000) { choosers.isNotEmpty() && shareDrafts.isEmpty() }
            val chooser = choosers.single()
            val send = requireNotNull(chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("application/zip", send.type)
            val uri = requireNotNull(send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
            val grantFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
            for (intent in listOf(chooser, send)) {
                assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags and grantFlags)
                assertNull(intent.data)
                assertEquals(1, intent.clipData?.itemCount)
                assertEquals(uri, intent.clipData?.getItemAt(0)?.uri)
            }
            val published = (shareRoot.listFiles().orEmpty().toSet() - before).single()
            assertTrue(published.lastModified() > yesterday)
            assertEquals("zip", published.extension)
            assertEquals(published.name, uri.lastPathSegment)
            val archive = storage.root.resolve("received.zip")
            requireNotNull(app.contentResolver.openInputStream(uri)).use { input ->
                archive.outputStream().use { output -> input.copyTo(output) }
            }
            val imported = NativeZipFormat(TransferPhotoCodec, Clock.System).read(archive, storage.root, DataSnapshot())
            val data = imported.snapshot
            assertEquals(listOf(row.card.copy(lastUsedAt = null, favorite = false, position = 0, frontPhotoPath = null)), data.cards)
            assertEquals(row.card, synchronized(CardStorage) { storage.repo.cards().single { it.id == first.id } })
            assertEquals(listOf(row.store.copy(latitude = null, longitude = null, favorite = false, position = 0)), data.stores)
            assertTrue(data.items.isEmpty() && data.lists.isEmpty() && data.reminders.isEmpty() && data.watchTerms.isEmpty())
        } finally {
            instrumentation.removeMonitor(monitor)
            (shareRoot.listFiles().orEmpty().toSet() - before).forEach { it.delete() }
        }
    }

    @Test fun failedChooserRemovesConfirmedArchiveAndScratch() {
        val app = ui.activity.application
        val before = shareRoot.listFiles().orEmpty().toSet()
        val row = synchronized(CardStorage) {
            val missing = PhotoFiles(storage.root).newPath(PhotoGroup.CARD, first.id, PhotoSlot.FRONT)
            storage.repo.editCard(first.id) { it.copy(frontPhotoPath = missing) }
            storage.repo.activeStoreCards().single { it.card.id == first.id }
        }
        try {
            runBlocking {
                shareCard(app, row, confirm = { omitted ->
                    assertEquals(1, omitted)
                    true
                }, openChooser = { throw ActivityNotFoundException() })
            }
            fail("Expected chooser launch to fail")
        } catch (_: ActivityNotFoundException) {
            assertEquals(before, shareRoot.listFiles().orEmpty().toSet())
            assertTrue(shareDrafts.isEmpty())
        }
    }

    @Test fun shareDialogDescribesContentsAndWarnsAboutMissingPhoto() {
        synchronized(CardStorage) {
            val missing = PhotoFiles(storage.root).newPath(PhotoGroup.CARD, first.id, PhotoSlot.FRONT)
            storage.repo.editCard(first.id) { it.copy(frontPhotoPath = missing) }
            CardStorage.changed()
        }
        openFirstCard()
        val before = shareRoot.listFiles().orEmpty().toSet()
        openShareDialog()
        ui.onNodeWithText(text(R.string.card_share_contents)).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.card_share_omitted)).assertIsDisplayed()
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())
        ui.onNodeWithText(text(R.string.card_cancel)).performClick()
        ui.waitUntil(10_000) { shareDrafts.isEmpty() }
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())
        ui.onNodeWithText(text(R.string.card_share_contents)).assertDoesNotExist()
        ui.onNodeWithText(first.number).assertIsDisplayed()
    }

    @Test fun backBackgroundAndActivityRecreationDiscardUnconfirmedShare() {
        openFirstCard()
        val before = shareRoot.listFiles().orEmpty().toSet()
        openShareDialog()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        ui.waitUntil(10_000) { shareDrafts.isEmpty() }
        ui.onNodeWithText(text(R.string.card_share_contents)).assertDoesNotExist()
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())

        openShareDialog()
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitUntil(10_000) { shareDrafts.isEmpty() }
        ui.onNodeWithText(text(R.string.card_share_contents)).assertDoesNotExist()
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())

        openShareDialog()
        scenario.recreate()
        ui.waitUntil(10_000) { shareDrafts.isEmpty() }
        ui.onNodeWithText(text(R.string.card_share_contents)).assertDoesNotExist()
        assertEquals(before, shareRoot.listFiles().orEmpty().toSet())
    }

    @Test fun largeFontKeepsTwoTilesAndWrapsCardNumberBetweenGroups() {
        val raw = "12345678901234567890123456789012"
        val grouped = "1234 5678 9012 3456 7890 1234 5678 9012"
        synchronized(CardStorage) {
            storage.repo.editCard(first.id) { it.copy(number = raw) }
            CardStorage.changed()
        }
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        ui.activityRule.scenario.onActivity { activity ->
            val model = ViewModelProvider(activity)[CardsViewModel::class.java]
            activity.setContent {
                NakupyTheme(Appearance(), false) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.floatValue)) {
                        Box(Modifier.width(320.dp)) { CardsScreen(model, false, false, onRestore = {}) }
                    }
                }
            }
        }
        fun tileGeometry(): Pair<Float, Float> {
            tag("cards-grid").performScrollToIndex(2)
            val tile = tag("card-tile-${first.id}").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val neighbor = tag("card-tile-${other.id}").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertEquals(tile.top, neighbor.top, 1f)
            assertTrue(tile.right <= neighbor.left || neighbor.right <= tile.left)
            val label = ui.onNode(hasText("Žitný dvůr") and hasAnyAncestor(hasTestTag("card-tile-${first.id}")),
                useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            return tile.width to (label.top - tile.top)
        }
        awaitTag("frequent-cards")
        val normal = tileGeometry()
        ui.runOnIdle { scale.floatValue = 2f }
        val large = tileGeometry()
        assertEquals(normal.first, large.first, 1f)
        assertEquals(normal.second, large.second, 1f)

        tag("card-tile-${first.id}").performClick()
        awaitText(grouped)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(grouped).performScrollTo().assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        for (line in 1 until layout.lineCount) assertEquals(' ', grouped[layout.getLineStart(line) - 1])
        ui.onNodeWithContentDescription(text(R.string.copy_card_number)).performScrollTo().performClick()
        ui.activityRule.scenario.onActivity { activity ->
            val clip = requireNotNull(activity.getSystemService(ClipboardManager::class.java)?.primaryClip)
            assertEquals(raw, clip.getItemAt(0).text.toString())
        }
    }

    @Test fun pickerChangesFromFourToThreeColumnsAtLargeFontAndFiltersCategory() {
        val shops = (1..5).map { index ->
            Chain("sad-$index", "Sad $index", 0xff317567, if (index == 5) ChainCategory.SPORT else ChainCategory.GROCERY)
        }
        val scale = androidx.compose.runtime.mutableFloatStateOf(1f)
        var picked: Chain? = null
        ui.runOnIdle {
            ui.activity.setContent {
                NakupyTheme(Appearance(), false) {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale.floatValue)) {
                        StorePicker(CardsState(), null, false, choose = { chain, _ -> picked = chain }, findMatches = { shops })
                    }
                }
            }
        }
        fun shop(index: Int) = ui.onNodeWithContentDescription(ui.activity.getString(R.string.store_avatar, shops[index].name,
            text(if (index == 4) R.string.category_sport else R.string.category_grocery)))
        fun y(index: Int) = shop(index).fetchSemanticsNode().boundsInRoot.top
        assertEquals(y(0), y(3), 1f)
        ui.runOnIdle { scale.floatValue = 2f }
        assertEquals(y(0), y(2), 1f)
        assertTrue(y(3) > y(0))
        ui.onNodeWithContentDescription(shops[0].name, useUnmergedTree = true)
            .assertWidthIsEqualTo(56.dp).assertHeightIsEqualTo(56.dp)
        ui.onNodeWithText(text(R.string.category_grocery)).performClick().assertIsSelected()
        shop(4).assertDoesNotExist()
        shop(0).performClick()
        ui.runOnIdle { assertEquals(shops[0], picked) }
    }
}
