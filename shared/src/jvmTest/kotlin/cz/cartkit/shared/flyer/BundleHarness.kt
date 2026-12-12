@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.serialization.json.*
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer

internal class TestSigner {
    private val signingParameters = Ed25519PrivateKeyParameters(SecureRandom())
    val pub: ByteArray = signingParameters.generatePublicKey().encoded
    val id = BcRecipeCrypto.keyId(pub)
    fun sign(message: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, signingParameters)
        update(message, 0, message.size)
        generateSignature()
    }
}

internal fun <T> BundleResult<T>.ok(): T = when (this) {
    is BundleResult.Ok -> value
    is BundleResult.Rejected -> fail("Odmítnuto: $reason")
}
internal fun BundleResult<*>.refused(reason: BundleError) = assertEquals(BundleResult.Rejected(reason), this)

internal fun legacyApk(): BundleBytes = assetBytes("jvmTest/resources/flyer/recipes-v1")
internal fun apkBytes(): BundleBytes = assetBytes("androidMain/assets/flyer/recipes")
private fun assetBytes(relative: String): BundleBytes {
    val dir = listOf("src", "shared/src").map { Path.of(it, relative) }
        .first { Files.isDirectory(it) }
    assertFalse(Files.exists(dir.resolve("manifest.sig")), "APK obsahuje neočekávaný podpis")
    val manifest = dir.resolve("manifest.json").bounded(MANIFEST_BYTES)
    return BundleBytes(Envelope(manifest, byteArrayOf()), directoryFiles(dir))
}
internal const val issueTime = "2026-12-04T10:00:00Z"

internal fun bundle(signer: TestSigner, sequence: Long = 2,
                    files: Map<String, ByteArray> = apkBytes().files,
                    modify: (JsonObject) -> JsonObject = { it }): BundleBytes {
    val manifest = buildJsonObject {
        put("format", 1)
        put("sequence", sequence)
        put("schemaVersion", SUPPORTED_RECIPE_SCHEMA)
        put("minAppVersionCode", SCHEMA_2_MIN_APP)
        put("issuedAt", issueTime)
        put("keyId", signer.id)
        put("files", buildJsonArray {
            for ((path, bytes) in files) add(buildJsonObject {
                put("path", path)
                put("size", bytes.size)
                put("sha256", BcRecipeCrypto.sha256(bytes).toHexString())
            })
        })
    }
    val raw = modify(manifest).toString().encodeToByteArray()
    return BundleBytes(Envelope(raw, signer.sign(raw)), files)
}

internal fun BundleBytes.changed(signer: TestSigner, transform: (String) -> String): BundleBytes {
    val raw = transform(envelope.manifest.decodeToString()).encodeToByteArray()
    return copy(envelope = Envelope(raw, signer.sign(raw)))
}

internal class MemoryStore : RecipeStorage, RecipeTransaction {
    var bytes: BundleBytes? = null
    var floor: ReleaseBoundary? = null
    var writes = 0
    var failAt: String? = null
    var unreadableBoundary = false
    override fun <T> locked(action: RecipeTransaction.() -> T) = synchronized(this) { action() }
    override fun boundary(): StoredBoundary {
        check(!unreadableBoundary)
        return StoredBoundary(floor)
    }
    override fun envelope() = bytes?.envelope
    override fun files() = checkNotNull(bytes).files
    override fun discardGenerations(floor: ReleaseBoundary) {
        this.floor = floor
        bytes = null
        writes++
    }
    override fun repairBoundary(boundary: ReleaseBoundary, verifiedActive: ReleaseBoundary?) {
        floor = boundary
        unreadableBoundary = false
        writes++
    }
    override fun activate(bytes: BundleBytes, boundary: ReleaseBoundary): List<BundleError> {
        fun stage(name: String) { if (failAt == name) throw java.io.IOException(name) }
        stage("manifest")
        stage("signature")
        val staged = bytes.files.mapValues { (path, data) -> stage(path); data.copyOf() }
        stage("boundary")
        stage("rename")
        this.bytes = bytes.copy(files = staged)
        floor = boundary
        writes++
        return emptyList()
    }
}

internal class BundleHarness {
    val a = TestSigner()
    val b = TestSigner()
    val store = MemoryStore()
    fun client(keys: List<ByteArray> = listOf(a.pub, b.pub), revoked: Set<String> = emptySet(),
               storage: RecipeStorage = store, crypto: RecipeCrypto = BcRecipeCrypto,
               instant: Instant = Instant.parse(issueTime), bundled: BundledRecipeSource = BundledRecipeSource(::apkBytes),
               appVersion: Int = SCHEMA_2_MIN_APP) =
        RecipeBundles(BundleVerifier(crypto, appVersion, SUPPORTED_RECIPE_SCHEMA, keys, revoked), storage, bundled) { instant }
    val manager = client()
    init { manager.activate(bundle(a)).ok() }
    fun reject(candidate: BundleBytes, reason: BundleError, client: RecipeBundles = manager) {
        val old = store.bytes
        val floor = store.floor
        val writes = store.writes
        client.activate(candidate).refused(reason)
        assertSame(old, store.bytes)
        assertEquals(floor, store.floor)
        assertEquals(writes, store.writes)
    }
}
