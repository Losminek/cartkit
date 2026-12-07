package cz.cartkit.shared.list

import cz.cartkit.shared.FieldLimits
import cz.cartkit.shared.model.ListItem

object ShareLimits {
    const val TEXT = 65_536
    const val TEXT_ITEMS = 500
    const val QR_BYTES = 1_200
    const val QR_CHARS = 4_096
    const val QR_ITEMS = 200
    const val QR_DEPTH = 4
}

data class SharedItem(val text: String, val quantity: String? = null, val unit: String? = null,
                      val checked: Boolean = false)

data class ListPreview(val name: String?, val items: List<SharedItem>, val skipped: Int = 0)

sealed interface ItemInput {
    data class Ready(val item: SharedItem) : ItemInput
    data object MissingName : ItemInput
    data object TooLong : ItemInput
}

private val lines = Regex("""\r\n|[\n\r\u2028\u2029]""")
private val controls = Regex("""[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]""")
private val spaces = Regex("""[\s\p{Z}]+""")
private fun cleanLine(line: String) = line.replace('\t', ' ').replace(controls, "").replace(spaces, " ").trim()
internal fun cleanValue(value: String) = cleanLine(value.replace(lines, " "))

private val aliases = mapOf("ks" to "ks", "kus" to "ks", "kusy" to "ks", "kusů" to "ks",
    "bal" to "bal", "bal." to "bal", "balení" to "bal", "g" to "g", "dkg" to "dkg", "dag" to "dkg",
    "kg" to "kg", "ml" to "ml", "dl" to "dl", "l" to "l")
private const val number = """([0-9]+(?:[.,][0-9]+)?)"""
val quantityUnits: List<String> = aliases.values.distinct()
private val amountInput = Regex(number)
fun canonicalQuantity(input: String): String? = input.takeIf(amountInput::matches)?.let(::quantity)
private val canonicalNumber = Regex("""[0-9]{1,4}(?:\.[0-9]{1,3})?""")
private val unitPattern = aliases.keys.joinToString("|") { Regex.escape(it) }
private val prefix = Regex("^" + number + " *(x|×|" + unitPattern + ")(?: (.+))?$", RegexOption.IGNORE_CASE)
private val suffix = Regex("^(.+) " + number + "(?: *(x|×)| (ks|kus|kusy|kusů|bal|bal\\.|balení))$", RegexOption.IGNORE_CASE)

private fun quantity(raw: String): String? {
    val parts = raw.replace(',', '.').split('.')
    val fraction = parts.getOrElse(1) { "" }
    if (fraction.length > 3) return null
    val whole = parts.first().trimStart('0').ifEmpty { "0" }
    if (whole.length > 4) return null
    val tail = fraction.trimEnd('0')
    if ((whole == "0" && tail.isEmpty()) || (whole == "9999" && tail.isNotEmpty())) return null
    return if (tail.isEmpty()) whole else "$whole.$tail"
}

internal fun validAmount(q: String?, u: String?): Boolean {
    if (q == null) return u == null
    return canonicalNumber.matches(q) && quantity(q) == q &&
        (u == null || aliases[u] == u)
}

fun parseItem(input: String): ItemInput {
    val line = cleanValue(input)
    val start = prefix.matchEntire(line)
    val end = if (start == null) suffix.matchEntire(line) else null
    val amount = when {
        start != null -> quantity(start.groupValues[1])
        end != null -> quantity(end.groupValues[2])
        else -> null
    }
    val item = when {
        amount == null -> SharedItem(line)
        start != null -> SharedItem(start.groupValues[3], amount, aliases[start.groupValues[2].lowercase()])
        end != null -> SharedItem(end.groupValues[1], amount, aliases[end.groupValues[4].lowercase()])
        else -> error("Unmatched quantity")
    }
    return when {
        item.text.isEmpty() -> ItemInput.MissingName
        !FieldLimits.itemText(item.text) -> ItemInput.TooLong
        else -> ItemInput.Ready(item)
    }
}

sealed interface TextExport {
    data object TooMany : TextExport
    data object TooLong : TextExport
    data object Empty : TextExport
    data class Ready(val text: String) : TextExport
}

fun exportText(name: String, rows: List<ListItem>, decimalComma: Boolean): TextExport {
    if (rows.count { it.deletedAt == null } > ShareLimits.TEXT_ITEMS) return TextExport.TooMany
    val ordered = detailOrder(rows)
    if (ordered.isEmpty()) return TextExport.Empty
    val title = cleanValue(name)
    // The text receiver counts a title starting with a bullet as another item.
    if (ordered.size == ShareLimits.TEXT_ITEMS && bullet.containsMatchIn(title)) return TextExport.TooMany
    return TextExport.Ready(buildString {
        append(title)
        for (row in ordered) {
            append(if (row.checked) "\n- [x] " else "\n- [ ] ")
            row.quantity?.let {
                append(if (decimalComma) it.replace('.', ',') else it)
                append(row.unit?.let { unit -> " $unit " } ?: "× ")
            }
            append(cleanValue(row.text))
            if (length > ShareLimits.TEXT) return TextExport.TooLong
        }
    })
}

sealed interface TextImport {
    data object Empty : TextImport
    data object TooLong : TextImport
    data object TooMany : TextImport
    data class Ready(val preview: ListPreview) : TextImport
}

private val bullet = Regex("""^(?:- \[([ xX])\]|[-*•–]|\d+[.)])(?: |$)""")

fun importText(input: String): TextImport {
    if (input.length > ShareLimits.TEXT) return TextImport.TooLong
    val content = lines.splitToSequence(input).map(::cleanLine).filter { it.isNotEmpty() }.toList()
    val first = content.firstOrNull() ?: return TextImport.Empty
    val hasTitle = !bullet.containsMatchIn(first) && content.drop(1).any(bullet::containsMatchIn)
    var skipped = 0
    val title = first.takeIf { hasTitle && it.length <= FieldLimits.NAME }
    if (hasTitle && title == null) skipped++
    val items = mutableListOf<SharedItem>()
    val entries = if (hasTitle) content.drop(1) else content
    if (entries.size > ShareLimits.TEXT_ITEMS) return TextImport.TooMany
    for (line in entries) {
        val marker = bullet.find(line)
        val parsed = parseItem(line.substring(marker?.range?.last?.plus(1) ?: 0))
        if (parsed is ItemInput.Ready) {
            items += parsed.item.copy(checked = marker?.groupValues?.get(1).equals("x", ignoreCase = true))
        } else skipped++
    }
    return if (items.isEmpty()) TextImport.Empty else TextImport.Ready(ListPreview(title, items, skipped))
}
