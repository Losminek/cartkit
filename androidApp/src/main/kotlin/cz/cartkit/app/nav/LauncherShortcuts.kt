package cz.cartkit.app.nav

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat as Shortcuts
import androidx.core.graphics.drawable.IconCompat
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.shared.card.StoreCard
import kotlin.uuid.Uuid

internal class CardLaunch(card: Uuid? = null) {
    val activity = MainActivity::class.java
    val action = if (card == null) OPEN_QUICK_CARD else OPEN_CARD
    val flags = Intent.FLAG_ACTIVITY_NEW_TASK
    val extras = if (card == null) emptyMap() else mapOf(CARD_ID to card.toString())

    fun intent(context: Context) = Intent(context, activity).setAction(action).addFlags(flags).also {
        for ((key, value) in extras) it.putExtra(key, value)
    }
}

private fun CardShortcut.info(context: Context, rank: Int? = null): ShortcutInfoCompat =
    ShortcutInfoCompat.Builder(context, id)
        .setActivity(ComponentName(context, MainActivity::class.java))
        .setIntent(CardLaunch(cardId).intent(context))
        .setShortLabel(shortLabel).setLongLabel(longLabel)
        .setIcon(IconCompat.createWithResource(context, R.drawable.ic_cards))
        .apply { if (rank != null) setRank(rank) }
        .build()

private inline fun <T> launcherCall(fallback: T, call: () -> T): T = try {
    call()
} catch (_: IllegalStateException) {
    fallback
} catch (_: IllegalArgumentException) {
    fallback
}

internal fun canPinCard(context: Context) = launcherCall(false) { Shortcuts.isRequestPinShortcutSupported(context) }

// Older backups can contain a blank store name. Android requires a nonempty shortcut label.
private fun StoreCard.withLauncherName(context: Context) = if (store.name.isBlank())
    copy(store = store.copy(name = context.getString(R.string.m6_tile))) else this

internal fun requestPin(context: Context, row: StoreCard) = launcherCall(false) {
    Shortcuts.requestPinShortcut(context, row.withLauncherName(context).shortcut().info(context), null)
}

internal fun syncLauncher(context: Context, active: List<StoreCard>) = launcherCall(Unit) {
    val installed = Shortcuts.getShortcuts(context, Shortcuts.FLAG_MATCH_DYNAMIC or Shortcuts.FLAG_MATCH_PINNED)
    val other = installed.filter { it.isDynamic && !(it.id.startsWith("card/") && canonicalId(it.id.substringAfter('/')) != null) }
        .distinctBy { it.id }
    val api = object : CardShortcutApi {
        override fun read() = installed.map { info ->
            PinnedShortcut(info.id, info.shortLabel.toString(), info.longLabel.toString(), info.isPinned,
                info.isEnabled, if (info.isDynamic) info.rank else null)
        }
        override fun disable(ids: List<String>) =
            Shortcuts.disableShortcuts(context, ids, context.getString(R.string.m6_card_deleted))
        override fun enable(cards: List<CardShortcut>) =
            Shortcuts.enableShortcuts(context, cards.map { it.info(context) })
        override fun replace(cards: List<CardShortcut>) =
            Shortcuts.setDynamicShortcuts(context, cards.mapIndexed { rank, card -> card.info(context, rank) } + other)
        override fun update(cards: List<CardShortcut>) =
            Shortcuts.updateShortcuts(context, cards.map { it.info(context) })
    }
    // The launcher counts our two manifest shortcuts towards its per-activity limit.
    syncCardShortcuts(active.map { it.withLauncherName(context) }, api,
        Shortcuts.getMaxShortcutCountPerActivity(context) - 2 - other.size)
}
