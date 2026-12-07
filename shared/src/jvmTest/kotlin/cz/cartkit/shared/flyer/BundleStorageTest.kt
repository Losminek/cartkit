@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal inline fun <T> tempDir(block: (Path) -> T): T {
    val dir = Files.createTempDirectory("nakupy-recipes-")
    return try { block(dir) } finally { dir.toFile().deleteRecursively() }
}

class BundleStorageTest {
    @Test fun bundledFilesAndTenChainsLoadFromApkAssets() {
        val state = BundleHarness().client(storage = MemoryStore()).state().ok()
        assertEquals(1L, state.release.sequence)
        assertEquals(RecipeOrigin.APK, state.origin)
        val set = state.content
        assertEquals(8, set.recipeFileCount)
        val expected = mapOf(
            "lidl" to "https://www.lidl.cz/cdn/assets/logos/1.0.1/android-chrome-192x192.png",
            "kaufland" to null,
            "penny" to null,
            "albert" to "https://static.albert.cz/static/next/images/download-app__logo.png",
            "billa" to "https://assets-eu-01.kc-usercontent.com/0463a531-feb4-01ea-1c62-2927429dcf8a/5096d479-528e-4511-8657-b0429ed2bcef/favicon.png",
            "tesco" to null,
            "globus" to "https://www.globus.cz/favicon/apple-touch-icon.png?v=202501",
            "dm" to "https://www.dm.cz/apple-touch-icon.png",
            "rossmann" to "https://www.rossmann.cz/-d5181---qpHz8FmD/favicon",
            "teta" to "https://www.tetadrogerie.cz/apple-touch-icon.png",
        )
        assertEquals(expected, expected.keys.associateWith { set.chain(it)?.logoUrl })
        for (id in listOf("lidl","kaufland","penny","albert","billa","tesco","globus","dm","rossmann","teta")) {
            assertEquals(id, set.chain(id)?.chainId)
            assertTrue(set.webUrl(id).startsWith("https://"))
            val url = set.chain(id)?.logoUrl
            assertEquals(url != null, logoHosts(id).isNotEmpty())
            if (url != null) {
                val uri = java.net.URI(url)
                assertEquals("https", uri.scheme)
                assertNull(uri.rawUserInfo)
                assertTrue(uri.port == -1 || uri.port == 443)
                assertContains(logoHosts(id), uri.host)
            }
            if (id in setOf("lidl","kaufland","penny","billa","globus","rossmann","teta")) assertEquals(id, set.recipe(id)?.chain)
            else assertNull(set.recipe(id))
        }
    }

    @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
    private fun oldApk(): BundleBytes {
        val apk = apkBytes()
        val rows = Json.parseToJsonElement(apk.files.getValue("chains.json").decodeToString()).jsonArray
        val oldRows = rows.map { JsonObject(it.jsonObject + ("logoUrl" to JsonNull)) }
        val json = Json { prettyPrint = true; prettyPrintIndent = "  " }
        fun encode(value: JsonElement) = (json.encodeToString(JsonElement.serializer(), value) + "\n").encodeToByteArray()
        val chains = encode(JsonArray(oldRows))
        val manifest = Json.parseToJsonElement(apk.envelope.manifest.decodeToString()).jsonObject
        val files = manifest.getValue("files").jsonArray.map { row ->
            val obj = row.jsonObject
            if (obj.getValue("path").jsonPrimitive.content == "chains.json") JsonObject(obj + mapOf(
                "size" to JsonPrimitive(chains.size), "sha256" to JsonPrimitive(BcRecipeCrypto.sha256(chains).toHexString())
            )) else obj
        }
        return BundleBytes(Envelope(encode(JsonObject(manifest + ("files" to JsonArray(files)))), byteArrayOf()),
            apk.files + ("chains.json" to chains))
    }

