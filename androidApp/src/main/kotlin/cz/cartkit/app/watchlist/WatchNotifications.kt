package cz.cartkit.app.watchlist

import android.Manifest
import android.app.*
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
import cz.cartkit.app.nav.OPEN_WATCHLIST
import cz.cartkit.shared.watch.WatchNotice

internal class WatchNotifications(private val context: Context) {
    private val manager get() = NotificationManagerCompat.from(context)
    fun channel() = manager.createNotificationChannel(NotificationChannel("watchlist",
        context.getString(R.string.watch_title), NotificationManager.IMPORTANCE_DEFAULT))

    fun enabled() = manager.areNotificationsEnabled() &&
        manager.getNotificationChannel("watchlist")?.importance != NotificationManager.IMPORTANCE_NONE &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED)

    fun intent() = Intent(context, MainActivity::class.java).setAction(OPEN_WATCHLIST)
        .setData(Uri.parse("cartkit://watchlist/hits"))

    fun build(notice: WatchNotice): Notification {
        fun builder() = NotificationCompat.Builder(context, "watchlist").setSmallIcon(R.drawable.ic_reminder)
        val public = builder().setContentTitle(context.getString(R.string.watch_notice_public)).build()
        return builder().setContentTitle(context.getString(R.string.watch_title))
            .setContentText(context.resources.getQuantityString(R.plurals.watch_notice_count,
                notice.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), notice.count))
            .setContentIntent(PendingIntent.getActivity(context, 0, intent(), PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(public).setSilent(notice.silent).build()
    }

    fun cancel() = manager.cancel("watchlist", 1)

    fun send(notice: WatchNotice) {
        channel()
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED) return
        if (enabled()) try {
            manager.notify("watchlist", 1, build(notice))
        } catch (_: SecurityException) {
            // Permission may be revoked between the permission check and binder call.
        }
    }
}
