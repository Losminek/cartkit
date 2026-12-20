package cz.cartkit.app.watchlist

import android.app.Application
import android.content.Intent
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.MainActivity
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.flyers.*
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.nav.OPEN_WATCHLIST
import cz.cartkit.shared.ItemSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.*
import org.junit.rules.*
import org.junit.runner.RunWith

abstract class WatchlistUiFixture {
    internal val ui = createAndroidComposeRule<MainActivity>()
    internal val storage = ListStorageRule()
    internal val app get() = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as Application
    internal lateinit var env: FlyerTestEnvironment
    private val setup = object : ExternalResource() {
        private lateinit var seen: Preferences
        private lateinit var watch: Preferences
        private lateinit var selected: Preferences
        private val old = WatchEngine.flyers
        override fun before() {
            env = FlyerTestEnvironment(app, storage.repo, storage.root, app.seenFlyers)
            WatchEngine.flyers = { env.service }
            runBlocking {
                seen = app.seenFlyers.data.first()
                app.seenFlyers.edit { it.clear() }
                watch = app.watchStore.data.first()
                selected = app.flyerPreferences.data.first()
                app.watchStore.edit { it.clear() }
                app.flyerPreferences.edit { it[selectionKey] = setOf("lidl") }
                env.services.preferences.edit { it[selectionKey] = setOf("lidl") }
            }
        }
        override fun after() {
            WatchEngine.flyers = old
            runBlocking {
                app.seenFlyers.updateData { seen }
                app.watchStore.updateData { watch }
                app.flyerPreferences.updateData { selected }
            }
            env.close()
        }
    }
    @get:Rule val rules: TestRule = RuleChain.outerRule(storage).around(setup).around(ui)
    @Before fun inject() {
        ui.runOnIdle {
            val factory = object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = FlyersViewModel(env.now::get) { env.services } as T
            }
            ViewModelProvider(ui.activity, factory)[FlyersViewModel::class.java]
        }
    }
    internal fun text(id: Int) = app.getString(id)
    internal fun node(match: SemanticsMatcher, step: String = match.description): SemanticsNodeInteraction {
        ui.waitUntil(step, 10_000) {
            ui.onAllNodes(match).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        return ui.onAllNodes(match)[0]
    }
    internal fun tap(id: Int) = node(hasClickAction() and hasText(text(id))).performClick()
    internal fun launchHits() = ui.runOnUiThread {
        ui.activity.startActivity(Intent(ui.activity, MainActivity::class.java)
            .setAction(OPEN_WATCHLIST).putExtra("x", "y"))
    }
}

@RunWith(AndroidJUnit4::class)
class WatchlistScreenTest : WatchlistUiFixture() {
    @Test fun firstWatchPublicationSeedsOnlyTheFirstIssueAndOpeningTheHitMarksTheNext() {
        storage.repo.watch.createTerm("sušenka")
        runBlocking {
            WatchEngine.run(app)
            val seeded = app.seenFlyers.data.first()
            Assert.assertEquals(true, seeded[androidx.datastore.preferences.core.booleanPreferencesKey("baseline/lidl/")])
            val first = storage.repo.flyers.listed("lidl", "").single()
            Assert.assertEquals(first.to, seeded[androidx.datastore.preferences.core.stringPreferencesKey("seen/lidl//${first.from}/${first.id}")])
            env.sourceIds = listOf("second")
            env.now.addAndGet(86_400_000)
            WatchEngine.run(app)
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[FlyersViewModel::class.java] }
        runBlocking { model.read() }
        Assert.assertEquals(setOf("second"), model.state.value.chains.single { it.id == "lidl" }.newIssues)
        launchHits()
        tap(R.string.fs_open)
        node(hasContentDescription(app.getString(R.string.fl_page_desc, 1, 4))).assertExists()
        ui.waitUntil(10_000) { model.state.value.chains.single { it.id == "lidl" }.newIssues.isEmpty() }
    }

