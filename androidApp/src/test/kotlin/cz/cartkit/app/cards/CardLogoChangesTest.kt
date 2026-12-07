package cz.cartkit.app.cards

import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.testng.annotations.Test

class CardLogoChangesTest {
    @Test fun storageWriteIsRetriedOnNextCardChange() = runBlocking {
        val failed = CompletableDeferred<Unit>()
        val saved = CompletableDeferred<Unit>()
        var writes = 0
        fun writeSources() {
            if (++writes == 1) {
                failed.complete(Unit)
                throw IllegalStateException("Logo storage")
            }
            saved.complete(Unit)
        }

        val observer = launch { collectLogoChanges(emptyFlow()) { refresh -> if (refresh) writeSources() } }
        try {
            withTimeout(5_000) {
                failed.await()
                CardStorage.changed()
                saved.await()
            }
            assertEquals(2, writes)
        } finally {
            observer.cancelAndJoin()
        }
    }

    @Test fun processingCancellationPropagates() = runBlocking {
        val cancel = CancellationException("stop")
        val thrown = assertFailsWith<CancellationException> {
            withTimeout(5_000) { collectLogoChanges(emptyFlow()) { throw cancel } }
        }
        // S -ea zapíná kotlinx.coroutines obnovu stack trace a přes hranici korutiny vrací kopii,
        // jejíž cause je původní instance. Časový limit by vrátil jinou výjimku bez této cause.
        assertSame(cancel, generateSequence<Throwable>(thrown) { it.cause }.last())
    }
}
