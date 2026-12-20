package cz.cartkit.app.reminders

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.ui.components.UndoOffer
import cz.cartkit.app.ui.components.UndoVisits
import cz.cartkit.app.ui.components.undoMessage
import cz.cartkit.shared.DeletionUndo
import cz.cartkit.shared.ReminderDeletion
import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.Reminder
import cz.cartkit.shared.model.Store
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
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
    val undo: UndoOffer<ReminderDeletion>? = null,
    /** Why the last undo was refused. A newer deletion must not hide it. */
    val refusal: UndoOffer<ReminderDeletion>? = null,
)

internal class ReminderViewModel(private val app: Application) : AndroidViewModel(app) {
    private val mutable = MutableStateFlow(ReminderScreen())
    val state = mutable.asStateFlow()
    /** Keeps all changes in the order of the taps. */
    private val worker = Dispatchers.IO.limitedParallelism(1)
    internal val undoVisits = UndoVisits()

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

    /** Runs also while another change is being written. Only a change of the data reschedules. */
    fun delete(rule: Reminder) {
        mutable.update { it.copy(failed = false) }
        val visit = undoVisits.current
        deletion { repo ->
            // The second tap on the same button comes before the row disappears.
            val current = repo.reminders().find { it.id == rule.id } ?: return@deletion false
            // Its switch may have been tapped just before, which the screen does not show yet.
            check(current.copy(enabled = rule.enabled, rev = rule.rev, updatedAt = rule.updatedAt) == rule)
            val offer = UndoOffer(R.string.reminder_deleted, repo.deleteReminderForUndo(rule.id, current.rev), visit)
            mutable.update { it.copy(undo = offer) }
            true
        }
    }

    fun finishUndo(offer: UndoOffer<ReminderDeletion>, restore: Boolean) {
        val deleted = offer.token
        // Given up at once, so that opening the section again does not show it again.
        mutable.update { if (it.refusal === offer) it.copy(refusal = null) else it }
        if (mutable.getAndUpdate { if (it.undo === offer) it.copy(undo = null) else it }.undo !== offer || !restore || deleted == null) return
        val visit = undoVisits.current
        var refused: UndoOffer<ReminderDeletion>? = null
        deletion(after = { refused?.let { reason -> mutable.update { it.copy(refusal = reason) } } }) { repo ->
            refused = undoMessage(if (offer.current) repo.undoReminderDeletion(deleted) else DeletionUndo.CHANGED)
                ?.let { UndoOffer(it, null, visit) }
            refused == null
        }
    }

    private fun deletion(after: () -> Unit = {}, change: (ShoppingRepository) -> Boolean) {
        viewModelScope.launch(worker) {
            try {
                val changed = synchronized(CardStorage) {
                    change(CardStorage.repository(app)).also { if (it) CardStorage.changed() }
                }
                if (changed) ReminderRuntime.request(app)
                after()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                mutable.update { it.copy(failed = true) }
            }
        }
    }

    fun consumed() = mutable.update { it.copy(saved = false, askPermission = false) }

    private fun write(change: (ShoppingRepository) -> Boolean) {
        if (mutable.value.busy || mutable.value.saved) return
        mutable.update { it.copy(busy = true, failed = false) }
        viewModelScope.launch {
            try {
                val ask = withContext(worker) {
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
