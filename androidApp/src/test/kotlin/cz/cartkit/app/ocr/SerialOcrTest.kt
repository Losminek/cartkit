package cz.cartkit.app.ocr

import cz.cartkit.shared.ocr.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlin.test.*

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
