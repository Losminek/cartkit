package cz.cartkit.shared.ocr

import cz.cartkit.shared.flyer.NormRect
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*
import org.testng.SkipException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import kotlin.test.Test

private val technicalId = Regex("(penny|rossmann|billa)-[0-9]{3}")
private val digitMix = Regex("""(?<![\p{L}\d])[0-9OlI|SB]+[,.][0-9OlI|SB]{2}(?![\p{L}\d])""")
private val centPair = Regex("[0-9]{2}")
private val unitLabel = Regex("""(?:1|100)\s*(?:kg|g|l|ml)""", RegexOption.IGNORE_CASE)
private val amountToken = Regex("""(?<![0-9])([0-9]{1,5})[.,]([0-9]{2}|[-–])(?![0-9])""")
private val inlineUnit = Regex("""\b(?:kg|g|ml|l|ks)\b|/|=""", RegexOption.IGNORE_CASE)
private val digitRun = Regex("[0-9]+")

private fun explicitValues(text: String) = amountToken.findAll(text).map {
    it.groupValues[1].toLong() * 100 + (it.groupValues[2].toIntOrNull() ?: 0)
}

internal data class ReplayWord(val text: String, val line: Int)
private fun JsonObject.string(key: String) = getValue(key).jsonPrimitive.content

/** Evidence for a mismatch. Prices in the manifest are an unordered set of acceptable values. */
internal fun mismatch(lines: List<OcrLine>, words: List<ReplayWord>, prices: Set<Long>, actual: Long?): String {
    if (actual != null && lines.any { price ->
            PriceText.parse(price.text) == actual && lines.any { unit ->
                unitLabel.matches(unit.text.trim()) &&
                    unit.box.top <= price.box.top && price.box.top - (unit.box.top + unit.height) <= price.height &&
                    unit.box.left < price.box.left + price.box.width && price.box.left < unit.box.left + unit.box.width
            }
        }) return "possible-unit-price"

    val candidates = PriceText.candidates(lines, flattened = false).distinct()
    if (candidates.size > 1 && candidates.any { it in prices }) return "multiple-prices"
    for (line in lines) {
        for (match in digitMix.findAll(line.text)) {
            val value = match.value
            val fixed = value.replace('O', '0').replace('I', '1').replace('l', '1')
                .replace('|', '1').replace('S', '5').replace('B', '8')
            if (value != fixed && PriceText.parse(fixed) in prices) return "digit-letter"
        }
    }
    for ((a, b) in words.zipWithNext()) {
        if (a.line == b.line && (a.text.endsWith('.') || a.text.endsWith(',')) &&
            centPair.matches(b.text) && PriceText.parse(a.text + b.text) in prices) return "split-price"
    }
    for (price in prices) {
        val crowns = (price / 100).toString()
        val cents = (price % 100).toString().padStart(2, '0')
        if (lines.any {
                val text = it.text.trim()
                text == crowns + "\"" || text == crowns + "°" ||
                    text == crowns + "*" || PriceText.normalizeDigits(text) == crowns + cents
            }) return "possible-raised-cents"
    }
    if (actual == null && candidates.singleOrNull() in prices &&
        candidates.singleOrNull() !in PriceText.candidates(lines, flattened = false,
            minHeight = (lines.maxOfOrNull { it.height } ?: 0.0) * .5)) return "height-filter"

    if (actual != null && lines.any { inlineUnit.containsMatchIn(it.text) && actual in explicitValues(it.text) })
        return "possible-unit-price"
    if (actual != null && lines.any { actual in explicitValues(it.text) }) return "other-explicit-amount"
    if (lines.any { explicitValues(it.text).any(prices::contains) }) return "expected-in-line"

    // Keep diagnostics independent of the suggestion. These comparisons use the manifest only here.
    val tokens = words.map { PriceText.normalizeDigits(it.text) }
    val runs = tokens.flatMap { digitRun.findAll(it).map(MatchResult::value).toList() }.toSet()
    if (prices.any { it.toString() in runs && it >= 100 }) return "merged-digits"
    val medianHeight = lines.map { it.height }.sorted().let { it.getOrNull(it.size / 2) ?: 0.0 }
    val fragments = lines.filter { it.height >= medianHeight && it.text.length <= 16 }.flatMap { line ->
        // A numeric fragment on a short label, optionally surrounded by OCR punctuation.
        val trimmed = line.text.trim { !it.isLetterOrDigit() && it !in "%/=" }
        listOfNotNull(trimmed.takeIf { digitRun.matches(it) })
    }.toSet()
    val whole = prices.filter { (it / 100).toString() in fragments }
    if (whole.any { it % 100 == 0L }) return "whole-without-marker"
    if (whole.isNotEmpty()) return "crowns-without-cents"
    if (words.isNotEmpty() && prices.none { price -> runs.any { (price / 100).toString() in it } }) {
        return if (prices.any { it % 100 != 0L && (it % 100).toString().padStart(2, '0') in fragments })
            "cents-without-crowns" else "no-crown-digits"
    }
    if (words.isEmpty() && lines.isEmpty()) return "empty-ocr"
    return "unclassified"
}

