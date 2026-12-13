package cz.cartkit.app.lists.widget

import android.appwidget.AppWidgetManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import cz.cartkit.app.Appearance
import cz.cartkit.app.R
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.model.ShoppingList
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ListWidgetConfigActivity : ComponentActivity() {
    private suspend fun bind(widget: Int, listId: Uuid): Boolean = withContext(Dispatchers.IO) {
        synchronized(CardStorage) {
            val current = CardStorage.repository(application).shoppingList(listId)
            if (!ownsWidget(application, widget, ListWidgetReceiver::class.java) || current == null || current.deletedAt != null || current.archived) {
                return@synchronized false
            }
            val saved = bindings(application).edit().putString(widget.toString(), listId.toString()).commit()
            if (saved) CardStorage.changed()
            saved
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = try { intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) } catch (_: RuntimeException) { 0 }
        if (intent.action != AppWidgetManager.ACTION_APPWIDGET_CONFIGURE || !ownsWidget(this, id, ListWidgetReceiver::class.java)) {
            finish()
            return
        }
        enableEdgeToEdge()
        val choices = mutableStateOf<List<ShoppingList>?>(null)
        lifecycleScope.launch {
            CardStorage.version.collect {
                choices.value = withContext(Dispatchers.IO) {
                    synchronized(CardStorage) {
                        CardStorage.repository(application).shoppingLists().filterNot { it.archived }
                    }
                }
            }
        }
        setContent {
            var saving by remember { mutableStateOf(false) }
            NakupyTheme(Appearance(), isSystemInDarkTheme()) {
                Scaffold { insets ->
                    Column(Modifier.fillMaxSize().padding(insets).padding(16.dp)) {
                        Text(stringResource(R.string.widget_select), style = MaterialTheme.typography.headlineSmall)
                        val lists = choices.value
                        when {
                            lists == null -> CircularProgressIndicator()
                            lists.isEmpty() -> Text(stringResource(R.string.widget_create_first))
                            else -> LazyColumn {
                                items(lists, key = { it.id.toString() }) { list ->
                                    TextButton(enabled = !saving, modifier = Modifier.fillMaxWidth(), onClick = {
                                        saving = true
                                        lifecycleScope.launch {
                                            if (bind(id, list.id)) {
                                                setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                                            }
                                            finish()
                                        }
                                    }) { Text(list.name) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
