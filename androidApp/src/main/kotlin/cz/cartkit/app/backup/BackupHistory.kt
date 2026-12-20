package cz.cartkit.app.backup

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.LocalCartColors
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

internal fun backupHistoryPreferences(scope: CoroutineScope) = preferencesDataStore("backup-history",
    corruptionHandler = ReplaceFileCorruptionHandler<Preferences> { emptyPreferences() }, scope = scope)
internal val Context.backupHistory by backupHistoryPreferences(CoroutineScope(SupervisorJob() + Dispatchers.IO))
internal val lastFullBackup = longPreferencesKey("last-full-export")

internal data class BackupAge(val days: Long?, val warning: Boolean)

internal fun backupAge(stamp: Long?, hasData: Boolean, clock: Clock): BackupAge {
    val days = stamp?.let {
        ChronoUnit.DAYS.between(Instant.ofEpochMilli(it).atZone(clock.zone).toLocalDate(), LocalDate.now(clock))
            .coerceAtLeast(0)
    }
    return BackupAge(days, days?.let { it > 30 } ?: hasData)
}

internal fun backupFileName(context: Context, catima: Boolean, clock: Clock = Clock.systemDefaultZone()): String {
    val prefix = if (catima) "catima" else context.getString(R.string.backup_file_prefix)
    return "$prefix-${LocalDate.now(clock)}.zip"
}

@Composable
internal fun BackupHistoryRow(model: BackupViewModel) {
    val history by model.history.collectAsState(initial = null)
    val context = LocalContext.current
    var clock by remember { mutableStateOf(Clock.fixed(Instant.now(), ZoneId.systemDefault())) }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                clock = Clock.fixed(Instant.now(), ZoneId.systemDefault())
            }
        }
        val filter = IntentFilter(Intent.ACTION_DATE_CHANGED).apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    history?.let { (stamp, hasData) ->
        val age = backupAge(stamp, hasData, clock)
        val ink = if (age.warning) LocalCartColors.current.warn else MaterialTheme.colorScheme.onSurface
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(stringResource(R.string.backup_last), color = ink, style = MaterialTheme.typography.titleMedium)
            Text(when (age.days) {
                null -> stringResource(R.string.backup_never_here)
                0L -> stringResource(R.string.backup_today)
                1L -> stringResource(R.string.backup_yesterday)
                else -> pluralStringResource(R.plurals.backup_days_ago, age.days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), age.days)
            }, color = ink)
            if (age.warning) Text(stringResource(R.string.backup_recommend), color = ink)
        }
    }
}
