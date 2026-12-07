package cz.cartkit.shared.watch

import cz.cartkit.shared.flyer.*

/** Local replay is upstream of the policy port. Only new HTTP hops spend budget or record contact.
 * The interpreter validates cached bytes and charges its normal phase limits on replay too. */
internal class WatchProgressPort(
    private val ledger: WatchRepository, private val key: FlyerKey, private val phase: String,
    private val upstream: HttpPort,
) : HttpPort {
    override suspend fun get(url: String, headers: Map<String, String>, maxBytes: Int) =
        get(FlyerHttpRequest(url, headers, maxBytes))

    override suspend fun get(request: FlyerHttpRequest): HttpResult {
        val saved = ledger.progress(key, phase, request.url)
        if (saved.isNotEmpty()) {
            val size = saved.sumOf { it.body.size }
            limit(size <= request.maxBytes, "Velikost rozpracované odpovědi")
            val body = ByteArray(size)
            var offset = 0
            for (part in saved) {
                part.body.copyInto(body, offset)
                offset += part.body.size
            }
            return HttpResult(saved.first().status.toInt(), body, saved.first().location)
        }
        val reply = upstream.get(request)
        if (reply.body.size <= request.maxBytes && reply.retryAfter == null &&
            (reply.status in 200..299 || (reply.status == 404 && request.optional404) ||
                reply.status in setOf(301, 302, 303, 307, 308))) {
            ledger.saveProgress(key, phase, request.url, reply)
        }
        return reply
    }
}
