package cz.cartkit.app.recipes

import android.app.Application
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.net.GuardedHttp
import java.io.File
import kotlinx.coroutines.sync.Mutex

/** Také aktualizace v 06 musí použít tuto instanci, aby sdílela transakční hranici úložiště. */
internal class Recipes(private val app: Application, private val root: File, private val isolatedRepo: ShoppingRepository?) {
    companion object {
        val http by lazy { GuardedHttp() }
    }

    private val offline = if (isolatedRepo != null) HttpPort { _, _, _ ->
        throw RecipeError("Izolované úložiště", FailureKind.NETWORK)
    } else null
    private val keys by lazy { BcRecipeCrypto.validateRecipeKeys(RecipeKeys.trusted, RecipeKeys.revoked) }
    private val requestGate = Mutex()
    private var checker: RecipeCheckScheduler? = null

    /** Letáky a detail karty podporovaného řetězce kontrolují sadu při otevření.
     *  Karty používají stejný plánovač při zapnutých logách a s alespoň jednou kartou známého řetězce. */
    @Synchronized
    fun scheduler(): RecipeCheckScheduler? {
        if (isolatedRepo != null) return null
        checker?.let { return it }
        val bundles = bundles() ?: return null
        val store = FileRecipeCheckStore(root.toPath().resolve("recipes-check"))
        return RecipeCheckScheduler(keys, listOf(githubRecipeEndpoint), store, System::currentTimeMillis, requestGate) {
            GitHubRecipeSource(http).checkAttempt(bundles)
        }.also { checker = it }
    }

    @Volatile private var flyerService: FlyerRefresher? = null

    /** Vytváří se až pro letákové obrazovky. Volající provádí DB a souborové operace na IO. */
    fun flyers(): FlyerRefresher? {
        flyerService?.let { return it }
        // Pořadí monitorů je CardStorage → Recipes. Repozitář získáme ještě před zamčením této instance.
        val repo = isolatedRepo ?: CardStorage.repository(app)
        return synchronized(this) {
            flyerService?.let { return it }
            val manager = bundles() ?: return null
            FlyerRefresher(repo, {
                (manager.state() as? BundleResult.Ok)?.value?.content ?: manager.bundledContent
            }, { scheduler()?.check() }, requestGate, { contact -> offline ?: OkFlyerHttpPort(http, onContact = contact) },
                offline ?: OkFlyerHttpPort(http, timeoutMs = 30_000), DiskFlyerImages(root.toPath().resolve("flyers")),
                System::currentTimeMillis, composer = AndroidPageComposer).also { flyerService = it }
        }
    }

    private var instance: RecipeBundles? = null

    @Synchronized
    fun bundles(): RecipeBundles? {
        instance?.let { return it }
        val packageInfo = app.packageManager.getPackageInfo(app.packageName, 0)
        val version = try { Math.toIntExact(packageInfo.longVersionCode) }
            catch (_: ArithmeticException) { return null }
        return RecipeBundles(
            BundleVerifier(BcRecipeCrypto, version, SUPPORTED_RECIPE_SCHEMA,
                publicKeys = (keys as? BundleResult.Ok)?.value.orEmpty(), revokedIds = RecipeKeys.revoked),
            FileRecipeStorage(root.toPath().resolve("recipes")), AssetRecipeSource(app.assets)
        ).also { instance = it }
    }
}
