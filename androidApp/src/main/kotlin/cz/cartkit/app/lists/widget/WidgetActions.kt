package cz.cartkit.app.lists.widget

import cz.cartkit.shared.ShoppingRepository
import cz.cartkit.shared.model.ListItem
import cz.cartkit.shared.model.ShoppingList
import kotlin.uuid.Uuid

internal const val OPEN_LIST = "cz.cartkit.app.action.OPEN_LIST"

internal fun canonicalId(raw: Any?): Uuid? {
    if (raw !is String || raw.length != 36) return null
    return try { Uuid.parse(raw).takeIf { it.toString() == raw } }
    catch (_: IllegalArgumentException) { null }
}

internal enum class WidgetLink { OPEN, ADD, CHOOSE, MISSING }

internal fun widgetLink(widget: Int, list: Uuid?, link: WidgetLink) =
    "cartkit://widget/$widget/${link.name.lowercase()}/${list ?: ""}"

internal data class ItemTap(val widget: Int, val list: Uuid, val item: Uuid, val checked: Boolean) {
    fun uri() = "cartkit://widget/$widget/check/$list/$item/${if (checked) 1 else 0}"

    companion object {
        fun parse(uri: String?): ItemTap? {
            if (uri == null || uri.length > 128 || !uri.startsWith("cartkit://widget/")) return null
            val parts = uri.removePrefix("cartkit://widget/").split('/')
            if (parts.size != 5 || parts[1] != "check") return null
            val widget = parts[0].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val checked = when (parts[4]) { "0" -> false; "1" -> true; else -> return null }
            val tap = ItemTap(widget, canonicalId(parts[2]) ?: return null, canonicalId(parts[3]) ?: return null, checked)
            return tap.takeIf { it.uri() == uri }
        }
    }
}

/** All inputs refer to the current binding and rows read under the same storage lock. */
internal fun acceptsTap(tap: ItemTap, selected: Uuid?, list: ShoppingList?, item: ListItem?): Boolean =
    selected == tap.list && list != null && list.id == selected && list.deletedAt == null && !list.archived &&
        item != null && item.id == tap.item && item.listId == selected && item.deletedAt == null && item.checked != tap.checked

internal fun applyTap(repo: ShoppingRepository, tap: ItemTap, selected: Uuid?): Boolean {
    if (selected != tap.list || !acceptsTap(tap, selected, repo.shoppingList(tap.list), repo.listItem(tap.item))) return false
    return repo.setItemChecked(tap.list, tap.item, tap.checked)
}
