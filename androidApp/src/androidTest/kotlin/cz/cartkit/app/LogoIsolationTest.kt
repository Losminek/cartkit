package cz.cartkit.app

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.lists.ListStorageRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogoIsolationTest {
    private val storage = ListStorageRule()
    private val ui = createAndroidComposeRule<MainActivity>()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)

    @Test fun isolatedFlyerRefreshUsesAnOfflinePortAndSkipsRecipeChecks() {
        val recipes = CardStorage.recipes(ui.activity.application)
        assertNull(recipes.scheduler())
        val service = requireNotNull(recipes.flyers())
        val outcome = runBlocking { service.refresh("lidl", setOf("lidl"), manual = true) }
        val result = (outcome as cz.cartkit.shared.flyer.RefreshOutcome.Finished).result as
            cz.cartkit.shared.flyer.FlyerResult.Failure
        assertEquals(cz.cartkit.shared.flyer.FailureKind.NETWORK, result.kind)
        assertFalse(result.contacted)
        assertNull(storage.repo.flyers.state("lidl").lastContact)
    }
}
