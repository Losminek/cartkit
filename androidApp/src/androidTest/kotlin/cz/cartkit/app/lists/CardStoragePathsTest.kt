package cz.cartkit.app.lists

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class CardStoragePathsTest {
    private val storage = ListStorageRule()
    @get:Rule val rule: TestRule = storage

    @Test fun firstRepositoryOpenRemovesAbandonedShareDraft() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val abandoned = storage.root.resolve("card-drafts/share-abandoned")
        assertTrue(abandoned.mkdirs())
        abandoned.resolve("card.zip").writeText("test")

        CardStorage.repository(app)
        assertFalse(abandoned.exists())
    }

    @Test fun firstRepositoryOpenPreservesShareDraftFromThisProcess() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val draft = CardStorage.photoScratch(app).resolve("share-active")
        assertTrue(draft.mkdir())
        val archive = draft.resolve("card.zip")
        archive.writeText("test")

        CardStorage.repository(app)
        assertEquals("test", archive.readText())
    }

    @Test fun bothPathsAreAvailableWhileStorageMonitorIsHeld() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val worker = Executors.newSingleThreadExecutor()
        val ready = CountDownLatch(1)
        val start = CountDownLatch(1)
        try {
            val paths = worker.submit<Pair<java.io.File, java.io.File>> {
                ready.countDown()
                start.await()
                CardStorage.mediaRoot(app) to CardStorage.photoScratch(app)
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            synchronized(CardStorage) {
                start.countDown()
                assertEquals(storage.root to storage.root.resolve("card-drafts"), paths.get(100, TimeUnit.MILLISECONDS))
            }
        } finally {
            start.countDown()
            worker.shutdownNow()
        }
    }
}
