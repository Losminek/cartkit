package cz.cartkit.app.lists

import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.Appearance
import cz.cartkit.app.ui.theme.NakupyTheme
import java.time.LocalDate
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

    @Test fun priceIsAnnouncedAsExpiredOnTheDayAfterValidityEnds() {
        var today by mutableStateOf(LocalDate.parse("2026-12-10"))
        ui.runOnIdle {
            ui.activity.setContent {
                NakupyTheme(Appearance(), false) { OfferPrice(1990, "2026-12-10", today) }
            }
        }
        val ctx = ui.activity
        val locale = ctx.resources.configuration.locales[0]
        val date = LocalDate.parse("2026-12-10").format(
            java.time.format.DateTimeFormatter.ofPattern(ctx.getString(R.string.fs_date_pattern), locale))
        val until = ctx.getString(R.string.fs_until, date)
        val price = NumberFormat.getCurrencyInstance(locale).apply { currency = Currency.getInstance("CZK") }
            .format(19.90)
        ui.onNodeWithContentDescription(ctx.getString(R.string.fs_valid, price, until)).assertExists()
        ui.runOnIdle { today = LocalDate.parse("2026-12-11") }
        ui.onNodeWithContentDescription(ctx.getString(R.string.fs_expired, price, until)).assertExists()
    }
}
