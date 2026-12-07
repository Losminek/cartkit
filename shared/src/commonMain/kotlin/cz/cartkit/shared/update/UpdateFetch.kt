package cz.cartkit.shared.update

import cz.cartkit.shared.flyer.FailureKind
import cz.cartkit.shared.flyer.HttpPort
import cz.cartkit.shared.flyer.HttpResult
import cz.cartkit.shared.flyer.RecipeError
import cz.cartkit.shared.net.HttpDeadline
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

const val SOURCE_TIMEOUT_MS = 5_000L

enum class UpdateError { NETWORK, TIMEOUT, STATUS, REDIRECT, TOO_LARGE, DOCUMENT }

sealed interface CheckResult {
    data class Accepted(val info: UpdateInfo, val body: String, val source: UpdateSource?) : CheckResult
    data class Failed(val error: UpdateError) : CheckResult
}

fun readUpdateBody(bytes: ByteArray, urls: UpdateUrls, source: UpdateSource?): CheckResult {
    if (bytes.size > UPDATE_MAX_BYTES) return CheckResult.Failed(UpdateError.TOO_LARGE)
    val info = parseUpdate(bytes, urls) ?: return CheckResult.Failed(UpdateError.DOCUMENT)
    return CheckResult.Accepted(info, bytes.decodeToString(), source)
}

fun interface UpdateHttp {
    suspend fun get(url: String): HttpResult
}

class PortUpdateHttp(private val port: HttpPort) : UpdateHttp {
    override suspend fun get(url: String) = port.get(url, emptyMap(), UPDATE_MAX_BYTES)
}

suspend fun checkForUpdate(urls: UpdateUrls, http: UpdateHttp, timeoutMs: Long = SOURCE_TIMEOUT_MS): CheckResult {
    suspend fun fetch(source: UpdateSource): CheckResult {
        // withTimeoutOrNull rozlišuje vlastní timeout od zrušení volajícím nebo nadřazeným timeoutem.
        val deadline = HttpDeadline(timeoutMs)
        return withContext(deadline) {
            withTimeoutOrNull(deadline.remaining()) {
                try {
                    fetchSource(urls, source, http)
                } catch (e: RecipeError) {
                    val error = when {
                        deadline.remaining().isNegative() -> UpdateError.TIMEOUT
                        e.kind == FailureKind.LIMIT -> UpdateError.TOO_LARGE
                        else -> UpdateError.NETWORK
                    }
                    CheckResult.Failed(error)
                }
            } ?: CheckResult.Failed(UpdateError.TIMEOUT)
        }
    }
    val primary = fetch(UpdateSource.WEB)
    return if (primary is CheckResult.Accepted) primary else fetch(UpdateSource.GITHUB)
}

private suspend fun fetchSource(urls: UpdateUrls, source: UpdateSource, http: UpdateHttp): CheckResult {
    var url = if (source == UpdateSource.WEB) urls.webManifest else urls.githubManifest
    for (hop in 0..3) {
        val response = http.get(url)
        when (response.status) {
            200 -> return readUpdateBody(response.body, urls, source)
            301, 302, 303, 307, 308 -> {
                val next = response.location
                if (hop == 3 || next == null || !urls.allowsRedirect(source, next)) {
                    return CheckResult.Failed(UpdateError.REDIRECT)
                }
                url = next
            }
            else -> return CheckResult.Failed(UpdateError.STATUS)
        }
    }
    error("Unreachable redirect count")
}
