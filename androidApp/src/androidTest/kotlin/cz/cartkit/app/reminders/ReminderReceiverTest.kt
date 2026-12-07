package cz.cartkit.app.reminders

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ActivityScenario
import cz.cartkit.app.MainActivity
import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.nav.OPEN_CARD
import cz.cartkit.shared.reminder.ReminderNotice
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.R
import cz.cartkit.app.backup.BackupViewModel
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.media.TransferPhotoCodec
import cz.cartkit.app.notify.CHANNEL
import cz.cartkit.app.notify.Notifications
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.backup.NativeZipFormat
import cz.cartkit.shared.model.Reminder
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReminderReceiverTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext as Application
    private val nine = Instant.parse("2026-03-23T09:00:00Z")
    private val now = nine.plusSeconds(300)
    private val name = "U dubu"
    private val item = "Fiktivní položka"
    @get:Rule internal val storage = ListStorageRule { repo ->
        val store = repo.createStore(name, 42)
        val list = repo.createShoppingList("Víkend", ListKind.STORE, store.id)
        repo.createListItem(list.id, item)
        repo.createCard(store.id, "1", "NONE", "1")
    }
    private val cursor = AtomicReference(ReminderCheckpoint())
    private val alarms = CopyOnWriteArrayList<Instant?>()
    private val posts = CopyOnWriteArrayList<Uuid>()
    private var postToSystem = false
    private val manager get() = requireNotNull(app.getSystemService(NotificationManager::class.java))
    private var priorHook: (() -> Unit)? = null
    private val originalClock = ReminderRuntime.clock

    @Before fun installEngine() {
        val engine = ReminderEngine(shoppingSource(storage.repo), { now }, { ZoneOffset.UTC },
            ReminderNotifier { id, title, notice ->
                posts.add(id)
                if (postToSystem) Notifications(app).send(id, title, notice)
            }, ReminderScheduler(AlarmPort { alarms.add(it) }), object : ReminderState {
                override suspend fun read() = cursor.get()
                override suspend fun write(checkpoint: ReminderCheckpoint) = cursor.set(checkpoint)
            })
        synchronized(CardStorage) {
            priorHook = CardStorage.onRestored
            ReminderRuntime.testEngine = engine
            ReminderRuntime.clock = { now }
        }
        runBlocking { ReminderRuntime.run(app) }
        resetCursor()
    }

    private fun resetCursor() {
        cursor.set(ReminderCheckpoint(nine.minusSeconds(3600).toEpochMilli()))
        alarms.clear()
    }

    @After fun reset() {
        synchronized(CardStorage) {
            ReminderRuntime.testEngine = null
            ReminderRuntime.clock = originalClock
            CardStorage.onRestored = priorHook
        }
        if (postToSystem) posts.forEach { manager.cancel(it.toString(), 1) }
    }

    private fun oldRule(): Reminder {
        val stamp = nine.minus(Duration.ofDays(30)).toEpochMilli()
        return Reminder(Uuid.random(), stamp, stamp, null, 1, storage.repo.stores().single().id, 1, 540, true)
    }

    private fun restoreArchive(replace: Boolean) = runBlocking {
        val rule = oldRule()
        val snapshot = storage.repo.snapshot().copy(reminders = listOf(rule))
        val zip = storage.root.resolve("rules.zip")
        NativeZipFormat(TransferPhotoCodec, Clock.System).export(snapshot, storage.root, storage.root, zip, "test", false)
        val backup = BackupViewModel(app)
        instrumentation.runOnMainSync { backup.read(Uri.fromFile(zip), false) }
        val preview = withTimeout(10_000) { backup.state.first { !it.busy } }
        assertNotNull(preview.preview)
        instrumentation.runOnMainSync { backup.confirm(replace) }
        val result = withTimeout(10_000) { backup.state.first { !it.busy } }
        assertEquals(R.string.import_complete, result.message)
        assertEquals(listOf(rule), storage.repo.reminders())
        assertEquals(emptyList<Uuid>(), posts.toList())
        assertEquals(now.toEpochMilli(), cursor.get().checked)
        assertEquals(listOf(nine.plus(Duration.ofDays(7))), alarms.toList())

        // Control with the same imported revision and no restore fence.
        resetCursor()
        ReminderRuntime.run(app)
        assertEquals(listOf(rule.id), posts.toList())
    }

    @Test fun replacementDoesNotPostPastTerm() = restoreArchive(true)
    @Test fun mergeDoesNotPostPastTerm() = restoreArchive(false)

    @Test fun onlyMatchingReminderActionDismissesItsOwnNotification() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(app.packageName,
            Manifest.permission.POST_NOTIFICATIONS)
        val list = Uuid.random()
        val card = Uuid.random()
        val other = Uuid.random()
        val rule = Uuid.random()
        postToSystem = true
        posts.addAll(listOf(other, rule))
        val notifier = Notifications(app)
        fun post(id: Uuid) = notifier.send(id, name, ReminderNotice(list, 1, card))
        fun visible(id: Uuid) = manager.activeNotifications.any { it.tag == id.toString() && it.id == 1 }
        fun open(action: String, uri: String) {
            val intent = Intent(app, MainActivity::class.java).setAction(action).setData(Uri.parse(uri))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<MainActivity>(intent).use { it.onActivity { } }
        }
        post(other)
        for ((action, path) in listOf(OPEN_LIST to "list", OPEN_CARD to "card")) {
            post(rule)
            withTimeout(5_000) { while (!visible(rule) || !visible(other)) delay(25) }
            val uri = "cartkit://reminder/$rule/$path"
            open(if (action == OPEN_LIST) OPEN_CARD else OPEN_LIST, uri)
            assertTrue(visible(rule))
            open(action, uri)
            withTimeout(5_000) { while (visible(rule)) delay(25) }
            assertTrue(visible(other))
        }
    }

    @Test fun explicitDueBroadcastPostsPrivateNotificationAndRearms() = runBlocking {
        val rule = oldRule()
        val repo = storage.repo
        repo.restore(repo.preview(repo.snapshot().copy(reminders = listOf(rule)), false), "fixture") {}
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(app.packageName,
            Manifest.permission.POST_NOTIFICATIONS)
        postToSystem = true
        app.sendBroadcast(Intent(app, ReminderReceiver::class.java).setAction(REMINDER_DUE))
        withTimeout(10_000) {
            while (alarms.lastOrNull() != nine.plus(Duration.ofDays(7)) ||
                manager.activeNotifications.none { it.tag == rule.id.toString() }) delay(25)
        }
        val record = manager.activeNotifications.single { it.tag == rule.id.toString() }
        val note = record.notification
        assertEquals(1, record.id)
        assertEquals(CHANNEL, note.channelId)
        assertEquals(Notification.VISIBILITY_PRIVATE, note.visibility)
        assertTrue(note.flags and Notification.FLAG_AUTO_CANCEL != 0)
        assertEquals(name, note.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertEquals(app.resources.getQuantityString(R.plurals.reminder_remaining, 1, 1),
            note.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(listOf(app.getString(R.string.reminder_open_list), app.getString(R.string.reminder_show_card)),
            note.actions.map { it.title.toString() })
        assertEquals(note.contentIntent, note.actions.first().actionIntent)
        assertNotEquals(note.contentIntent, note.actions.last().actionIntent)
        val public = requireNotNull(note.publicVersion)
        assertEquals(app.getString(R.string.reminder_channel), public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
        assertNull(public.extras.getCharSequence(Notification.EXTRA_TEXT))
        assertTrue(public.actions.isNullOrEmpty())
        for (version in listOf(note, public)) {
            assertNull(version.extras.getString(Notification.EXTRA_TEMPLATE))
            assertFalse(version.extras.toString().contains(item))
        }
        assertEquals(listOf(now.plusSeconds(15 * 60), nine.plus(Duration.ofDays(7))), alarms.toList())
    }
}
