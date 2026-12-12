package cz.cartkit.app.ocr

import cz.cartkit.shared.flyer.NormRect
import cz.cartkit.shared.ocr.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TestTimeSource

class SerialOcrTest {
    @Test fun replacementViewerWaitsForPreviousNativeCall() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val engine = object : BlockingOcr {
            override fun recognize(image: OcrImage, call: OcrCall): OcrOutcome {
                calls.incrementAndGet()
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return OcrOutcome.Success(OcrResult(emptyList(), 0))
            }
            override fun close() = Unit
        }
        val image = OcrImage(32, 32, ByteArray(1024))
        val first = SerialOcr(engine)
        val next = SerialOcr(engine, 250)
        try {
            val pending = async(start = CoroutineStart.UNDISPATCHED) { first.recognize(image) }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            first.close()
            assertEquals(OcrOutcome.Failure(OcrFailure.CANCELLED), pending.await())
            assertEquals(OcrOutcome.Failure(OcrFailure.TIMEOUT), next.recognize(image))
            assertEquals(1, calls.get())
            release.countDown()
            assertIs<OcrOutcome.Success>(next.recognize(image))
        } finally {
            release.countDown()
            first.close()
            next.close()
        }
        Unit
    }

    @Test fun nextPassNeedsEnoughTimeForAnotherRecognition() {
        for ((firstMillis, expectedPasses) in listOf(35 to 2, 50 to 1, 80 to 1)) {
            val clock = TestTimeSource()
            val start = clock.markNow()
            val call = OcrCall(start + 100.milliseconds)
            val polarities = mutableListOf<Boolean>()
            val outcome = recognizePasses(listOf(false, true), call, start) { inverted ->
                polarities += inverted
                clock += firstMillis.milliseconds
                OcrResult(emptyList(), 0)
            }
            assertEquals(listOf(false, true).take(expectedPasses), polarities)
            assertEquals(firstMillis.toLong(), call.best?.millis)
            assertEquals(firstMillis.toLong() * expectedPasses, assertIs<OcrOutcome.Success>(outcome).result.millis)
        }
    }

    private val crop = OcrImage(100, 100, ByteArray(10_000))
    private val anchor = OcrLine("52", NormRect(.25, .4, .2, .2), 90, .2)
    private val heading = OcrLine("Produkt", NormRect(.1, .1, .3, .1), 90, .1)

    @Test fun existingPriceOrMissingAnchorSkipsRegion() {
        val clock = TestTimeSource()
        val start = clock.markNow()
        val call = OcrCall(start + 100.milliseconds)
        val priced = listOf(heading, anchor.copy(text = "52,70"), anchor)
        for (lines in listOf(priced, listOf(heading))) {
            val first = OcrOutcome.Success(OcrResult(lines, 0))
            assertEquals(if (lines == priced) 5270L else null, OcrSuggestion.from(first.result).priceMinor)
            assertSame(first, refinePriceLine(first, crop, call, start) { _, _ -> fail("Unexpected region read") })
        }
    }

    @Test fun regionSharesDeadlineIncludingTimeInQueue() {
        for (queued in listOf(59, 60, 75)) {
            val clock = TestTimeSource()
            val call = OcrCall(clock.markNow() + 100.milliseconds)
            clock += queued.milliseconds
            val start = clock.markNow()
            clock += 20.milliseconds
            val first = OcrOutcome.Success(OcrResult(listOf(anchor), 20))
            var reads = 0
            val result = refinePriceLine(first, crop, call, start) { _, _ ->
                reads++
                null
            }
            assertEquals(if (queued == 59) 1 else 0, reads)
            assertSame(first, result)
        }
    }

    @Test fun regionAcceptsOnlyOneCompleteMatchingPriceAndKeepsName() {
        val clock = TestTimeSource()
        val start = clock.markNow()
        val call = OcrCall(start + 100.milliseconds)
        val first = OcrOutcome.Success(OcrResult(listOf(heading, anchor), 0, inverted = true))
        assertNull(OcrSuggestion.from(first.result).priceMinor)
        for (texts in listOf(listOf("52,70"), listOf("52"), listOf("62,70"), listOf("52,70", "52,90"))) {
            var reads = 0
            val result = refinePriceLine(first, crop, call, start) { patch, region ->
                reads++
                assertEquals(2 * (region.right - region.left), patch.width)
                assertTrue(patch.gray.all { it == (-1).toByte() })
                OcrResult(texts.map { OcrLine(it, NormRect(.0, .0, 1.0, 1.0), 90, 1.0) }, 0)
            }.result
            assertEquals(1, reads)
            assertEquals(heading, result.lines.first())
            val suggestion = OcrSuggestion.from(result)
            assertEquals("Produkt", suggestion.name)
            if (texts == listOf("52,70")) assertEquals(5270L, suggestion.priceMinor)
            else assertEquals(first.result.lines, result.lines)
        }
    }

    @Test fun timeoutDuringRegionReadReturnsFullCrop() = runBlocking {
        val startedRegion = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val lines = listOf(heading, anchor)
        val serial = SerialOcr(object : BlockingOcr {
            override fun recognize(image: OcrImage, call: OcrCall): OcrOutcome {
                val start = TestTimeSource().markNow()
                val first = recognizePasses(listOf(false), call, start) { OcrResult(lines, 0) }
                return refinePriceLine(assertIs<OcrOutcome.Success>(first), image, call, start) { _, _ ->
                    startedRegion.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    null
                }
            }
            override fun close() = Unit
        }, timeoutMillis = 250)
        try {
            val result = async { serial.recognize(crop) }
            withTimeout(1_000) { startedRegion.await() }
            assertEquals(lines, assertIs<OcrOutcome.Success>(result.await()).result.lines)
        } finally {
            release.countDown()
            serial.close()
        }
    }

    @Test fun timeoutReturnsCompletedPassWhileCloseCancelsEvenWithAResult() = runBlocking {
        val firstPass = OcrResult(emptyList(), 42)
        val image = OcrImage(32, 32, ByteArray(1024))
        for (close in listOf(false, true)) {
            val startedSecond = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val serial = SerialOcr(object : BlockingOcr {
                override fun recognize(image: OcrImage, call: OcrCall): OcrOutcome {
                    val clock = TestTimeSource()
                    return recognizePasses(listOf(false, true), call, clock.markNow()) { inverted ->
                        if (inverted) {
                            startedSecond.complete(Unit)
                            check(release.await(5, TimeUnit.SECONDS))
                        } else {
                            clock += firstPass.millis.milliseconds
                        }
                        firstPass
                    }
                }
                override fun close() = Unit
            }, timeoutMillis = if (close) 5000 else 250)
            try {
                val result = async(start = CoroutineStart.UNDISPATCHED) { serial.recognize(image) }
                withTimeout(1_000) { startedSecond.await() }
                if (close) serial.close()
                assertEquals(if (close) OcrOutcome.Failure(OcrFailure.CANCELLED) else OcrOutcome.Success(firstPass), result.await())
            } finally {
                release.countDown()
                serial.close()
            }
        }
    }

    @Test fun ignoredStopDoesNotHoldCallerOrStartConcurrentRecognition() = runBlocking {
        val started = CountDownLatch(1)
        val stop = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val serial = SerialOcr(object : BlockingOcr {
            override fun recognize(image: OcrImage, call: OcrCall): OcrOutcome {
                val n = calls.incrementAndGet()
                call.register(stop::countDown)
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                return OcrOutcome.Success(OcrResult(emptyList(), n.toLong()))
            }
            override fun close() = Unit
        }, timeoutMillis = 250)
        val image = OcrImage(32, 32, ByteArray(1024))
        try {
            val first = async(start = CoroutineStart.UNDISPATCHED) { serial.recognize(image) }
            assertTrue(started.await(1, TimeUnit.SECONDS))
            assertEquals(OcrOutcome.Failure(OcrFailure.TIMEOUT), first.await())
            assertTrue(stop.await(1, TimeUnit.SECONDS))
            assertEquals(OcrOutcome.Failure(OcrFailure.TIMEOUT), serial.recognize(image))
            assertEquals(1, calls.get())
            release.countDown()
            assertEquals(OcrOutcome.Success(OcrResult(emptyList(), 2)), serial.recognize(image))
        } finally {
            release.countDown()
            serial.close()
        }
    }
}
