package cz.cartkit.app.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.lists.widget.OPEN_LIST
import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.app.nav.CARD_ID
import cz.cartkit.app.nav.OPEN_CARD
import cz.cartkit.app.reminders.ReminderNotifier
import cz.cartkit.shared.reminder.ReminderNotice
import kotlin.uuid.Uuid

internal const val CHANNEL = "reminders"

internal fun dismissReminderAction(context: Context, intent: Intent) {
    val destination = when (intent.action) {
        OPEN_CARD -> "card"
        OPEN_LIST -> "list"
        else -> return
    }
    val uri = intent.dataString ?: return
    val prefix = "cartkit://reminder/"
    if (uri.length != prefix.length + 36 + 1 + destination.length ||
        !uri.startsWith(prefix) || !uri.endsWith("/$destination")) return
    val tag = canonicalId(uri.substring(prefix.length, prefix.length + 36)) ?: return
    NotificationManagerCompat.from(context).cancel(tag.toString(), 1)
}

internal data class ReminderLink(val action: String, val uri: String, val extra: String, val id: Uuid?) {
    val component = MainActivity::class.java
    val intentFlags = Intent.FLAG_ACTIVITY_NEW_TASK
    val pendingFlags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

    fun pending(context: Context): PendingIntent {
        val intent = Intent(context, component).setAction(action).setData(Uri.parse(uri)).addFlags(intentFlags)
        id?.let { intent.putExtra(extra, it.toString()) }
        return PendingIntent.getActivity(context, 0, intent, pendingFlags)
    }
}

internal data class NoticeContent(val title: String, val text: String, val publicTitle: String,
    val list: ReminderLink, val card: ReminderLink?)

internal fun noticeContent(id: Uuid, storeName: String, notice: ReminderNotice,
    channelTitle: String, remainingText: (Long) -> String): NoticeContent {
    val base = "cartkit://reminder/$id"
    return NoticeContent(storeName, remainingText(notice.remaining), channelTitle,
        ReminderLink(OPEN_LIST, "$base/list", "listId", notice.listId),
        notice.cardId?.let { ReminderLink(OPEN_CARD, "$base/card", CARD_ID, it) })
}

internal class Notifications(private val context: Context) : ReminderNotifier {
    private val manager get() = NotificationManagerCompat.from(context)

    fun channel() {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_DEFAULT))
    }

    fun enabled() = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED)

    fun build(id: Uuid, storeName: String, notice: ReminderNotice): Notification {
        val content = noticeContent(id, storeName, notice, context.getString(R.string.reminder_channel)) { count ->
            context.resources.getQuantityString(R.plurals.reminder_remaining, count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), count)
        }
        val public = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(content.publicTitle)
            .build()
        val open = content.list.pending(context)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_reminder)
            .setContentTitle(content.title)
            .setContentText(content.text)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public)
            .setContentIntent(open)
            .addAction(0, context.getString(R.string.reminder_open_list), open)
            .apply {
                content.card?.let { addAction(0, context.getString(R.string.reminder_show_card), it.pending(context)) }
            }.build()
    }

    override fun send(id: Uuid, storeName: String, notice: ReminderNotice) {
        channel()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        if (enabled()) manager.notify(id.toString(), 1, build(id, storeName, notice))
    }
}
