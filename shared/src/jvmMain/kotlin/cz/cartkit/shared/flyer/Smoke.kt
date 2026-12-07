package cz.cartkit.shared.flyer

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Flow
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withTimeoutOrNull

private val recipeNames = IN_APP_FLYER_CHAINS + "publitas"
internal fun recipeBytes(name: String): ByteArray {
    if (name !in recipeNames && name !in setOf("manifest", "chains", "globus-prodejny", "kaufland-prodejny")) throw RecipeError("Neznámý recept")
    return object {}.javaClass.getResourceAsStream("/flyer/recipes/$name.json")?.use { it.bounded(if (name == "manifest") MANIFEST_BYTES else RECIPE_BYTES) }
        ?: listOf("src", "shared/src").map { java.nio.file.Path.of(it, "androidMain/assets/flyer/recipes", "$name.json") }
            .firstOrNull { java.nio.file.Files.isRegularFile(it) }?.let {
                java.nio.file.Files.newInputStream(it).use { stream -> stream.bounded(if (name == "manifest") MANIFEST_BYTES else RECIPE_BYTES) }
            } ?: throw RecipeError("Chybí recept $name")
}

internal fun bundledRecipe(name: String) = Recipe.load(recipeBytes(name), mapOf("publitas" to recipeBytes("publitas")))

internal class LimitedBody(private val limit: Int) : HttpResponse.BodySubscriber<ByteArray> {
    private val result = CompletableFuture<ByteArray>()
    private val bytes = ByteArrayOutputStream()
    private lateinit var subscription: Flow.Subscription

    override fun getBody() = result
    override fun onSubscribe(s: Flow.Subscription) {
        subscription = s
        s.request(1)
    }
    override fun onNext(buffers: List<ByteBuffer>) {
        if (result.isDone) return
        for (buffer in buffers) {
            if (buffer.remaining() > limit - bytes.size()) {
                result.completeExceptionally(RecipeError("Odpověď nad 2 MiB", FailureKind.LIMIT))
                subscription.cancel()
                return
            }
            val chunk = ByteArray(buffer.remaining())
            buffer.get(chunk)
            bytes.write(chunk)
        }
        subscription.request(1)
    }
    override fun onComplete() { result.complete(bytes.toByteArray()) }
    override fun onError(error: Throwable) { result.completeExceptionally(error) }
}

internal suspend fun <T : Any> awaitSmoke(call: CompletableFuture<T>): T =
    withTimeoutOrNull(15_000) { call.await() } ?: throw RecipeError("Timeout HTTP", FailureKind.NETWORK)

internal class SmokeHttp(private val transport: HttpPort) : HttpPort {
    var count = 0
        private set
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult {
        if (count >= 15) throw RecipeError("Vyčerpáno 15 požadavků na řetězec", FailureKind.BUDGET)
        count++
        return transport.get(url, headers, maxBytes)
    }
}

private class SmokeTransport(private val client: HttpClient) : HttpPort {
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult {
        val builder = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
        headers.forEach { (key, value) -> builder.header(key, value) }
        val call = client.sendAsync(builder.GET().build()) { LimitedBody(maxBytes) }
        val answer = awaitSmoke(call)
        return HttpResult(answer.statusCode(), answer.body(), answer.headers().firstValue("location").orElse(null))
    }
}

internal data class SmokeSelection(val meta: FlyerMeta, val items: List<FlyerItem>)
internal suspend fun selectSmoke(source: Interpreter, flyers: List<FlyerMeta>): SmokeSelection {
    if (source.chainId !in PRODUCT_CHAINS) {
        val meta = if (source.chainId == "billa") flyers.firstOrNull { it.name.contains("Velký leták", ignoreCase = true) }
            else flyers.firstOrNull()
        return SmokeSelection(meta ?: reject("Chybí očekávaný leták"), emptyList())
    }
    val candidates = when (source.chainId) {
        "globus" -> flyers.filter { it.token == "MainFlyer" && baseFlyerId(it.id) == it.id }
            .sortedByDescending { it.from }
        "lidl" -> flyers
        else -> flyers.take(1)
    }
    if (source.chainId == "globus") {
        val (meta, items) = source.sampleGroups(candidates)
        return SmokeSelection(meta, items)
    }
    for (meta in candidates) {
        val items = source.items(meta, ItemSample(2, 1))
        if (items.isNotEmpty()) return SmokeSelection(meta, items)
    }
    reject("Ve vzorku chybí slíbené položky")
}

internal fun smokeChains(args: Array<String>): List<String> {
    val chains = args.drop(1)
    require(args.firstOrNull() == "smoke" && chains.isNotEmpty() && chains.distinct() == chains &&
        chains.all { it in IN_APP_FLYER_CHAINS }) { "Neplatný výběr řetězců" }
    return chains
}

internal data class SmokeCounts(val flyers: Int, val pages: Int, val items: Int, val omitted: Int)

internal suspend fun smokeChain(name: String, port: SmokeHttp, today: String): SmokeCounts {
    val source = Interpreter(bundledRecipe(name), port, today)
    val flyers = source.listCurrent()
    checkRecipe(flyers.isNotEmpty(), "Prázdný seznam letáků")
    val omitted = source.diagnostics.omittedFlyers
    val selection = selectSmoke(source, flyers)
    val pages = source.pages(selection.meta)
    checkRecipe(pages.isNotEmpty(), "Leták nemá stránky")
    return SmokeCounts(flyers.size, pages.size, selection.items.size, omitted)
}

suspend fun main(args: Array<String>) {
    if (args.firstOrNull() in setOf("manifest", "verify", "pubkey")) {
        releaseCommand(args)
        return
    }
    val chains = smokeChains(args)
    val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8))
        .followRedirects(HttpClient.Redirect.NEVER).build()
    val today = LocalDate.now(ZoneId.of("Europe/Prague")).toString()
    var failed = false
    for (name in chains) {
        val port = SmokeHttp(SmokeTransport(client))
        try {
            val result = smokeChain(name, port, today)
            println("$name letáků=${result.flyers} stránek=${result.pages} položek=${result.items} vynecháno=${result.omitted} HTTP=${port.count}")
        } catch (e: RecipeError) {
            System.err.println("$name chyba=${e.kind} HTTP=${port.count}")
            failed = true
        }
    }
    if (failed) kotlin.system.exitProcess(1)
}
