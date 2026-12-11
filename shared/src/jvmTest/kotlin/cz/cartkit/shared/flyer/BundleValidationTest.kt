@file:OptIn(kotlin.time.ExperimentalTime::class)

package cz.cartkit.shared.flyer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import kotlin.test.*

class BundleValidationTest {
    @Test fun inspectionUsesItsOwnSignedBytes() {
        val h = BundleHarness()
        val good = bundle(h.a, 5)
        val crypto = object : RecipeCrypto by BcRecipeCrypto {
            override fun verifyEd25519(pub32: ByteArray, msg: ByteArray, sig64: ByteArray): Boolean {
                val verified = BcRecipeCrypto.verifyEd25519(pub32, msg, sig64)
                if (verified) good.envelope.manifest.fill(0)
                return verified
            }
        }
        val plan = h.client(crypto = crypto).inspect(good.envelope).ok()
        assertEquals(11, assertIs<ManifestPlan.NeedFiles>(plan).files.size)
    }

    @Test fun chainInfoSuppliesFallbackToFacade() = runBlocking {
        val set = BundleHarness().manager.state().ok().content
        val error = assertIs<FlyerResult.Failure>(set.facade("albert", FakeHttpPort(), day).listCurrent())
        assertEquals("albert", error.chainId)
        assertEquals(set.webUrl("albert"), error.webUrl)
        assertEquals(FailureKind.VALIDATION, error.kind)
    }

    @Test fun signatureBeforeParserAndLengthBeforeCrypto() {
        val h = BundleHarness()
        val good = bundle(h.a, 3)
        val e = good.envelope
        fun reject(env: Envelope, kind: BundleError) = h.reject(good.copy(envelope = env), kind)
        val changed = e.signature.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        reject(e.copy(signature = changed), BundleError.SIGNATURE)
        reject(e.copy(signature = bundle(h.a, 4).envelope.signature), BundleError.SIGNATURE)
        for (size in listOf(63, 65)) reject(e.copy(signature = e.signature.copyOf(size)), BundleError.LIMIT)
        reject(e.copy(manifest = e.manifest.copyOf().apply { this[1] = (this[1].toInt() xor 1).toByte() }), BundleError.SIGNATURE)
        reject(e.copy(manifest = "{".encodeToByteArray()), BundleError.SIGNATURE)
    }

    @Test fun filesAreCompleteFlatUniqueAndHashed() {
        val h = BundleHarness()
        val good = bundle(h.a, 3)
        val p = "lidl.json"
        val bytes = good.files.getValue(p).copyOf().apply { this[0]++ }
        h.reject(good.copy(files = good.files + (p to bytes)), BundleError.HASH)
        h.reject(good.copy(files = good.files + (p to bytes.copyOf(1))), BundleError.COMPLETENESS)
        h.reject(good.copy(files = good.files - p), BundleError.COMPLETENESS)
        h.reject(good.copy(files = good.files + ("more.json" to bytes)), BundleError.COMPLETENESS)
        h.reject(bundle(h.a, 3, good.files - "chains.json"), BundleError.COMPLETENESS)
        for (path in listOf("../x.json", "/x.json", "a/b.json", "X.JSON", "manifest.json", "manifest.sig", "", "x?.json", "chains.json")) {
            h.reject(good.changed(h.a) { it.replace(p, path) }, BundleError.PATH)
        }
    }

    @Test fun keysAndRevocation() {
        val h = BundleHarness()
        val good = bundle(h.a, 4)
        h.reject(bundle(TestSigner(), 4), BundleError.SIGNATURE)
        for (id in listOf(h.b.id, "apk")) h.reject(good.changed(h.a) { it.replace(h.a.id, id) }, BundleError.KEY_MISMATCH)
        h.reject(good, BundleError.CONFIGURATION, h.client(emptyList()))
        h.reject(good, BundleError.CONFIGURATION, h.client(List(5) { TestSigner().pub }))
        h.manager.activate(bundle(h.b, 3)).ok()
        h.reject(good, BundleError.SIGNATURE, h.client(listOf(h.b.pub)))
        h.reject(bundle(h.a, 5), BundleError.REVOKED, h.client(revoked = setOf(h.a.id)))
        val restarted = h.client(revoked = setOf(h.b.id)).state().ok()
        assertEquals(RecipeOrigin.APK, restarted.origin)
        assertEquals(3L, restarted.accepted.sequence)
        assertContains(restarted.diagnostics, BundleError.REVOKED)
    }

