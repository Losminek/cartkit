package cz.cartkit.app.cards

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.app.ui.components.SectionHeader
import cz.cartkit.app.ui.components.StoreAvatar
import cz.cartkit.app.ui.theme.CartSpacing
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.shared.chain.*

@Composable
internal fun StorePicker(state: CardsState, logos: CardLogos?, enabled: Boolean, choose: (Chain?, String) -> Unit,
                         unavailable: Set<String>? = null,
                         findMatches: (String) -> List<Chain> = ::searchChains) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<ChainCategory?>(null) }
    val matches = remember(query, findMatches) { findMatches(query) }
    val filtered = matches.filter { category == null || it.category == category }
    val personal = remember(state.rows, state.favoriteChains) { state.favoriteChains + state.rows.mapNotNull { it.store.chainId } }
    val favorites = filtered.filter { it.id in personal }
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 3 else 4
    Column(Modifier.fillMaxSize().padding(horizontal = CartSpacing.screen)) {
        Text(stringResource(R.string.choose_store), modifier = Modifier.padding(vertical = 8.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineMedium)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = MaterialTheme.shapes.extraLarge,
            leadingIcon = { Icon(painterResource(R.drawable.ic_card_search), null) }, label = { Text(stringResource(R.string.store_search)) })
        LazyVerticalGrid(GridCells.Fixed(columns), modifier = Modifier.testTag("store-picker"),
            contentPadding = PaddingValues(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (favorites.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }) { SectionHeader(stringResource(R.string.cards_picker_favorites)) }
                items(favorites, key = { it.id }) { StoreOption(it, logos, enabled, unavailable?.contains(it.id) == true, choose) }
            }
            item(span = { GridItemSpan(maxLineSpan) }) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in listOf(null) + ChainCategory.entries) item(key = option?.name ?: "all") {
                        val active = option == category
                        FilterChip(selected = active, onClick = { category = if (active) null else option },
                            modifier = Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.extraSmall,
                            leadingIcon = if (active) { { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(16.dp)) } } else null,
                            label = { Text(stringResource(option?.let(::categoryLabel) ?: R.string.cards_all_categories),
                                style = MaterialTheme.typography.labelMedium) })
                    }
                }
            }
            items(filtered.filterNot { it.id in personal }, key = { it.id }) { StoreOption(it, logos, enabled, unavailable?.contains(it.id) == true, choose) }
            if (unavailable == null) item(key = "custom") {
                val dim = LocalCartColors.current.dim
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { choose(null, "") }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(56.dp).drawBehind {
                        drawCircle(dim, radius = size.minDimension / 2 - 1.dp.toPx(),
                            style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()))))
                    }, contentAlignment = Alignment.Center) { Icon(painterResource(R.drawable.ic_card_plus), null) }
                    Text(stringResource(R.string.other_store), style = MaterialTheme.typography.labelMedium, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                }
            }
            if (unavailable != null && filtered.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.card_no_matches))
            }
            if (unavailable == null && matches.isEmpty() && query.isNotBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton(onClick = { choose(null, query.trim()) }) { Text(stringResource(R.string.store_add_custom, query.trim())) }
            }
        }
    }
}

@Composable
private fun StoreOption(chain: Chain, logos: CardLogos?, enabled: Boolean, taken: Boolean, choose: (Chain?, String) -> Unit) {
    val description = stringResource(R.string.store_avatar, chain.name, stringResource(categoryLabel(chain.category)))
    val reason = if (taken) stringResource(R.string.catalog_chain_taken) else null
    Column(Modifier.fillMaxWidth().clickable(enabled = !taken, role = Role.Button) { choose(chain, "") }
        .clearAndSetSemantics { contentDescription = listOfNotNull(description, reason).joinToString(". ") }.padding(2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        StoreAvatar(chain.name, Color(chain.color), bundleLogo(logos, chain.id, enabled, 56.dp))
        Text(chain.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        reason?.let { Text(it, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center) }
    }
}

private fun categoryLabel(category: ChainCategory) = when (category) {
    ChainCategory.GROCERY -> R.string.category_grocery
    ChainCategory.WHOLESALE -> R.string.category_wholesale
    ChainCategory.DRUGSTORE -> R.string.category_drugstore
    ChainCategory.PHARMACY -> R.string.category_pharmacy
    ChainCategory.SPORT -> R.string.category_sport
    ChainCategory.FASHION -> R.string.category_fashion
    ChainCategory.HOME -> R.string.category_home
    ChainCategory.ELECTRONICS -> R.string.category_electronics
    ChainCategory.FUEL -> R.string.category_fuel
    ChainCategory.KIDS -> R.string.category_kids
    ChainCategory.OTHER -> R.string.category_other
}
