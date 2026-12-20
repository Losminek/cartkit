package cz.cartkit.app.watchlist

import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.model.WatchTerm
import cz.cartkit.shared.watch.visibleIn
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlin.test.*
import kotlin.uuid.Uuid

class WatchOffersTest {
    private val first = WatchTerm(Uuid.random(), 1, 1, null, 1, "Máslo", "", true)
    private val second = first.copy(id = Uuid.random(), text = "České")
    private val hit = WatchHit(first.id, "globus", "A", "issue", "i:maslo", "ITEM", null, "Máslo",
        null, null, null, null, null, null, "2026-12-01", "2026-12-19", 1, false, null, 2, 1)
    private val branches = mapOf("globus" to "A")
    private val day = "2026-12-19"

    @Test fun oneOfferAcrossTermsIsUnreadIfAnyMatchIsUnread() {
        val hits = listOf(hit, hit.copy(termId = second.id, seenAt = null), hit.copy(flyerId = "next"),
            hit.copy(hitKey = "p:2"), hit.copy(validTo = "2026-12-18"), hit.copy(chainId = "lidl"), hit.copy(branchId = "B"))
        val visible = hits.filter { it.visibleIn(branches, day) }
        assertEquals(4, visible.size)
        val offers = detailOffers(emptyMap(), visible, branches, emptySet(), day, listOf(first, second)).getValue("globus")
        assertEquals(3, offers.count)
        assertEquals(1, offers.unread)
    }

    @Test fun retainedCountBelongsOnlyToCurrentBranchAndValidTermsAndDay() {
        val previous = mapOf("globus" to ChainOffers("A", listOf(hit)))
        val busy = setOf("globus" to "A", "globus" to "B")
        fun count(allowed: Map<String, String>, date: String = day, term: WatchTerm = first) =
            detailOffers(previous, emptyList(), allowed, busy, date, listOf(term))["globus"]?.count
        assertEquals(1, count(branches))
        assertEquals(0, count(mapOf("globus" to "B")))
        assertNull(count(emptyMap()))
        assertEquals(0, count(branches, "2026-12-20"))
        assertEquals(0, count(branches, term = first.copy(enabled = false)))
        assertEquals(0, detailOffers(previous, emptyList(), branches, emptySet(), day, listOf(first)).getValue("globus").count)
    }

    @Test fun changingVisitFilterRestartsOnlyTheFilteredReader() = runBlocking {
        withTimeout(5_000) {
            val filters = MutableStateFlow<String?>("lidl")
            val subscribed = Channel<Unit>(Channel.UNLIMITED)
            val changes = flow {
                emit(Unit)
                subscribed.send(Unit)
                awaitCancellation()
            }
            val reads = mutableListOf<String?>()
            var checks = 0
            val visit = launch {
                observeWatchVisit(filters, changes, { reads += it }) { checks++ }
            }
            try {
                subscribed.receive()
                filters.value = null
                subscribed.receive()
                yield()
                assertEquals(listOf("lidl", "lidl", null, null), reads)
                assertEquals(1, checks)
            } finally { visit.cancelAndJoin() }
        }
    }

    @Test fun closingOverlappingRecountsReleasesOnlyOwnedBranches() {
        val firstBranch = "globus" to "9001"
        for (secondBranch in listOf("globus" to "9002", firstBranch)) {
            val counts = MutableStateFlow<Map<Pair<String, String>, Int>>(emptyMap())
            val first = WatchEngine.Recount(counts)
            val second = WatchEngine.Recount(counts)
            first.start(firstBranch.first, firstBranch.second)
            second.start(secondBranch.first, secondBranch.second)
            assertEquals(listOf(firstBranch, secondBranch).groupingBy { it }.eachCount(), counts.value)

            first.close()
            assertEquals(mapOf(secondBranch to 1), counts.value)
            second.close()
            assertTrue(counts.value.isEmpty())
        }
    }
}
