package cz.cartkit.shared.flyer

import cz.cartkit.shared.net.HTTP_USER_AGENT
import java.nio.file.Files
import kotlin.test.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*

class GitHubRecipeSourceTest {
    private class Release(val bytes: BundleBytes, tag: Long) {
        val root = LATEST_MANIFEST.substringBefore("/latest/") + "/download/r$tag"
        val calls = mutableListOf<String>()
        val replies = mutableMapOf(
            LATEST_MANIFEST to HttpResult(302, location = "$root/manifest.json"),
            "$root/manifest.json" to HttpResult(200, bytes.envelope.manifest),
            "$root/manifest.sig" to HttpResult(200, bytes.envelope.signature)
        ).apply {
            for ((file, data) in bytes.files) put("$root/$file", HttpResult(200, data))
        }
        val source = GitHubRecipeSource(HttpPort { url, headers, limit ->
            calls += url
            assertEquals(mapOf("User-Agent" to HTTP_USER_AGENT), headers)
            val file = url.substringAfterLast('/')
            assertEquals(when (file) {
                "manifest.json" -> MANIFEST_BYTES
                "manifest.sig" -> SIGNATURE_BYTES
                else -> bytes.files.getValue(file).size
            }, limit)
            replies[url] ?: fail("Nepředpokládaný požadavek")
        })
    }

    @Test fun signedReleasePinsEveryFileToTag() = tempDir { dir -> runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = FileRecipeStorage(dir))
        val changed = apkBytes().files.mapValues { (_, data) -> data + 32.toByte() }
        val r = Release(bundle(h.a, files = changed), 2)
        manager.update(r.source).ok()
        val active = manager.state().ok()
        assertEquals(RecipeOrigin.DOWNLOADED, active.origin)
        assertEquals(2L, active.release.sequence)
        assertEquals(listOf(LATEST_MANIFEST, r.root + "/manifest.json", r.root + "/manifest.sig") +
            r.bytes.files.keys.map { r.root + "/" + it }, r.calls)
    } }

    @Test fun refusesUntrustedRedirectsAndMissingOrWrongTag() = runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = MemoryStore())
        for (location in listOf("https://elsewhere.test/manifest.json",
            "http://github.com/x", "/Losminek/cartkit-recepty/releases/download/main/manifest.json")) {
            val r = Release(bundle(h.a), 2)
            r.replies[LATEST_MANIFEST] = HttpResult(302, location = location)
            manager.update(r.source).refused(BundleError.VALIDATION)
            assertEquals(listOf(LATEST_MANIFEST), r.calls)
        }
        for (location in listOf("https://elsewhere.test/x", "http://github.com/x")) {
            val r = Release(bundle(h.a), 2)
            r.replies[r.root + "/manifest.json"] = HttpResult(302, location = location)
            manager.update(r.source).refused(BundleError.VALIDATION)
            assertEquals(2, r.calls.size)
        }
        val loop = Release(bundle(h.a), 2)
        loop.replies[loop.root + "/manifest.json"] = HttpResult(302, location = "manifest.json")
        manager.update(loop.source).refused(BundleError.LIMIT)
        assertEquals(4, loop.calls.size)

        val wrong = Release(bundle(h.a), 3)
        manager.update(wrong.source).refused(BundleError.VALIDATION)
        assertEquals(3, wrong.calls.size)
        assertEquals(1L, manager.state().ok().accepted.sequence)
    }

    @Test fun verifiesBeforeParsingAndLimitsBeforeSignature() = runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = MemoryStore())
        val bad = Release(bundle(h.a), 2)
        bad.replies[bad.root + "/manifest.json"] = HttpResult(200, "{".encodeToByteArray())
        manager.update(bad.source).refused(BundleError.SIGNATURE)
        assertEquals(3, bad.calls.size)
        val large = Release(bundle(h.a), 2)
        large.replies[large.root + "/manifest.json"] = HttpResult(200, ByteArray(MANIFEST_BYTES + 1))
        manager.update(large.source).refused(BundleError.LIMIT)
        assertEquals(2, large.calls.size)
        for (n in listOf(63, 65)) {
            val r = Release(bundle(h.a), 2)
            r.replies[r.root + "/manifest.sig"] = HttpResult(200, ByteArray(n))
            manager.update(r.source).refused(BundleError.LIMIT)
            assertEquals(3, r.calls.size)
        }
    }

    @Test fun filesRequireExactSizeAndHash() = runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = MemoryStore())
        for (delta in listOf(-1, 0, 1)) {
            val files = apkBytes().files
            val r = Release(bundle(h.a, files = files + ("lidl.json" to files.getValue("lidl.json") + 32.toByte())), 2)
            val bytes = r.bytes.files.getValue("lidl.json")
            r.replies[r.root + "/lidl.json"] = HttpResult(200, bytes.copyOf(bytes.size + delta).apply { this[0]++ })
            manager.update(r.source).refused(if (delta == 0) BundleError.HASH else BundleError.COMPLETENESS)
            assertEquals(1L, manager.state().ok().accepted.sequence)
        }
    }

    @Test fun missingLatestIsNormalAndKeepsApk() = runBlocking {
        val h = BundleHarness()
        val manager = h.client(storage = MemoryStore())
        val r = Release(bundle(h.a), 2)
        r.replies[LATEST_MANIFEST] = HttpResult(404)
        assertEquals(CheckResult(CheckStatus.NO_RELEASE), r.source.checkAttempt(manager).run())
        assertEquals(listOf(LATEST_MANIFEST), r.calls)
        assertEquals(RecipeOrigin.APK, manager.state().ok().origin)
    }

    @Test fun rollbackEquivocationAndCorruptGenerationRetainFloor() = tempDir { dir -> runBlocking {
        val h = BundleHarness()
        val storage = FileRecipeStorage(dir)
        val manager = h.client(storage = storage)
        val three = bundle(h.a, 3)
        manager.update(Release(three, 3).source).ok()
        suspend fun reject(bytes: BundleBytes, tag: Long, reason: BundleError, client: RecipeBundles = manager) {
            val r = Release(bytes, tag)
            client.update(r.source).refused(reason)
            assertEquals(3, r.calls.size)
            assertEquals(3L, client.state().ok().accepted.sequence)
        }
        reject(bundle(h.a), 2, BundleError.OLDER)
        reject(three.changed(h.a) { "$it " }, 3, BundleError.EQUIVOCATION)
        val active = manager.state().ok()
        assertEquals(3L, active.release.sequence)
        assertContains(active.diagnostics, BundleError.EQUIVOCATION)
        reject(bundle(h.b, 4), 4, BundleError.REVOKED, h.client(storage = storage, revoked = setOf(h.b.id)))
        reject(bundle(h.a, 4) { JsonObject(it + ("schemaVersion" to JsonPrimitive(SUPPORTED_RECIPE_SCHEMA + 1))) }, 4, BundleError.NEWER_APP)
        val path = dir.resolve("published-1/release/lidl.json")
        Files.write(path, Files.readAllBytes(path).apply { this[0]++ })
        val fallback = h.client(storage = storage).state().ok()
        assertEquals(RecipeOrigin.APK, fallback.origin)
        assertContains(fallback.diagnostics, BundleError.HASH)
        assertEquals(3L, fallback.accepted.sequence)
        reject(bundle(h.a), 2, BundleError.OLDER)
    } }
}