    @Test fun searchWatchActionShowsFirstPromptSuccessDuplicateAndLimit() {
        tap(R.string.flyers)
        node(hasTestTag("flyer-list")).assertExists()
        node(hasContentDescription(text(R.string.fl_search_downloaded))).performClick()
        node(hasText(text(R.string.fl_search_help))).assertExists()
        val before = env.requests.toList()
        val field = node(hasSetTextAction())
        field.performTextReplacement("máslo")
        Assert.assertTrue(storage.repo.watch.terms().isEmpty())
        tap(R.string.fl_watch_query)
        node(hasText(text(R.string.watch_prompt))).assertExists()
        tap(R.string.watch_only_open)
        node(hasText(text(R.string.fl_watch_saved))).assertExists()
        Assert.assertEquals("máslo", storage.repo.watch.terms().single().text)
        tap(R.string.fl_watch_query)
        node(hasText(text(R.string.watch_failed))).assertExists()
        node(hasClickAction() and hasText(text(R.string.form_back))).performClick()
        Assert.assertEquals(1, storage.repo.watch.terms().size)
        repeat(49) { storage.repo.watch.createTerm("Term $it") }
        field.performTextReplacement("čaj")
        tap(R.string.fl_watch_query)
        node(hasText(text(R.string.watch_failed))).assertExists()
        Assert.assertEquals(50, storage.repo.watch.terms().size)
        Assert.assertEquals(before, env.requests.toList())
    }

    @Test fun foregroundRefreshWithNotifications() = assertForegroundNotice(true)
    @Test fun foregroundRefreshWithBadgeOnly() = assertForegroundNotice(false)

    private fun assertForegroundNotice(enabled: Boolean) {
        val manager = requireNotNull(app.getSystemService(android.app.NotificationManager::class.java))
        if (enabled && android.os.Build.VERSION.SDK_INT >= 33)
            InstrumentationRegistry.getInstrumentation().uiAutomation.grantRuntimePermission(app.packageName,
                android.Manifest.permission.POST_NOTIFICATIONS)
        try {
            manager.cancel("watchlist", 1)
            ui.waitUntil(10_000) { env.service.onRefreshed != null }
            runBlocking {
                app.watchStore.edit { it[background] = enabled }
                storage.repo.watch.createTerm("sušenka")
                WatchEngine.matchCache(app)
                env.service.refresh("lidl", setOf("lidl"), manual = false)
            }
            ui.waitUntil(10_000) { storage.repo.watch.hits().singleOrNull()?.notifiedAt != null }
            Assert.assertFalse(storage.repo.watch.hits().single().baseline)
            ui.waitUntil(5_000) { manager.activeNotifications.count { it.tag == "watchlist" } == if (enabled) 1 else 0 }
            Assert.assertEquals(1, env.requests.count { "/overview?" in it })
            if (enabled) {
                launchHits()
                ui.waitUntil(10_000) { storage.repo.watch.hits().single().seenAt != null }
                ui.waitUntil(5_000) { manager.activeNotifications.none { it.tag == "watchlist" && it.id == 1 } }
            }
        } finally { manager.cancel("watchlist", 1) }
    }

    @Test fun workerUsesRecentListAndChecksCacheOnSecondPass() = runBlocking {
        ui.waitUntil(10_000) { env.service.onRefreshed != null }
        // Foreground list refresh takes place before any expression exists.
        val observer = env.service.onRefreshed
        var listed = false
        env.service.onRefreshed = { _, _, _ -> listed = true }
        try { env.service.refresh("lidl", setOf("lidl"), manual = false) }
        finally { env.service.onRefreshed = observer }
        Assert.assertTrue(listed)
        env.now.addAndGet(3_600_000L)
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        WatchEngine.matchCache(app)
        app.watchStore.edit { it[background] = true; it[metered] = true }
        try {
            val checks = env.recipeChecks.get()
            val images = env.imageRequests.get()
            WatchEngine.run(app, worker = true)
            val calls = env.requests.toList()
            Assert.assertEquals(1, calls.count { "/overview?" in it })
            Assert.assertEquals(3, calls.size)
            Assert.assertNotNull(storage.repo.watch.contacts().single().lastBackgroundContactAt)
            Assert.assertEquals(1, storage.repo.watch.hits().size)
            WatchEngine.run(app, worker = true)
            Assert.assertEquals(calls, env.requests.toList())
            Assert.assertEquals(checks, env.recipeChecks.get())
            Assert.assertEquals(images, env.imageRequests.get())
        } finally {
            app.getSystemService(android.app.NotificationManager::class.java)?.cancel("watchlist", 1)
        }
    }

