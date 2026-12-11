package cz.cartkit.app.cards

import cz.cartkit.app.testCard
import cz.cartkit.shared.card.StoreCard
import cz.cartkit.shared.flyer.EndpointCheck
import cz.cartkit.shared.flyer.EndpointRole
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
}
