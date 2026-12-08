package cz.cartkit.app.reminders

import android.app.Application
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.reminders.nearby.LocationFix
import cz.cartkit.app.reminders.nearby.LocationPort
import cz.cartkit.app.reminders.nearby.NearbyViewModel
import cz.cartkit.app.reminders.nearby.lastNearbyAttempt
import cz.cartkit.shared.reminder.Coordinates
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NearbyViewModelTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val point = Coordinates(50.081234, 14.412346)
    @get:Rule internal val storage = ListStorageRule { repo ->
        val store = repo.createStore("U dubu", 42)
        repo.createCard(store.id, "1", "NONE", "1")
    }
    @Volatile private var now = 0L
    private val nextClockRead = AtomicReference<Long?>()
    private val lastClockRead = MutableStateFlow<Long?>(null)
    private var granted = true
    private var precisionChecks = 0
    private var calls = 0
    private var fix: suspend () -> LocationFix? = { LocationFix(point, 10.0) }
    private val port = object : LocationPort {
        override fun precise(): Boolean {
            precisionChecks++
            return granted
        }
        override suspend fun current(): LocationFix? { calls++; return fix() }
    }
    private lateinit var model: NearbyViewModel
    private lateinit var registry: LifecycleRegistry
    private val owner = object : LifecycleOwner { override val lifecycle: Lifecycle get() = registry }
    private var previous: Boolean? = null
    private var previousAttempt: Long? = null
    private fun main(action: () -> Unit) = instrumentation.runOnMainSync { action() }
    private fun start() = main { registry.handleLifecycleEvent(Lifecycle.Event.ON_START) }
    private fun stop() = main { registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
    private fun store() = synchronized(CardStorage) { storage.repo.snapshot().stores.single() }

    @Before fun setup() = runBlocking {
        app.reminderStore.edit {
            previous = it[nearbySuggestions]
            previousAttempt = it[lastNearbyAttempt]
            it[nearbySuggestions] = false
            it.remove(lastNearbyAttempt)
        }
        main {
            model = NearbyViewModel(app, port) {
                val time = nextClockRead.getAndSet(null) ?: now
                lastClockRead.value = time
                time
            }
            registry = LifecycleRegistry(owner)
            registry.addObserver(model)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        }
    }

    @After fun reset() {
        main { registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY) }
        runBlocking {
            app.reminderStore.edit { prefs ->
                val saved = previous
                if (saved == null) prefs.remove(nearbySuggestions) else prefs[nearbySuggestions] = saved
                val attempt = previousAttempt
                if (attempt == null) prefs.remove(lastNearbyAttempt) else prefs[lastNearbyAttempt] = attempt
            }
        }
    }

    @Test fun manualFixValidatesPermissionAccuracyAndUpdatesOnlyTheStorePoint() = runBlocking {
        val original = store()
        start()
        suspend fun capture(message: Int) {
            main { model.saveHere(original.id) }
            withTimeout(5_000) { model.state.first { !it.locating && it.message == message } }
        }
        granted = false
        capture(R.string.nearby_permission)
        assertEquals(0, calls)
        assertEquals(original, store())
        granted = true
        fix = { null }
        capture(R.string.nearby_no_fix)
        fix = { LocationFix(point, 150.1) }
        capture(R.string.nearby_inaccurate)
        assertEquals(original, store())
        fix = { LocationFix(point, 150.0) }
        capture(R.string.nearby_saved)
        val saved = store()
        assertEquals(original.rev + 1, saved.rev)
        assertEquals(point.rounded().latitude, requireNotNull(saved.latitude), 0.0)
        assertEquals(point.rounded().longitude, requireNotNull(saved.longitude), 0.0)
        main { model.setPoint(original.id, null) }
        withTimeout(5_000) { model.state.first { it.message == R.string.nearby_removed } }
        assertNull(store().latitude)
        assertNull(store().longitude)
        assertEquals(saved.rev + 1, store().rev)
    }

    // The JUnit timeout guards the whole test if an expected event never occurs.
    @Test(timeout = 60_000) fun suggestionsUseStartedLifecycleThrottleAndOneHourDismissal() = runBlocking {
        val shop = store()
        suspend fun awaitShopBanner() = model.state.first { it.banner?.store?.id == shop.id }
        storage.repo.editStore(shop.id) { it.copy(latitude = point.latitude, longitude = point.longitude) }
        main { model.enable(true) }
        app.reminderStore.data.first { it[nearbySuggestions] == true }
        assertEquals(0, calls)
        start()
        assertNotNull(awaitShopBanner().banner?.cardId)
        stop()
        assertNull(model.state.value.banner)
        now = 599_997L
        start()
        awaitShopBanner()
        assertEquals(1, calls)
        main { model.hide() }
        assertNull(model.state.value.banner)
        val dismissalEnds = now + 3_600_000L
        stop()

        // reserveAttempt reads the first instant. Only the subsequent display decision
        // for the cached shop can read the last millisecond of the ten-minute interval.
        nextClockRead.set(599_998L)
        now = 599_999L
        start()
        lastClockRead.first { it == 599_999L }
        main {
            assertNull(model.state.value.banner)
            assertEquals(1, calls)
        }
        stop()

        now = 600_000L
        val entered = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Pair<CancellationException, Long>>()
        fix = {
            // readFix's coroutine timeout uses real time. The throttle clock above is frozen.
            entered.complete(SystemClock.uptimeMillis())
            try {
                awaitCancellation()
            } catch (cause: CancellationException) {
                cancelled.complete(cause to SystemClock.uptimeMillis())
                throw cause
            }
        }
        start()
        val startedAt = entered.await()
        main {
            assertFalse("Request ended before ON_STOP", cancelled.isCompleted)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        }
        val (cause, cancelledAt) = cancelled.await()
        assertFalse("readFix timed out: $cause", cause is TimeoutCancellationException)
        val elapsedMs = cancelledAt - startedAt
        assertTrue("Cancellation took ${elapsedMs}ms", elapsedMs < 20_000L)
        assertNull(model.state.value.banner)

        now = dismissalEnds - 2
        fix = {
            // Only the display decision after this fix can see the final millisecond.
            now = dismissalEnds - 1
            LocationFix(point, 5.0)
        }
        start()
        lastClockRead.first { it == dismissalEnds - 1 }
        // The decision publishes the banner on Main immediately after reading the clock.
        main { assertNull(model.state.value.banner) }
        stop()
        now = dismissalEnds
        start()
        awaitShopBanner()
        assertEquals(3, calls)
        stop()
        now += 600_000L
        val distant = CompletableDeferred<Unit>()
        fix = { distant.complete(Unit); LocationFix(point.copy(latitude = point.latitude + 0.02), 5.0) }
        start()
        distant.await()
        main { assertNull(model.state.value.banner) }
        stop()
        main { model.enable(false) }
        app.reminderStore.data.first { it[nearbySuggestions] == false }
        assertTrue(model.state.value.enabled)
        val checksBeforeStart = precisionChecks
        val before = calls
        now += 600_000L
        start()
        model.state.first { !it.enabled }
        main {
            assertNull(model.state.value.banner)
            assertEquals(checksBeforeStart, precisionChecks)
            assertEquals(before, calls)
        }
        stop()
    }

    @Test fun noFixCancelsTheOutstandingRequestAndLeavesStoreUnchanged() = runBlocking {
        val original = store()
        val cancelled = CompletableDeferred<Unit>()
        fix = { try { awaitCancellation() } finally { cancelled.complete(Unit) } }
        start()
        main { model.saveHere(original.id) }
        withTimeout(25_000) {
            cancelled.await()
            model.state.first { !it.locating && it.message == R.string.nearby_no_fix }
        }
        assertEquals(original, store())
    }
}
