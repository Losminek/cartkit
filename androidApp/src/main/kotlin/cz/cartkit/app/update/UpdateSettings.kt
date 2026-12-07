package cz.cartkit.app.update

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.cartkit.app.BuildConfig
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
    Text(stringResource(R.string.update_version, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth().toggleable(state.enabled, enabled = state.loaded, role = Role.Switch, onValueChange = session::setEnabled)
        .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.update_automatic), Modifier.weight(1f))
        Switch(checked = state.enabled, enabled = state.loaded, onCheckedChange = null)
    }
    val time = state.lastAttempt?.let {
        DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(it))
    }
    Text(when {
        time == null -> stringResource(R.string.update_never)
        state.failed -> stringResource(R.string.update_failed, time)
        else -> stringResource(R.string.update_checked, time)
    })
    OutlinedButton(enabled = state.loaded && !state.busy, onClick = session::check) {
        Text(stringResource(if (state.busy) R.string.update_checking else R.string.update_now))
    }
}
