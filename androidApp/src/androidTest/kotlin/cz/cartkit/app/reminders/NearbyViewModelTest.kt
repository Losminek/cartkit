package cz.cartkit.app.reminders

import android.app.Application
import android.os.SystemClock
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.reminders.nearby.LocationFix
import cz.cartkit.app.reminders.nearby.LocationPort
import cz.cartkit.app.reminders.nearby.NearbyViewModel
import cz.cartkit.app.reminders.nearby.lastNearbyAttempt
import cz.cartkit.app.reminders.nearby.nearbySuggestionsEnabled
import cz.cartkit.shared.reminder.Coordinates
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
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
            // This fixture constructs the ViewModel without a ViewModelStore owner.
            model.viewModelScope.coroutineContext.job.cancelAndJoin()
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

    private suspend fun <T> step(name: String, limitMs: Long, action: suspend () -> T): T = try {
        withTimeout(limitMs) { action() }
    } catch (e: TimeoutCancellationException) {
        throw AssertionError("$name timed out after $limitMs ms (clock=$now, state=${model.state.value})", e)
    } catch (e: AssertionError) {
        throw AssertionError("$name: ${e.message}", e)
    }

    // Ten I/O steps at 15 s plus STOP at 20 s, with headroom for JUnit.
    @Test(timeout = 180_000) fun suggestionsUseStartedLifecycleThrottleAndOneHourDismissal() = runBlocking {
        val shop = store()
        suspend fun awaitShopBanner() = model.state.first { it.banner?.store?.id == shop.id }
        suspend fun enter() = withContext(Dispatchers.Main) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            assertEquals(Lifecycle.State.STARTED, registry.currentState)
        }
        suspend fun leave() = withContext(Dispatchers.Main) {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            assertEquals(Lifecycle.State.CREATED, registry.currentState)
            assertNull(model.state.value.banner)
        }
        suspend fun toggleWhileStopped(value: Boolean) {
            app.reminderStore.nearbySuggestionsEnabled().take(2).collectIndexed { index, enabled ->
                if (index == 0) {
                    assertEquals(!value, enabled)
                    withContext(Dispatchers.Main) { model.enable(value) }
                } else assertEquals(value, enabled)
            }
        }

        step("Enable suggestions while stopped", 15_000) {
            storage.repo.editStore(shop.id) { it.copy(latitude = point.latitude, longitude = point.longitude) }
            toggleWhileStopped(true)
            assertEquals(true, app.reminderStore.committedPreferences()[nearbySuggestions])
            assertEquals(0, calls)
        }
        step("First START shows the shop and card", 15_000) {
            enter()
            assertNotNull(awaitShopBanner().banner?.cardId)
            leave()
        }
        now = 599_997L
        val dismissalEnds = now + 3_600_000L
        step("Return within ten minutes and dismiss the cached shop", 15_000) {
            enter()
            awaitShopBanner()
            assertEquals(1, calls)
            withContext(Dispatchers.Main) { model.hide() }
            assertNull(model.state.value.banner)
            leave()
        }
        step("Reservation at 599999 ms is throttled and the cached shop stays hidden", 15_000) {
            // The first read is in the reservation. The distinct second instant acknowledges
            // that refresh reached the display decision even though the banner stays null.
            nextClockRead.set(599_999L)
            now = 600_000L
            enter()
            lastClockRead.first { it == 600_000L }
            withContext(Dispatchers.Main) {
                assertNull(model.state.value.banner)
                assertEquals(1, calls)
            }
            assertEquals(0L, app.reminderStore.committedPreferences()[lastNearbyAttempt])
            leave()
        }

        val entered = CompletableDeferred<Long>()
        val cancelled = CompletableDeferred<Pair<CancellationException, Long>>()
        val startedAt = step("Reservation at 600000 ms starts a location request", 15_000) {
            fix = {
                entered.complete(SystemClock.uptimeMillis())
                try {
                    awaitCancellation()
                } catch (cause: CancellationException) {
                    cancelled.complete(cause to SystemClock.uptimeMillis())
                    throw cause
                }
            }
            enter()
            entered.await()
        }
        step("STOP cancels the pending request before its location timeout", 20_000) {
            withContext(Dispatchers.Main) {
                assertFalse("Request ended before ON_STOP", cancelled.isCompleted)
                registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                assertEquals(Lifecycle.State.CREATED, registry.currentState)
            }
            val (cause, cancelledAt) = cancelled.await()
            assertFalse("readFix timed out: $cause", cause is TimeoutCancellationException)
            val elapsedMs = cancelledAt - startedAt
            assertTrue("Cancellation took ${elapsedMs}ms", elapsedMs < 20_000L)
            assertNull(model.state.value.banner)
            assertEquals(600_000L, app.reminderStore.committedPreferences()[lastNearbyAttempt])
        }
        step("Last millisecond of dismissal keeps the shop hidden", 15_000) {
            now = dismissalEnds - 2
            fix = {
                now = dismissalEnds - 1
                LocationFix(point, 5.0)
            }
            enter()
            lastClockRead.first { it == dismissalEnds - 1 }
            withContext(Dispatchers.Main) { assertNull(model.state.value.banner) }
            leave()
        }
        step("Dismissal expires at exactly one hour", 15_000) {
            now = dismissalEnds
            enter()
            awaitShopBanner()
            assertEquals(3, calls)
            leave()
        }
        step("Distant fix leaves the banner hidden", 15_000) {
            now += 600_000L
            val distant = CompletableDeferred<Unit>()
            fix = { distant.complete(Unit); LocationFix(point.copy(latitude = point.latitude + 0.02), 5.0) }
            enter()
            distant.await()
            withContext(Dispatchers.Main) { assertNull(model.state.value.banner) }
            leave()
        }
        step("Disable suggestions while stopped", 15_000) {
            toggleWhileStopped(false)
            assertEquals(false, app.reminderStore.committedPreferences()[nearbySuggestions])
            assertTrue(model.state.value.enabled)
        }
        step("Next START observes disabled suggestions without accessing location", 15_000) {
            val checksBeforeStart = precisionChecks
            val before = calls
            now += 600_000L
            enter()
            model.state.first { !it.enabled }
            withContext(Dispatchers.Main) {
                assertNull(model.state.value.banner)
                assertEquals(checksBeforeStart, precisionChecks)
                assertEquals(before, calls)
            }
            leave()
        }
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
