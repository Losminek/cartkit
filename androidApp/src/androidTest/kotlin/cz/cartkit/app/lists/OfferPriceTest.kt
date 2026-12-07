package cz.cartkit.app.lists

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import java.text.NumberFormat
import java.util.Currency
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OfferPriceTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(ListStorageRule()).around(ui)

    @Test fun expiredPriceIsAnnouncedAtPragueMidnight() {
        var now by mutableStateOf("2026-12-10T22:59:59Z")
        ui.runOnIdle { ui.activity.setContent { OfferPrice(1990, "2026-12-10", now) } }
        val ctx = ui.activity
        val locale = ctx.resources.configuration.locales[0]
        val date = java.time.LocalDate.parse("2026-12-10").format(
            java.time.format.DateTimeFormatter.ofPattern(ctx.getString(R.string.fs_date_pattern), locale))
        val until = ctx.getString(R.string.fs_until, date)
        val price = NumberFormat.getCurrencyInstance(locale).apply { currency = Currency.getInstance("CZK") }
            .format(19.90)
        ui.onNodeWithContentDescription(ctx.getString(R.string.fs_valid, price, until)).assertExists()
        ui.runOnIdle { now = "2026-12-10T23:00:00Z" }
        ui.onNodeWithContentDescription(ctx.getString(R.string.fs_expired, price, until)).assertExists()
    }
}