private fun readLines(row: JsonObject): List<OcrLine> = row.getValue("lines").jsonArray.also {
    require(it.size <= 64)
}.map {
    val line = it.jsonObject
    val coords = line.getValue("box").jsonArray.map { n -> n.jsonPrimitive.double }
    require(coords.size == 4 && coords.all { n -> n in 0.0..1.0 })
    val (left, top, width, height) = coords
    val text = line.string("text")
    val confidence = line.getValue("confidence").jsonPrimitive.int
    require(text.length <= 200 && confidence in 0..100)
    OcrLine(text, NormRect(left, top, width, height), confidence, height)
}

private fun readWords(row: JsonObject): List<ReplayWord> {
    val width = row.getValue("width").jsonPrimitive.int
    val height = row.getValue("height").jsonPrimitive.int
    require(width > 0 && height > 0 && width.toLong() * height <= 4_000_000L)
    row.getValue("inverted").jsonPrimitive.boolean
    fun checkBox(token: JsonObject) {
        val edges = token.getValue("box").jsonArray.map { it.jsonPrimitive.int }
        require(edges.size == 4)
        val (left, top, right, bottom) = edges
        require(left in 0..width && right in left..width && top in 0..height && bottom in top..height)
    }
    var symbolCount = 0
    return row.getValue("words").jsonArray.also { require(it.size <= 1024) }.map {
        val word = it.jsonObject
        checkBox(word)
        val text = word.string("text")
        val line = word.getValue("line").jsonPrimitive.int
        require(text.length <= 512 && line >= 0 && word.getValue("lineHeight").jsonPrimitive.int in 0..height)
        require(word.getValue("confidence").jsonPrimitive.double in 0.0..100.0)
        for (symbol in word.getValue("symbols").jsonArray) {
            require(++symbolCount <= 4096 && symbol.jsonObject.string("text").length <= 32)
            checkBox(symbol.jsonObject)
        }
        ReplayWord(text, line)
    }
}

private fun replayWords(row: JsonObject): List<ReplayWord> {
    val words = readWords(row)
    val region = row["priceRegion"]?.jsonObject ?: return words
    val edges = region.getValue("box").jsonArray.map { it.jsonPrimitive.int }
    require(edges.size == 4)
    val (left, top, right, bottom) = edges
    require(left >= 0 && top >= 0 && right > left && bottom > top &&
        right <= row.getValue("width").jsonPrimitive.int && bottom <= row.getValue("height").jsonPrimitive.int)
    val detail = readWords(region)
    // Keep word pairs from different passes on distinct line IDs for split-price diagnostics.
    return if (region.getValue("used").jsonPrimitive.boolean) words + detail.map { it.copy(line = it.line.inv()) }
        else words
}

private const val REGULAR_SELECTED = "regular-price-selected"