    @Test fun strictManifestAndCompatibility() {
        val h = BundleHarness()
        val good = bundle(h.a, 6)
        fun with(vararg fields: Pair<String, JsonElement>) =
            bundle(h.a, 9) { JsonObject(it + fields) }
        h.reject(with("schemaVersion" to JsonPrimitive(SUPPORTED_RECIPE_SCHEMA + 1)), BundleError.NEWER_APP)
        h.reject(with("minAppVersionCode" to JsonPrimitive(SCHEMA_2_MIN_APP + 1)), BundleError.NEWER_APP)
        for (candidate in listOf(
            with("format" to JsonPrimitive(2)),
            with("format" to JsonPrimitive("1")),
            with("issuedAt" to JsonPrimitive("2026-02-31T12:00:00Z")),
            with("issuedAt" to JsonPrimitive("2026-12-04T12:00:00+00:00")),
            with("new" to JsonPrimitive(1)),
            with("minAppVersionCode" to JsonPrimitive(SCHEMA_2_MIN_APP + 1)).changed(h.a) { it.replaceFirst("\"path\":", "\"extra\":0,\"path\":") },
            good.changed(h.a) { it.replace("\"format\":1,", "") },
            good.changed(h.a) { it.replace("\"format\":1", "\"f\\u006frmat\":5,\"format\":1") },
            good.changed(h.a) { it.replace("\"size\":", "\"size\":0,\"size\":") },
            good.changed(h.a) { it.replace("\"format\":1", "\"format\":01") }
        )) h.reject(candidate, BundleError.SCHEMA)
        h.reject(good.changed(h.a) { it.replace(BcRecipeCrypto.sha256(good.files.getValue("penny.json")).toHexString(), "a".repeat(64)) }, BundleError.HASH)
        assertEquals(6L, h.manager.activate(good).ok().accepted.sequence)
    }

    @Test fun signedRecipesObeyOriginalLimitsAndHosts() {
        val h = BundleHarness()
        val files = apkBytes().files
        val lidl = files.getValue("lidl.json").decodeToString()
        val ross = files.getValue("rossmann.json").decodeToString()
        val steps = List(64) { """{"op":"set","as":"page","value":"1"}""" }.joinToString(",")
        val bad = listOf(
            "lidl.json" to lidl.replace("endpoints.leaflets.schwarz", "outside.invalid"),
            "lidl.json" to lidl.replace("endpoints.leaflets.schwarz", "www.globus.cz"),
            "lidl.json" to lidl.replace("endpoints.leaflets.schwarz", "updates.invalid"),
            "lidl.json" to lidl.replace("https:", "http:"),
            "lidl.json" to lidl.replace("\"schemaVersion\": 1", "\"schemaVersion\": 99"),
            "lidl.json" to lidl.replace("\"list\": [", "\"list\": [$steps,"),
            "rossmann.json" to ross.replace("[^<]+", "(a+)+$"),
            "rossmann.json" to (ross + " ".repeat(RECIPE_BYTES - ross.encodeToByteArray().size))
        )
        RecipeEndpointPolicy(setOf("updates.invalid")).check(RecipeEndpoint("https://updates.invalid", EndpointRole.PRIMARY)).ok()
        for ((path, value) in bad) h.reject(bundle(h.a, 3, files + (path to value.encodeToByteArray())), BundleError.VALIDATION)
    }

    @Test fun currentCatalogRejectsInvalidChainsLinksAndLegacyFields() {
        val h = BundleHarness()
        val files = apkBytes().files
        val rows = Json.parseToJsonElement(files.getValue("chains.json").decodeToString()).jsonArray
        val first = rows.first().jsonObject
        fun edited(key: String, value: String) = listOf(JsonObject(first + (key to JsonPrimitive(value)))) + rows.drop(1)
        for (bad in listOf(rows.drop(1), rows + first, edited("chainId", "unknown"),
            edited("webUrl", "https://www.globus.cz/x"), edited("logoUrl", "https://www.lidl.cz/logo.png"))) {
            h.reject(bundle(h.a, 3, files + ("chains.json" to JsonArray(bad).toString().encodeToByteArray())), BundleError.VALIDATION)
        }
    }

