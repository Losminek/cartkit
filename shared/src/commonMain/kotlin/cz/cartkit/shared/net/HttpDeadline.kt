package cz.cartkit.shared.net

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** One monotonic budget shared by the redirects of a source and their transport cleanup. */
internal class HttpDeadline(timeoutMs: Long) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<HttpDeadline>
    private val end = TimeSource.Monotonic.markNow() + timeoutMs.milliseconds
    fun remaining() = -end.elapsedNow()
}
