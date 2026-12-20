package cz.cartkit.app.watchlist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import cz.cartkit.app.R

internal fun setWatchBackground(vm: WatchlistViewModel, enabled: Boolean, context: Context,
                                notices: WatchNotifications, request: (String) -> Unit) {
    vm.setBackground(enabled)
    if (!enabled) return
    notices.channel()
    if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) request(Manifest.permission.POST_NOTIFICATIONS)
}

@Composable
internal fun WatchSaveFeedback(vm: WatchlistViewModel, enable: () -> Unit) {
    val prompt by vm.prompt.collectAsState()
    val error by vm.error.collectAsState()
    if (prompt) AlertDialog(onDismissRequest = { vm.prompt.value = false }, text = { Text(stringResource(R.string.watch_prompt)) },
        confirmButton = { TextButton(onClick = { vm.prompt.value = false; enable() }) { Text(stringResource(R.string.watch_enable)) } },
        dismissButton = { TextButton(onClick = { vm.prompt.value = false }) { Text(stringResource(R.string.watch_only_open)) } })
    if (error) AlertDialog(onDismissRequest = { vm.error.value = false }, text = { Text(stringResource(R.string.watch_failed)) },
        confirmButton = { TextButton(onClick = { vm.error.value = false }) { Text(stringResource(R.string.form_back)) } })
}
