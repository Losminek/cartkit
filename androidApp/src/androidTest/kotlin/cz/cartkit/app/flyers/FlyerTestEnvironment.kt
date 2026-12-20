package cz.cartkit.app.flyers

import android.app.Application
import android.graphics.Bitmap
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.flyer.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPairGenerator
import java.security.Provider
import java.security.Signature
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.nio.ByteBuffer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import org.json.JSONArray
import org.json.JSONObject

internal class FlyerTestEnvironment(app: Application, repo: ShoppingRepository, root: File,
    seenStore: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>? = null) {
    val now = AtomicLong(System.currentTimeMillis())
    val recipeChecks = AtomicLong()
    val imageRequests = AtomicLong()
    val requests = CopyOnWriteArrayList<String>()
    val title = "Testov – zahrada"
    val privateBranch = "98673125"
    @Volatile var offline = false
    @Volatile var largePage = false
    @Volatile var testOcr: cz.cartkit.shared.ocr.OcrPort? = null
    @Volatile var sourceIds = listOf("test-one")
    @Volatile var pageNumbers = (1..4).toList()
    @Volatile var unnumberedProduct = false
    @Volatile var productPage = 1
    @Volatile var holdActions: CompletableDeferred<Unit>? = null
    val productName = "Měsíční sušenka"
    @Volatile var holdList: CompletableDeferred<Unit>? = null
    @Volatile var holdImage: CompletableDeferred<Unit>? = null
    @Volatile var badPage = 0
    @Volatile var oversized = false
    private val job = SupervisorJob()
    private val files = AssetRecipeSource(app.assets).read().files + mapOf(
        "globus-prodejny.json" to
        """{"schemaVersion":1,"chain":"globus","param":"house","stores":[
            {"id":"9001","name":"Testov Sever","city":"Testov"},{"id":"9002","name":"Ukázkov","city":"Testov"},
            {"id":"$privateBranch","name":"Testov Západ","city":"Testov"}]}""".encodeToByteArray(),
        "kaufland-prodejny.json" to
            """{"schemaVersion":1,"chain":"kaufland","param":"store","stores":[
                {"id":"9101","name":"Testov Jih","city":"Testov"},{"id":"9102","name":"Ukázkov","city":"Testov"}]}""".encodeToByteArray())

    // The dependency already ships in :shared. Use its provider directly without registering
    // or replacing any process-wide Android security provider.
    private val provider by lazy {
        Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider").getDeclaredConstructor().newInstance() as Provider
    }
    private val pair by lazy { KeyPairGenerator.getInstance("Ed25519", provider).generateKeyPair() }
    private val publicBytes by lazy { pair.public.encoded.takeLast(32).toByteArray() }
    private fun bundle(sequence: Int, contents: Map<String, ByteArray> = files): BundleBytes {
        val entries = JSONArray()
        for ((path, bytes) in contents) entries.put(JSONObject().put("path", path).put("size", bytes.size)
            .put("sha256", BcRecipeCrypto.sha256(bytes).toHexString()))
        val manifest = JSONObject().put("format", 1).put("sequence", sequence).put("schemaVersion", SUPPORTED_RECIPE_SCHEMA)
            .put("minAppVersionCode", SCHEMA_2_MIN_APP)
            .put("issuedAt", Instant.ofEpochMilli(now.get()).toString()).put("files", entries)
            .put("keyId", if (sequence == 1) "apk" else BcRecipeCrypto.keyId(publicBytes)).toString().encodeToByteArray()
        val signature = if (sequence == 1) byteArrayOf() else Signature.getInstance("Ed25519", provider).run {
            initSign(pair.private)
            update(manifest)
            sign()
        }
        return BundleBytes(Envelope(manifest, signature), contents)
    }

    val bundles = RecipeBundles(BundleVerifier(BcRecipeCrypto, SCHEMA_2_MIN_APP, SUPPORTED_RECIPE_SCHEMA, listOf(publicBytes)),
        FileRecipeStorage(root.resolve("recipes").toPath()), BundledRecipeSource { bundle(1) })
    private val checkFile = FileRecipeCheckStore(root.resolve("checks").toPath())
    private var configured = false
    private val gate = Mutex()
    private fun scheduler() = RecipeCheckScheduler(BundleResult.Ok(if (configured) listOf(publicBytes) else emptyList()),
        listOf(githubRecipeEndpoint), checkFile, now::get, gate) {
        object : RecipeCheckAttempt {
            override val contacted = true
            override suspend fun run(): CheckResult {
                check(bundles.activate(bundle(2)) is BundleResult.Ok)
                return CheckResult(CheckStatus.SUCCESS)
            }
        }
    }

    fun activateWithTestLogo() {
        val catalog = JSONArray(files.getValue("chains.json").decodeToString())
        for (i in 0 until catalog.length()) {
            val row = catalog.getJSONObject(i)
            if (row.getString("chainId") == "decathlon") row.put("logo", "logo-test.webp")
        }
        val bitmap = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.MAGENTA)
        val image = try {
            ByteArrayOutputStream().use { out ->
                @Suppress("DEPRECATION")
                check(bitmap.compress(Bitmap.CompressFormat.WEBP, 100, out))
                out.toByteArray()
            }
        } finally { bitmap.recycle() }
        val payload = files + mapOf("chains.json" to catalog.toString().encodeToByteArray(), "logo-test.webp" to image)
        check(bundles.activate(bundle(2, payload)) is BundleResult.Ok)
    }

    fun activateWithoutTeta() {
        val catalog = JSONArray(files.getValue("chains.json").decodeToString())
        for (i in 0 until catalog.length()) {
            val row = catalog.getJSONObject(i)
            if (row.getString("chainId") == "teta") row.remove("recipe")
        }
        val older = (files - "teta.json") + ("chains.json" to catalog.toString().encodeToByteArray())
        check(bundles.activate(bundle(3, older)) is BundleResult.Ok)
    }

    fun enableSignedUpdate() { configured = true }

    private val date = LocalDate.now(ZoneId.of("Europe/Prague"))
    private val start = date.minusDays(1)
    val end = date.plusDays(10)
    private val detail = "https://endpoints.leaflets.schwarz/synthetic-pages"
    private val png by lazy {
        val b = Bitmap.createBitmap(if (largePage) 2000 else 32, if (largePage) 3000 else 48, Bitmap.Config.ARGB_8888)
        if (largePage) {
            val canvas = android.graphics.Canvas(b)
            canvas.drawColor(android.graphics.Color.WHITE)
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = android.graphics.Color.BLACK
                textSize = 84f
            }
            canvas.drawText(productName, 670f, 1480f, paint)
        }
        try { ByteArrayOutputStream().use { out -> check(b.compress(Bitmap.CompressFormat.PNG, 100, out)); out.toByteArray() } }
        finally { b.recycle() }
    }

    private fun image(n: Int): ByteArray {
        if (n != badPage) return png
        if (!oversized) return "GIF89a".encodeToByteArray()
        return png.copyOf().also { bytes ->
            ByteBuffer.wrap(bytes).putInt(16, 20_000).putInt(20, 20_000)
                .putInt(29, CRC32().apply { update(bytes, 12, 17) }.value.toInt())
        }
    }

    private val publication = "https://view.publitas.com/billa-cz/test"
    private fun okJson(text: String) = HttpResult(200, text.encodeToByteArray())

    private val port = HttpPort { url, _, _ ->
        requests += url
        if (offline) throw RecipeError("synthetic transport $url", FailureKind.NETWORK)
        when {
            url == "https://endpoints.leaflets.schwarz/v4/overview?client_locale=lidl/cs-CZ&region_id=0&store_id=0" ||
                url == "https://endpoints.leaflets.schwarz/v4/overview?client_locale=kaufland/cs-CZ&store_id=9101" -> {
                holdList?.await()
                val rows = sourceIds.joinToString(",") { id ->
                    """{"id":"$id","name":"$title","offerStartDate":"$start","offerEndDate":"$end",
                        "regions":[{"code":"0"}],"flyerJson":"$detail"}"""
                }
                okJson("""{"categories":[{"subcategories":[{"name":"Jih","flyers":[$rows]}]}]}""")
            }
            "/houses/" in url && "/documents?" in url -> HttpResult(200, """{"totalCount":1,"actionOffersDocuments":[
                {"actionOfferId":"local-1","actionOfferName":"$title","validFrom":"$start","validTo":"$end",
                "slug":"test","offerType":"test"}]}""".encodeToByteArray())
            url == "https://www.globus.cz/api/v1/gsoa/actionOffers/houses/9001/actionOffers/slug/test?actionOfferHistory=true" ->
                okJson("""{"storeDocuments":[{"jpgAssetsProcessed":[]}]}""")
            url == "https://www.globus.cz/api/v1/gsoa/actionOffers/houses/9001/actionProducts?page=0&pageSize=100" ->
                okJson("""{"totalCount":1,"actionProducts":[{"actionOfferId":"local-1","name":"$productName","actualPrice":23.50,"originalPrice":25}]}""")
            url == "https://www.penny.cz/api/content/page?slug=letaky" -> {
                val fmt = java.time.format.DateTimeFormatter.ofPattern("d. M. yyyy")
                okJson("""{"content":{"content":[{"content":[{},{"content":[{"content":[{"kontentId":"sample",
                    "linkUrl":"https://files.rewe.co.at/PennyIntLeaflet/CZ/test/"},{"text":"${start.format(fmt)} - ${end.format(fmt)}"}]}]}]}]}}""")
            }
            url.endsWith("/files/assets/pager.js") -> okJson("""{"bookSize":{"width":100,"height":100},
                "pages":{"defaults":{"textLayer":true},"structure":["1"],"1":{}}}""")
            url.endsWith("/search0001.xml") -> {
                fun block(text: String, x: Int) = text + "\u0002" + listOf(x, 480, 0, 25).joinToString("\u0002") +
                    "\u0002" + (1..text.length).joinToString("\u0003") { (it * 10).toString() }
                okJson("2\n" + block("Hruška", 350) + "\n" + block("23,50", 500))
            }
            url == "https://files.rewe.co.at/PennyIntLeaflet/CZ/test/files/assets/flash/pages/page0001_s.png" -> HttpResult(200, image(1))
            url.contains("/page-html5-substrates/") -> HttpResult(200, image(1))
            url == "https://www.billa.cz/api/content/page?slug=akcni-letaky" ->
                okJson("""[{"component":"teaser","linkPage":"/letaky-billa"}]""")
            url == "https://www.billa.cz/api/content/page?slug=letaky-billa" -> {
                val pattern = java.time.format.DateTimeFormatter.ofPattern("d. M. yyyy")
                okJson("""[{"component":"publication","description":"${start.format(pattern)} - ${end.format(pattern)}","url":"$publication/page/1"}]""")
            }
            url == "$publication/data.json" ->
                okJson("""{"id":"test","cacheToken":"v","numPages":1,"config":{"publicationTitle":"Testová louka"}}""")
            url == "$publication/spreads.json?version=v" -> {
                val images = listOf(200, 600, 800, 1000, 1200, 1600, 2000, 2400).joinToString(",") {
                    """"at$it":"$publication/image.png""""
                }
                okJson("""[{"pages":[{"number":1,"images":{$images},"text":"Test"}]}]""")
            }
            url == "$publication/image.png" -> HttpResult(200, image(1))
            url == detail -> {
                if (requests.count { it == detail } > 1) holdActions?.await()
                val rows = pageNumbers.joinToString(",") { n ->
                    val img = "https://imgproxy.leaflets.schwarz/test/$n"
                    val links = if (n == productPage) """[{"id":"test","displayType":"product","left":25,"top":25,"width":50,"height":50}]""" else "[]"
                    val number = if (unnumberedProduct && n == productPage) "null" else n.toString()
                    val words = if (n == 7) "Sedmá zahrada" else "test"
                    """{"number":$number,"image":"$img","zoom":"$img","keyWords":"$words","links":$links}"""
                }
                HttpResult(200, """{"flyer":{"pages":[$rows],"products":{"test":{"title":"$productName","price":23.50}}}}""".encodeToByteArray())
            }
            url.startsWith("https://imgproxy.leaflets.schwarz/test/") -> {
                holdImage?.await()
                HttpResult(200, image(url.substringAfterLast('/').toInt()))
            }
            else -> throw AssertionError("Unexpected synthetic request")
        }
    }
    val service = FlyerRefresher(repo, { (bundles.state() as BundleResult.Ok).value.content },
        { recipeChecks.incrementAndGet(); scheduler().check() }, gate, { port }, HttpPort { url, headers, max ->
            imageRequests.incrementAndGet()
            port.get(url, headers, max)
        }, DiskFlyerImages(root.resolve("flyers").toPath()), now::get)
    private val prefs = PreferenceDataStoreFactory.create(scope = CoroutineScope(job + Dispatchers.IO)) {
        root.resolve("selection.preferences_pb")
    }
    val services = FlyerServices(repo, bundles, service, prefs, { scheduler().state().primary },
        seen = seenStore ?: prefs, ocr = { context -> testOcr ?: cz.cartkit.app.ocr.TesseractOcr(context) })

    fun close() { runBlocking { job.cancelAndJoin() } }
}
