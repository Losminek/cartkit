package cz.cartkit.app.lists

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardLogos
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.bundleLogo
import cz.cartkit.app.displayDate
import cz.cartkit.app.ui.components.PlasticCardThumb
import cz.cartkit.app.ui.components.SectionHeader
import cz.cartkit.app.ui.theme.CartSpacing
import cz.cartkit.app.ui.theme.NakupyType
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.card.opaqueStoreColor
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.list.ListSummary
import java.time.LocalDate
import java.time.format.TextStyle
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ListOverview(summaries: List<ListSummary>, templates: List<ListSummary>, create: () -> Unit, open: (Uuid) -> Unit,
                         useTemplate: (ShoppingList) -> Unit, manageTemplate: (ShoppingList) -> Unit, busy: Boolean,
                         imports: ListImportViewModel, showLogos: Boolean) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(CartSpacing.listGap),
            contentPadding = PaddingValues(bottom = CartSpacing.listFabClearance)) {
            item {
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.lists), Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium)
                    ImportMenu(imports)
                }
            }
            if (templates.isNotEmpty()) {
                item { SectionHeader(stringResource(R.string.templates)) }
                items(templates, key = { it.list.id.toString() }) { summary ->
                    TemplateRow(summary, showLogos, busy, { useTemplate(summary.list) }, { manageTemplate(summary.list) })
                }
            }
            if (summaries.isEmpty() && templates.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(painterResource(R.drawable.ic_lists), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.lists_empty), style = MaterialTheme.typography.titleLarge)
                }
            }
            val groups = summaries.filterNot { it.list.archived }.groupBy {
                when {
                    it.past -> R.string.list_past
                    it.list.kind == ListKind.DAY -> R.string.lists_by_day
                    it.list.kind == ListKind.STORE -> R.string.lists_by_store
                    else -> R.string.lists_free
                }
            }
            for ((heading, group) in groups) {
                item { SectionHeader(stringResource(heading)) }
                items(group, key = { it.list.id.toString() }) { summary ->
                    SummaryRow(summary, showLogos = showLogos) { open(summary.list.id) }
                }
            }
            val archive = summaries.filter { it.list.archived }
            if (archive.isNotEmpty()) item {
                val status = stringResource(if (expanded) R.string.expanded else R.string.collapsed)
                TextButton(onClick = { expanded = !expanded }, modifier = Modifier.semantics { stateDescription = status }) {
                    Text(pluralStringResource(R.plurals.list_archive_count, archive.size, archive.size))
                    Icon(painterResource(if (expanded) R.drawable.ic_expand_less else R.drawable.ic_expand_more), null)
                }
            }
            if (expanded) items(archive, key = { it.list.id.toString() }) { summary ->
                SummaryRow(summary, showLogos = showLogos) { open(summary.list.id) }
            }
        }
        // The icon/text overload clears the label's semantics for its collapsible layout.
        ExtendedFloatingActionButton(
            onClick = create,
            modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 16.dp),
            containerColor = MaterialTheme.colorScheme.primary,
            shape = MaterialTheme.shapes.medium
        ) {
            Icon(painterResource(R.drawable.ic_widget_add), contentDescription = null)
            Spacer(Modifier.width(CartSpacing.columnGap))
            Text(stringResource(R.string.list_new))
        }
    }
}

