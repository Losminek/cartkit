package cz.cartkit.shared.flyer

import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex

class RecipeCheckSchedulerTest {
    private val day = TimeUnit.DAYS.toMillis(1)
    private val primary = RecipeEndpoint("https://primary.test", EndpointRole.PRIMARY)
    private val mirror = RecipeEndpoint("https://mirror.test", EndpointRole.MIRROR)

    private class Store : RecipeCheckStore {
        var saved = RecipeCheckState()
        override fun read() = saved
        override fun write(state: RecipeCheckState) { saved = state }
    }

    private inner class Fixture(mirrors: List<RecipeEndpoint> = listOf(mirror), keys: List<ByteArray> = listOf(TestSigner().pub)) {
        var time = 10 * day
        val calls = mutableListOf<RecipeEndpoint>()
        val store = Store()
        var contact = true
        var perform: suspend (RecipeEndpoint) -> CheckResult = { CheckResult(CheckStatus.SUCCESS) }
        val checker = RecipeCheckScheduler(BundleResult.Ok(keys), listOf(primary) + mirrors, store, { time }, Mutex()) { endpoint ->
            object : RecipeCheckAttempt {
                override val contacted get() = contact
                override suspend fun run(): CheckResult {
                    calls += endpoint
                    return perform(endpoint)
                }
            }
        }
    }

    @Test fun exactDayAndClockJumps() = runBlocking {
        val f = Fixture()
        f.checker.check()
        f.time += day - 60_000
        f.checker.check()
        assertEquals(listOf(primary), f.calls)
        f.time += 60_000
        f.checker.check()
        f.time += 365 * day
        f.checker.check()
        f.time -= 365 * day
        f.checker.check()
        assertEquals(List(4) { primary }, f.calls)
    }

    @Test fun mirrorOnlyAfterContactAndAtMostWeekly() = runBlocking {
        val f = Fixture()
        f.perform = { if (it == primary) CheckResult(CheckStatus.FAILED, BundleError.NETWORK) else CheckResult(CheckStatus.SUCCESS) }
        f.checker.check()
        assertEquals(listOf(primary, mirror), f.calls)
        f.time += day
        f.checker.check()
        assertEquals(listOf(primary, mirror, primary), f.calls)
        f.time += 6 * day
        f.checker.check()
        assertEquals(listOf(primary, mirror, primary, primary, mirror), f.calls)
        val single = Fixture(mirrors = emptyList())
        single.perform = f.perform
        single.checker.check()
        assertEquals(listOf(primary), single.calls)
    }

    @Test fun preContactFailurePreservesWindowsForBothRoles() = runBlocking {
        val f = Fixture()
        f.contact = false
        f.perform = { CheckResult(CheckStatus.FAILED, BundleError.NETWORK) }
        assertNull(f.checker.check().primary.lastContact)
        f.time += 299_999
        f.checker.check()
        assertEquals(listOf(primary), f.calls)
        f.time++
        f.perform = { endpoint ->
            f.contact = endpoint == primary
            CheckResult(CheckStatus.FAILED, BundleError.NETWORK)
        }
        assertNull(f.checker.check().mirror.lastContact)
        assertEquals(listOf(primary, primary, mirror), f.calls)
        f.time += 299_999
        f.checker.check()
        assertEquals(3, f.calls.size)
        f.time++
        f.checker.check()
        assertEquals(listOf(primary, primary, mirror, mirror), f.calls)
    }

    @Test fun emptyKeysNeverOpenHosting() = runBlocking {
        var calls = 0
        val scheduler = RecipeCheckScheduler(BundleResult.Ok(emptyList()), listOf(primary, mirror), Store(), { 0L }, Mutex()) {
            GitHubRecipeSource(HttpPort { _, _, _ -> calls++; error("hosting") }).checkAttempt(BundleHarness().manager)
        }
        assertEquals(CheckStatus.NOT_CONFIGURED, scheduler.check().primary.status)
        assertEquals(0, calls)
    }

    @Test fun cancellationKeepsPessimisticContact() = runBlocking {
        val f = Fixture()
        val entered = CompletableDeferred<Unit>()
        f.perform = { entered.complete(Unit); awaitCancellation() }
        val job = launch { f.checker.check() }
        entered.await()
        job.cancelAndJoin()
        assertTrue(f.store.saved.primary.contacted)
        assertEquals(f.time, f.store.saved.primary.lastContact)
        assertEquals(CheckStatus.FAILED, f.store.saved.primary.status)
    }

    /** Jediný virtuální časovač potřebný pro withTimeoutOrNull. Bez další testovací knihovny. */
    @OptIn(InternalCoroutinesApi::class)
    private class Timer : CoroutineDispatcher(), Delay {
        var time = 0L
        private var due = Long.MAX_VALUE
        private var callback: Runnable? = null
        override fun isDispatchNeeded(context: CoroutineContext) = false
        override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) =
            error("Test používá pouze timeout")
        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle {
            due = time + timeMillis
            callback = block
            return DisposableHandle { callback = null }
        }
        fun advance(ms: Long) {
            time += ms
            if (time >= due) callback?.run()
        }
    }

    @Test fun hangingCheckTimesOutAndRefreshContinues() = runBlocking {
        val timer = Timer()
        val f = Fixture()
        f.perform = { awaitCancellation() }
        var refreshed = false
        val job = launch(timer, start = CoroutineStart.UNDISPATCHED) {
            f.checker.check()
            refreshed = true
        }
        timer.advance(59_999)
        assertFalse(refreshed)
        timer.advance(1)
        job.join()
        assertTrue(refreshed)
        assertEquals(listOf(primary), f.calls)
        assertEquals(CheckStatus.FAILED, f.store.saved.primary.status)
    }

    @Test fun corruptFileBlocksOneDayThenRecovers() = tempDir { dir ->
        java.nio.file.Files.writeString(dir.resolve("state.json"), "{")
        var time = 0L
        var calls = 0
        val checker = RecipeCheckScheduler(BundleResult.Ok(listOf(TestSigner().pub)), listOf(primary, mirror),
            FileRecipeCheckStore(dir), { time }, Mutex()) {
            object : RecipeCheckAttempt {
                override val contacted = true
                override suspend fun run(): CheckResult { calls++; return CheckResult(CheckStatus.SUCCESS) }
            }
        }
        runBlocking {
            assertEquals(BundleError.STORAGE, checker.check().primary.error)
            time = day - 1
            checker.check()
            assertEquals(0, calls)
            time++
            assertEquals(CheckStatus.SUCCESS, checker.check().primary.status)
            assertEquals(1, calls)
        }
    }

    @Test fun recordedWindowSurvivesReopeningStore() = tempDir { dir ->
        val record = RecipeCheckState(primary = EndpointCheck(42, 42, true, CheckStatus.FAILED, BundleError.NETWORK))
        FileRecipeCheckStore(dir).write(record)
        assertEquals(record, FileRecipeCheckStore(dir).read())
    }
}
