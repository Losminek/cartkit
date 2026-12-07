package cz.cartkit.app.update

import androidx.lifecycle.ViewModel
import cz.cartkit.shared.update.*
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class UpdateState(
    val enabled: Boolean = true,
    val lastAttempt: Long? = null,
    val lastSuccess: Long? = null,
    val failed: Boolean = false,
    val info: UpdateInfo? = null,
    val dismissed: Int? = null,
    val busy: Boolean = false,
    val signers: List<String>? = null,
) {
    val loaded: Boolean get() = signers != null
}

internal interface UpdateStore {
    fun load(parseBody: (ByteArray) -> UpdateInfo?): UpdateState
    fun enable(value: Boolean)
    fun hide(code: Int)
    fun completed(time: Long, result: CheckResult)
}

/** Sdíleno mezi instancemi Activity. Události UI, zápis výsledku a publikace stavu běží na main. */
internal class UpdateSession(
    private val store: UpdateStore,
    private val scope: CoroutineScope,
    private val automaticBuild: Boolean,
    private val now: () -> Long,
    val currentCode: Int,
    val sdk: Int,
    readSigners: () -> List<String>,
    io: CoroutineDispatcher = Dispatchers.IO,
    private val fetch: suspend () -> CheckResult,
) {
    private val mutable = MutableStateFlow(UpdateState())
    val state = mutable.asStateFlow()
    private var foreground = 0
    private var request: Job? = null

    private val initialization = scope.launch(start = CoroutineStart.LAZY) {
        mutable.value = withContext(io) {
            store.load { parseUpdate(it, updateUrls) }.copy(signers = readSigners())
        }
        if (foreground > 0) checkIfDue()
    }

    fun start() {
        foreground++
        if (!state.value.loaded) initialization.start() else checkIfDue()
    }

    private fun checkIfDue() {
        val current = state.value
        if (automaticBuild && current.enabled && isUpdateCheckDue(current.lastAttempt, now())) check()
    }

    fun stop() {
        if (--foreground == 0) cancel()
    }

    fun check() {
        if (foreground == 0 || !state.value.loaded || state.value.busy) return
        mutable.value = state.value.copy(busy = true)
        request = scope.launch {
            val result = fetch()
            currentCoroutineContext().ensureActive()
            val time = now()
            store.completed(time, result)
            val success = result as? CheckResult.Accepted
            mutable.value = state.value.copy(
                lastAttempt = time,
                lastSuccess = if (success == null) state.value.lastSuccess else time,
                failed = success == null,
                info = success?.info ?: state.value.info,
                busy = false,
            )
        }
    }

    fun setEnabled(value: Boolean) {
        if (!state.value.loaded) return
        if (!value) cancel()
        store.enable(value)
        mutable.value = state.value.copy(enabled = value)
    }

    fun hide(code: Int) {
        store.hide(code)
        mutable.value = state.value.copy(dismissed = code)
    }

    fun offer(current: UpdateState): UpdateInfo? = current.info?.takeIf {
        updateStatus(it, currentCode, sdk, current.dismissed, current.signers.orEmpty())
    }

    private fun cancel() {
        request?.cancel()
        mutable.value = state.value.copy(busy = false)
    }
}

internal class UpdateViewModel(val session: UpdateSession) : ViewModel() {
    private var started = false

    fun onStart() {
        if (!started) {
            started = true
            session.start()
        }
    }

    fun onStop(changingConfigurations: Boolean) {
        if (started && !changingConfigurations) {
            started = false
            session.stop()
        }
    }

    override fun onCleared() = onStop(changingConfigurations = false)
}
