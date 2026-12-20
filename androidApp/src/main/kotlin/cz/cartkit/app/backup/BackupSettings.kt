package cz.cartkit.app.backup

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.shared.backup.ImportIssue
import cz.cartkit.app.SettingAction
import cz.cartkit.app.R
import cz.cartkit.shared.backup.ConflictKind

@Composable
internal fun BackupSettings() {
    val activity = LocalActivity.current as ComponentActivity
    val model = remember(activity) { ViewModelProvider(activity)[BackupViewModel::class.java] }
    val state by model.state.collectAsState()
    DisposableEffect(activity, model) {
        onDispose { if (!activity.isChangingConfigurations) model.clearCompletion() }
    }
    var catima by rememberSaveable { mutableStateOf(false) }
    var warning by rememberSaveable { mutableStateOf(false) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) {
        if (it != null) model.export(it, catima)
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) model.read(it, catima)
    }
    state.message?.let { message ->
        Text(if (state.omittedPhotos > 0) stringResource(message, state.omittedPhotos) else stringResource(message),
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (state.reading) TextButton(onClick = model::cancelRead) { Text(stringResource(R.string.backup_cancel_read)) }
    BackupHistoryRow(model)
    val enabled = !state.busy && state.preview == null
    for (forCatima in listOf(false, true)) {
        SettingAction(if (forCatima) R.string.export_catima else R.string.export_backup, R.drawable.ic_backup,
            click = { catima = forCatima; warning = true }, enabled = enabled)
        SettingAction(if (forCatima) R.string.import_catima else R.string.restore_backup, R.drawable.ic_backup, click = {
            catima = forCatima
            open.launch(if (forCatima) arrayOf("*/*") else arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
        }, enabled = enabled)
    }
    if (warning) AlertDialog(onDismissRequest = { warning = false },
        title = { Text(stringResource(R.string.export_warning)) },
        text = { Text(stringResource(R.string.export_privacy)) },
        confirmButton = { TextButton(onClick = { warning = false; create.launch(backupFileName(activity, catima)) }) {
            Text(stringResource(R.string.export_continue))
        } }, dismissButton = { TextButton(onClick = { warning = false }) { Text(stringResource(R.string.card_cancel)) } })

    state.preview?.let { preview ->
        var replace by rememberSaveable(preview.scratch.name) { mutableStateOf(false) }
        val plan = if (replace) preview.replacement else preview.merged
        AlertDialog(onDismissRequest = model::discard, title = { Text(stringResource(R.string.import_preview)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (preview.replacement != null) {
                    Column(Modifier.selectableGroup()) {
                        for (choice in listOf(false, true)) {
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(replace == choice, enabled = !state.busy && (choice || preview.merged != null),
                                role = Role.RadioButton, onClick = { replace = choice }).padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                RadioButton(replace == choice, onClick = null, modifier = Modifier.padding(end = 12.dp))
                                Text(stringResource(if (choice) R.string.replace_all else R.string.merge_data))
                            }
                        }
                    }
                    if (replace) Text(stringResource(R.string.replace_warning))
                    if (preview.merged == null) Text(stringResource(when (preview.mergeIssue) {
                        ImportIssue.WATCH_TERM_LIMIT -> R.string.merge_watch_limit
                        ImportIssue.SYNC_RANGE -> R.string.import_sync_range
                        ImportIssue.LIMIT -> R.string.merge_limit
                        else -> R.string.merge_invalid
                    }))
                } else Text(stringResource(R.string.catima_omissions))
                // M7 (11)
                val labels = listOf(R.string.section_stores, R.string.cards, R.string.lists, R.string.section_items,
                    R.string.section_reminders, R.string.section_watch_terms, R.string.section_branches)
                val data = preview.data.snapshot
                val totals = remember(data) {
                    listOf(data.stores.count { it.deletedAt == null }, data.cards.count { it.deletedAt == null },
                        data.lists.count { it.deletedAt == null }, data.items.count { it.deletedAt == null },
                        data.reminders.count { it.deletedAt == null }, data.watchTerms.count { it.deletedAt == null },
                        data.chainBranches.count { it.deletedAt == null })
                }
                plan?.sections?.forEachIndexed { index, count ->
                    Text(stringResource(R.string.preview_counts, stringResource(labels[index]), count.added, count.changed,
                        count.deleted, totals[index]))
                }
                if (plan != null && plan.conflicts.isNotEmpty()) {
                    val stores = plan.conflicts.count { it.kind == ConflictKind.STORE_IN_USE }
                    val items = plan.conflicts.count { it.kind == ConflictKind.ITEM_OF_DELETED_LIST }
                    val terms = plan.conflicts.count { it.kind == ConflictKind.DUPLICATE_WATCH_TERM }
                    if (terms > 0) Text(stringResource(R.string.merge_duplicate_terms, terms))
                    if (stores + items > 0) Text(stringResource(R.string.preview_conflicts, stores, items))
                }
                if (preview.data.unreadable.isNotEmpty()) Text(stringResource(R.string.preview_unreadable, preview.data.unreadable.joinToString()))
                if (preview.data.invalidCodes.isNotEmpty()) Text(stringResource(R.string.preview_invalid_codes, preview.data.invalidCodes.joinToString()))
                if (preview.data.skipped.isNotEmpty()) Text(stringResource(R.string.preview_skipped, preview.data.skipped.joinToString()))
            } },
            confirmButton = { TextButton(onClick = { model.confirm(replace) }, enabled = !state.busy && plan != null) {
                Text(stringResource(if (replace) R.string.confirm_replace else R.string.confirm_restore))
            } }, dismissButton = { TextButton(onClick = model::discard, enabled = !state.busy) { Text(stringResource(R.string.card_cancel)) } })
    }
}
