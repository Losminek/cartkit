package cz.cartkit.app.flyers

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import cz.cartkit.shared.card.opaqueStoreColor
import cz.cartkit.app.R
import cz.cartkit.app.cards.bundleLogo
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.card.darkInk
import cz.cartkit.shared.card.searchKey
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.*

private val LocalFlyerScope = staticCompositionLocalOf<CoroutineScope> { error("Flyer screen is not visible") }

/** A child of both the composition and the current STARTED interval. */
@Composable
internal fun flyerScope(): CoroutineScope {
    val parent = LocalFlyerScope.current
    val scope = remember(parent) { CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job])) }
    DisposableEffect(scope) { onDispose { scope.cancel() } }
    return scope
}

@Composable
internal fun FlyerEffect(vararg keys: Any?, action: suspend CoroutineScope.() -> Unit) {
    val scope = flyerScope()
    val current by rememberUpdatedState(action)
    DisposableEffect(scope, *keys) {
        val job = scope.launch { current() }
        onDispose { job.cancel() }
    }
}

@Composable
internal fun ForegroundFlyers(content: @Composable (FlyersViewModel) -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val interval by produceState<CoroutineScope?>(null, activity) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            value = this
            try { awaitCancellation() } finally { value = null }
        }
    }
    val holder = rememberSaveableStateHolder()
    val current = interval ?: return
    holder.SaveableStateProvider("flyers") {
        val model = remember(activity) {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = FlyersViewModel(activity.application) as T
            }
            ViewModelProvider(activity, factory)[FlyersViewModel::class.java]
        }
        CompositionLocalProvider(LocalFlyerScope provides current) { content(model) }
    }
}

@Composable
internal fun localTime(time: Long?, relativeTo: Long? = null): String {
    val locale = LocalConfiguration.current.locales[0]
    return time?.let { formatFlyerTime(it, relativeTo, ZoneId.systemDefault(), locale) } ?: stringResource(R.string.fl_never)
}

internal fun formatFlyerTime(time: Long, relativeTo: Long?, zone: ZoneId, locale: java.util.Locale): String {
    val target = Instant.ofEpochMilli(time).atZone(zone)
    val today = relativeTo?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    val formatter = if (target.toLocalDate() == today) DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        else DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
    return formatter.withLocale(locale).format(target)
}

@Composable
private fun localDate(date: String): String = cz.cartkit.app.displayDate(date, LocalConfiguration.current.locales[0])

@Composable
internal fun FlyerWebButton(model: FlyersViewModel, chain: String, storeName: String? = null) {
    val context = LocalContext.current
    val scope = flyerScope()
    val label = stringResource(if (chain == "dm") R.string.fl_dm_web else R.string.fl_web)
    val description = storeName?.let { stringResource(R.string.fl_web_for, label, it) } ?: label
    var failed by remember(chain) { mutableStateOf(false) }
    TextButton(onClick = {
        scope.launch {
            val url = try { withContext(Dispatchers.IO) { model.webUrl(chain) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
            failed = !context.openFlyerWeb(url)
        }
    }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = description }) { Text(label) }
    if (failed) Text(stringResource(R.string.fl_no_browser))
}

@Composable
internal fun KupiButton(url: String) {
    val context = LocalContext.current
    val label = stringResource(R.string.fl_kupi_open)
    var failed by remember(url) { mutableStateOf(false) }
    TextButton(onClick = { failed = !context.openKupi(url) },
        modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label }) { Text(label) }
    if (failed) Text(stringResource(R.string.fl_no_browser))
}

@Composable
internal fun WebChain(model: FlyersViewModel, row: ChainView, sequence: Long?, header: Boolean, logos: Boolean) {
    if (header) ChainHeader(row, logos)
    if (row.id in IN_APP_FLYER_CHAINS && sequence != null) Text(stringResource(R.string.fl_missing_recipe, sequence))
    FlyerWebButton(model, row.id, row.name.takeIf { header })
}

