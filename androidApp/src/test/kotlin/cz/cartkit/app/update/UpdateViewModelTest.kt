package cz.cartkit.app.update

import androidx.lifecycle.viewmodel.initializer
import cz.cartkit.shared.flyer.HttpResult
import cz.cartkit.shared.update.*
import java.nio.file.Files
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*

class UpdateViewModelTest {
    private val urls = UpdateUrls("https://www.daniel.losak.cz/cartkit", "https://github.com/Losminek/cartkit")
    private val bytes get() = checkNotNull(javaClass.getResourceAsStream("/update/fixture.json")).use { it.readBytes() }

    private class Store : UpdateStore {
        var record = UpdateState()
        var writes = 0
        var body: String? = null
        var reads = 0
        override fun load(parseBody: (ByteArray) -> UpdateInfo?): UpdateState {
            reads++
            return record.copy(info = body?.let { parseBody(it.encodeToByteArray()) })
        }
        override fun enable(value: Boolean) { record = record.copy(enabled = value) }
        override fun hide(code: Int) { record = record.copy(dismissed = code) }
        override fun completed(time: Long, result: CheckResult) {
            writes++
            record = record.copy(lastAttempt = time, failed = result is CheckResult.Failed)
            if (result is CheckResult.Accepted) {
                record = record.copy(lastSuccess = time)
                body = result.body
            }
        }
    }

    private class Harness(
        auto: Boolean = true,
        val store: Store = Store(),
        currentCode: Int = 1,
        io: CoroutineDispatcher = Dispatchers.Unconfined,
        main: CoroutineDispatcher = Dispatchers.Unconfined,
        check: suspend () -> CheckResult,
    ) {
        var signerReads = 0
        var clock = 10L
        var calls = 0
        val session = UpdateSession(store, CoroutineScope(main), auto, { clock },
            currentCode, 35, { signerReads++; listOf("aa".repeat(32)) }, io) { calls++; check() }
        val model = UpdateViewModel(session)
        fun offer() = session.offer(session.state.value)
        fun restart() { model.onStop(false); model.onStart() }
    }

    private class QueuedDispatcher : CoroutineDispatcher() {
        private val queue = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.addLast(block) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    @Test fun firstStartWaitsForStoredStateAndSigners() {
        val io = QueuedDispatcher()
        val main = QueuedDispatcher()
        val h = Harness(io = io, main = main) { CheckResult.Failed(UpdateError.NETWORK) }
        h.store.body = bytes.decodeToString()
        h.model.onStart()
        h.restart()
        main.drain()
        assertEquals(0, h.store.reads)
        assertEquals(0, h.signerReads)
        assertEquals(0, h.calls)
        assertNull(h.offer())
        io.drain()
        assertEquals(1, h.store.reads)
        assertEquals(1, h.signerReads)
        assertEquals(0, h.calls)
        main.drain()
        assertEquals(1, h.calls)
        assertNotNull(h.offer())
    }

    @Test fun stopDuringLoadDefersAutomaticCheckUntilForeground() {
        val io = QueuedDispatcher()
        val h = Harness(io = io) { CheckResult.Failed(UpdateError.NETWORK) }
        h.model.onStart()
        h.model.onStop(false)
        io.drain()
        assertEquals(0, h.calls)
        h.model.onStart()
        assertEquals(1, h.calls)
    }

    @Test fun everyFailureKeepsTheLastOffer() {
        for (error in UpdateError.entries) {
            var result = readUpdateBody(bytes, urls, UpdateSource.WEB)
            val h = Harness { result }
            h.model.onStart()
            val offered = assertNotNull(h.offer())
            result = CheckResult.Failed(error)
            h.session.check()
            assertTrue(h.session.state.value.failed, error.name)
            assertEquals(offered, h.offer(), error.name)
        }
    }

    @Test fun successfulReplacementReevaluatesTheOffer() {
        val body = bytes.decodeToString()
        val original = readUpdateBody(bytes, urls, UpdateSource.WEB)
        for (replacement in listOf(
            body.replace("1.2.4", "1.2.2").replace("10204", "10202"),
            body.replace("1.2.4", "1.2.3").replace("10204", "10203"),
            body.replace("aa".repeat(32), "bb".repeat(32)),
        )) {
            var result = original
            val h = Harness(currentCode = 10203) { result }
            h.model.onStart()
            assertNotNull(h.offer())
            result = assertIs<CheckResult.Accepted>(readUpdateBody(replacement.encodeToByteArray(), urls, UpdateSource.WEB))
            h.session.check()
            assertFalse(h.session.state.value.failed)
            assertNull(h.offer())
        }
    }

