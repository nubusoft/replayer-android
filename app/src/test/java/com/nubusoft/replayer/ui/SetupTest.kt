// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nubusoft.replayer.R
import com.nubusoft.replayer.addon.FakeAddon
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.CatalogState
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.handover.FakePrevious
import com.nubusoft.replayer.handover.Handover
import com.nubusoft.replayer.handover.ImportActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The first setup, B980 to B986 and F174, in the real app with nothing in it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupTest {
    private companion object {
        const val TV = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch"
        const val PHONE = "en-rUS-w360dp-h640dp-port-xhdpi"
        const val TABLET = "en-rUS-w1280dp-h800dp-land-xhdpi"
        val DEVICES = listOf(TV, PHONE, TABLET)
    }

    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var prefs: UserPrefs
    private var activity: ActivityScenario<ComponentActivity>? = null

    private fun stored(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    @Before fun start() {
        TestKeyStore.install()
        fresh()
    }

    @After fun end() { RuntimeEnvironment.setFontScale(1f); activity?.close(); scope.cancel(); textSize.intValue = 100; chosenTheme.value = themeOf(null) }

    /** An app just installed. */
    private fun fresh() {
        listOf("settings", "secrets", "library").forEach { stored(it).edit().clear().commit() }
        prefs = UserPrefs(stored("settings"))
        Playback.secrets = Secrets(stored("secrets"))
        textSize.intValue = 100
        chosenTheme.value = themeOf(null)
    }

    private fun due() = setupDue(prefs, Handover(context))

    /** As MainActivity opens it. */
    private fun open(device: String = TV, opening: Boolean = false, tv: Boolean = device == TV, touched: Boolean = !tv) {
        activity?.close()
        RuntimeEnvironment.setQualifiers(device)
        InstrumentationRegistry.getInstrumentation().setInTouchMode(touched)
        interfaceMode.value = if (tv) InterfaceMode.TV else InterfaceMode.TOUCH
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(context)
        com.nubusoft.replayer.player.FileFactsStore.init(context)
        com.nubusoft.replayer.data.Kept.init(File(context.cacheDir, "test")) { 1L shl 30 }
        com.nubusoft.replayer.player.Ahead.init(context) { false }
        val library = Library(stored("library").getString("json", null)) {}
        val catalog = CatalogStore(tmp.root, "test", scope).apply { state.value = CatalogState.Empty }
        val updates = AppUpdates(context, prefs, scope)
        val setup = due()
        val requested = mutableStateOf<com.nubusoft.replayer.work.TitleRef?>(null)
        activity = ActivityScenario.launch(ComponentActivity::class.java).also {
            it.onActivity { a ->
                a.setContentView(ComposeView(a).apply { setContent { ReplayerTheme { App(library, prefs, catalog, updates, requested, opening, setup) } } })
            }
        }
        rule.waitForIdle()
    }

    private fun text(id: Int, vararg args: Any) = context.getString(id, *args)
    private fun shown(id: Int, vararg args: Any) = rule.onAllNodes(hasText(text(id, *args))).fetchSemanticsNodes().isNotEmpty()
    private fun focused(id: Int) = rule.onAllNodes(hasText(text(id)) and isFocused()).fetchSemanticsNodes().isNotEmpty()
    private fun chosen(id: Int) = rule.onAllNodes(hasText(text(id)) and isSelected()).fetchSemanticsNodes().isNotEmpty()
    private fun wait(what: String, done: () -> Boolean) = runCatching { rule.waitUntil(5_000, done) }.onFailure { throw AssertionError(what, it) }.let { }
    private fun press(id: Int) {
        rule.onAllNodes((hasText(text(id)) or hasContentDescription(text(id))) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    private fun back() {
        activity!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
    }

    private fun key(code: Int) {
        activity!!.onActivity { a -> for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) a.dispatchKeyEvent(KeyEvent(action, code)) }
        rule.waitForIdle()
    }
    private fun focusedText() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.joinToString { it.text }

    private fun at(page: SetupPage, step: Int, of: Int) = wait("$page isn't shown as $step of $of") {
        // Those two have the logo in place of the count.
        val logo = page == SetupPage.PREVIOUS || page == SetupPage.WELCOME
        shown(if (page == SetupPage.WELCOME) R.string.setup_tagline else page.title) && logo().isNotEmpty() == logo && if (logo) (1..5).none { n -> shown(R.string.setup_step, n, 4) || shown(R.string.setup_step, n, 5) } else shown(R.string.setup_step, step, of)
    }
    private fun welcomed() = at(SetupPage.WELCOME, 0, 0)
    /** As [open], and on from the welcome. */
    private fun begin(device: String = TV) { open(device); press(R.string.setup_begin) }
    private fun logo() = rule.onAllNodes(hasContentDescription(APP_NAME)).fetchSemanticsNodes()
    private val over get() = !shown(R.string.setup_skip_all)

    private fun library(json: String) = stored("library").edit().putString("json", json).commit()

    /** What F148 counts as the person's, one of each. */
    private val anything = mapOf<String, () -> Unit>(
        "a catalog" to { stored("settings").edit().putString("catalog_boot", """{"f": "0123456789abcdef", "m": ["https://mirror.example.org/"], "ku": ["https://key.example.org/k"]}""").commit() },
        "a provider" to { Playback.secrets.setCatalogs("https://origin.example.org", "k", enabled = true, nebula = true) },
        "an addon" to { Playback.secrets.setAddons(listOf(FakeAddon.addon())) },
        "an account" to { Playback.secrets.setKey(Debrid.TORBOX, "k") },
        "a TMDB key" to { Playback.secrets.setTmdbKey("k") },
        "a Usenet server" to { Playback.secrets.setUsenetAccounts(com.nubusoft.replayer.usenet.parseAccounts(org.json.JSONArray("""[{"id": "7d444840-9dc0-41d1-b245-5ffdce74fad2", "name": "News", "host": "news.example.org", "port": 563, "user": "someone", "connections": 20, "role": "parallel", "enabled": true, "password": "p"}]"""))) },
        "a server" to { Playback.secrets.setNetworkServers(listOf(NetworkServer(Protocol.SMB, "nas.test"))) },
        "a list entry" to { library("""{"myList": [{"card": {"tmdbId": 1, "type": "movie", "title": "t"}, "added": "2026-12-01T20:00:00Z"}]}""") },
        "a watched mark" to { library("""{"watched": {"m:1": "2026-12-01T20:00:00Z"}}""") },
        "a resume point" to { library("""{"resume": {"m:1": {"position": 60000, "duration": 1, "updated": "2026-12-01T20:00:00Z"}}}""") },
    )

    /** B980, F174 */
    @Test fun `it is due only while nothing of the person's is here and it was never over`() {
        assertEquals("a new install", true to false, due() to prefs.setupDone)
        assertEquals("left half-way", true, due())
        prefs.volumeBoost = 150
        assertEquals("settings alone aren't data", true, due())
        for ((what, store) in anything) {
            fresh()
            store()
            assertEquals(what, false to true, due() to prefs.setupDone)
            // And for good: also once that is gone.
            listOf("secrets", "library").forEach { stored(it).edit().clear().commit() }
            stored("settings").edit().remove("catalog_boot").commit()
            Playback.secrets = Secrets(stored("secrets"))
            assertEquals("$what, removed since", false, due())
        }
    }

    /** B989 */
    @Test fun `the opening pages are seen whole on every screen, without scrolling or a count of steps`() {
        // The last of each kind of phone is what its bars leave of the smallest.
        val screens = mapOf(
            "phone" to "w360dp-h640dp-port-xhdpi", "phone-bars" to "w360dp-h576dp-port-xhdpi", "phone-tall" to "w412dp-h915dp-port-xhdpi",
            "phone-side" to "w640dp-h360dp-land-xhdpi", "phone-side-bars" to "w592dp-h328dp-land-xhdpi",
            "tablet" to "w1280dp-h800dp-land-xhdpi", "tablet-upright" to "w800dp-h1280dp-port-xhdpi", "tv" to TV.substringAfter("en-rUS-"),
        )
        // The one without it is last: once uninstalled, Robolectric doesn't see it again.
        for (kind in listOf("previous", "previous-update", "welcome")) for (language in listOf("es-rES", "en-rUS")) for ((name, screen) in screens) {
            fresh()
            FakePrevious(context).run { if (kind == "welcome") uninstall() else install(provides = kind == "previous") }
            open("$language-$screen", tv = name == "tv")
            val where = "$kind, $name, $language"
            rule.waitUntil(5_000) { logo().isNotEmpty() }
            rule.mainClock.advanceTimeBy(500)
            val root = rule.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().boundsInRoot
            val welcome = kind == "welcome"
            val title = rule.onNode(hasText(text(if (welcome) R.string.setup_tagline else R.string.import_title)) and !hasClickAction()).fetchSemanticsNode().boundsInRoot
            val main = if (welcome) R.string.setup_begin else if (kind == "previous") R.string.import_title else R.string.import_open_previous
            val buttons = (listOf(main) + listOfNotNull(R.string.setup_fresh.takeIf { !welcome }) + R.string.setup_skip_all).map { rule.onNode(hasText(text(it)) and hasClickAction()).fetchSemanticsNode() }
            val scrolls = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)).fetchSemanticsNodes()
            assertEquals("$where: it scrolls", listOf(0f), scrolls.map { it.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].maxValue() })
            for (b in buttons) assertTrue("$where: ${b.boundsInRoot} in $root", b.boundsInRoot.height == b.size.height.toFloat() && b.boundsInRoot.bottom <= root.bottom)
            val mark = logo().single().boundsInRoot
            if (root.width > root.height) assertTrue("$where: the logo isn't at the left", mark.right < title.left)
            else assertTrue("$where: the logo isn't on top", mark.bottom < title.top)
            assertTrue("$where: a small logo, $mark in $root", mark.height > root.height / 6)
            assertFalse("$where: a step", (1..5).any { n -> shown(R.string.setup_step, n, 4) || shown(R.string.setup_step, n, 5) })
        }
    }

    /** B981, B982 */
    @Test fun `its pages are the same in the same order on every kind of device, and Start ends it on Home`() {
        assertEquals(SetupPage.entries, setupPages(previous = true))
        for (device in DEVICES) {
            fresh()
            open(device)
            val pages = setupPages(previous = false)
            pages.forEachIndexed { i, page ->
                at(page, i, 4)
                val next = when (page) { SetupPage.WELCOME -> R.string.setup_begin; SetupPage.MORE -> R.string.setup_start; else -> R.string.setup_next }
                if (device == TV) wait("$page: the focus isn't on its main button") { focused(next) }
                assertEquals("no navigation bar", emptyList<Any>(), rule.onAllNodes(hasContentDescription(text(R.string.nav_movies))).fetchSemanticsNodes())
                press(next)
            }
            wait("Home isn't shown") { over && shown(R.string.addon_add) }
            if (device == TV) wait("B153: the focus isn't on what adds an addon") { focused(R.string.addon_add) }
            assertEquals("$device: never again", true to false, prefs.setupDone to due())
        }
    }

    /** B981 */
    @Test fun `on a TV its first page has the focus on its main button before any key, also if the last input was a touch`() {
        open(touched = true)
        wait("nothing has the focus") { focused(R.string.setup_begin) }
    }

    /** B416: at every text size, also when the page scrolls. The largest is over Android's own large text. */
    @Test fun `on a TV Up and Down stop at every row in order, and no page keeps the focus on its buttons`() {
        fun walk(code: Int, steps: Int) = List(steps) { key(code); focusedText() }
        for ((size, font) in listOf(100 to 1f, 130 to 1f, 130 to 1.3f)) {
            fresh()
            prefs.textSize = size
            textSize.intValue = size
            RuntimeEnvironment.setFontScale(font)
            begin()
            wait("the focus isn't on Next") { focused(R.string.setup_next) }
            val at = "text $size %, Android's $font"
            val (theme, opening, next) = listOf(R.string.theme_graphite, R.string.opening_soft, R.string.setup_next).map(::text)
            val up = walk(KeyEvent.KEYCODE_DPAD_UP, 4)
            assertEquals("$at, Up", listOf(opening, "$size %", theme), up.take(3))
            val language = up[3]
            assertTrue("$at: the language", language !in listOf(theme, next, ""))
            val down = walk(KeyEvent.KEYCODE_DPAD_DOWN, 8)
            assertEquals("$at, Down", theme, down.first())
            // The themes take more than one line.
            val rows = down.dropWhile { it != "$size %" }
            assertEquals("$at, Down", listOf("$size %", opening), rows.take(2))
            assertTrue("$at, Down: ${rows[2]}", rows[2] in listOf(next, text(R.string.setup_skip_all)))
            // A line's end is its end: the button below isn't to the right of it.
            repeat(3) { key(KeyEvent.KEYCODE_DPAD_UP) }
            assertEquals(at, theme, focusedText())
            val right = walk(KeyEvent.KEYCODE_DPAD_RIGHT, 12)
            assertTrue("$at, Right: $right", next !in right && right[10] == right[11])
            press(R.string.setup_next)
            wait("$at: the focus isn't on Next") { focused(R.string.setup_next) }
            assertEquals("$at, the sources", text(R.string.setup_add_here), walk(KeyEvent.KEYCODE_DPAD_UP, 1).single())
            press(R.string.setup_next)
            wait("$at: the focus isn't on Next") { focused(R.string.setup_next) }
            assertEquals("$at, ahead", listOf(R.string.addon_ahead_on, R.string.prepare_on, R.string.preview_on).map(::text), walk(KeyEvent.KEYCODE_DPAD_UP, 3))
            press(R.string.setup_next)
            wait("$at: the focus isn't on Start") { focused(R.string.setup_start) }
        }
    }

    @Test fun `Skip all leaves what was chosen and goes to Home`() {
        begin()
        press(R.string.setup_next)
        press(R.string.setup_next)
        at(SetupPage.AHEAD, 3, 4)
        press(R.string.prepare_on)
        press(R.string.setup_skip_all)
        wait("Home isn't shown") { over && shown(R.string.addon_add) }
        assertEquals(listOf(true, false, true, true), prefs.run { listOf(setupDone, prepare, preview, addonAhead) })
    }

    @Test fun `Back goes to the page before, and on the first one skips it all`() {
        begin()
        press(R.string.setup_next)
        press(R.string.setup_next)
        back()
        at(SetupPage.SOURCES, 2, 4)
        back()
        at(SetupPage.LOOK, 1, 4)
        back()
        welcomed()
        assertEquals(false, prefs.setupDone)
        back()
        wait("Home isn't shown") { over && shown(R.string.addon_add) }
        assertEquals(true, prefs.setupDone)
    }

    /** B980, B163 */
    @Test fun `it waits for the opening, which it doesn't cut short`() {
        rule.mainClock.autoAdvance = false
        open(PHONE, opening = true)
        rule.mainClock.advanceTimeBy(500)
        assertEquals("read out under the logo", false, shown(R.string.setup_begin))
        rule.mainClock.autoAdvance = true
        rule.waitUntil(20_000) { shown(R.string.setup_begin) }
        welcomed()
    }

    /** B981, B983, B985 */
    @Test fun `what is chosen is in force and saved at once`() {
        begin()
        press(R.string.theme_light)
        assertEquals("light" to "light", chosenTheme.value.id to prefs.theme)
        rule.onNode(hasText("115 %") and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        press(R.string.opening_silent)
        assertEquals(Triple(115, 115, com.nubusoft.replayer.player.Opening.SILENT), Triple(textSize.intValue, prefs.textSize, prefs.opening))
        press(R.string.setup_next)
        press(R.string.setup_next)
        assertEquals("on at first", listOf(true, true, true), prefs.run { listOf(preview, prepare, addonAhead) })
        listOf(R.string.preview_on, R.string.prepare_on, R.string.addon_ahead_on).forEach(::press)
        // The app is closed here: what was chosen stays, and the setup comes back, as it isn't over.
        assertEquals(listOf(false, false, false, false), UserPrefs(stored("settings")).run { listOf(setupDone, preview, prepare, addonAhead) })
        assertEquals(true, due())
    }

    @Test fun `what only a TV has isn't asked elsewhere`() {
        for (device in DEVICES) {
            fresh()
            begin(device)
            assertEquals(device, device == TV, shown(R.string.opening))
            press(R.string.setup_next)
            assertEquals(device, device == TV, shown(R.string.setup_add_here))
            press(R.string.setup_next)
            assertEquals(device, device == TV, shown(R.string.preview))
            assertEquals(device, true, shown(R.string.prepare) && shown(R.string.addon_ahead))
            press(R.string.setup_next)
            assertEquals(device, device == TV, shown(R.string.setup_more_screen) && shown(R.string.setup_more_phone))
            assertEquals(device, true, listOf(R.string.setup_more_languages, R.string.setup_more_quality, R.string.setup_more_sound, R.string.setup_more_subtitles, R.string.setup_more_storage).all { shown(it) })
            assertEquals("$device: updates only where Settings has them", AppUpdates.enabled, shown(R.string.setup_more_update))
        }
    }

    /** B984 */
    @Test fun `on a TV what arrives from the phone is marked live, and the setup stays`() {
        begin()
        press(R.string.setup_next)
        val lines = mapOf<Int, () -> Unit>(
            R.string.setup_have_addons to { Playback.secrets.setAddons(listOf(FakeAddon.addon())) },
            R.string.setup_have_tmdb to { Playback.secrets.setTmdbKey("k") },
            R.string.setup_have_debrid to { Playback.secrets.setKey(Debrid.TORBOX, "k") },
            R.string.setup_have_servers to { Playback.secrets.setNetworkServers(listOf(NetworkServer(Protocol.SMB, "nas.test"))) },
        )
        for ((line, arrive) in lines) {
            assertEquals(text(line), true to false, shown(line) to chosen(line))
            activity!!.onActivity { arrive() }
            wait("${text(line)} isn't marked") { chosen(line) }
        }
        at(SetupPage.SOURCES, 2, 4)
        // F174: it won't come back, whatever happens from here on.
        wait("not written down") { prefs.setupDone }
    }

    @Test fun `on a TV Add here opens the addons' form and Back returns to it`() {
        begin()
        press(R.string.setup_next)
        press(R.string.setup_add_here)
        wait("the form isn't open") { focused(R.string.addon_kind_stremio) || shown(R.string.addon_kind_stremio) }
        back()
        at(SetupPage.SOURCES, 2, 4)
        wait("the focus isn't where it was") { focused(R.string.setup_add_here) }
        press(R.string.setup_next)
        back()
        wait("a page opened again starts on its main button") { focused(R.string.setup_next) }
    }

    @Test fun `on a phone or tablet each line opens its own form in Settings and comes back`() {
        val forms = mapOf(R.string.setup_have_addons to R.string.addon_kind_stremio, R.string.setup_have_tmdb to R.string.tmdb_key, R.string.setup_have_debrid to R.string.usenet_add, R.string.setup_have_servers to R.string.network_add)
        for (device in listOf(PHONE, TABLET)) {
            fresh()
            begin(device)
            press(R.string.setup_next)
            for ((line, form) in forms) {
                press(line)
                wait("${text(line)} has no form") { rule.onAllNodes(hasText(text(form), substring = true)).fetchSemanticsNodes().isNotEmpty() }
                if (line == R.string.setup_have_tmdb) back() else press(R.string.back)
                at(SetupPage.SOURCES, 2, 4)
            }
        }
    }

    /** B982 */
    @Test fun `with the previous Replayer here its page comes first, and Start from scratch goes on`() {
        FakePrevious(context).install()
        open()
        at(SetupPage.PREVIOUS, 1, 5)
        assertEquals(true, shown(R.string.import_offer))
        wait("the focus isn't on bringing it") { focused(R.string.import_title) }
        press(R.string.setup_fresh)
        welcomed()
        press(R.string.setup_begin)
        at(SetupPage.LOOK, 2, 5)
        assertEquals(false, prefs.setupDone)
        back()
        welcomed()
        back()
        at(SetupPage.PREVIOUS, 1, 5)
        shadowOf(context).clearNextStartedActivities()
        press(R.string.import_title)
        assertEquals(ImportActivity::class.java.name, shadowOf(context).nextStartedActivity?.component?.className)
        assertEquals("not brought yet", false, prefs.setupDone)
    }

    @Test fun `one that hands nothing over yet is to be updated there, and another app isn't it`() {
        val previous = FakePrevious(context).install(provides = false)
        open()
        at(SetupPage.PREVIOUS, 1, 5)
        assertEquals(listOf(true, true, false), listOf(R.string.import_needs_update, R.string.setup_fresh, R.string.import_offer).map { shown(it) })
        assertEquals(0, rule.onAllNodes(hasText(text(R.string.import_title)) and hasClickAction()).fetchSemanticsNodes().size)
        wait("the focus isn't on opening it") { focused(R.string.import_open_previous) }
        val icon = android.content.ComponentName(previous.name, "${previous.name}.Main")
        shadowOf(context.packageManager).run {
            addActivityIfNotPresent(icon)
            addIntentFilterForActivity(icon, android.content.IntentFilter(android.content.Intent.ACTION_MAIN).apply { addCategory(android.content.Intent.CATEGORY_LAUNCHER) })
        }
        shadowOf(context).clearNextStartedActivities()
        press(R.string.import_open_previous)
        assertEquals(icon, shadowOf(context).nextStartedActivity?.component)
        // Updated meanwhile, and back here.
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        previous.install()
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        wait("it isn't offered") { shown(R.string.import_offer) }
        wait("the focus isn't on bringing it") { focused(R.string.import_title) }
        previous.install(FakePrevious.THEIRS)
        open()
        welcomed()
    }

    /** B982, in both of its states, and B988. */
    @Test fun `the previous app's page and the welcome have the logo over the theme's glow, in the brand's colours or a light theme's own`() {
        for ((page, help, main) in listOf(
            Triple(SetupPage.PREVIOUS, R.string.import_offer, R.string.import_title), Triple(SetupPage.PREVIOUS, R.string.import_needs_update, R.string.import_open_previous),
            Triple(SetupPage.WELCOME, R.string.setup_welcome_help, R.string.setup_begin),
        )) {
            FakePrevious(context).run { if (page == SetupPage.PREVIOUS) install(provides = help == R.string.import_offer) else uninstall() }
            for (device in DEVICES) {
                fresh()
                open(device)
                for (theme in Themes) {
                    activity!!.onActivity { chosenTheme.value = theme }
                    rule.waitForIdle()
                    val where = "$page, ${theme.id} on $device"
                    val logo = logo().single().boundsInRoot
                    val root = rule.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().boundsInRoot
                    assertEquals("$where: $logo in $root", true, logo.height > 0 && logo.height <= root.height / 2 + 1)
                    assertEquals("$where: its text and button", true, shown(help) && box(main).height > 0)
                    assertEquals("$where: its colour", true, (if (theme.light) theme.palette.accentText else Tokens.brandMint).toArgb() in colours())
                }
            }
        }
    }

    /** F149 */
    @Test fun `About offers to uninstall the previous app only while it is here with nothing left to give`() {
        prefs.setupDone = true
        fun about() { open(); if (shown(R.string.setup_fresh)) press(R.string.setup_fresh); press(R.string.nav_settings); press(R.string.settings_about) }
        about()
        assertEquals("not here", false, shown(R.string.import_uninstall))
        val previous = FakePrevious(context).install()
        about()
        assertEquals("still to be brought", false, shown(R.string.import_uninstall))
        Playback.secrets.setTmdbKey("k")
        about()
        wait("it isn't offered") { shown(R.string.import_uninstall) }
        shadowOf(context).clearNextStartedActivities()
        press(R.string.import_uninstall)
        assertEquals("package:${previous.name}", shadowOf(context).nextStartedActivity?.dataString)
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        previous.uninstall()
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        wait("it is still offered") { !shown(R.string.import_uninstall) }
        previous.install(FakePrevious.THEIRS)
        about()
        assertEquals("another app", false, shown(R.string.import_uninstall))
    }

    /** F150, B982 */
    @Test fun `the previous app's page comes back alone at every start while nothing is set up, and goes to Home`() {
        FakePrevious(context).install()
        for (device in DEVICES) {
            fresh()
            open(device)
            press(R.string.setup_fresh)
            press(R.string.setup_skip_all)
            wait("Home isn't shown") { shown(R.string.addon_add) }
            repeat(2) {
                open(device)
                wait("$device: it isn't offered again") { shown(R.string.import_offer) }
                assertEquals("no setup to count or skip", false, shown(R.string.setup_step, 1, 1) || shown(R.string.setup_skip_all))
                if (device == TV) wait("the focus isn't on bringing it") { focused(R.string.import_title) }
                if (it == 0) press(R.string.setup_fresh) else back()
                wait("$device: Home isn't shown") { !shown(R.string.import_offer) && shown(R.string.addon_add) }
            }
        }
    }

    @Test fun `the previous app's page alone goes when it does`() {
        val previous = FakePrevious(context).install()
        prefs.setupDone = true
        open()
        wait("it isn't offered") { shown(R.string.import_offer) }
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        previous.uninstall()
        activity!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        wait("Home isn't shown") { !shown(R.string.import_offer) && shown(R.string.addon_add) }
    }

    /** F148 */
    @Test fun `with anything of the person's here the import is never offered, whether the setup was over or not`() {
        FakePrevious(context).install()
        prefs.setupDone = true
        prefs.volumeBoost = 150
        assertEquals("settings alone aren't data", true, due())
        for ((what, store) in anything) for (done in listOf(false, true)) {
            fresh()
            prefs.setupDone = done
            store()
            assertEquals(what, false, due())
        }
    }

    @Test fun `what arrives during the setup takes the previous app's page away`() {
        FakePrevious(context).install()
        open()
        press(R.string.setup_fresh)
        press(R.string.setup_begin)
        at(SetupPage.LOOK, 2, 5)
        activity!!.onActivity { Playback.secrets.setKey(Debrid.TORBOX, "k") }
        at(SetupPage.LOOK, 1, 4)
    }

    /** F150 */
    @Test fun `Settings has no way to bring the previous app's data`() {
        FakePrevious(context).install()
        prefs.setupDone = true
        for (device in DEVICES) {
            open(device)
            press(R.string.setup_fresh)
            press(R.string.nav_settings)
            val sections = listOf(R.string.addons, R.string.content_providers, R.string.tmdb, R.string.interface_title, R.string.playback, R.string.subtitles, R.string.storage, R.string.settings_about)
            for (section in sections) {
                press(section)
                assertEquals("${text(section)} on $device", false, shown(R.string.import_title))
                if (device == PHONE) press(R.string.back)
            }
        }
    }

    /** B980 */
    @Test fun `Settings opens it again, from the page after the previous app's and changing nothing`() {
        FakePrevious(context).install()
        prefs.setupDone = true
        prefs.prepare = false
        Playback.secrets.setTmdbKey("k")
        open()
        assertEquals("not by itself", true, over)
        press(R.string.nav_settings)
        press(R.string.settings_about)
        val before = stored("settings").all
        press(R.string.setup_again)
        welcomed()
        assertEquals(before, stored("settings").all)
        press(R.string.setup_skip_all)
        wait("Home isn't shown") { over && shown(R.string.addon_add) }
    }

    /** A theme from a file, with no colour, corner, measure or typeface of the app's own nine. */
    private fun imported(): AppTheme {
        val colours = listOf("background" to "#102030", "surface" to "#203040", "surface-high" to "#304050", "panel" to "#203141", "outline" to "#507090", "accent-fill" to "#a02040", "on-accent" to "#fff0e0", "accent-text" to "#ffc0a0", "text" to "#e0f0ff", "danger" to "#ff9080", "focus" to "#c0ff40", "on-focus" to "#102000", "success" to "#80ffc0")
            .joinToString { (name, hex) ->
                val parts = hex.drop(1).chunked(2).map { it.toInt(16) / 255.0 }
                """"$name": {"${'$'}type": "color", "${'$'}value": {"colorSpace": "srgb", "components": $parts, "hex": "$hex"}}"""
            }
        return com.nubusoft.replayer.themes.ThemeFile.read("""{"color": {$colours},
            "scale": {"${'$'}type": "number", "spacing": {"${'$'}value": 1.3}},
            "radius": {"${'$'}type": "dimension", "button": {"${'$'}value": {"value": 0, "unit": "px"}}},
            "font": {"family": {"${'$'}type": "fontFamily", "${'$'}value": "monospace"}}}""", "imported").theme.named("Tema")
    }

    /** The colours that fill something on screen. */
    private fun colours(): Set<Int> {
        lateinit var seen: Map<Int, Int>
        activity!!.onActivity { a ->
            val view = a.window.decorView
            val picture = android.graphics.Bitmap.createBitmap(view.width, view.height, android.graphics.Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(picture))
            val all = IntArray(view.width * view.height).also { picture.getPixels(it, 0, view.width, 0, 0, view.width, view.height) }
            // The corners of a square of 6 pixels, thicker than a letter's strokes and their smoothed edges.
            val w = view.width
            seen = all.indices.filter { it % w < w - 6 && it + 6 * w + 6 < all.size && all[it] == all[it + 6] && all[it] == all[it + 6 * w] && all[it] == all[it + 6 * w + 6] }.groupingBy { all[it] }.eachCount()
        }
        return seen.filterValues { it > 100 }.keys
    }

    /** The same but for how a faint colour is rounded. */
    private fun near(a: Int, b: Int) = listOf(0, 8, 16).all { kotlin.math.abs((a shr it and 255) - (b shr it and 255)) <= 1 }

    private fun box(id: Int) = rule.onNode(hasText(text(id)) and hasClickAction()).fetchSemanticsNode().boundsInRoot

    /** B335. What a page writes for itself is refused by ThemesTest; here it is seen to change, while it is on screen. */
    @Test fun `every page follows a theme changed under it, in its colours, measures, corners and type`() {
        FakePrevious(context).install()
        for (device in listOf(TV, PHONE)) {
            fresh()
            open(device)
            for (page in SetupPage.entries) {
                at(page, page.ordinal, 5)
                val next = when (page) { SetupPage.PREVIOUS -> R.string.setup_fresh; SetupPage.WELCOME -> R.string.setup_begin; SetupPage.MORE -> R.string.setup_start; else -> R.string.setup_next }
                // Those have the main button first, and on a phone all as wide as the page.
                val opening = page == SetupPage.PREVIOUS || page == SetupPage.WELCOME
                fun gap() = listOf(box(next), box(R.string.setup_skip_all)).sortedBy { if (device == TV) it.left else it.top }.let { (a, b) -> if (device == TV) b.left - a.right else b.top - a.bottom }
                fun words() = if (!opening) box(R.string.setup_skip_all).width else
                    rule.onNode(hasText(text(if (page == SetupPage.WELCOME) R.string.setup_tagline else page.title)) and !hasClickAction()).fetchSemanticsNode().boundsInRoot.width
                val where = "$page on $device"
                val before = colours()
                val width = words()
                val apart = gap()
                val theme = imported()
                activity!!.onActivity { chosenTheme.value = theme }
                rule.waitForIdle()
                val after = colours()
                val own = theme.palette.run { listOf(background, surface, accentFill, focus) }.map { it.toArgb() }
                val faint = listOf(Tokens.textSecondary, Tokens.textMuted).flatMap { t -> theme.palette.run { listOf(background, surface) }.map { t.compositeOver(it).toArgb() } }
                val every = own + faint + theme.palette.run { listOf(surfaceHigh, panel, outline, onAccent, accentText, text, danger, onFocus, success) }.map { it.toArgb() }
                assertEquals("$where: its background", true, own[0] in after)
                assertEquals("$where: its main button", true, own[if (device == TV) 3 else 2] in after)
                // Look shows each theme in its own colours, and the opening pages the brand's over a glow.
                if (page != SetupPage.LOOK && !opening) assertEquals("$where: what stayed as it was, or is of no theme", emptySet<String>(), (after intersect before).plus(after.filter { c -> every.none { near(c, it) } }).map { "%08x".format(it) }.toSet())
                // Three buttons in a TV's half take two lines, which a wider type breaks elsewhere.
                if (page != SetupPage.PREVIOUS || device != TV) assertEquals("$where: its spacing", apart * 1.3f, gap(), 1f)
                assertEquals("$where: its type", true, words() > width)
                activity!!.onActivity { chosenTheme.value = themeOf(null) }
                rule.waitForIdle()
                if (page != SetupPage.MORE) press(next)
            }
        }
    }
}
