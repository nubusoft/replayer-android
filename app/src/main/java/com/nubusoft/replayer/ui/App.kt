// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.CatalogState
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.titleKey
import com.nubusoft.replayer.nebula.NebulaError
import com.nubusoft.replayer.nebula.NebulaException
import com.nubusoft.replayer.nebula.SyncProgress
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.work.TitleRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Pushed screens, over the tabs. */
sealed interface Route {
    data object Home : Route
    /** [blocked]: the season and episode that could not start by itself after the one before it (standard B329). */
    data class Title(val card: TitleCard, val files: Boolean = false, val blocked: Pair<Int, Int>? = null) : Route {
        /** The episode whose files show (standard B332): still there when the player over it closes. */
        val opened = mutableStateOf<Opened?>(null)
    }
    data class Collection(val name: String) : Route
    /** The first setup (ui/Setup.kt). [again]: asked for in Settings. */
    data class Setup(val again: Boolean = false) : Route
    /** [leftMs]: how long the file that was left is, when this is another provider's (standard F7). */
    data class Play(val req: com.nubusoft.replayer.player.PlayRequest, val resume: Boolean = false, val next: com.nubusoft.replayer.player.PlayRequest? = null, val fromStart: Boolean = false, val leftMs: Long? = null) : Route
}

/** Opens a pushed screen. */
fun interface Navigator {
    fun open(route: Route)
}

internal val UP_DOWN = setOf(FocusDirection.Up, FocusDirection.Down)
private val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** After this long idle, tabs not yet opened are composed one by one in the background. */
private const val PREWARM_DELAY_MS = 2500L

/** Tabs whose scrolling content runs under the status bar itself (the others are padded below it). */
/** Grid tabs: on wide screens they run to the top edge and their bars pad themselves by [LocalStatusInset]. */
private val gridTabs = setOf(Tab.MOVIES, Tab.SERIES, Tab.MY_LIST, Tab.SEARCH)
private val selfInset = setOf(Tab.SETTINGS, Tab.HOME, Tab.MOVIES, Tab.SERIES, Tab.MY_LIST, Tab.SEARCH)

/** Tabs that show the focused title's backdrop behind them on TV (grids dimmed, so the posters and chips stay readable). */
private val backdropTabs = setOf(Tab.HOME, Tab.MOVIES, Tab.SERIES, Tab.MY_LIST, Tab.NETWORK, Tab.RANDOM, Tab.SEARCH)

/** [iconOnly]: left off the phone's bottom pill (Home's header opens Search and Random). */
private enum class Tab(@androidx.annotation.StringRes val label: Int, val icon: ImageVector, val iconOnly: Boolean = false) {
    HOME(R.string.nav_home, Icons.Rounded.Home),
    MOVIES(R.string.nav_movies, Icons.Rounded.Movie),
    SERIES(R.string.nav_series, Icons.Rounded.Tv),
    MY_LIST(R.string.nav_my_list, Icons.Rounded.Bookmark),
    NETWORK(R.string.nav_network, Icons.Rounded.Lan),
    SEARCH(R.string.nav_search, Icons.Rounded.Search, true),
    RANDOM(R.string.nav_random, Icons.Rounded.Casino, true),
    SETTINGS(R.string.nav_settings, Icons.Rounded.Settings),
}

/** Resume points, watched marks, My List. */
val LocalLibrary = staticCompositionLocalOf<Library> { error("no library") }
/** False while a screen pushed above the tabs (title page, player…) covers them. */
val LocalScreenShown = staticCompositionLocalOf { true }
val LocalPrefs = staticCompositionLocalOf<com.nubusoft.replayer.data.UserPrefs> { error("no prefs") }

/**
 * The app shell, as Replayer for LG's: tabs under a pinned top bar on TV and wide screens (a floating pill of icons on
 * TV), a bottom bar on phones; pushed screens over them on a stack. Rules: docs/ui.md.
 */
