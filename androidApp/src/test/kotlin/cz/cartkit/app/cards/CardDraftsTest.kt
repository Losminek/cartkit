package cz.cartkit.app.cards

import cz.cartkit.app.media.PreparedPhoto
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.card.PhotoSlot
import cz.cartkit.shared.card.TileStyle
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.testng.annotations.AfterMethod
import org.testng.annotations.BeforeMethod
import org.testng.annotations.Test

class CardDraftsTest {
    private lateinit var root: File
    private val file get() = root.resolve("draft.bin")
    private val opened = mutableListOf<CardDrafts>()

    @BeforeMethod fun create() { root = Files.createTempDirectory("card-drafts").toFile() }
    @AfterMethod fun clean() {
        opened.forEach { it.close() }
        opened.clear()
        root.deleteRecursively()
    }

    private fun store() = CardDrafts(root).also { opened += it }
    private fun CardDrafts.settle() = runBlocking { withTimeout(10_000) { flush() } }
    private fun saved(name: String, prepared: Map<PhotoSlot, PreparedPhoto> = emptyMap()) =
        SavedDraft(Draft(name = name, prepared = prepared), Draft(), Page.FORM)
    private fun CardDrafts.open(editor: Any, value: SavedDraft? = null) = assertTrue(start(editor, stored.value.lineage, value))
    private fun photo(directory: File, name: String) = PreparedPhoto(directory.resolve(name).apply { mkdirs() })
        .apply { image.writeText(name); thumb.writeText("small $name") }

    @Test fun fileKeepsEveryFieldExactly() {
        val photos = root.resolve("photos")
        val draft = Draft(chain = "lidl", name = "Žluťoučký 🛒", color = -5, number = "00 12", value = "\u001d\u0000x",
            format = BarcodeFormat.CODE_128, customerNumber = "0007", encoding = "UTF-8", note = "ř".repeat(70_000),
            date = "někdy", tile = TileStyle.PHOTO, paths = mapOf(PhotoSlot.BACK to "cards/a.jpg"),
            prepared = mapOf(PhotoSlot.FRONT to PreparedPhoto(photos.resolve("photo-1"))), barcodeInputMode = BarcodeInputMode.MANUAL)
        val value = SavedDraft(draft, Draft(encoding = null, barcodeInputMode = BarcodeInputMode.VERBATIM), Page.METHOD,
            RowVersion(Uuid.random(), 3, 4), RowVersion(Uuid.random(), 5, 6))
        val bytes = encodeDraft(value, photos)
        assertEquals(value, decodeDraft(bytes, photos))

        for (length in listOf(0, 3, 10, bytes.size / 2, bytes.size - 1)) {
            val failure = runCatching { decodeDraft(bytes.copyOf(length), photos) }.exceptionOrNull()
            assertTrue(failure is IOException || failure is IllegalArgumentException, "$length bytes: $failure")
        }
    }

    @Test fun unreadableFileIsRemovedAndTheStoreStartsEmpty() {
        root.mkdirs()
        file.writeText("not a draft")
        val store = store()
        assertNull(store.load())
        store.settle()
        assertFalse(file.exists())
    }

    @Test fun nextProcessFindsTheDraftAndOnlyItsPhotos() {
        val first = store()
        val kept = first.keep(photo(root.resolve("scratch"), "photo-a"))
        val value = saved("Sad", mapOf(PhotoSlot.FRONT to kept))
        first.open("editor", value)
        first.settle()
        first.close()
        val orphan = photo(root.resolve("photos"), "photo-orphan")

        val second = store()
        assertEquals(value, second.load())
        second.settle()
        assertEquals("photo-a", kept.image.readText())
        assertFalse(orphan.image.exists())
    }

    @Test fun olderEditorCannotReplaceOrRemoveTheNewerDraft() {
        val store = store()
        store.open("older", saved("Starší"))
        val newer = saved("Novější")
        store.open("newer", newer)
        store.publish("older", saved("Opožděná"))
        store.finish("older")
        store.leave("older")
        store.settle()
        assertEquals(newer, store.saved)
        assertContentEquals(encodeDraft(newer, root.resolve("photos")), file.readBytes())

        // The newer editor discards the draft. The older one goes to the background and is destroyed later.
        store.finish("newer")
        store.publish("older", saved("Opožděná"))
        store.leave("older")
        store.settle()
        assertNull(store.saved)
        assertFalse(file.exists())
        store.close()
        assertNull(store().load())
    }

    @Test fun nothingReplacesADraftThatIsJustBeingSaved() {
        val store = store()
        val draft = saved("Sad")
        store.open("older", draft)
        val seen = store.stored.value
        assertTrue(store.reserve("older"))
        assertFalse(store.start("newer", seen.lineage))
        assertFalse(store.start("newer", seen.lineage, saved("Jiná")))
        assertFalse(store.adopt("newer", draft, expected = draft))
        assertFalse(store.drop(seen.lineage))
        assertEquals(seen, store.stored.value)
        assertEquals("older", store.owner.value)
        store.finish("older")
        store.release("older")
        assertFalse(store.adopt("newer", draft, expected = draft), "The card has just been saved")

        store.open("older", draft)
        assertTrue(store.adopt("newer", draft, expected = draft))
        assertFalse(store.reserve("older"))
        assertTrue(store.reserve("newer"))
    }