private data class Verdict(val status: String, val category: String)

private fun verdict(prices: Set<Long>, labelledRegular: Set<Long>, actual: Long?, reason: () -> String): Verdict {
    val status = when (actual) {
        null -> "empty"
        in prices -> "correct"
        else -> "wrong"
    }
    val category = when {
        actual != null && (actual in labelledRegular || prices.any { it < actual }) -> REGULAR_SELECTED
        status == "correct" -> "-"
        else -> reason()
    }
    return Verdict(status, category)
}

private class Rates(private val parser: String) {
    private val counts = linkedMapOf("correct" to 0, "wrong" to 0, "empty" to 0)
    private val categories = sortedMapOf(REGULAR_SELECTED to 0)
    private var correctRegular = 0

    fun record(verdict: Verdict) {
        val (status, category) = verdict
        counts[status] = counts.getValue(status) + 1
        if (category != "-") categories[category] = categories.getOrDefault(category, 0) + 1
        if (status == "correct" && category == REGULAR_SELECTED) correctRegular++
    }

    fun tableRow(variant: String, split: String, timing: String) =
        listOf(variant, split, parser, counts.getValue("correct"), counts.getValue("wrong"),
            counts.getValue("empty"), timing).joinToString("\t")

    fun summary(): List<String> {
        val total = counts.values.sum()
        return counts.map { (status, n) ->
            String.format(Locale.ROOT, "%s\t%s\t%d/%d\t%.1f%%", parser, status, n, total, 100.0 * n / total)
        } + categories.map { (category, n) -> "$parser\t$category\t$n" } +
            "$parser\tcorrect-$REGULAR_SELECTED\t$correctRegular"
    }
}

private fun sampleFile(root: Path, name: String, limit: Long): Path {
    val path = root.resolve(name).toRealPath()
    require(path.parent == root && Files.isRegularFile(path) && Files.size(path) in 1..limit)
    return path
}

private const val TABLE_HEADER = "variant\tsplit\tparser\tcorrect\twrong\tempty\tmedian_ms\tp95_ms"
private val dumpFileName = Regex("""dump-([a-z0-9]+(?:-[a-z0-9]+)*)\.json""")

private class ReplayGroup {
    val raw = Rates("PriceText")
    val ui = Rates("OcrSuggestion")
    private val times = mutableListOf<Long?>()

    fun record(parsed: Verdict, suggested: Verdict, millis: Long?) {
        raw.record(parsed)
        ui.record(suggested)
        times += millis
    }

    fun table(variant: String, split: String): List<String> {
        val sorted = times.filterNotNull().sorted()
        val timing = if (sorted.isEmpty() || sorted.size != times.size) "NA\tNA" else {
            val n = sorted.size
            val median = sorted[(n - 1) / 2] / 2.0 + sorted[n / 2] / 2.0
            "$median\t${sorted[(95 * n + 99) / 100 - 1]}"
        }
        return listOf(ui.tableRow(variant, split, timing), raw.tableRow(variant, split, timing))
    }
}

private data class Truth(val prices: Set<Long>, val split: String)

private fun split(sample: JsonObject): String = when (sample["image"]?.jsonPrimitive?.content
    ?.substringAfterLast('/')?.substringBeforeLast('.')) {
    "p11", "r13", "r14", "b13" -> "dev"
    "p13", "p15", "r15", "b18" -> "control"
    else -> "other"
}