@Composable
fun App(library: Library, prefs: com.nubusoft.replayer.data.UserPrefs, catalog: CatalogStore, updates: com.nubusoft.replayer.data.AppUpdates, requested: MutableState<TitleRef?>, opening: Boolean = false, setup: Boolean = false) {
    // Kept when Android makes the activity again, which is no start of the app: the previous Replayer's page isn't offered twice in one.
    var setupLeft by rememberSaveable { mutableStateOf(false) }
    val stack = remember { mutableStateListOf<Route>(Route.Home).apply { if (setup && !setupLeft) add(Route.Setup()) } }
    val nav = Navigator { stack += it }
    val intro = remember { Intro(opening) }
    val tab = rememberSaveable { mutableStateOf(Tab.HOME) }
    // Asked from a file whose provider is off, answered by Settings: opens its Catalog section.
    val showCatalog = remember { mutableStateOf(false) }
    val networkList = remember { NetworkList() }
    // Removed here or from the phone page, with all that was kept of its files (standard B910).
    val servers = com.nubusoft.replayer.data.Playback.secrets.networkServers.map { it.id }.toSet()
    val known = remember { arrayOf(servers) }
    LaunchedEffect(servers) { (known[0] - servers).ifEmpty { null }?.let { gone -> gone.forEach { library.forgetServer(it); prefs.forgetServer(it) }; NetworkExplorer.shared?.dropped() }; known[0] = servers }
    SetupOver(library, prefs)
    val found = NetworkTitles.shared
    LaunchedEffect(found?.revision?.intValue) { if (found != null) withContext(Dispatchers.IO) { library.adopt(found::of) } }
    // Two presses can come before the screen is drawn again: Home always stays.
    val back: () -> Unit = { if (stack.size > 1) stack.removeAt(stack.lastIndex) }
    BackHandler(enabled = stack.size > 1) { back() }
    // A card pressed on the TV's home screen: its title page over Home, once the catalog is open. It takes the place
    // of whatever was on screen, a paused player included (that saves its position on closing).
    val asked = requested.value
    val repo = catalog.repo()
    LaunchedEffect(asked, repo) {
        if (asked == null || repo == null) return@LaunchedEffect
        val card = withContext(Dispatchers.IO) { repo.card(asked.type, asked.tmdbId) }
        if (card == null && repo.isClosed) return@LaunchedEffect // a sync swapped it: asked again with the new one
        requested.value = null
        if (card == null) return@LaunchedEffect // gone from the catalog: the app just opens
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack += Route.Title(card)
    }
    // Touch screens make room for the keyboard themselves (imePadding). A TV's floats over the page, which Android moves so
    // that the field stays in sight.
    val tvKeyboard = isTv()
    androidx.activity.compose.LocalActivity.current?.window?.let { w ->
        LaunchedEffect(w, tvKeyboard) {
            w.setSoftInputMode(if (tvKeyboard) android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN else android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }
    CompositionLocalProvider(LocalLibrary provides library, LocalPrefs provides prefs) {
        Surface(Modifier.fillMaxSize(), color = Tokens.background, contentColor = Tokens.textPrimary) {
            val route = stack.last()
            // The tabs stay composed under pushed screens, hidden and unfocusable, so coming back keeps every
            // scroll position (measured as the cheapest way back on a TV box).
            val onHome = route == Route.Home
            androidx.compose.runtime.SideEffect { filmOnScreen.value = route is Route.Play }
            // Search stays composed under what it opens, and so would its keyboard, over the new screen.
            val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
            LaunchedEffect(onHome) { if (!onHome) keyboard?.hide() }
            // Under the opening Home may take the focus, but isn't read out yet.
            Box(if (!onHome) Modifier.hidden() else if (intro.covers) Modifier.clearAndSetSemantics { } else Modifier) { Tabs(nav, catalog, shown = onHome, intro, tab, showCatalog, networkList) }
            when (route) {
                Route.Home -> Unit
                is Route.Setup -> Box(if (intro.covers) Modifier.clearAndSetSemantics { } else Modifier) {
                    SetupScreen(catalog, route.again) { prefs.setupDone = true; setupLeft = true; tab.value = Tab.HOME; back() }
                }
                is Route.Title -> Box(Modifier.fillMaxSize()) {
                    // Another title asked for from the TV's home screen starts afresh, not on this one's season.
                    androidx.compose.runtime.key(titleKey(route.card)) {
                    TitleBackdrop(route.card)
                    // Tablet has no overscan to push it down like TV does, so give it a similar top margin here.
                    val tablet = !isTv() && !isPhone()
                    // A phone's page scrolls under the system bars and keeps clear of them itself.
                    Box(if (isPhone()) Modifier else Modifier.safeDrawingPadding().tvOverscan().padding(top = if (tablet) Tokens.overscanV else 0.dp).padding(horizontal = if (isTv()) 0.dp else Tokens.s2)) {
                        catalog.titles?.let { TitleScreen(it, route.card, nav, route.opened, route.files, route.blocked) } ?: Pending(route.card.title)
                    }
                    }
                }
                is Route.Collection -> Box(if (isPhone()) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)) else Modifier.safeDrawingPadding().tvOverscan()) { catalog.repo()?.let { CollectionScreen(it, route.name, nav) } ?: NoCatalogYet() }
                is Route.Play -> {
                    // Outside the key: the screen's rate outlives an episode, and goes back when the player closes.
                    val displayRate = com.nubusoft.replayer.player.rememberDisplayRate()
                    androidx.compose.runtime.key(route.req) {
                        val original by androidx.compose.runtime.produceState<String?>(null, catalog.titles) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                runCatching { catalog.titles?.originalLanguage(route.req.card) }.getOrNull()
                            }
                        }
                        var following by remember { mutableStateOf(route.next) }
                        com.nubusoft.replayer.player.PlayScreen(route.req, route.resume, route.fromStart, route.leftMs, following, displayRate, original, onDone = back, onEnded = {
                            if (NetworkAddress.isOne(route.req.uri)) networkList.ended(route.req.uri)
                            // Played from its folder, that is where it goes back to (B908), whatever title it is of.
                            if (NetworkAddress.isOne(route.req.uri) && tab.value == Tab.NETWORK && stack.size == 2) return@PlayScreen back()
                            // The next episode has no file that plays here: its title page says so, instead of another one starting.
                            val blocked = catalog.titles?.let { blockedAfter(it, route.req, prefs.stereo2d) }
                            if (blocked == null) return@PlayScreen back()
                            stack.removeAt(stack.lastIndex)
                            if (stack.last() is Route.Title) stack.removeAt(stack.lastIndex)
                            stack += Route.Title(route.req.card, blocked = blocked.season to blocked.episode)
                        }, onFiles = {
                            stack.removeAt(stack.lastIndex)
                            // A release of no title has no page.
                            if (route.req.isLoose) return@PlayScreen
                            if (stack.last() is Route.Title) stack.removeAt(stack.lastIndex)
                            // Of an episode, on its own files (standard B332).
                            stack += Route.Title(route.req.card, files = true).apply { opened.value = openedOf(route.req) }
                        }, onSettings = {
                            while (stack.size > 1) stack.removeAt(stack.lastIndex)
                            tab.value = Tab.SETTINGS
                            showCatalog.value = true
                        }, settleNext = {
                            val repo = catalog.titles
                            val n = following
                            if (repo != null && n != null) withContext(Dispatchers.IO) {
                                if (repo.unasked(n.card, n.season, n.episode)) following = runCatching { nextEpisode(repo, route.req, prefs.playback(original), ask = true) }.getOrNull()
                            }
                            following
                        }, onNext = { n ->
                            // Autoplay replaces this episode, so Back still returns to the title page; it starts from its
                            // beginning without asking (B665).
                            val repo = catalog.titles
                            stack[stack.lastIndex] = Route.Play(n, next = repo?.let { nextEpisode(it, n, prefs.playback(original)) }, fromStart = true)
                        })
                    }
                }
            }
            // A title asked for from the TV's home screen, or a film: they don't wait for the logo.
            LaunchedEffect(onHome, asked) { if (intro.covers && (!onHome && route !is Route.Setup || asked != null)) intro.cut() }
            // Without a catalog there is nothing to wait for.
            val sound = if (isTv()) prefs.opening else com.nubusoft.replayer.player.Opening.SILENT
            if (intro.covers) IntroScreen(intro, remember { sound }) { intro.homeReady || catalog.repo() == null }
            catalog.titles?.let { CardMenuDialog(it, nav) }
            // Never over a video or the opening: it waits for them to end.
            val context = androidx.compose.ui.platform.LocalContext.current
            var closing by remember { mutableStateOf<com.nubusoft.replayer.data.Closing?>(null) }
            LaunchedEffect(Unit) { closing = withContext(Dispatchers.IO) { com.nubusoft.replayer.data.CrashLog.news(context) } }
            val closed = closing
            if (route !is Route.Play && !intro.covers) {
                if (closed != null) ClosingDialog(closed) { com.nubusoft.replayer.data.CrashLog.seen(context, closed); closing = null }
                else updates.offered.value?.let { UpdateDialog(updates, it) }
            }
        }
    }
}

