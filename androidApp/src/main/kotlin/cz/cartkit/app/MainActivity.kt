package cz.cartkit.app

import android.content.res.Configuration
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity

import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import cz.cartkit.app.licenses.LicensesHost
import cz.cartkit.app.cards.CardsScreen
import cz.cartkit.app.cards.CardsViewModel
import cz.cartkit.app.lists.ImportOverlay
import cz.cartkit.app.lists.ImportPage
import cz.cartkit.app.lists.IncomingList
import cz.cartkit.app.lists.ListImportViewModel
import cz.cartkit.app.lists.ReturnTo
import cz.cartkit.app.lists.incomingList
import cz.cartkit.app.lists.ListsScreen
import cz.cartkit.app.lists.ListsViewModel
import cz.cartkit.app.lists.SummaryRow
import cz.cartkit.shared.ListKind
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cz.cartkit.app.watchlist.WatchNavigation
import cz.cartkit.app.watchlist.WatchOffersRow
import cz.cartkit.app.watchlist.WatchReturn
import cz.cartkit.app.watchlist.WatchSource
import cz.cartkit.app.flyers.FlyerListing
import kotlin.uuid.Uuid
import cz.cartkit.app.cards.CardsState
import cz.cartkit.app.cards.Page
import cz.cartkit.app.lists.ListsState
import cz.cartkit.app.lists.widget.canonicalId
import cz.cartkit.app.cards.CardStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import cz.cartkit.app.ui.theme.CartSpacing
import cz.cartkit.app.ui.theme.LocalCartColors
import cz.cartkit.app.ui.theme.cartLining
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.update.availableUpdateDescription
import cz.cartkit.app.update.UpdateBadge
import cz.cartkit.app.update.updateModel
import cz.cartkit.app.nav.appTarget

class MainActivity : ComponentActivity() {
    private val imports by lazy { ViewModelProvider(this)[ListImportViewModel::class.java] }
    private val importedDetail by lazy { ViewModelProvider(this)["imported-detail", ListsViewModel::class.java] }
    private val lists by lazy { ViewModelProvider(this)[ListsViewModel::class.java] }
    private val cards by lazy { ViewModelProvider(this)[CardsViewModel::class.java] }
    private val navigation by lazy { ViewModelProvider(this)[HomeNavigation::class.java] }
    private var shareOnly = false
    private var wasStopped = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dispatch(intent, cold = false)
    }

    private fun leaveImportForNavigation(): Boolean {
        if (imports.page.value == ImportPage.Saving) return false
        if (imports.page.value is ImportPage.Opened) importedDetail.open(null)
        imports.leaveForWidget()
        shareOnly = false
        return true
    }

    @Suppress("DEPRECATION")
    private fun dispatch(intent: Intent, cold: Boolean) {
        cz.cartkit.app.notify.dismissReminderAction(this, intent) // M7 (11)
        when (val target = appTarget(intent.action) { intent.extras?.get(it) }) {
            is AppTarget.CardTarget -> {
                if (leaveImportForNavigation()) {
                    navigation.cancelPendingCardOpen()
                    cards.requestTarget(target, navigation::showCards)
                }
                return
            }
            // M5 (09)
            AppTarget.Watchlist -> {
                if (leaveImportForNavigation()) {
                    navigation.clearCardReturn()
                    navigation.watch.enter()
                    navigation.tab.value = Tab.FLYERS
                }
                return
            }
            AppTarget.NewList -> {
                if (leaveImportForNavigation()) {
                    navigation.clearCardReturn()
                    navigation.tab.value = Tab.LISTS
                    lists.newFromShortcut()
                }
                return
            }
            AppTarget.List, null -> Unit
        }
        if (cold && intent.action == Intent.ACTION_SEND) shareOnly = true
        val input = incomingList(intent)
        val unknown = intent.action != null && intent.action !in setOf(Intent.ACTION_MAIN, Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)
        if (input is IncomingList.Open || (input == IncomingList.None && unknown)) {
            if (!leaveImportForNavigation()) return
            navigation.clearCardReturn()
            navigation.tab.value = Tab.LISTS
            lists.requestWidgetNavigation(input as? IncomingList.Open ?: IncomingList.Open(null))
            return
        }
        if (input == IncomingList.None) {
            if (cold && shareOnly) finish()
            return
        }
        if (imports.page.value is ImportPage.Opened) importedDetail.open(null)
        navigation.cancelPendingCardOpen()
        imports.receive(input, when {
            shareOnly -> ReturnTo.CALLER
            wasStopped -> ReturnTo.BACKGROUND
            else -> ReturnTo.APP
        })
    }

    override fun onStart() {
        super.onStart()
        updateModel().onStart()
        lifecycleScope.launch(Dispatchers.IO) { CardStorage.requestWidgetUpdate(application) }
        cz.cartkit.app.reminders.ReminderRuntime.request(application) // M7 (11)
    }

    override fun onStop() {
        updateModel().onStop(isChangingConfigurations)
        cards.flushDraft()
        wasStopped = true
        super.onStop()
    }

    override fun onPostResume() {
        super.onPostResume()
        wasStopped = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("shareOnly", shareOnly)
        navigation.watch.save(outState)
        outState.putString("homeTab", navigation.tab.value.name)
        outState.putBoolean("homeFromCard", navigation.fromCard.value)
        cards.openDraftId?.let { outState.putString("openCardDraft", it.toString()) }
        navigation.fromList.value?.let {
            outState.putString("homeReturnList", it.list.toString())
            outState.putString("homeReturnCard", it.card.toString())
        }
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // M5 (09). Register local hooks for the visible interval.
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                cz.cartkit.app.watchlist.WatchEngine.localTask { cz.cartkit.app.watchlist.WatchEngine.attach(application) }
            }
        }
        shareOnly = savedInstanceState?.getBoolean("shareOnly") ?: false
        if (!navigation.initialized) {
            savedInstanceState?.getString("homeTab")?.let { navigation.tab.value = Tab.valueOf(it) }
            navigation.fromCard.value = savedInstanceState?.getBoolean("homeFromCard") ?: false
            val list = canonicalId(savedInstanceState?.getString("homeReturnList"))
            val card = canonicalId(savedInstanceState?.getString("homeReturnCard"))
            navigation.fromList.value = if (list != null && card != null) CardReturn(list, card) else null
            navigation.watch.restore(savedInstanceState)
            canonicalId(savedInstanceState?.getString("openCardDraft"))?.let(cards::resume)
            navigation.initialized = true
        }
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            dispatch(intent, cold = true)
            if (isFinishing) return
        }
        setAppearanceContent { appearance, dark, settings ->
            Home(appearance, dark, settings, cards, lists, navigation, imports, { importedDetail }) {
                when (imports.close()) {
                    ReturnTo.CALLER -> finish()
                    ReturnTo.BACKGROUND -> if (!moveTaskToBack(false)) finish()
                    ReturnTo.APP -> Unit
                }
            }
        }
    }
}

