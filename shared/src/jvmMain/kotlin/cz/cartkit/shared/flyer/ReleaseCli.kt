@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.Path
import java.util.Base64
import kotlinx.serialization.json.*

internal fun publicKey(path: Path): ByteArray {
    val pem = path.bounded(4096).decodeToString().trim().lines()
    require(pem.first() == "-----BEGIN PUBLIC KEY-----" && pem.last() == "-----END PUBLIC KEY-----")
    val der = Base64.getDecoder().decode(pem.drop(1).dropLast(1).joinToString(""))
    // RFC 8410: Ed25519 AlgorithmIdentifier bez parametrů, BIT STRING s nulou nevyužitých bitů.
    val prefix = "302a300506032b6570032100".hexToByteArray()
    require(der.size == prefix.size + PUBLIC_KEY_BYTES && der.copyOfRange(0, prefix.size).contentEquals(prefix))
    return der.copyOfRange(prefix.size, der.size)
}

internal fun makeManifest(dir: Path, sequence: Long, issuedAt: String, keyId: String, minApp: Int? = null): ByteArray {
    require(sequence >= 1 && (keyId == "apk" || Regex("[0-9a-f]{16}").matches(keyId)))
    val minimum = minApp ?: SCHEMA_2_MIN_APP.takeIf { keyId == "apk" }
    need(minimum != null && minimum >= SCHEMA_2_MIN_APP, BundleError.VALIDATION)
    issuedInstant(issuedAt)
    need(!Files.isSymbolicLink(dir), BundleError.PATH)
    Files.newDirectoryStream(dir).use { paths ->
        for (entry in paths) {
            need(!Files.isSymbolicLink(entry), BundleError.PATH)
            need(entry.fileName.toString() != "manifest.sig", BundleError.VALIDATION)
        }
    }
    val files = directoryFiles(dir)
    if (keyId == "apk") need(files.keys.none(logoName::matches), BundleError.PATH)
    val set = validateContents(files, BcRecipeCrypto)
    need(IN_APP_FLYER_CHAINS.all { set.recipe(it) != null }, BundleError.VALIDATION)
    val manifest = buildJsonObject {
        put("format", 1)
        put("sequence", sequence)
        put("issuedAt", issuedAt)
        put("keyId", keyId)
        put("schemaVersion", SUPPORTED_RECIPE_SCHEMA)
        minimum?.let { put("minAppVersionCode", it) }
        put("files", buildJsonArray {
            for ((path, bytes) in files.toSortedMap()) add(buildJsonObject {
                put("path", path)
                put("sha256", BcRecipeCrypto.sha256(bytes).toHexString())
                put("size", bytes.size)
            })
        })
    }
    return (manifest.toString() + "\n").encodeToByteArray()
}

internal fun verifyDirectory(dir: Path, key: ByteArray, appVersion: Int = Int.MAX_VALUE): BundleResult<ReleaseBoundary> = checked {
    val verifier = BundleVerifier(BcRecipeCrypto, appVersion, SUPPORTED_RECIPE_SCHEMA, listOf(key))
    val envelope = Envelope(dir.resolve("manifest.json").bounded(MANIFEST_BYTES), dir.resolve("manifest.sig").bounded(SIGNATURE_BYTES))
    val header = verifier.header(envelope)
    val apk = verifier.header(Envelope(recipeBytes("manifest"), byteArrayOf()), apk = true)
    val plan = header.plan(apk.release.sequence, apk.release, apk.release) as ManifestPlan.NeedFiles
    verifier.contents(plan.files, directoryFiles(dir), header.schema)
    header.release
}

internal fun publishManifest(dir: Path, bytes: ByteArray) {
    val tmp = Files.createTempFile(dir, ".manifest-", ".tmp")
    try {
        Files.write(tmp, bytes)
        Files.move(tmp, dir.resolve("manifest.json"), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally { Files.deleteIfExists(tmp) }
}

internal fun releaseCommand(args: Array<String>) {
    fun version(after: Int, flag: String): Int? {
        if (args.size == after) return null
        require(args.size == after + 2 && args[after] == flag) { "Neplatné argumenty $flag" }
        return requireNotNull(args.last().toIntOrNull()?.takeIf { it > 0 }) { "Neplatná verze" }
    }
    when (args.first()) {
        "manifest" -> {
            val minApp = version(5, "--min-app")
            val dir = Path.of(args[1])
            val bytes = makeManifest(dir, args[2].toLong(), args[3], args[4], minApp)
            publishManifest(dir, bytes)
        }
        "pubkey" -> {
            require(args.size == 2) { "pubkey <veřejný-klíč.pem>" }
            val key = publicKey(Path.of(args[1]))
            println(key.toHexString())
            println(BcRecipeCrypto.keyId(key))
        }
        "verify" -> {
            val appVersion = version(3, "--app-version") ?: Int.MAX_VALUE
            when (val result = verifyDirectory(Path.of(args[1]), publicKey(Path.of(args[2])), appVersion)) {
                is BundleResult.Ok -> println("OK sequence=${result.value.sequence} sha256=${result.value.manifestSha256}")
                is BundleResult.Rejected -> error("Odmítnuto: ${result.reason}")
            }
        }
    }
}
