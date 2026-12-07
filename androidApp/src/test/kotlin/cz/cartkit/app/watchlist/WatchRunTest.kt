package cz.cartkit.app.watchlist

import cz.cartkit.shared.watch.WatchTransfer
import kotlin.test.*
import kotlinx.coroutines.*

class WatchRunTest {
    @Test fun chainsContactsAndPacing() = runBlocking {
        var time = 0L
        val now = 100_000_000L
        val starts = mutableListOf<Long>()
        val contacted = mutableListOf<String>()
        val attempted = mutableListOf<String>()
        WatchRun({ now }, { time }, { time += it }).visit(
            mapOf("rossmann" to "", "billa" to "", "globus" to "4005", "lidl" to ""),
            true, { if (it == "billa") now - 23 * 3_600_000L else null },
            { chain, _ -> contacted.add(chain) }, { _, _ -> true },
        ) { chain, _ ->
            attempted.add(chain)
            val gate = requireNotNull(currentCoroutineContext()[WatchTransfer])
            gate.before(chain)
            starts.add(time)
            if (chain == "globus") error("offline before contact")
            gate.contact(chain)
            gate.before(chain)
            starts.add(time)
        }
        assertEquals(listOf("globus", "lidl", "rossmann"), attempted)
        assertEquals(listOf("lidl","rossmann"), contacted)
        assertEquals(listOf(0L,500L,1000L,1500L,2000L), starts)
    }

    @Test fun changedConstraintsStopBeforeSecondContact() = runBlocking {
        var allowed = true
        var requests = 0
        var contacts = 0
        WatchRun({ 1L }, { 1L }, {}).visit(mapOf("lidl" to ""), true, { null },
            { _, _ -> contacts++ }, { _, _ -> allowed }) { chain, _ ->
            val gate = requireNotNull(currentCoroutineContext()[WatchTransfer])
            gate.before(chain)
            requests++
            gate.contact(chain)
            allowed = false
            assertFailsWith<cz.cartkit.shared.watch.WatchConditionsChanged> { gate.before(chain) }
        }
        assertEquals(1, requests)
        assertEquals(1, contacts)
    }

    @Test fun timeoutAndExternalCancellation() = runBlocking {
        var stopped = false
        runWatchWorker(25) { try { awaitCancellation() } finally { stopped = true } }
        assertTrue(stopped)
        assertFailsWith<CancellationException> { runWatchWorker { throw CancellationException() } }
        assertEquals(480_000L, WATCH_RUN_TIMEOUT)
    }
}