/** Transparent (its layers are skipped), unfocusable and silent, but still composed and laid out. */
internal fun Modifier.hidden(): Modifier = graphicsLayer { alpha = 0f }
    .focusProperties { onEnter = { cancelFocusChange() } }
    .focusGroup()
    .clearAndSetSemantics { }

/** Stand-in for a screen not built yet. */
/** No catalog to show: still waiting for one, or no provider on (nothing is built in), which says where to add it. */
@Composable
private fun NoCatalogYet(loading: String? = null, onAdd: (() -> Unit)? = null, phone: PhoneConfig? = null, autofocus: Boolean = false) {
    val prefs = LocalPrefs.current
    @Suppress("UNUSED_VARIABLE") val rev = prefs.revision.intValue
    val secrets = com.nubusoft.replayer.data.Playback.secrets
    val none = prefs.catalogBoot == null && secrets.originUrl.isEmpty() && prefs.networkLibrary.isEmpty() && secrets.addons.none { it.gives(Part.TITLES) }
    val asked = secrets.originEnabled || secrets.nebulaEnabled && prefs.catalogBoot != null || secrets.addons.any { it.on(Part.TITLES) }
    // A folder of the user's servers is a provider by itself (B152), also while nothing was found in it.
    if (prefs.networkLibrary.isNotEmpty() && prefs.networkTitles && !asked) {
        val seen = com.nubusoft.replayer.network.NetworkExplorer.shared?.seen.orEmpty()
        if (seen.isNotEmpty()) LoadingView(countText(R.string.network_library_exploring, seen.values.sum())) else EmptyView(stringResource(R.string.home_empty))
    } else if (onAdd != null && none) FirstAddon(onAdd, phone, autofocus)
    else if (!asked) EmptyView(stringResource(if (isTv()) R.string.catalog_not_configured_tv else R.string.catalog_not_configured))
    else if (loading != null) LoadingView(loading) else LoadingView()
}

