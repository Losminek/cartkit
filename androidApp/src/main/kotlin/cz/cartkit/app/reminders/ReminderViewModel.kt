package cz.cartkit.app.reminders

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.model.Store
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class ReminderScreen(
    val stores: List<Store> = emptyList(),
    val selectable: List<Store> = emptyList(),
    val rules: List<Reminder> = emptyList(),
    val loaded: Boolean = false,
    val busy: Boolean = false,
    val failed: Boolean = false,
    val saved: Boolean = false,
    val askPermission: Boolean = false,
)

internal class ReminderViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow(ReminderScreen())
    val state = mutable.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            CardStorage.version.collect {
                try {
                    synchronized(CardStorage) {
                        val repo = CardStorage.repository(app)
                        val stores = repo.stores()
                        val rules = repo.reminders()
                        mutable.update { it.copy(stores = stores, selectable = repo.selectableStores(stores), rules = rules, loaded = true) }
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    mutable.update { it.copy(failed = true) }
                }
            }
        }
    }

    fun save(id: Uuid?, revision: Long, store: Uuid, days: Long, minute: Long) = write { repo ->
        val rule = if (id == null) repo.createReminder(store, days, minute)
        else repo.editReminder(id, revision) { it.copy(storeId = store, days = days, minuteOfDay = minute) }
        rule.enabled
    }

    fun toggle(rule: Reminder) = write {
        it.setReminderEnabled(rule.id, !rule.enabled, rule.rev).enabled
    }

    fun delete(id: Uuid, revision: Long) = write {
        it.deleteReminder(id, revision)
        false
    }

    fun consumed() = mutable.update { it.copy(saved = false, askPermission = false) }

    private fun write(change: (ShoppingRepository) -> Boolean) {
        if (mutable.value.busy || mutable.value.saved) return
        mutable.update { it.copy(busy = true, failed = false) }
        viewModelScope.launch {
            try {
                val ask = withContext(Dispatchers.IO) {
                    synchronized(CardStorage) {
                        val enabled = change(CardStorage.repository(app))
                        CardStorage.changed()
                        ReminderRuntime.request(app)
                        enabled
                    }
                }
                mutable.update { it.copy(busy = false, saved = true, askPermission = ask) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                mutable.update { it.copy(busy = false, failed = true) }
            }
        }
    }
}
