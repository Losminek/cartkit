package cz.cartkit.app.watchlist

import android.app.Notification
import android.app.NotificationManager
import android.content.res.Configuration
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import cz.cartkit.app.HomeNavigation
import cz.cartkit.app.R
import cz.cartkit.app.cards.CardStorage
import cz.cartkit.app.flyers.flyerPreferences
import cz.cartkit.app.flyers.selectionKey
import cz.cartkit.app.lists.ImportPage
import cz.cartkit.app.lists.IncomingList
import cz.cartkit.app.lists.ListImportViewModel
import cz.cartkit.app.lists.ListsViewModel
import cz.cartkit.app.lists.ReturnTo
import cz.cartkit.shared.ListKind
import cz.cartkit.shared.model.Card
import cz.cartkit.shared.model.ShoppingList
import cz.cartkit.shared.watch.WatchNotice
import java.util.Locale
import kotlinx.coroutines.*
import org.junit.Assert
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WatchStoreOffersTest : WatchlistUiFixture() {
    private fun awaitIo(block: suspend () -> Unit) {
        val job = CoroutineScope(Dispatchers.IO).async { block() }
        try {
            ui.waitUntil("IO while Compose is active", 15_000) { job.isCompleted }
            runBlocking { job.await() }
        } finally { job.cancel() }
    }

    private fun back() = ui.activityRule.scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
    private fun row(count: Int) = hasText(app.getString(R.string.watch_store_offers, count)) and hasClickAction()
    private val lidlFilter get() = hasText(app.getString(R.string.watch_store_filter, "Lidl")) and hasClickAction()

    private fun storeDetails(chain: String? = "lidl"): Pair<Card, ShoppingList> = synchronized(CardStorage) {
        val repo = storage.repo
        val store = repo.createStore("U dubu", 0xff317567)
        repo.editStore(store.id) { it.copy(chainId = chain) }
        val card = repo.createCard(store.id, "Detail", "NONE", "Detail")
        val list = repo.createShoppingList("Na pátek", ListKind.STORE, storeId = store.id)
        CardStorage.changed()
        card to list
    }

    private fun openList(list: ShoppingList) {
        tap(R.string.lists)
        node(hasText(list.name) and hasClickAction()).performClick()
        node(hasContentDescription(text(R.string.item_input))).assertExists()
    }

    private fun seedMatches(expression: String = "sušenka", withGlobus: Boolean = false) {
        awaitIo {
            if (withGlobus) {
                val chains = setOf("lidl", "globus")
                storage.repo.selectBranch("globus", "9001", "Testov Sever")
                app.flyerPreferences.edit { it[selectionKey] = chains }
                env.services.preferences.edit { it[selectionKey] = chains }
            }
            storage.repo.watch.createTerm(expression)
            WatchEngine.run(app)
        }
    }

    private fun recreateWatch() {
        // Keep the detail VMs but force HomeNavigation to restore its saved Bundle.
        ui.activityRule.scenario.onActivity { activity ->
            val nav = ViewModelProvider(activity)[HomeNavigation::class.java]
            activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    nav.watch.close()
                    nav.fromCard.value = false
                    nav.fromList.value = null
                    nav.initialized = false
                }
            })
        }
        ui.activityRule.scenario.recreate()
    }

    @Test fun listKeepsCompletedCountWhileReplacementIsIndexedThenHidesZero() {
        val (_, list) = storeDetails()
        env.pageNumbers = listOf(7)
        seedMatches("Sedmá zahrada")
        openList(list)
        node(row(1)).assertIsDisplayed()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        env.sourceIds = listOf("replacement")
        env.pageNumbers = listOf(2)
        env.now.addAndGet(86_400_001)
        val gate = CompletableDeferred<Unit>()
        env.holdActions = gate
        val pass = CoroutineScope(Dispatchers.IO).async { WatchEngine.run(app) }
        try {
            ui.waitUntil("Replacement visible in the DB before indexing finishes", 10_000) {
                model.state.value.hits.isEmpty() && storage.repo.flyers.listed("lidl", "").singleOrNull()?.id == "replacement"
            }
            node(row(1)).assertIsDisplayed()
        } finally {
            gate.complete(Unit)
            awaitIo { pass.await() }
        }
        ui.waitUntil("Completed publication has zero offers", 10_000) { model.state.value.offers["lidl"]?.count == 0 }
        ui.onNode(row(1)).assertDoesNotExist()
    }

    @Test fun unlinkedStoreListHasNoOffersFromOtherStores() {
        val (card, list) = storeDetails(chain = null)
        seedMatches()
        openList(list)
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        ui.waitUntil(10_000) { model.state.value.offers["lidl"]?.count == 1 }
        ui.onNode(row(1)).assertDoesNotExist()
        node(hasContentDescription(app.getString(R.string.list_open_store_card, "U dubu"))).performClick()
        node(hasText(card.number))
        ui.onNode(row(1)).assertDoesNotExist()
    }

    @Test fun branchAndSelectionChangesUpdateAnAlreadyOpenList() {
        val (_, list) = storeDetails("globus")
        seedMatches(withGlobus = true)
        openList(list)
        node(row(1)).assertIsDisplayed()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        storage.repo.selectBranch("globus", "9002", "Ukázkov")
        ui.waitUntil("Watch observer picked up the new branch", 10_000) {
            model.state.value.offers["globus"]?.branch == "9002"
        }
        ui.onNode(row(1)).assertDoesNotExist()
        storage.repo.selectBranch("globus", "9001", "Testov Sever")
        node(row(1)).assertIsDisplayed()
        awaitIo { app.flyerPreferences.edit { it[selectionKey] = setOf("lidl") } }
        ui.waitUntil(10_000) { "globus" !in model.state.value.offers }
        ui.onNode(row(1)).assertDoesNotExist()
    }

    @Test fun sameD33CardAndListVisitsWithAndWithoutOffersHaveIdenticalTrafficAndNoReads() {
        val (card, list) = storeDetails()
        seedMatches(withGlobus = true)
        val watch = storage.repo.watch
        val term = watch.terms().single()
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[WatchlistViewModel::class.java] }
        ui.waitUntil(10_000) { env.service.onRefreshed != null }
        val cardRequests = mutableListOf<List<String>>()
        for (show in listOf(false, true)) {
            awaitIo {
                // Both passes index the same two chains. Only Lidl's local match differs.
                watch.editTerm(term.id) { it.copy(chains = "globus") }
                val lidl = watch.terms().singleOrNull { it.chains == "lidl" }
                val word = if (show) "měsíční" else "broskev"
                if (lidl == null) watch.createTerm(word, listOf("lidl")) else watch.editTerm(lidl.id) { it.copy(text = word) }
                WatchEngine.matchCache(app)
            }
            ui.waitUntil(10_000) { model.state.value.offers["lidl"]?.count == (if (show) 1 else 0) }
            val now = env.now.addAndGet(86_400_001)
            Assert.assertTrue(env.service.decision("lidl", setOf("lidl"), false).allowed)
            val offset = env.requests.size
            val checks = env.recipeChecks.get()
            openList(list)
            if (show) node(row(1)).assertIsDisplayed() else ui.onNode(row(1)).assertDoesNotExist()
            Assert.assertEquals(offset, env.requests.size)
            Assert.assertEquals(checks, env.recipeChecks.get())
            Assert.assertTrue(watch.hits().isNotEmpty() && watch.hits().all { it.seenAt == null })
            node(hasContentDescription(app.getString(R.string.list_open_store_card, "U dubu"))).performClick()
            node(hasText(card.number)).assertExists()
            if (show) node(row(1)).performScrollTo().assertIsDisplayed() else ui.onNode(row(1)).assertDoesNotExist()
            ui.waitUntil("Card's normal D33 refresh and foreground watch hook finish", 10_000) {
                storage.repo.flyers.lastSuccess("lidl", "") == now && env.service.refreshing.value.isEmpty() &&
                    WatchEngine.recounts.value.isEmpty()
            }
            cardRequests += env.requests.drop(offset)
            Assert.assertEquals(checks + 1, env.recipeChecks.get())
            Assert.assertTrue(watch.hits().all { it.seenAt == null })
            back()
            node(hasContentDescription(text(R.string.item_input)))
            back()
            node(hasText(text(R.string.list_new)) and hasClickAction())
        }
        Assert.assertEquals(1, cardRequests.first().count { "/overview?" in it })
        Assert.assertEquals(cardRequests.first(), cardRequests.last())
    }

    @Test fun listToCardWatchRestoresFilterAndBothBackSteps() {
        val (card, list) = storeDetails()
        seedMatches()
        openList(list)
        node(hasContentDescription(app.getString(R.string.list_open_store_card, "U dubu"))).performClick()
        node(row(1)).performScrollTo().performClick()
        node(lidlFilter).assertIsDisplayed()
        recreateWatch()
        node(lidlFilter).assertIsDisplayed()
        back()
        node(hasText(card.number)).performScrollTo().assertIsDisplayed()
        back()
        node(hasText(list.name) and !hasClickAction()).assertIsDisplayed()
        back()
        node(hasText(text(R.string.list_new)) and hasClickAction()).assertExists()
    }

    @Test fun cardToListWatchRestoresFilterAndBothBackSteps() {
        val (card, list) = storeDetails()
        seedMatches()
        node(hasTestTag("card-tile-${card.id}")).performClick()
        node(hasText(list.name) and hasClickAction()).performScrollTo().performClick()
        node(row(1)).performClick()
        node(lidlFilter).assertIsDisplayed()
        recreateWatch()
        node(lidlFilter).assertIsDisplayed()
        back()
        node(hasText(list.name) and !hasClickAction()).assertIsDisplayed()
        back()
        node(hasText(card.number)).performScrollTo().assertIsDisplayed()
        back()
        node(hasTestTag("cards-grid")).assertIsDisplayed()
    }

    @Test fun backDoesNotSubstituteAnotherListOfTheSameStore() {
        val (_, list) = storeDetails()
        val other = storage.repo.createShoppingList("Na sobotu", ListKind.STORE, storeId = list.storeId)
        seedMatches()
        openList(list)
        node(row(1)).performClick()
        node(lidlFilter)
        val lists = ui.runOnIdle { ViewModelProvider(ui.activity)[ListsViewModel::class.java] }
        ui.runOnIdle { lists.open(other.id) }
        ui.waitUntil(10_000) { lists.state.value.current?.list?.id == other.id }
        back()
        node(hasText(text(R.string.watch_title)) and hasClickAction()).assertIsDisplayed()
    }

    @Test fun watchReturnsToTheImportedListBeforeClosingTheShare() {
        val (_, list) = storeDetails()
        seedMatches()
        val imports = ui.runOnIdle { ViewModelProvider(ui.activity)[ListImportViewModel::class.java] }
        ui.runOnIdle { imports.receive(IncomingList.Text("Čaj"), ReturnTo.APP) }
        ui.waitUntil(10_000) { imports.page.value is ImportPage.Preview }
        ui.runOnIdle { imports.confirm(imports.page.value as ImportPage.Preview, list.id) }
        ui.waitUntil(10_000) { imports.page.value == ImportPage.Opened(list.id) }
        node(row(1)).performClick()
        node(lidlFilter).assertIsDisplayed()
        back()
        node(hasText("Čaj")).assertExists()
        Assert.assertEquals(ImportPage.Opened(list.id), imports.page.value)
        back()
        node(hasTestTag("cards-grid")).assertIsDisplayed()
    }

    @Test fun filteredCaptureKeepsOtherChainUnreadAndSilentlyUpdatesExistingNotice() {
        val (_, list) = storeDetails()
        seedMatches(withGlobus = true)
        val notices = WatchNotifications(app)
        val manager = requireNotNull(app.getSystemService(NotificationManager::class.java))
        if (Build.VERSION.SDK_INT >= 33) InstrumentationRegistry.getInstrumentation().uiAutomation
            .grantRuntimePermission(app.packageName, android.Manifest.permission.POST_NOTIFICATIONS)
        fun active() = manager.activeNotifications.singleOrNull { it.tag == "watchlist" && it.id == 1 }?.notification
        fun noticeText(count: Int) = app.resources.getQuantityString(R.plurals.watch_notice_count, count, count)
        val repo = storage.repo
        try {
            notices.send(WatchNotice(2, silent = true))
            ui.waitUntil(5_000) { active()?.extras?.getCharSequence(Notification.EXTRA_TEXT) == noticeText(2) }
            openList(list)
            node(row(1) and hasText(app.getString(R.string.watch_store_unread, 1))).performClick()
            node(lidlFilter)
            val other = repo.watch.hits().single { it.chainId == "globus" }
            ui.waitUntil(10_000) { repo.watch.hits().single { it.chainId == "lidl" }.seenAt != null }
            Assert.assertNull(repo.watch.hits().single { it.chainId == "globus" }.seenAt)
            ui.waitUntil("Existing notification shows the remaining match", 5_000) {
                active()?.extras?.getCharSequence(Notification.EXTRA_TEXT) == noticeText(1)
            }
            Assert.assertTrue(requireNotNull(active()).flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            val otherKey = arrayListOf(other.termId.toString(), other.chainId, other.branchId, other.flyerId, other.hitKey)
            fun otherIndex(): Int {
                val lookup = ui.onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[SemanticsProperties.IndexForKey]
                return ui.runOnUiThread { lookup(otherKey) }
            }
            Assert.assertEquals(-1, otherIndex())
            // Publish another Lidl issue while the same visit is visible.
            env.sourceIds = listOf("second")
            env.now.addAndGet(86_400_001)
            awaitIo { WatchEngine.run(app) }
            ui.waitUntil(10_000) { repo.watch.hits().any { it.chainId == "lidl" && it.flyerId == "second" && it.seenAt != null } }
            Assert.assertNull(repo.watch.hits().single { it.chainId == "globus" }.seenAt)
            val calls = env.requests.toList()
            env.now.addAndGet(86_400_001) // A second watch run would now be allowed by D33.
            node(lidlFilter).performClick()
            ui.waitUntil(10_000) { repo.watch.hits().all { it.seenAt != null } }
            ui.waitUntil(5_000) { active() == null }
            ui.onNode(lidlFilter).assertDoesNotExist()
            ui.waitUntil(10_000) { otherIndex() >= 0 }
            back()
            node(hasText(list.name) and !hasClickAction()).assertIsDisplayed()
            Assert.assertEquals(calls, env.requests.toList())
        } finally { notices.cancel() }
    }

    @Test fun externalWatchAndHeaderAfterTabSelectionStartCleanVisits() {
        val (_, list) = storeDetails()
        seedMatches()
        openList(list)
        node(row(1)).performClick()
        node(lidlFilter)
        launchHits()
        node(hasText(text(R.string.watch_new_term)) and hasClickAction())
        ui.waitUntil(10_000) { ui.onAllNodes(lidlFilter).fetchSemanticsNodes().isEmpty() }
        back()
        node(hasText(text(R.string.watch_title)) and hasClickAction()).assertExists()

        // Manual tab selection while filtered drops the return target too.
        tap(R.string.lists)
        node(row(1)).performClick()
        node(lidlFilter)
        tap(R.string.flyers)
        node(hasText(text(R.string.watch_title)) and hasClickAction()).performClick()
        node(hasText(text(R.string.watch_new_term)))
        ui.onNode(lidlFilter).assertDoesNotExist()
        back()
        node(hasText(text(R.string.watch_title)) and hasClickAction()).assertExists()
    }

    @Test fun offerResourcesFormatTheSameArgumentsInCzechAndEnglish() {
        fun labels(language: String): List<String> {
            val config = Configuration(app.resources.configuration)
            config.setLocale(Locale.forLanguageTag(language))
            val local = app.createConfigurationContext(config)
            return listOf(local.getString(R.string.watch_store_offers, 7), local.getString(R.string.watch_store_unread, 3),
                local.getString(R.string.watch_store_filter, "Obchod"))
        }
        Assert.assertEquals(listOf("Hlídané akce: 7", "Nové: 3", "Obchod · Zrušit filtr"), labels("cs"))
        Assert.assertEquals(listOf("Watched offers: 7", "New: 3", "Obchod · Clear filter"), labels("en"))
    }
}
