package cz.cartkit.app.flyers

import android.graphics.Bitmap
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.activity.compose.setContent
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.MainActivity
import cz.cartkit.app.lists.ListStorageRule
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import cz.cartkit.shared.flyer.FlyerItem
import cz.cartkit.shared.flyer.NormRect
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

@org.junit.runner.RunWith(AndroidJUnit4::class)
class FlyerPressTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: org.junit.rules.TestRule = org.junit.rules.RuleChain.outerRule(ListStorageRule()).around(ui)

    @Test fun productIdentityComesFromDownEvenWhenResultsChangeBeforeUp() {
        val first = FlyerItem("Luna", null, null, null, NormRect(0.0, 0.0, 1.0, 1.0), 1)
        var items by mutableStateOf(listOf(first))
        val choices = mutableListOf<OfferSelection>()
        val image = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        ui.runOnIdle {
            ui.activity.setContent {
                BoxWithConstraints(Modifier.size(100.dp)) {
                    SelectablePage(image, IntSize(64, 64), IntSize(constraints.maxWidth, constraints.maxHeight), 1,
                        "Test", false, items, null, {}, {}, { choices.add(it) }, {})
                }
            }
        }
        val page = ui.onNodeWithContentDescription("Test")
        page.performTouchInput { down(center) }
        ui.runOnIdle { items = listOf(first.copy(name = "Mlha")) }
        page.performTouchInput { up() }
        ui.mainClock.advanceTimeBy(600)
        ui.runOnIdle { assertEquals(listOf(productSelection(first)), choices) }
    }
}