    @Test fun preexistingUnreadHitIsNewOnlyOnFirstVisit() {
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        runBlocking { WatchEngine.run(app) }
        Assert.assertNull(storage.repo.watch.hits().single().seenAt)
        launchHits()
        ui.waitUntil(10_000) { storage.repo.watch.hits().single().seenAt != null }
        node(hasText(text(R.string.watch_new))).assertExists()
        ui.activityRule.scenario.recreate()
        node(hasText(text(R.string.watch_new))).assertIsDisplayed()
        tap(R.string.lists)
        launchHits()
        node(hasText(env.productName, substring = true)).assertExists()
        ui.onNodeWithText(text(R.string.watch_new)).assertDoesNotExist()
    }

    @Test fun openingCardExternallyLeavesTheWatchlistVisit() {
        val store = storage.repo.createStore("U řeky", 42)
        storage.repo.editStore(store.id) { it.copy(chainId = "lidl") }
        val card = storage.repo.createCard(store.id, "1234", "NONE", "1234")
        launchHits()
        node(hasText(text(R.string.watch_new_term)), "Open the watchlist before launching the card")
        ui.runOnUiThread { ui.activity.startActivity(cz.cartkit.app.nav.CardLaunch(card.id).intent(app)) }
        node(hasText(card.number), "External intent opens the requested card")
        node(hasText(text(R.string.fl_all)) and hasClickAction(), "Find all flyers on the card").performScrollTo().performClick()
        node(hasText(text(R.string.fl_all_chains)), "Open the list of flyer chains").assertExists()
        ui.onNodeWithText(text(R.string.watch_new_term)).assertDoesNotExist()
    }

    @Test fun staleAddIsRejectedBetweenPublicationAndMatch() = runBlocking {
        val term = storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        WatchEngine.run(app)
        val hit = storage.repo.watch.hits().single()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        val prior = env.service.onRefreshed
        env.service.onRefreshed = null
        try {
            env.service.clearCache()
            env.now.addAndGet(3_600_000L)
            env.service.refresh("lidl", setOf("lidl"), manual = true)
            cz.cartkit.shared.flyer.FlyerItemsLoader(env.service).load(hit.key(),
                cz.cartkit.shared.flyer.ItemsTrigger.USER_FLYER_ACTIONS)
            Assert.assertTrue(storage.repo.watch.hits().isEmpty())
            model.add(hit, term).join()
            Assert.assertTrue(model.error.value)
            Assert.assertTrue(storage.repo.listItems().isEmpty())
            WatchEngine.matchCache(app)
            val current = storage.repo.watch.hits().single()
            Assert.assertEquals(hit.notifiedAt, current.notifiedAt)
            model.add(current, term).join()
            Assert.assertEquals(ItemSource.WATCHLIST, storage.repo.listItems().single().source)
        } finally { env.service.onRefreshed = prior }
    }

    @Test fun firstWindowSurvivesForegroundUntilWorkerChecks() = runBlocking {
        WatchEngine.run(app)
        Assert.assertNull(app.watchStore.data.first()[lastRunAt])
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        app.watchStore.edit { it.setWatchBackground(true, 123L); it[metered] = true }
        WatchEngine.run(app)
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        kotlinx.coroutines.withTimeout(5_000) { model.state.first { it.firstWindow && it.last != null } }
        val foreground = app.watchStore.data.first()
        Assert.assertNotNull(foreground[lastRunAt])
        Assert.assertEquals(123L, foreground[pendingBackgroundSince])
        WatchEngine.run(app, worker = true)
        Assert.assertNull(app.watchStore.data.first()[pendingBackgroundSince])
        kotlinx.coroutines.withTimeout(5_000) { model.state.first { it.ready && !it.firstWindow } }
        storage.repo.watch.recordContact("lidl", System.currentTimeMillis())
        app.watchStore.edit { it.setWatchBackground(false, 124L); it.setWatchBackground(true, 125L) }
        val calls = env.requests.toList()
        WatchEngine.run(app, worker = true)
        Assert.assertEquals(calls, env.requests.toList())
        Assert.assertNull(app.watchStore.data.first()[pendingBackgroundSince])
    }

