package cz.cartkit.app.reminders

import android.app.PendingIntent
import android.content.Intent
import cz.cartkit.app.MainActivity
import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.nav.CARD_ID
import cz.cartkit.app.nav.OPEN_CARD
import cz.cartkit.app.notify.noticeContent
import cz.cartkit.shared.reminder.ReminderNotice
import kotlin.test.*
import kotlin.uuid.Uuid
import org.testng.annotations.Test

class ReminderNotificationTest {
    @Test fun actionsAreExplicitImmutableAndCannotCollideBetweenRulesOrDestinations() {
        val rule = Uuid.random()
        val list = Uuid.random()
        val card = Uuid.random()
        val content = noticeContent(rule, "U dubu", ReminderNotice(list, 3, card), "Shopping reminder") { "$it items to buy" }
        assertEquals("U dubu", content.title)
        assertEquals("3 items to buy", content.text)
        assertEquals("Shopping reminder", content.publicTitle)
        assertFalse(content.publicTitle.contains(content.title))
        assertFalse(content.publicTitle.contains("3"))
        val show = assertNotNull(content.card)
        assertEquals(OPEN_LIST, content.list.action)
        assertEquals("listId", content.list.extra)
        assertEquals(list, content.list.id)
        assertEquals(OPEN_CARD, show.action)
        assertEquals(CARD_ID, show.extra)
        assertEquals(card, show.id)
        assertEquals("cartkit://reminder/$rule/list", content.list.uri)
        assertEquals("cartkit://reminder/$rule/card", show.uri)
        for (link in listOf(content.list, show)) {
            assertEquals(MainActivity::class.java, link.component)
            assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, link.intentFlags)
            assertEquals(PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT, link.pendingFlags)
        }
        val overview = noticeContent(Uuid.random(), "U dubu", ReminderNotice(null, 3, null), "Shopping reminder") { "$it items to buy" }
        assertNull(overview.list.id)
        assertNull(overview.card)
        assertNotEquals(content.list.uri, overview.list.uri)
    }
}
