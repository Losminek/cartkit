package cz.cartkit.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*
import org.testng.annotations.Test

class AppearanceCorruptionTest {
    private suspend fun open(file: File, check: suspend (DataStore<Preferences>) -> Unit) {
        val job = SupervisorJob()
        val store = PreferenceDataStoreFactory.create(
            corruptionHandler = appearanceCorruption, scope = CoroutineScope(job + Dispatchers.IO)
        ) { file }
        try { check(store) } finally { job.cancelAndJoin() }
    }

    @Test fun missingKeyKeepsDefaultInNewAndThemeOnlyFiles() = runBlocking {
        val dir = Files.createTempDirectory("appearance-default").toFile()
        try {
            val file = dir.resolve("appearance.preferences_pb")
            open(file) {
                assertTrue(readAppearance(it.data.first()).logos)
                it.edit { prefs -> prefs[stringPreferencesKey("mode")] = "DARK" }
            }
            open(file) {
                val appearance = readAppearance(it.data.first())
                assertEquals(Mode.DARK, appearance.mode)
                assertTrue(appearance.logos)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun corruptionDisablesLogosUntilExplicitlyEnabled() = runBlocking {
        val dir = Files.createTempDirectory("appearance-corrupt").toFile()
        try {
            val file = dir.resolve("appearance.preferences_pb")
            file.writeBytes(ByteArray(64) { -1 })
            open(file) { assertFalse(readAppearance(it.data.first()).logos) }
            open(file) {
                assertFalse(readAppearance(it.data.first()).logos)
                it.edit { prefs -> prefs[booleanPreferencesKey("web_logos")] = true }
                assertTrue(readAppearance(it.data.first()).logos)
            }
            open(file) { assertTrue(readAppearance(it.data.first()).logos) }
        } finally { dir.deleteRecursively() }
    }
}