    @Test fun signedLegacyCatalogRequiresOriginalChainsAndChainSpecificLogoUrls() {
        val h = BundleHarness()
        val files = legacyApk().files
        val rows = Json.parseToJsonElement(files.getValue("chains.json").decodeToString()).jsonArray.map { it.jsonObject }
        fun signed(sequence: Long, catalog: List<JsonObject>) =
            bundle(h.a, sequence, files + ("chains.json" to JsonArray(catalog).toString().encodeToByteArray())) {
                JsonObject((it - "minAppVersionCode") + ("schemaVersion" to JsonPrimitive(1)))
            }
        fun reject(catalog: List<JsonObject>) = h.reject(signed(4, catalog), BundleError.VALIDATION)
        fun logo(id: String, url: String) = rows.map { row ->
            if (row["chainId"] == JsonPrimitive(id)) JsonObject(row + ("logoUrl" to JsonPrimitive(url))) else row
        }

        assertEquals(10, rows.size)
        h.manager.activate(signed(3, rows)).ok()
        // dm has no recipe or store file, so dropping it tests only the required catalog membership.
        val withoutDm = rows.filterNot { it["chainId"] == JsonPrimitive("dm") }
        val obi = buildJsonObject { put("chainId", "obi"); put("webUrl", "https://www.obi.cz/") }
        reject(withoutDm)
        reject(rows + obi)
        reject(withoutDm + obi)

        val billaUrl = rows.single { it["chainId"] == JsonPrimitive("billa") }.getValue("logoUrl").jsonPrimitive.content
        reject(logo("penny", billaUrl))
        reject(logo("lidl", "https://www.dm.cz/apple-touch-icon.png"))
        reject(logo("lidl", "https://outside.invalid/x"))
        val origin = billaUrl.substring(0, billaUrl.indexOf('/', "https://".length))
        val directory = billaUrl.removePrefix("$origin/").substringBefore('/')
        for (path in listOf("/other/x", "/${directory}-other/x", "/$directory/../other/x",
            "/$directory/%2e%2e/other/x", "/other/x?next=/$directory/x")) {
            reject(logo("billa", origin + path))
        }
    }

    @Test fun endpointHasItsOwnAllowlist() {
        val policy = RecipeEndpointPolicy(setOf("updates.invalid"))
        for (url in listOf("https://updates.invalid", "https://updates.invalid:443/recipes"))
            policy.check(RecipeEndpoint(url, EndpointRole.MIRROR)).ok()
        for (url in listOf("http://updates.invalid", "https://updates.invalid:8443", "https://u@updates.invalid",
            "https://www.globus.cz", "https://UPDATES.INVALID", "https://updates.invalid/%XX"))
            policy.check(RecipeEndpoint(url, EndpointRole.PRIMARY)).refused(BundleError.VALIDATION)
        val point = RecipeEndpoint("https://updates.invalid", EndpointRole.PRIMARY)
        RecipeEndpointPolicy(setOf("updates.invalid", "static.albert.cz")).check(point).refused(BundleError.CONFIGURATION)
        for (domain in listOf("www.globus.cz", "www.dm.cz", "view.publitas.com"))
            RecipeEndpointPolicy(setOf("updates.invalid", domain)).check(point).refused(BundleError.CONFIGURATION)
        RecipeEndpointPolicy().check(point).refused(BundleError.VALIDATION)
    }

