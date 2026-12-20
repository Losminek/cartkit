package cz.cartkit.app.watchlist

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import cz.cartkit.app.R
import cz.cartkit.app.flyers.*
import cz.cartkit.app.ui.components.CartSnackbarHost
import cz.cartkit.app.ui.components.UndoEffect
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.model.WatchTerm
import cz.cartkit.shared.watch.watchesChain
import cz.cartkit.shared.watch.validExpression
import cz.cartkit.app.displayDate
import cz.cartkit.app.displayCzk
import java.time.LocalDate
import kotlinx.coroutines.*

@Composable
internal fun model(): WatchlistViewModel {
    val activity = LocalActivity.current as ComponentActivity
    return remember(activity) { ViewModelProvider(activity)[WatchlistViewModel::class.java] }
}

@Composable
internal fun WatchHeader(open: Boolean, show: () -> Unit) {
    val state by model().state.collectAsState()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(if (open) R.string.watch_title else R.string.flyers), Modifier.weight(1f).padding(vertical = 20.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium)
        if (!open) {
            val count = state.hits.count { it.seenAt == null }
            FilledTonalButton(onClick = show, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.ic_reminder), null, Modifier.size(20.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.watch_title), style = MaterialTheme.typography.bodyMedium)
                if (count > 0) Badge(Modifier.padding(start = 4.dp).sizeIn(minWidth = 22.dp, minHeight = 22.dp)) {
                    val summary = pluralStringResource(R.plurals.watch_new_offers, count, count)
                    Text(count.toString(), Modifier.clearAndSetSemantics { contentDescription = summary },
                        style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
internal fun WatchlistScreen(visit: Long, chainFilter: String?, clearFilter: () -> Unit) {
    val vm = model()
    // Keep the interval builder and its deferred item lambdas on the same publication.
    val state = vm.state.collectAsState().value
    val added by vm.addedTo.collectAsState()
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val notices = remember(context) { WatchNotifications(context) }
    var permitted by remember { mutableStateOf(notices.enabled()) }
    val activity = LocalActivity.current as ComponentActivity
    DisposableEffect(activity) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) permitted = notices.enabled() }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = notices.enabled() }
    fun background(value: Boolean) = setWatchBackground(vm, value, context, notices) { permission.launch(it) }
    DisposableEffect(vm) { onDispose { vm.addedTo.value = null } }
    val badges = remember(vm, visit) { vm.badgesForVisit(visit) }
    val newThisVisit by badges.collectAsState()
    val currentFilter = rememberUpdatedState(chainFilter)
    LaunchedEffect(vm, activity, badges) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.open(snapshotFlow { currentFilter.value }) }
    }
    var edit by rememberSaveable { mutableStateOf(false) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var editingRev by rememberSaveable { mutableLongStateOf(0) }
    val editing = state.terms.find { it.id.toString() == editingId }
    val undo by vm.undo.collectAsState()
    val refusal by vm.refusal.collectAsState()
    val host = remember { SnackbarHostState() }
    // The reason belongs to the older deletion, so it comes first.
    UndoEffect(host, refusal, vm.undoVisits, vm::finishUndo)
    UndoEffect(host, undo, vm.undoVisits, vm::finishUndo)
    var viewer by rememberSaveable { mutableStateOf<Bundle?>(null) }
    var viewerPage by rememberSaveable { mutableIntStateOf(-1) }
    var diagnostics by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) { LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (chainFilter != null) item(key = "store-filter") {
            TextButton(onClick = clearFilter) {
                Text(stringResource(R.string.watch_store_filter, chainName(chainFilter)))
            }
        }
        item(key = "new-term", contentType = "action") {
            Button(onClick = { editingId = null; edit = true }) { Text(stringResource(R.string.watch_new_term)) }
        }
        for (term in state.terms) {
            val hits = state.hitsByTerm[term.id].orEmpty().filter { chainFilter == null || it.chainId == chainFilter }
            if (chainFilter != null && hits.isEmpty()) continue
            item(key = term.id.toString(), contentType = "term") {
                Column {
                    val ids = term.chains.split(',').filter(String::isNotEmpty)
                    val requested = ids.ifEmpty { state.selected.sorted() }
                    val available = requested.filter(state.eligible::contains)
                    val filter = when {
                        requested.isEmpty() -> stringResource(R.string.watch_none_selected)
                        available.isEmpty() -> stringResource(R.string.watch_none_available)
                        ids.isEmpty() && available.size == requested.size -> stringResource(R.string.watch_all)
                        else -> available.joinToString { chainName(it) }
                    }
                    Toggle(term.text, term.enabled, filter) { vm.enable(term, it) }
                    Text(filter)
                    for (id in requested.filterNot(state.eligible::contains)) {
                        Text(unavailableReason(id, state))
                    }
                    Row {
                        val editLabel = stringResource(R.string.watch_edit_for, term.text)
                        val deleteLabel = stringResource(R.string.watch_delete_for, term.text)
                        TextButton(modifier = Modifier.semantics { contentDescription = editLabel }, onClick = { editingId = term.id.toString(); editingRev = term.rev; edit = true }) { Text(stringResource(R.string.card_edit)) }
                        TextButton(modifier = Modifier.semantics { contentDescription = deleteLabel }, onClick = { vm.delete(term) }) { Text(stringResource(R.string.card_delete)) }
                    }
                }
            }
            items(hits, key = { hit ->
                // Bundle-saveable composite primary key from Watch.sq.
                arrayListOf(hit.termId.toString(), hit.chainId, hit.branchId, hit.flyerId, hit.hitKey)
            }, contentType = { "hit" }) { hit ->
                val title = state.titles[hit.key()].orEmpty()
                val label = if (hit.source == "PAGE_TEXT") stringResource(R.string.watch_page, hit.page ?: 1L) else hit.label
                val price = hit.price?.let { displayCzk(it, locale) }
                Column {
                    Text(listOfNotNull(label, price).joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                    Text(chainName(hit.chainId) + " · " + title)
                    val start = LocalDate.parse(hit.validFrom)
                    Text(if (start > LocalDate.now(watchClock)) stringResource(R.string.watch_from, displayDate(hit.validFrom, locale))
                        else stringResource(R.string.watch_until, displayDate(hit.validTo, locale)))
                    if (hit.seenAt == null || hit.identity() in newThisVisit) Text(stringResource(R.string.watch_new))
                    Row {
                        val openLabel = stringResource(R.string.watch_open_for, label, chainName(hit.chainId))
                        val addLabel = stringResource(R.string.watch_add_for, label, chainName(hit.chainId))
                        TextButton(modifier = Modifier.semantics { contentDescription = openLabel }, onClick = { viewer = hit.bookmark(); viewerPage = -1 }) { Text(stringResource(R.string.fs_open)) }
                        TextButton(modifier = Modifier.semantics { contentDescription = addLabel }, onClick = { vm.add(hit, term) }) { Text(stringResource(R.string.watch_add)) }
                    }
                }
            }
        }
        item(key = "settings", contentType = "settings") {
            Toggle(stringResource(R.string.watch_background), state.bg, change = ::background)
            Toggle(stringResource(R.string.watch_metered), state.mobile) { vm.setMetered(it) }
            if (state.mobile) Text(stringResource(R.string.watch_metered_usage))
            if (state.firstWindow) FirstCheckMessage(state.pendingSince, activity.lifecycle)
            Text(stringResource(R.string.watch_last, localTime(state.last)))
            if (state.bg && !permitted) {
                Text(stringResource(R.string.watch_no_notifications))
                TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text(stringResource(R.string.settings)) }
            }
            TextButton(onClick = { diagnostics = !diagnostics }) { Text(stringResource(R.string.watch_diag)) }
            if (diagnostics && state.diagnostic.isBlank()) Text(stringResource(R.string.watch_no_diagnostics))
            if (diagnostics && state.diagnostic.isNotBlank()) {
                Text(state.diagnostic)
                val diagLabel = stringResource(R.string.watch_diag)
                TextButton(onClick = {
                    context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                        android.content.ClipData.newPlainText(diagLabel, state.diagnostic))
                }) { Text(stringResource(R.string.watch_copy_diag)) }
            }
        }
    }
        CartSnackbarHost(host, Modifier.align(Alignment.BottomCenter))
    }
    added?.let { result -> AlertDialog(onDismissRequest = { vm.addedTo.value = null },
        text = { Text(stringResource(if (result.duplicate) R.string.list_added_duplicate else R.string.fs_added, result.listName)) },
        confirmButton = { TextButton(onClick = { vm.addedTo.value = null }) { Text(stringResource(R.string.form_back)) } }) }
    if (edit && (editingId == null || editing != null)) TermDialog(editing, state, { edit = false }) { text, chains ->
        vm.save(editing?.copy(rev = editingRev), text, chains); edit = false
    }
    WatchSaveFeedback(vm) { background(true) }
    viewer?.let { bookmark -> ForegroundFlyers { flyers ->
        // Opening is a user gesture. Fetch a missing image through the normal viewer and then show the bookmark.
        val key = FlyerKey(requireNotNull(bookmark.getString("chain")), requireNotNull(bookmark.getString("branch")),
            requireNotNull(bookmark.getString("flyer")))
        val number = bookmark.getInt("page").takeIf { it > 0 }
        val area = bookmark.getDoubleArray("area")?.let { NormRect(it[0], it[1], it[2], it[3]) }
        var ready by rememberSaveable(key.chain, key.branch, key.source, number) { mutableStateOf(false) }
        var failed by remember(bookmark) { mutableStateOf(false) }
        FlyerEffect(bookmark) {
            try {
                if (!ready) withContext(Dispatchers.IO) {
                    if (number != null && flyers.locate(key, number) != CachedFlyerPlace.Found) {
                        flyers.view(key) { pages ->
                            if (pages is FlyerResult.Success && pages.value.any { it.number == number })
                                image(number, 1080)
                        }
                    }
                }
                ready = true
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed = true }
        }
        if (ready) FlyerViewer(flyers, key, viewerPage, { viewerPage = it }, number?.let { OfferSelection(it, area) }) { viewer = null }
        else AlertDialog(onDismissRequest = { viewer = null }, text = {
            if (failed) Text(stringResource(R.string.fs_page_gone)) else CircularProgressIndicator()
        }, confirmButton = { TextButton(onClick = { viewer = null }) { Text(stringResource(R.string.card_cancel)) } })
    } }
}

