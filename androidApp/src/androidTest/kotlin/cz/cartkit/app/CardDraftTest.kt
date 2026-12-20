package cz.cartkit.app

import android.app.Application
import android.content.ClipDescription
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.media.PhotoCodec
import cz.cartkit.app.media.PhotoProfile
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.cards.Page
import cz.cartkit.app.cards.Scan
import cz.cartkit.app.cards.StoreFields
import cz.cartkit.shared.backup.DataSnapshot
import cz.cartkit.shared.card.BarcodeError
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.StoreCard
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardDraftTest {
    @get:org.junit.Rule val storage: org.junit.rules.TestRule = cz.cartkit.app.lists.ListStorageRule()

    @get:org.junit.Rule val ui = createEmptyComposeRule()

    @Test fun saveShowsAndFocusesTheFieldThatSuppliedTheInvalidValue() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun field(id: Int) = ui.onNode(hasSetTextAction() and hasText(ctx.getString(id)))
            fun saveAndCheck(id: Int, message: Int) {
                ui.onNodeWithText(ctx.getString(R.string.card_save)).performScrollTo().performClick()
                val focused = hasSetTextAction() and hasText(ctx.getString(id)) and isFocused()
                ui.waitUntil(5_000) { ui.onAllNodes(focused).fetchSemanticsNodes().isNotEmpty() }
                ui.onNode(focused).assertIsDisplayed()
                ui.onNodeWithText(ctx.getString(message), useUnmergedTree = true).assertIsDisplayed()
            }
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                model.form()
            }
            saveAndCheck(R.string.store_name, R.string.card_required)
            field(R.string.store_name).performTextReplacement("Zahrada")
            ui.onNodeWithText(ctx.getString(R.string.card_format), substring = true).performScrollTo().performClick()
            ui.onNode(hasText(ctx.getString(R.string.format_ean_13)) and hasAnyAncestor(isPopup())).performClick()
            ui.onNodeWithText(ctx.getString(R.string.card_format_auto_hint)).assertDoesNotExist()
            field(R.string.card_number).performTextReplacement("5901234123458")
            saveAndCheck(R.string.card_number, R.string.barcode_checksum)
            field(R.string.barcode_value).performTextReplacement("123")
            saveAndCheck(R.string.barcode_value, R.string.barcode_length)
            field(R.string.barcode_value).performTextReplacement("5901234123457")
            field(R.string.customer_number_optional).performScrollTo().performTextReplacement("X".repeat(65))
            saveAndCheck(R.string.customer_number_optional, R.string.customer_number_invalid)
            field(R.string.customer_number_optional).performTextReplacement("")
            scenario.onActivity { activity ->
                ViewModelProvider(activity)[CardsViewModel::class.java].field { it.copy(date = "2026-02-31") }
            }
            ui.onNodeWithText(ctx.getString(R.string.card_save)).performScrollTo().performClick()
            val date = hasText(ctx.getString(R.string.card_date), substring = true) and hasClickAction()
            ui.waitUntil(5_000) { ui.onAllNodes(date and isFocused()).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(date).assertIsDisplayed()
            ui.onNodeWithText(ctx.getString(R.string.card_date_invalid), useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test fun groupedNumberIsSavedVerbatimAndRendersAsEan13() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val number = "1234 5678 9012 8"
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: CardsViewModel
            scenario.onActivity { activity ->
                model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                model.form()
            }
            fun field(id: Int) = ui.onNode(hasSetTextAction() and hasText(app.getString(id)))
            field(R.string.store_name).performTextReplacement("Zahrada")
            field(R.string.card_number).performTextReplacement(number)
            field(R.string.customer_number_optional).performScrollTo().performTextReplacement("C-0007")
            ui.onNodeWithText(app.getString(R.string.card_format_auto_hint)).performScrollTo().assertIsDisplayed()
            ui.onNodeWithText(app.getString(R.string.card_save)).performScrollTo().performClick()
            val saved = runBlocking {
                withTimeout(10_000) { model.state.first { it.page == Page.GRID && it.draft == null } }
            }.rows.single { it.card.number == number }.card
            assertEquals("1234567890128", saved.barcodeValue)
            assertEquals(BarcodeFormat.EAN_13.name, saved.barcodeFormat)
            scenario.onActivity { model.open(saved.id) }
            val barcode = hasContentDescription(app.getString(R.string.card_barcode))
            ui.waitUntil(5_000) { ui.onAllNodes(barcode).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(barcode).assertIsDisplayed()
            ui.onNodeWithText(number).assertIsDisplayed()
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(number).performSemanticsAction(SemanticsActions.GetTextLayoutResult) {
                assertTrue(it(layouts))
            }
            val style = layouts.single().layoutInput.style
            assertEquals(18.sp, style.fontSize)
            assertEquals(24.sp, style.lineHeight)
            assertEquals(FontWeight.Medium, style.fontWeight)
            assertEquals(NakupyType.cardNumber, style.fontFamily)
            assertEquals(NakupyType.receiptNumber.letterSpacing, style.letterSpacing)
            assertEquals("C-0007", saved.customerNumber)
            ui.onNodeWithText("C-0007").performScrollTo().assertIsDisplayed()
            for ((action, expected) in listOf(R.string.copy_customer_number to "C-0007", R.string.copy_card_number to number)) {
                ui.onNodeWithContentDescription(app.getString(action)).performScrollTo().performClick()
                scenario.onActivity { activity ->
                    val manager = requireNotNull(activity.getSystemService(ClipboardManager::class.java))
                    val clip = requireNotNull(manager.primaryClip)
                    assertEquals(expected, clip.getItemAt(0).text.toString())
                    if (Build.VERSION.SDK_INT >= 33) {
                        assertTrue(clip.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true)
                    }
                }
            }
        }
    }

    @Test fun draftAndSavedCardPhotosOpenAndSurviveRecreation() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val slots = mapOf(PhotoSlot.FRONT to R.string.photo_front, PhotoSlot.BACK to R.string.photo_back,
            PhotoSlot.CUSTOM to R.string.photo_custom)
        val bitmap = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        val photos = try {
            slots.keys.associateWith { PhotoCodec.prepare(bitmap, CardStorage.photoScratch(app), PhotoProfile.CARD) }
        } finally { bitmap.recycle() }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var model: CardsViewModel
            scenario.onActivity { activity ->
                model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                model.field { it.copy(name = "Sad", number = "0007", prepared = photos) }
                model.form()
            }
            fun showAndClose(label: Int, recreate: Boolean = false) {
                val description = hasContentDescription(app.getString(label))
                val thumbnail = description and hasClickAction()
                ui.waitUntil(5_000) { ui.onAllNodes(thumbnail).fetchSemanticsNodes().isNotEmpty() }
                val preview = ui.onNode(thumbnail)
                assertEquals(app.getString(R.string.open_photo),
                    preview.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsActions.OnClick].label)
                preview.performScrollTo().performClick()
                val image = description and hasAnyAncestor(isDialog())
                fun expectImage() {
                    ui.waitUntil(5_000) { ui.onAllNodes(image).fetchSemanticsNodes().isNotEmpty() }
                    ui.onNode(image).assertIsDisplayed()
                }
                expectImage()
                if (recreate) {
                    scenario.recreate()
                    expectImage()
                }
                ui.onNodeWithText(app.getString(R.string.item_photo_close)).performClick()
                ui.onNode(isDialog()).assertDoesNotExist()
            }

            slots.values.forEach { showAndClose(it, recreate = it == R.string.photo_custom) }
            ui.onNodeWithText(app.getString(R.string.card_save)).performScrollTo().performClick()
            val saved = runBlocking {
                withTimeout(10_000) { model.state.first { it.page == Page.GRID && it.draft == null } }
            }.rows.single { it.store.name == "Sad" }
            scenario.onActivity { model.open(saved.card.id) }
            showAndClose(R.string.photo_front, recreate = true)
            showAndClose(R.string.photo_back)
            ui.onNodeWithText(app.getString(R.string.customer_number)).assertDoesNotExist()
        }
    }

    @Test fun manualCustomCardDisplaysBarcodeNameAndOffersLocalTileStyles() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                model.form()
            }
            ui.onNodeWithText("EAN-13", substring = true).assertExists()
            val tileChoice = ui.onNodeWithText(ctx.getString(R.string.tile_style), substring = true)
            tileChoice.performScrollTo().performClick()
            ui.onNodeWithText(ctx.getString(R.string.tile_logo)).assertDoesNotExist()
            ui.onNode(hasText(ctx.getString(R.string.store_color)) and hasAnyAncestor(isPopup())).performClick()
        }
    }

    @Test fun paletteWrapsAndSelectionKeepsSwatchesInPlace() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                activity.setContent {
                    val density = Density(LocalDensity.current.density, fontScale = 1.3f)
                    CompositionLocalProvider(LocalDensity provides density) {
                        cz.cartkit.app.ui.theme.NakupyTheme(Appearance(), false) {
                            Column(Modifier.width(240.dp).verticalScroll(rememberScrollState())) {
                                StoreFields(requireNotNull(model.state.collectAsState().value.draft), model)
                            }
                        }
                    }
                }
            }
            val green = ui.onNodeWithText(ctx.getString(R.string.swatch_green))
            val gray = ui.onNodeWithText(ctx.getString(R.string.swatch_gray))
            gray.performScrollTo().assertIsDisplayed()
            fun offset() = gray.fetchSemanticsNode().positionInRoot - green.fetchSemanticsNode().positionInRoot
            val before = offset()
            assertTrue(before.y >= green.fetchSemanticsNode().size.height)
            gray.performClick().assertIsSelected()
            assertEquals(before, offset())
            green.assertIsNotSelected()
        }
    }

    @Test fun scannedGtinReportsMissingDigitAndBadChecksum() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.begin()
                for ((digits, error) in listOf("590124123457" to BarcodeError.LENGTH,
                    "5901234123458" to BarcodeError.CHECKSUM, "5901234123457" to null)) {
                    model.select(Scan(digits, BarcodeFormat.EAN_13))
                    assertEquals(error, model.state.value.invalidCode)
                    assertEquals(digits, model.state.value.draft?.number)
                }
            }
        }
    }

    @Test fun savingAfterMergeKeepsTheRestoredCardAndOffersTheRefusedDraft() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val repo = CardStorage.repository(app)
        val store = repo.createStore("Test", 42)
        val card = repo.createCard(store.id, "001", "NONE", "001")
        val restored = card.copy(note = "Restored", updatedAt = card.updatedAt + 1)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var model: CardsViewModel
                scenario.onActivity { activity ->
                    model = ViewModelProvider(activity)[CardsViewModel::class.java]
                    model.edit(StoreCard(card, store))
                    model.field { it.copy(note = "Draft") }
                }
                synchronized(CardStorage) {
                    val incoming = DataSnapshot(stores = listOf(store), cards = listOf(restored))
                    repo.restore(repo.preview(incoming, false), card.id.toString()) {}
                    CardStorage.changed()
                }
                scenario.onActivity { model.save() }
                val state = runBlocking { withTimeout(10_000) { model.state.first { !it.busy } } }
                assertNull(state.draft)
                assertEquals(Page.DETAIL, state.page)
                assertEquals(card.id, state.selected)
                assertEquals(restored, state.rows.single { it.card.id == card.id }.card)
                assertEquals(R.string.card_draft_conflict_kept, state.error)
                assertEquals("Draft", state.storedDraft?.note)
                scenario.onActivity {
                    model.discardStoredDraft(model.state.value.storedLineage)
                    model.edit(state.rows.single { row -> row.card.id == card.id })
                    assertEquals(restored, model.state.value.draft?.original)
                    assertNull(model.state.value.error)
                }
            }
        } finally {
            repo.deleteCard(card.id)
            repo.deleteStore(store.id)
        }
    }
}
