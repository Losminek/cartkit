package cz.cartkit.app.reminders.nearby

import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import cz.cartkit.app.committedPreferences
import cz.cartkit.app.reminders.nearbySuggestions
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.testng.annotations.Test

class NearbyPreferenceTest {
    @Test fun subscriberStartingDuringWriteSeesCommittedOptInAndSubsequentOptOut() = duringOptInWrite { store, release ->
        val observed = object : DataStore<Preferences> by store {
            override val data = store.data.onEach { release() }
        }
        observed.nearbySuggestionsEnabled().take(2).collectIndexed { index, enabled ->
            assertEquals(index == 0, enabled, "Opt-in at emission $index")
            if (index == 0) store.edit { it[nearbySuggestions] = false }
        }
    }

    @Test fun oneShotDecisionReadsTheEditAlreadyInProgress() = duringOptInWrite { store, release ->
        val observed = object : DataStore<Preferences> by store {
            // A cold reader gets its snapshot before the writer may finish.
            override val data = store.data.onEach { release() }

            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                release()
                return store.updateData(transform)
            }
        }
        assertEquals(true, observed.committedPreferences()[nearbySuggestions])
    }

    private fun duringOptInWrite(check: suspend (DataStore<Preferences>, () -> Unit) -> Unit) = runBlocking {
        val directory = Files.createTempDirectory("nearby-pref-").toFile()
        val writing = CompletableDeferred<Unit>()
        val finishWrite = CompletableDeferred<Unit>()
        val serializer = object : Serializer<Preferences> {
            override val defaultValue = emptyPreferences()
            override suspend fun readFrom(input: InputStream) = preferencesOf(nearbySuggestions to (input.read() == 1))

            override suspend fun writeTo(t: Preferences, output: OutputStream) {
                val enabled = t[nearbySuggestions] == true
                if (enabled) {
                    writing.complete(Unit)
                    finishWrite.await()
                }
                output.write(if (enabled) 1 else 0)
            }
        }
        val job = SupervisorJob()
        try {
            withTimeout(15_000) {
                val store = DataStoreFactory.create(serializer, scope = CoroutineScope(job + Dispatchers.IO)) {
                    directory.resolve("reminders.preferences_pb")
                }
                store.edit { it[nearbySuggestions] = false }
                val writer = launch { store.edit { it[nearbySuggestions] = true } }
                writing.await()
                check(store) { finishWrite.complete(Unit) }
                writer.join()
            }
        } finally {
            job.cancelAndJoin()
            directory.deleteRecursively()
        }
    }
}
