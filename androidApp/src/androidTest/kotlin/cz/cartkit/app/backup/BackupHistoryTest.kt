package cz.cartkit.app.backup

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.shared.card.PhotoFiles
import cz.cartkit.shared.card.PhotoGroup
import cz.cartkit.shared.card.PhotoSlot
import androidx.datastore.preferences.core.edit
import java.io.IOException
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.zip.ZipFile
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BackupHistoryTest {
    @get:Rule internal val storage = ListStorageRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app get() = instrumentation.targetContext.applicationContext as Application
    private val stamp = 1_798_000_000_000L

    private fun export(model: BackupViewModel, catima: Boolean = false, failOutput: Boolean = false,
                       record: suspend (Long) -> Unit): TransferState {
        var closed = false
        instrumentation.runOnMainSync {
            model.export(catima, { zip ->
                ZipFile(zip).use { assertTrue(it.entries().hasMoreElements()) }
                if (failOutput) throw IOException("close")
                closed = true
            }, {
                assertTrue(Thread.holdsLock(CardStorage))
                stamp
            }, {
                assertTrue(closed)
                record(it)
            })
        }
        return runBlocking { withTimeout(10_000) { model.state.first { !it.busy } } }
    }

    @Test fun onlySuccessfulFullDocumentsRecordSnapshotTimeEvenIfAPhotoWasOmitted() {
        val model = BackupViewModel(app)
        val recorded = mutableListOf<Long>()
        fun run(catima: Boolean = false, failOutput: Boolean = false) =
            export(model, catima, failOutput) { recorded += it }
        assertEquals(R.string.transfer_failed, run(failOutput = true).message)
        assertTrue(recorded.isEmpty())
        assertEquals(R.string.export_complete, run(catima = true).message)
        assertTrue(recorded.isEmpty())
        assertEquals(R.string.export_complete, run().message)
        assertEquals(listOf(stamp), recorded)
        val failure = export(model) { throw IOException("history") }
        assertEquals(R.string.export_complete, failure.message)

        val shop = storage.repo.createStore("U řeky", 42)
        val card = storage.repo.createCard(shop.id, "1234", "CODE_128", "1234")
        val files = PhotoFiles(storage.root)
        val broken = storage.root.resolve("broken.jpg").apply { writeText("broken") }
        val front = files.publish(PhotoGroup.CARD, card.id, PhotoSlot.FRONT, broken, broken)
        storage.repo.editCard(card.id) { it.copy(frontPhotoPath = front) }
        val omitted = run()
        assertEquals(R.string.export_omitted_photos, omitted.message)
        assertEquals(1, omitted.omittedPhotos)
        assertEquals(listOf(stamp, stamp), recorded)
    }

    @Test fun historyPersistsOutsideTheArchiveAndRestoreKeepsTheLocalDate() = runBlocking {
        val model = BackupViewModel(app)
        val prior = app.backupHistory.data.first()
        val document = storage.root.resolve("test.zip")
        suspend fun idle() = withTimeout(10_000) { model.state.first { !it.busy } }
        try {
            app.backupHistory.edit { it.remove(lastFullBackup) }
            instrumentation.runOnMainSync { model.export(false, { it.copyTo(document) }, now = { stamp }) }
            assertEquals(R.string.export_complete, idle().message)
            assertEquals(stamp, app.backupHistory.data.first()[lastFullBackup])
            ZipFile(document).use { zip ->
                assertEquals(setOf("manifest.json", "data.json"), zip.entries().asSequence().map { it.name }.toSet())
                for (entry in zip.entries()) assertFalse(zip.getInputStream(entry).bufferedReader().use { it.readText() }.contains(stamp.toString()))
            }
            app.backupHistory.edit { it[lastFullBackup] = 123L }
            instrumentation.runOnMainSync { model.read(false) { document.inputStream() } }
            assertNotNull(idle().preview)
            instrumentation.runOnMainSync { model.confirm(true) }
            assertEquals(R.string.import_complete, idle().message)
            assertEquals(123L, app.backupHistory.data.first()[lastFullBackup])
        } finally { app.backupHistory.updateData { prior } }
        Unit
    }

    @Test fun missingHistoryWarnsOnlyForLiveCardsOrLists() = runBlocking {
        val prior = app.backupHistory.data.first()
        try {
            app.backupHistory.edit { it.remove(lastFullBackup) }
            val model = BackupViewModel(app)
            val clock = Clock.systemUTC()
            suspend fun warning(): Boolean {
                val (stamp, hasData) = withTimeout(5_000) { model.history.first() }
                return backupAge(stamp, hasData, clock).warning
            }
            assertFalse(warning())
            val shop = storage.repo.createStore("U řeky", 42)
            val card = storage.repo.createCard(shop.id, "1234", "NONE", "1234")
            assertTrue(warning())
            storage.repo.deleteCard(card.id)
            assertFalse(warning())
            val list = storage.repo.createShoppingList("Výlet")
            assertTrue(warning())
            storage.repo.deleteShoppingList(list.id)
            assertFalse(warning())
        } finally { app.backupHistory.updateData { prior } }
        Unit
    }

    @Test fun filenamesUseThePhoneDateAndTheUiLanguage() {
        val clock = Clock.fixed(Instant.parse("2026-12-31T23:05:00Z"), ZoneId.of("Europe/Prague"))
        for ((language, prefix) in listOf("cs" to "zaloha", "en" to "backup")) {
            val config = Configuration(app.resources.configuration).apply { setLocale(Locale.forLanguageTag(language)) }
            val context = app.createConfigurationContext(config)
            assertEquals("cartkit-$prefix-2027-01-01.zip", backupFileName(context, false, clock))
            assertEquals("catima-2027-01-01.zip", backupFileName(context, true, clock))
        }
    }

    @Test fun ageUsesLocalCalendarDaysAcrossDstAndClampsFutureDates() {
        val zone = ZoneId.of("Europe/Prague")
        val now = java.time.ZonedDateTime.of(2026, 4, 1, 0, 5, 0, 0, zone)
        val clock = Clock.fixed(now.toInstant(), zone)
        for (days in listOf(29L, 30L, 31L, -2L)) {
            val time = now.minusDays(days).withHour(23).toInstant().toEpochMilli()
            assertEquals(BackupAge(days.coerceAtLeast(0), days > 30), backupAge(time, true, clock))
        }
    }
    @Test fun corruptHistoryCanRecordTheNextFullExport() = runBlocking {
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = storage.root
        }
        val file = context.preferencesDataStoreFile("backup-history")
        file.parentFile!!.mkdirs()
        file.writeBytes(ByteArray(64) { -1 })
        suspend fun open(block: suspend (DataStore<Preferences>) -> Unit) {
            val job = SupervisorJob()
            val store = backupHistoryPreferences(CoroutineScope(job + Dispatchers.IO)).getValue(context, Context::backupHistory)
            try { block(store) } finally { job.cancelAndJoin() }
        }
        var saved = false
        open { store ->
            assertEquals(R.string.export_complete, export(BackupViewModel(app)) { stamp ->
                store.edit { it[lastFullBackup] = stamp }
                saved = true
            }.message)
            assertTrue(saved)
        }
        open { store -> assertEquals(stamp, store.data.first()[lastFullBackup]) }
    }

    @Test fun cancellationAfterDocumentCloseStillRecordsTheSnapshotTime() = runBlocking {
        val model = BackupViewModel(app)
        val recorded = CompletableDeferred<Long>()
        instrumentation.runOnMainSync {
            model.export(false, { zip ->
                ZipFile(zip).use { assertTrue(it.entries().hasMoreElements()) }
                model.viewModelScope.cancel()
            }, now = { stamp }, record = {
                currentCoroutineContext().ensureActive()
                recorded.complete(it)
            })
        }
        withTimeout(5_000) { model.state.first { !it.busy } }
        assertTrue(recorded.isCompleted)
        assertEquals(stamp, recorded.await())
    }

}
