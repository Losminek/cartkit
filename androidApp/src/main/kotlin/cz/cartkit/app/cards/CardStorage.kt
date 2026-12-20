package cz.cartkit.app.cards

import android.app.Application
import cz.cartkit.app.appearanceStore
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.readAppearance
import cz.cartkit.app.recipes.Recipes
import cz.cartkit.app.lists.OpenAisleOrders
import cz.cartkit.app.lists.widget.WidgetUpdates
import cz.cartkit.app.lists.widget.widgetUpdates
import cz.cartkit.shared.CardDeletion
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.openShoppingRepository
import cz.cartkit.shared.list.ItemPhotos
import cz.cartkit.shared.list.itemCleanupDue
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** The UI can have overlapping activity instances. Publication and garbage collection share a lock. */
internal object CardStorage {
    val version = kotlinx.coroutines.flow.MutableStateFlow(0L)
    // A second activity can collect photos while the first is showing Undo.
    /** The last deletion of each model. Its photos stay on the disk as long as it can be undone. */
    private val undoPhotos = java.util.Collections.synchronizedMap(java.util.WeakHashMap<CardsViewModel, CardDeletion>())
    fun retainUndoPhotos(owner: CardsViewModel, deletion: CardDeletion) { undoPhotos[owner] = deletion }
    fun retainsUndoPhotos(owner: CardsViewModel, deletion: CardDeletion) = undoPhotos[owner] === deletion
    fun releaseUndoPhotos(owner: CardsViewModel) { undoPhotos.remove(owner) }
    /** A newer deletion of the same owner keeps its own photos. */
    fun releaseUndoPhotos(owner: CardsViewModel, deletion: CardDeletion) { undoPhotos.remove(owner, deletion) }
    fun retainedPhotoPaths() = synchronized(undoPhotos) {
        undoPhotos.values.flatMap { with(it.card) { listOfNotNull(frontPhotoPath, backPhotoPath, customImagePath) } }
    }
    private var updates: WidgetUpdates? = null

    @Synchronized fun requestWidgetUpdate(app: Application) {
        if (testRoot != null && updates == null) return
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
    @Synchronized fun logos(app: Application): CardLogos {
        logoService?.let { return it }
        val recipes = recipes(app)
        return CardLogos(
            recipes.bundles(),
            logosEnabled = { readAppearance(app.appearanceStore.committedPreferences()).logos },
            checkRecipes = { recipes.scheduler()?.check() },
        ).also { logoService = it }
    }
    private var instance: ShoppingRepository? = null
    private var recovered = false
    private val scratchLock = Any()
    private var scratch: File? = null

    private var draftStore: CardDrafts? = null
    /** Has its own lock like the photo scratch: opening the form never waits for the database. */
    fun drafts(app: Application): CardDrafts = synchronized(scratchLock) {
        draftStore ?: CardDrafts((testRoot ?: app.noBackupFilesDir).resolve("card-draft")).also { draftStore = it }
    }

    private fun draftRoot(app: Application) = (testRoot ?: app.cacheDir).resolve("card-drafts")

    fun photoScratch(app: Application): File = synchronized(scratchLock) {
        scratch ?: draftRoot(app).also {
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
            database.onAisleTripFinished = { requestWidgetUpdate(app) }
            onRestore("aisle-orders") { OpenAisleOrders.reset(app, null) }
            if (testRoot == null) cleanSharedCards(app)
            synchronized(scratchLock) {
                // Once initialized, scratch contains only drafts owned by this process.
                if (scratch == null) {
                    draftRoot(app).listFiles { _, name -> name.startsWith("share-") }?.forEach(::deleteShareDraft)
                }
            }
            cz.cartkit.shared.backup.RestoreFiles(mediaRoot(app), database).recover()
            val legacy = mediaRoot(app).toPath().resolve("logos")
            try {
                if (Files.isDirectory(legacy, LinkOption.NOFOLLOW_LINKS)) {
                    Files.newDirectoryStream(legacy).use { paths -> paths.forEach(Files::deleteIfExists) }
                }
                Files.deleteIfExists(legacy)
            } catch (_: java.io.IOException) {
                android.util.Log.w("CardStorage", "Legacy logo cleanup incomplete")
            } catch (_: java.nio.file.DirectoryIteratorException) {
                android.util.Log.w("CardStorage", "Legacy logo directory unreadable")
            }
            if (testRoot == null) app.deleteSharedPreferences("recipe-logo-sources")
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
        val (oldScratch, oldDrafts) = synchronized(scratchLock) {
            val old = scratch to draftStore
            testRoot = root
            scratch = null
            draftStore = null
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
                    draftStore?.close()
                    draftStore = oldDrafts
                }
                recovered = wasRecovered
                instance = previous
            }
        }
    }
}
