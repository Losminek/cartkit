package cz.cartkit.app.ui.components

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.shared.DeletionUndo

/**
 * A finished deletion that the screen announces (D60). Without a [token] there is only the [message]. Each deletion has
 * its own instance, so a late answer to an older one never touches a newer one. Create it under the [CardStorage] lock.
 * [visit] is the [UndoVisits.current] of the tap that asked for it.
 */
class UndoOffer<out T : Any>(@param:StringRes val message: Int, val token: T?, val visit: Int) {
    private val generation = CardStorage.restoreGeneration
    /** A restored backup can contain the same identities and versions. Call under the [CardStorage] lock. */
    val current get() = generation == CardStorage.restoreGeneration
}

/** A deletion can end after the user has left its screen. Its offer then belongs to a visit that is over. */
internal class UndoVisits {
    @Volatile var current = 0
        private set
    fun leave() { current++ }
}

/** Why an undo changed nothing, or what it could not bring back. */
@StringRes internal fun undoMessage(result: DeletionUndo): Int? = when (result) {
    DeletionUndo.RESTORED -> null
    DeletionUndo.RESTORED_WITHOUT_PHOTO -> R.string.undo_without_photo
    DeletionUndo.CHANGED -> R.string.undo_changed
    DeletionUndo.STORE_GONE -> R.string.undo_store_gone
    DeletionUndo.TEMPLATE_LIMIT -> R.string.undo_template_limit
    DeletionUndo.TERM_LIMIT -> R.string.undo_term_limit
    DeletionUndo.TERM_EXISTS -> R.string.undo_term_exists
}

@Composable
internal fun CartSnackbarHost(host: SnackbarHostState, modifier: Modifier = Modifier) {
    SnackbarHost(host, modifier) { data ->
        val label = data.visuals.actionLabel
        Snackbar(shape = MaterialTheme.shapes.extraSmall, action = if (label == null) null else ({
            TextButton(onClick = data::performAction, shape = MaterialTheme.shapes.extraSmall) {
                Text(label, color = MaterialTheme.colorScheme.inversePrimary, style = MaterialTheme.typography.bodyMedium)
            }
        })) { Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium) }
    }
}

/**
 * Shows [offer] and reports the answer. Leaving the screen gives the offer up, also the one that comes later.
 * Rotation keeps it and shows it again.
 */
@Composable
internal fun <T : Any> UndoEffect(host: SnackbarHostState, offer: UndoOffer<T>?, visits: UndoVisits,
                                     finish: (UndoOffer<T>, Boolean) -> Unit) {
    val message = offer?.let { stringResource(it.message) }.orEmpty()
    val undo = stringResource(R.string.item_undo)
    val latest by rememberUpdatedState(offer)
    val answer by rememberUpdatedState(finish)
    LaunchedEffect(offer) {
        if (offer != null && offer.visit != visits.current) answer(offer, false)
        else if (offer != null) {
            val result = host.showSnackbar(message, undo.takeIf { offer.token != null }, duration = SnackbarDuration.Long)
            answer(offer, result == SnackbarResult.ActionPerformed)
        }
    }
    val activity = LocalActivity.current
    DisposableEffect(activity) {
        onDispose {
            if (activity?.isChangingConfigurations != true) {
                visits.leave()
                latest?.let { answer(it, false) }
            }
        }
    }
}
