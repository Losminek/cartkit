package cz.cartkit.app

import android.content.Intent
import cz.cartkit.app.nav.CardLaunch
import cz.cartkit.app.nav.OPEN_QUICK_CARD
import kotlin.test.*
import org.testng.annotations.Test

class CardTileIntentTest {
    @Test fun opensOnlyQuickCardInNewTask() {
        val launch = CardLaunch()
        assertEquals(MainActivity::class.java, launch.activity)
        assertEquals(OPEN_QUICK_CARD, launch.action)
        assertEquals(Intent.FLAG_ACTIVITY_NEW_TASK, launch.flags)
        assertTrue(launch.extras.isEmpty())
    }
}
