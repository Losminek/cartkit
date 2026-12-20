package cz.cartkit.app

import android.Manifest
import android.app.Activity
import android.app.Application
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.view.KeyEvent
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import cz.cartkit.app.ui.theme.fixedScheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.cards.widget.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.lists.widget.ListWidgetConfigActivity
import cz.cartkit.app.lists.widget.ListWidgetReceiver
import cz.cartkit.app.lists.widget.widgetSnapshot
import cz.cartkit.shared.model.Card
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.uuid.Uuid
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CardWidgetTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext
    private val host = AppWidgetHost(app, 0x4d36)
    private val names = listOf("U Studánky", "Pod Dubem", "Za Mostem", "U Potoka", "Na Vrchu")
    private val cards = mutableListOf<Card>()
    private val storage = ListStorageRule { repo ->
        names.forEachIndexed { index, name ->
            val store = repo.createStore(name, 0xff317567)
            cards += repo.createCard(store.id, "00$index", "CODE_128", "00$index")
        }
        repo.toggleFavorite(cards.last().id)
    }
    private val ui = createEmptyComposeRule()
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(ui)
    @After fun releaseTestHost() { host.deleteHost() }

    private fun bind(provider: Class<*>): Int {
        val id = host.allocateAppWidgetId()
        val automation = instrumentation.uiAutomation
        automation.adoptShellPermissionIdentity(Manifest.permission.BIND_APPWIDGET)
        try {
            assertTrue(AppWidgetManager.getInstance(app).bindAppWidgetIdIfAllowed(id, ComponentName(app, provider)))
        } finally {
            automation.dropShellPermissionIdentity()
        }
        return id
    }

    /** A real caller receives the result and owns the task until the configuration finishes. */
    private fun configure(activity: Class<out ComponentActivity>, widget: Int?,
                          action: String = AppWidgetManager.ACTION_APPWIDGET_CONFIGURE,
                          check: (CompletableFuture<ActivityResult>) -> Unit) {
        val intent = Intent(app, activity).setAction(action)
        if (widget != null) intent.putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widget)
        ActivityScenario.launch(ComponentActivity::class.java).use { host ->
            val result = CompletableFuture<ActivityResult>()
            host.onActivity { caller ->
                val launcher = caller.activityResultRegistry.register("widget-configuration",
                    ActivityResultContracts.StartActivityForResult()) { result.complete(it) }
                launcher.launch(intent)
            }
            check(result)
        }
    }

    private fun CompletableFuture<ActivityResult>.awaitResult() = try {
        get(10, TimeUnit.SECONDS)
    } catch (e: TimeoutException) {
        throw AssertionError("Widget configuration did not return a result to the host within 10 s", e)
    }

    private fun ready(name: String, step: String = "Show widget configuration option '$name'") {
        ui.waitUntil(step, 10_000) {
            ui.onAllNodesWithText(name).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun saveButton(enabled: Boolean): SemanticsNodeInteraction {
        val label = app.getString(R.string.card_save)
        val state = if (enabled) isEnabled() else !isEnabled()
        val matcher = hasText(label) and hasClickAction() and state
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().size == 1 }
        return ui.onNode(matcher)
    }

    @Test fun singleDrawingDistinguishesUnboundDeletedAndUnknown() {
        synchronized(CardStorage) {
            val repo = storage.repo
            val id = cards.first().id
            assertEquals(CardDrawing.Choose, cardWidgetDrawing(repo, null))
            assertEquals(CardDrawing.Tiles(listOf(CardTile(id, names.first(), 0xff317567))), cardWidgetDrawing(repo, id))
            repo.deleteCard(id)
            assertEquals(CardDrawing.Missing(id), cardWidgetDrawing(repo, id))
            val unknown = Uuid.random()
            assertEquals(CardDrawing.Missing(unknown), cardWidgetDrawing(repo, unknown))
        }
    }

    @Test fun eachConfigurationRejectsOtherProvidersAndMissingId() {
        val list = bind(ListWidgetReceiver::class.java)
        val card = bind(CardWidgetReceiver::class.java)
        val favorites = bind(FavoriteCardsWidgetReceiver::class.java)
        for ((activity, id) in listOf(
            CardWidgetConfigActivity::class.java to list, CardWidgetConfigActivity::class.java to favorites,
            ListWidgetConfigActivity::class.java to card, FavoriteCardsConfigActivity::class.java to card,
            FavoriteCardsConfigActivity::class.java to null)) {
            configure(activity, id) { assertEquals(Activity.RESULT_CANCELED, it.awaitResult().resultCode) }
        }
        configure(CardWidgetConfigActivity::class.java, card, Intent.ACTION_VIEW) {
            assertEquals(Activity.RESULT_CANCELED, it.awaitResult().resultCode)
        }
    }

    @Test fun cardAndListConfigurationRenderSavedDarkOrchidPalette() {
        val mode = stringPreferencesKey("mode")
        val palette = stringPreferencesKey("palette")
        val before = runBlocking { app.appearanceStore.data.first() }
        val list = storage.repo.createShoppingList("Výlet")
        val expected = fixedScheme(Palette.ORCHID, true).onSurface.toArgb()
        fun assertTitleInk(label: Int) {
            val title = app.getString(label)
            ready(title)
            val pixels = ui.onNodeWithText(title).captureToImage().toPixelMap()
            assertTrue((0 until pixels.height).any { y -> (0 until pixels.width).any { x -> pixels[x, y].toArgb() == expected } })
        }
        try {
            runBlocking { app.appearanceStore.edit { it[mode] = Mode.DARK.name; it[palette] = Palette.ORCHID.name } }
            configure(ListWidgetConfigActivity::class.java, bind(ListWidgetReceiver::class.java)) { result ->
                assertTitleInk(R.string.widget_select)
                ready(list.name)
                ui.onNodeWithText(list.name).performClick()
                assertEquals(Activity.RESULT_OK, result.awaitResult().resultCode)
            }
            configure(CardWidgetConfigActivity::class.java, bind(CardWidgetReceiver::class.java)) { result ->
                assertTitleInk(CardWidgetKind.SINGLE.choose)
                ready(names.first())
                ui.onNodeWithText(names.first()).performClick()
                assertEquals(Activity.RESULT_OK, result.awaitResult().resultCode)
            }
        } finally {
            runBlocking {
                app.appearanceStore.edit { prefs ->
                    for (key in listOf(mode, palette)) before[key]?.let { prefs[key] = it } ?: prefs.remove(key)
                }
            }
        }
    }

    @Test fun listWidgetOffersActiveListAndHidesItsTemplate() {
        val (list, template) = synchronized(CardStorage) {
            val repo = storage.repo
            val list = repo.createShoppingList("Výlet")
            list to repo.saveAsTemplate(list, "Víkendový základ") { _, _ -> null }
        }
        val id = bind(ListWidgetReceiver::class.java)
        configure(ListWidgetConfigActivity::class.java, id) { result ->
            ready(app.getString(R.string.widget_select), "Launch list widget configuration")
            ready(list.name, "Load the active list into widget configuration")
            ui.onNodeWithText(template.name).assertDoesNotExist()
            ui.onNodeWithText(list.name).performClick()
            assertEquals(Activity.RESULT_OK, result.awaitResult().resultCode)
        }
    }

    @Test fun saveSingleCardAndDeleteBinding() {
        val kind = CardWidgetKind.SINGLE
        val id = bind(kind.receiver)
        configure(CardWidgetConfigActivity::class.java, id) { pending ->
            ready(names.first())
            ui.onNodeWithText(names.first()).performClick()
            val result = pending.awaitResult()
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(id, requireNotNull(result.data).getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        }
        val prefs = kind.preferences(app)
        assertEquals(cards.first().id.toString(), prefs.getString(id.toString(), null))
        host.deleteAppWidgetId(id)
        ui.waitUntil(10_000) { !prefs.contains(id.toString()) }
    }

    @Test fun limitOrderReconfigurationCancellationAndDeletion() {
        val kind = CardWidgetKind.FAVORITES
        val id = bind(kind.receiver)
        val prefs = kind.preferences(app)
        val key = id.toString()
        val order = listOf(3, 0, 4, 1)
        configure(FavoriteCardsConfigActivity::class.java, id) { pending ->
            ready(names.first())
            saveButton(enabled = false).assertIsNotEnabled()
            order.forEach { ui.onNodeWithText(names[it]).performClick() }
            ui.onNodeWithText(names[2]).assertIsNotEnabled()
            saveButton(enabled = true).performClick()
            val result = pending.awaitResult()
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(id, requireNotNull(result.data).getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, 0))
        }
        val original = order.map { cards[it].id }
        assertEquals(original, kind.parse(prefs.getString(key, null)))
        synchronized(CardStorage) { storage.repo.deleteCard(original.first()); CardStorage.changed() }
        configure(FavoriteCardsConfigActivity::class.java, id) { pending ->
            ready(names.first())
            order.drop(1).forEach { ui.onNodeWithText(names[it]).assertIsOn() }
            ui.onNodeWithText(names[3]).assertDoesNotExist()
            ui.onNodeWithText(names[2]).performClick()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertEquals(Activity.RESULT_CANCELED, pending.awaitResult().resultCode)
        }
        assertEquals(original, kind.parse(prefs.getString(key, null)))
        configure(FavoriteCardsConfigActivity::class.java, id) { pending ->
            ready(names.first())
            ui.onNodeWithText(names[2]).performClick()
            saveButton(enabled = true).performClick()
            assertEquals(Activity.RESULT_OK, pending.awaitResult().resultCode)
        }
        assertEquals(original.drop(1) + cards[2].id, kind.parse(prefs.getString(key, null)))
        host.deleteAppWidgetId(id)
        ui.waitUntil(10_000) { !prefs.contains(key) }
    }

    @Test fun emptyConfigurationCannotSave() {
        synchronized(CardStorage) { cards.forEach { storage.repo.deleteCard(it.id) }; CardStorage.changed() }
        val id = bind(FavoriteCardsWidgetReceiver::class.java)
        configure(FavoriteCardsConfigActivity::class.java, id) { pending ->
            ready(app.getString(R.string.m6_add_first))
            saveButton(enabled = false).assertIsNotEnabled()
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertEquals(Activity.RESULT_CANCELED, pending.awaitResult().resultCode)
        }
        assertFalse(CardWidgetKind.FAVORITES.preferences(app).contains(id.toString()))
    }

    @Test fun replacingBackupHidesMissingTilesAndRestoringTheirIdsRecoversOrder() {
        val single = bind(CardWidgetReceiver::class.java)
        val favorites = bind(FavoriteCardsWidgetReceiver::class.java)
        val selection = listOf(cards[2].id, cards[0].id)
        val singlePrefs = CardWidgetKind.SINGLE.preferences(app)
        val multiPrefs = CardWidgetKind.FAVORITES.preferences(app)
        synchronized(CardStorage) {
            assertTrue(singlePrefs.edit().putString(single.toString(), selection.first().toString()).commit())
            assertTrue(multiPrefs.edit().putString(favorites.toString(), selection.joinToString(",")).commit())
            val repo = storage.repo
            val original = repo.snapshot()
            val replacement = original.copy(cards = original.cards.map { it.copy(id = Uuid.random()) })
            fun restore(data: cz.cartkit.shared.backup.DataSnapshot) {
                repo.restore(repo.preview(data, true), Uuid.random().toString(), true) {}
                CardStorage.restored()
            }
            val application = app.applicationContext as Application
            restore(replacement)
            val beforeDrawing = repo.snapshot()
            val missing = widgetSnapshot(application)
            assertEquals(CardDrawing.Missing(selection.first()), missing.single.getOrThrow()[single])
            assertEquals(CardDrawing.Missing(selection.first()), missing.favorites.getOrThrow()[favorites])
            assertEquals(selection.joinToString(","), multiPrefs.getString(favorites.toString(), null))
            assertEquals(beforeDrawing, repo.snapshot())
            restore(original)
            val back = widgetSnapshot(application)
            val shown = back.favorites.getOrThrow().getValue(favorites) as CardDrawing.Tiles
            assertEquals(selection, shown.cards.map { it.id })
        }
    }
}
