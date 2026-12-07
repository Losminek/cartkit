package cz.cartkit.app.reminders.nearby

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.R
import cz.cartkit.shared.model.Store
import cz.cartkit.shared.reminder.parseCoordinates
import java.util.Locale
import kotlin.uuid.Uuid

@Composable
private fun nearbyModel(activity: ComponentActivity) =
    remember(activity) { ViewModelProvider(activity)[NearbyViewModel::class.java] }

@Composable
internal fun NearbyBanner(visible: Boolean, openList: (Uuid?) -> Unit, openCard: (Uuid) -> Unit) {
    val activity = LocalActivity.current as ComponentActivity
    val model = nearbyModel(activity)
    DisposableEffect(activity, model) {
        activity.lifecycle.addObserver(model)
        onDispose {
            activity.lifecycle.removeObserver(model)
            model.stop()
        }
    }
    val screen by model.state.collectAsState()
    val banner = screen.banner ?: return
    if (!visible || !screen.enabled) return
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.nearby_banner, banner.store.name),
                modifier = Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            FlowRow {
                if (banner.hasList) TextButton(onClick = { openList(banner.listId) }) {
                    Text(stringResource(R.string.reminder_open_list))
                }
                banner.cardId?.let { id ->
                    TextButton(onClick = { openCard(id) }) { Text(stringResource(R.string.reminder_show_card)) }
                }
                TextButton(onClick = model::hide) { Text(stringResource(R.string.nearby_close)) }
            }
        }
    }
}

@Composable
internal fun NearbySettings(stores: List<Store>, preferred: List<Store>) {
    val activity = LocalActivity.current as ComponentActivity
    val model = nearbyModel(activity)
    val state by model.state.collectAsState()
    var storeId by rememberSaveable { mutableStateOf<String?>(null) }
    val store = stores.firstOrNull { it.id.toString() == storeId } ?: preferred.firstOrNull()
    // Keep every older location editable, including stores with an existing list or reminder.
    val older = remember(stores, preferred) {
        val primaryIds = preferred.mapTo(mutableSetOf()) { it.id }
        stores.filter { it.id !in primaryIds }.sortedBy { it.id }
    }
    val entryNumbers = remember(older) { older.mapIndexed { index, row -> row.id to index + 1 }.toMap() }
    @Composable fun label(row: Store): String {
        val number = entryNumbers[row.id] ?: return row.name
        return stringResource(R.string.nearby_other_store, row.name, number)
    }
    var choosing by remember { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    // null means the request was made for the opt-in switch.
    var pendingStore by rememberSaveable { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            val id = pendingStore
            if (id == null) model.enable(true) else model.saveHere(Uuid.parse(id))
        } else model.permissionDenied()
        pendingStore = null
    }
    fun request(id: Uuid?) {
        if (activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            if (id == null) model.enable(true) else model.saveHere(id)
        } else {
            pendingStore = id?.toString()
            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        }
    }

    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(state.enabled, role = Role.Switch) { if (it) request(null) else model.enable(false) },
        verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.nearby_enable), Modifier.weight(1f))
        Switch(checked = state.enabled, onCheckedChange = null)
    }
    state.message?.let { id ->
        Text(if (id == R.string.nearby_inaccurate) stringResource(id, requireNotNull(state.accuracyM)) else stringResource(id))
    }
    if (store == null) return
    Text(stringResource(R.string.nearby_store_location), style = MaterialTheme.typography.titleMedium)
    Box {
        OutlinedButton(onClick = { choosing = true }, enabled = !state.locating) { Text(label(store)) }
        DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
            for (row in preferred + older) DropdownMenuItem(text = { Text(label(row)) }, onClick = {
                storeId = row.id.toString()
                choosing = false
            })
        }
    }
    val lat = store.latitude
    val lon = store.longitude
    if (lat != null && lon != null) Text(stringResource(R.string.nearby_coordinates, lat, lon))
    OutlinedButton(onClick = { request(store.id) }, enabled = !state.locating) {
        Text(stringResource(if (state.locating) R.string.nearby_locating else R.string.nearby_save_here))
    }
    TextButton(onClick = { editing = store.id.toString() }, enabled = !state.locating) {
        Text(stringResource(R.string.nearby_enter))
    }
    if (lat != null && lon != null) TextButton(onClick = { removing = store.id.toString() }, enabled = !state.locating) {
        Text(stringResource(R.string.nearby_remove))
    }

    editing?.let { id ->
        val target = stores.firstOrNull { it.id.toString() == id }
        var input by retain(id) { mutableStateOf(formatCoordinateInput(target?.latitude, target?.longitude)) }
        val point = parseCoordinates(input)
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(stringResource(R.string.nearby_enter)) },
            text = { OutlinedTextField(value = input, onValueChange = { input = it }, singleLine = true,
                label = { Text(stringResource(R.string.nearby_lat_lon)) }, isError = input.isNotEmpty() && point == null,
                supportingText = { Text(stringResource(R.string.nearby_example)) }) },
            confirmButton = { TextButton(enabled = target != null && point != null, onClick = {
                if (target != null && point != null) model.setPoint(target.id, point)
                editing = null
            }) { Text(stringResource(R.string.card_save)) } },
            dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.card_cancel)) } })
    }
    removing?.let { id ->
        val target = stores.firstOrNull { it.id.toString() == id }
        AlertDialog(onDismissRequest = { removing = null }, title = { Text(stringResource(R.string.nearby_remove)) },
            text = { Text(stringResource(R.string.nearby_remove_question, target?.let { label(it) }.orEmpty())) },
            confirmButton = { TextButton(onClick = {
                model.setPoint(Uuid.parse(id), null)
                removing = null
            }) { Text(stringResource(R.string.card_delete)) } },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.card_cancel)) } })
    }
}

internal fun formatCoordinateInput(latitude: Double?, longitude: Double?): String =
    if (latitude == null || longitude == null) "" else String.format(Locale.ROOT, "%.5f, %.5f", latitude, longitude)
