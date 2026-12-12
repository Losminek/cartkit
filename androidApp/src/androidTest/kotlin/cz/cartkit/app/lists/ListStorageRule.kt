package cz.cartkit.app.lists

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.openShoppingRepository
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.nio.file.Files

/** Must wrap ActivityScenario / the Android Compose rule so its VMs see this DB from onCreate. */
internal class ListStorageRule(
    private val updates: cz.cartkit.app.lists.widget.WidgetUpdates? = null,
    private val clock: kotlin.time.Clock = kotlin.time.Clock.System,
    private val seed: (ShoppingRepository) -> Unit = {},
) : TestRule {
    lateinit var repo: ShoppingRepository
        private set
    lateinit var root: File
        private set
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            root = Files.createTempDirectory(app.cacheDir.toPath(), "m2-test-").toFile()
            repo = openShoppingRepository(app, clock, name = null)
            val restore = CardStorage.useTestStorage(repo, root, updates)
            // Tests that exercise the watch engine explicitly install their fixture-backed service.
            val productionFlyers = cz.cartkit.app.watchlist.WatchEngine.flyers
            cz.cartkit.app.watchlist.WatchEngine.flyers = { null }
            try {
                seed(repo)
                base.evaluate()
            } finally {
                cz.cartkit.app.watchlist.WatchEngine.flyers = productionFlyers
                restore()
                repo.close()
                root.deleteRecursively()
            }
        }
    }
}
