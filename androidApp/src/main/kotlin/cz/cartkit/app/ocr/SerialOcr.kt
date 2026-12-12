package cz.cartkit.app.ocr

import cz.cartkit.shared.ocr.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The worker unregisters the JNI callback before clearing/recycling the native object. */
internal class OcrCall(private val deadline: TimeMark, val observePass: OcrPassObserver? = null) {
    @Volatile var best: OcrResult? = null
        private set

    fun completedPass(result: OcrResult) { best = result }

    fun canRepeat(previousPass: Duration) = !cancelled && -deadline.elapsedNow() > previousPass

    @Volatile var cancelled = false
        private set
    private var stop: (() -> Unit)? = null

    @Synchronized fun register(action: () -> Unit): Boolean {
        if (cancelled) return false
        stop = action
        return true
    }

    @Synchronized fun unregister() { stop = null }

    fun cancel() {
        cancelled = true
        // Never block the caller on JNI. A late stop belongs only to this call.
        Dispatchers.IO.asExecutor().execute { synchronized(this) { stop?.invoke() } }
    }
}

internal interface BlockingOcr : AutoCloseable {
    fun recognize(image: OcrImage, call: OcrCall): OcrOutcome
}

internal class SerialOcr(
    private val engine: BlockingOcr,
    private val timeoutMillis: Long = 10_000
) : OcrPort, AutoCloseable {
    // A replacement viewer must also wait for JNI left running by the previous viewer.
    private companion object {
        val gate = Mutex()
        val worker = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue<Runnable>(),
            java.util.concurrent.ThreadFactory { task -> Thread(task, "CartKit-OCR").apply { isDaemon = true } }
        ).apply { allowCoreThreadTimeOut(true) }
    }
    private var closed = false
    private var active: OcrCall? = null
    private var pending: CompletableDeferred<OcrOutcome>? = null

    override suspend fun recognize(image: OcrImage) = recognize(image, null)

    suspend fun recognize(image: OcrImage, observePass: OcrPassObserver?): OcrOutcome {
        image.failure()?.let { return OcrOutcome.Failure(it) }
        // The native worker and the caller share one deadline, including time queued at the gate.
        val call = OcrCall(TimeSource.Monotonic.markNow() + timeoutMillis.milliseconds, observePass)
        return try {
            withTimeoutOrNull(timeoutMillis) {
                gate.lock()
                val result = CompletableDeferred<OcrOutcome>()
                synchronized(this@SerialOcr) {
                    if (closed) {
                        gate.unlock()
                        return@withTimeoutOrNull OcrOutcome.Failure(OcrFailure.CANCELLED)
                    }
                    active = call
                    pending = result
                    worker.execute {
                        try {
                            result.complete(engine.recognize(image, call))
                        } catch (_: Exception) {
                            result.complete(OcrOutcome.Failure(OcrFailure.ENGINE))
                        } catch (_: LinkageError) {
                            result.complete(OcrOutcome.Failure(OcrFailure.ENGINE))
                        } finally {
                            call.unregister()
                            synchronized(this@SerialOcr) {
                                active = null
                                pending = null
                            }
                            gate.unlock()
                        }
                    }
                }
                try {
                    result.await()
                } catch (e: CancellationException) {
                    call.cancel()
                    throw e
                }
            } ?: call.best?.let { OcrOutcome.Success(it) } ?: OcrOutcome.Failure(OcrFailure.TIMEOUT)
        } catch (_: CancellationException) {
            OcrOutcome.Failure(OcrFailure.CANCELLED)
        }
    }

    @Synchronized override fun close() {
        if (closed) return
        closed = true
        active?.cancel()
        pending?.complete(OcrOutcome.Failure(OcrFailure.CANCELLED))
        worker.execute { engine.close() }
    }
}
