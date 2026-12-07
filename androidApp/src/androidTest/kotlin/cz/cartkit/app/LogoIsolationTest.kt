package cz.cartkit.app

import android.app.Application
import android.content.SharedPreferences
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.CardLogos
import cz.cartkit.app.cards.IsolatedLogoTransport
import cz.cartkit.app.lists.ListStorageRule
import kotlinx.coroutines.flow.first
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

    @Test fun isolatedLogoRefreshNeverOpensProductionSourcePreferences() {
        val app = object : Application() {
            init { attachBaseContext(ui.activity.application) }
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
                check(name != "recipe-logo-sources") { "Production logo preferences accessed" }
                return super.getSharedPreferences(name, mode)
            }
        }
        val logos = CardLogos(app, IsolatedLogoTransport(), storage.repo)
        logos.close()
    }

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

    @Test fun enabledLogosRecordAnOfflineAttemptWithoutCreatingAFile() {
        val app: Application = ui.activity.application
        val transport = CardStorage.logos(app).transport as IsolatedLogoTransport
        val key = booleanPreferencesKey("web_logos")
        val previous = runBlocking { app.appearanceStore.data.first()[key] }
        try {
            runBlocking { app.appearanceStore.edit { it[key] = true } }
            synchronized(CardStorage) {
                val store = storage.repo.createStore("U Javoru", 0xff317567)
                storage.repo.editStore(store.id) { it.copy(chainId = "lidl") }
                storage.repo.createCard(store.id, "001", "CODE_128", "001")
                CardStorage.changed()
            }
            ui.waitUntil(10_000) {
                transport.calls >= 1 && synchronized(CardStorage) {
                    storage.repo.logoRecord("lidl")?.connectionFailures == 1L
                }
            }
            assertNull(synchronized(CardStorage) { storage.repo.logoRecord("lidl")?.path })
            assertFalse(storage.root.resolve("logos").walkTopDown().any { it.isFile })
        } finally {
            runBlocking { app.appearanceStore.edit {
                if (previous == null) it.remove(key) else it[key] = previous
            } }
        }
    }
}
