package cz.cartkit.app.watchlist

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.nav.OPEN_WATCHLIST
import cz.cartkit.shared.watch.WatchNotice
import kotlinx.coroutines.*
import org.junit.*
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatchNotificationsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val manager get() = app.getSystemService(NotificationManager::class.java)!!
    private val notices = WatchNotifications(app)

    @Test fun explicitPrivateNotificationAndReplacement() = runBlocking {
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(app.packageName,
            Manifest.permission.POST_NOTIFICATIONS)
        try {
            val link = notices.intent()
            Assert.assertEquals(MainActivity::class.java.name, link.component?.className)
            Assert.assertEquals(OPEN_WATCHLIST, link.action)
            Assert.assertEquals("cartkit://watchlist/hits", link.dataString)
            Assert.assertNull(link.extras)
            for (count in listOf(1L, 3L)) {
                val expected = app.resources.getQuantityString(R.plurals.watch_notice_count, count.toInt(), count)
                notices.send(WatchNotice(count, silent = true))
                val current = withTimeout(5_000) {
                    var n: Notification?
                    do {
                        delay(25)
                        n = manager.activeNotifications.singleOrNull { it.tag == "watchlist" && it.id == 1 }?.notification
                    } while (n?.extras?.getCharSequence(Notification.EXTRA_TEXT) != expected)
                    requireNotNull(n)
                }
                Assert.assertEquals("watchlist", current.channelId)
                Assert.assertEquals(Notification.VISIBILITY_PRIVATE, current.visibility)
                Assert.assertEquals(app.getString(R.string.watch_title), current.extras.getString(Notification.EXTRA_TITLE))
                Assert.assertEquals(app.getString(R.string.watch_notice_public), current.publicVersion.extras.getString(Notification.EXTRA_TITLE))
                Assert.assertNull(current.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT))
                Assert.assertTrue(current.flags and Notification.FLAG_AUTO_CANCEL != 0)
                if (Build.VERSION.SDK_INT >= 31) Assert.assertTrue(current.contentIntent.isImmutable)
            }
        } finally { manager.cancel("watchlist", 1) }
    }

    // Run separately with the runtime permission revoked before starting instrumentation.
    @Test fun deniedPermissionLeavesTrayEmpty() {
        Assume.assumeTrue(Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
        notices.send(WatchNotice(1, silent = false))
        Assert.assertFalse(notices.enabled())
        Assert.assertFalse(manager.activeNotifications.any { it.tag == "watchlist" })
    }
}
