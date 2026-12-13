package cz.cartkit.app.cards

import cz.cartkit.app.testCard
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.flyer.BundleError
import cz.cartkit.shared.flyer.BundleResult
import cz.cartkit.shared.flyer.CheckResult
import cz.cartkit.shared.flyer.CheckStatus
import cz.cartkit.shared.flyer.EndpointCheck
import cz.cartkit.shared.flyer.EndpointRole
import cz.cartkit.shared.flyer.RecipeCheckAttempt
import cz.cartkit.shared.flyer.RecipeCheckScheduler
import cz.cartkit.shared.flyer.RecipeCheckState
import cz.cartkit.shared.flyer.RecipeCheckStore
import cz.cartkit.shared.flyer.RecipeEndpoint
import cz.cartkit.shared.model.Store
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.testng.annotations.Test

class CardRecipeCheckTest {
    private fun row(index: Int, chain: String?): StoreCard {
        val card = testCard(index)
        return StoreCard(card, Store(card.storeId, 1, 1, null, 1, "Test", chain, 0, 0, false, null, null))
    }

    @Test fun onlyTheFirstKnownCardRequestsACheckWhileOpen() = runBlocking {
        var calls = 0
        val logos = CardLogos(null, Dispatchers.Unconfined) { calls++ }
        val custom = listOf(row(1, null), row(2, "unknown"))
        val known = custom + row(3, "decathlon")
        try {
            logos.checkWhileCardsOpen(flowOf(emptyList(), custom))
            assertEquals(0, calls)
            logos.checkWhileCardsOpen(flowOf(custom, known, known + row(4, "dm")))
            assertEquals(1, calls)
        } finally { logos.close() }
    }

    @Test fun failedCheckFinishesNormallyAndCanRunAtTheNextDailyWindow() = runBlocking {
        val day = 86_400_000L
        var now = 0L
        var endpoint = EndpointCheck()
        val attempts = mutableListOf<Long>()
        lateinit var firstJob: Job
        val logos = CardLogos(null, Dispatchers.Unconfined) {
            if (endpoint.next(now, EndpointRole.PRIMARY) == now) {
                endpoint = EndpointCheck(lastContact = now, contacted = true)
                attempts += now
                if (attempts.size == 1) {
                    firstJob = currentCoroutineContext().job
                    error("Testovací chyba kontroly")
                }
            }
        }
        val rows = flowOf(listOf(row(1, "decathlon")))
        try {
            logos.checkWhileCardsOpen(rows)
            assertTrue(firstJob.isCompleted && !firstJob.isCancelled)
            now = day - 1
            logos.checkWhileCardsOpen(rows)
            assertEquals(listOf(0L), attempts)
            now = day
            logos.checkWhileCardsOpen(rows)
            assertEquals(listOf(0L, day), attempts)
        } finally { logos.close() }
    }

    @Test fun reopeningWithAnExistingCardKeepsTheOriginalCheckRunning() = runBlocking {
        var calls = 0
        var finished = false
        val release = CompletableDeferred<Unit>()
        val logos = CardLogos(null, Dispatchers.Unconfined) {
            calls++
            release.await()
            finished = true
        }
        val rows = MutableStateFlow(listOf(row(1, "decathlon")))
        try {
            val firstScreen = launch(start = CoroutineStart.UNDISPATCHED) { logos.checkWhileCardsOpen(rows) }
            assertEquals(1, calls)
            firstScreen.cancelAndJoin()
            logos.checkWhileCardsOpen(flowOf(rows.value))
            assertEquals(1, calls)
            release.complete(Unit)
            assertTrue(finished)
            logos.checkWhileCardsOpen(flowOf(rows.value))
            assertEquals(2, calls)
        } finally { logos.close() }
    }

    @Test fun disablingLogosDuringAttemptPreservesItsResultAndRetryWindow() = runBlocking {
        val enabled = MutableStateFlow(true)
        var release = CompletableDeferred<Unit>()
        var now = 1_000L
        var attempts = 0
        val store = object : RecipeCheckStore {
            private var saved = RecipeCheckState()
            override fun read() = saved
            override fun write(state: RecipeCheckState) { saved = state }
        }
        val primary = RecipeEndpoint("https://primary.test", EndpointRole.PRIMARY)
        val scheduler = RecipeCheckScheduler(BundleResult.Ok(listOf(ByteArray(32))), listOf(primary), store, { now }, Mutex()) {
            attempts++
            object : RecipeCheckAttempt {
                override val contacted = attempts > 1
                override suspend fun run(): CheckResult {
                    release.await()
                    return if (contacted) CheckResult(CheckStatus.SUCCESS)
                    else CheckResult(CheckStatus.FAILED, BundleError.NETWORK)
                }
            }
        }
        val logos = CardLogos(null, Dispatchers.Unconfined, { enabled.value }) { scheduler.check() }
        val rows = flowOf(listOf(row(1, "decathlon")))
        try {
            logos.checkWhileCardsOpen(rows)
            assertEquals(1, attempts)
            enabled.value = false
            now += 1_000
            release.complete(Unit)
            val offline = EndpointCheck(lastAttempt = now, contacted = false, status = CheckStatus.FAILED, error = BundleError.NETWORK)
            assertEquals(offline, scheduler.state().primary)
            assertEquals(now + 300_000, scheduler.state().primary.next(now, EndpointRole.PRIMARY))

            now += 300_000
            logos.checkWhileCardsOpen(rows)
            assertEquals(1, attempts)
            enabled.value = true
            assertEquals(1, attempts)
            release = CompletableDeferred()
            logos.checkWhileCardsOpen(rows)
            assertEquals(2, attempts)
            enabled.value = false
            now += 1_000
            release.complete(Unit)
            val success = EndpointCheck(lastContact = now, lastAttempt = now, contacted = true, status = CheckStatus.SUCCESS)
            assertEquals(success, scheduler.state().primary)
        } finally { logos.close() }
    }
}
