package cz.cartkit.app.flyers

import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.R
import cz.cartkit.app.displayCzk
import cz.cartkit.app.watchlist.WatchNotifications
import cz.cartkit.app.watchlist.WatchSaveFeedback
import cz.cartkit.app.watchlist.setWatchBackground
import cz.cartkit.app.watchlist.model as watchlistModel
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.watch.validExpression
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow

@Composable
internal fun FlyerSearchAction(model: FlyersViewModel, state: FlyerScreenState, today: String, onOpen: () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    IconButton(onClick = { onOpen(); open = true }) {
        Icon(painterResource(R.drawable.ic_card_search), stringResource(R.string.fl_search_downloaded))
    }
    if (!open) return
    Dialog(onDismissRequest = { open = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) { SearchContent(model, state, today) { open = false } }
    }
}

private data class IssueVersion(val from: String, val to: String, val token: String?, val name: String)
private data class SearchScope(val branches: Map<String, String>, val issues: Map<FlyerKey, IssueVersion>, val today: String)
private data class SearchPublication(val query: String, val scope: SearchScope, val result: FlyerSearchResult)

private fun FlyerScreenState.searchScope(today: String): SearchScope {
    val branches = mutableMapOf<String, String>()
    val issues = mutableMapOf<FlyerKey, IssueVersion>()
    for (row in chains) {
        if (row.id !in selected || !row.hasRecipe) continue
        val branch = row.branch?.branchId.orEmpty()
        if (row.stores != null && row.stores.stores.none { it.id == branch }) continue
        branches[row.id] = branch
        for (issue in row.rows) if (issue.to >= today) {
            issues[FlyerKey(row.id, branch, issue.id)] = IssueVersion(issue.from, issue.to, issue.token, issue.name)
        }
    }
    return SearchScope(branches, issues, today)
}

@Composable
internal fun SearchContent(model: FlyersViewModel, state: FlyerScreenState, today: String,
                           observe: (Map<String, String>, String, String) -> Flow<FlyerSearchResult> = model::observeSearch,
                           close: () -> Unit) {
    val (query, editQuery) = rememberSaveable { mutableStateOf("") }
    var viewer by rememberSaveable { mutableStateOf<Bundle?>(null) }
    var pageIndex by rememberSaveable { mutableIntStateOf(-1) }
    val scope = remember(state.selected, state.chains, today) { state.searchScope(today) }
    var publication by remember { mutableStateOf<SearchPublication?>(null) }
    val last = publication
    val current = last?.scope == scope
    val hits = when {
        last == null || last.query != query || last.scope.today != today -> emptyList()
        current -> last.result.hits
        else -> last.result.hits.filter { hit ->
            scope.branches[hit.key.chain] == hit.key.branch &&
                scope.issues[hit.key] != null && scope.issues[hit.key] == last.scope.issues[hit.key]
        }
    }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(model, query, scope, viewer == null) {
        if (viewer != null) return@LaunchedEffect
        failed = false
        if (query.isNotBlank() && last?.query != query) delay(200)
        try { observe(scope.branches, query, today).collect { publication = SearchPublication(query, scope, it) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val watch = watchlistModel()
    val context = LocalContext.current
    val notices = remember(context) { WatchNotifications(context) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var saved by rememberSaveable(query) { mutableStateOf(false) }
    val locale = LocalConfiguration.current.locales[0]
    LazyColumn(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row {
                IconButton(onClick = close) {
                    Icon(painterResource(R.drawable.ic_back), stringResource(R.string.form_back))
                }
                OutlinedTextField(query, { editQuery(it.take(60)) }, singleLine = true,
                    label = { Text(stringResource(R.string.fl_search_downloaded)) })
            }
            Text(stringResource(R.string.fl_search_coverage, if (current) last!!.result.searched else 0,
                if (current) last!!.result.total else scope.issues.size))
            Text(stringResource(R.string.fl_search_help))
            if (failed) Text(stringResource(R.string.fl_storage_error))
            if (validExpression(query)) {
                TextButton(onClick = { saved = false; watch.save(null, query, emptySet()) { saved = true } }) {
                    Text(stringResource(R.string.fl_watch_query))
                }
            }
            if (saved) Text(stringResource(R.string.fl_watch_saved),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (current && last?.query == query && last.result.truncated) Text(stringResource(R.string.fl_search_limit, hits.size))
        }
        items(hits, key = { hit ->
            arrayListOf(hit.key.chain, hit.key.branch, hit.key.source, hit.entryId)
        }) { hit ->
            val chain = ChainCatalog.entries.first { it.id == hit.key.chain }.name
            TextButton(onClick = {
                pageIndex = -1
                viewer = Bundle().apply {
                    putString("chain", hit.key.chain)
                    putString("branch", hit.key.branch)
                    putString("source", hit.key.source)
                    hit.page?.let { putInt("number", it) }
                }
            }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth()) {
                    Text("$chain · ${hit.flyerName}")
                    Text(hit.label)
                    val page = hit.page?.let { stringResource(R.string.watch_page, it) }
                    val price = hit.price?.let { displayCzk(it, locale) }
                    if (page != null || price != null) Text(listOfNotNull(page, price).joinToString(" · "))
                }
            }
        }
    }
    WatchSaveFeedback(watch) { setWatchBackground(watch, true, context, notices) { permission.launch(it) } }
    viewer?.let {
        val key = FlyerKey(requireNotNull(it.getString("chain")), requireNotNull(it.getString("branch")),
            requireNotNull(it.getString("source")))
        FlyerViewer(model, key, pageIndex, { index -> pageIndex = index }, searchPageNumber = it.getInt("number").takeIf { number -> number > 0 }) {
            viewer = null
        }
    }
}
