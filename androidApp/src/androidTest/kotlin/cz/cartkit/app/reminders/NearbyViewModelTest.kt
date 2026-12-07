package cz.cartkit.app.reminders

import android.app.Application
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
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.collect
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
    private val clockReads = Channel<Long>(Channel.UNLIMITED)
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
                val time = now
                clockReads.trySend(time)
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

    @Test fun suggestionsUseStartedLifecycleThrottleAndOneHourDismissal() = runBlocking {
        val shop = store()
        storage.repo.editStore(shop.id) { it.copy(latitude = point.latitude, longitude = point.longitude) }
        main { model.enable(true) }
        withTimeout(5_000) { app.reminderStore.data.first { it[nearbySuggestions] == true } }
        assertEquals(0, calls)
        start()
        suspend fun awaitBanner() = withTimeout(5_000) { model.state.first { it.banner != null } }
        assertNotNull(awaitBanner().banner?.cardId)
        main { model.hide() }
        stop()
        suspend fun awaitDisplayDecision(time: Long) {
            // Each start with a match reads the interval's unique timestamp first in reserveAttempt,
            // then again after the store lookup to decide whether to show the banner.
            withTimeout(5_000) { clockReads.receiveAsFlow().filter { it == time }.take(2).collect() }
            // Wait for that second callback to finish updating StateFlow on Main.
            main { assertNull(model.state.value.banner) }
        }
        now = 599_999L
        start()
        awaitDisplayDecision(now)
        stop()
        assertEquals(1, calls)
        now = 600_000L
        val entered = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        fix = {
            entered.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        start()
        withTimeout(5_000) { entered.await() }
        stop()
        withTimeout(5_000) { cancelled.await() }
        assertNull(model.state.value.banner)

        fix = { LocationFix(point, 5.0) }
        now = 3_599_999L
        start()
        awaitDisplayDecision(now)
        stop()
        now = 3_600_000L
        start()
        assertNotNull(awaitBanner().banner)
        assertEquals(3, calls)
        stop()
        now += 600_000L
        val distant = CompletableDeferred<Unit>()
        fix = { distant.complete(Unit); LocationFix(point.copy(latitude = point.latitude + 0.02), 5.0) }
        start()
        withTimeout(5_000) { distant.await() }
        main { assertNull(model.state.value.banner) }
        stop()
        main { model.enable(false) }
        withTimeout(5_000) { app.reminderStore.data.first { it[nearbySuggestions] == false } }
        assertTrue(model.state.value.enabled)
        val checksBeforeStart = precisionChecks
        val before = calls
        now += 600_000L
        start()
        withTimeout(5_000) { model.state.first { !it.enabled } }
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