internal enum class Tab(val title: Int, val icon: Int, val emptyMessage: Int? = null) {
    CARDS(R.string.cards, R.drawable.ic_cards, R.string.cards_empty),
    LISTS(R.string.lists, R.drawable.ic_lists, R.string.lists_empty),
    FLYERS(R.string.flyers, R.drawable.ic_flyers, R.string.flyers_empty),
    SETTINGS(R.string.settings, R.drawable.ic_settings),
}

internal data class CardReturn(val list: Uuid, val card: Uuid) {
    fun matches(cards: CardsState, lists: ListsState): Boolean {
        val target = lists.current?.list ?: return false
        val sameDetail = cards.selected == card && (cards.page == Page.DETAIL || cards.draft?.original?.id == card)
        return sameDetail && target.id == list && !target.archived && !target.template &&
            cards.rows.any { it.card.id == card && it.store.id == target.storeId }
    }
}

internal class HomeNavigation : androidx.lifecycle.ViewModel() {
    val watch = WatchNavigation()
    val tab = mutableStateOf(Tab.CARDS)
    val fromCard = mutableStateOf(false)
    val fromList = mutableStateOf<CardReturn?>(null)
    var initialized = false

    // Navigation runs on Main. The list worker can still report the old selection after Back.
    private var cardOpenGeneration = 0L

    fun cancelPendingCardOpen() {
        cardOpenGeneration++
    }

    fun cardOpenRequest(source: Tab): () -> Boolean {
        val request = cardOpenGeneration
        return { request == cardOpenGeneration && tab.value == source }
    }

    fun clearCardReturn() {
        watch.close()
        cancelPendingCardOpen()
        fromCard.value = false
        fromList.value = null
    }

    fun showCards() {
        clearCardReturn()
        tab.value = Tab.CARDS
    }
}

