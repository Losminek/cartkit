package cz.cartkit.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flow
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.testng.annotations.Test

class AppearanceStartTest {
    @Test fun delayedDarkPreferenceIsFirstVisibleAppearance() {
        val scope = CoroutineScope(Job() + Dispatchers.Unconfined)
        val directory = java.nio.file.Files.createTempDirectory("appearance-test-").toFile()
        try {
            val store = PreferenceDataStoreFactory.create(scope = scope) { directory.resolve("test.preferences_pb") }
            runBlocking { store.edit { it[stringPreferencesKey("mode")] = "DARK" } }
            val release = CompletableDeferred<Unit>()
            val state = flow {
                release.await()
                emit(store.data.first())
            }.map(::readAppearance).pendingFirstAppearance(scope)
            assertNull(state.value)
            release.complete(Unit)
            assertEquals(Mode.DARK, runBlocking { kotlinx.coroutines.withTimeout(5000) { state.first { it != null } } }?.mode)
        } finally { scope.cancel(); directory.deleteRecursively() }
    }
}