    @Test fun limitsPrecedeSignatureAndFileDigest() {
        val h = BundleHarness()
        val hashes = mutableListOf<Int>()
        var signatures = 0
        val counting = object : RecipeCrypto by BcRecipeCrypto {
            override fun verifyEd25519(pub32: ByteArray, msg: ByteArray, sig64: ByteArray): Boolean {
                signatures++
                return BcRecipeCrypto.verifyEd25519(pub32, msg, sig64)
            }
            override fun sha256(bytes: ByteArray): ByteArray {
                hashes += bytes.size
                return BcRecipeCrypto.sha256(bytes)
            }
        }
        val verifier = BundleVerifier(counting, SCHEMA_2_MIN_APP, SUPPORTED_RECIPE_SCHEMA, listOf(h.a.pub))
        val env = bundle(h.a, 3).envelope
        for (bad in listOf(env.copy(manifest = ByteArray(MANIFEST_BYTES + 1)), env.copy(signature = ByteArray(63)))) {
            checked { verifier.header(bad) }.refused(BundleError.LIMIT)
        }
        assertEquals(0, signatures)
        val valid = verifier.header(env).files()
        for (files in listOf((1..65).associate { "$it.json" to byteArrayOf() },
            mapOf("large.json" to ByteArray(RECIPE_BYTES + 1)), (1..9).associate { "$it.json" to ByteArray(RECIPE_BYTES) })) {
            val header = verifier.header(bundle(h.a, 3, files).envelope)
            checked { header.files() }.refused(BundleError.LIMIT)
            hashes.clear()
            checked { verifier.contents(valid, files, SUPPORTED_RECIPE_SCHEMA) }.refused(BundleError.LIMIT)
            assertTrue(hashes.isEmpty())
            h.reject(bundle(h.a, 3, files), BundleError.LIMIT)
        }
    }

    @Test fun manifestOnlyRequestsNoFilesWhenUnneeded() = runBlocking {
        val h = BundleHarness()
        val five = bundle(h.a, 5)
        h.manager.activate(five).ok()
        suspend fun trySource(candidate: BundleBytes, expected: BundleError?): Int {
            var reads = 0
            val result = h.manager.update(object : RecipeUpdateSource {
                override suspend fun envelope() = candidate.envelope
                override suspend fun file(path: String, expectedSize: Int): ByteArray {
                    reads++
                    return candidate.files.getValue(path).also { assertEquals(expectedSize, it.size) }
                }
            })
            if (expected == null) result.ok() else result.refused(expected)
            return reads
        }
        val floor = h.manager.state().ok().accepted
        val verifier = BundleVerifier(BcRecipeCrypto, SCHEMA_2_MIN_APP, SUPPORTED_RECIPE_SCHEMA, listOf(h.a.pub))
        assertEquals(ManifestPlan.Current, verifier.inspect(five.envelope, 1, floor, floor).ok())
        val needed = assertIs<ManifestPlan.NeedFiles>(verifier.inspect(bundle(h.a, 6).envelope, 1, floor, floor).ok())
        assertEquals(five.files.keys, needed.files.map { it.path }.toSet())
        val before = h.store.writes
        assertEquals(0, trySource(five, null))
        assertEquals(before, h.store.writes)
        assertEquals(0, trySource(bundle(h.a, 4), BundleError.OLDER))
        assertEquals(0, trySource(five.changed(h.a) { "$it " }, BundleError.EQUIVOCATION))
        assertContains(h.manager.state().ok().diagnostics, BundleError.EQUIVOCATION)
        assertEquals(0, trySource(bundle(TestSigner(), 9), BundleError.SIGNATURE))
        assertEquals(0, trySource(bundle(h.a, 9) { JsonObject(it + ("minAppVersionCode" to JsonPrimitive(SCHEMA_2_MIN_APP + 1))) }, BundleError.NEWER_APP))
        assertEquals(0, trySource(bundle(h.a, 6), null))
        val next = bundle(h.a, 7, five.files + ("lidl.json" to five.files.getValue("lidl.json") + 32.toByte()))
        var reads = 0
        val job = async {
            h.manager.update(object : RecipeUpdateSource {
                override suspend fun envelope() = next.envelope
                override suspend fun file(path: String, expectedSize: Int): ByteArray {
                    if (++reads == 1) currentCoroutineContext().cancel()
                    return next.files.getValue(path)
                }
            })
        }
        assertFailsWith<CancellationException> { job.await() }
        assertEquals(6L, h.store.floor?.sequence)
    }
}