    @Test fun apkUpgradeRepairsEqualSequenceOnlyOnce() {
        val h = BundleHarness()
        val store = MemoryStore()
        val old = h.client(storage = store, bundled = ::oldApk).state().ok().release
        store.floor = old
        val writes = store.writes
        val client = h.client(storage = store)
        val current = client.state().ok()
        assertEquals(old.sequence, current.release.sequence)
        assertNotEquals(old.manifestSha256, current.release.manifestSha256)
        assertEquals(current.release, current.accepted)
        assertEquals(current.release, store.floor)
        assertEquals(writes + 1, store.writes)
        client.state().ok()
        assertEquals(writes + 1, store.writes)
    }

    @Test fun apkUpgradePreservesHigherDownloadAndFloor() {
        val h = BundleHarness()
        val store = MemoryStore()
        val old = h.client(storage = store, bundled = ::oldApk)
        val three = bundle(h.a, 3)
        val release = old.activate(three).ok().accepted
        val bytes = store.bytes
        val writes = store.writes
        val client = h.client(storage = store)
        val state = client.state().ok()
        assertEquals(RecipeOrigin.DOWNLOADED, state.origin)
        assertEquals(3L, state.accepted.sequence)
        assertEquals(release, state.accepted)
        client.activate(bundle(h.a, 1)).refused(BundleError.OLDER)
        client.activate(three.changed(h.a) { "$it " }).refused(BundleError.EQUIVOCATION)
        assertSame(bytes, store.bytes)
        assertEquals(release, store.floor)
        assertEquals(writes, store.writes)
    }

