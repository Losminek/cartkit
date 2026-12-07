package cz.cartkit.app.watchlist

import cz.cartkit.shared.watch.WatchConditionsChanged
import cz.cartkit.shared.watch.WatchTransfer
import kotlinx.coroutines.*

internal const val WATCH_RUN_TIMEOUT = 8 * 60_000L

/** One pass shares the pacer across chains. The contact receipt is written on the transport
 * callback, even when cancellation wins delivery of the response to the coroutine. */
internal class WatchRun(
    private val wall: () -> Long, private val elapsed: () -> Long,
    private val pause: suspend (Long) -> Unit = { delay(it) },
) {
    suspend fun visit(branches: Map<String, String>, worker: Boolean,
                      lastContact: (String) -> Long?, contact: (String, Long) -> Unit,
                      allowed: suspend (String, String) -> Boolean,
                      process: suspend (String, String) -> Unit): Boolean {
        var checked = false
        var lastStart: Long? = null
        for ((chain, branch) in branches.toSortedMap()) {
            try {
                if (!allowed(chain, branch)) continue
                // The engine matches local offers even inside the 24-hour network window.
                checked = true
                val previous = if (worker) lastContact(chain) else null
                if (previous != null && wall() - previous < 86_400_000L) continue
                val transfer = WatchTransfer(before = {
                    if (worker) lastStart?.let { last ->
                        val remaining = 500 - (elapsed() - last)
                        if (remaining > 0) pause(remaining)
                    }
                    if (!allowed(chain, branch)) throw WatchConditionsChanged()
                    lastStart = elapsed()
                }, contact = { id -> if (worker) contact(id, wall()) })
                withContext(transfer) { process(chain, branch) }
            } catch (_: WatchConditionsChanged) { currentCoroutineContext().ensureActive() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* A chain failure does not consume another chain's opportunity. */ }
        }
        return checked
    }
}

internal suspend fun runWatchWorker(timeout: Long = WATCH_RUN_TIMEOUT, run: suspend () -> Unit) {
    try { withTimeoutOrNull(timeout) { run() } }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { /* Only D33 controls retries. */ }
}