/** A fresh install: straight to the form that adds an addon or, on TV, to the phone's keyboard. */
@Composable
private fun FirstAddon(onAdd: () -> Unit, phone: PhoneConfig?, autofocus: Boolean) {
    val first = remember { FocusRequester() }
    if (autofocus) FocusOnce(first, true)
    Column(
        // The rail is centred, so its Right would land on whichever button is level with it.
        Modifier.fillMaxSize().padding(horizontal = Tokens.s4).focusProperties { onEnter = { first.requestFocus() } }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(Tokens.s2, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.catalog_none), color = Tokens.textMuted, textAlign = TextAlign.Center)
        TvButton(onAdd, Modifier.focusRequester(first)) { Text(stringResource(R.string.addon_add)) }
        if (phone != null) TvOutlinedButton(phone.open) { Text(stringResource(R.string.remote_configure)) }
        if (phone?.denied == true) Text(stringResource(R.string.remote_permission), color = Tokens.danger, textAlign = TextAlign.Center)
    }
}

/** The first download failed, or the only provider doesn't answer (standard B154): what went wrong, and trying again. */
@Composable
private fun SyncFailed(failed: CatalogState.Failed, catalog: CatalogStore, autofocus: Boolean = true) {
    val prefs = LocalPrefs.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val why = remember(failed) { syncErrorText(failed.error, context.isOnline()) }
    ErrorView(stringResource(R.string.sync_failed), stringResource(why), autofocus = autofocus) {
        catalog.reload(byHand = true) { prefs.catalogBoot }
    }
}

/** Leaving waits this long at most for Home: an empty one has no card to focus. */
private const val HOME_START_MS = 500L

@Composable
private fun LeaveDialog(close: () -> Unit, leave: () -> Unit) {
    val no = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { no.requestFocus() } }
    AskDialog(
        close, stringResource(R.string.exit_title),
        confirm = { TvButton({ close(); leave() }) { Text(stringResource(R.string.exit_confirm)) } },
        dismiss = { TvOutlinedButton(close, Modifier.focusRequester(no)) { Text(stringResource(R.string.cancel)) } },
    )
}

/** The catalog to read, once there is one (also while a later sync runs or after one failed). */
private fun CatalogStore.repo(): CatalogRepository? = current

@Composable
private fun Pending(name: String) = EmptyView(stringResource(R.string.coming_soon, name))

