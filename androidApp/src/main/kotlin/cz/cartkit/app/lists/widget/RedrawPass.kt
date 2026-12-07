package cz.cartkit.app.lists.widget

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

internal const val KIND_TIMEOUT_MS = 5_000L

internal suspend fun redrawPass(timeoutMillis: Long, lists: suspend () -> Unit, card: suspend () -> Unit,
                               favorites: suspend () -> Unit, shortcuts: suspend () -> Unit) {
    for (redraw in listOf(lists, card, favorites, shortcuts)) {
        currentCoroutineContext().ensureActive()
        try {
            withTimeoutOrNull(timeoutMillis) { redraw() }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // A broken provider must not starve the following kinds in this pass.
        }
    }
}
