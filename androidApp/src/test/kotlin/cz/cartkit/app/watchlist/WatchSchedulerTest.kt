package cz.cartkit.app.watchlist

import androidx.datastore.preferences.core.preferencesOf
import androidx.work.NetworkType
import kotlin.test.*

class WatchSchedulerTest {
    @Test fun cancelOrUpdateFromCurrentTermsAndPreferences() {
        val calls = mutableListOf<NetworkType?>()
        val work = object : WatchWorkPort {
            override fun cancel(name: String) {
                assertEquals("watchlist", name)
                calls.add(null)
            }
            override fun update(name: String, policy: androidx.work.ExistingPeriodicWorkPolicy, schedule: WatchSchedule) {
                assertEquals("watchlist", name)
                assertEquals(androidx.work.ExistingPeriodicWorkPolicy.UPDATE, policy)
                assertEquals(12L, schedule.hours)
                assertEquals(4L, schedule.flex)
                assertTrue(schedule.batteryNotLow)
                calls.add(schedule.network)
            }
        }
        WatchScheduler.plan(preferencesOf(), true, work)
        WatchScheduler.plan(preferencesOf(background to true), false, work)
        WatchScheduler.plan(preferencesOf(background to true), true, work)
        WatchScheduler.plan(preferencesOf(background to true, metered to true), true, work)
        assertEquals(listOf(null, null, NetworkType.UNMETERED, NetworkType.CONNECTED), calls)
    }

    @Test fun watchActionIgnoresExtras() {
        assertEquals(cz.cartkit.app.nav.AppTarget.Watchlist, cz.cartkit.app.nav.appTarget(
            cz.cartkit.app.nav.OPEN_WATCHLIST) { error("extras must stay unread") })
    }
}