    @Test fun decisionAboutOneDraftNeverRemovesAnother() {
        val store = store()
        store.open("older", saved("Sad"))
        val decided = store.stored.value.lineage
        store.publish("older", saved("Sad u potoka"))
        assertEquals(decided, store.stored.value.lineage, "Typing does not withdraw the decision")

        fun refused(reason: String) {
            val before = store.stored.value
            assertFalse(store.drop(decided), reason)
            assertFalse(store.start("newer", decided), reason)
            assertFalse(store.start("newer", decided, saved("Třetí")), reason)
            assertEquals(before, store.stored.value, reason)
        }
        assertTrue(store.adopt("other", saved("Sad"), expected = requireNotNull(store.saved)))
        refused("Continued in another activity")
        store.finish("other")
        refused("Saved")
        store.open("older", saved("Další"))
        refused("Replaced")
        assertTrue(store.drop(store.stored.value.lineage))
        assertNull(store.saved)
    }

    @Test fun startThatNobodyWasAskedAboutNeverReplacesChanges() {
        val store = store()
        val untouched = Draft()
        store.open("editor", SavedDraft(untouched, untouched, Page.FORM))
        val read = store.stored.value.lineage
        store.publish("editor", SavedDraft(untouched.copy(number = "0007"), untouched, Page.FORM))
        assertFalse(store.start("external", read, asked = false))
        assertEquals("0007", store.saved?.draft?.number)
        assertTrue(store.owner.value === "editor")
        assertTrue(store.start("external", read, asked = true), "The user agreed to lose them")

        store.open("editor", SavedDraft(untouched, untouched, Page.FORM))
        assertTrue(store.start("external", store.stored.value.lineage, asked = false), "Nothing to lose")
    }

    @Test fun discardedDraftIsNotPublishedByTheWriteInProgress() {
        val dropped = LinkedBlockingQueue<Boolean>()
        lateinit var store: CardDrafts
        store = CardDrafts(root) {
            // Between the finished temporary file and its rename. Closing here keeps the next write from removing the file.
            dropped.put(store.drop(store.stored.value.lineage))
            store.close()
        }.also { opened += it }
        store.open("editor", saved("Sad"))
        assertEquals(true, dropped.poll(10, TimeUnit.SECONDS))
        // Waits for the write in progress.
        store.close()
        assertFalse(file.exists())
        assertFalse(root.resolve("draft.tmp").exists())
    }

    @Test fun stopBeforeTheFirstReadKeepsTheFileAndPhotos() {
        val first = store()
        val photo = first.keep(photo(root.resolve("scratch"), "photo-a"))
        val value = saved("Sad", mapOf(PhotoSlot.FRONT to photo))
        first.open("editor", value)
        first.settle()
        first.close()

        // Unconfined runs the writer inside hurry(), so it is certainly the first to touch the file.
        val second = CardDrafts(root, Dispatchers.Unconfined).also { opened += it }
        second.hurry()
        assertTrue(file.exists())
        assertEquals(value, second.load())
        assertEquals("photo-a", photo.image.readText())
    }

    @Test fun replacedPhotoStaysUntilTheFileStopsReferringToIt() {
        val writing = LinkedBlockingQueue<CountDownLatch>()
        val store = CardDrafts(root) { CountDownLatch(1).also(writing::put).await(10, TimeUnit.SECONDS) }.also { opened += it }
        fun nextWrite() = requireNotNull(writing.poll(10, TimeUnit.SECONDS))
        val photos = root.resolve("photos")
        fun photosOnDisk() = decodeDraft(file.readBytes(), photos).draft.prepared.values
        val old = store.keep(photo(root.resolve("scratch"), "photo-old"))
        val new = store.keep(photo(root.resolve("scratch"), "photo-new"))
        val value = saved("Sad", mapOf(PhotoSlot.FRONT to old))
        store.open("editor", value)
        val first = nextWrite()
        store.publish("editor", value.copy(draft = value.draft.copy(prepared = mapOf(PhotoSlot.FRONT to new))))
        first.countDown()

        // The process could end here: the file is the older one and the next write has not replaced it yet.
        val second = nextWrite()
        assertEquals(listOf(old), photosOnDisk().toList())
        assertTrue(old.image.exists())
        second.countDown()
        store.settle()
        assertEquals(listOf(new), photosOnDisk().toList())
        assertFalse(old.image.exists())
        assertTrue(new.image.exists())
    }

    @Test fun savedDraftLeavesNothingBehind() {
        val store = store()
        val photo = store.keep(photo(root.resolve("scratch"), "photo-a"))
        store.open("editor", saved("Sad", mapOf(PhotoSlot.FRONT to photo)))
        store.settle()
        assertTrue(file.exists())
        store.finish("editor")
        store.settle()
        assertNull(store.saved)
        assertFalse(file.exists())
        assertFalse(photo.image.exists())
    }

    @Test fun photosInUseSurviveTheCleanup() {
        val store = store()
        val scratch = root.resolve("scratch")
        val live = store.keep(photo(scratch, "photo-live"))
        val arriving = store.keep(photo(scratch, "photo-arriving"))
        val replaced = store.keep(photo(scratch, "photo-replaced"))
        store.open("older", saved("Starší", mapOf(PhotoSlot.FRONT to replaced)))
        store.publish("older", saved("Starší", mapOf(PhotoSlot.FRONT to live)))
        store.open("newer", saved("Novější"))
        store.settle()
        assertTrue(live.image.exists(), "The replaced editor still shows its photo")
        assertTrue(arriving.image.exists(), "The photo has not reached its draft yet")
        assertFalse(replaced.image.exists())
    }
}
