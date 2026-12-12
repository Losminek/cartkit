package cz.cartkit.shared.flyer

import cz.cartkit.shared.chain.LogoPolicy
import cz.cartkit.shared.net.HTTP_USER_AGENT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val COVER_IMAGE_BYTES = 512 * 1024
const val PAGE_IMAGE_BYTES = 8 * 1024 * 1024

fun imageVariant(images: Map<String, String>, width: Int): String? {
    val numeric = images.mapNotNull { (label, url) ->
        val pixels = label.removePrefix("at")
        pixels.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it > 0 }?.let { it to url }
    }.sortedBy { it.first }
    val capped = numeric.filter { it.first <= 1600 }
    return (capped.firstOrNull { it.first >= width } ?: capped.lastOrNull() ?: numeric.firstOrNull())?.second
        ?: images["original"] ?: images.values.firstOrNull()
}

internal fun PageImages.cropUrl(): String? {
    if (overlay != null) return null // Penny requires the composed page.
    if (cropVariant != null) return images[cropVariant]
    return images.mapNotNull { (label, url) ->
        val size = label.removePrefix("at").takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()
        size?.takeIf { it > 0 }?.let { it to url }
    }.maxByOrNull { it.first }?.second
}

internal suspend fun pageImage(port: HttpPort, chain: String, url: String, redirects: Int = MAX_REDIRECTS,
                               maxBytes: Int = PAGE_IMAGE_BYTES): ByteArray {
    val policy = UrlPolicy(chain)
    var target = policy.safeUrl(url)
    var contacted = false
    try {
        repeat(redirects + 1) { hop ->
            currentCoroutineContext().ensureActive()
            val response = port.get(target, mapOf("User-Agent" to HTTP_USER_AGENT), maxBytes)
            contacted = true
            when (response.status) {
                in 200..299 -> {
                    limit(response.body.size <= maxBytes, "Velký obrázek")
                    if (LogoPolicy.type(response.body) == null) {
                        val head = response.body.decodeToString(endIndex = minOf(response.body.size, CHALLENGE_PREFIX))
                        if (isChallenge(head)) throw RecipeError("Výzva serveru",
                            FailureKind.HTTP_STATUS, response.status, contacted = true)
                        reject("Neznámý formát obrázku")
                    }
                    return response.body
                }
                301, 302, 303, 307, 308 -> {
                    limit(hop < redirects, "Limit přesměrování")
                    target = policy.redirect(target, response.location ?: reject("Chybí Location"))
                }
                else -> throw RecipeError("HTTP", FailureKind.HTTP_STATUS, response.status, contacted = true,
                    retryAfter = response.retryAfter)
            }
        }
    } catch (e: CancellationException) { throw e }
    catch (e: RecipeError) { throw RecipeError(e.message.orEmpty(), e.kind, e.status, e.diagnostics, contacted || e.contacted, e.retryAfter) }
    catch (_: Exception) { throw RecipeError("Přenos obrázku selhal", FailureKind.NETWORK, contacted = contacted) }
    error("Unreachable redirect")
}