@Composable
private fun Home(appearance: Appearance, dark: Boolean, settings: AppearanceViewModel, cards: CardsViewModel, lists: ListsViewModel,
                 navigation: HomeNavigation, imports: ListImportViewModel, importedDetail: () -> ListsViewModel, closeImport: () -> Unit) {
    var tab by navigation.tab
    var expandFlyerSettings by rememberSaveable { mutableStateOf(false) }
    var flyerFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var manualSelection by rememberSaveable { mutableStateOf(false) }
    var fromCard by navigation.fromCard
    val cardNavigation by cards.state.collectAsState()
    val listState by lists.state.collectAsState()
    var fromList by navigation.fromList
    val returnTarget = fromList
    val returnAvailable = returnTarget?.matches(cardNavigation, listState) == true
    androidx.compose.runtime.LaunchedEffect(returnTarget, returnAvailable) {
        if (fromList == returnTarget && returnTarget != null &&
            !returnTarget.matches(cards.state.value, lists.state.value)) {
            fromList = null
        }
    }
    val widgetRequest by lists.widgetNavigation.collectAsState()
    androidx.compose.runtime.LaunchedEffect(widgetRequest) {
        widgetRequest?.let {
            lists.openFromWidget(it)
        }
    }
    val importPage by imports.page.collectAsState()
    val opened = importPage as? ImportPage.Opened
    val activity = androidx.activity.compose.LocalActivity.current as ComponentActivity
    val header = if (opened == null && tab == Tab.CARDS && cardNavigation.page == cz.cartkit.app.cards.Page.DETAIL)
        cardNavigation.rows.find { it.card.id == cardNavigation.selected }?.let { cz.cartkit.shared.card.storeHeader(it.store.colorArgb) }
        else null
    SideEffect {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        bars.isAppearanceLightStatusBars = header?.let { it.ink != 0xffffffffL } ?: !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
    val restore = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            ViewModelProvider(activity)[cz.cartkit.app.backup.BackupViewModel::class.java].read(uri, false)
            tab = Tab.SETTINGS
        }
    }
    fun openStoreWatch(chain: String, source: WatchSource, id: Uuid) {
        navigation.cancelPendingCardOpen()
        navigation.watch.enter(chain, WatchReturn(source, id))
        if (source != WatchSource.IMPORTED_LIST) tab = Tab.FLYERS
    }
    if (opened != null) {
        val detail = importedDetail()
        val state by detail.state.collectAsState()
        var initialized by rememberSaveable(opened.id.toString()) { mutableStateOf(false) }
        androidx.compose.runtime.LaunchedEffect(opened.id) {
            if (!initialized) {
                detail.open(opened.id)
                initialized = true
            }
        }
        androidx.compose.runtime.LaunchedEffect(opened.id, state.current?.list?.id) {
            if (state.current?.list?.id == opened.id && imports.resumeDeferredShare()) detail.open(null)
        }
        val watching = navigation.watch.origin == WatchReturn(WatchSource.IMPORTED_LIST, opened.id)
        val back = {
            if (watching) navigation.watch.close()
            else if (state.dialog != null) detail.dialog(null)
            else { detail.open(null); closeImport() }
        }
        BackHandler(onBack = back)
        Scaffold { insets ->
            Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 16.dp)) {
                if (state.current == null) androidx.compose.material3.TextButton(onClick = back) {
                    Text(stringResource(R.string.form_back))
                }
                if (watching) {
                    cz.cartkit.app.watchlist.WatchHeader(true) {}
                    navigation.watch.Screen()
                } else ListsScreen(detail, imports, appearance.logos, openWatch = { id, chain ->
                    openStoreWatch(chain, WatchSource.IMPORTED_LIST, id)
                }, back = back)
            }
        }
        return
    }
    fun leaveList() {
        navigation.cancelPendingCardOpen()
        when {
            fromCard && listState.selected == null -> { lists.open(null); tab = Tab.CARDS; fromCard = false }
            listState.dialog != null -> lists.dialog(null)
            fromCard -> { lists.open(null); tab = Tab.CARDS; fromCard = false }
            listState.selected != null -> lists.open(null)
            else -> tab = Tab.CARDS
        }
    }
    fun leaveCard() {
        val current = cards.state.value
        if (current.busy) return
        val returnToList = current.page == Page.DETAIL && fromList?.matches(current, lists.state.value) == true
        cards.back()
        if (current.page == Page.DETAIL) {
            fromList = null
            if (returnToList) tab = Tab.LISTS
        }
    }
    BackHandler(enabled = tab != Tab.CARDS || cardNavigation.page != cz.cartkit.app.cards.Page.GRID || cardNavigation.busy) {
        when (tab) {
            Tab.CARDS -> leaveCard()
            Tab.LISTS -> leaveList()
            Tab.FLYERS -> {
                navigation.cancelPendingCardOpen()
                if (navigation.watch.open) {
                    val origin = navigation.watch.origin
                    navigation.watch.close()
                    when (origin?.source) {
                        WatchSource.CARD -> if (cards.state.value.selected == origin.id && cards.state.value.page == Page.DETAIL) tab = Tab.CARDS
                        WatchSource.LIST -> if (lists.state.value.current?.list?.id == origin.id) tab = Tab.LISTS
                        else -> Unit
                    }
                } else tab = Tab.CARDS
            }
            else -> tab = Tab.CARDS
        }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    HomeScaffold(tab, landscape, statusColor = header?.let { Color(it.background) }, select = { destination ->
        navigation.clearCardReturn()
        if (tab == Tab.LISTS && destination != tab) {
            lists.open(null)
        }
        if (destination == Tab.FLYERS) { flyerFilter = null; manualSelection = false }
        tab = destination
    }) {
        val screenPadding = when (tab) {
            Tab.CARDS -> 0.dp
            Tab.LISTS, Tab.SETTINGS -> 16.dp
            Tab.FLYERS -> 16.dp
        }
        Column(Modifier.fillMaxSize().cartLining(LocalCartColors.current.lining).padding(horizontal = screenPadding)) {
            if (tab == Tab.FLYERS) {
                cz.cartkit.app.watchlist.WatchHeader(navigation.watch.open) {
                    navigation.clearCardReturn()
                    navigation.watch.enter()
                }
            } else if (tab != Tab.CARDS && tab != Tab.LISTS) Text(
                stringResource(tab.title), style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 20.dp - screenPadding, vertical = 20.dp).semantics { heading() },
            )
            val message = tab.emptyMessage
            cz.cartkit.app.reminders.nearby.NearbyBanner(
                visible = tab == Tab.CARDS && cardNavigation.page == cz.cartkit.app.cards.Page.GRID,
                openList = {
                    lists.open(it)
                    fromCard = false
                    tab = Tab.LISTS
                },
                openCard = { cards.open(it) },
            ) // M7 (11)
            if (tab == Tab.CARDS) {
                CardsScreen(cards, appearance.cardBrightness, appearance.logos, onDetailBack = ::leaveCard, onRestore = {
                    restore.launch(arrayOf("application/zip", "application/octet-stream", "application/x-zip-compressed"))
                }) { store ->
                    store.chainId?.let { chain ->
                        WatchOffersRow(chain, Modifier.padding(horizontal = CartSpacing.screen)) { selectedChain ->
                            cardNavigation.selected?.let { id -> openStoreWatch(selectedChain, WatchSource.CARD, id) }
                        }
                        val pick = cz.cartkit.app.lists.screenshotPicker(imports, store.id, null)
                        FlyerListing(chain, appearance.logos, screenshot = pick, all = {
                            flyerFilter = it
                            manualSelection = false
                            tab = Tab.FLYERS
                        })
                    }
                    cz.cartkit.app.ui.components.SectionHeader(stringResource(R.string.list_card_section), Modifier.padding(horizontal = CartSpacing.screen))
                    listState.overview.filter { it.list.kind == ListKind.STORE && it.list.storeId == store.id && !it.list.archived }
                        .forEach { summary -> SummaryRow(summary, Modifier.padding(horizontal = CartSpacing.screen), appearance.logos) {
                            lists.open(summary.list.id)
                            fromList = null
                            fromCard = true
                            tab = Tab.LISTS
                        } }
                    androidx.compose.material3.OutlinedButton(modifier = Modifier.padding(horizontal = CartSpacing.screen), onClick = {
                        lists.newForStore(store)
                        fromList = null
                        fromCard = true
                        tab = Tab.LISTS
                    }) { Text(stringResource(R.string.list_new_for, store.name)) }
                }
            } else if (tab == Tab.LISTS) {
                ListsScreen(lists, imports, appearance.logos, cards = cardNavigation.rows, openCard = { list, card ->
                    val target = CardReturn(list, card)
                    val request = navigation.cardOpenRequest(Tab.LISTS)
                    cards.openIfCurrent(card, isCurrent = { detail ->
                        val currentList = lists.state.value
                        request() && imports.page.value == null && currentList.dialog == null &&
                            !currentList.browsingFlyers && target.matches(detail, currentList)
                    }) {
                        fromCard = false
                        fromList = target
                        tab = Tab.CARDS
                    }
                }, openWatch = { id, chain -> openStoreWatch(chain, WatchSource.LIST, id) },
                    cancelPendingCardOpen = navigation::cancelPendingCardOpen, back = ::leaveList)
            } else if (tab == Tab.FLYERS) {
                if (navigation.watch.open) navigation.watch.Screen()
                else FlyerListing(flyerFilter, appearance.logos, imports = imports, searchable = true, openCard = { chain ->
                    cardNavigation.rows.firstOrNull { it.store.chainId == chain }?.let { row ->
                        val request = navigation.cardOpenRequest(Tab.FLYERS)
                        cards.openIfCurrent(row.card.id, isCurrent = { detail ->
                            request() && !navigation.watch.open && imports.page.value == null &&
                                detail.rows.any { it.card.id == row.card.id && it.store.chainId == chain }
                        }, onOpened = navigation::showCards)
                    }
                }, cancelPendingCardOpen = navigation::cancelPendingCardOpen, manualOnOpen = manualSelection,
                    consumed = { manualSelection = false }, clearFilter = {
                        navigation.cancelPendingCardOpen()
                        flyerFilter = null
                    }, openSettings = {
                        navigation.cancelPendingCardOpen()
                        expandFlyerSettings = true
                        tab = Tab.SETTINGS
                    })
            } else if (message != null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(tab.icon), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                        Text(stringResource(message), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                val openFlyers: (String) -> Unit = {
                    flyerFilter = it
                    manualSelection = true
                    tab = Tab.FLYERS
                }
                LicensesHost { open -> AppearanceSettings(appearance, settings, open, openFlyers, expandFlyerSettings) { expandFlyerSettings = false } }
            }
        }
    }
    cz.cartkit.app.cards.DiscardDraftDialog(cardNavigation, cards)
    ImportOverlay(importPage, imports, listState.overview, closeImport)
}

