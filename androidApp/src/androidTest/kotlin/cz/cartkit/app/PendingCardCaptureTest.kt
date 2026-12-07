package cz.cartkit.app

import android.content.Intent
import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.nav.NEW_LIST
import cz.cartkit.shared.card.PhotoSlot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PendingCardCaptureTest {
    private val storage = ListStorageRule()
    @get:Rule val rule: TestRule = storage

    @Test fun queuedAddPreservesPhotoForItsDraft() = checkCapture(replaceDraft = false)
    @Test fun queuedAddDiscardsPhotoFromReplacedDraft() = checkCapture(replaceDraft = true)

    @Test fun queuedLookupFinishesBeforePreparingThePhoto() =
        checkCapture(replaceDraft = false, queuedTarget = AppTarget.Card(null))

    private fun checkCapture(replaceDraft: Boolean, queuedTarget: AppTarget.CardTarget = AppTarget.AddCard) {
        val capture = storage.root.resolve("capture.jpg")
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        try {
            capture.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { bitmap.recycle() }

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val intent = Intent(context, MainActivity::class.java).setAction(NEW_LIST)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<MainActivity>(intent).use { scenario ->
            lateinit var model: CardsViewModel
            // The model's IO blocks take the CardStorage monitor. Holding it here keeps the first
            // target resolving until this block returns. Without it a fast IO thread can finish before
            // withContext suspends and the target completes inside requestTarget.
            scenario.onActivity { activity -> synchronized(CardStorage) {
                model = ViewModelProvider(activity)[CardsViewModel::class.java]
                model.requestTarget(AppTarget.Card(null)) { fail("Missing card opened") }
                assertTrue(model.state.value.resolvingTarget)
                model.requestTarget(queuedTarget) { fail("Existing draft replaced") }
                model.begin()
                model.camera(PhotoSlot.FRONT)
                model.captured(capture, PhotoSlot.FRONT)
                assertTrue(capture.exists())
                if (replaceDraft) {
                    model.begin()
                    model.camera(PhotoSlot.FRONT)
                }
            } }
            val state = runBlocking {
                withTimeout(10_000) {
                    model.state.first { !it.busy && (replaceDraft || it.draft?.prepared?.containsKey(PhotoSlot.FRONT) == true) }
                }
            }
            scenario.onActivity { assertFalse(capture.exists()) }
            assertNull(state.error)
            val photo = requireNotNull(state.draft).prepared[PhotoSlot.FRONT]
            if (replaceDraft) assertNull(photo) else assertTrue(requireNotNull(photo).image.isFile)
        }
    }
}
