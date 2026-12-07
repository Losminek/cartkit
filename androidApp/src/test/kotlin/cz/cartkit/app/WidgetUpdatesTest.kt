package cz.cartkit.app

import cz.cartkit.app.lists.widget.WidgetUpdates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.assertEquals
import org.testng.annotations.Test

class WidgetUpdatesTest {
    @Test fun requestsDuringRedrawScheduleOneMorePassWithoutOverlap() = runBlocking {
        val events = mutableListOf<String>()
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            var draws = 0
            val updates = WidgetUpdates(this) {
                val pass = ++draws
                events += "start $pass"
                if (pass == 1) {
                    entered.complete(Unit)
                    release.await()
                }
                events += "end $pass"
                if (pass == 2) finished.complete(Unit)
            }
            updates.request()
            entered.await()
            repeat(3) { updates.request() }
            // Let the queued coroutine run on this event loop while the first pass is suspended.
            yield()
            assertEquals(listOf("start 1"), events)
            release.complete(Unit)
            finished.await()
        }
        assertEquals(listOf("start 1", "end 1", "start 2", "end 2"), events)
    }

    @Test fun timedOutRedrawReleasesQueuedRequest() = runBlocking {
        withTimeout(5_000) {
            val entered = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val events = mutableListOf<String>()
            val updates = WidgetUpdates(this, timeoutMillis = 100) {
                if (entered.complete(Unit)) {
                    try { awaitCancellation() }
                    finally { events += "cancelled" }
                } else {
                    events += "retry"
                    finished.complete(Unit)
                }
            }
            updates.request()
            entered.await()
            updates.request()
            finished.await()
            assertEquals(listOf("cancelled", "retry"), events)
        }
    }
}