    @Test fun switchBeforeNoticeKeepsUnannouncedGlobusHit() = runBlocking {
        val repo = storage.repo
        val a = mapOf("globus" to "9001")
        app.flyerPreferences.edit { it[selectionKey] = a.keys }
        repo.selectBranch("globus", "9001", "Testov Sever")
        repo.watch.createTerm("sušenka")
        repo.watch.matchCache(a)
        // Prepare the publication without launching the foreground notification hook.
        kotlinx.coroutines.withContext(cz.cartkit.shared.watch.WatchTransfer({}, {})) {
            env.service.refresh("globus", a.keys, manual = false)
        }
        val flyer = repo.flyers.listed("globus", "9001").single()
        cz.cartkit.shared.flyer.FlyerItemsLoader(env.service).load(
            cz.cartkit.shared.flyer.FlyerKey("globus", "9001", flyer.id),
            cz.cartkit.shared.flyer.ItemsTrigger.USER_FLYER_ACTIONS)
        repo.watch.matchCache(a)
        Assert.assertNull(repo.watch.hits().single().notifiedAt)
        repo.selectBranch("globus", "9002", "Ukázkov")
        WatchEngine.matchCache(app)
        Assert.assertNull(repo.watch.hits().single().notifiedAt)
        repo.selectBranch("globus", "9001", "Testov Sever")
        WatchEngine.matchCache(app)
        Assert.assertNotNull(repo.watch.hits().single().notifiedAt)
    }

