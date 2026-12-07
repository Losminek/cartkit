package cz.cartkit.app.nav

import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.shared.card.StoreCard
import kotlin.uuid.Uuid

internal data class CardShortcut(val cardId: Uuid, val shortLabel: String, val longLabel: String) {
    val id get() = "card/$cardId"
}

internal fun StoreCard.shortcut(): CardShortcut {
    val name = store.name.trim()
    // Avoid splitting the UTF-16 surrogate pair of the last visible character.
    fun label(limit: Int) = name.take(limit).dropLastWhile { it.isHighSurrogate() }
    return CardShortcut(card.id, label(10), label(25))
}

internal data class PinnedShortcut(
    val id: String, val shortLabel: String, val longLabel: String,
    val pinned: Boolean, val enabled: Boolean, val dynamicRank: Int?,
)

internal data class ShortcutPlan(
    val dynamic: List<CardShortcut>?, // null = unchanged, empty = remove all dynamic cards
    val disable: List<String>, val enable: List<CardShortcut>, val rename: List<CardShortcut>,
)

internal fun planCardShortcuts(active: List<StoreCard>, pinned: List<PinnedShortcut>, limit: Int = 3): ShortcutPlan {
    val rows = active.filter { it.card.deletedAt == null && it.store.deletedAt == null }
    val byId = rows.associate { it.card.id to it.shortcut() }
    val dynamic = rows.map { it.card }.filter { it.lastUsedAt != null }.sortedWith(recentCardOrder)
        .take(limit.coerceIn(0, 3)).map { byId.getValue(it.id) }
    val known = pinned.filter { it.id.startsWith("card/") && canonicalId(it.id.substringAfter('/')) != null }
        .distinctBy { it.id }
    val current = known.filter { it.dynamicRank != null }.sortedBy { it.dynamicRank }
    fun matches(old: PinnedShortcut, desired: CardShortcut) =
        old.id == desired.id && old.shortLabel == desired.shortLabel && old.longLabel == desired.longLabel
    val replace = dynamic.takeUnless {
        current.size == dynamic.size && current.indices.all { i -> matches(current[i], dynamic[i]) }
    }
    val disable = mutableListOf<String>()
    val enable = mutableListOf<CardShortcut>()
    val rename = mutableListOf<CardShortcut>()
    for (old in known.filter { it.pinned }) {
        val desired = byId[canonicalId(old.id.substringAfter('/'))]
        if (desired == null) {
            if (old.enabled) disable += old.id
        } else {
            if (!old.enabled) enable += desired
            if (!matches(old, desired) && replace?.contains(desired) != true) rename += desired
        }
    }
    return ShortcutPlan(replace, disable, enable, rename)
}

internal interface CardShortcutApi {
    fun read(): List<PinnedShortcut>
    fun disable(ids: List<String>)
    fun enable(cards: List<CardShortcut>)
    fun replace(cards: List<CardShortcut>): Boolean
    fun update(cards: List<CardShortcut>): Boolean
}

internal fun syncCardShortcuts(active: List<StoreCard>, api: CardShortcutApi, limit: Int = 3) {
    val plan = planCardShortcuts(active, api.read(), limit)
    if (plan.disable.isNotEmpty()) api.disable(plan.disable)
    if (plan.enable.isNotEmpty()) api.enable(plan.enable)
    if (plan.dynamic != null && !api.replace(plan.dynamic)) return
    if (plan.rename.isNotEmpty()) api.update(plan.rename)
}