@Composable
private fun Tabs(nav: Navigator, catalog: CatalogStore, shown: Boolean, intro: Intro, openTab: MutableState<Tab>, showCatalog: MutableState<Boolean>, networkList: NetworkList) {
    val prefs = LocalPrefs.current
    var tab by openTab
    val tv = isTv()
    // Opened tabs stay composed; the others are hidden below the shown one.
    val opened = remember { mutableStateListOf(Tab.HOME) }
    if (tab !in opened) opened += tab
    // Once Home is up and the user is idle, build the other tabs one by one so a first visit is only a switch:
    // composing a poster grid takes over a second on a TV box and froze the click. Only while the app is shown.
    val ready = catalog.state.value is CatalogState.Ready
    LaunchedEffect(shown, ready, intro.covers) {
        if (!shown || !ready || intro.covers) return@LaunchedEffect
        for (t in Tab.entries) {
            // Nothing is asked of the user's servers until their tab is opened (standard B110).
            if (t.iconOnly || t == Tab.NETWORK || t in opened) continue
            delay(PREWARM_DELAY_MS)
            if (t !in opened) opened += t
        }
    }
    // Asked from a screen without a catalog, answered by Settings: opens its form to add one.
    val addAddon = remember { mutableStateOf(false) }
    val onAdd = { addAddon.value = true; tab = Tab.SETTINGS }
    // From an empty list whose titles need it: the field of TMDB's key (standard B990).
    val addTmdb = remember { mutableStateOf(false) }
    val openTmdb = remember { { addTmdb.value = true; openTab.value = Tab.SETTINGS } }
    // The same from the Network tab without a server.
    val addServer = remember { mutableStateOf(false) }
    // And from a server's menu there: its form, from which Back returns to the tab (B913).
    val editServer = remember { mutableStateOf<String?>(null) }
    var fromNetwork by remember { mutableStateOf(false) }
    LaunchedEffect(tab) { if (tab != Tab.SETTINGS) fromNetwork = false }
    // Up here, not in the empty screen: that goes away as soon as the phone adds a catalog, and the phone isn't done yet.
    val phoneConfig = if (tv) rememberPhoneConfig() else null
    val homeFocus = remember { FocusRequester() }
    val homeBar = remember { BarEntry() }
    // Back never leaves the app from inside it: from the content it goes up to the bar's current tab, from
    // another tab back to Home; only from Home's bar, or from Home by touch, does it close the app, which asks first (standard B109).
    val currentTab = remember { FocusRequester() }
    // Where Right from the rail goes in the open tab: the rail is centred, so a short screen (My List with a few posters
    // at the top) has nothing in the directional beam.
    val tabEntry = remember { FocusRequester() }
    val settingsTabs = remember { FocusRequester() }
    val moviesBar = remember { BarEntry() }
    val seriesBar = remember { BarEntry() }
    val listBar = remember { BarEntry() }
    val enterTab = { (when (tab) { Tab.MOVIES -> moviesBar.enter; Tab.SERIES -> seriesBar.enter; Tab.MY_LIST -> listBar.enter; else -> null })?.invoke() ?: tabEntry.requestFocus() }
    var barFocused by remember { mutableStateOf(false) }
    // Phones draw under the system bars (the bars fade over the content); wide screens keep the safe area.
    val phone = isPhone()
    val wide = !phone
    // The rail (floating pill) is the navigation wherever the screen is wide, also on a phone on its side.
    val sideways = isPhoneSideways()
    val rail = wide || sideways
    // Some themes lay it along the top instead (wide screens only).
    val onTop = wide && Tokens.menuOnTop
    val contentStart = if (!rail) 0.dp else if (onTop) Specs.NavBar.contentStartUnder else Specs.NavBar.contentStart
    val wideTop = Tokens.overscanV + if (onTop) Specs.NavBar.rowHeight() else 0.dp
    val density = androidx.compose.ui.platform.LocalDensity.current
    val statusTop = if (phone) with(density) { WindowInsets.statusBars.getTop(density).toDp() } else 0.dp
    val navBottom = if (phone) with(density) { WindowInsets.navigationBars.getBottom(density).toDp() } else 0.dp
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    // By touch nothing can take the focus: there is no bar to go up to first.
    val keys = keyInput()
    /** How many times Home was asked to be as at the start. */
    var homeStarts by remember { mutableIntStateOf(0) }
    val activity = androidx.activity.compose.LocalActivity.current
    if (leaving) LeaveDialog({ leaving = false }) {
        scope.launch {
            // Coming back is to look like a start: the focus goes from the bar to Home's first card before (standard B109).
            if (wide && keys && catalog.repo() != null) {
                homeStarts++
                withTimeoutOrNull(HOME_START_MS) { snapshotFlow { barFocused }.first { !it } }
            }
            // To the back, not finished: what Back did here by itself.
            activity?.moveTaskToBack(true)
        }
    }
    BackHandler(enabled = shown) {
        if (wide && keys && !barFocused) runCatching { currentTab.requestFocus() }
        else if (tab == Tab.HOME) leaving = true
        else {
            tab = Tab.HOME
            if (wide) scope.launch { withFrameNanos { }; runCatching { currentTab.requestFocus() } }
        }
    }
    // Titles whose artwork goes behind the tabs.
    val hasArt = Tokens.featured && catalog.state.value.let { it is CatalogState.Ready || (it is CatalogState.Failed && it.repo != null) }
    // No focus of its own: that would pull it out of the bar.
    val noCatalog: @Composable () -> Unit = {
        Box(Modifier.padding(start = LocalContentStart.current)) {
            val state = catalog.state.value
            if (state is CatalogState.Failed) SyncFailed(state, catalog, autofocus = false) else NoCatalogYet(null, onAdd, phoneConfig)
        }
    }
    val tabScreen: @Composable (Tab, Dp, Dp) -> Unit = { t, top, bottom ->
        val bleed = rail && t in gridTabs
        Box(
            if (t == Tab.HOME || bleed) Modifier
            else Modifier.padding(start = contentStart, top = if (wide) (if (t in gridTabs) 0.dp else top) else top + (if (t in selfInset) 0.dp else LocalStatusInset.current), bottom = if (phone && (t in gridTabs || t == Tab.SETTINGS || t == Tab.NETWORK)) 0.dp else bottom).tvEndMargins(),
        ) {
          CompositionLocalProvider(
            LocalAddTmdb provides openTmdb,
            LocalContentStart provides (if (bleed) contentStart else 0.dp),
            LocalContentEnd provides (if (bleed && isTv()) Specs.NavBar.margin - Tokens.s1 else 0.dp),
            LocalBottomInset provides (if (phone && (t in gridTabs || t == Tab.NETWORK)) bottom else 0.dp),
          ) {
            when (t) {
                Tab.HOME -> {
                    val inset = contentStart
                    // Home spans the screen so rows scroll under the rail column; its own messages stay in the content column.
                    CompositionLocalProvider(LocalHomeInset provides inset) {
                        when (val c = catalog.state.value) {
                            is CatalogState.Ready -> HomeScreen(c.repo, nav, shown && tab == Tab.HOME, top, bottom, homeFocus, intro, homeStarts, homeBar)
                            is CatalogState.Failed -> if (c.repo != null) HomeScreen(c.repo, nav, shown && tab == Tab.HOME, top, bottom, homeFocus, intro, homeStarts, homeBar)
                                else Box(Modifier.padding(start = inset)) { SyncFailed(c, catalog) }
                            is CatalogState.Syncing -> Box(Modifier.padding(start = inset)) { LoadingView(syncText(c.progress)) }
                            CatalogState.Empty -> Box(Modifier.padding(start = inset)) { NoCatalogYet(stringResource(R.string.sync_first), onAdd, phoneConfig, autofocus = shown) }
                        }
                    }
                }
                Tab.SETTINGS -> {
                    SettingsScreen(shown && tab == Tab.SETTINGS, nav, catalog, addAddon, showCatalog, addServer, editServer, settingsTabs, addTmdb)
                    // After the screen's own, to come before them.
                    BackHandler(enabled = shown && tab == Tab.SETTINGS && fromNetwork) {
                        tab = Tab.NETWORK
                        scope.launch { withFrameNanos { }; runCatching { tabEntry.requestFocus() } }
                    }
                }
                Tab.MOVIES -> catalog.repo()?.let { BrowseScreen(it, MediaType.MOVIE, nav, moviesBar, opened = tab == Tab.MOVIES) } ?: noCatalog()
                Tab.SERIES -> catalog.repo()?.let { BrowseScreen(it, MediaType.SERIES, nav, seriesBar, opened = tab == Tab.SERIES) } ?: noCatalog()
                Tab.MY_LIST -> MyListScreen(nav, catalog.titles, listBar)
                Tab.NETWORK -> NetworkScreen(nav, opened = tab == Tab.NETWORK, onBar = wide && barFocused, networkList, onAdd = { addServer.value = true; tab = Tab.SETTINGS }, onEdit = { editServer.value = it; fromNetwork = true; tab = Tab.SETTINGS }, overArt = tv && hasArt && HomeFocus.value != null)
                Tab.RANDOM -> catalog.repo()?.let { RandomScreen(it, nav) } ?: noCatalog()
                Tab.SEARCH -> (catalog.repo() ?: catalog.titles?.takeIf { com.nubusoft.replayer.data.Playback.secrets.hasTmdbKey() && it.seeksTmdb })?.let { SearchScreen(it, nav, opened = tab == Tab.SEARCH) } ?: noCatalog()
                else -> Pending(stringResource(t.label))
            }
          }
        }
    }
    val screen: @Composable (Dp, Dp) -> Unit = { top, bottom ->
        opened.forEach { t ->
            androidx.compose.runtime.key(t) {
                Box(if (t == tab) Modifier.zIndex(1f).focusRequester(tabEntry).focusGroup() else Modifier.hidden()) { tabScreen(t, top, bottom) }
            }
        }
    }
    // Safety net for the D-pad: with nothing focused (right after launch, or when the focused item left the screen)
    // Compose's own search can land on a hidden tab, which refuses, and every key then does nothing. Park focus on the rail.
    // Not after a touch, when nothing can take focus: then as soon as a key is pressed.
    var anyFocus by remember { mutableStateOf(true) }
    LaunchedEffect(anyFocus, shown, wide, keys) {
        if (keys && wide && shown && !anyFocus) {
            kotlinx.coroutines.delay(Tokens.FOCUS_RESCUE_MS)
            runCatching { currentTab.requestFocus() }
        }
    }
    CompositionLocalProvider(LocalScreenShown provides shown, LocalStatusInset provides (if (phone) statusTop else if (rail) wideTop else 0.dp), LocalNavInset provides navBottom) {
    Box(
        Modifier.fillMaxSize().onFocusChanged { anyFocus = it.hasFocus }.onPreviewKeyEvent { if (it.key in ARROWS) com.nubusoft.replayer.player.HomePreview.moved(); false }.then(
            // The glow reaches the screen's edges, also beside a camera cutout or the navigation bar.
            if (phone) Modifier.background(Tokens.screenGlow).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            // Not for a TV's keyboard: Android already moves the page for it, and shrinking it too hid the field.
            else if (tv) Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
            else Modifier.safeDrawingPadding(),
        ),
    ) {
        if (wide) {
            // Two columns: the rail column, a hairline, then the content (docs/ui.md). The content runs on under the
            // rail column, whose translucent tint lets scrolled-away posters show through; behind everything, Home's
            // backdrop or a faint glow, so no screen is flat black.
            if (!intro.moving && tab in backdropTabs && (if (tab == Tab.HOME) wide else tv) && hasArt && shown) HomeBackdrop(
                dim = if (tab == Tab.HOME) 0f else Specs.Hero.DIM_OTHER_TABS,
                film = if (tv && tab == Tab.HOME && !intro.covers) catalog.repo()?.let { com.nubusoft.replayer.player.rememberPreview(it) } else null,
            )
            else Box(Modifier.fillMaxSize().background(Tokens.screenGlow))
            Box(Modifier.fillMaxSize()) { screen(wideTop, 0.dp) }
            Box(if (onTop) Modifier.fillMaxWidth() else Modifier.fillMaxHeight()) {
                NavRail(
                    tab, onSelect = { tab = it },
                    // Home without a catalog has buttons, not the cards homeFocus remembers.
                    right = { if (tab == Tab.HOME && catalog.repo() != null) homeBar.enter?.invoke() else if (tab == Tab.SETTINGS) settingsTabs.requestFocus() else enterTab() }, current = currentTab, onFocused = { barFocused = it },
                    modifier = if (onTop) Modifier else Modifier.padding(start = Specs.NavBar.margin).width(Specs.NavBar.column - Specs.NavBar.margin), onTop = onTop,
                )
            }
            if (catalog.repo() != null) catalog.syncing.value?.let { p ->
                Box(Modifier.align(Alignment.TopEnd).padding(top = Tokens.overscanV, end = Tokens.overscanH)) { SyncBadge(p) }
            }
        } else {
            // Content fills the screen; the header, the status bar and the pill fade over it. The same faint
            // glow as tablet/TV behind it (above), so the phone isn't flat black either.
            Box(Modifier.fillMaxSize()) { screen(if (tab == Tab.HOME) statusTop + Specs.Toolbar.rowHeight() else 0.dp, (if (sideways) 0.dp else Specs.NavBar.bottomHeight + Tokens.s1) + navBottom) }
            if (tab == Tab.HOME) PhoneHeader(catalog.syncing.value.takeIf { catalog.repo() != null }, statusTop, if (sideways) Specs.NavBar.contentStart else 0.dp, onRandom = { tab = Tab.RANDOM }) { tab = Tab.SEARCH }
            else Box(Modifier.fillMaxWidth().height(statusTop + Tokens.s2).fadeBar())
            // The same six tabs either way: all eight don't fit in a phone's height.
            if (sideways) NavRail(
                tab, onSelect = { tab = it }, right = { enterTab() }, current = currentTab, onFocused = { barFocused = it }, tabs = Tab.entries.filter { !it.iconOnly },
                modifier = Modifier.padding(start = Specs.NavBar.margin, top = statusTop, bottom = navBottom).width(Specs.NavBar.column - Specs.NavBar.margin),
            )
            else BottomBar(tab, navBottom, Modifier.align(Alignment.BottomCenter)) { tab = it }
        }
    }
    }
}