@Composable
private fun FirstCheckMessage(since: Long?, lifecycle: Lifecycle) {
    val end = since?.let { it + java.util.concurrent.TimeUnit.HOURS.toMillis(12) }
    var waiting by remember(end) { mutableStateOf(end == null || watchClock.millis() >= end) }
    LaunchedEffect(end, lifecycle) {
        if (end != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val remaining = end - watchClock.millis()
            waiting = remaining <= 0
            if (remaining > 0) {
                delay(remaining)
                waiting = true
            }
        }
    }
    Text(stringResource(if (waiting) R.string.watch_first_waiting else R.string.watch_first))
}

// Keep the opened destination independent of later publications of the hit list.
private fun WatchHit.bookmark() = Bundle().apply {
    putString("chain", chainId)
    putString("branch", branchId)
    putString("flyer", flyerId)
    val mark = selection()
    mark.page?.let { putInt("page", it) }
    mark.area?.let { putDoubleArray("area", doubleArrayOf(it.left, it.top, it.width, it.height)) }
}

@Composable
private fun unavailableReason(id: String, state: WatchState): String = stringResource(when {
    !watchesChain(id) -> R.string.watch_no_source
    id !in state.selected -> R.string.watch_not_selected
    id in state.missingBranches -> R.string.watch_choose_branch
    else -> R.string.watch_source_unavailable
}, chainName(id))

