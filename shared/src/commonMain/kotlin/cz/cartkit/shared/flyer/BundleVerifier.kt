@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import kotlinx.serialization.json.*
import kotlin.time.Instant

private val utc = Regex("""[0-9]{4}-[0-9]{2}-[0-9]{2}T(?:[01][0-9]|2[0-3]):[0-5][0-9]:[0-5][0-9](?:\.[0-9]+)?Z""")
internal fun issuedInstant(text: String): Instant {
    need(utc.matches(text), BundleError.SCHEMA)
    return try { Instant.parse(text) } catch (_: IllegalArgumentException) { throw BundleException(BundleError.SCHEMA) }
}

internal data class DeclaredFile(val path: String, val size: Long, val hash: String)
internal data class VerifiedHeader(val release: ReleaseBoundary, val entries: List<DeclaredFile>, val schema: Int,
                                   val apk: Boolean, val minAppVersionCode: Long?) {
    fun plan(apkSequence: Long, accepted: ReleaseBoundary, active: ReleaseBoundary): ManifestPlan {
        need(release.sequence > apkSequence && release.sequence >= accepted.sequence, BundleError.OLDER)
        if (release.sequence == accepted.sequence) {
            need(release.manifestSha256 == accepted.manifestSha256, BundleError.EQUIVOCATION)
            if (active == release) return ManifestPlan.Current
        }
        return ManifestPlan.NeedFiles(files())
    }

    fun files(): List<BundleFile> {
        val budget = BundleBudget()
        val paths = mutableSetOf<String>()
        val files = entries.map { (path, size, hash) ->
            checkPath(path, if (apk) 1 else schema)
            need(paths.add(path), BundleError.PATH)
            budget.add(path, size)
            need(digestPattern.matches(hash), BundleError.SCHEMA)
            BundleFile(path, size.toInt(), hash)
        }
        need("chains.json" in paths, BundleError.COMPLETENESS)
        return files
    }
}

const val SUPPORTED_RECIPE_SCHEMA = 2
// Version 1.0.2 with the major * 10_000 + minor * 100 + patch encoding of the Android build.
const val SCHEMA_2_MIN_APP = 1 * 10_000 + 2

class BundleVerifier(
    internal val crypto: RecipeCrypto, private val appVersionCode: Int, private val supportedSchema: Int,
    publicKeys: List<ByteArray>, revokedIds: Set<String> = emptySet()
) {
    private val keys = publicKeys.take(TRUSTED_KEYS + 1).map { if (it.size == PUBLIC_KEY_BYTES) it.copyOf() else byteArrayOf() }
    private val revoked = revokedIds.toSet()

    /** Kroky 1–7 s již načtenou hranicí, bez přístupu k úložišti nebo ke zdroji souborů. */
    fun inspect(envelope: Envelope, apkSequence: Long, accepted: ReleaseBoundary, active: ReleaseBoundary): BundleResult<ManifestPlan> =
        checked { header(envelope.snapshot()).plan(apkSequence, accepted, active) }

    private fun signingKey(envelope: Envelope): String {
        need(envelope.signature.size == SIGNATURE_BYTES, BundleError.LIMIT)
        need(keys.isNotEmpty() && keys.size <= TRUSTED_KEYS && keys.all { it.size == PUBLIC_KEY_BYTES }, BundleError.CONFIGURATION)
        val byId = keys.associateBy { crypto.keyId(it) }
        need(byId.size == keys.size, BundleError.CONFIGURATION)
        for (revocationPass in listOf(false, true)) {
            for ((id, key) in byId) {
                if ((id in revoked) != revocationPass) continue
                if (crypto.verifyEd25519(key, envelope.manifest, envelope.signature)) {
                    need(!revocationPass, BundleError.REVOKED)
                    return id
                }
            }
        }
        throw BundleException(BundleError.SIGNATURE)
    }

    internal fun header(envelope: Envelope, apk: Boolean = false): VerifiedHeader {
        need(envelope.manifest.size <= MANIFEST_BYTES, BundleError.LIMIT)
        val id = if (apk) null else signingKey(envelope)
        val root = strictJson(envelope.manifest).fields(
            setOf("format", "sequence", "issuedAt", "keyId", "schemaVersion", "files"), setOf("minAppVersionCode"))
        val keyId = root["keyId"].text()
        val format = root["format"].number()
        val schema = root["schemaVersion"].number()
        val minApp = root["minAppVersionCode"]?.number()
        val issued = root["issuedAt"].text()
        val sequence = root["sequence"].number()
        val entries = (root["files"] as? JsonArray ?: throw BundleException(BundleError.SCHEMA)).map {
            val file = it.fields(setOf("path", "size", "sha256"))
            DeclaredFile(file["path"].text(), file["size"].number(), file["sha256"].text())
        }
        if (apk) need(keyId == "apk" || Regex("[0-9a-f]{16}").matches(keyId), BundleError.KEY_MISMATCH)
        else need(keyId == id, BundleError.KEY_MISMATCH)
        need(format == 1L, BundleError.SCHEMA)
        need(schema >= 1 && (minApp == null || minApp >= 1), BundleError.SCHEMA)
        need(schema <= supportedSchema && (minApp == null || minApp <= appVersionCode), BundleError.NEWER_APP)
        if (schema == 2L) need(minApp != null && minApp >= SCHEMA_2_MIN_APP, BundleError.SCHEMA)
        issuedInstant(issued)
        need(sequence >= 1, BundleError.SCHEMA)
        val release = ReleaseBoundary(sequence, crypto.sha256(envelope.manifest).toHexString(), issued)
        return VerifiedHeader(release, entries, schema.toInt(), apk, minApp)
    }

    internal fun contents(entries: List<BundleFile>, files: Map<String, ByteArray>, schema: Int): RecipeSet {
        val budget = BundleBudget()
        files.forEach { (path, data) -> budget.add(path, data.size.toLong()) }
        need(files.keys == entries.map { it.path }.toSet(), BundleError.COMPLETENESS)
        for (entry in entries) need(files.getValue(entry.path).size == entry.size, BundleError.COMPLETENESS)
        for (entry in entries) {
            need(crypto.sha256(files.getValue(entry.path)).toHexString() == entry.sha256, BundleError.HASH)
        }
        return validateContents(files, crypto, schema)
    }
}
