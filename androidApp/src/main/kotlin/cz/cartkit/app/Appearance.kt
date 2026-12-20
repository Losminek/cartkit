package cz.cartkit.app

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.OpenAisleOrders
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class Mode(val label: Int) { SYSTEM(R.string.mode_system), LIGHT(R.string.mode_light), DARK(R.string.mode_dark) }
enum class Palette(val label: Int) {
    NETKIT(R.string.netkit), OCEAN(R.string.ocean), ORCHID(R.string.orchid),
    GRAPHITE(R.string.graphite), DYNAMIC(R.string.dynamic),
}

data class Appearance(
    val mode: Mode = Mode.SYSTEM,
    val palette: Palette = Palette.NETKIT,
    val pureBlack: Boolean = false,
    val ioError: Boolean = false,
    val cardBrightness: Boolean = true,
    val logos: Boolean = true,
)

private val logoPreference = booleanPreferencesKey("web_logos")
internal val appearanceCorruption = ReplaceFileCorruptionHandler { preferencesOf(logoPreference to false) }

internal val Context.appearanceStore by preferencesDataStore(
    name = "appearance",
    corruptionHandler = appearanceCorruption,
)

internal fun kotlinx.coroutines.flow.Flow<Appearance>.pendingFirstAppearance(scope: kotlinx.coroutines.CoroutineScope) =
    stateIn<Appearance?>(scope, SharingStarted.Eagerly, null)

private val mode = stringPreferencesKey("mode")
private val palette = stringPreferencesKey("palette")
private val pureBlack = booleanPreferencesKey("pure_black")
private val cardBrightness = booleanPreferencesKey("card_brightness")

internal fun readAppearance(preferences: Preferences) = Appearance(
    Mode.entries.find { it.name == preferences[mode] } ?: Mode.SYSTEM,
    Palette.entries.find { it.name == preferences[palette] } ?: Palette.NETKIT,
    preferences[pureBlack] ?: false,
    cardBrightness = preferences[cardBrightness] ?: true,
    logos = preferences[logoPreference] ?: true,
)

class AppearanceViewModel internal constructor(app: Application, private val store: DataStore<Preferences>,
    private val retryDelayMillis: Long = 250L) : AndroidViewModel(app) {
    constructor(app: Application) : this(app, app.appearanceStore)

    private val subscription = MutableStateFlow(0L)
    private var readFailed = false

    private val writeError = MutableStateFlow(false)

    private fun read() = store.data.retryWhen { error, attempt ->
        if (error !is IOException || attempt >= 3) return@retryWhen false
        delay(retryDelayMillis * (attempt + 1))
        true
    }.map(::readAppearance).onEach { readFailed = false }.catch { error ->
        if (error !is IOException) throw error
        readFailed = true
        emit(Appearance(ioError = true, logos = false))
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val appearance = subscription.flatMapLatest { read() }.combine(writeError) { saved, failed -> saved.copy(ioError = saved.ioError || failed) }
        .pendingFirstAppearance(viewModelScope)

    fun retryFailedRead() {
        if (readFailed) {
            readFailed = false
            subscription.update { it + 1 }
        }
    }

    private val resetFailed = MutableStateFlow(false)
    internal val aisleResetFailed = resetFailed.asStateFlow()

    fun resetAllAisleOrders() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                synchronized(CardStorage) {
                    CardStorage.repository(getApplication()).resetAllAisleOrders()
                    OpenAisleOrders.reset(getApplication(), null)
                    CardStorage.changed()
                }
                resetFailed.value = false
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { resetFailed.value = true }
        }
    }

    fun setCardBrightness(value: Boolean) = save { it[cardBrightness] = value }
    fun setLogos(value: Boolean) = save { it[logoPreference] = value }
    fun setMode(value: Mode) = save { it[mode] = value.name }
    fun setPalette(value: Palette) = save { it[palette] = value.name }
    fun setPureBlack(value: Boolean) = save { it[pureBlack] = value }

    private fun save(change: (MutablePreferences) -> Unit) {
        viewModelScope.launch {
            try {
                store.edit { change(it) }
                retryFailedRead()
                writeError.value = false
            } catch (_: IOException) {
                writeError.value = true
            }
        }
    }
}