/**
 * TV: a pill of icons down the left edge or, [onTop], along the top; no labels (the screen names itself). Left (up) from the
 * content lands on the open tab; right (down) from the bar does [right]: Home's remembered card, a grid's chip or poster (standard B107), else the content's nearest item.
 */
@Composable
private fun NavRail(
    selected: Tab, onSelect: (Tab) -> Unit,
    right: () -> Unit, current: FocusRequester, onFocused: (Boolean) -> Unit, modifier: Modifier = Modifier, tabs: List<Tab> = Tab.entries, onTop: Boolean = false,
) {
    val items: @Composable () -> Unit = {
        tabs.forEach { t ->
            // Tabs open as focus rests on them (no OK), search included.
            RailItem(
                stringResource(t.label), t.icon, t == selected,
                if (t == selected) Modifier.focusRequester(current) else Modifier,
                onRest = { onSelect(t) }, onClick = { onSelect(t) },
            )
        }
    }
    Box(
        if (onTop) modifier.fillMaxWidth().padding(top = Tokens.overscanV) else modifier.fillMaxHeight().padding(vertical = if (isPhone()) 0.dp else Tokens.overscanV),
        contentAlignment = Alignment.Center,
    ) {
        val bar = Modifier
                .onFocusChanged { onFocused(it.hasFocus) }
                // At the side, only Left and Back reach it: never the system's search for what is nearest above or below (standard B108).
                .focusProperties { onEnter = { if (!onTop && requestedFocusDirection in UP_DOWN) cancelFocusChange() else current.requestFocus() } }
                .onPreviewKeyEvent { e ->
                    if (e.key == (if (onTop) Key.DirectionDown else Key.DirectionRight) && e.type == KeyEventType.KeyDown) runCatching(right).isSuccess
                    else false
                }
                .focusGroup()
                .background(Tokens.panel, Tokens.shapePill)
                .border(Tokens.hairline, Tokens.outline, Tokens.shapePill)
                .padding(Tokens.sHalf)
        if (onTop) Row(bar, horizontalArrangement = Arrangement.spacedBy(Tokens.sHalf)) { items() }
        else Column(bar, verticalArrangement = Arrangement.spacedBy(Tokens.sHalf)) { items() }
    }
}

