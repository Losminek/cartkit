package cz.cartkit.app.lists

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.PhotoSource
import cz.cartkit.shared.backup.sha256
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ListInteractionTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var list: ShoppingList
    private lateinit var target: ShoppingList
    private val storage = ListStorageRule {
        list = it.createShoppingList("Víkend")
        target = it.createShoppingList("Na výlet")
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    private lateinit var model: ListsViewModel
    private fun awaitState(predicate: (ListsState) -> Boolean) = runBlocking {
        withTimeout(10_000) { model.state.first { !it.busy && predicate(it) } }
    }

    @Before fun open() {
        val tab = hasText(ui.activity.getString(R.string.lists)) and hasClickAction()
        ui.waitUntil(10_000) { ui.onAllNodes(tab).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(tab).performClick()
        ui.runOnIdle {
            model = ViewModelProvider(ui.activity)[ListsViewModel::class.java]
            model.open(list.id)
        }
        awaitState { it.current?.list?.id == list.id }
    }

    private var captureNumber = 0
    private fun captureFile(width: Int = 320): File {
        val file = storage.root.resolve("capture-${++captureNumber}.jpg")
        val bitmap = Bitmap.createBitmap(width, 160, Bitmap.Config.ARGB_8888)
        try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) } }
        finally { bitmap.recycle() }
        return file
    }

    private fun attach() {
        val file = captureFile()
        val prev = model.state.value.draft.photo
        ui.runOnIdle {
            val camera = ListDialog.Photo(null, PhotoStage.CAMERA)
            model.dialog(camera)
            model.captured(camera, file)
        }
        awaitState { it.dialog == null && it.draft.photo != null && it.draft.photo != prev }
        ui.waitUntil(10_000) { !file.exists() }
    }

    @Test fun captureDuringFirstPublicationAttachesSecondPhoto() = runBlocking {
        val first = captureFile()
        val second = captureFile(width = 240)
        val camera = ListDialog.Photo(null, PhotoStage.CAMERA)
        // Resume inside the first publication, before the worker can finish that capture.
        val observation = async(Dispatchers.Unconfined) {
            model.state.first { it.dialog == null && it.draft.photo != null }
            val firstInputRemoved = !first.exists()
            model.dialog(camera)
            model.captured(camera, second)
            firstInputRemoved
        }
        ui.runOnIdle {
            model.dialog(camera)
            model.captured(camera, first)
        }
        val firstInputRemoved = withTimeout(10_000) { observation.await() }
        ui.waitUntil(10_000) { !second.exists() && model.state.value.dialog == null }
        val result = model.state.value
        assertNull(result.message)
        val secondPhoto = requireNotNull(result.draft.photo)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(secondPhoto.files.image.path, bounds)
        assertEquals(240, bounds.outWidth)
        assertTrue(firstInputRemoved)
    }

    private fun addWithPhoto(): ListItem {
        attach()
        ui.runOnIdle { model.type("2x mléko"); model.submit() }
        val state = awaitState { it.items.any { row -> row.text == "mléko" } }
        assertEquals(ItemDraft(), state.draft)
        val saved = state.items.single { it.text == "mléko" }
        assertEquals("2", saved.quantity)
        assertEquals(PhotoSource.CAMERA, saved.photoSource)
        assertEquals(saved.photoSha256, storage.root.resolve(requireNotNull(saved.photoPath)).sha256())
        assertTrue(storage.root.resolve(requireNotNull(saved.thumbnailPath)).isFile)
        return saved
    }

    @Test fun emptyEnterAndRotationKeepDraftUntilCommit() {
        attach()
        val files = requireNotNull(model.state.value.draft.photo).files
        ui.runOnIdle { model.submit() }
        awaitState { it.message == R.string.item_required && it.draft.photo?.files == files }
        assertTrue(storage.repo.itemsForList(list.id).isEmpty())
        val description = hasContentDescription(ui.activity.getString(R.string.item_photo_draft))
        val preview = description and hasClickAction()
        ui.waitUntil(5_000) { ui.onAllNodes(preview).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(preview).performClick()
        val image = description and hasAnyAncestor(isDialog())
        ui.waitUntil(5_000) { ui.onAllNodes(image).fetchSemanticsNodes().isNotEmpty() }
        ui.activityRule.scenario.recreate()
        ui.waitUntil(5_000) { ui.onAllNodes(image).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(image).assertIsDisplayed()
        ui.onNodeWithText(ui.activity.getString(R.string.item_photo_close)).performClick()
        ui.onNode(isDialog()).assertDoesNotExist()
        assertSame(model, ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] })
        assertTrue(files.thumb.isFile)
        ui.runOnIdle { model.type("Mouka"); model.submit() }
        val saved = awaitState { it.items.size == 1 }.items.single()
        assertTrue(storage.root.resolve(requireNotNull(saved.photoPath)).isFile)
        assertFalse(files.image.exists())
    }

    @Test fun replacingRemovingAndLeavingCleanScratch() {
        attach()
        val first = requireNotNull(model.state.value.draft.photo).files
        attach()
        assertFalse(first.image.exists())
        val second = requireNotNull(model.state.value.draft.photo).files
        ui.runOnIdle { model.removePhoto(null) }
        awaitState { it.draft.photo == null }
        ui.waitUntil(10_000) { !second.image.exists() }
        attach()
        ui.runOnIdle { model.open(null) }
        awaitState { it.selected == null }
        assertTrue(storage.root.resolve("card-drafts").listFiles().orEmpty().isEmpty())
    }

    @Test fun restoreDiscardsDraftAndPendingUndo() {
        val row = addWithPhoto()
        attach()
        val files = requireNotNull(model.state.value.draft.photo).files
        ui.runOnIdle { model.delete(row) }
        // Drain the refresh from delete before queuing undo and then the restore refresh.
        val dead = requireNotNull(awaitState { it.undo != null && it.items.none { item -> item.id == row.id } }.undo)
        val generation = model.state.value.generation
        val before = storage.repo.snapshot()
        synchronized(CardStorage) {
            val repo = storage.repo
            model.finishUndo(dead, true)
            repo.restore(repo.preview(repo.snapshot(), true), kotlin.uuid.Uuid.random().toString(), true) {}
            CardStorage.restored()
        }
        awaitState { it.generation > generation && it.draft.photo == null && it.undo == null }
        assertFalse(files.image.exists())
        ui.runOnIdle { model.open(target.id) }
        awaitState { it.selected == target.id }
        assertEquals(dead, storage.repo.listItem(dead.id))
        assertEquals(before, storage.repo.snapshot())
    }

    @Suppress("DEPRECATION")
    @Test fun shareSkipsDamagedAndMissingPhotosAndFallsBackToText() {
        val row = addWithPhoto()
        val good = requireNotNull(planShare(list.name, listOf(row), false, true))
        val photo = good.photos.single()
        val missing = photo.copy(path = "items/${row.id}/item-${kotlin.uuid.Uuid.random()}.jpg")
        val corrupt = photo.copy(path = "items/${row.id}/item-${kotlin.uuid.Uuid.random()}.jpg")
        val broken = storage.root.resolve(corrupt.path).apply { writeText("broken") }
        val metadata = photo.copy(path = "items/${row.id}/item-${kotlin.uuid.Uuid.random()}.jpg")
        val tagged = storage.root.resolve(photo.path).copyTo(storage.root.resolve(metadata.path))
        ExifInterface(tagged).apply {
            setAttribute(ExifInterface.TAG_MODEL, "Test camera")
            saveAttributes()
        }
        val invalid = listOf(photo.copy(hash = "0".repeat(64)), missing, corrupt.copy(hash = broken.sha256()), metadata.copy(hash = tagged.sha256()))
        fun share(photos: List<SharedPhoto>, expectedWarning: Int?): Intent {
            val chooser = ShareFiles.chooser(ui.activity, good.copy(photos = photos))
            assertEquals(expectedWarning, chooser.warning)
            assertEquals(invalid.size, chooser.omittedPhotos)
            assertEquals(listOf(ui.activity.componentName),
                chooser.intent.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)?.toList())
            return requireNotNull(chooser.intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT))
        }
        val mixed = share(invalid + photo, R.string.list_share_some_photos_skipped)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, mixed.action)
        assertEquals(1, mixed.clipData!!.itemCount)
        val uri = mixed.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)!!.single()
        val bytes = ui.activity.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        assertArrayEquals(storage.root.resolve(photo.path).readBytes(), bytes)
        val plain = share(invalid, R.string.list_share_all_photos_skipped)
        assertEquals(Intent.ACTION_SEND, plain.action)
        assertEquals("text/plain", plain.type)
        assertEquals(good.text, plain.getStringExtra(Intent.EXTRA_TEXT))
        assertFalse(plain.hasExtra(Intent.EXTRA_STREAM))
        val thumbnail = storage.root.resolve(requireNotNull(row.thumbnailPath))
        tagged.copyTo(thumbnail, overwrite = true)
        val damagedPair = ShareFiles.chooser(ui.activity, good)
        assertEquals(1, damagedPair.omittedPhotos)
        assertEquals(R.string.list_share_all_photos_skipped, damagedPair.warning)
        plain.clipData?.let { clip ->
            for (index in 0 until clip.itemCount) assertNull(clip.getItemAt(index).uri)
        }
    }

    @Test fun templateCopiesMediaUnderNewUuid() {
        val source = addWithPhoto()
        ui.runOnIdle { model.archive(list) }
        val archived = requireNotNull(awaitState { it.current?.list?.archived == true }.current).list
        ui.runOnIdle { model.reuse(archived, "Další výlet", null) }
        val copy = awaitState { it.current?.list?.name == "Další výlet" && it.items.size == 1 }.items.single()
        assertNotEquals(source.id, copy.id)
        assertNotEquals(source.photoPath, copy.photoPath)
        assertFalse(copy.checked)
        synchronized(CardStorage) { storage.repo.deleteShoppingList(list.id); CardStorage.changed() }
        assertEquals(source.photoSha256, storage.root.resolve(requireNotNull(copy.photoPath)).sha256())
    }

    @Suppress("DEPRECATION")
    @Test fun shareGrantsOnlyCachedCopiesAndNextShareClearsThem() {
        val row = addWithPhoto()
        val app = ui.activity.application
        val plan = requireNotNull(planShare(list.name, listOf(row), true, true))
        val chooser = ShareFiles.chooser(app, plan)
        assertNull(chooser.warning)
        val send = requireNotNull(chooser.intent.getParcelableExtra<android.content.Intent>(android.content.Intent.EXTRA_INTENT))
        assertEquals(plan.action, send.action)
        assertEquals("image/jpeg", send.type)
        assertEquals(plan.text, send.getStringExtra(android.content.Intent.EXTRA_TEXT))
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            send.flags and (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION))
        val uri = requireNotNull(send.getParcelableArrayListExtra<android.net.Uri>(android.content.Intent.EXTRA_STREAM)).single()
        assertEquals(uri, requireNotNull(send.clipData).getItemAt(0).uri)
        assertEquals("${app.packageName}.share", uri.authority)
        val copy = app.cacheDir.resolve("share").listFiles()!!.single()
        val original = storage.root.resolve(requireNotNull(row.photoPath))
        assertEquals(original.sha256(), copy.sha256())
        assertArrayEquals(copy.readBytes(), app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        val plain = ShareFiles.chooser(app, requireNotNull(planShare(list.name, listOf(row), true, false)))
        assertNull(plain.warning)
        assertFalse(copy.exists())
        assertTrue(original.isFile)
    }

    @Test fun missingTemplatePhotoShowsExplanationAndKeepsItem() {
        val old = addWithPhoto()
        assertTrue(storage.root.resolve(requireNotNull(old.thumbnailPath)).delete())
        ui.runOnIdle { model.archive(list) }
        val archived = requireNotNull(awaitState { it.current?.list?.archived == true }.current).list
        ui.runOnIdle { model.reuse(archived, "Nový výlet", null) }
        val state = awaitState { it.current?.list?.name == "Nový výlet" && it.message == R.string.list_reused_without_photo }
        val copy = state.items.single()
        assertEquals(old.text, copy.text)
        assertEquals(copy, copy.copy(photoPath = null, thumbnailPath = null, photoSha256 = null, photoSource = null))
    }

    @Test fun committedPhotoRemovalNotifiesEvenWhenOldFileCannotBeDeleted() {
        val old = addWithPhoto()
        val thumb = storage.root.resolve(requireNotNull(old.thumbnailPath))
        assertTrue(thumb.delete())
        assertTrue(thumb.mkdir())
        thumb.resolve("orphan").writeText("x")
        val version = CardStorage.version.value
        ui.runOnIdle { model.removePhoto(old) }
        awaitState { it.items.singleOrNull()?.let { row -> row.id == old.id && row.photoPath == null } == true }
        assertTrue(CardStorage.version.value > version)
    }

    @Test fun staleListRenameReportsListConflict() {
        synchronized(CardStorage) {
            storage.repo.editShoppingList(list.id, list) { it.copy(name = "Novější") }
            CardStorage.changed()
        }
        ui.runOnIdle { model.rename(list, "Starší") }
        awaitState { it.message == R.string.list_changed }
        assertEquals("Novější", storage.repo.shoppingLists().single { it.id == list.id }.name)
    }

    @Test fun archivedListRejectsUndo() {
        val row = addWithPhoto()
        ui.runOnIdle { model.delete(row) }
        val dead = requireNotNull(awaitState { it.undo != null }.undo)
        synchronized(CardStorage) { storage.repo.setArchived(list, true); CardStorage.changed() }
        ui.runOnIdle { model.finishUndo(dead, true) }
        awaitState { it.message == R.string.item_cannot_restore && it.undo == null }
        assertTrue(storage.repo.itemsForList(list.id).isEmpty())
    }

    @Test fun deletingOpenListDiscardsItsDraft() {
        attach()
        val files = requireNotNull(model.state.value.draft.photo).files
        synchronized(CardStorage) { storage.repo.deleteShoppingList(list.id); CardStorage.changed() }
        awaitState { it.selected == null && it.draft == ItemDraft() }
        assertFalse(files.image.exists())
    }

    @Test fun twoImmediateCheckboxActionsReachBothRows() {
        synchronized(CardStorage) {
            storage.repo.createListItem(list.id, "Čaj")
            storage.repo.createListItem(list.id, "Mouka")
            CardStorage.changed()
        }
        val rows = awaitState { it.items.size == 2 }.items
        ui.runOnIdle { rows.forEach(model::check) }
        awaitState { it.items.size == 2 && it.items.all { row -> row.checked } }
        assertTrue(storage.repo.itemsForList(list.id).all { it.rev == 2L })
    }

    @Test fun repeatTapWithSameTargetWritesOnlyOnce() {
        val row = synchronized(CardStorage) {
            storage.repo.createListItem(list.id, "Čaj").also { CardStorage.changed() }
        }
        ui.runOnIdle { model.check(row); model.check(row); model.open(target.id) }
        awaitState { it.selected == target.id }
        val checked = storage.repo.itemsForList(list.id).single()
        assertTrue(checked.checked)
        assertEquals(row.rev + 1, checked.rev)
    }

    @Test fun repeatedEnterAfterSubmitDoesNotReportMissingName() {
        ui.runOnIdle { model.type("Čaj"); model.submit(); model.submit() }
        val state = awaitState { it.items.size == 1 }
        assertNull(state.message)
        assertEquals("Čaj", state.items.single().text)
    }

    @Test fun staleEditsMoveAndUndoWithPhoto() {
        val row = addWithPhoto()
        synchronized(CardStorage) {
            storage.repo.setItemChecked(list.id, row.id, true)
            CardStorage.changed()
        }
        ui.runOnIdle { model.edit(row, row.text, row.quantity, row.unit, null, "stará") }
        val newer = awaitState { it.message == R.string.list_conflict && it.items.single().checked }.items.single()
        assertNull(newer.note)
        ui.runOnIdle { model.edit(newer, newer.text, newer.quantity, newer.unit, "Mléčné", "modrý obal") }
        val edited = awaitState { it.items.single().note == "modrý obal" }.items.single()
        ui.runOnIdle { model.move(edited, target.id) }
        awaitState { it.items.isEmpty() }
        ui.runOnIdle { model.open(target.id) }
        val moved = awaitState { it.current?.list?.id == target.id }.items.single()
        ui.runOnIdle { model.delete(moved) }
        val dead = requireNotNull(awaitState { it.undo != null }.undo)
        ui.runOnIdle { model.finishUndo(dead, true) }
        val restored = awaitState { it.undo == null && it.items.size == 1 }.items.single()
        assertEquals(moved.photoPath, restored.photoPath)
        assertTrue(storage.root.resolve(requireNotNull(restored.thumbnailPath)).isFile)
    }
}