@Composable
internal fun HomeScaffold(tab: Tab, landscape: Boolean, select: (Tab) -> Unit, statusColor: Color? = null, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = maxWidth >= 600.dp || (landscape && maxHeight < 480.dp)
        val update = availableUpdateDescription()
        val navigationColor = MaterialTheme.colorScheme.surfaceContainerLow
        val items: @Composable (RowScope?) -> Unit = { bar ->
            for (destination in Tab.entries) {
                val badge = update.takeIf { destination == Tab.SETTINGS }
                val modifier = if (badge == null) Modifier else Modifier.semantics { stateDescription = badge }
                val icon: @Composable () -> Unit = {
                    if (destination == Tab.SETTINGS) UpdateBadge(badge != null) { Icon(painterResource(destination.icon), null) }
                    else Icon(painterResource(destination.icon), null)
                }
                val label: @Composable () -> Unit = {
                    val style = MaterialTheme.typography.labelMedium
                    val baseSize = with(LocalDensity.current) { 12.dp.toSp() }
                    val autoSize = if (baseSize < style.fontSize) {
                        TextAutoSize.StepBased(minFontSize = baseSize, maxFontSize = style.fontSize)
                    } else null
                    Text(stringResource(destination.title), style = style, maxLines = 1, softWrap = false,
                        overflow = TextOverflow.Ellipsis, autoSize = autoSize)
                }
                val colors = MaterialTheme.colorScheme
                if (bar == null) NavigationRailItem(destination == tab, { select(destination) }, icon, modifier, label = label,
                    colors = NavigationRailItemDefaults.colors(indicatorColor = colors.primaryContainer,
                        selectedIconColor = colors.onPrimaryContainer))
                else with(bar) {
                    NavigationBarItem(destination == tab, { select(destination) }, icon, modifier, label = label,
                        colors = NavigationBarItemDefaults.colors(indicatorColor = colors.primaryContainer,
                            selectedIconColor = colors.onPrimaryContainer))
                }
            }
        }
        Scaffold(bottomBar = {
            if (!rail) NavigationBar(containerColor = navigationColor, tonalElevation = 0.dp) { items(this) }
        }) { insets ->
            if (statusColor != null) Spacer(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(statusColor))
            Row(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                if (rail) NavigationRail(containerColor = navigationColor) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { items(null) }
                }
                content()
            }
        }
    }
}
