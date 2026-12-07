package cz.cartkit.shared.watch

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Deliberate stop before the next hop, independent of transport errors and job cancellation. */
class WatchConditionsChanged : kotlinx.coroutines.CancellationException("Watch conditions changed")

/** Scoped to one watch run, including refreshList. A real hop, including a redirect, calls both hooks. */
class WatchTransfer(val before: suspend (String) -> Unit, val contact: (String) -> Unit) :
    AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<WatchTransfer>
}