@OptIn(ExperimentalSerializationApi::class)
internal fun replay(root: Path, dumpName: String = "dump-pre-sparse.json"): List<String> {
    val variant = requireNotNull(dumpFileName.matchEntire(dumpName)).groupValues[1]
    val truth = mutableMapOf<String, Truth>()
    val manifest = Json.parseToJsonElement(Files.readString(sampleFile(root, "manifest.json", 8L * 1024 * 1024))).jsonArray
    require(manifest.size in 1..200)
    for (entry in manifest) {
        val sample = entry.jsonObject
        val id = sample.string("id")
        require(technicalId.matches(id))
        val prices = sample.getValue("prices").jsonArray.map { it.jsonPrimitive.long }.toSet()
        require(prices.isNotEmpty() && prices.all { it in 0..9_999_999 } && truth.put(id, Truth(prices, split(sample))) == null)
    }
    val total = ReplayGroup()
    val splits = linkedMapOf("dev" to ReplayGroup(), "control" to ReplayGroup())
    val report = mutableListOf("id\tparser\tstatus\tcategory")
    Files.newInputStream(sampleFile(root, dumpName, 16L * 1024 * 1024)).buffered().use { input ->
        for (row in Json.decodeToSequence<JsonObject>(input, DecodeSequenceMode.ARRAY_WRAPPED)) {
            val id = row.string("id")
            val (prices, split) = requireNotNull(truth.remove(id))
            val millis = row["millis"]?.jsonPrimitive?.long?.also { require(it >= 0) }
            val failure = row["failure"]?.jsonPrimitive?.content
            val lines = if (failure == null) readLines(row) else emptyList()
            val words = if (failure == null) replayWords(row) else emptyList()
            if (failure != null) require(failure in OcrFailure.entries.map { it.name } &&
                "lines" !in row && "words" !in row && "priceRegion" !in row)
            fun reason(actual: Long?) = if (failure != null) "ocr-$failure" else mismatch(lines, words, prices, actual)
            val parsed = PriceText.parse(lines)
            val suggested = OcrSuggestion.from(OcrResult(lines, 0)).priceMinor
            val labelledRegular = lines.mapNotNull { OcrSuggestion.regularPriceMinor(flyerText(it.text)) }.toSet()
            val price = verdict(prices, labelledRegular, parsed) { reason(parsed) }
            val suggestion = verdict(prices, labelledRegular, suggested) { reason(suggested) }
            total.record(price, suggestion, millis)
            splits.getOrPut(split, ::ReplayGroup).record(price, suggestion, millis)
            report += "$id\tPriceText\t${price.status}\t${price.category}"
            report += "$id\tOcrSuggestion\t${suggestion.status}\t${suggestion.category}"
        }
    }
    require(truth.isEmpty())
    return report + total.raw.summary() + total.ui.summary() + TABLE_HEADER +
        splits.flatMap { (split, group) -> group.table(variant, split) } + total.table(variant, "all")
}

class OcrReplayTest {
    @Test fun replaySample() {
        val arg = System.getenv("CARTKIT_OCR_SAMPLE") ?: throw SkipException("External OCR sample required")
        try {
            val root = Path.of(arg)
            require(root.isAbsolute)
            val sample = root.toRealPath()
            val repo = generateSequence(Path.of("").toRealPath()) { it.parent }
                .first { Files.exists(it.resolve("settings.gradle.kts")) }
            require(!sample.startsWith(repo))
            val selected = System.getenv("CARTKIT_OCR_DUMP")
            val dumps = if (selected == null) {
                Files.newDirectoryStream(sample, "dump-*.json").use { entries ->
                    entries.map { it.fileName.toString() }.sorted()
                }
            } else {
                val path = sample.resolve(selected).toRealPath()
                require(path.parent == sample)
                listOf(path.fileName.toString())
            }
            require(dumps.isNotEmpty())
            println(TABLE_HEADER)
            for (name in dumps) {
                val report = replay(sample, name)
                val tmp = Files.createTempFile(sample, "replay-", ".tmp")
                try {
                    Files.write(tmp, report)
                    val output = "replay-" + name.removePrefix("dump-").removeSuffix(".json") + ".tsv"
                    Files.move(tmp, sample.resolve(output),
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally {
                    Files.deleteIfExists(tmp)
                }
                report.dropWhile { it != TABLE_HEADER }.drop(1).forEach(::println)
            }
        } catch (_: Exception) {
            // JSON exceptions may quote raw OCR text, including product names.
            throw AssertionError("Invalid or incomplete external OCR sample, or replay I/O error")
        }
    }
}
