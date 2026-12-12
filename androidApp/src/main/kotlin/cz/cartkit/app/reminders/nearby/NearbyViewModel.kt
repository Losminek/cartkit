package cz.cartkit.app.reminders.nearby

import android.app.Application
import android.os.SystemClock
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.reminders.nearbySuggestions
import cz.cartkit.app.reminders.reminderStore
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.reminder.*
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

internal val lastNearbyAttempt = longPreferencesKey("nearby_elapsed_ms")

// On a cold subscription DataStore can read the old file while a write already has
// its new version. Queue the initial read behind that write before acting on the opt-in.
internal fun DataStore<Preferences>.nearbySuggestionsEnabled(): Flow<Boolean> =
    data.withIndex().map { (index, snapshot) ->
        val prefs = if (index == 0) updateData { it } else snapshot
        prefs[nearbySuggestions] == true
    }.distinctUntilChanged()

internal data class NearbyScreen(
    val enabled: Boolean = false,
    val banner: NearbyCandidate? = null,
    val locating: Boolean = false,
    val message: Int? = null,
    val accuracyM: Int? = null,
)

internal class NearbyViewModel(
    private val app: Application,
    private val location: LocationPort,
    private val elapsed: () -> Long,
) : AndroidViewModel(app), DefaultLifecycleObserver {
    constructor(app: Application) : this(app, AndroidLocationPort(app), SystemClock::elapsedRealtime)

    private val mutable = MutableStateFlow(NearbyScreen())
    val state = mutable.asStateFlow()
    private var foreground: CoroutineScope? = null
    private val hiddenUntil = mutableMapOf<Uuid, Long>()
    // Retain only the matched shop between starts, never the device fix.
    private var match: NearbyCandidate? = null

    override fun onStart(owner: LifecycleOwner) {
        if (foreground != null) return
        val scope = CoroutineScope(viewModelScope.coroutineContext + SupervisorJob(viewModelScope.coroutineContext[Job]))
        foreground = scope
        scope.launch {
            try {
                app.reminderStore.nearbySuggestionsEnabled().collectLatest { enabled ->
                    mutable.update { it.copy(enabled = enabled, banner = null) }
                    if (!enabled) {
                        match = null
                        return@collectLatest
                    }
                    if (!location.precise()) {
                        permissionDenied()
                        return@collectLatest
                    }
                    // Refresh actions on edits, purchases and restores without requesting a second fix.
                    var entering = true
                    CardStorage.version.collect {
                        refresh(entering)
                        entering = false
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                mutable.update { it.copy(banner = null, message = R.string.nearby_error) }
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) = stop()

    fun stop() {
        foreground?.cancel()
        foreground = null
        mutable.update { it.copy(banner = null, locating = false) }
    }

    private suspend fun <T> storage(block: (ShoppingRepository) -> T): T = withContext(Dispatchers.IO) {
        synchronized(CardStorage) { block(CardStorage.repository(app)) }
    }

    private suspend fun readFix(): LocationFix? = try {
        withTimeoutOrNull(20_000L) { location.current() }?.takeIf { it.point.valid && it.accuracyM.isFinite() && it.accuracyM >= 0 }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: RuntimeException) {
        null // Permission, provider availability or the platform service can change during the fix.
    }

    private suspend fun refresh(entering: Boolean) {
        if (entering) {
            val candidates = storage { repo ->
                repo.stores().filter { it.latitude != null && it.longitude != null }
                    .mapNotNull { repo.reminderTargets(it.id)?.let(::nearbyCandidate) }
            }
            if (candidates.isNotEmpty() && location.precise() && reserveAttempt()) {
                match = null
                val fix = readFix() ?: return
                val best = nearbyStore(candidates.map { it.store }, fix.point.latitude, fix.point.longitude, fix.accuracyM)
                match = candidates.firstOrNull { it.store.id == best?.id }
            }
        }
        val previous = match ?: return
        match = storage { repo -> repo.reminderTargets(previous.store.id)?.let(::nearbyCandidate) }
            ?.takeIf { it.store.latitude == previous.store.latitude && it.store.longitude == previous.store.longitude }
        val displayAt = elapsed()
        hiddenUntil.entries.removeAll { it.value <= displayAt }
        mutable.update { it.copy(banner = match?.takeUnless { row -> row.store.id in hiddenUntil }) }
    }

    // Multiple activity instances and a restarted process share the same ten-minute interval.
    private suspend fun reserveAttempt(): Boolean {
        var reserved = false
        app.reminderStore.edit { prefs ->
            val now = elapsed()
            val previous = prefs[lastNearbyAttempt]
            if (prefs[nearbySuggestions] == true && (previous == null || now < previous || now - previous >= 600_000L)) {
                prefs[lastNearbyAttempt] = now
                reserved = true
            }
        }
        return reserved
    }

    fun hide() {
        val banner = mutable.value.banner ?: return
        hiddenUntil[banner.store.id] = elapsed() + 3_600_000L
        mutable.update { it.copy(banner = null) }
    }

    fun enable(value: Boolean) {
        if (value && !location.precise()) { permissionDenied(); return }
        mutable.update { it.copy(message = null) }
        setPreference(value)
    }

    fun permissionDenied() {
        match = null
        mutable.update { it.copy(banner = null, message = R.string.nearby_permission) }
        setPreference(false)
    }

    private fun setPreference(value: Boolean) {
        viewModelScope.launch {
            try {
                app.reminderStore.edit { it[nearbySuggestions] = value }
            } catch (_: java.io.IOException) {
                mutable.update { it.copy(message = R.string.nearby_error) }
            }
        }
    }

    fun saveHere(id: Uuid) {
        if (mutable.value.locating) return
        foreground?.launch {
            mutable.update { it.copy(locating = true, message = null) }
            try {
                if (!location.precise()) { permissionDenied(); return@launch }
                val fix = readFix()
                when {
                    !location.precise() -> permissionDenied()
                    fix == null -> mutable.update { it.copy(message = R.string.nearby_no_fix) }
                    fix.accuracyM > 150 -> mutable.update { it.copy(message = R.string.nearby_inaccurate,
                        accuracyM = kotlin.math.ceil(fix.accuracyM).toInt()) }
                    else -> writePoint(id, fix.point.rounded())
                }
            } finally {
                mutable.update { it.copy(locating = false) }
            }
        }
    }

    fun setPoint(id: Uuid, point: Coordinates?) {
        foreground?.launch { writePoint(id, point?.rounded()) }
    }

    private suspend fun writePoint(id: Uuid, point: Coordinates?) {
        try {
            storage { repo ->
                repo.editStore(id) { it.copy(latitude = point?.latitude, longitude = point?.longitude) }
                CardStorage.changed()
            }
            mutable.update { it.copy(message = if (point == null) R.string.nearby_removed else R.string.nearby_saved) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            mutable.update { it.copy(message = R.string.nearby_error) }
        }
    }
}
