package cz.cartkit.shared.update

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val UPDATE_MAX_BYTES = 16 * 1024
private const val DAY_MS = 86_400_000L
private val versionPattern = Regex("""(0|[1-9][0-9]{0,4})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)""")
private val digestPattern = Regex("(?:[0-9a-fA-F]{64}|(?:[0-9a-fA-F]{2}:){31}[0-9a-fA-F]{2})")
private val datePattern = Regex("""[0-9]{4}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])""")

data class UpdateInfo(
    val versionName: String,
    val versionCode: Int,
    val minSdk: Int,
    val pageUrl: String?,
    val apkUrl: String?,
    val certSha256: String,
    val released: String?,
    val sha256: String?,
    val notes: Map<String, String>,
)

fun isUpdateCheckDue(lastAttempt: Long?, now: Long): Boolean =
    lastAttempt == null || now < lastAttempt || now - lastAttempt >= DAY_MS

private fun digest(value: String): String? =
    value.takeIf(digestPattern::matches)?.replace(":", "")?.lowercase()

fun updateStatus(info: UpdateInfo, currentCode: Int, sdk: Int, dismissed: Int?, signers: List<String>): Boolean =
    info.versionCode > currentCode && info.minSdk <= sdk && info.versionCode != dismissed &&
        signers.singleOrNull()?.let(::digest)?.let { it == digest(info.certSha256) } == true

private fun JsonElement.stringValue(): String {
    require(this is JsonPrimitive && isString)
    return content
}

private fun JsonObject.int(key: String): Int {
    val value = this[key]
    require(value is JsonPrimitive && !value.isString)
    return requireNotNull(value.content.toIntOrNull())
}

private fun note(text: String): String {
    var count = 0
    var cut = 0
    var index = 0
    while (index < text.length) {
        val c = text[index++]
        require(!c.isISOControl() && c !in '\u202a'..'\u202e' && c !in '\u2066'..'\u2069' &&
            c != '\u061c' && c != '\u200e' && c != '\u200f')
        if (c.isHighSurrogate()) {
            require(text.getOrNull(index)?.isLowSurrogate() == true)
            index++
        } else require(!c.isLowSurrogate())
        if (++count == 499) cut = index
    }
    return if (count > 500) text.substring(0, cut) + "…" else text
}

fun parseUpdate(bytes: ByteArray, urls: UpdateUrls): UpdateInfo? {
    if (bytes.size > UPDATE_MAX_BYTES) return null
    val text = try { bytes.decodeToString(throwOnInvalidSequence = true) }
    catch (_: CharacterCodingException) { return null }
    return try {
        val root = ManifestJson(text).root()
        require(root.int("schema") == 1)
        val name = requireNotNull(root["versionName"]).stringValue()
        val (major, minor, patch) = requireNotNull(versionPattern.matchEntire(name)).destructured
        val code = root.int("versionCode")
        require(major.toInt() <= 20_000 && code > 0 && code == major.toInt() * 10_000 + minor.toInt() * 100 + patch.toInt())
        val sdk = root.int("minSdk")
        require(sdk in 1..1000)
        val page = root["pageUrl"]?.stringValue()
        val apk = root["apkUrl"]?.stringValue()
        require(page != null || apk != null)
        require(page == null || urls.allowsPage(page))
        require(apk == null || urls.allowsApk(apk))
        val cert = requireNotNull(digest(requireNotNull(root["certSha256"]).stringValue()))
        val sha = root["sha256"]?.let { requireNotNull(digest(it.stringValue())) }
        val released = root["released"]?.stringValue()?.also { require(datePattern.matches(it)) }
        val notes = root["notes"]?.let { fields ->
            require(fields is JsonObject)
            fields.mapValues { (language, value) ->
                require(language == "cs" || language == "en")
                note(value.stringValue())
            }
        }.orEmpty()
        UpdateInfo(name, code, sdk, page, apk, cert, released, sha, notes)
    } catch (_: IllegalArgumentException) {
        null
    }
}
