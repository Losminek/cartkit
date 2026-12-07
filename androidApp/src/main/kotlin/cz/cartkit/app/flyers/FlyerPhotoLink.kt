package cz.cartkit.app.flyers

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import cz.cartkit.app.R
import cz.cartkit.shared.flyer.*
import cz.cartkit.shared.model.ListItem
import kotlinx.coroutines.*

@Composable
internal fun FlyerPhotoLink(row: ListItem) {
    val chain = row.flyerChainId?.takeIf { it in IN_APP_FLYER_CHAINS } ?: return
    val source = row.flyerId ?: return
    val number = row.flyerPage?.takeIf { it in 1..Int.MAX_VALUE.toLong() }?.toInt() ?: return
    val key = FlyerKey(chain, row.flyerBranchId.orEmpty(), source)
    val left = row.cropLeft
    val top = row.cropTop
    val right = row.cropRight
    val bottom = row.cropBottom
    val area = if (left != null && top != null && right != null && bottom != null)
        NormRect(left, top, right - left, bottom - top) else null
    ForegroundFlyers { model ->
        var opening by remember { mutableStateOf(false) }
        var missing by remember { mutableStateOf<CachedFlyerPlace?>(null) }
        var show by rememberSaveable { mutableStateOf(false) }
        var cachedOnly by rememberSaveable { mutableStateOf(true) }
        var index by rememberSaveable { mutableIntStateOf(0) }
        val scope = flyerScope()
        FilledTonalButton(enabled = !opening, onClick = {
            opening = true
            scope.launch {
                try {
                    val place = withContext(Dispatchers.IO) { model.locate(key, number) }
                    if (place == CachedFlyerPlace.Found) {
                        index = -1
                        cachedOnly = true
                        show = true
                    } else missing = place
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { missing = CachedFlyerPlace.MissingPage }
                finally { opening = false }
            }
        }) { Text(stringResource(R.string.fs_backlink)) }
        missing?.let { place ->
            AlertDialog(onDismissRequest = { missing = null },
                text = { Text(stringResource(if (place == CachedFlyerPlace.MissingFlyer) R.string.fs_flyer_gone else R.string.fs_page_gone)) },
                confirmButton = {
                    if (place == CachedFlyerPlace.MissingPage) TextButton(onClick = {
                        missing = null
                        index = 0
                        cachedOnly = false
                        show = true
                    }) { Text(stringResource(R.string.fs_open)) }
                }, dismissButton = { TextButton(onClick = { missing = null }) { Text(stringResource(R.string.form_back)) } })
        }
        if (show) FlyerViewer(model, key, index, { index = it }, if (cachedOnly) OfferSelection(number, area) else null) {
            show = false
        }
    }
}
