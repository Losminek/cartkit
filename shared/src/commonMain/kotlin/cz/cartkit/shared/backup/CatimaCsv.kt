package cz.cartkit.shared.backup

internal val cardColumns = listOf("_id", "store", "note", "validfrom", "expiry", "balance",
    "balancetype", "cardid", "barcodeid", "barcodetype", "barcodeencoding", "headercolor", "starstatus", "lastused", "archive")

/** A physical newline inside quotes is data. Only an entirely empty record divides sections. */
internal fun csvSections(input: String): List<List<List<String>>> {
    val text = input.removePrefix("\uFEFF")
    val sections = mutableListOf<List<List<String>>>()
    var section = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val field = StringBuilder()
    var quoted = false
    var closed = false
    var started = false
    var index = 0
    fun finishField() {
        verify(row.size < 256, ImportIssue.LIMIT)
        row.add(field.toString())
        field.clear()
        closed = false
    }
    fun finishRow() {
        if (started) {
            finishField()
            verify(section.size <= ImportLimits.ENTITIES, ImportIssue.LIMIT)
            section.add(row)
        } else if (section.isNotEmpty()) {
            verify(sections.size < 4)
            sections.add(section)
            section = mutableListOf()
        }
        row = mutableListOf()
        started = false
    }
    while (index < text.length) {
        val c = text[index++]
        if (quoted) {
            if (c != '"') field.append(c)
            else if (text.getOrNull(index) == '"') { field.append('"'); index++ }
            else { quoted = false; closed = true }
            continue
        }
        when (c) {
            '\r', '\n' -> {
                if (c == '\r' && text.getOrNull(index) == '\n') index++
                finishRow()
            }
            ',' -> { started = true; finishField() }
            '"' -> { verify(!closed && field.isEmpty()); quoted = true; started = true }
            else -> { verify(!closed); field.append(c); started = true }
        }
    }
    verify(!quoted)
    if (started) finishRow()
    if (section.isNotEmpty()) sections.add(section)
    verify(sections.firstOrNull() == listOf(listOf("2")), ImportIssue.VERSION)
    verify(sections.size == 4 && sections[1].first().contains("_id") && sections[3].first().containsAll(listOf("cardId", "groupId")))
    return sections
}

internal fun csvRow(fields: List<String>): String = fields.joinToString(",") {
    if (it.any { c -> c == '"' || c == ',' || c == '\r' || c == '\n' }) "\"" + it.replace("\"", "\"\"") + "\"" else it
} + "\r\n"
