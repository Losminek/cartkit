package cz.cartkit.app.reminders

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import cz.cartkit.app.SettingAction
import androidx.compose.ui.semantics.stateDescription
import cz.cartkit.app.R
import cz.cartkit.app.notify.Notifications
import cz.cartkit.shared.model.Store
import cz.cartkit.shared.reminder.ReminderRules
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.uuid.Uuid

@Composable
internal fun ReminderSettings() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val status = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
    SettingAction(R.string.reminder_manage, R.drawable.ic_reminder, click = { expanded = !expanded },
        modifier = Modifier.semantics { stateDescription = status },
        trailing = if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more)
    if (!expanded) return
    val activity = LocalActivity.current as ComponentActivity
    val model = remember(activity) { ViewModelProvider(activity)[ReminderViewModel::class.java] }
    val screen by model.state.collectAsState()
    val locale = LocalConfiguration.current.locales[0]
    val is24 = DateFormat.is24HourFormat(activity)
    val time = remember(locale, is24) {
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, if (is24) "Hm" else "hm"), locale)
    }
    val notifications = remember(activity) { Notifications(activity) }
    var enabled by remember { mutableStateOf(true) }
    var denied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        enabled = notifications.enabled()
    }
    DisposableEffect(activity, locale) {
        notifications.channel()
        fun refresh() { enabled = notifications.enabled() }
        refresh()
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) refresh() }
        activity.lifecycle.addObserver(observer)
        onDispose { activity.lifecycle.removeObserver(observer) }
    }

    var editing by rememberSaveable { mutableStateOf(false) }
    var ruleId by rememberSaveable { mutableStateOf<String?>(null) }
    var revision by rememberSaveable { mutableLongStateOf(0) }
    var storeId by rememberSaveable { mutableStateOf<String?>(null) }
    var days by rememberSaveable { mutableLongStateOf(0) }
    var minute by rememberSaveable { mutableLongStateOf(540) }
    var deleting by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(screen.saved) {
        if (screen.saved) {
            editing = false
            deleting = false
            val ask = screen.askPermission
            model.consumed()
            if (ask && Build.VERSION.SDK_INT >= 33 &&
                activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                (!denied || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                permission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    if (!enabled && screen.rules.any { it.enabled }) {
        Text(stringResource(R.string.reminder_notifications_off))
        TextButton(onClick = {
            activity.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
        }) { Text(stringResource(R.string.reminder_settings_link)) }
    }
    if (screen.failed) Text(stringResource(R.string.reminder_error), color = MaterialTheme.colorScheme.error)
    if (screen.loaded && screen.stores.isEmpty()) Text(stringResource(R.string.reminder_no_stores))
    OutlinedButton(enabled = screen.stores.isNotEmpty() && !screen.busy, onClick = {
        ruleId = null
        storeId = null
        revision = 0
        days = 0
        minute = 540
        editing = true
    }) { Text(stringResource(R.string.reminder_add)) }

    val storesById = remember(screen.stores) { screen.stores.associateBy { it.id } }
    for (rule in screen.rules) {
        val store = storesById[rule.storeId] ?: continue
        val schedule = ReminderRules.format(rule.days, rule.minuteOfDay,
            { DayOfWeek.of(it).getDisplayName(TextStyle.SHORT, locale) },
            { h, m -> LocalTime.of(h, m).format(time) })
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .toggleable(rule.enabled, enabled = !screen.busy, role = Role.Switch) { model.toggle(rule) },
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(store.name)
                    Text(schedule)
                }
                Switch(checked = rule.enabled, onCheckedChange = null)
            }
            Row {
                val editLabel = stringResource(R.string.reminder_edit_for, store.name)
                val deleteLabel = stringResource(R.string.reminder_delete_for, store.name)
                TextButton(modifier = Modifier.semantics { contentDescription = editLabel }, enabled = !screen.busy, onClick = {
                    ruleId = rule.id.toString()
                    revision = rule.rev
                    storeId = rule.storeId.toString()
                    days = rule.days
                    minute = rule.minuteOfDay
                    editing = true
                }) { Text(stringResource(R.string.card_edit)) }
                TextButton(modifier = Modifier.semantics { contentDescription = deleteLabel }, enabled = !screen.busy, onClick = {
                    ruleId = rule.id.toString()
                    revision = rule.rev
                    deleting = true
                }) { Text(stringResource(R.string.card_delete)) }
            }
        }
    }
    cz.cartkit.app.reminders.nearby.NearbySettings(screen.stores, screen.selectable)
    if (editing) ReminderEditor(screen, storeId, days, minute, locale, time, is24,
        { storeId = it }, { days = days xor ReminderRules.dayBit(it) }, { minute = it },
        onSave = { storeId?.let { store -> model.save(ruleId?.let { Uuid.parse(it) }, revision, Uuid.parse(store), days, minute) } },
        onClose = { if (!screen.busy) editing = false })
    if (deleting) AlertDialog(onDismissRequest = { if (!screen.busy) deleting = false },
        title = { Text(stringResource(R.string.reminder_delete_question)) },
        text = { if (screen.failed) Text(stringResource(R.string.reminder_error)) },
        confirmButton = { TextButton(enabled = !screen.busy, onClick = {
            ruleId?.let { model.delete(Uuid.parse(it), revision) }
        }) { Text(stringResource(R.string.card_delete)) } },
        dismissButton = { TextButton(enabled = !screen.busy, onClick = { deleting = false }) {
            Text(stringResource(R.string.card_cancel))
        } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReminderEditor(screen: ReminderScreen, storeId: String?, days: Long, minute: Long,
    locale: Locale, format: DateTimeFormatter, is24: Boolean, selectStore: (String) -> Unit,
    toggleDay: (Int) -> Unit, selectMinute: (Long) -> Unit, onSave: () -> Unit, onClose: () -> Unit) {
    var choosingStore by remember { mutableStateOf(false) }
    var choosingTime by rememberSaveable { mutableStateOf(false) }
    val store: Store? = screen.stores.firstOrNull { it.id.toString() == storeId }
    AlertDialog(onDismissRequest = onClose,
        title = { Text(stringResource(R.string.reminder_rule)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Box {
                OutlinedButton(onClick = { choosingStore = true }) {
                    Text(store?.name ?: stringResource(R.string.choose_store))
                }
                DropdownMenu(expanded = choosingStore, onDismissRequest = { choosingStore = false },
                    shape = MaterialTheme.shapes.small, containerColor = cz.cartkit.app.ui.theme.LocalCartColors.current.menu) {
                    screen.selectable.forEach {
                        DropdownMenuItem(text = { Text(it.name, style = MaterialTheme.typography.bodyMedium) }, onClick = {
                            selectStore(it.id.toString())
                            choosingStore = false
                        })
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (day in 1..7) FilterChip(selected = ReminderRules.includes(days, day),
                    onClick = { toggleDay(day) }, modifier = Modifier.heightIn(min = 48.dp).semantics {
                        contentDescription = DayOfWeek.of(day).getDisplayName(TextStyle.FULL, locale)
                    }, leadingIcon = if (ReminderRules.includes(days, day)) {
                        { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) }
                    } else null, shape = MaterialTheme.shapes.extraSmall,
                    label = { Text(DayOfWeek.of(day).getDisplayName(TextStyle.SHORT, locale), style = MaterialTheme.typography.bodyMedium) })
            }
            OutlinedButton(onClick = { choosingTime = true }) {
                Text(LocalTime.ofSecondOfDay(minute * 60).format(format))
            }
            if (screen.failed) Text(stringResource(R.string.reminder_error))
        } },
        confirmButton = { TextButton(onClick = onSave, enabled = !screen.busy && store != null && days != 0L) {
            Text(stringResource(R.string.card_save))
        } },
        dismissButton = { TextButton(onClick = onClose, enabled = !screen.busy) { Text(stringResource(R.string.card_cancel)) } })
    if (choosingTime) {
        val picker = rememberTimePickerState((minute / 60).toInt(), (minute % 60).toInt(), is24)
        var keyboard by rememberSaveable { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { choosingTime = false },
            title = { Text(stringResource(R.string.reminder_time)) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                if (keyboard) TimeInput(picker) else TimePicker(picker)
                TextButton(onClick = { keyboard = !keyboard }) {
                    Text(stringResource(if (keyboard) R.string.reminder_clock else R.string.reminder_keyboard))
                }
            } },
            confirmButton = { TextButton(onClick = {
                selectMinute(ReminderRules.minute(picker.hour, picker.minute))
                choosingTime = false
            }) { Text(stringResource(R.string.reminder_use_time)) } },
            dismissButton = { TextButton(onClick = { choosingTime = false }) { Text(stringResource(R.string.card_cancel)) } })
    }
}
