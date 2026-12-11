package cz.cartkit.shared.flyer

import cz.cartkit.shared.net.HTTP_USER_AGENT
import cz.cartkit.shared.net.GuardedHttp
import java.net.URI

private const val RELEASES = "https://github.com/Losminek/cartkit-recepty/releases"
internal const val LATEST_MANIFEST = "$RELEASES/latest/download/manifest.json"
val githubRecipeEndpoint = RecipeEndpoint(LATEST_MANIFEST, EndpointRole.PRIMARY)
private val taggedManifest = Regex(Regex.escape(RELEASES) + """/download/r([1-9][0-9]{0,18})/manifest\.json""")
private val hosting = RecipeEndpointPolicy(setOf("github.com", "release-assets.githubusercontent.com"))

/** Jedna instance na kontrolu. Verzi všech souborů určuje první Location manifestu. */
class GitHubRecipeSource : RecipeUpdateSource {
    private val port: HttpPort
    constructor(port: HttpPort) { this.port = port }
    constructor(http: GuardedHttp) {
        port = OkFlyerHttpPort(http, onContact = { contacted = true })
    }

    @Volatile var contacted = false
        private set
    var noRelease = false
        private set
    private var tag: Long? = null

    override suspend fun envelope(): Envelope? {
        check(tag == null)
        val manifest = download(LATEST_MANIFEST, MANIFEST_BYTES, latest = true) ?: return null
        val signature = asset("manifest.sig", SIGNATURE_BYTES)
        need(signature.size == SIGNATURE_BYTES, BundleError.LIMIT)
        return Envelope(manifest, signature, tag)
    }

    override suspend fun file(path: String, expectedSize: Int): ByteArray {
        checkPath(path)
        need(expectedSize in 0..fileLimit(path), BundleError.LIMIT)
        val bytes = asset(path, expectedSize, BundleError.COMPLETENESS)
        need(bytes.size == expectedSize, BundleError.COMPLETENESS)
        return bytes
    }

    private suspend fun asset(name: String, limit: Int, overflow: BundleError = BundleError.LIMIT) =
        checkNotNull(download("$RELEASES/download/r${checkNotNull(tag)}/$name", limit, overflow))

    private suspend fun download(initial: String, limit: Int, overflow: BundleError = BundleError.LIMIT,
                                 latest: Boolean = false): ByteArray? {
        var url = initial
        for (hop in 0..MAX_REDIRECTS) {
            when (val decision = hosting.check(RecipeEndpoint(url, EndpointRole.PRIMARY))) {
                is BundleResult.Rejected -> throw BundleException(decision.reason)
                is BundleResult.Ok -> Unit
            }
            val response = try { port.get(url, mapOf("User-Agent" to HTTP_USER_AGENT), limit) }
            catch (e: RecipeError) {
                contacted = contacted || e.contacted
                throw BundleException(if (e.kind == FailureKind.LIMIT) overflow else BundleError.NETWORK)
            }
            contacted = true
            if (latest && hop == 0 && response.status == 404) {
                noRelease = true
                return null
            }
            if (response.status in setOf(301, 302, 303, 307, 308)) {
                need(hop < MAX_REDIRECTS, BundleError.LIMIT)
                val location = response.location ?: throw BundleException(BundleError.VALIDATION)
                need(location.isNotEmpty() && location.length <= MAX_URL, BundleError.VALIDATION)
                url = try { URI(url).resolve(URI(location)).toString() }
                catch (_: java.net.URISyntaxException) { throw BundleException(BundleError.VALIDATION) }
                if (latest && hop == 0) tag = taggedManifest.matchEntire(url)?.groupValues?.get(1)?.toLongOrNull()
                    ?: throw BundleException(BundleError.VALIDATION)
                continue
            }
            need(response.status == 200, BundleError.NETWORK)
            need(!latest || tag != null, BundleError.VALIDATION)
            need(response.body.size <= limit, overflow)
            return response.body
        }
        throw BundleException(BundleError.LIMIT)
    }
}

fun GitHubRecipeSource.checkAttempt(bundles: RecipeBundles): RecipeCheckAttempt = object : RecipeCheckAttempt {
    override val contacted get() = this@checkAttempt.contacted
    override suspend fun run(): CheckResult = when (val result = bundles.update(this@checkAttempt)) {
        is BundleResult.Ok -> CheckResult(if (noRelease) CheckStatus.NO_RELEASE else CheckStatus.SUCCESS)
        is BundleResult.Rejected -> CheckResult(CheckStatus.FAILED, result.reason)
    }
}
