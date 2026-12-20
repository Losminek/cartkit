package cz.cartkit.app.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.cartkit.app.BuildConfig
import cz.cartkit.app.SettingRow
import cz.cartkit.app.SettingAction
import cz.cartkit.app.SettingSwitch
import cz.cartkit.app.R
import java.text.DateFormat
import java.util.Date

@Composable
private fun updateSession(): UpdateSession {
    val activity = LocalActivity.current as ComponentActivity
    return remember(activity) { activity.updateModel().session }
}

@Composable
internal fun availableUpdateDescription(): String? {
    val session = updateSession()
    val state by session.state.collectAsState()
    return if (session.offer(state) != null) stringResource(R.string.update_badge) else null
}

@Composable
internal fun UpdateBadge(available: Boolean, icon: @Composable () -> Unit) {
    BadgedBox(badge = { if (available) Badge() }, content = { icon() })
}

@Composable
internal fun UpdateSettings() {
    val session = updateSession()
    val state by session.state.collectAsState()
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val offer = session.offer(state)
    if (offer != null) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.update_available, offer.versionName),
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                (offer.notes[locale.language] ?: offer.notes["en"])?.let { Text(it) }
                Button(onClick = {
                    val url = offer.pageUrl?.takeIf(updateUrls::allowsPage)
                        ?: offer.apkUrl?.takeIf(updateUrls::allowsApk) ?: return@Button
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(context, R.string.update_no_browser, Toast.LENGTH_SHORT).show()
                    }
                }) { Text(stringResource(R.string.update_download)) }
                TextButton(onClick = { session.hide(offer.versionCode) }) { Text(stringResource(R.string.update_hide)) }
            }
        }
    }
    SettingRow(R.drawable.ic_document) {
        Column {
            Text(stringResource(R.string.update_version), style = MaterialTheme.typography.titleMedium)
            Text(BuildConfig.VERSION_NAME, style = MaterialTheme.typography.bodyMedium)
        }
    }
    SettingSwitch(R.string.update_automatic, R.drawable.ic_settings, state.enabled, session::setEnabled, enabled = state.loaded)
    val time = state.lastAttempt?.let {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(it))
    }
    SettingRow(R.drawable.ic_history) {
        Column {
            Text(stringResource(R.string.update_last_check), style = MaterialTheme.typography.titleMedium)
            Text(when {
                time == null -> stringResource(R.string.update_never)
                state.failed -> stringResource(R.string.update_failed, time)
                else -> time
            }, style = MaterialTheme.typography.bodyMedium)
        }
    }
    SettingAction(if (state.busy) R.string.update_checking else R.string.update_now, R.drawable.ic_history,
        session::check, enabled = state.loaded && !state.busy)
}