    @Test fun restartAfterFailureRevalidatesBodyAndInstalledVersion() {
        var result = readUpdateBody(bytes, urls, UpdateSource.WEB)
        val first = Harness { result }
        first.model.onStart()
        val original = assertNotNull(first.offer())
        result = CheckResult.Failed(UpdateError.STATUS)
        first.session.check()
        first.model.onStop(false)
        fun reopen(code: Int = 1): UpdateInfo? {
            val h = Harness(store = first.store, currentCode = code) { fail("Unexpected check") }
            h.model.onStart()
            assertTrue(h.session.state.value.failed)
            return h.offer()
        }
        assertEquals(original, reopen())
        assertNull(reopen(original.versionCode))
        first.store.body = "{}"
        assertNull(reopen())
    }

    @Test fun failedCompletionThrottlesUntilDueOrClockRollback() {
        val h = Harness { CheckResult.Failed(UpdateError.NETWORK) }
        h.model.onStart()
        h.clock += 86_399_999
        h.restart()
        assertEquals(1, h.calls)
        h.clock++
        h.restart()
        assertEquals(2, h.calls)
        h.clock--
        h.restart()
        assertEquals(3, h.store.writes)
        assertTrue(h.session.state.value.failed)
    }

    @Test fun stopDoesNotRecordOrBlockNextStart() = runBlocking {
        val reply = CompletableDeferred<CheckResult>()
        val h = Harness { reply.await() }
        h.model.onStart()
        assertTrue(h.session.state.value.busy)
        h.model.onStop(false)
        assertEquals(0, h.store.writes)
        assertNull(h.session.state.value.lastAttempt)
        h.clock = 30
        h.model.onStart()
        assertEquals(2, h.calls)
        h.clock = 50
        reply.complete(readUpdateBody(bytes, urls, UpdateSource.WEB))
        assertEquals(50L, h.session.state.value.lastSuccess)
        h.restart()
        assertEquals(2, h.calls)
        val offer = assertNotNull(h.session.offer(h.session.state.value))
        h.session.hide(offer.versionCode)
        assertNull(h.session.offer(h.session.state.value))
    }

    @Test fun rotationRetainsRequestUntilRealStopOrClear() {
        var cancellations = 0
        val h = Harness {
            try { awaitCancellation() } finally { cancellations++ }
        }
        h.model.onStart()
        h.model.onStop(changingConfigurations = true)
        assertEquals(0, cancellations)
        h.model.onStart()
        assertEquals(1, h.calls)
        h.model.onStop(false)
        assertEquals(1, cancellations)
        h.model.onStart()
        assertEquals(2, h.calls)
        val store = androidx.lifecycle.ViewModelStore()
        val provider = androidx.lifecycle.ViewModelProvider.create(store,
            androidx.lifecycle.viewmodel.viewModelFactory { initializer { h.model } })
        assertSame(h.model, provider[UpdateViewModel::class])
        h.model.onStop(changingConfigurations = true)
        store.clear()
        assertEquals(2, cancellations)
        assertFalse(h.session.state.value.busy)
    }

    @Test fun offCancelsAndAllowsExplicitRequest() {
        val h = Harness { awaitCancellation() }
        h.model.onStart()
        h.session.setEnabled(false)
        h.restart()
        assertEquals(1, h.calls)
        assertEquals(0, h.store.writes)
        h.session.check()
        assertEquals(2, h.calls)
        h.model.onStop(false)
    }

    @Test fun debugManualUsesFixtureOnlyWhenPresent() {
        val dir = Files.createTempDirectory("cartkit-check").toFile()
        val file = dir.resolve("fixture.json")
        var requests = 0
        val http = UpdateHttp { requests++; HttpResult(200, bytes) }
        val h = Harness(auto = false) { checkWithFixture(file, urls, http) }
        try {
            h.model.onStart()
            assertEquals(0, requests)
            h.session.check()
            assertEquals(1, requests)
            file.writeBytes(bytes)
            h.session.check()
            assertNotNull(h.session.offer(h.session.state.value))
            file.writeBytes(ByteArray(UPDATE_MAX_BYTES + 1))
            h.session.check()
            assertTrue(h.session.state.value.failed)
            assertNotNull(h.offer())
            assertEquals(1, requests)
            assertEquals(3, h.store.writes)
        } finally {
            h.model.onStop(false)
            file.delete()
            dir.delete()
        }
    }
}
