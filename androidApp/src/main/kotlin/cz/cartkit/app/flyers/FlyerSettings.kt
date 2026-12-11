package cz.cartkit.app.flyers

import androidx.compose.foundation.relocation.bringIntoViewRequester
import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.shared.flyer.*
import java.time.Instant
import kotlinx.coroutines.launch

@Composable
internal fun FlyerSettings(openSelection: (String) -> Unit, initiallyExpanded: Boolean = false, consumed: () -> Unit = {}) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val settingsLocation = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    LaunchedEffect(initiallyExpanded) {
        if (initiallyExpanded) {
            expanded = true
            withFrameNanos { }
            settingsLocation.bringIntoView()
            consumed()
        }
    }
    val expansion = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
    OutlinedButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().bringIntoViewRequester(settingsLocation).semantics { stateDescription = expansion }) {
        Text(stringResource(R.string.fl_settings))
        Icon(painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null)
    }
    if (!expanded) return
    ForegroundFlyers { model ->
        val state by model.state.collectAsState()
        val scope = flyerScope()
        var picker by rememberSaveable { mutableStateOf<String?>(null) }
        var confirm by rememberSaveable { mutableStateOf(false) }
        FlyerEffect(model) { model.perform { model.read(settings = true) } }
        if (state.unavailable) Text(stringResource(R.string.fl_storage_error))
        if (state.recipes == null && !state.unavailable) CircularProgressIndicator()
        for (row in state.chains.filter { it.hasRecipe }) {
            val name = row.name
            val checked = row.id in state.selected
            Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = { on ->
                scope.launch { model.perform { model.select(row.id, on) } }
            }).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, Modifier.weight(1f))
                Checkbox(checked, onCheckedChange = null)
            }
            if (row.stores != null) BranchControl(row) { picker = row.id }
        }
        if (state.recipes != null) {
            Text(stringResource(R.string.fl_web_only), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            for (row in state.chains.filter { !it.hasRecipe && state.recipes?.content?.chain(it.id)?.webUrl != null }) key(row.id) {
                WebChain(model, row, state.recipes?.release?.sequence, header = true, logos = false)
            }
            val label = stringResource(R.string.fl_kupi_setting)
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = label }
                .toggleable(state.showKupi, role = Role.Switch) { enabled ->
                    scope.launch { model.perform { model.showKupi(enabled) } }
                }, verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                Switch(state.showKupi, onCheckedChange = null)
            }
        }
        Text(stringResource(R.string.fl_cache, Formatter.formatFileSize(LocalContext.current, state.bytes)))
        OutlinedButton(onClick = { confirm = true }) { Text(stringResource(R.string.fl_clear)) }
        state.recipes?.let { active ->
            Text(stringResource(R.string.fl_recipes), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() })
            val source = stringResource(if (active.origin == RecipeOrigin.APK) R.string.fl_apk else R.string.fl_downloaded)
            Text(stringResource(R.string.fl_release, source, active.release.sequence,
                localTime(Instant.parse(active.release.issuedAt).toEpochMilli())))
            Text(stringResource(R.string.fl_logo_count, active.content.logoCount))
            if (active.stale) Text(stringResource(R.string.fl_old))
            for (note in active.diagnostics) Text(stringResource(R.string.fl_code, note.name))
        }
        state.check?.let { check ->
            Text(stringResource(when (check.status) {
                CheckStatus.NEVER -> R.string.fl_no_check
                CheckStatus.NOT_CONFIGURED -> R.string.fl_unconfigured
                CheckStatus.NO_RELEASE -> R.string.fl_no_release
                CheckStatus.SUCCESS -> R.string.fl_check_ok
                CheckStatus.FAILED -> R.string.fl_check_failed
            }))
            check.error?.let { Text(stringResource(R.string.fl_code, it.name)) }
            if (check.status != CheckStatus.NOT_CONFIGURED) {
                Text(stringResource(R.string.fl_last_check, localTime(check.lastAttempt)))
                Text(stringResource(R.string.fl_next_check, localTime(check.next(state.time, EndpointRole.PRIMARY))))
            }
        }
        Text(stringResource(R.string.fl_diagnostics), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.semantics { heading() })
        state.chains.filter { it.id in IN_APP_FLYER_CHAINS }.forEach { row ->
            val name = row.name
            Text(row.branch?.let { stringResource(R.string.fl_chain_store, name, it.branchName) } ?: name,
                style = MaterialTheme.typography.titleSmall)
            if (!row.hasRecipe) {
                state.recipes?.release?.let { Text(stringResource(R.string.fl_missing_recipe, it.sequence)) }
                return@forEach
            }
            Text(stringResource(R.string.fl_last_success, localTime(row.receipt?.succeededAt)))
            val receipt = row.receipt
            if (receipt?.failure != null && receipt.failure != INTERRUPTED_REFRESH) {
                val contacted = stringResource(if (receipt.contacted == 1L) R.string.fl_yes else R.string.fl_no)
                Text(stringResource(R.string.fl_last_error, receipt.failure.orEmpty(),
                    receipt.status?.toString() ?: stringResource(R.string.fl_no_status), contacted))
            } else Text(stringResource(R.string.fl_no_error))
            Text(stringResource(R.string.fl_auto, decisionText(row.automatic, state.time)))
            Text(stringResource(R.string.fl_manual, decisionText(row.manual, state.time)))
        }
        state.chains.firstOrNull { it.id == picker }?.let { row ->
            BranchPicker(row, { picker = null }) { store ->
                picker = null
                scope.launch {
                    var saved = false
                    model.perform { model.choose(row.id, store); model.read(settings = true); saved = true }
                    if (saved && row.id in model.state.value.selected) openSelection(row.id)
                }
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.fl_clear)) },
            text = { Text(stringResource(R.string.fl_clear_confirm)) },
            confirmButton = { TextButton(onClick = {
                confirm = false
                scope.launch { model.perform { model.clearCache() } }
            }) { Text(stringResource(R.string.fl_clear)) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.card_cancel)) } })
    }
}

@Composable
private fun decisionText(decision: RefreshDecision, now: Long): String = when {
    decision.earliest != null -> localTime(decision.earliest, now)
    decision.reason == RefreshReason.NOT_SELECTED -> stringResource(R.string.fl_disabled)
    decision.reason == RefreshReason.CHOOSE_BRANCH -> stringResource(R.string.fl_choose)
    decision.reason == RefreshReason.MISSING_BRANCH -> stringResource(R.string.fl_branch_gone)
    else -> stringResource(R.string.fl_available)
}
