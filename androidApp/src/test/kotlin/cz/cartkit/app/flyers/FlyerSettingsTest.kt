package cz.cartkit.app.flyers

import android.content.ActivityNotFoundException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import cz.cartkit.shared.flyer.*
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*
import org.testng.annotations.Test

class FlyerSettingsTest {
    @Test fun refreshWaitUsesOnlyTimeOnTheSameLocalDay() {
        val zone = java.time.ZoneId.of("Europe/Prague")
        val locale = java.util.Locale.forLanguageTag("cs-CZ")
        fun instant(text: String) = java.time.Instant.parse(text).toEpochMilli()
        val now = instant("2026-12-06T22:30:00Z")
        assertEquals("23:45", formatFlyerTime(instant("2026-12-06T22:45:00Z"), now, zone, locale))
        val next = instant("2026-12-06T23:05:00Z")
        assertEquals(formatFlyerTime(next, null, zone, locale), formatFlyerTime(next, now, zone, locale))
        assertTrue(formatFlyerTime(next, now, zone, locale).contains("7."))
    }

    @Test fun corruptSelectionRestoresCardBasedDefault() = runBlocking {
        val dir = Files.createTempDirectory("flyer-preferences").toFile()
        val job = SupervisorJob()
        try {
            val file = dir.resolve("choices.preferences_pb")
            file.writeBytes(ByteArray(64) { -1 })
            val store = PreferenceDataStoreFactory.create(corruptionHandler = flyerCorruption,
                scope = CoroutineScope(job + Dispatchers.IO)) { file }
            assertNull(store.data.first()[selectionKey])
        } finally {
            job.cancelAndJoin()
            dir.deleteRecursively()
        }
    }

    @Test fun browserUsesActiveCatalogAndHandlesMissingActivities() {
        val seen = mutableListOf<String>()
        val dir = Files.createTempDirectory("browser-links").toFile()
        try {
            val assets = File("../shared/src/androidMain/assets/flyer/recipes")
            val source = BundledRecipeSource {
                val files = requireNotNull(assets.listFiles()).filter { it.name != "manifest.json" }
                    .associate { it.name to it.readBytes() }
                BundleBytes(Envelope(assets.resolve("manifest.json").readBytes(), byteArrayOf()), files)
            }
            val manager = RecipeBundles(BundleVerifier(BcRecipeCrypto, SCHEMA_2_MIN_APP, SUPPORTED_RECIPE_SCHEMA, emptyList()),
                FileRecipeStorage(dir.toPath()), source)
            val active = assertIs<BundleResult.Ok<ActiveRecipes>>(manager.state()).value.content
            val url = recipeWebUrl(active, "lidl")
            assertEquals(active.webUrl("penny"), recipeWebUrl(active, "penny"))
            assertEquals(active.webUrl("albert"), recipeWebUrl(active, "albert"))
            assertNull(recipeWebUrl(active, "custom"))
            assertTrue(launchFlyerWeb(url, { seen += it; throw ActivityNotFoundException() }, { seen += it }))
            assertEquals(listOf(active.webUrl("lidl"), active.webUrl("lidl")), seen)
            assertFalse(launchFlyerWeb(url, { throw ActivityNotFoundException() }, { throw ActivityNotFoundException() }))
        } finally { dir.deleteRecursively() }
    }
}
