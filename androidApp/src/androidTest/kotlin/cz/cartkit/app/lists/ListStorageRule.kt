package cz.cartkit.app.lists

import android.app.Application
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.card.CardOrder
import cz.cartkit.shared.card.cardDirectory
import cz.cartkit.shared.openShoppingRepository
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

internal data class WalletUsage(
    val openings: Map<String, Long>,
    val lastUsedAt: Map<Uuid, Long?>,
    val recentOrder: List<Uuid>,
)

/** Answers the system photo picker with a cancellation and counts its launches. */
internal fun withCancelledPhotoPicker(test: (java.util.concurrent.atomic.AtomicInteger) -> Unit) {
    val launches = java.util.concurrent.atomic.AtomicInteger()
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val monitor = object : android.app.Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: android.content.Intent): android.app.Instrumentation.ActivityResult? {
            if (intent.action != android.provider.MediaStore.ACTION_PICK_IMAGES) return null
            launches.incrementAndGet()
            return android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_CANCELED, null)
        }
    }
    instrumentation.addMonitor(monitor)
    try { test(launches) } finally { instrumentation.removeMonitor(monitor) }
}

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
    private var restore: () -> Unit = {}

    /** Forgets what the process kept about files, as if it had just started over the same data. */
    fun restartProcess() {
        restore()
        restore = CardStorage.useTestStorage(repo, root, updates)
    }

    fun walletUsage() = synchronized(CardStorage) {
        val ordered = cardDirectory(repo.activeStoreCards(), "", CardOrder.RECENT)
        WalletUsage(repo.usageCounts(), ordered.associate { it.card.id to it.card.lastUsedAt }, ordered.map { it.card.id })
    }

    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
            root = Files.createTempDirectory(app.cacheDir.toPath(), "m2-test-").toFile()
            repo = openShoppingRepository(app, clock, name = null)
            restore = CardStorage.useTestStorage(repo, root, updates)
            // Tests that exercise the watch engine explicitly install their fixture-backed service.
            val productionFlyers = cz.cartkit.app.watchlist.WatchEngine.flyers
            cz.cartkit.app.watchlist.WatchEngine.flyers = { null }
            try {
                seed(repo)
                // Tests act on a model right after it is created. Only those about a restarted process meet an unread draft.
                CardStorage.drafts(app).load()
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
