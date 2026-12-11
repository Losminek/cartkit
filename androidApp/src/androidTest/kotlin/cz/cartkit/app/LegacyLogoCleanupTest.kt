package cz.cartkit.app

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule

class LegacyLogoCleanupTest {
    private val storage = ListStorageRule()
    @get:Rule val rule: TestRule = storage

    @Test fun startupRemovesLegacyCacheAndKeepsCardMedia() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
        val legacy = storage.root.resolve("logos").apply { mkdir() }
        legacy.resolve("lidl.png").writeBytes(byteArrayOf(1))
        val keep = storage.root.resolve("cards").apply { mkdir() }.resolve("keep").apply { writeText("keep") }
        CardStorage.repository(app)
        assertFalse(legacy.exists())
        assertEquals("keep", keep.readText())
    }
}
