package cz.cartkit.shared.flyer

import cz.cartkit.shared.net.BodyTooLarge
import cz.cartkit.shared.net.ConnectionFailure
import cz.cartkit.shared.net.GuardedHttp
import cz.cartkit.shared.net.HttpReceipts
import java.util.concurrent.CompletableFuture
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class OkFlyerHttpPort(private val http: GuardedHttp = GuardedHttp(), private val timeoutMs: Long = 20_000,
                      private val onContact: (() -> Unit)? = null) : HttpPort {
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int): HttpResult {
        val request = FlyerHttpRequest(url, headers, maxBytes)
        return if (onContact == null) transfer(request, HttpReceipts()) else get(request)
    }

    override suspend fun get(request: FlyerHttpRequest): HttpResult = coroutineScope {
        val contactWrite = CompletableFuture<Boolean>()
        val receipts = HttpReceipts(contactWrite)
        // The adapter owns durable receipts until return. A late transport callback can only
        // signal this exchange, never enter SQLite or the next refresh.
        launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable + Dispatchers.IO) {
                if (receipts.contact.await()) {
                    val recorded = try {
                        onContact?.invoke()
                        request.onContact()
                        true
                    } catch (_: Exception) { false }
                    contactWrite.complete(recorded)
                    receipts.headers.await()?.let { (status, retry) -> request.onHeaders(status, retry) }
                    if (!recorded) throw RecipeError("Zápis kontaktu selhal", FailureKind.NETWORK, contacted = true)
                }
            }
        }
        try {
            transfer(request, receipts)
        } finally {
            receipts.finish()
        }
    }

    private suspend fun transfer(request: FlyerHttpRequest, receipts: HttpReceipts): HttpResult =
        try {
            http.get(request.url, timeoutMs, receipts) { status ->
                when {
                    status in 200..299 -> request.maxBytes
                    request.optional404 && status == 404 -> minOf(request.maxBytes, 64 * 1024)
                    else -> null
                }
            }
        } catch (_: BodyTooLarge) {
            throw RecipeError("Překročena velikost odpovědi", FailureKind.LIMIT, contacted = true)
        } catch (e: ConnectionFailure) {
            throw RecipeError("Přenos HTTP selhal", FailureKind.NETWORK, contacted = e.contacted)
        }
}