/** The same chain section is rendered by the tab and the card detail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FlyerListing(chain: String?, logos: Boolean, all: ((String) -> Unit)? = null,
                          screenshot: (() -> Unit)? = null, manualOnOpen: Boolean = false, consumed: () -> Unit = {}, clearFilter: (() -> Unit)? = null, openSettings: (() -> Unit)? = null) {
    if (all != null && chain == null) return
    if (chain != null && ChainCatalog.entries.none { it.id == chain }) return
    var source by rememberSaveable(chain) { mutableStateOf<String?>(null) }
    var viewerChain by rememberSaveable(chain) { mutableStateOf("") }
    var viewerBranch by rememberSaveable(chain) { mutableStateOf("") }
    var viewerPage by rememberSaveable(chain) { mutableIntStateOf(0) }
    ForegroundFlyers { model ->
        val state by model.state.collectAsState()
        val busy by model.refreshing.collectAsState()
        val ids = chain?.let { setOf(it) } ?: IN_APP_FLYER_CHAINS
        val scope = flyerScope()
        val waits = remember(chain) { mutableStateMapOf<String, Long>() }
        var picker by rememberSaveable(chain) { mutableStateOf<String?>(null) }
        val recordWait: (String, RefreshDecision) -> Unit = { id, d -> d.earliest?.let { waits[id] = it } }
        val opened = remember(model, chain, scope) { CompletableDeferred<Unit>() }
        var opening by remember(opened) { mutableStateOf(true) }
        FlyerEffect(model, chain) {
            model.perform { model.open(ids, chain.takeIf { manualOnOpen }, recordWait) }
            opening = false
            opened.complete(Unit)
            consumed()
        }
        FlyerEffect(model) { model.perform { model.observeProgress() } }
        var manualRefresh by remember(scope) { mutableStateOf(false) }
        val canRefresh = !opening && busy.isEmpty() && !manualRefresh &&
            (state.unavailable || ids.any { it in state.selected })
        fun refresh() {
            if (!canRefresh || manualRefresh) return
            waits.clear()
            manualRefresh = true
            scope.launch {
                try { model.perform {
                    if (state.unavailable) model.read()
                    model.refresh(ids, recordWait)
                } }
                finally { manualRefresh = false }
            }
        }
        val rows = state.chains.filter { it.hasRecipe && it.id in ids && (all != null || it.id in state.selected) }
        val web = state.chains.filter { !it.hasRecipe && state.recipes?.content?.chain(it.id)?.webUrl != null && (if (chain != null) it.id == chain else it.hasCard || it.id in state.selected) }
        val kupi = chain?.takeIf { all != null && state.showKupi }?.let { state.recipes?.content?.chain(it)?.kupiUrl }
        val sections: @Composable () -> Unit = sections@{
            if (all != null && state.recipes != null && !state.unavailable && rows.isEmpty() && web.isEmpty() && kupi == null)
                return@sections
            if (all != null) Text(stringResource(if (web.isEmpty()) R.string.flyers else R.string.fl_card_web_section), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            if (chain != null && clearFilter != null) TextButton(onClick = clearFilter) { Text(stringResource(R.string.fl_all_chains)) }
            when {
                state.unavailable -> Text(stringResource(R.string.fl_storage_error))
                state.recipes == null -> CircularProgressIndicator()
                chain != null && all == null && rows.isEmpty() && web.isEmpty() && state.selected.isNotEmpty() ->
                    Text(stringResource(R.string.fl_disabled))
                all == null && state.selected.isEmpty() -> {
                    Text(stringResource(R.string.fl_none_selected))
                    if (openSettings != null) OutlinedButton(onClick = openSettings, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.fl_settings))
                    }
                }
            }
            if (all == null && (rows.isNotEmpty() || state.unavailable)) {
                OutlinedButton(onClick = ::refresh, enabled = canRefresh, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.fl_refresh))
                }
            }
            for (row in rows) key(row.id) {
                val enabled = row.id in state.selected
                if (all == null) ChainHeader(row, logos)
                if (row.stores != null) BranchControl(row) { picker = row.id }
                if (!enabled) Text(stringResource(R.string.fl_disabled))
                else if (row.automatic.reason !in setOf(RefreshReason.CHOOSE_BRANCH, RefreshReason.MISSING_BRANCH)) {
                    if (row.id in busy || (opening && row.rows.isEmpty())) LinearProgressIndicator(Modifier.fillMaxWidth())
                    waits[row.id]?.let { Text(stringResource(R.string.fl_wait, localTime(it, state.time))) }
                    if (row.failure != null && row.id !in busy) {
                        Text(stringResource(when {
                            row.failure != FailureKind.NETWORK -> errorText(row.failure)
                            row.hasReadablePage -> R.string.fl_offline_pages
                            row.rows.isNotEmpty() -> R.string.fl_offline_overview
                            else -> R.string.fl_offline_empty
                        }))
                        if (state.recipes?.content?.chain(row.id)?.webUrl != null) FlyerWebButton(model, row.id)
                    }
                    row.receipt?.succeededAt?.let { Text(stringResource(R.string.fl_updated, localTime(it))) }
                    if (row.rows.isEmpty() && row.failure == null && row.id !in busy && !opening) {
                        val message = if (row.branch != null && row.receipt?.succeededAt == null)
                            R.string.fl_branch_not_loaded else R.string.fl_empty
                        Text(stringResource(message))
                    }
                    val today = Instant.ofEpochMilli(state.time).atZone(ZoneId.of("Europe/Prague")).toLocalDate()
                    for (flyer in if (all != null) row.rows.take(3) else row.rows) {
                        OutlinedButton(onClick = {
                            viewerChain = row.id
                            viewerBranch = row.branch?.branchId.orEmpty()
                            viewerPage = 0
                            source = flyer.id
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(flyer.name, style = MaterialTheme.typography.titleMedium)
                                val format = if (LocalDate.parse(flyer.from) > today) R.string.fl_future else R.string.fl_valid
                                Text(stringResource(format, localDate(flyer.from), localDate(flyer.to)))
                            }
                        }
                    }
                    if (all != null) TextButton(onClick = { all(row.id) }) { Text(stringResource(R.string.fl_all)) }
                }
            }
            if (web.isNotEmpty()) {
                if (all == null) Text(stringResource(R.string.fl_web_only), style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() })
                for (row in web) key(row.id) {
                    WebChain(model, row, state.recipes?.release?.sequence, header = all == null, logos = logos)
                    if (screenshot != null && row.id !in IN_APP_FLYER_CHAINS)
                        TextButton(onClick = screenshot) { Text(stringResource(R.string.shared_screenshot)) }
                }
            }
            kupi?.let { KupiButton(it) }
        }
        val listingState = Modifier.testTag(if (opening) "flyer-opening" else "flyer-list")
        if (all != null) Column(listingState.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) { sections() }
        else PullToRefreshBox(isRefreshing = opening || manualRefresh || ids.any { it in busy }, onRefresh = ::refresh,
            modifier = listingState.fillMaxSize()) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) { sections() }
        }
        rows.find { it.id == picker }?.let { row ->
            BranchPicker(row, { picker = null }) { store ->
                picker = null
                scope.launch { model.perform {
                    opened.await()
                    model.choose(row.id, store)
                    model.read()
                    waits.remove(row.id)
                    model.refresh(setOf(row.id), recordWait)
                } }
            }
        }
        source?.let {
            FlyerViewer(model, FlyerKey(viewerChain, viewerBranch, it), viewerPage, { page -> viewerPage = page }) {
                source = null
            }
        }
    }
}

internal fun errorText(kind: FailureKind) = when (kind) {
    FailureKind.NETWORK -> R.string.fl_offline
    FailureKind.HTTP_STATUS -> R.string.fl_server
    FailureKind.DATA, FailureKind.VALIDATION -> R.string.fl_invalid
    FailureKind.LIMIT, FailureKind.BUDGET -> R.string.fl_limit
}

@Composable
private fun ChainHeader(chain: ChainView, logos: Boolean) {
    val activity = LocalActivity.current as ComponentActivity
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val color = opaqueStoreColor(chain.color)
        Box(Modifier.size(40.dp).clip(CircleShape).background(Color(color)), contentAlignment = Alignment.Center) {
            val service = if (logos) produceState<cz.cartkit.app.cards.CardLogos?>(null, activity) {
                value = withContext(Dispatchers.IO) { CardStorage.logos(activity.application) }
            }.value else null
            val bitmap = bundleLogo(service, chain.id, logos, 40.dp)
            if (bitmap == null) Text(chain.name.take(1), color = if (darkInk(color)) Color.Black else Color.White)
            else androidx.compose.foundation.Image(bitmap, null, Modifier.fillMaxSize().padding(4.dp),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit)
        }
        Text(chain.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
    }
}

@Composable
internal fun BranchControl(row: ChainView, open: () -> Unit) {
    row.branch?.let { Text(it.branchName) }
    if (row.branch != null && row.stores?.stores?.none { it.id == row.branch.branchId } == true)
        Text(stringResource(R.string.fl_branch_gone))
    val action = stringResource(if (row.branch == null) R.string.fl_choose else R.string.fl_change)
    val chainName = ChainCatalog.entries.first { it.id == row.id }.name
    val description = stringResource(R.string.fl_branch_action, action, chainName)
    OutlinedButton(onClick = open, modifier = Modifier.testTag("flyer-store-${row.id}")
        .semantics { contentDescription = description }) { Text(action) }
}

@Composable
internal fun BranchPicker(row: ChainView, close: () -> Unit, choose: (ChainStore) -> Unit) {
    var search by rememberSaveable(row.id) { mutableStateOf("") }
    val rows = remember(row.stores, search) {
        val needle = searchKey(search.trim())
        row.stores?.stores.orEmpty().filter { needle in searchKey(it.name) || needle in searchKey(it.city) }
    }
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.fl_choose)) }, text = {
        Column {
            OutlinedTextField(search, { search = it }, singleLine = true,
                label = { Text(stringResource(R.string.fl_search)) })
            Text(pluralStringResource(R.plurals.fl_matches, rows.size, rows.size))
            LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(rows, key = { it.id }) { store ->
                    TextButton(onClick = { choose(store) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Column(Modifier.fillMaxWidth()) { Text(store.name); Text(store.city) }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.card_cancel)) } })
}