@Composable
internal fun SummaryRow(summary: ListSummary, modifier: Modifier = Modifier, showLogos: Boolean = true, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val checked = summary.total - summary.remaining
    val progress = if (summary.total == 0) 0f else checked.toFloat() / summary.total
    val spoken = if (summary.total == 0) stringResource(R.string.list_empty)
        else pluralStringResource(R.plurals.list_remaining, summary.remaining, summary.remaining, summary.total)
    val context = summary.store?.name ?: summary.list.date?.let { displayDate(it, LocalConfiguration.current.locales[0]) }
        ?: stringResource(if (summary.list.kind == ListKind.STORE) R.string.list_store else R.string.list_free)
    val left = stringResource(R.string.list_left)
    val count: @Composable () -> Unit = {
        Column(horizontalAlignment = Alignment.End, modifier = Modifier.clearAndSetSemantics {}) {
            Text(summary.remaining.toString(), style = NakupyType.remaining)
            Text(left, style = NakupyType.remainingLabel, color = colors.onSurfaceVariant)
        }
    }
    Column(modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(colors.surfaceContainer)
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.open_list), onClick = open)
        .semantics { stateDescription = spoken }
        .padding(CartSpacing.listSummaryHorizontalPadding)) {
        val title: @Composable (Modifier) -> Unit = { textModifier ->
            Column(textModifier) {
                Text(summary.list.name, style = MaterialTheme.typography.titleMedium)
                val subtitle = if (summary.list.name.trim().equals(summary.store?.name?.trim(), ignoreCase = true)) {
                    stringResource(R.string.list_cart_count, checked)
                } else stringResource(R.string.list_cart_subtitle, context, checked)
                Text(subtitle, style = NakupyType.listDetail, color = colors.onSurfaceVariant)
            }
        }
        val padding = Modifier.fillMaxWidth().padding(CartSpacing.listSummaryVerticalPadding)
        if (LocalDensity.current.fontScale >= 1.5f) {
            Column(padding, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    ListThumb(summary, showLogos)
                    count()
                }
                title(Modifier.fillMaxWidth())
            }
        } else {
            Row(padding, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                ListThumb(summary, showLogos)
                title(Modifier.weight(1f))
                count()
            }
        }
        Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .height(3.dp).clip(RoundedCornerShape(3.dp)).background(colors.surfaceContainerHighest).progressSemantics(progress)) {
            Spacer(Modifier.fillMaxWidth(progress).fillMaxHeight().background(colors.primary))
        }
    }
}

@Composable
private fun TemplateRow(summary: ListSummary, showLogos: Boolean, busy: Boolean, create: () -> Unit, manage: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val actions = stringResource(R.string.template_actions)
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large).background(colors.surfaceContainer)
        .combinedClickable(enabled = !busy, role = Role.Button, onClickLabel = actions, onLongClickLabel = actions,
            onLongClick = manage, onClick = manage)
        .padding(CartSpacing.listSummaryHorizontalPadding).padding(CartSpacing.listSummaryVerticalPadding)) {
        val title: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                Text(summary.list.name, style = MaterialTheme.typography.titleMedium)
                Text(pluralStringResource(R.plurals.list_preview_count, summary.total, summary.total),
                    style = NakupyType.listDetail, color = colors.onSurfaceVariant)
            }
        }
        val button: @Composable () -> Unit = {
            val label = stringResource(R.string.template_create_from, summary.list.name)
            TextButton(onClick = create, enabled = !busy, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .semantics { contentDescription = label }) {
                Text(stringResource(R.string.template_create))
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ListThumb(summary, showLogos)
            title(Modifier.weight(1f))
            if (LocalDensity.current.fontScale < 1.5f) button()
        }
        if (LocalDensity.current.fontScale >= 1.5f) button()
    }
}

@Composable
private fun ListThumb(summary: ListSummary, showLogos: Boolean) {
    val store = summary.store
    val shape = RoundedCornerShape(4.dp)
    val colors = MaterialTheme.colorScheme
    Box(Modifier.width(64.dp).heightIn(min = 40.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
        if (store != null) {
            val logos = if (showLogos && store.chainId != null) {
                val app = LocalContext.current.applicationContext as Application
                produceState<CardLogos?>(null, app) {
                    value = withContext(Dispatchers.IO) { CardStorage.logos(app) }
                }.value
            } else null
            PlasticCardThumb(store.name, Color(opaqueStoreColor(store.colorArgb)), bundleLogo(logos, store.chainId, showLogos, 64.dp))
        } else {
            Column(Modifier.size(64.dp, 40.dp).background(colors.primaryContainer, shape),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                if (summary.list.template && summary.list.kind == ListKind.DAY) {
                    Icon(painterResource(R.drawable.ic_repeat), null, tint = colors.onPrimaryContainer)
                } else if (summary.list.date != null) {
                    val date = LocalDate.parse(summary.list.date)
                    val locale = LocalConfiguration.current.locales[0]
                    // The date is also written at the user's font scale in the subtitle.
                    val density = LocalDensity.current
                    Text(date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale), color = colors.onPrimaryContainer,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontSize = with(density) { 11.dp.toSp() }, lineHeight = with(density) { 14.dp.toSp() }))
                    Text(date.dayOfMonth.toString(), color = colors.onPrimaryContainer,
                        style = NakupyType.remaining.copy(fontSize = with(density) { 18.dp.toSp() },
                            lineHeight = with(density) { 22.dp.toSp() }))
                } else Icon(painterResource(R.drawable.ic_lists), null, tint = colors.onPrimaryContainer)
            }
        }
    }
}
