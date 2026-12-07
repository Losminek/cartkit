package cz.cartkit.app.licenses

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LicensesHost(
    catalog: LicenseCatalog = rememberAssetCatalog(),
    settings: @Composable (open: () -> Unit) -> Unit,
) {
    var browsing by rememberSaveable { mutableStateOf(false) }
    var file by rememberSaveable { mutableStateOf<String?>(null) }
    val settingsState = rememberSaveableStateHolder()
    fun back() {
        if (file != null) file = null else browsing = false
    }
    BackHandler(enabled = browsing, onBack = ::back)
    if (!browsing) {
        settingsState.SaveableStateProvider("settings") { settings { browsing = true } }
        return
    }

    val listScroll = rememberScrollState()
    val selected = file?.let(::LicenseEntry)
    val header = @Composable {
        TextButton(onClick = ::back) { Text(stringResource(R.string.licenses_back)) }
        Text(selected?.component ?: stringResource(R.string.licenses_title),
            modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge)
    }
    if (selected == null) {
        val result by produceState<LicenseResult<List<LicenseEntry>>?>(null, catalog) {
            value = withContext(Dispatchers.IO) { catalog.entries() }
        }
        LicenseContent(result, header) { entries ->
            Column(Modifier.verticalScroll(listScroll)) {
                header()
                entries.forEach { entry ->
                    Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { file = entry.file }
                        .padding(16.dp)) {
                        Text(entry.component, style = MaterialTheme.typography.titleMedium)
                        if (entry.license.isNotEmpty()) {
                            Text(stringResource(R.string.licenses_type, entry.license),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    } else {
        val result by produceState<LicenseResult<String>?>(null, catalog, selected) {
            value = withContext(Dispatchers.IO) { catalog.read(selected) }
        }
        LicenseContent(result, header) { text ->
            val paragraphs = remember(text) { licenseParagraphs(text) }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item { Column { header() } }
                items(paragraphs) { Text(it, style = MaterialTheme.typography.bodyMedium) }
            }
        }
    }
}

@Composable
private fun rememberAssetCatalog(): LicenseCatalog {
    val assets = LocalContext.current.assets
    return remember(assets) {
        LicenseCatalog({ assets.list("licenses").orEmpty() }, { assets.open("licenses/$it") })
    }
}

@Composable
private fun <T> LicenseContent(
    result: LicenseResult<T>?,
    header: @Composable () -> Unit,
    content: @Composable (T) -> Unit,
) {
    if (result is LicenseResult.Loaded) {
        content(result.value)
    } else {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            header()
            if (result is LicenseResult.Error) {
                Text(stringResource(result.messageId), color = MaterialTheme.colorScheme.error)
            } else {
                CircularProgressIndicator()
            }
        }
    }
}
