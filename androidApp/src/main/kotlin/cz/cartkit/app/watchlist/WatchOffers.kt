package cz.cartkit.app.watchlist

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import cz.cartkit.app.R
import cz.cartkit.shared.model.WatchHit
import cz.cartkit.shared.model.WatchTerm
import cz.cartkit.shared.watch.visibleIn

internal data class ChainOffers(val branch: String, val hits: List<WatchHit>) {
    private val offers = hits.groupBy { it.key() to it.hitKey }
    val count = offers.size
    val unread = offers.values.count { group -> group.any { it.seenAt == null } }
}

// Keep the completed publication for a branch until its indexing pass exits (including cancellation).
internal fun detailOffers(
    previous: Map<String, ChainOffers>, hits: List<WatchHit>, allowed: Map<String, String>,
    recounting: Set<Pair<String, String>>, today: String, terms: List<WatchTerm>,
): Map<String, ChainOffers> {
    val liveTerms = terms.filter { it.enabled }.mapTo(mutableSetOf()) { it.id }
    val visible = hits.groupBy { it.chainId }
    return allowed.mapValues { (chain, branch) ->
        val old = previous[chain]
        val rows = if (old?.branch == branch && (chain to branch) in recounting) {
            old.hits.filter { it.visibleIn(allowed, today) && it.termId in liveTerms }
        } else visible[chain].orEmpty()
        ChainOffers(branch, rows)
    }
}

@Composable
internal fun WatchOffersRow(chain: String?, modifier: Modifier = Modifier, open: (String) -> Unit) {
    if (chain == null) return
    val state by model().state.collectAsState()
    val offers = state.offers[chain] ?: return
    if (offers.count == 0) return
    TextButton(onClick = { open(chain) }, modifier = modifier) {
        Text(stringResource(R.string.watch_store_offers, offers.count))
        if (offers.unread > 0) {
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.watch_store_unread, offers.unread))
        }
    }
}