@Composable
private fun RailItem(label: String, icon: ImageVector, selected: Boolean, modifier: Modifier, onRest: () -> Unit, onClick: () -> Unit) {
    val control = rememberControl(if (selected) Tokens.textPrimary else Tokens.textSecondary, if (selected) Tokens.surfaceHigh else Color.Transparent)
    val focused = control.focused
    // Opens when focus rests on it, not as it passes by.
    LaunchedEffect(focused) {
        if (focused && !selected) { kotlinx.coroutines.delay(Tokens.TAB_OPEN_DELAY_MS); onRest() }
    }
    Box(
        modifier
            .size(Specs.NavBar.item())
            .then(control.pressable(Tokens.shapePill, onClick = onClick)),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = control.content(), modifier = Modifier.size(Specs.NavBar.icon())) }
}

/** Phones, Home only: wordmark on the left, search on the right. */
@Composable
private fun PhoneHeader(syncing: SyncProgress?, statusTop: Dp, start: Dp, onRandom: () -> Unit, onSearch: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().fadeBar().padding(top = statusTop).height(Specs.Toolbar.rowHeight() + Tokens.s4)
            // In the solid part of the bar; the bottom s4 is left to the fade, as in the other bars.
            .padding(start = start + Tokens.s2, end = Tokens.s1, bottom = Tokens.s4),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Wordmark(Specs.Toolbar.nameHeight, tint = Tokens.logo)
        if (syncing != null) Box(Modifier.padding(start = Tokens.s2)) { SyncBadge(syncing) }
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(Specs.Toolbar.height).focusCard(onRandom, zoom = false), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Casino, stringResource(R.string.nav_random))
        }
        Box(Modifier.size(Specs.Toolbar.height).focusCard(onSearch, zoom = false), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Search, stringResource(R.string.nav_search))
        }
    }
}

