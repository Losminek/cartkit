package cz.cartkit.app

import cz.cartkit.app.lists.widget.redrawPass
import kotlin.test.assertEquals
import kotlinx.coroutines.*
import org.testng.annotations.Test

class RedrawPassTest {
    @Test fun timeoutAndFailureStillRunLaterKindsInOrder() = runBlocking {
        val visited = mutableListOf<String>()
        redrawPass(150, lists = { visited += "list"; awaitCancellation() },
            card = { visited += "card"; error("provider failed") },
            favorites = { visited += "favorites"; withTimeout(10) { awaitCancellation() } },
            shortcuts = { visited += "shortcuts" })
        assertEquals(listOf("list", "card", "favorites", "shortcuts"), visited)
    }

    @Test fun cancellationOfPassStopsLaterKinds() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val visited = mutableListOf<String>()
        val job = launch {
            redrawPass(5_000, lists = { visited += "list"; entered.complete(Unit); awaitCancellation() },
                card = { visited += "card" }, favorites = { visited += "favorites" }, shortcuts = { visited += "shortcuts" })
        }
        entered.await()
        job.cancelAndJoin()
        assertEquals(listOf("list"), visited)
    }
}
