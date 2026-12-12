package cz.cartkit.shared.flyer

import cz.cartkit.shared.backup.sha256
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.*
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Veřejné vektory RFC 8032 §7.1, TEST 1–3. Každý obsahuje jen veřejný klíč, zprávu a podpis.
private val RFC8032_TEST_1 = listOf("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", "",
    "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e06522490155" +
    "5fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
private val RFC8032_TEST_2 = listOf("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c", "72",
    "92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da" +
    "085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
private val RFC8032_TEST_3 = listOf("fc51cd8e6218a1a38da47ed00230f0580816ed13ba3303ac5deb911548908025", "af82",
    "6291d657deec24024827e69c3abe01a30ce548a284743a445e3680d7db5ac3ac" +
    "18ff9b538d16f290ae67f760984dc6594a7c15e9716ed28dc027beceea1ec40a")

class RecipeCryptoTest {
    private fun writePublicKey(path: Path, key: ByteArray): Path {
        val der = "302a300506032b6570032100".hexToByteArray() + key
        return Files.writeString(path, "-----BEGIN PUBLIC KEY-----\n" + Base64.getEncoder().encodeToString(der) + "\n-----END PUBLIC KEY-----\n")
    }

    @Test fun streamFileAndRecipeDigestAgreeAcrossBuffers() = tempDir { dir ->
        val bytes = ByteArray(20_000) { (it * 31).toByte() }
        val file = Files.write(dir.resolve("payload"), bytes).toFile()
        val expected = BcRecipeCrypto.sha256(bytes)
        assertContentEquals(expected, cz.cartkit.shared.crypto.sha256(bytes))
        assertEquals(expected.toHexString(), file.sha256())
    }

    @Test fun rfc8032PureAndNonCanonicalS() {
        for (vector in listOf(RFC8032_TEST_1, RFC8032_TEST_2, RFC8032_TEST_3)) {
            val (key, msg, sig) = vector.map { it.hexToByteArray() }
            assertTrue(BcRecipeCrypto.verifyEd25519(key, msg, sig))
            assertFalse(BcRecipeCrypto.verifyEd25519(key, msg + 0, sig))
            assertFalse(BcRecipeCrypto.verifyEd25519(key.copyOf(31), msg, sig))
            assertFalse(BcRecipeCrypto.verifyEd25519(key, msg, sig.copyOf(63)))
            val order = "edd3f55c1a631258d69cf7a2def9de1400000000000000000000000000000010".hexToByteArray()
            assertFalse(BcRecipeCrypto.verifyEd25519(key, msg, sig.copyOfRange(0, 32) + order))
        }
    }

    @Test fun nonCanonicalFieldEncodingsOfAAndR() {
        // RFC 8032 §5.1.3: encoded y must be strictly smaller than p = 2^255 - 19.
        val (key, msg, sig) = RFC8032_TEST_1.map { it.hexToByteArray() }
        val p = ByteArray(32) { 0xff.toByte() }.apply { this[0] = 0xed.toByte(); this[31] = 0x7f }
        assertTrue(BcRecipeCrypto.verifyEd25519(key, msg, sig))
        assertFalse(BcRecipeCrypto.verifyEd25519(p, msg, sig))
        assertFalse(BcRecipeCrypto.verifyEd25519(key, msg, p + sig.copyOfRange(32, 64)))
    }

    @Test fun sha256KnownAnswersAndIndependentKeyId() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", BcRecipeCrypto.sha256(byteArrayOf()).toHexString())
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", BcRecipeCrypto.sha256("abc".encodeToByteArray()).toHexString())
        val key = RFC8032_TEST_1.first().hexToByteArray()
        assertEquals(MessageDigest.getInstance("SHA-256").digest(key).toHexString().take(16), BcRecipeCrypto.keyId(key))
    }

    @Test fun manifestReplacesSymlinkWithoutChangingItsTarget() = tempDir { dir ->
        val h = BundleHarness()
        for ((path, bytes) in apkBytes().files) Files.write(dir.resolve(path), bytes)
        tempDir { elsewhere ->
            val original = Files.writeString(elsewhere.resolve("original"), "preserve")
            Files.createSymbolicLink(dir.resolve("manifest.json"), original)
            val args = arrayOf("manifest", dir.toString(), "3", issueTime, h.a.id, "--min-app", COVER_MIN_APP.toString())
            assertEquals(BundleError.PATH, assertFailsWith<BundleException> { releaseCommand(args) }.reason)
            assertTrue(Files.isSymbolicLink(dir.resolve("manifest.json")))
            // Exercise the existing atomic publication guarantee if a link appears after preflight.
            publishManifest(dir, apkBytes().envelope.manifest)
            assertEquals("preserve", Files.readString(original))
            assertFalse(Files.isSymbolicLink(dir.resolve("manifest.json")))
        }
    }

    @Test fun manifestRejectsInvalidLogoBeforeWriting() = tempDir { dir ->
        val files = apkBytes().files
        for ((path, bytes) in files) Files.write(dir.resolve(path), bytes)
        val catalog = dir.resolve("chains.json")
        Files.writeString(catalog, Files.readString(catalog).replaceFirst("\"chainId\":", "\"logo\":\"logo-absent.png\",\"chainId\":"))
        val error = assertFailsWith<BundleException> {
            releaseCommand(arrayOf("manifest", dir.toString(), "1", issueTime, "apk"))
        }
        assertEquals(BundleError.VALIDATION, error.reason)
        assertFalse(Files.exists(dir.resolve("manifest.json")))
    }

    @Test fun apkManifestMatchesReleaseCliBytes() = tempDir { dir ->
        val bytes = apkBytes()
        for ((name, data) in bytes.files) Files.write(dir.resolve(name), data)
        releaseCommand(arrayOf("manifest", dir.toString(), "1", issueTime, "apk"))
        assertContentEquals(bytes.envelope.manifest, Files.readAllBytes(dir.resolve("manifest.json")))
    }

    @Test fun releaseCliRoundTripAndDeterminism() = tempDir { dir ->
        val h = BundleHarness()
        for ((path, bytes) in apkBytes().files.toList().reversed()) Files.write(dir.resolve(path), bytes)
        val args = arrayOf("manifest", dir.toString(), "3", issueTime, h.a.id, "--min-app", COVER_MIN_APP.toString())
        releaseCommand(args)
        val path = dir.resolve("manifest.json")
        val raw = Files.readAllBytes(path)
        releaseCommand(args)
        assertContentEquals(raw, Files.readAllBytes(path))
        val paths = BundleVerifier(BcRecipeCrypto, COVER_MIN_APP, SUPPORTED_RECIPE_SCHEMA, listOf(h.a.pub)).header(Envelope(raw, h.a.sign(raw))).files().map { it.path }
        assertEquals(paths.sorted(), paths)
        val signature = h.a.sign(raw)
        Files.write(dir.resolve("manifest.sig"), signature)
        tempDir { keys ->
            val pem = writePublicKey(keys.resolve("public.pem"), h.a.pub)
            assertContentEquals(h.a.pub, publicKey(pem))
            releaseCommand(arrayOf("pubkey", pem.toString()))
            val verify = arrayOf("verify", dir.toString(), pem.toString())
            assertEquals(BundleError.VALIDATION, assertFailsWith<BundleException> { releaseCommand(args) }.reason)
            assertContentEquals(raw, Files.readAllBytes(path))
            releaseCommand(verify)
            tempDir { newer ->
                for ((name, data) in apkBytes().files) Files.write(newer.resolve(name), data)
                releaseCommand(arrayOf("manifest", newer.toString(), "3", issueTime, h.a.id, "--min-app", (COVER_MIN_APP + 1).toString()))
                Files.write(newer.resolve("manifest.sig"), h.a.sign(Files.readAllBytes(newer.resolve("manifest.json"))))
                val command = arrayOf("verify", newer.toString(), pem.toString())
                releaseCommand(command)
                releaseCommand(command + arrayOf("--app-version", (COVER_MIN_APP + 1).toString()))
                assertContains(assertFailsWith<IllegalStateException> {
                    releaseCommand(command + arrayOf("--app-version", COVER_MIN_APP.toString()))
                }.message.orEmpty(), "NEWER_APP")
            }
        }
        // Sada s obálkami vyžaduje aplikaci, která pole cover zná (COVER_MIN_APP).
        val active = h.client(appVersion = COVER_MIN_APP).activate(BundleBytes(Envelope(raw, signature), directoryFiles(dir))).ok()
        assertEquals(3L, active.release.sequence)
    }

    @Test fun networkSetWithCoversRequiresAppThatKnowsCovers() = tempDir { dir ->
        val h = BundleHarness()
        for ((path, bytes) in apkBytes().files) Files.write(dir.resolve(path), bytes)
        assertTrue(usesCover(apkBytes().files))
        val old = arrayOf("manifest", dir.toString(), "3", issueTime, h.a.id, "--min-app", SCHEMA_2_MIN_APP.toString())
        assertEquals(BundleError.VALIDATION, assertFailsWith<BundleException> { releaseCommand(old) }.reason)
        releaseCommand(arrayOf("manifest", dir.toString(), "3", issueTime, h.a.id, "--min-app", COVER_MIN_APP.toString()))
    }

    @Test fun releaseCliChecksTemplateOnlyCoverForManifestAndSignedDirectory() = tempDir { dir ->
        val signer = TestSigner()
        val files = legacyApk().files + ("chains.json" to apkBytes().files.getValue("chains.json"))
        for ((path, bytes) in files) Files.write(dir.resolve(path), bytes)
        assertFalse(usesCover(files))
        val manifest = arrayOf("manifest", dir.toString(), "3", issueTime, signer.id, "--min-app")
        val path = dir.resolve("manifest.json")
        val signature = dir.resolve("manifest.sig")
        releaseCommand(manifest + SCHEMA_2_MIN_APP.toString())
        Files.write(signature, signer.sign(Files.readAllBytes(path)))
        verifyDirectory(dir, signer.pub, SCHEMA_2_MIN_APP).ok()

        Files.delete(signature)
        val template = dir.resolve("publitas.json")
        Files.writeString(template, Files.readString(template).replaceFirst("\"id\":", "\"cover\": \"{base|base}\", \"id\":"))
        val minimum = COVER_MIN_APP - 1
        val rejected = assertFailsWith<BundleException> { releaseCommand(manifest + minimum.toString()) }
        assertEquals(BundleError.VALIDATION, rejected.reason)
        assertEquals("emit.cover vyžaduje --min-app ≥ $COVER_MIN_APP", rejected.message)
        releaseCommand(manifest + COVER_MIN_APP.toString())
        Files.write(signature, signer.sign(Files.readAllBytes(path)))
        verifyDirectory(dir, signer.pub, COVER_MIN_APP).ok()

        // Bypass makeManifest to exercise verify on an authentic but incompatible manifest.
        val incompatible = bundle(signer, 3, directoryFiles(dir)) {
            JsonObject(it + ("minAppVersionCode" to JsonPrimitive(minimum)))
        }
        Files.write(path, incompatible.envelope.manifest)
        Files.write(signature, incompatible.envelope.signature)
        tempDir { keys ->
            val pem = writePublicKey(keys.resolve("public.pem"), signer.pub)
            val failure = assertFailsWith<IllegalStateException> {
                releaseCommand(arrayOf("verify", dir.toString(), pem.toString()))
            }
            assertContains(failure.message.orEmpty(), "Sestavte manifest znovu příkazem manifest … --min-app $COVER_MIN_APP (nebo vyšší).")
        }
    }
}
