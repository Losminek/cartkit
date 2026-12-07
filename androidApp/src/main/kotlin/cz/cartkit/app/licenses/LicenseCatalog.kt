package cz.cartkit.app.licenses

import cz.cartkit.app.R
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

internal data class LicenseEntry(val file: String) {
    private val stem = file.removeSuffix(".txt")
    val component = stem.substringBefore('-')
    val license = stem.substringAfter('-', "")
}

private val listMarker = Regex("""(?:[-*•]|[0-9]+[.)]|\([0-9]+\))(?:\s.*)?""")

internal fun licenseParagraphs(text: String): List<String> = buildList {
    val lines = mutableListOf<String>()
    fun finishParagraph() {
        if (lines.isEmpty()) return
        // A block of short names (including initials and names like "Willem van Schaik").
        val contributorList = lines.all { line ->
            line.length <= 40 && line.first().isUpperCase() && line.substringAfterLast(' ').first().isUpperCase()
        }
        add(buildString {
            for (line in lines) {
                if (isNotEmpty()) append(if (contributorList || listMarker.matches(line)) '\n' else ' ')
                append(line)
            }
        })
        lines.clear()
    }
    for (line in text.lineSequence()) {
        if (line.isBlank()) finishParagraph() else lines.add(line.trim())
    }
    finishParagraph()
}

internal sealed interface LicenseResult<out T> {
    data class Loaded<T>(val value: T) : LicenseResult<T>
    data class Error(val messageId: Int) : LicenseResult<Nothing>
}

internal class LicenseCatalog(
    private val fileNames: () -> Array<out String>,
    private val open: (String) -> InputStream,
) {
    fun entries(): LicenseResult<List<LicenseEntry>> = try {
        LicenseResult.Loaded(fileNames().filter { it.endsWith(".txt") }
            .sortedWith(String.CASE_INSENSITIVE_ORDER).map(::LicenseEntry))
    } catch (_: IOException) {
        LicenseResult.Error(R.string.licenses_read_error)
    }

    fun read(entry: LicenseEntry): LicenseResult<String> {
        try {
            open(entry.file).use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                while (true) {
                    val remaining = MAX_BYTES - bytes.size()
                    val count = input.read(buffer, 0, minOf(buffer.size, remaining + 1))
                    if (count < 0) return LicenseResult.Loaded(bytes.toString(Charsets.UTF_8.name()))
                    if (count > remaining) return LicenseResult.Error(R.string.licenses_too_large)
                    bytes.write(buffer, 0, count)
                }
            }
        } catch (_: IOException) {
            return LicenseResult.Error(R.string.licenses_read_error)
        }
    }

    private companion object {
        const val MAX_BYTES = 256 * 1024
    }
}