    @Test fun diskActivationRestartAndDamage() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val five = bundle(h.a, 5)
        val original = restart().activate(five).ok()
        val state = restart().state().ok()
        assertEquals(original.release, state.accepted)
        assertEquals(BcRecipeCrypto.sha256(five.envelope.manifest).toHexString(), state.accepted.manifestSha256)
        assertEquals(RecipeOrigin.DOWNLOADED, state.origin)
        assertEquals("lidl", state.content.recipe("lidl")?.chain)
        assertEquals(apkBytes().files.size, five.files.size)
        val slot = dir.resolve("published-1")
        Files.writeString(slot.resolve("accepted"), "not a boundary")
        val recovered = restart().state().ok()
        assertEquals(5L, recovered.accepted.sequence)
        assertContains(recovered.diagnostics, BundleError.STORAGE)
        assertTrue(restart().state().ok().diagnostics.isEmpty())
        val path = slot.resolve("release/lidl.json")
        val bytes = Files.readAllBytes(path)
        bytes[0]++
        Files.write(path, bytes)
        val fallback = restart().state().ok()
        assertEquals(RecipeOrigin.APK, fallback.origin)
        assertContains(fallback.diagnostics, BundleError.HASH)
        assertEquals(5L, fallback.accepted.sequence)
        for (n in listOf(1L, 4L)) restart().activate(bundle(h.a, n)).refused(BundleError.OLDER)
        restart().activate(five.changed(h.a) { "$it " }).refused(BundleError.EQUIVOCATION)
        assertEquals(RecipeOrigin.DOWNLOADED, restart().activate(five).ok().origin)
        assertEquals(five.envelope.manifest.toList(), FileRecipeStorage(dir).locked { envelope()!!.manifest.toList() })
    }

    @Test fun removingNewestGenerationPreservesAcceptedRelease() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val four = bundle(h.a, 4)
        val five = bundle(h.b, 5)
        restart().activate(four).ok()
        val accepted = restart().activate(five).ok().accepted
        assertTrue(dir.resolve("published-2").toFile().deleteRecursively())
        restart().activate(four).refused(BundleError.OLDER)
        val state = restart().state().ok()
        assertEquals(RecipeOrigin.APK, state.origin)
        assertEquals(accepted, state.accepted)
        assertEquals(accepted, restart().activate(five).ok().release)
    }

    @Test fun damagedGenerationEntryCannotEraseExternalFloor() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val five = restart().activate(bundle(h.a, 5)).ok().accepted
        val slot = dir.resolve("published-1")
        assertTrue(slot.toFile().deleteRecursively())
        Files.createFile(slot)
        val state = restart().state().ok()
        assertEquals(five, state.accepted)
        assertContains(state.diagnostics, BundleError.STORAGE)
        Files.delete(slot)
        restart().activate(bundle(h.a, 4)).refused(BundleError.OLDER)
    }

    @Test fun failedReceiptScanDoesNotOverwriteUnknownFloor() {
        val h = BundleHarness()
        val accepted = h.manager.activate(bundle(h.a, 5)).ok().accepted
        h.store.bytes = null
        h.store.unreadableBoundary = true
        assertEquals(RecipeOrigin.APK, h.manager.state().ok().origin)
        assertEquals(accepted, h.store.floor)
        h.reject(bundle(h.a, 4), BundleError.STORAGE)
        h.store.unreadableBoundary = false
        h.reject(bundle(h.a, 4), BundleError.OLDER)
    }

    @Test fun legacyStoreRecoversHighestReadableReceipt() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val five = restart().activate(bundle(h.a, 5)).ok().accepted
        restart().activate(bundle(h.b, 6)).ok()
        Files.deleteIfExists(dir.resolve("accepted"))
        val newest = dir.resolve("published-2")
        Files.writeString(newest.resolve("accepted"), "corrupt")
        Files.delete(newest.resolve("release/manifest.sig"))
        val state = restart().state().ok()
        assertEquals(five, state.accepted)
        assertEquals(RecipeOrigin.APK, state.origin)
        assertTrue(dir.resolve("published-1").toFile().deleteRecursively())
        restart().activate(bundle(h.a, 4)).refused(BundleError.OLDER)
    }

    @Test fun crashBeforeAndAfterPublishKeepsCorrectFloor() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val four = restart().activate(bundle(h.a, 4)).ok().accepted
        val five = restart().activate(bundle(h.b, 5)).ok().accepted
        // Model the two sides of the atomic directory rename with the old external checkpoint.
        val next = dir.resolve("published-2")
        Files.copy(dir.resolve("published-1/accepted"), dir.resolve("accepted"),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING)
        Files.copy(next.resolve("accepted"), dir.resolve("accepted.next"))
        val pending = Files.move(next, dir.resolve("pending"))
        assertEquals(four, restart().state().ok().accepted)
        Files.move(pending, next)
        // The generation disappears before the new external checkpoint is finalized.
        assertTrue(next.toFile().deleteRecursively())
        val state = restart().state().ok()
        assertEquals(five, state.accepted)
        restart().activate(bundle(h.a, 4)).refused(BundleError.OLDER)
    }

    @Test fun incompleteStagingIsInvisibleAfterRestart() = tempDir { dir ->
        val h = BundleHarness()
        fun restart() = h.client(storage = FileRecipeStorage(dir))
        val five = bundle(h.a, 5)
        restart().activate(five).ok()
        val pending = Files.createDirectories(dir.resolve("pending/release"))
        Files.write(pending.resolve("manifest.json"), bundle(h.a, 9).envelope.manifest)
        assertEquals(5L, restart().state().ok().accepted.sequence)
        // Ztráta celého podadresáře s obsahem nesmí skrýt samostatný soubor accepted.
        assertTrue(dir.resolve("published-1/release").toFile().deleteRecursively())
        restart().activate(bundle(h.a, 4)).refused(BundleError.OLDER)
        assertEquals(RecipeOrigin.DOWNLOADED, restart().activate(five).ok().origin)
    }

    @Test fun crashBetweenActivationAndBoundaryIsRecovered() {
        val h = BundleHarness()
        val old = h.store.floor
        h.manager.activate(bundle(h.a, 5)).ok()
        h.store.floor = old
        val state = h.client().state().ok()
        assertEquals(5L, state.accepted.sequence)
        assertEquals(state.release, h.store.floor)
        h.reject(bundle(h.a, 4), BundleError.OLDER)
        h.store.unreadableBoundary = true
        h.store.bytes = h.store.bytes!!.let { it.copy(envelope = it.envelope.copy(signature = ByteArray(64))) }
        val fallback = h.client().state().ok()
        assertEquals(1L, fallback.accepted.sequence)
        assertContains(fallback.diagnostics, BundleError.SIGNATURE)
        assertContains(fallback.diagnostics, BundleError.STORAGE)
    }

    @Test fun postCommitRootSyncFailureReportsStorageAndKeepsRelease() = tempDir { dir ->
        val h = BundleHarness()
        var injected = false
        val storage = FileRecipeStorage(dir) { path ->
            if (path == dir && Files.exists(dir.resolve("published-1")) && !injected) {
                injected = true
                throw java.io.IOException("post-rename fsync")
            }
            java.nio.channels.FileChannel.open(path).use { it.force(true) }
        }
        val state = h.client(storage = storage).activate(bundle(h.a, 5)).ok()
        assertTrue(injected)
        assertEquals(5L, state.release.sequence)
        assertContains(state.diagnostics, BundleError.STORAGE)
        assertTrue(Files.isRegularFile(dir.resolve("accepted")))
        val restarted = h.client(storage = FileRecipeStorage(dir))
        assertEquals(state.release, restarted.state().ok().accepted)
        restarted.activate(bundle(h.a, 4)).refused(BundleError.OLDER)
    }

    @Test fun faultsNeverPublishPartialState() {
        val h = BundleHarness()
        val next = bundle(h.b, 3)
        for (step in listOf("manifest","signature","boundary","rename") + next.files.keys) {
            h.store.failAt = step
            h.reject(next, BundleError.STORAGE)
            assertEquals(2L, h.client().state().ok().release.sequence)
        }
        val inaccessible = h.client(storage = object : RecipeStorage {
            override fun <T> locked(action: RecipeTransaction.() -> T): T = throw java.io.IOException("lock")
        })
        inaccessible.activate(next).refused(BundleError.STORAGE)
        val fallback = inaccessible.state().ok()
        assertEquals(RecipeOrigin.APK, fallback.origin)
        assertContains(fallback.diagnostics, BundleError.STORAGE)
    }

    @Test fun racingDiskWritersKeepHighestSequence() = tempDir { dir ->
        val h = BundleHarness()
        val pool = Executors.newFixedThreadPool(3)
        try {
            val tasks = listOf(5L, 3L, 6L, 4L).map { seq ->
                Callable { h.client(storage = FileRecipeStorage(dir)).activate(bundle(h.a, seq)) }
            }
            for (future in pool.invokeAll(tasks)) {
                val result = future.get()
                if (result is BundleResult.Rejected) result.refused(BundleError.OLDER)
            }
            assertEquals(6L, h.client(storage = FileRecipeStorage(dir)).state().ok().release.sequence)
        } finally { pool.shutdownNow() }
    }

    @Test fun newerApkRetiresDownloadedGenerationAndKeepsFloor() {
        for (apkSequence in listOf(3L, 4L)) tempDir { dir ->
            val h = BundleHarness()
            val disk = FileRecipeStorage(dir)
            val three = bundle(h.a, 3)
            h.client(storage = disk).activate(three).ok()
            val apk = bundle(h.b, apkSequence)
            val upgraded = h.client(storage = disk, bundled = { apk })
            val state = upgraded.state().ok()
            assertEquals(RecipeOrigin.APK, state.origin)
            assertEquals(apkSequence, state.accepted.sequence)
            assertEquals(apkSequence == 3L, BundleError.EQUIVOCATION in state.diagnostics)
            assertNull(disk.locked { envelope() })
            assertTrue(upgraded.state().ok().diagnostics.isEmpty())
            h.client(storage = disk).activate(bundle(h.a, 2)).refused(BundleError.OLDER)
        }
    }

    private fun observed(dir: Path, before: (String, Path) -> Unit) =
        FileRecipeStorage(dir, before) { path -> java.nio.channels.FileChannel.open(path).use { it.force(true) } }

    @Test fun receiptIoFailureCannotTriggerRepair() = tempDir { dir ->
        val h = BundleHarness()
        h.client(storage = FileRecipeStorage(dir)).activate(bundle(h.a, 4)).ok()
        val accepted = Files.readAllBytes(dir.resolve("accepted"))
        val writes = mutableListOf<String>()
        val broken = observed(dir) { op, path ->
            if (op == "readReceipt" && path == dir.resolve("accepted")) throw java.io.IOException("read")
            if (op != "readReceipt") writes += op
        }
        assertEquals(ReceiptScan.INCOMPLETE, broken.locked { boundary() }.scan)
        assertContains(h.client(storage = broken).state().ok().diagnostics, BundleError.STORAGE)
        h.client(storage = broken).activate(bundle(h.b, 5)).refused(BundleError.STORAGE)
        assertTrue(writes.isEmpty())
        assertContentEquals(accepted, Files.readAllBytes(dir.resolve("accepted")))
        Files.writeString(dir.resolve("accepted"), "bad")
        assertEquals(ReceiptScan.DAMAGED_RECEIPT, FileRecipeStorage(dir).locked { boundary() }.scan)
    }

    @Test fun existingReceiptTempIsNeverOpenedOrFollowed() {
        val h = BundleHarness()
        for (symlink in listOf(false, true)) for (name in listOf("accepted.tmp", "accepted.next.tmp")) tempDir { dir ->
            tempDir { outside ->
                val client = h.client(storage = FileRecipeStorage(dir))
                client.activate(bundle(h.a, 4)).ok()
                if (name == "accepted.tmp") Files.delete(dir.resolve("accepted"))
                val target = Files.writeString(outside.resolve("target"), "unchanged")
                if (symlink) Files.createSymbolicLink(dir.resolve(name), target)
                else Files.writeString(dir.resolve(name), "original")
                client.activate(bundle(h.b, 5)).ok()
                assertEquals("unchanged", Files.readString(target))
                assertFalse(Files.exists(dir.resolve(name), java.nio.file.LinkOption.NOFOLLOW_LINKS))
                assertEquals(5L, client.state().ok().accepted.sequence)
            }
        }
    }

    @Test fun eachRealPublishBarrierRecoversOneWholeGeneration() {
        val h = BundleHarness()
        val old = bundle(h.a, 4)
        val new = bundle(h.b, 5, files = old.files + ("lidl.json" to old.files.getValue("lidl.json") + 32.toByte()))
        fun publish(failAt: Int): Int = tempDir { dir ->
            var steps = 0
            h.client(storage = FileRecipeStorage(dir)).activate(old).ok()
            val storage = observed(dir) { op, _ ->
                if (op != "readReceipt" && ++steps == failAt) throw java.io.IOException("injected $op")
            }
            val result = h.client(storage = storage).activate(new)
            if (failAt in 1..steps) when (result) {
                is BundleResult.Ok -> assertContains(result.value.diagnostics, BundleError.STORAGE)
                is BundleResult.Rejected -> assertEquals(BundleError.STORAGE, result.reason)
            }
            val reboot = FileRecipeStorage(dir)
            val state = h.client(storage = reboot).state().ok()
            assertEquals(RecipeOrigin.DOWNLOADED, state.origin)
            assertTrue(state.accepted.sequence in 4L..5L)
            assertEquals(state.release, state.accepted)
            val expected = if (state.release.sequence == 4L) old else new
            reboot.locked {
                assertContentEquals(expected.envelope.manifest, envelope()!!.manifest)
                assertContentEquals(expected.envelope.signature, envelope()!!.signature)
                val saved = files()
                assertEquals(expected.files.keys, saved.keys)
                for ((name, bytes) in expected.files) assertContentEquals(bytes, saved[name])
            }
            steps
        }
        val count = publish(0)
        assertTrue(count >= 8)
        for (step in 1..count) publish(step)
    }

    @Test fun signedAgeIsDiagnosticOnly() {
        val h = BundleHarness()
        for (days in listOf(59,60,61)) {
            val state = h.client(instant = Instant.parse(issueTime) + days.days).state().ok()
            assertEquals(days > 60, state.stale)
            assertEquals(issueTime, state.release.issuedAt)
            assertEquals(RecipeOrigin.DOWNLOADED, state.origin)
        }
    }
}