private fun chainName(id: String) = ChainCatalog.entries.firstOrNull { it.id == id }?.name ?: id

@Composable
private fun Toggle(label: String, checked: Boolean, filter: String? = null, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
        if (filter != null) contentDescription = "$label, $filter"
    }.toggleable(checked, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked, null)
    }
}

@Composable
private fun TermDialog(term: WatchTerm?, state: WatchState, close: () -> Unit, save: (String, Set<String>) -> Unit) {
    var text by retain(term?.id?.toString()) { mutableStateOf(term?.text.orEmpty()) }
    var ids by rememberSaveable(term?.id?.toString()) { mutableStateOf(term?.chains.orEmpty().split(',').filter(String::isNotEmpty)) }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.watch_term)) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            OutlinedTextField(text, { text = it }, singleLine = true, label = { Text(stringResource(R.string.watch_term)) })
            Text(stringResource(R.string.watch_filter))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (chain in ChainCatalog.entries.filter { watchesChain(it.id) || it.id in ids }) {
                    FilterChip(chain.id in ids, onClick = {
                        ids = if (chain.id in ids) ids - chain.id else ids + chain.id
                    }, leadingIcon = if (chain.id in ids) {
                        { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) }
                    } else null, label = { Text(chain.name) }, modifier = Modifier.heightIn(min = 48.dp))
                }
            }
            for (id in ids.filterNot(state.eligible::contains)) Text(unavailableReason(id, state))
        }
    }, confirmButton = { TextButton(enabled = validExpression(text), onClick = { save(text, ids.toSet()) }) { Text(stringResource(R.string.card_save)) } },
        dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.card_cancel)) } })
}
