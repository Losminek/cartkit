package cz.cartkit.app

import android.content.res.Configuration
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity

import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import cz.cartkit.app.flyers.FlyerListing
import cz.cartkit.app.flyers.FlyerSettings
import cz.cartkit.app.cards.CardStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import cz.cartkit.app.ui.theme.NakupyTheme
import cz.cartkit.app.nav.AppTarget
import cz.cartkit.app.update.availableUpdateDescription
import cz.cartkit.app.update.UpdateBadge
import cz.cartkit.app.update.UpdateSettings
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
                    cards.requestTarget(target, navigation::showCards)
                }
                return
            }
            // M5 (09)
            AppTarget.Watchlist -> {
                if (leaveImportForNavigation()) {
                    navigation.fromCard.value = false
                    navigation.watchEntry.longValue++
                    navigation.watch.value = true
                    navigation.tab.value = Tab.FLYERS
                }
                return
            }
            AppTarget.NewList -> {
                if (leaveImportForNavigation()) {
                    navigation.fromCard.value = false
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
            navigation.fromCard.value = false
            navigation.tab.value = Tab.LISTS
            lists.requestWidgetNavigation(input as? IncomingList.Open ?: IncomingList.Open(null))
            return
        }
        if (input == IncomingList.None) {
            if (cold && shareOnly) finish()
            return
        }
        if (imports.page.value is ImportPage.Opened) importedDetail.open(null)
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
        wasStopped = true
        super.onStop()
    }

    override fun onPostResume() {
        super.onPostResume()
        wasStopped = false
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("shareOnly", shareOnly)
        outState.putBoolean("watch", navigation.watch.value)
        outState.putString("homeTab", navigation.tab.value.name)
        outState.putBoolean("homeFromCard", navigation.fromCard.value)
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
            navigation.watch.value = savedInstanceState?.getBoolean("watch") ?: false
            navigation.initialized = true
        }
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            dispatch(intent, cold = true)
            if (isFinishing) return
        }
        val settings = ViewModelProvider(this)[AppearanceViewModel::class.java]
        setContent {
            val appearance = settings.appearance.collectAsState().value ?: return@setContent
            val dark = when (appearance.mode) {
                Mode.SYSTEM -> isSystemInDarkTheme()
                Mode.DARK -> true
                Mode.LIGHT -> false
            }
            SideEffect {
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
            }
            NakupyTheme(appearance, dark) {
                Home(appearance, settings, cards, lists, navigation, imports, { importedDetail }) {
                    when (imports.close()) {
                        ReturnTo.CALLER -> finish()
                        ReturnTo.BACKGROUND -> if (!moveTaskToBack(false)) finish()
                        ReturnTo.APP -> Unit
                    }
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

internal class HomeNavigation : androidx.lifecycle.ViewModel() {
    val watchEntry = androidx.compose.runtime.mutableLongStateOf(0L)
    val watch = mutableStateOf(false)
    val tab = mutableStateOf(Tab.CARDS)
    val fromCard = mutableStateOf(false)
    var initialized = false

    fun showCards() {
        watch.value = false
        fromCard.value = false
        tab.value = Tab.CARDS
    }
}

@Composable
private fun Home(appearance: Appearance, settings: AppearanceViewModel, cards: CardsViewModel, lists: ListsViewModel,
                 navigation: HomeNavigation, imports: ListImportViewModel, importedDetail: () -> ListsViewModel, closeImport: () -> Unit) {
    var tab by navigation.tab
    var expandFlyerSettings by rememberSaveable { mutableStateOf(false) }
    var flyerFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var manualSelection by rememberSaveable { mutableStateOf(false) }
    var fromCard by navigation.fromCard
    val cardNavigation by cards.state.collectAsState()
    val listState by lists.state.collectAsState()
    val widgetRequest by lists.widgetNavigation.collectAsState()
    androidx.compose.runtime.LaunchedEffect(widgetRequest) {
        widgetRequest?.let {
            lists.openFromWidget(it)
        }
    }
    val importPage by imports.page.collectAsState()
    val opened = importPage as? ImportPage.Opened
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
        val back = {
            if (state.dialog != null) detail.dialog(null)
            else { detail.open(null); closeImport() }
        }
        BackHandler(onBack = back)
        Scaffold { insets ->
            Column(Modifier.fillMaxSize().padding(insets).padding(horizontal = 20.dp)) {
                if (state.current == null) androidx.compose.material3.TextButton(onClick = back) {
                    Text(stringResource(R.string.form_back))
                }
                ListsScreen(detail, imports, back)
            }
        }
        return
    }
    fun leaveList() {
        when {
            fromCard && listState.selected == null -> { lists.open(null); tab = Tab.CARDS; fromCard = false }
            listState.dialog != null -> lists.dialog(null)
            fromCard -> { lists.open(null); tab = Tab.CARDS; fromCard = false }
            listState.selected != null -> lists.open(null)
            else -> tab = Tab.CARDS
        }
    }
    BackHandler(enabled = tab != Tab.CARDS || cardNavigation.page != cz.cartkit.app.cards.Page.GRID || cardNavigation.busy) {
        when (tab) {
            Tab.CARDS -> cards.back()
            Tab.LISTS -> leaveList()
            Tab.FLYERS -> if (navigation.watch.value) navigation.watch.value = false else tab = Tab.CARDS
            else -> tab = Tab.CARDS
        }
    }
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    HomeScaffold(tab, landscape, select = { destination ->
        if (tab == Tab.LISTS && destination != tab) {
            lists.open(null)
            fromCard = false
        }
        if (destination == Tab.FLYERS) { flyerFilter = null; manualSelection = false }
        navigation.watch.value = false
        tab = destination
    }) {
        Column(Modifier.fillMaxSize().padding(horizontal = if (tab == Tab.CARDS) 0.dp else 20.dp)) {
            if (tab == Tab.FLYERS) {
                cz.cartkit.app.watchlist.WatchHeader(navigation.watch.value) {
                    navigation.watchEntry.longValue++
                    navigation.watch.value = true
                }
            } else if ((tab != Tab.LISTS || listState.selected == null) &&
                !(landscape && tab == Tab.CARDS && cardNavigation.page == cz.cartkit.app.cards.Page.DETAIL)) Text(
                stringResource(tab.title), style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = if (tab == Tab.CARDS) 20.dp else 0.dp, vertical = 20.dp).semantics { heading() },
            )
            val message = tab.emptyMessage
            cz.cartkit.app.reminders.nearby.NearbyBanner(
                visible = tab == Tab.CARDS && cardNavigation.page == cz.cartkit.app.cards.Page.GRID,
                openList = {
                    lists.open(it)
                    fromCard = false
                    tab = Tab.LISTS
                },
                openCard = cards::open,
            ) // M7 (11)
            if (tab == Tab.CARDS) {
                CardsScreen(cards, appearance.cardBrightness, appearance.logos) { store ->
                    store.chainId?.let { chain ->
                        val pick = cz.cartkit.app.lists.screenshotPicker(imports, store.id, null)
                        FlyerListing(chain, appearance.logos, screenshot = pick, all = {
                            flyerFilter = it
                            manualSelection = false
                            tab = Tab.FLYERS
                        })
                    }
                    Text(stringResource(R.string.list_card_section), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() })
                    listState.overview.filter { it.list.kind == ListKind.STORE && it.list.storeId == store.id && !it.list.archived }
                        .forEach { summary -> SummaryRow(summary, Modifier.padding(horizontal = 20.dp)) {
                            lists.open(summary.list.id)
                            fromCard = true
                            tab = Tab.LISTS
                        } }
                    androidx.compose.material3.OutlinedButton(onClick = {
                        lists.newForStore(store)
                        fromCard = true
                        tab = Tab.LISTS
                    }) { Text(stringResource(R.string.list_new_for, store.name)) }
                }
            } else if (tab == Tab.LISTS) {
                ListsScreen(lists, imports, ::leaveList)
            } else if (tab == Tab.FLYERS) {
                if (navigation.watch.value) androidx.compose.runtime.key(navigation.watchEntry.longValue) {
                    cz.cartkit.app.watchlist.WatchlistScreen(navigation.watchEntry.longValue)
                }
                else FlyerListing(flyerFilter, appearance.logos, manualOnOpen = manualSelection,
                    consumed = { manualSelection = false }, clearFilter = { flyerFilter = null }, openSettings = {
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
    ImportOverlay(importPage, imports, listState.overview, closeImport)
}

@Composable
internal fun HomeScaffold(tab: Tab, landscape: Boolean, select: (Tab) -> Unit, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val rail = landscape && (maxWidth >= 600.dp || maxHeight < 480.dp)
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
                val label: @Composable () -> Unit = { Text(stringResource(destination.title), style = MaterialTheme.typography.labelMedium) }
                if (bar == null) NavigationRailItem(destination == tab, { select(destination) }, icon, modifier, label = label)
                else with(bar) { NavigationBarItem(destination == tab, { select(destination) }, icon, modifier, label = label) }
            }
        }
        Scaffold(bottomBar = {
            if (!rail) NavigationBar(containerColor = navigationColor, tonalElevation = 0.dp) { items(this) }
        }) { insets ->
            Row(Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets)) {
                if (rail) NavigationRail(containerColor = navigationColor) {
                    Column(Modifier.verticalScroll(rememberScrollState())) { items(null) }
                }
                content()
            }
        }
    }
}

@Composable
private fun AppearanceSettings(appearance: Appearance, settings: AppearanceViewModel, openLicenses: () -> Unit,
    openFlyers: (String) -> Unit, expandFlyers: Boolean, consumed: () -> Unit) {
    Column(
        Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UpdateSettings()
        if (appearance.ioError) Text(stringResource(R.string.settings_io_error), color = MaterialTheme.colorScheme.error)
        Text(stringResource(R.string.cards), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Row(Modifier.fillMaxWidth().toggleable(appearance.cardBrightness, role = Role.Switch,
            onValueChange = settings::setCardBrightness).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.card_brightness), Modifier.weight(1f))
            Switch(checked = appearance.cardBrightness, onCheckedChange = null)
        }
        Row(Modifier.fillMaxWidth().toggleable(appearance.logos, role = Role.Switch,
            onValueChange = settings::setLogos).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.web_logos), Modifier.weight(1f))
            Switch(checked = appearance.logos, onCheckedChange = null)
        }
        FlyerSettings(openFlyers, expandFlyers, consumed)
        cz.cartkit.app.backup.BackupSettings()
        cz.cartkit.app.reminders.ReminderSettings() // M7 (11)
        SettingGroup(R.string.theme_mode) {
            Mode.entries.forEach { mode -> Option(mode.label, appearance.mode == mode) { settings.setMode(mode) } }
        }
        SettingGroup(R.string.color_scheme) {
            Palette.entries.filter { it != Palette.DYNAMIC || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S }.forEach { palette ->
                Option(palette.label, appearance.palette == palette) { settings.setPalette(palette) }
            }
        }
        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
            Row(
                Modifier.fillMaxWidth().toggleable(appearance.pureBlack, role = Role.Switch, onValueChange = settings::setPureBlack)
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.pure_black), Modifier.weight(1f))
                Switch(checked = appearance.pureBlack, onCheckedChange = null)
            }
        }
        TextButton(onClick = openLicenses, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.licenses_title)) }
    }
}

@Composable
private fun SettingGroup(title: Int, content: @Composable () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp).semantics { heading() })
            content()
        }
    }
}

@Composable
private fun Option(label: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RadioButton(selected, onClick = null)
        Text(stringResource(label))
    }
}