/** Phones: the rail's pill laid flat, floating over the content at the bottom (same icons, same states). */
@Composable
private fun BottomBar(selected: Tab, navBottom: Dp, modifier: Modifier, onSelect: (Tab) -> Unit) {
    Box(modifier.fillMaxWidth().fadeBarBottom().padding(top = Tokens.s3, bottom = Tokens.s1 + navBottom), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                .background(Tokens.panel, Tokens.shapePill)
                .border(Tokens.hairline, Tokens.outline, Tokens.shapePill)
                .padding(Tokens.sHalf),
            horizontalArrangement = Arrangement.spacedBy(Tokens.s1),
        ) {
            Tab.entries.filter { !it.iconOnly }.forEach { t ->
                RailItem(stringResource(t.label), t.icon, t == selected, Modifier, onRest = { onSelect(t) }, onClick = { onSelect(t) })
            }
        }
    }
}

@Composable
private fun syncText(p: SyncProgress?): String = when (p) {
    null -> stringResource(R.string.sync_first)
    SyncProgress.Checking -> stringResource(R.string.sync_checking)
    SyncProgress.FetchingCode -> stringResource(R.string.sync_code)
    SyncProgress.DownloadingPack -> stringResource(R.string.sync_pack)
    is SyncProgress.Downloading -> stringResource(R.string.sync_downloading, p.percent)
    is SyncProgress.ApplyingChanges -> stringResource(R.string.sync_applying, p.percent)
    SyncProgress.Saving -> stringResource(R.string.sync_saving)
}

internal fun android.content.Context.isOnline() = getSystemService(android.net.ConnectivityManager::class.java).activeNetwork != null

/** Why a sync failed (standard B156, B408), never in the error's own words (B608). */
internal fun syncErrorText(e: NebulaException, online: Boolean): Int = when {
    e.noSpace -> R.string.sync_space
    e.error == NebulaError.REFUSED || e.error == NebulaError.CODE_REVOKED -> R.string.sync_refused
    e.error == NebulaError.NETWORK -> if (online) R.string.resolver_offline else R.string.sync_network
    else -> R.string.unknown_error
}

/** While the catalog on screen is brought up to date: a small spinner and what it's doing, top-right (on phones next to the wordmark). */
@Composable
private fun SyncBadge(p: SyncProgress) {
    Row(
        Modifier.background(Tokens.panelLight, Tokens.shapePill).border(Tokens.hairline, Tokens.outline, Tokens.shapePill)
            .padding(horizontal = Tokens.s2, vertical = Tokens.s1),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.CircularProgressIndicator(Modifier.size(Tokens.s2), color = Tokens.accentText, strokeWidth = Specs.Progress.stroke)
        Spacer(Modifier.width(Tokens.s1))
        Text(syncBadgeText(p), style = MaterialTheme.typography.labelLarge, color = Tokens.textSecondary, maxLines = 1)
    }
}

@Composable
private fun syncBadgeText(p: SyncProgress): String = when (p) {
    is SyncProgress.Downloading -> stringResource(R.string.sync_badge_percent, p.percent)
    is SyncProgress.ApplyingChanges -> stringResource(R.string.sync_badge_percent, p.percent)
    else -> stringResource(R.string.sync_badge)
}