    @Test fun firstCheckAfterItsWindowWaitsForAndroid() {
        val hour = java.util.concurrent.TimeUnit.HOURS.toMillis(1)
        storage.repo.watch.createTerm("bezshody", listOf("lidl"))
        runBlocking {
            app.watchStore.edit { it.setWatchBackground(true, watchClock.millis() - 8 * hour) }
        }
        launchHits()
        node(hasText(text(R.string.watch_first))).assertExists()
        runBlocking {
            app.watchStore.edit { it[pendingBackgroundSince] = watchClock.millis() - 12 * hour }
        }
        node(hasText("čeká na provedení systémem", substring = true) or
            hasText("waiting for Android", substring = true)).assertExists()
        ui.onNodeWithText(text(R.string.watch_first)).assertDoesNotExist()
        node(hasText("bezshody") and isToggleable()).performClick()
        ui.waitUntil(10_000) { !storage.repo.watch.terms().single().enabled }
        node(hasText(text(R.string.watch_background)) and isToggleable()).assertIsOn()
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(text(R.string.watch_first_waiting)).fetchSemanticsNodes().isEmpty()
        }
        ui.onNodeWithText(text(R.string.watch_first)).assertDoesNotExist()
    }

    @Test fun createEditDisableDeleteAndUndo() {
        launchHits()
        tap(R.string.watch_new_term)
        val field = node(hasSetTextAction())
        val save = ui.onNodeWithText(text(R.string.card_save))
        save.assertIsNotEnabled()
        field.performTextReplacement("a".repeat(61))
        save.assertIsNotEnabled()
        field.performTextReplacement("máslo")
        ui.onNodeWithText("Lidl").performScrollTo().performClick()
        save.performClick()
        tap(R.string.watch_only_open)
        Assert.assertEquals("lidl", storage.repo.watch.terms().single().chains)
        node(hasContentDescription(app.getString(R.string.watch_edit_for, "máslo")) and hasText(text(R.string.card_edit)) and hasClickAction()).performClick()
        node(hasSetTextAction()).performTextReplacement("máslo Jihlavanka")
        tap(R.string.card_save)
        node(hasText("máslo Jihlavanka") and isToggleable()).performClick()
        ui.waitUntil(10_000) { !storage.repo.watch.terms().single().enabled }
        node(hasContentDescription(app.getString(R.string.watch_delete_for, "máslo Jihlavanka")) and hasText(text(R.string.card_delete)) and hasClickAction()).performClick()
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        ui.onNode(isDialog()).assertDoesNotExist()
        Assert.assertTrue(storage.repo.watch.terms().isEmpty())
        tap(R.string.item_undo)
        node(hasText("máslo Jihlavanka") and isToggleable()).assertIsOff()
        Assert.assertEquals("lidl", storage.repo.watch.terms().single().chains)
        Assert.assertTrue(env.requests.isEmpty())
    }

    private fun deleteButton(term: String) =
        node(hasContentDescription(app.getString(R.string.watch_delete_for, term)) and hasClickAction())

    @Test fun undoFindsTheMatchesAgainWithoutTheNetwork() {
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        runBlocking { WatchEngine.run(app) }
        launchHits()
        node(hasText(env.productName, substring = true)).assertExists()
        ui.waitUntil(10_000) { storage.repo.watch.hits().single().seenAt != null }
        val before = env.requests.toList()
        deleteButton("sušenka").performClick()
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        ui.waitUntil(10_000) { ui.onAllNodesWithText(env.productName, substring = true).fetchSemanticsNodes().isEmpty() }
        env.now.addAndGet(86_400_001) // A watch run would now be allowed to ask the network.
        tap(R.string.item_undo)
        node(hasText(env.productName, substring = true)).assertExists()
        // A watch run shows the matches before it asks the network, and holds the engine until it ends.
        runBlocking { WatchEngine.matchCache(app) }
        Assert.assertEquals(1, storage.repo.watch.hits().size)
        Assert.assertEquals(before, env.requests.toList())
    }

    @Test fun quickDeletionsOfTermsBothRunAndOnlyTheLastOneIsOffered() {
        val (first, second) = listOf("čaj", "káva").map { storage.repo.watch.createTerm(it) }
        launchHits()
        deleteButton("káva")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        ui.runOnIdle {
            model.delete(first)
            model.delete(second)
            model.delete(second)
        }
        ui.waitUntil(10_000) { storage.repo.watch.terms().isEmpty() && model.undo.value?.token?.term == second }
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        tap(R.string.item_undo)
        deleteButton("káva")
        Assert.assertEquals(listOf("káva"), storage.repo.watch.terms().map { it.text })
        Assert.assertFalse(model.error.value)
    }

    @Test fun undoOfATermFromBeforeARestoredBackupIsRefused() {
        val term = storage.repo.watch.createTerm("čaj")
        launchHits()
        deleteButton("čaj")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        ui.runOnIdle {
            // The switch is not shown yet when the deletion comes.
            model.enable(term, false)
            model.delete(term)
        }
        node(hasText(text(R.string.item_undo)) and hasClickAction())
        Assert.assertFalse(model.error.value)
        synchronized(CardStorage) {
            model.finishUndo(requireNotNull(model.undo.value), true)
            storage.repo.restore(storage.repo.preview(storage.repo.snapshot(), true), Uuid.random().toString(), true) {}
            CardStorage.restored()
        }
        node(hasText(text(R.string.undo_changed))).assertIsDisplayed()
        Assert.assertTrue(storage.repo.watch.terms().isEmpty())
    }

    @Test fun undoOfATermRefusedAfterANewerDeletionStillSaysWhy() {
        val second = listOf("čaj", "káva").map { storage.repo.watch.createTerm(it) }.last()
        launchHits()
        deleteButton("čaj").performClick()
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        storage.repo.watch.createTerm("Čaj")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        // The older offer is still on the screen while the newer deletion waits for the storage.
        synchronized(CardStorage) {
            ui.runOnUiThread {
                val offer = requireNotNull(model.undo.value)
                model.delete(second)
                model.finishUndo(offer, true)
            }
        }
        ui.waitUntil(10_000) { model.refusal.value != null && model.undo.value?.token?.term == second }
        ui.waitForIdle()
        if (ui.onAllNodesWithText(text(R.string.undo_term_exists)).fetchSemanticsNodes().isEmpty()) ui.mainClock.advanceTimeBy(11_000)
        node(hasText(text(R.string.undo_term_exists))).assertIsDisplayed()
    }

    @Test fun newerDeletionDoesNotHideWhyTheUndoOfATermWasRefused() {
        val (first, second) = listOf("čaj", "káva").map { storage.repo.watch.createTerm(it) }
        launchHits()
        deleteButton("čaj").performClick()
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        storage.repo.watch.createTerm("Čaj")
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        ui.runOnIdle {
            Assert.assertEquals(first, model.undo.value?.token?.term)
            model.finishUndo(requireNotNull(model.undo.value), true)
            model.delete(second)
        }
        node(hasText(text(R.string.undo_term_exists))).assertIsDisplayed()
        ui.mainClock.advanceTimeBy(11_000)
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        tap(R.string.item_undo)
        ui.waitUntil(10_000) { storage.repo.watch.terms().any { it.text == "káva" } }
    }

    @Test fun expiredOrRefusedUndoOfATermChangesNothing() {
        val term = storage.repo.watch.createTerm("čaj")
        launchHits()
        deleteButton("čaj").performClick()
        node(hasText(text(R.string.watch_deleted))).assertIsDisplayed()
        ui.mainClock.advanceTimeBy(11_000)
        ui.waitUntil(10_000) { ui.onAllNodesWithText(text(R.string.item_undo)).fetchSemanticsNodes().isEmpty() }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        Assert.assertNull(model.undo.value)
        Assert.assertTrue(storage.repo.watch.terms().isEmpty())

        val next = storage.repo.watch.createTerm("káva")
        ui.runOnIdle { model.delete(next) }
        node(hasText(text(R.string.item_undo)) and hasClickAction())
        storage.repo.watch.createTerm("Káva")
        tap(R.string.item_undo)
        node(hasText(text(R.string.undo_term_exists))).assertIsDisplayed()
        ui.onNodeWithText(text(R.string.item_undo)).assertDoesNotExist()
        Assert.assertEquals(listOf("Káva"), storage.repo.watch.terms().map { it.text })
        Assert.assertNotEquals(term.id, storage.repo.watch.terms().single().id)
    }

    @Test fun termDialogPreservesNewAndExistingDraftsAcrossRecreation() {
        launchHits()
        tap(R.string.watch_new_term)
        for (unsupported in listOf("Albert", "Tesco", "dm", "Teta")) {
            ui.onNodeWithText(unsupported).assertDoesNotExist()
        }
        node(hasSetTextAction()).performTextReplacement("máslo")
        ui.onNodeWithText("Lidl").performScrollTo().performClick()
        ui.activityRule.scenario.recreate()
        node(hasSetTextAction()).assertTextContains("máslo")
        ui.onNodeWithText("Lidl").assertIsSelected()
        tap(R.string.card_save)
        tap(R.string.watch_only_open)
        val original = storage.repo.watch.terms().single()
        tap(R.string.card_edit)
        node(hasSetTextAction()).performTextReplacement("máslo Jihlavanka")
        ui.activityRule.scenario.recreate()
        node(hasSetTextAction()).assertTextContains("máslo Jihlavanka")
        tap(R.string.card_save)
        ui.waitUntil(10_000) {
            storage.repo.watch.terms().singleOrNull()?.let {
                it.id == original.id && it.text == "máslo Jihlavanka" && it.chains == "lidl"
            } == true
        }
    }

    @Test fun unfilteredTermWithEmptyFlyerSelectionExplainsMissingSelection() {
        runBlocking { app.flyerPreferences.edit { it[selectionKey] = emptySet() } }
        storage.repo.watch.createTerm("máslo")
        launchHits()
        node(hasText("máslo") and isToggleable()).assertExists()
        ui.onNodeWithText(text(R.string.watch_all)).assertDoesNotExist()
        node(hasText("V Letácích není vybraný žádný řetězec") or hasText("No retailers selected in Flyers")).assertExists()
    }

    @Test fun hitPriceUsesScreenLocaleWhenProcessHasDifferentFormatting() {
        val category = java.util.Locale.Category.FORMAT
        val original = java.util.Locale.getDefault(category)
        val locale = ui.activity.resources.configuration.locales[0]
        try {
            java.util.Locale.setDefault(category, if (locale.language == "cs") java.util.Locale.US else java.util.Locale.forLanguageTag("cs-CZ"))
            storage.repo.watch.createTerm("sušenka", listOf("lidl"))
            launchHits()
            node(hasText(env.productName, substring = true))
            val price = requireNotNull(storage.repo.watch.hits().single().price)
            val formatted = java.text.NumberFormat.getCurrencyInstance(locale).apply {
                currency = java.util.Currency.getInstance("CZK")
            }.format(price)
            node(hasText(formatted, substring = true)).assertExists()
        } finally {
            java.util.Locale.setDefault(category, original)
        }
    }

    @Test fun mixedSelectionNamesAvailableRetailerAndMissingBranch() {
        runBlocking { app.flyerPreferences.edit { it[selectionKey] = setOf("lidl", "globus") } }
        storage.repo.watch.createTerm("máslo")
        launchHits()
        node(hasText(app.getString(R.string.watch_choose_branch, "Globus"))).assertExists()
        node(hasText("Lidl")).assertExists()
        ui.onNodeWithText(text(R.string.watch_all)).assertDoesNotExist()
    }

    @Test fun emptyDiagnosticsHaveNoCopyAction() {
        runBlocking { app.flyerPreferences.edit { it[selectionKey] = emptySet() } }
        launchHits()
        tap(R.string.watch_diag)
        node(hasText(text(R.string.watch_no_diagnostics))).assertExists()
        ui.onNodeWithText(text(R.string.watch_copy_diag)).assertDoesNotExist()
    }

    // Covers scroll anchoring by stable hit key across two completed layouts.
    @Test fun stableHitKeyKeepsScrollPositionWhenAnEarlierHitDisappearsAndReturns() {
        val watch = storage.repo.watch
        repeat(10) { watch.createTerm("kontrola $it", listOf("lidl")) }
        val ordered = watch.terms()
        val earlier = watch.editTerm(ordered[0].id) { it.copy(text = "sušenka") }
        val anchor = watch.editTerm(ordered[1].id) { it.copy(text = "měsíční") }
        runBlocking {
            WatchEngine.run(app)
            // A newly rendered badge changes the height between the hit and our position marker.
            WatchEngine.markSeen(app, storage.repo)
        }
        Assert.assertEquals(mapOf(earlier.id to 1, anchor.id to 1), watch.hits().groupingBy { it.termId }.eachCount())
        launchHits()
        node(hasText(earlier.text) and isToggleable())
        val list = ui.onNode(hasScrollToIndexAction())
        fun awaitAnchorTermIndex(expected: Int) = ui.waitUntil(10_000) {
            val indexForKey = list.fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
            ui.runOnUiThread { indexForKey(anchor.id.toString()) } == expected
        }
        awaitAnchorTermIndex(3)
        list.performScrollToIndex(4) // The second hit is now the first visible item.
        val following = ui.onNode(hasText(ordered[2].text) and isToggleable())
        fun followingTop() = following.assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val top = followingTop()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        for (enabled in listOf(false, true)) {
            val term = watch.terms().first { it.id == earlier.id }
            runBlocking { model.enable(term, enabled).join() }
            awaitAnchorTermIndex(if (enabled) 3 else 2)
            Assert.assertEquals("Earlier hit enabled=$enabled", top, followingTop(), 0f)
        }
    }

    @Test fun duplicateWatchHitKeepsOfferAndWarnsInTarget() {
        env.productPage = 2
        val target = storage.repo.createStoreList("Nákup podle hlídání", null, "lidl", "U stromu", 42)
        val original = storage.repo.createListItem(target.id, env.productName)
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        launchHits()
        tap(R.string.watch_add)
        node(hasText(app.getString(R.string.list_added_duplicate, target.name))).assertIsDisplayed()
        val rows = storage.repo.itemsForList(target.id)
        Assert.assertEquals(2, rows.size)
        Assert.assertTrue(original in rows)
        val added = rows.single { it.source == ItemSource.WATCHLIST }
        Assert.assertEquals(2L, added.flyerPage)
        Assert.assertEquals(storage.repo.watch.hits().single().validTo, added.offerValidTo)
    }

    @Test fun indexedHitOpensPageAndAddsItem() {
        env.productPage = 2
        storage.repo.watch.createTerm("sušenka", listOf("lidl"))
        launchHits()
        node(hasText(text(R.string.watch_new))).assertExists()
        node(hasText(env.productName, substring = true)).assertExists()
        val offer = storage.repo.watch.hits().single()
        val locale = ui.activity.resources.configuration.locales[0]
        val date = java.time.LocalDate.parse(offer.validTo).format(java.time.format.DateTimeFormatter
            .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale))
        node(hasText(app.getString(R.string.watch_until, date))).assertExists()
        Assert.assertNotNull(storage.repo.watch.hits().single().notifiedAt)
        tap(R.string.watch_add)
        ui.waitUntil(10_000) { storage.repo.listItems().isNotEmpty() }
        val row = storage.repo.listItems().single()
        Assert.assertEquals(ItemSource.WATCHLIST, row.source)
        Assert.assertEquals(2L, row.flyerPage)
        tap(R.string.form_back)
        runBlocking { env.service.withViewer(offer.key()) { image(3, 1080) } }
        tap(R.string.fs_open)
        node(hasContentDescription(app.getString(R.string.fl_page_desc, 2, 4))).performTouchInput { swipeLeft() }
        val thirdPage = hasContentDescription(app.getString(R.string.fl_page_desc, 3, 4))
        node(thirdPage).assertExists()
        ui.activityRule.scenario.recreate()
        node(thirdPage).assertIsDisplayed()
        ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
        tap(R.string.lists)
        launchHits()
        ui.waitUntil(10_000) { storage.repo.watch.hits().all { it.seenAt != null } }
        ui.onNodeWithText(text(R.string.watch_new)).assertDoesNotExist()
    }
}
