package cz.cartkit.app

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.backup.BackupViewModel
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class BackupReadCancelTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val storage = ListStorageRule { it.createShoppingList("Výlet") }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    @Test fun cancelClosesBlockedInputAndRemovesScratch() {
        val before = storage.repo.snapshot()
        val scratch = CardStorage.photoScratch(ui.activity.application)
        val entered = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val input = object : InputStream() {
            override fun read(): Int {
                entered.countDown()
                closed.await()
                throw IOException()
            }
            override fun close() = closed.countDown()
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[BackupViewModel::class.java] }
        val settings = ui.activity.getString(R.string.settings)
        val settingsTab = hasText(settings) and hasClickAction()
        ui.waitUntil(10_000) { ui.onAllNodes(settingsTab).fetchSemanticsNodes().isNotEmpty() }
        ui.onNode(settingsTab).performClick()
        try {
            ui.runOnIdle { model.read(fromCatima = false) { input } }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(scratch.listFiles().orEmpty().any { it.resolve("input").isFile })
            val cancelAction = hasText(ui.activity.getString(R.string.backup_cancel_read)) and hasClickAction()
            ui.waitUntil(10_000) { ui.onAllNodes(cancelAction).fetchSemanticsNodes().isNotEmpty() }
            val cancel = ui.onNode(cancelAction)
            cancel.performScrollTo().assertIsDisplayed()
            val state = runBlocking {
                val finished = async(Dispatchers.Unconfined) {
                    val idle = model.state.first { !it.busy }
                    System.nanoTime() to idle
                }
                var start = 0L
                cancel.performSemanticsAction(SemanticsActions.OnClick) { click ->
                    start = System.nanoTime()
                    assertTrue(click())
                }
                val (end, idle) = withTimeout(1_000) { finished.await() }
                assertTrue(end - start in 0..TimeUnit.SECONDS.toNanos(1))
                idle
            }
            assertEquals(0L, closed.count)
            assertFalse(state.reading)
            assertNull(state.message)
            assertNull(state.preview)
            assertArrayEquals(emptyArray<String>(), scratch.list())
            assertEquals(before, storage.repo.snapshot())
            cancel.assertDoesNotExist()
        } finally {
            input.close()
        }
    }
}
