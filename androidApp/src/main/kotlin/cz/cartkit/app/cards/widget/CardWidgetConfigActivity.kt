package cz.cartkit.app.cards.widget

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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import cz.cartkit.app.Appearance
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.activeStoreCards
import cz.cartkit.app.lists.widget.ownsWidget
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.shared.card.StoreCard
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CardWidgetConfigActivity : CardSelectionActivity(CardWidgetKind.SINGLE)
class FavoriteCardsConfigActivity : CardSelectionActivity(CardWidgetKind.FAVORITES)

private data class Choices(val rows: List<StoreCard>, val previous: List<Uuid>)

abstract class CardSelectionActivity internal constructor(private val kind: CardWidgetKind) : ComponentActivity() {
    private suspend fun choices(id: Int) = withContext(Dispatchers.IO) {
        synchronized(CardStorage) {
            val rows = CardStorage.repository(application).activeStoreCards().sortedWith(
                compareByDescending<StoreCard> { it.card.favorite }.thenBy { it.card.position }.thenBy { it.card.id })
            Choices(rows, kind.selection(application, id))
        }
    }

    private suspend fun save(id: Int, selection: List<Uuid>): Boolean = withContext(Dispatchers.IO) {
        synchronized(CardStorage) {
            if (!ownsWidget(application, id, kind.receiver) || selection.size !in 1..kind.limit ||
                selection.distinct() != selection) return@synchronized false
            val active = CardStorage.repository(application).cards().mapTo(mutableSetOf()) { it.id }
            if (!active.containsAll(selection)) return@synchronized false
            val written = kind.preferences(application).edit()
                .putString(id.toString(), selection.joinToString(",")).commit()
            if (written) CardStorage.changed()
            written
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        val id = try { intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0) } catch (_: RuntimeException) { 0 }
        if (intent.action != AppWidgetManager.ACTION_APPWIDGET_CONFIGURE || !ownsWidget(this, id, kind.receiver)) {
            finish()
            return
        }
        enableEdgeToEdge()
        // Loaded outside the composition's effect context; Compose UI tests did not resume it reliably.
        val loaded = mutableStateOf<Choices?>(null)
        lifecycleScope.launch { CardStorage.version.collect { loaded.value = choices(id) } }
        setContent {
            val options = loaded.value
            var edited by rememberSaveable(id) { mutableStateOf<String?>(null) }
            var saving by remember { mutableStateOf(false) }
            fun finishSelection(ids: List<Uuid>) {
                if (saving) return
                saving = true
                lifecycleScope.launch {
                    if (save(id, ids)) {
                        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
                    }
                    finish()
                }
            }
            NakupyTheme(Appearance(), isSystemInDarkTheme()) {
                Scaffold { insets ->
                    Column(Modifier.fillMaxSize().padding(insets).padding(16.dp)) {
                        Text(stringResource(kind.choose), style = MaterialTheme.typography.headlineSmall)
                        val choices = options
                        if (choices == null) {
                            CircularProgressIndicator()
                        } else {
                            val active = choices.rows.mapTo(mutableSetOf()) { it.card.id }
                            val selected = (edited?.let(kind::parse) ?: choices.previous).filter(active::contains)
                            if (active.isEmpty()) Text(stringResource(R.string.m6_add_first))
                            LazyColumn(Modifier.weight(1f)) {
                                items(choices.rows, key = { it.card.id.toString() }) { (card, store) ->
                                    if (kind == CardWidgetKind.SINGLE) {
                                        TextButton(onClick = { finishSelection(listOf(card.id)) }, enabled = !saving,
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(store.name) }
                                    } else {
                                        val checked = card.id in selected
                                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .toggleable(checked, enabled = !saving && (checked || selected.size < kind.limit),
                                                role = Role.Checkbox, onValueChange = { on ->
                                                    edited = (if (on) selected + card.id else selected - card.id).joinToString(",")
                                                }), verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(checked, onCheckedChange = null)
                                            Text(store.name, Modifier.padding(start = 12.dp))
                                        }
                                    }
                                }
                            }
                            if (kind == CardWidgetKind.FAVORITES) {
                                Button(onClick = { finishSelection(selected) }, enabled = selected.isNotEmpty() && !saving,
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(stringResource(R.string.card_save)) }
                            }
                        }
                    }
                }
            }
        }
    }
}
