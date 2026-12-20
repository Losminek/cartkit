package cz.cartkit.app.lists

import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cz.cartkit.app.displayUnit
import androidx.compose.ui.platform.LocalResources
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardCamera
import cz.cartkit.app.cards.Choice
import cz.cartkit.shared.card.BarcodeFormat
import cz.cartkit.shared.list.ListSummary
import kotlin.uuid.Uuid
import java.text.DecimalFormatSymbols

@Composable
internal fun ImportMenu(model: ListImportViewModel) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { menu = true }) { Text(stringResource(R.string.list_import)) }
        DropdownMenu(menu, { menu = false }, shape = MaterialTheme.shapes.small, containerColor = cz.cartkit.app.ui.theme.LocalCartColors.current.menu) {
            DropdownMenuItem(text = { Text(stringResource(R.string.list_paste), style = MaterialTheme.typography.bodyMedium) }, onClick = {
                menu = false
                val input = try {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    plainListText(if (clip == null || clip.itemCount == 0) null else clip.getItemAt(0).text)
                } catch (_: RuntimeException) { IncomingList.None }
                model.receive(if (input == IncomingList.None) IncomingList.Text("") else input, ReturnTo.APP)
            })
            DropdownMenuItem(text = { Text(stringResource(R.string.list_scan_qr), style = MaterialTheme.typography.bodyMedium) }, onClick = {
                menu = false
                model.camera()
            })
        }
    }
}

@Composable
internal fun ImportOverlay(page: ImportPage?, model: ListImportViewModel, lists: List<ListSummary>, close: () -> Unit) {
    when (page) {
        null, is ImportPage.Opened -> Unit
        ImportPage.Reading, ImportPage.Saving -> Dialog(onDismissRequest = close) {
            Surface(shape = MaterialTheme.shapes.medium) { CircularProgressIndicator(Modifier.padding(24.dp)) }
        }
        is ImportPage.Notice -> AlertDialog(onDismissRequest = close, text = { Text(stringResource(page.message)) },
            confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.form_back)) } })
        is ImportPage.TextChoice -> AlertDialog(onDismissRequest = close, text = { Text(page.text) },
            confirmButton = { TextButton(onClick = { model.textChoice(true) }) { Text(stringResource(R.string.shared_as_item)) } },
            dismissButton = { TextButton(onClick = { model.textChoice(false) }) { Text(stringResource(R.string.shared_as_list)) } })
        is ImportPage.Item -> SharedItemPanel(page, model, close)
        ImportPage.Camera -> {
            val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
                if (uri != null) model.fromPicture(uri)
            }
            fun gallery() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
                Surface(Modifier.fillMaxSize()) {
                    Column {
                        TextButton(onClick = ::gallery) { Text(stringResource(R.string.list_qr_picture)) }
                        CardCamera(false, model::scanned, {}, close, ::gallery, fallbackLabel = R.string.form_back,
                            scanFormat = BarcodeFormat.QR_CODE)
                    }
                }
            }
        }
        is ImportPage.Preview -> key(page.requestId) {
            var target by rememberSaveable { mutableStateOf<String?>(null) }
            var skipMatches by rememberSaveable { mutableStateOf(true) }
            val version by CardStorage.version.collectAsState()
            val matches by produceState<Result<Int>?>(null, page.list, target, version) {
                value = null
                try { value = Result.success(model.matches(page, target?.let { Uuid.parse(it) })) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) { value = Result.failure(failure) }
            }
            val options = lists.filterNot { it.list.archived }.associate { it.list.id.toString() to it.list.name }
            val decimal = DecimalFormatSymbols.getInstance(LocalConfiguration.current.locales[0]).decimalSeparator
            AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.list_preview)) }, text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(page.list.name?.takeIf { it.isNotBlank() } ?: stringResource(R.string.list_imported),
                        style = MaterialTheme.typography.titleMedium)
                    val count = page.list.items.size
                    Text(pluralStringResource(R.plurals.list_preview_count, count, count))
                    if (page.list.skipped > 0) Text(pluralStringResource(R.plurals.list_preview_skipped, page.list.skipped, page.list.skipped))
                    Choice<String?>(stringResource(R.string.list_import_to), target, listOf(null) + options.keys, {
                        if (it == null) stringResource(R.string.list_new) else options[it] ?: stringResource(R.string.list_unavailable)
                    }) { target = it }
                    matches?.getOrNull()?.let { Text(stringResource(R.string.list_match_count, it)) }
                    if (matches?.isFailure == true) ListError(R.string.list_failed)
                    Choice(stringResource(R.string.list_match_mode), skipMatches, listOf(true, false),
                        { stringResource(if (it) R.string.list_skip_matches else R.string.list_add_all) }) { skipMatches = it }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                        items(page.list.items) { row ->
                            val detail = listOfNotNull(row.quantity?.replace('.', decimal), LocalResources.current.displayUnit(row.unit), row.text).joinToString(" ")
                            Row(Modifier.semantics(mergeDescendants = true) {
                                role = Role.Checkbox
                                toggleableState = ToggleableState(row.checked)
                            }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(row.checked, onCheckedChange = null)
                                Text(detail, Modifier.padding(start = 8.dp))
                            }
                        }
                    }
                }
            }, dismissButton = { TextButton(onClick = close) { Text(stringResource(R.string.card_cancel)) } },
                confirmButton = { TextButton(enabled = matches?.isSuccess == true && (target?.let(options::containsKey) ?: true), onClick = {
                    model.confirm(page, target?.let { Uuid.parse(it) }, skipMatches)
                }) { Text(stringResource(R.string.list_import)) } })
        }
    }
}
