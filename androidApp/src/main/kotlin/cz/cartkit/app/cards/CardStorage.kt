package cz.cartkit.app.cards

import android.app.Application
import cz.cartkit.app.recipes.Recipes
import cz.cartkit.app.lists.widget.WidgetUpdates
import cz.cartkit.app.lists.widget.widgetUpdates
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.openShoppingRepository
import cz.cartkit.shared.list.ItemPhotos
import cz.cartkit.shared.list.itemCleanupDue
import java.io.File

/** The UI can have overlapping activity instances. Publication and garbage collection share a lock. */
internal object CardStorage {
    val version = kotlinx.coroutines.flow.MutableStateFlow(0L)
    private var updates: WidgetUpdates? = null

    @Synchronized fun requestWidgetUpdate(app: Application) {
        if (testRoot != null) return
        val queue = updates ?: widgetUpdates(app).also { updates = it }
        queue.request()
    }

    @Synchronized fun changed() {
        version.value++
        updates?.request()
    }
    @Volatile var restoreGeneration = 0L
        private set
    @Volatile var onRestored: (() -> Unit)? = null // M7 (11)
    // M5 (09). Keep the M7 property as the reminder listener's dedicated slot.
    private val restoreListeners = mutableMapOf<String, () -> Unit>()
    @Synchronized fun onRestore(name: String, listener: () -> Unit) { restoreListeners[name] = listener }
    @Synchronized fun restored() {
        restoreGeneration++
        changed()
        onRestored?.invoke() // M7 (11)
        restoreListeners.values.toList().forEach { it() }
    }

    @Volatile private var testRoot: File? = null
    fun mediaRoot(app: Application): File = testRoot ?: app.filesDir
    private var recipeServices: Recipes? = null
    @Synchronized fun recipes(app: Application) = recipeServices ?: Recipes(app, mediaRoot(app),
        testRoot?.let { checkNotNull(instance) }).also { recipeServices = it }

    private var logoService: CardLogos? = null
    @Synchronized fun logos(app: Application) = logoService ?: (if (testRoot == null) {
        CardLogos(app, cz.cartkit.shared.chain.OkLogoTransport(cz.cartkit.app.recipes.Recipes.http), null)
    } else {
        CardLogos(app, IsolatedLogoTransport(), checkNotNull(instance))
    }).also { logoService = it }
    private var instance: ShoppingRepository? = null
    private var recovered = false
    private val scratchLock = Any()
    private var scratch: File? = null

    fun photoScratch(app: Application): File = synchronized(scratchLock) {
        scratch ?: (testRoot ?: app.cacheDir).resolve("card-drafts").also {
            // Only this process writes here. Prior process drafts have no surviving UI owner.
            check(it.deleteRecursively())
            check(it.mkdirs())
            scratch = it
        }
    }
    @Synchronized fun repository(app: Application): ShoppingRepository {
        if (updates == null && testRoot == null) updates = widgetUpdates(app)
        val database = instance ?: openShoppingRepository(app).also { instance = it }
        if (!recovered) {
            cz.cartkit.shared.backup.RestoreFiles(mediaRoot(app), database).recover()
            recovered = true
        }
        return database
    }

    @Synchronized fun collectItemPhotosIfDue(app: Application, now: Long) {
        val root = mediaRoot(app)
        val stamp = (testRoot ?: app.noBackupFilesDir).resolve("items-cleaned")
        val last = stamp.takeIf { it.isFile }?.readText()?.toLongOrNull()
        if (itemCleanupDue(last, now)) {
            val repo = repository(app)
            repo.scrubTombstones(now)
            ItemPhotos(root).collect(repo.listItems(includeDeleted = true), now)
            stamp.writeText(now.toString())
        }
    }

    /** The outer instrumentation rule owns the temporary database and media directory. */
    @Synchronized internal fun useTestStorage(database: ShoppingRepository, root: File,
        testUpdates: WidgetUpdates? = null): () -> Unit {
        check(testRoot == null)
        // M5 (09). Each isolated test storage owns its restore listeners.
        val oldListeners = restoreListeners.toMap()
        restoreListeners.clear()
        val previous = instance
        val wasRecovered = recovered
        val oldUpdates = updates
        updates = testUpdates
        val oldScratch = synchronized(scratchLock) {
            val old = scratch
            testRoot = root
            scratch = null
            old
        }
        val oldRecipes = recipeServices
        recipeServices = null
        val oldLogos = logoService
        instance = database
        recovered = false
        logoService = null
        return {
            synchronized(this) {
                restoreListeners.clear()
                restoreListeners.putAll(oldListeners)
                logoService?.close()
                logoService = oldLogos
                recipeServices = oldRecipes
                updates = oldUpdates
                synchronized(scratchLock) {
                    testRoot = null
                    scratch = oldScratch
                }
                recovered = wasRecovered
                instance = previous
            }
        }
    }
}
