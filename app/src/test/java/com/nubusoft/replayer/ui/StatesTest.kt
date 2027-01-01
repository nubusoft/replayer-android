// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.media3.common.Player
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nubusoft.replayer.R
import com.nubusoft.replayer.catalog.CatalogRepository
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.catalog.TitleCard
import com.nubusoft.replayer.data.AppUpdates
import com.nubusoft.replayer.data.CatalogState
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Playing
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.data.episodeKey
import com.nubusoft.replayer.data.movieKey
import com.nubusoft.replayer.nebula.NebulaError
import com.nubusoft.replayer.nebula.NebulaException
import com.nubusoft.replayer.player.FileFacts
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.linkOpens
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** What the TV shows, and where its focus is, when something is missing, slow or doesn't play. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "es-rES-w960dp-h540dp-land-television-xhdpi-notouch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StatesTest {
    @get:Rule val rule = createEmptyComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private lateinit var context: Context
    private lateinit var catalog: CatalogStore

    @After fun close() { textSize.intValue = 100; if (::activity.isInitialized) activity.close(); scope.cancel() }

    private fun open(library: Library = Library(null) {}, tv: Boolean = true, touch: Boolean = !tv, state: () -> CatalogState) {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(touch)
        interfaceMode.value = if (tv) InterfaceMode.TV else InterfaceMode.TOUCH
        chosenTheme.value = themeOf(null)
        context = ApplicationProvider.getApplicationContext()
        fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        Playback.secrets = Secrets(prefs("secrets"))
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(context)
        FileFactsStore.init(context)
        com.nubusoft.replayer.data.Kept.init(File(context.cacheDir, "test")) { 1L shl 30 }
        com.nubusoft.replayer.player.Ahead.init(context) { false }
        val user = UserPrefs(prefs("settings"))
        catalog = CatalogStore(tmp.root, "test", scope).apply { this.state.value = state() }
        val updates = AppUpdates(context, user, scope)
        val requested = mutableStateOf<com.nubusoft.replayer.work.TitleRef?>(null)
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { App(library, user, catalog, updates, requested) } }
            })
        }
        rule.waitForIdle()
    }

    private fun repo(titles: Int = 24, name: String = "nebula") = checkNotNull(CatalogRepository.open(smallCatalog(File(tmp.root, "$name.sqlite"), titles)))
    private fun focusedText() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().flatMap { it.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }.joinToString { it.text }
    private fun text(id: Int) = context.getString(id)
    private fun wait(text: String) = rule.waitUntil(10_000) { rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun focused(text: String) = rule.onAllNodes(isFocused() and hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()

    private fun key(code: Int) {
        activity.onActivity { a -> for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) a.dispatchKeyEvent(KeyEvent(action, code)) }
        rule.waitForIdle()
    }

    private fun press(label: String) {
        val node = rule.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction())[0]
        repeat(2) { node.performSemanticsAction(SemanticsActions.RequestFocus); rule.waitForIdle() }
        // Home may be giving the focus to its first card meanwhile.
        repeat(10) { if (runCatching { node.assertIsFocused() }.isFailure) { Thread.sleep(100); node.performSemanticsAction(SemanticsActions.RequestFocus); rule.waitForIdle() } }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
    }

    @Test fun `My List reads local genres popularity and dates only for saved titles`() {
        repo().use { titles ->
            val saved = listOf(2L, 1L).map { requireNotNull(titles.card(it)) }
            val entries = titles.listEntries(saved)
            assertEquals(saved, entries.map { it.card })
            assertEquals(listOf("Ciencia ficción", "Animación", "Documental"), entries.first().genres)
            assertEquals(listOf(198.0, 199.0), entries.map { it.popularity })
            assertEquals("2020-01-01", entries.first().date)
        }
    }

    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `My List distinguishes an empty list from a filter with no matches`() {
        val library = Library(null) {}
        open(library, tv = false) { CatalogState.Ready(repo()) }
        wait("Avatar")
        tap(text(R.string.nav_my_list))
        wait(text(R.string.my_list_empty))
        library.setInMyList(TitleCard(800, 9000, MediaType.MOVIE, "Gone", 2021, null, null, null, Quality.UNKNOWN, false), true)
        wait("Gone")
        tap(text(R.string.filter_all_kinds))
        val series = rule.onAllNodes(hasText(text(R.string.nav_series)) and hasClickAction())
        series[series.fetchSemanticsNodes().lastIndex].performSemanticsAction(SemanticsActions.OnClick)
        wait(text(R.string.nothing_here))
        tap(text(R.string.nav_movies))
        tap(text(R.string.nav_my_list))
        wait(text(R.string.nothing_here))
    }

    @Test fun `each grid keeps its own scroll and focus across tabs`() {
        val library = Library(null) {}
        val titles = repo(300)
        library.setInMyList(requireNotNull(titles.card(3L)), true)
        open(library) { CatalogState.Ready(titles) }
        wait("Avatar")
        fun enter(tab: Int) {
            press(text(tab))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            settle()
        }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        enter(R.string.nav_movies)
        repeat(6) { key(KeyEvent.KEYCODE_DPAD_DOWN); settle() }
        val movie = focusedText()
        assertEquals(true, movie.substringAfterLast(' ').toInt() > 20)
        val top = rule.onAllNodes(isFocused()).fetchSemanticsNodes().single().boundsInRoot.top
        enter(R.string.nav_series)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        rule.waitUntil(5_000) { focused("Padre de familia 2") }
        enter(R.string.nav_my_list)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        rule.waitUntil(5_000) { focused("Teléfono rojo") }
        press(text(R.string.nav_search))
        rule.onNode(hasSetTextAction()).performTextReplacement("Padre")
        wait("Padre de familia 2")
        enter(R.string.nav_movies)
        assertEquals(movie, focusedText())
        assertEquals(top, rule.onAllNodes(isFocused()).fetchSemanticsNodes().single().boundsInRoot.top, 10f)
    }

    @Test fun `a first download that failed says so in every tab that needs it`() {
        open { CatalogState.Failed(NebulaException(NebulaError.NETWORK, "test"), null) }
        for (tab in listOf(R.string.nav_home, R.string.nav_movies, R.string.nav_series, R.string.nav_search, R.string.nav_random)) {
            press(text(tab))
            wait(text(R.string.sync_failed))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Retry is reachable from ${text(tab)}", true, focused(text(R.string.retry)))
        }
    }

    /** B990, F181: an addon of IMDb ids alone that had begun to refuse just before the key came. */
    @Test fun `without the TMDB key it says so with a button to it, and with it the titles come without a restart`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        var key = false
        val film = """{"metas": [{"id": "tt0010378", "type": "movie", "name": "Big Buck Bunny"}]}"""
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("catalog/movie/popular.json" to film))
        val addons = com.nubusoft.replayer.addon.Addons({ Playback.secrets }, fake.client(), { on ->
            com.nubusoft.replayer.addon.AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on, com.nubusoft.replayer.addon.IdSources(hasKey = { key }, tmdb = { org.json.JSONObject("""{"movie_results": [{"id": 10378}]}""") }))
        }, { _, _ -> null })
        com.nubusoft.replayer.addon.Addons.shared = addons
        try {
            open {
                Playback.secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon()))
                addons.titles.ask(MediaType.MOVIE, 1, again = true)
                CatalogState.Ready(CatalogRepository.combined(File(tmp.root, "none.sqlite"))!!)
            }
            Playback.secrets.onTmdbKey = { addons.titles.forget(); catalog.reload() }
            wait(text(R.string.needs_tmdb))
            rule.waitUntil(5_000) { focused(text(R.string.needs_tmdb_add)) }
            press(text(R.string.nav_movies))
            rule.waitUntil(10_000) { rule.onAllNodes(hasText(text(R.string.needs_tmdb))).fetchSemanticsNodes().isNotEmpty() }
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertTrue(focusedText(), focused(text(R.string.needs_tmdb_add)))
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            // By remote the focus rests on what is around the field, which OK opens.
            val field = isFocused() and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasSetTextAction())
            rule.waitUntil(5_000) { rule.onAllNodes(field, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
            wait(text(R.string.tmdb_key))
            fake.status = 429
            addons.titles.forget()
            addons.titles.ask(MediaType.MOVIE, 1, again = true)
            fake.status = 200
            key = true
            Playback.secrets.onTmdbKey()
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.needs_tmdb))).fetchSemanticsNodes().size)
        } finally {
            com.nubusoft.replayer.addon.Addons.shared = null
        }
    }

    /** B156 */
    @Test fun `why the first download failed is said plainly`() {
        fun why(error: NebulaError, cause: Throwable? = null, online: Boolean = true) = syncErrorText(NebulaException(error, "secret words", cause), online)
        assertEquals(R.string.sync_network, why(NebulaError.NETWORK, online = false))
        assertEquals(R.string.resolver_offline, why(NebulaError.NETWORK))
        assertEquals(R.string.sync_refused, why(NebulaError.REFUSED))
        assertEquals("a day's code that has expired", R.string.sync_refused, why(NebulaError.CODE_REVOKED))
        val answers = mapOf(400 to R.string.sync_refused, 403 to R.string.sync_refused, 404 to R.string.sync_refused, 500 to R.string.resolver_offline, 503 to R.string.resolver_offline, 302 to R.string.unknown_error)
        for ((status, said) in answers) assertEquals("$status", said, why(com.nubusoft.replayer.nebula.refusal(status)))
        // Nobody listens there.
        val port = java.net.ServerSocket(0).use { it.localPort }
        val refused = org.junit.Assert.assertThrows(NebulaException::class.java) { com.nubusoft.replayer.nebula.HttpsTransport("x").get("https://127.0.0.1:$port/", 9) }
        assertEquals(R.string.resolver_offline, syncErrorText(refused, online = true))
        assertEquals(R.string.resolver_offline, why(NebulaError.NETWORK, java.net.SocketTimeoutException()))
        val full = listOf(java.io.IOException("write failed: ENOSPC (No space left on device)"), RuntimeException("x", java.io.IOException("No space left on device")), RuntimeException("Error code: 13, message: database or disk is full"))
        for (e in full) assertEquals("$e", R.string.sync_space, why(NebulaError.STORAGE, e))
        for (e in NebulaError.entries - NebulaError.NETWORK - NebulaError.REFUSED - NebulaError.CODE_REVOKED) assertEquals("$e", R.string.unknown_error, why(e))
    }

    /** B154 */
    @Test fun `with no provider on it says where to add one, and with one whose titles can't be read there is a retry`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        fun origin(key: String, on: Boolean) {
            val stored = context.getSharedPreferences("secrets", Context.MODE_PRIVATE)
            stored.edit().putString("originKey", key).putString("catalogSettings", """{"url": "https://origin.test", "enabled": $on, "nebula": false}""").commit()
            Playback.secrets = Secrets(stored)
        }
        val key = Secrets(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets", Context.MODE_PRIVATE)).encrypt("k")
        open { origin(key, false); CatalogState.Empty }
        fun none() = rule.onAllNodes(hasText(text(R.string.catalog_not_configured_tv))).fetchSemanticsNodes().size
        for (tab in listOf(R.string.nav_home, R.string.nav_movies, R.string.nav_random)) {
            press(text(tab))
            wait(text(R.string.catalog_not_configured_tv))
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.retry))).fetchSemanticsNodes().size)
        }
        // Without a key that can be read it is as if it had never been added.
        origin("not one", true)
        kotlinx.coroutines.runBlocking { catalog.open() }
        assertEquals(CatalogState.Empty, catalog.state.value)
        origin(key, true)
        File(tmp.root, "catalog.sqlite").mkdirs()
        kotlinx.coroutines.runBlocking { catalog.open() }
        for (tab in listOf(R.string.nav_home, R.string.nav_movies, R.string.nav_random)) {
            press(text(tab))
            wait(text(R.string.sync_failed))
            assertEquals(0, none())
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("Retry is reachable from ${text(tab)}", true, focused(text(R.string.retry)))
        }
    }

    /** B152 */
    @Test fun `a folder of the user's servers is a provider, also while nothing was found in it`() {
        open {
            UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE)).networkLibrary = listOf(com.nubusoft.replayer.network.LibraryFolder(com.nubusoft.replayer.network.NetworkAddress.parse("net:a/M")!!))
            CatalogState.Empty
        }
        for (tab in listOf(R.string.nav_home, R.string.nav_movies)) {
            press(text(tab))
            wait(text(R.string.home_empty))
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.addon_add))).fetchSemanticsNodes().size)
        }
    }

    @Test fun `a catalog with nothing for Home says so`() {
        open { CatalogState.Ready(repo(0)) }
        wait(text(R.string.home_empty))
    }

    @Test fun `a row goes on past its first 30 titles, stays put in a sync and goes round at its end`() {
        open { CatalogState.Ready(repo(90)) }
        wait("Avatar")
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        val first = focusedText()
        val seen = linkedSetOf(first)
        repeat(39) {
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.waitUntil(5_000) { focusedText() !in seen }
            seen += focusedText()
        }
        // A sync brings another catalog: the focus is still on the 40th.
        activity.onActivity { catalog.state.value = CatalogState.Ready(repo(90, "renewed")) }
        repeat(20) { rule.waitForIdle(); Thread.sleep(20) }
        assertEquals("the sync moved it", seen.last(), focusedText())
        repeat(5) {
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.waitUntil(5_000) { focusedText() !in seen }
            seen += focusedText()
        }
        assertEquals("all 45 films", 45, seen.size)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { focusedText() == first }
    }

    /** A sync's new catalog: without the titles [gone]. */
    private fun renewed(name: String, vararg gone: Int): CatalogRepository {
        val file = smallCatalog(File(tmp.root, "$name.sqlite"), 300)
        com.nubusoft.replayer.nebula.CatalogDb.open(file).use { db -> gone.forEach { db.exec("DELETE FROM rb_titles WHERE id = $it") } }
        return checkNotNull(CatalogRepository.open(file))
    }

    private fun settle() = repeat(20) { rule.waitForIdle(); Thread.sleep(20) }

    /** B259 */
    @Test fun `a sync leaves an open grid as long as it was, with the focus on its title or the one in its place`() {
        open { CatalogState.Ready(repo(300)) }
        wait("Avatar")
        // Home takes the focus once it is up.
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press(text(R.string.nav_movies))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        // Past the first page of 60.
        repeat(14) { key(KeyEvent.KEYCODE_DPAD_DOWN); settle() }
        val at = focusedText()
        val id = at.substringAfterLast(' ').toInt()
        assertEquals("past the first page, on $at", true, id > 130)
        fun top() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().single().boundsInRoot.top
        val height = top()

        // While the new one is read, the old one stays.
        val next = renewed("second", 1, 3, 5)
        val reader = CatalogRepository::class.java.getDeclaredField("nebula").apply { isAccessible = true }.get(next)!!
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        thread { synchronized(reader) { locked.countDown(); release.await() } }
        locked.await()
        try {
            activity.onActivity { catalog.state.value = CatalogState.Ready(next) }
            settle()
            assertEquals("while it is read", at, focusedText())
        } finally { release.countDown() }
        settle()
        assertEquals("three titles before it have gone", at, focusedText())
        assertEquals("it moved on the screen", height, top(), 1f)

        // Its title goes: the next one takes its place.
        activity.onActivity { catalog.state.value = CatalogState.Ready(renewed("third", 1, 3, 5, id)) }
        settle()
        assertEquals("the one after $at", "${id + 2}", focusedText().substringAfterLast(' '))
        assertEquals("the grid moved", height, top(), 10f)

        // Under a title's page too.
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { focused("Reproducir") }
        activity.onActivity { catalog.state.value = CatalogState.Ready(renewed("fourth", 1, 3, 5, 7, 9, id)) }
        settle()
        key(KeyEvent.KEYCODE_BACK)
        Thread.sleep(500)
        settle()
        assertEquals("back from its page", "${id + 2}", focusedText().substringAfterLast(' '))
    }

    /** B107: the card that had the focus went, and the first one isn't laid out where the rows are. */
    @Test fun `Home is entered from the bar also when its rows changed while they were scrolled down`() {
        open { CatalogState.Ready(repo(300)) }
        wait("Avatar")
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        val first = focusedText()
        repeat(4) { key(KeyEvent.KEYCODE_DPAD_DOWN); settle() }
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT); settle() }
        val low = focusedText()
        assertEquals("further down", true, low.isNotEmpty() && low != first)
        press(text(R.string.nav_movies))
        settle()
        val gone = low.substringAfterLast(' ').toInt()
        activity.onActivity { catalog.state.value = CatalogState.Ready(renewed("without", gone)) }
        settle()
        press(text(R.string.nav_home))
        settle()
        assertEquals("still on the bar", 1, rule.onAllNodes(isFocused() and hasContentDescription(text(R.string.nav_home))).fetchSemanticsNodes().size)
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { focusedText().startsWith("Avatar") }
        assertEquals(first, focusedText())
    }

    @Test fun `a grid starts at its beginning once other providers fill it`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        open { CatalogState.Ready(repo(300)) }
        wait("Avatar")
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press(text(R.string.nav_movies))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        settle()
        val first = focusedText()
        repeat(8) { key(KeyEvent.KEYCODE_DPAD_DOWN); settle() }
        assertEquals("further down", true, focusedText() != first)
        press(text(R.string.nav_settings))
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("catalog/movie/popular.json" to """{"metas": []}"""))
        val addons = com.nubusoft.replayer.addon.Addons({ Playback.secrets }, fake.client(), { on -> com.nubusoft.replayer.addon.AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on) }, { _, _ -> null })
        try {
            Playback.secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon()))
            val local = com.nubusoft.replayer.catalog.NebulaReader.open(smallCatalog(File(tmp.root, "more.sqlite"), 300))
            activity.onActivity { catalog.state.value = CatalogState.Ready(CatalogRepository(local, null, File(tmp.root, "catalog.sqlite"), null, addons)) }
            settle()
            press(text(R.string.nav_movies))
            settle()
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.waitUntil(5_000) { focusedText() == first }
        } finally {
            activity.close()
            addons.titles.close()
        }
    }

    private fun field(label: Int) = rule.onNode(hasText(text(label)) and hasSetTextAction())
    private fun typed(label: Int) = field(label).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
    private fun tap(label: String) {
        rule.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** B409 */
    @Test fun `what is typed in Settings stays until another section is opened`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.content_providers))
        // B19: only digits.
        field(R.string.usenet_total).performTextReplacement("-7a")
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press(text(R.string.nav_settings))
        assertEquals("back from another tab", "7", typed(R.string.usenet_total))
        press(text(R.string.tmdb))
        press(text(R.string.content_providers))
        assertEquals("back from another section", "16", typed(R.string.usenet_total))
    }

    /** B807 */
    @Test fun `a lower storage limit takes away at once what was used longest ago`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        val prefs = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
        // A byte for each of the limit's MB.
        val kept = com.nubusoft.replayer.data.Kept.run { init(tmp.newFolder("kept")) { prefs.diskBytes(it) shr 20 }; store }
        for (name in listOf("first", "second", "third")) { kept.put(KeptStore.PARTS, name, ByteArray(300)); Thread.sleep(5) }
        kept.get(KeptStore.PARTS, "first")
        press(text(R.string.nav_settings))
        press(text(R.string.storage))
        assertEquals(900L, kept.used)
        press("512 MB")
        rule.waitUntil(5_000) { kept.used <= 512 }
        assertEquals(listOf("first"), listOf("first", "second", "third").filter { kept.has(KeptStore.PARTS, it) })
    }

    /** B409, where the sections are a list. */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `on a phone what is typed in Settings stays until another section is opened`() {
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        tap(text(R.string.nav_settings))
        tap(text(R.string.content_providers))
        field(R.string.usenet_total).performTextReplacement("7")
        tap(text(R.string.nav_movies))
        tap(text(R.string.nav_settings))
        assertEquals("back from another tab", "7", typed(R.string.usenet_total))
        tap(text(R.string.back))
        tap(text(R.string.content_providers))
        assertEquals("back from the list", "7", typed(R.string.usenet_total))
        tap(text(R.string.back))
        tap(text(R.string.tmdb))
        tap(text(R.string.back))
        tap(text(R.string.content_providers))
        assertEquals("back from another section", "16", typed(R.string.usenet_total))
    }

    @Test fun `with no file that plays here there is no Play, and the files have the focus`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        activity.onActivity { FileFactsStore.put("nebula://1", FileFacts(Quality.UHD, null, emptyList(), emptyList(), emptyList(), playable = false, tracks = emptyList(), threeD = false)) }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press("Avatar 1")
        wait(text(R.string.title_unplayable))
        assertEquals("no Play", 0, rule.onAllNodes(hasText("Reproducir", substring = true)).fetchSemanticsNodes().size)
        rule.waitUntil(5_000) { focused(context.getString(R.string.files_n, 1)) }
    }

    /** F125: the only one, so Play is there. */
    @Test fun `the row of a file cut short says so`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        activity.onActivity { FileFactsStore.put("nebula://1", FileFacts(Quality.UHD, null, emptyList(), emptyList(), emptyList(), playable = true, tracks = emptyList(), threeD = false, cut = true)) }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press("Avatar 1")
        wait(context.getString(R.string.files_n, 1))
        press(context.getString(R.string.files_n, 1))
        wait(text(R.string.file_incomplete))
        assertEquals(0, rule.onAllNodes(hasText(text(R.string.file_unplayable))).fetchSemanticsNodes().size)
    }

    // Standard B329.
    @Test fun `an episode with no file that plays here is not started by itself, nor another in its place`() {
        val repo = repo()
        open { CatalogState.Ready(repo) }
        wait("Padre")
        val card = repo.browse(com.nubusoft.replayer.catalog.BrowseFilter(com.nubusoft.replayer.catalog.MediaType.SERIES), 0, 60).first { it.title == "Padre de familia 2" }
        val episodes = repo.episodes(card.titleId, 1)
        fun req(e: com.nubusoft.replayer.catalog.Episode) = com.nubusoft.replayer.player.PlayRequest(card, e.sources[0].uri, e.season, e.episode)
        assertEquals(2, nextEpisode(repo, req(episodes[0]), com.nubusoft.replayer.catalog.PlaybackPrefs())?.episode)
        assertEquals(null, blockedAfter(repo, req(episodes[0])))
        activity.onActivity { for (e in episodes.take(2)) FileFactsStore.put(e.sources[0].uri, FileFacts(Quality.UHD, null, emptyList(), emptyList(), emptyList(), playable = false, tracks = emptyList(), threeD = true)) }
        assertEquals("the third isn't played in its place", null, nextEpisode(repo, req(episodes[0]), com.nubusoft.replayer.catalog.PlaybackPrefs()))
        assertEquals(2, blockedAfter(repo, req(episodes[0]))?.episode)
        assertEquals("after the last there is nothing to say", null, blockedAfter(repo, req(episodes[2])))
        // Play would take the first episode, which is 3D now: the third isn't offered instead.
        press(text(R.string.nav_series))
        wait("Padre de familia 2")
        press("Padre de familia 2")
        wait(text(R.string.title_unplayable))
        assertEquals("no Play", 0, rule.onAllNodes(hasText("Reproducir", substring = true)).fetchSemanticsNodes().size)
        rule.waitUntil(5_000) { focused(text(R.string.episodes)) }
    }

    private fun noEpisodePlays(tv: Boolean) {
        open(tv = tv) { CatalogState.Ready(repo()) }
        activity.onActivity { for (i in 2..24 step 2) FileFactsStore.put("nebula://$i", FileFacts(Quality.UHD, null, emptyList(), emptyList(), emptyList(), playable = false, tracks = emptyList(), threeD = false)) }
        wait("Padre")
    }

    /** B374, B373, B393 */
    @Test fun `a random episode that doesn't come out is told in the tab, in a card's menu and on the series' page`() {
        noEpisodePlays(tv = true)
        press(text(R.string.nav_random))
        press(text(R.string.random_episode))
        wait(text(R.string.random_none))
        press(text(R.string.nav_series))
        wait("Padre de familia 2")
        rule.onAllNodes(hasText("Padre de familia 2") and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnLongClick)
        wait(text(R.string.random_episode_here))
        assertEquals(0, rule.onAllNodes(hasText(text(R.string.random_none))).fetchSemanticsNodes().size)
        rule.onNode(hasText(text(R.string.random_episode_here)) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        wait(text(R.string.random_none))
        activity.onActivity { CardMenu.value = null }
        rule.waitForIdle()
        press("Padre de familia 2")
        wait(text(R.string.title_unplayable))
        assertEquals(0, rule.onAllNodes(hasText(text(R.string.random_none))).fetchSemanticsNodes().size)
        press(text(R.string.random_episode_here))
        wait(text(R.string.random_none))
        assertTrue("the button keeps the focus", focused(text(R.string.random_episode_here)))
    }

    /** B374 */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `a phone's series page tells it too`() {
        noEpisodePlays(tv = false)
        tap(text(R.string.nav_series))
        wait("Padre de familia 2")
        tap("Padre de familia 2")
        wait(text(R.string.title_unplayable))
        rule.onNode(hasContentDescription(text(R.string.random_episode_here))).performSemanticsAction(SemanticsActions.OnClick)
        wait(text(R.string.random_none))
    }

    /** B330 */
    @Test fun `a title whose files can't be loaded opens, says so and asks again`() {
        // Takes the connection and says nothing, as a provider that is down.
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        thread { runCatching { while (true) server.accept().use { asked.incrementAndGet() } } }
        try {
            val base = "https://127.0.0.1:${server.localPort}"
            val file = File(tmp.root, "catalog.sqlite")
            fun origin() = CatalogRepository(null, com.nubusoft.replayer.origin.Origin(base, "test"), file)
            origin().close() // Makes the tables.
            com.nubusoft.replayer.nebula.CatalogDb.open(file).use { db ->
                db.exec("INSERT INTO titles VALUES ('movie', 907, '$base', '{\"tmdbid\":907,\"title\":\"Whiplash 7\",\"overview\":\"Lo que se sabe\"}')")
                db.exec("INSERT INTO pages VALUES ('$base', 'popular', 'movie', 0, 907)")
            }
            open { CatalogState.Ready(origin()) }
            press(text(R.string.nav_movies))
            wait("Whiplash 7")
            press("Whiplash 7")
            wait(text(R.string.files_failed))
            wait("Lo que se sabe")
            rule.waitUntil(5_000) { focused(text(R.string.retry)) }
            assertEquals("not the other message", 0, rule.onAllNodes(hasText(text(R.string.title_unplayable))).fetchSemanticsNodes().size)
            val before = asked.get()
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.waitUntil(5_000) { asked.get() > before }
            wait(text(R.string.files_failed))
            assertEquals("Retry keeps the focus", true, focused(text(R.string.retry)))
            // They come at last.
            activity.onActivity { catalog.state.value = CatalogState.Ready(repo()) }
            rule.waitUntil(5_000) { focused("Reproducir") }
            assertEquals("the message goes", 0, rule.onAllNodes(hasText(text(R.string.files_failed))).fetchSemanticsNodes().size)
        } finally { server.close() }
    }

    /** To the window of the menu or dialog that is open, as the device does. */
    private fun menuKey(code: Int, window: Int = 1) {
        val root = (rule.onAllNodes(isRoot())[window].fetchSemanticsNode().root as ViewRootForTest).view.rootView
        activity.onActivity { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) root.dispatchKeyEvent(KeyEvent(action, code)) }
        rule.waitForIdle()
    }

    /** The app's catalog with one addon beside it, that answers with [fake]'s pages. */
    private fun withAddon(fake: com.nubusoft.replayer.addon.FakeAddon, nebula: Boolean, lists: com.nubusoft.replayer.addon.KeptLists? = null, tv: Boolean = true, touch: Boolean = !tv, with: (CatalogRepository) -> Unit = {}, test: (com.nubusoft.replayer.addon.Addons) -> Unit) {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val addons = com.nubusoft.replayer.addon.Addons({ Playback.secrets }, fake.client(), { on ->
            com.nubusoft.replayer.addon.AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on, com.nubusoft.replayer.addon.IdSources(hasKey = { false }, tmdb = { null }))
        }, { _, _ -> null }, lists = lists)
        com.nubusoft.replayer.addon.Addons.shared = addons
        try {
            open(tv = tv, touch = touch) {
                Playback.secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon()))
                val local = if (nebula) com.nubusoft.replayer.catalog.NebulaReader.open(smallCatalog(File(tmp.root, "nebula.sqlite"), 3)) else null
                CatalogState.Ready(CatalogRepository(local, null, File(tmp.root, "catalog.sqlite"), null, addons).also(with))
            }
            test(addons)
        } finally {
            com.nubusoft.replayer.addon.Addons.shared = null
            activity.close()
            addons.titles.close()
        }
    }
    private fun file(name: String) = """{"streams": [{"url": "https://a.test/1", "behaviorHints": {"filename": "$name"}}]}"""

    /** B957, B958 */
    @Test fun `a film that only an addon has says that it asks, then why there is no Play, and Play comes with its files`() {
        val path = "stream/movie/tmdb%3A10378.json"
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(com.nubusoft.replayer.addon.FakeAddon.film(10378, "Big Buck Bunny")), path to null))
        withAddon(fake, nebula = false) {
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            assertEquals("no film's files are asked for from a list", emptyList<String>(), fake.asked.filter { it.startsWith("stream") })
            press("Big Buck Bunny")
            wait(text(R.string.files_failed))
            rule.waitUntil(5_000) { focused(text(R.string.retry)) }
            fake.pages[path] = file("Big.Buck.Bunny.1080p.mkv")
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            rule.waitUntil(5_000) { focused("Reproducir") }
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.files_failed))).fetchSemanticsNodes().size)
        }
    }

    /** F171 */
    @Test fun `files that were kept show while their addon is asked, and one that goes gives the focus to the first`() {
        val path = "stream/movie/tmdb%3A10378.json"
        fun files(vararg names: String) = """{"streams": [${names.joinToString { """{"url": "https://a.test/$it", "behaviorHints": {"filename": "$it.mkv", "videoSize": 5}}""" }}]}"""
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(com.nubusoft.replayer.addon.FakeAddon.film(10378, "Big Buck Bunny")), path to files("One.1080p")))
        val lists = com.nubusoft.replayer.addon.KeptLists(File(tmp.root, "lists"), { Playback.secrets })
        val answers = java.util.concurrent.CountDownLatch(1)
        fake.onAsked = { if (it == path) answers.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        withAddon(fake, nebula = false, lists) {
            lists.put(com.nubusoft.replayer.addon.FakeAddon.addon().id, com.nubusoft.replayer.addon.FilesOf(com.nubusoft.replayer.catalog.MediaType.MOVIE, 10378), files("One.1080p", "Two.720p").toByteArray()) { true }
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            press("Big Buck Bunny")
            rule.waitUntil(5_000) { focused("Reproducir") }
            press(context.getString(R.string.files_n, 2))
            wait(text(R.string.addon_looking))
            val window = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
            rule.runOnUiThread { for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) window.dispatchKeyEvent(KeyEvent(action, KeyEvent.KEYCODE_DPAD_DOWN)) }
            rule.waitForIdle()
            assertTrue(focused("720p"))
            answers.countDown()
            rule.waitUntil(5_000) { rule.onAllNodes(hasText(text(R.string.addon_looking))).fetchSemanticsNodes().isEmpty() }
            rule.waitUntil(5_000) { rule.onAllNodes(hasText("720p", substring = true)).fetchSemanticsNodes().isEmpty() }
            rule.waitUntil(5_000) { focused("1080p") }
        }
    }

    /** B321, F168 */
    @Test fun `the row of an addon's file says the service, and that it isn't ready`() {
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf(
            "catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(com.nubusoft.replayer.addon.FakeAddon.film(10378, "Big Buck Bunny")),
            "stream/movie/tmdb%3A10378.json" to """{"streams": [{"url": "https://a.test/1", "behaviorHints": {"filename": "Big.1080p.mkv", "service": "alldebrid", "cached": false}}]}""",
        ))
        withAddon(fake, nebula = false) {
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            press("Big Buck Bunny")
            wait(context.getString(R.string.files_n, 1))
            press(context.getString(R.string.files_n, 1))
            wait(text(R.string.file_not_ready))
            wait(" · AllDebrid")
            wait("Good test addon")
        }
    }

    private fun withAFile(tv: Boolean, test: (uri: String) -> Unit) {
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf(
            "catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(com.nubusoft.replayer.addon.FakeAddon.film(10378, "Big Buck Bunny")), "stream/movie/tmdb%3A10378.json" to file("Big.1080p.mkv"),
        ))
        withAddon(fake, nebula = false, tv = tv) { addons ->
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            if (tv) press("Big Buck Bunny") else click("Big Buck Bunny")
            wait(if (tv) context.getString(R.string.files_n, 1) else "1080p")
            test(addons.files(com.nubusoft.replayer.addon.FilesOf(MediaType.MOVIE, 10378)).single().uri)
        }
    }

    /** B991, B992 */
    @Test fun `Home's rows grow as TMDB's facts come, and no card moves`() {
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(
            com.nubusoft.replayer.addon.FakeAddon.film(1, "First"), com.nubusoft.replayer.addon.FakeAddon.film(2, "Second"), com.nubusoft.replayer.addon.FakeAddon.film(3, "Third"))))
        var knows = setOf<Int>()
        lateinit var repo: CatalogRepository
        withAddon(fake, nebula = false, with = { r ->
            repo = r
            r.hasKey = { true }
            r.askTmdb = { path, _ -> path.substringAfter("movie/").substringBefore("?").toIntOrNull()?.let { id -> if (id in knows) org.json.JSONObject("""{"vote_average": $id, "vote_count": 300, "release_date": "1990-01-01"}""") else throw java.io.IOException() } }
        }) {
            // The title logos would be asked for with it too.
            fun learn() { Playback.secrets.setTmdbKey("k"); try { repo.learn() } finally { Playback.secrets.setTmdbKey("") } }
            val top = context.getString(R.string.row_top_rated, text(R.string.nav_movies))
            val own = "Good test addon"
            wait(own)
            assertFalse(shows(top))
            fun cards(row: String): List<String> {
                val y = { n: androidx.compose.ui.semantics.SemanticsNode -> n.boundsInRoot.top }
                val from = y(rule.onAllNodes(hasText(row, substring = true)).fetchSemanticsNodes().first())
                return listOf("First", "Second", "Third").flatMap { t -> rule.onAllNodes(hasText(t) and hasClickAction()).fetchSemanticsNodes().map { t to it } }
                    .filter { y(it.second) >= from }.groupBy { y(it.second) }.minBy { it.key }.value.sortedBy { it.second.boundsInRoot.left }.map { it.first }
            }
            knows = setOf(1, 2)
            learn()
            wait(top)
            rule.waitForIdle()
            assertEquals(listOf("Second", "First"), cards(top))
            knows = setOf(1, 2, 3)
            learn()
            rule.waitUntil(5_000) { cards(top).size == 3 }
            assertEquals("the best of them, but it came later", listOf("Second", "First", "Third"), cards(top))
        }
    }

    /** B325 */
    @Test fun `OK on a file that couldn't be read says why, and plays it only if asked to`() = withAFile(tv = true) { uri ->
        press(context.getString(R.string.files_n, 1))
        wait("1080p")
        rule.runOnUiThread { com.nubusoft.replayer.player.Ahead.preparer.note(uri, com.nubusoft.replayer.nebula.ResolveException(com.nubusoft.replayer.nebula.ResolveError.RATE_LIMITED, status = 429), gettingLink = true) }
        rule.waitUntil(5_000) { focused("1080p") }
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        wait(text(R.string.resolver_limit))
        wait(text(R.string.file_failed_link) + " · HTTP 429")
        assertTrue(shows(text(R.string.file_unreadable)))
        rule.waitUntil(5_000) { focused(text(R.string.retry)) }
        menuKey(KeyEvent.KEYCODE_BACK, window = 2)
        rule.waitUntil(5_000) { !shows(text(R.string.resolver_limit)) }
        assertTrue("still on the list", shows("1080p"))
        rule.runOnUiThread { com.nubusoft.replayer.player.Ahead.preparer.note(uri, java.io.IOException("https://a.test/secret")) }
        rule.waitUntil(5_000) { focused("1080p") }
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { focused(text(R.string.retry)) }
        wait(text(R.string.file_unreadable_unknown))
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT, window = 2)
        assertTrue(focused(text(R.string.play)))
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT, window = 2)
        assertTrue(focused(text(R.string.close)))
        menuKey(KeyEvent.KEYCODE_DPAD_LEFT, window = 2)
        assertFalse("never the library message", shows(text(R.string.unknown_error)) || shows("secret"))
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER, window = 2)
        rule.waitUntil(5_000) { !shows(text(R.string.file_unreadable)) && !shows("1080p") }
    }

    /** B325 */
    @Test fun `by touch a file that couldn't be read says why too`() = withAFile(tv = false) { uri ->
        com.nubusoft.replayer.addon.Addons.ahead = { true }
        rule.runOnUiThread { com.nubusoft.replayer.player.Ahead.preparer.note(uri, com.nubusoft.replayer.nebula.ResolveException(com.nubusoft.replayer.nebula.ResolveError.NETWORK)) }
        rule.waitForIdle()
        val row = rule.onAllNodes(hasText("1080p", substring = true) and hasClickAction())
        row[row.fetchSemanticsNodes().lastIndex].performClick()
        wait(text(R.string.resolver_offline))
        click(text(R.string.close))
        rule.waitUntil(5_000) { !shows(text(R.string.resolver_offline)) }
        com.nubusoft.replayer.addon.Addons.ahead = { false }
    }

    /** B325 */
    @Test fun `retry replaces the title and reason on failure and closes on success`() {
        context = ApplicationProvider.getApplicationContext()
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        val attempt = androidx.compose.runtime.mutableIntStateOf(0)
        val open = androidx.compose.runtime.mutableStateOf(true)
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        if (open.value) UnreadableDialog(
                            com.nubusoft.replayer.player.unreadableText(
                                if (attempt.intValue == 0) java.net.SocketTimeoutException() else java.io.IOException(),
                                unsupported = attempt.intValue > 0,
                            ),
                            text(R.string.file_failed_read),
                            retry = { ++attempt.intValue == 2 },
                            close = { open.value = false },
                            play = { error("unexpected play") },
                        )
                    }
                }
            })
        }
        wait(text(R.string.network_error_unreachable))
        assertTrue(shows(text(R.string.file_unreadable)))
        click(text(R.string.retry))
        wait(text(R.string.video_unsupported))
        assertTrue(shows(text(R.string.file_cannot_play)))
        click(text(R.string.retry))
        rule.waitUntil(5_000) { !shows(text(R.string.file_cannot_play)) }
        assertEquals(2, attempt.intValue)
    }

    /** B958 */
    @Test fun `a film that no addon has a file of says so`() {
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf(
            "catalog/movie/popular.json" to com.nubusoft.replayer.addon.FakeAddon.metas(com.nubusoft.replayer.addon.FakeAddon.film(10378, "Big Buck Bunny")), "stream/movie/tmdb%3A10378.json" to """{"streams": []}""",
        ))
        withAddon(fake, nebula = false) {
            press(text(R.string.nav_movies))
            wait("Big Buck Bunny")
            press("Big Buck Bunny")
            wait(text(R.string.addon_no_files))
        }
    }

    /** An addon with one series, whose third episode it has no file of. */
    private fun dark() = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf(
        "catalog/series/popular.json" to """{"metas": [{"id": "tmdb:70523", "type": "series", "name": "Dark"}]}""",
        "meta/series/tmdb%3A70523.json" to """{"meta": {"id": "tmdb:70523", "type": "series", "name": "Dark", "videos": [{"id": "own-1", "season": 1, "episode": 1, "title": "Secrets"}, {"id": "own-2", "season": 1, "episode": 2, "title": "Lies"}, {"id": "own-3", "season": 1, "episode": 3}]}}""",
        "stream/series/own-1.json" to file("Dark.S01E01.1080p.mkv"), "stream/series/own-2.json" to file("Dark.S01E02.720p.mkv"), "stream/series/own-3.json" to """{"streams": []}""",
    ))
    private fun com.nubusoft.replayer.addon.FakeAddon.askedFor() = asked.filter { it.startsWith("stream") }.map { it.substringAfterLast('/').substringBefore('.') }
    private fun shows(text: String) = rule.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty()
    private fun playFocused() = rule.onAllNodes(isFocused() and hasText("Reproducir")).fetchSemanticsNodes().isNotEmpty()
    private fun click(label: String) {
        rule.onAllNodes((hasText(label) or hasContentDescription(label)) and hasClickAction())[0].performClick()
        rule.waitForIdle()
    }

    /** B358 */
    @Test fun `a search shows TMDB's own under a heading, and one opens and asks the addon`() {
        val fake = dark().apply { pages["stream/movie/tmdb%3A5.json"] = file("Dark.City.1998.1080p.mkv") }
        withAddon(fake, nebula = false, with = { r ->
            r.askTmdb = { path, _ -> if (path.startsWith("search/movie")) org.json.JSONObject("""{"results": [{"id": 5, "title": "Dark City", "release_date": "1998-02-27"}]}""") else null }
        }) {
            press(text(R.string.nav_series))
            wait("Dark")
            press(text(R.string.nav_search))
            // Known already, or TMDB would be asked for their logos.
            val logos = com.nubusoft.replayer.data.TmdbLogos::class.java.getDeclaredField("memory").apply { isAccessible = true }.let {
                @Suppress("UNCHECKED_CAST") (it.get(com.nubusoft.replayer.data.TmdbLogos) as MutableMap<String, Map<com.nubusoft.replayer.data.LogoKind, String>>)
            }
            for (id in listOf("movie:5", "series:70523")) logos[id] = emptyMap()
            Playback.secrets.setTmdbKey("k")
            try {
                rule.onNode(hasSetTextAction()).performTextReplacement("Dark")
                wait("Dark City")
                val heading = rule.onAllNodes(hasText(text(R.string.search_more_tmdb))).fetchSemanticsNodes().single().boundsInRoot
                val (own, more) = listOf("Dark", "Dark City").map { name -> rule.onAllNodes(hasText(name) and hasClickAction()).fetchSemanticsNodes().last().boundsInRoot }
                assertTrue("$own, $heading, $more", own.bottom <= heading.top && heading.bottom <= more.top)
                assertEquals("nothing is asked from the results", emptyList<String>(), fake.asked.filter { it.startsWith("stream") })
                rule.onAllNodes(hasText("Dark City") and hasClickAction())[0].performSemanticsAction(SemanticsActions.RequestFocus)
                settle()
                key(KeyEvent.KEYCODE_DPAD_UP)
                settle()
                assertTrue("over the heading, to the others", focused("Dark"))
                press("Dark City")
                rule.waitUntil(5_000) { focused("Reproducir") }
                assertTrue("${fake.asked}", "stream/movie/tmdb%3A5.json" in fake.asked)
            } finally { Playback.secrets.setTmdbKey(null); logos.clear() }
        }
    }

    /** B358 with B152: nothing gives titles, yet TMDB can be searched and what it finds opens. */
    @Test fun `with only an addon of files and a TMDB key, a search finds TMDB's titles`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val manifest = """{"id": "org.example.files", "version": "1.0.0", "name": "Files", "description": "", "resources": ["stream"], "types": ["movie"], "idPrefixes": ["tmdb:"], "catalogs": []}"""
        val fake = com.nubusoft.replayer.addon.FakeAddon(pages = arrayOf("stream/movie/tmdb%3A5.json" to file("Dark.City.1998.1080p.mkv")))
        val addons = com.nubusoft.replayer.addon.Addons({ Playback.secrets }, fake.client(), { on ->
            com.nubusoft.replayer.addon.AddonTitles(File(tmp.root, "addons.sqlite"), fake.client(), on, com.nubusoft.replayer.addon.IdSources(hasKey = { false }, tmdb = { null }))
        }, { _, _ -> null })
        com.nubusoft.replayer.addon.Addons.shared = addons
        val logos = com.nubusoft.replayer.data.TmdbLogos::class.java.getDeclaredField("memory").apply { isAccessible = true }.let {
            @Suppress("UNCHECKED_CAST") (it.get(com.nubusoft.replayer.data.TmdbLogos) as MutableMap<String, Map<com.nubusoft.replayer.data.LogoKind, String>>)
        }
        logos["movie:5"] = emptyMap()
        try {
            open { Playback.secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon(manifest = manifest))); CatalogState.Empty }
            kotlinx.coroutines.runBlocking { catalog.open() }
            assertEquals(CatalogState.Empty, catalog.state.value)
            catalog.titles!!.askTmdb = { path, _ -> if (path.startsWith("search/movie")) org.json.JSONObject("""{"results": [{"id": 5, "title": "Dark City", "release_date": "1998-02-27"}]}""") else null }
            press(text(R.string.nav_search))
            wait(text(R.string.catalog_none))
            Playback.secrets.setTmdbKey("k")
            settle()
            rule.onNode(hasSetTextAction()).performTextReplacement("Dark")
            wait("Dark City")
            press("Dark City")
            rule.waitUntil(5_000) { focused("Reproducir") }
            assertTrue("${fake.asked}", "stream/movie/tmdb%3A5.json" in fake.asked)
        } finally {
            Playback.secrets.setTmdbKey(null)
            logos.clear()
            com.nubusoft.replayer.addon.Addons.shared = null
            activity.close()
            catalog.titles?.close()
            addons.titles.close()
        }
    }

    /** B336 */
    @Test fun `a title says who made it, in a line that nothing focuses`() {
        val fake = dark().apply { pages["meta/series/tmdb%3A70523.json"] = pages["meta/series/tmdb%3A70523.json"]!!.replace("\"videos\"", "\"cast\": [\"Louis\", \"Lisa\"], \"director\": [\"Baran\"], \"videos\"") }
        withAddon(fake, nebula = false) {
            press(text(R.string.nav_series))
            wait("Dark")
            press("Dark")
            // An addon doesn't say that who directs a series created it.
            wait(context.getString(R.string.credits_director, "Baran") + " · " + context.getString(R.string.credits_cast, "Louis, Lisa"))
            assertEquals(0, rule.onAllNodes(hasText("Louis", substring = true) and hasClickAction()).fetchSemanticsNodes().size)
        }
    }

    /** B332, B333, B956 */
    @Test fun `an addon is asked for an episode's files when it is opened, and for no other's`() {
        val fake = dark()
        withAddon(fake, nebula = false) {
            press(text(R.string.nav_series))
            wait("Dark")
            press("Dark")
            rule.waitUntil(5_000) { focused("Reproducir") }
            assertEquals("only the one that Play takes", listOf("own-1"), fake.askedFor())
            press(text(R.string.episodes))
            rule.waitUntil(5_000) { focused("E01") }
            assertTrue(shows("Lies"))
            menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
            menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
            menuKey(KeyEvent.KEYCODE_DPAD_UP)
            assertTrue(focused("E02"))
            Thread.sleep(700)
            assertEquals("passing over one, or resting on it, asks nothing", listOf("own-1"), fake.askedFor())
            menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
            wait("Dark · S1 E02 · Lies")
            rule.waitUntil(5_000) { focused("720p") }
            menuKey(KeyEvent.KEYCODE_DPAD_UP)
            assertTrue("Play is above its file", playFocused())
            assertEquals(listOf("own-1", "own-2"), fake.askedFor())
            menuKey(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(5_000) { focused("E02") }
            menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
            menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
            wait(text(R.string.addon_no_files))
            menuKey(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(5_000) { focused("E03") }
            menuKey(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(5_000) { focused(text(R.string.episodes)) }
            assertFalse(shows("Lies"))
        }
    }

    /** B333: a mouse leaves nothing focused, so nothing could rest on a line. */
    @Test fun `a click opens an episode of a TV as OK does`() {
        val fake = dark()
        withAddon(fake, nebula = false, touch = true) {
            click(text(R.string.nav_series))
            wait("Dark")
            click("Dark")
            wait("Reproducir")
            click(text(R.string.episodes))
            wait("Lies")
            click("Lies")
            wait("Dark · S1 E02 · Lies")
            wait("720p")
            assertEquals(listOf("own-1", "own-2"), fake.askedFor())
        }
    }

    /** B332: two pages, where Back goes from the one to the other. */
    @Test fun `on a touch screen an episode's files are a page of their own`() {
        val fake = dark()
        withAddon(fake, nebula = false, tv = false) {
            click(text(R.string.nav_series))
            wait("Dark")
            click("Dark")
            wait("Lies")
            click("Lies")
            wait("Dark · S1 E02 · Lies")
            wait("720p")
            assertEquals(1, rule.onAllNodes(hasText("Reproducir") and hasClickAction()).fetchSemanticsNodes().size)
            assertFalse("the title's page is under it", shows("Secrets"))
            key(KeyEvent.KEYCODE_BACK)
            wait("Secrets")
            assertFalse(shows("S1 E02"))
            assertEquals(listOf("own-1", "own-2"), fake.askedFor())
        }
    }

    /** B332, B310 */
    @Test fun `the episodes start on the one that Play starts, and say what was seen`() {
        val card = TitleCard(2, 902, MediaType.SERIES, "Padre de familia 2", 2020, null, null, null, Quality.UHD, true)
        val library = Library(null) {}.apply {
            setWatched(episodeKey(card, 1, 1), true)
            notePlaying(episodeKey(card, 1, 2), Playing(card, "nebula://2", 1, 2))
            savePosition(episodeKey(card, 1, 2), 1_800_000, 7_200_000)
        }
        open(library) { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_series))
        wait("Padre de familia 4")
        // Home, which stays under the tab, has one like it in Continue watching.
        rule.onAllNodes(hasText("Padre de familia 2") and hasClickAction()).run { get(fetchSemanticsNodes().lastIndex) }.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(5_000) { focused("Reproducir") }
        press(text(R.string.episodes))
        rule.waitUntil(5_000) { focused("E02") }
        assertEquals("the first was seen", 1, rule.onAllNodes(hasText("E01") and hasContentDescription(text(R.string.watched))).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodes(hasText("E02") and hasContentDescription(text(R.string.watched))).fetchSemanticsNodes().size)
        assertFalse("no whole season: no chip for it", shows(text(R.string.season_other)))
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        wait("Padre de familia 2 · S1 E02")
        rule.waitUntil(5_000) { focused("GB") }
    }

    /** B334 */
    @Test fun `what belongs to no episode is under the last chip, and opens as an episode does`() {
        fun release(id: String, name: String, vararg attrs: Pair<String, String>) = com.nubusoft.replayer.origin.Release(id, name, MediaType.SERIES, 902, mapOf("resolution" to "1080p") + attrs)
        val origin = object : com.nubusoft.replayer.origin.Origin("https://127.0.0.1:1", "key") {
            override fun files(type: MediaType, id: Long) = listOf(
                release("e", "Family.S01E01", "season" to "S01", "episode" to "E01"), release("w", "Family.S03", "season" to "S03"), release("x", "Family.Extras"),
            )
        }
        val local = com.nubusoft.replayer.catalog.NebulaReader.open(smallCatalog(File(tmp.root, "nebula.sqlite")))
        open { CatalogState.Ready(CatalogRepository(local, origin, File(tmp.root, "catalog.sqlite"))) }
        press(text(R.string.nav_series))
        wait("Padre de familia 2")
        press("Padre de familia 2")
        rule.waitUntil(5_000) { focused("Reproducir") }
        press(text(R.string.episodes))
        rule.waitUntil(5_000) { focused("E01") }
        assertFalse("a season without episodes has no chip", shows(context.getString(R.string.season_n, 3)))
        menuKey(KeyEvent.KEYCODE_DPAD_UP)
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(focused(text(R.string.season_other)))
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        wait(context.getString(R.string.season_whole, 3))
        wait("Family.Extras")
        assertFalse(shows("E01"))
        menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        wait("Padre de familia 2 · " + context.getString(R.string.season_whole, 3))
        rule.waitUntil(5_000) { focused("Origin") }
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { focused(context.getString(R.string.season_whole, 3)) }
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { focused(text(R.string.episodes)) }
        assertTrue("Play is as it was", shows(context.getString(R.string.play_episode, 1, 1)))
    }

    /** The usual catalog, with [more] in it. */
    private fun fuller(more: (com.nubusoft.replayer.nebula.CatalogDb) -> Unit): CatalogRepository {
        val file = smallCatalog(File(tmp.root, "nebula.sqlite"))
        com.nubusoft.replayer.nebula.CatalogDb.open(file).use(more)
        return checkNotNull(CatalogRepository.open(file))
    }

    /** The chip with the focus: the page under the window keeps its own. */
    private fun chip() = focusedText().substringAfterLast(", ")

    private fun cannotPlay(vararg uris: String) = activity.onActivity {
        for (uri in uris) FileFactsStore.put(uri, FileFacts(Quality.FHD, null, emptyList(), emptyList(), emptyList(), playable = false, tracks = emptyList(), threeD = false))
    }.also { rule.waitForIdle() }

    private fun gb(n: Int) = diskAmount(n * 1_000_000_000L)

    /** A film with 21 files: its 4K one, then these from 20 GB down. */
    private fun manyFiles() = fuller { db ->
        for (n in 1..20) db.exec("INSERT INTO rb_movie_links VALUES (${100 + n}, 1, '', 'nebula://f$n', '', ${n * 1_000_000_000L}, 'Fichero.$n.mkv', '1080p', '1080p', 0, 0, 'spa', '', '{}', '', '2026-12-01 10:00:00')")
    }

    private fun openFilm(repo: CatalogRepository) {
        open { CatalogState.Ready(repo) }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press("Avatar 1")
        rule.waitUntil(5_000) { focused("Reproducir") }
    }

    /** B316: the headers read since the page opened changed what Play takes, and no row moved. */
    @Test fun `a film's files open on the one that Play takes, however far down it is`() {
        openFilm(manyFiles())
        cannotPlay("nebula://1", *(5..20).map { "nebula://f$it" }.toTypedArray())
        press(context.getString(R.string.files_n, 21))
        rule.waitUntil(5_000) { focused(gb(4)) }
        rule.onNode(isFocused() and hasText(gb(4), substring = true)).assertIsDisplayed()
        assertTrue("the one above says that there are more", shows(gb(5)))
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { focused(context.getString(R.string.files_n, 21)) }
    }

    /** B316 */
    @Test fun `a film's files open on the first when none is for Play`() {
        openFilm(manyFiles())
        cannotPlay("nebula://1", *(1..20).map { "nebula://f$it" }.toTypedArray())
        wait(text(R.string.title_unplayable))
        press(context.getString(R.string.files_n, 21))
        rule.waitUntil(5_000) { rule.onAllNodes(isFocused() and hasText("GB", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(focusedText(), focused(diskAmount(74_500_000_000L)))
    }

    /** Its second episode is the one to go on with, and has five files: 4K, 1080p of 3 and 2 GB, 720p of 5 and 4 GB. */
    private fun goingOn(tv: Boolean) {
        val card = TitleCard(2, 902, MediaType.SERIES, "Padre de familia 2", 2020, null, null, null, Quality.UHD, true)
        val library = Library(null) {}.apply {
            notePlaying(episodeKey(card, 1, 2), Playing(card, "nebula://2", 1, 2))
            savePosition(episodeKey(card, 1, 2), 1_800_000, 7_200_000)
        }
        val repo = fuller { db ->
            for ((n, q) in listOf(3 to "1080p", 2 to "1080p", 5 to "720p", 4 to "720p") + if (tv) emptyList() else (11..25).map { it to "1080p" })
                db.exec("INSERT INTO rb_episode_links VALUES (${900 + n}, 2, '', 'nebula://e$n', '', ${n * 1_000_000_000L}, 'Fichero.$n.mkv', '$q', '$q', 0, 0, 'spa', '', '{}', '', '2026-12-01 10:00:00', 1, 2)")
        }
        open(library, tv = tv) { CatalogState.Ready(repo) }
        if (tv) press(text(R.string.nav_series)) else click(text(R.string.nav_series))
        wait("Padre de familia 4")
        rule.onAllNodes(hasText("Padre de familia 2") and hasClickAction()).run { get(fetchSemanticsNodes().lastIndex) }.performSemanticsAction(SemanticsActions.OnClick)
        wait("Reproducir")
    }

    /** B316, B310 */
    @Test fun `a series opens on Play's episode and its file, or on the first that passes the filter`() {
        goingOn(tv = true)
        rule.waitUntil(5_000) { focused("Reproducir") }
        cannotPlay("nebula://2", "nebula://e3")
        press(text(R.string.episodes))
        rule.waitUntil(5_000) { focused("E02") }
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { focused(gb(2)) }
        repeat(6) { if (chip() != "4K") menuKey(KeyEvent.KEYCODE_DPAD_UP) }
        repeat(4) { if (chip() != "720p") menuKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("720p", chip())
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { !shows(gb(2)) }
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { focused("E02") }
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { focused(gb(5)) }
    }

    /** B316: nothing has the focus there. */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `by touch an episode's files open with the one that Play takes in sight`() {
        goingOn(tv = false)
        cannotPlay("nebula://2", "nebula://e3", *(11..25).map { "nebula://e$it" }.toTypedArray())
        rule.onAllNodes(hasText("E02", substring = true) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        wait("Padre de familia 2 · S1 E02")
        wait(gb(2))
        rule.onNode(hasText(gb(2), substring = true) and hasClickAction()).assertIsDisplayed()
    }

    /** B416 */
    @Test fun `Up from the episodes goes to the season that is chosen, however far the row was scrolled`() {
        val repo = fuller { db ->
            for (s in 2..14) for (e in s..s + 1) db.exec("INSERT INTO rb_episode_links VALUES (${s * 1000 + e}, 2, '', 'nebula://$s$e', '', 1, 'Fichero.$s.$e.mkv', '4K', '2160p', 1, 1, 'spa, eng', '', '{}', '', '2026-12-01 10:00:00', $s, $e)")
        }
        open { CatalogState.Ready(repo) }
        press(text(R.string.nav_series))
        wait("Padre de familia 2")
        press("Padre de familia 2")
        rule.waitUntil(5_000) { focused("Reproducir") }
        press(text(R.string.episodes))
        rule.waitUntil(5_000) { focused("E01") }
        fun name(n: Int) = context.getString(R.string.season_n, n)
        fun onChip(n: Int) = chip() == name(n)
        fun enter(n: Int) {
            menuKey(KeyEvent.KEYCODE_DPAD_UP)
            assertTrue("season $n: ${chip()}", onChip(n))
        }
        enter(1)
        for (n in listOf(5, 14)) {
            repeat(20) { if (!onChip(n)) menuKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
            menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
            val first = "E%02d".format(n)
            wait(first)
            menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
            assertTrue(focusedText(), focused(first))
            enter(n)
        }
        // Looked along the row to its other end, with nothing chosen there.
        repeat(20) { if (!onChip(1)) menuKey(KeyEvent.KEYCODE_DPAD_LEFT) }
        assertTrue(onChip(1))
        menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        enter(14)
    }

    /** B416: any number of them may be on. */
    @Test fun `Up from a film's files goes to the first filter, whatever is on`() {
        val repo = fuller { db ->
            for ((i, told) in listOf("'1080p', '1080p', 0, 0, 'eng', 'DTS:X'", "'720p', '720p', 0, 0, 'eng', ''", "'1080p', '1080p', 1, 0, 'eng', 'DD+ Atmos'").withIndex())
                db.exec("INSERT INTO rb_movie_links VALUES (${100 + i}, 1, '', 'nebula://10$i', '', 1, 'Fichero.$i.mkv', $told, '{}', '', '2026-12-01 10:00:00')")
        }
        open { CatalogState.Ready(repo) }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press("Avatar 1")
        rule.waitUntil(5_000) { focused("Reproducir") }
        press(context.getString(R.string.files_n, 4))
        rule.waitUntil(5_000) { focusedText().contains("GB") }
        menuKey(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("none is on", "4K", chip())
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        assertEquals("1080p", chip())
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        menuKey(KeyEvent.KEYCODE_DPAD_UP)
        assertEquals("not the one that is on", "4K", chip())
    }

    /** B252, B13. */
    @Test fun `a filter's menu opens on the current choice, and gives the focus back to its chip`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        fun menu() = rule.onAllNodes(isRoot()).fetchSemanticsNodes().size > 1
        val (popular, rating, newest) = listOf(R.string.sort_popular, R.string.sort_rating, R.string.sort_newest).map(::text)
        press(popular)
        rule.waitUntil(5_000) { menu() && focused(popular) }
        val chip = rule.onAllNodes(hasText(popular) and hasClickAction())[0].fetchSemanticsNode()
        val item = rule.onAllNodes(hasText(newest) and hasClickAction())[0].fetchSemanticsNode()
        assertEquals("items 40 high, at the TV's scale", 40 * chip.size.height / 32f, item.size.height.toFloat(), 1f)
        menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(true, focused(rating))
        menuKey(KeyEvent.KEYCODE_DPAD_DOWN)
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { !menu() && focused(newest) }
        press(newest)
        rule.waitUntil(5_000) { menu() && focused(newest) }
        menuKey(KeyEvent.KEYCODE_DPAD_UP)
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { !menu() && focused(newest) }
        // The longest, cut by the screen: its last choice comes into sight.
        val years = text(R.string.filter_all_years)
        press(years)
        rule.waitUntil(5_000) { menu() && focused(years) }
        repeat(20) { menuKey(KeyEvent.KEYCODE_DPAD_DOWN) }
        assertEquals(true, focused(text(R.string.filter_older)))
        val last = rule.onAllNodes(isFocused() and hasText(text(R.string.filter_older)))[0].fetchSemanticsNode()
        assertEquals("in sight", last.size.height.toFloat(), last.boundsInRoot.height, 1f)
    }

    /** F7: a provider that is off keeps its titles in Continue watching; opening one says so, and leads to where it is switched on. */
    @Test fun `a film whose provider is off says so and leads to its switch`() {
        val card = TitleCard(0, 900, MediaType.MOVIE, "Off film", 2020, null, null, null, Quality.UHD, false)
        val library = Library(null) {}.apply {
            notePlaying(movieKey(card), Playing(card, "origin:release"))
            savePosition(movieKey(card), 1_800_000, 7_200_000)
        }
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets", Context.MODE_PRIVATE)
        com.nubusoft.replayer.data.TestKeyStore.install()
        stored.edit().putString("originKey", Secrets(stored).encrypt("k")).putString("catalogSettings", """{"url": "https://origin.test", "enabled": false, "nebula": true}""").commit()
        open(library) { CatalogState.Ready(repo()) }
        wait("Off film")
        press("Off film")
        wait(text(R.string.provider_off))
        rule.waitUntil(5_000) { focused(text(R.string.nav_settings)) }
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        wait("origin.test")
        assertEquals("its switch, and nothing that asks it for something", 0, rule.onAllNodes(hasText(text(R.string.service_check))).fetchSemanticsNodes().size)
        rule.waitUntil(5_000) { rule.onAllNodes(isFocused()).fetchSemanticsNodes().isNotEmpty() }
        assertEquals("its removal", 1, rule.onAllNodes(hasText(text(R.string.remove))).fetchSemanticsNodes().size)
    }

    @Test fun `a title that is slow to load takes the focus from the poster behind it`() {
        val repo = repo()
        open { CatalogState.Ready(repo) }
        wait("Padre")
        press(text(R.string.nav_movies))
        wait("Whiplash 7")
        val reader = CatalogRepository::class.java.getDeclaredField("nebula").apply { isAccessible = true }.get(repo)!!
        val locked = CountDownLatch(1)
        val release = CountDownLatch(1)
        thread { synchronized(reader) { locked.countDown(); release.await() } }
        locked.await()
        try {
            press("Whiplash 7")
            assertEquals("the poster keeps the focus", false, focused("Whiplash 7"))
            assertEquals("nothing has it", 1, rule.onAllNodes(isFocused()).fetchSemanticsNodes().size)
        } finally { release.countDown() }
        rule.waitUntil(5_000) { focused("Reproducir") }
    }

    private fun layout(node: androidx.compose.ui.semantics.SemanticsNode) = ArrayList<androidx.compose.ui.text.TextLayoutResult>()
        .also { node.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()

    /** Back from a title's page, once the focus is on [poster] for good. */
    private fun back(poster: String) {
        key(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { focused(poster) }
        rule.mainClock.advanceTimeBy(1_000)
        settle()
    }

    /** B331 */
    @Test fun `a synopsis takes the whole lines that fit above the buttons, and none takes no room`() {
        val file = smallCatalog(File(tmp.root, "long.sqlite"))
        com.nubusoft.replayer.nebula.CatalogDb.open(file).use { db ->
            db.exec("UPDATE rb_titles SET overview = '${"Una descripción larga de lo que pasa. ".repeat(60)}', original_title = 'Otro' WHERE id = 9")
            db.exec("UPDATE rb_titles SET overview = '', original_title = 'Otro' WHERE id = 7")
        }
        open { CatalogState.Ready(checkNotNull(CatalogRepository.open(file))) }
        wait("Avatar")
        press(text(R.string.nav_movies))
        fun top(text: String) = rule.onAllNodes(hasText(text, substring = true))[0].fetchSemanticsNode().boundsInRoot
        fun page(title: String): Float {
            wait(title)
            press(title)
            rule.waitUntil(5_000) { focused("Reproducir") }
            val screen = rule.onAllNodes(isRoot())[0].fetchSemanticsNode().size.height
            val last = rule.onAllNodes(hasText(text(R.string.add_to_my_list)))[0].fetchSemanticsNode()
            assertEquals("$title: the last button is whole", last.size.height.toFloat(), last.boundsInRoot.height, 1f)
            assertEquals("$title: on the screen", true, last.boundsInRoot.bottom <= screen)
            return top("Reproducir").top - top("Otro").bottom
        }
        page("Avatar 9")
        val synopsis = layout(rule.onAllNodes(hasText("Una descripción", substring = true))[0].fetchSemanticsNode())
        assertEquals("${synopsis.lineCount} lines", true, synopsis.lineCount in 2..8 && synopsis.isLineEllipsized(synopsis.lineCount - 1))
        assertEquals("whole lines", true, synopsis.getLineBottom(synopsis.lineCount - 1) <= synopsis.size.height + 1)
        back("Avatar 9")
        val gap = page("Whiplash 7")
        val scale = rule.onAllNodes(hasText("Reproducir", substring = true))[0].fetchSemanticsNode().layoutInfo.density.density
        assertEquals("8 between parts and 16 over the buttons", 24f, gap / scale, 1f)
    }

    /** B253b */
    @Test fun `a filter's chip is filled while its menu is open`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_movies))
        wait(text(R.string.sort_popular))
        settle()
        fun chip() = rule.onAllNodes(hasText(text(R.string.sort_popular)) and hasClickAction())[0]
        fun fill() = chip().fetchSemanticsNode().boundsInRoot.let { rule.onAllNodes(isRoot())[0].captureToImage().toPixelMap()[it.left.toInt() + 6, it.center.y.toInt()] }
        val rest = fill()
        press(text(R.string.sort_popular))
        settle()
        assertEquals(2, rule.onAllNodes(isRoot()).fetchSemanticsNodes().size)
        assertTrue("on the chosen one", focused(text(R.string.sort_popular)))
        assertEquals("filled as a chosen one, with the focus in its menu", Tokens.accentFill, fill())
        assertTrue(fill() != rest)
    }

    /** B485b: over the 130 % of the system, on a phone, whose texts are the largest. */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `the largest text fits in a filter's menu and in the search's bar`() {
        RuntimeEnvironment.setFontScale(1.3f)
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        fun whole(text: String) = rule.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().forEach { n ->
            val l = layout(n)
            assertTrue("$text: ${l.getLineBottom(l.lineCount - 1)} in ${n.size.height}", l.getLineBottom(l.lineCount - 1) <= n.size.height + 1)
        }
        fun node(text: String) = rule.onAllNodes(hasText(text, substring = true) and hasClickAction()).fetchSemanticsNodes().last()
        val small = layout(rule.onAllNodes(hasText("Padre", substring = true), useUnmergedTree = true)[0].fetchSemanticsNode()).layoutInput.style.fontSize.value
        val poster = node("Padre").size.width
        textSize.intValue = 130
        settle()
        assertEquals("the text grows", small * 1.3f, layout(rule.onAllNodes(hasText("Padre", substring = true), useUnmergedTree = true)[0].fetchSemanticsNode()).layoutInput.style.fontSize.value, 0.01f)
        assertEquals("a poster doesn't", poster, node("Padre").size.width)
        tap(text(R.string.nav_movies))
        wait(text(R.string.sort_popular))
        tap(text(R.string.sort_popular))
        settle()
        for (sort in listOf(R.string.sort_popular, R.string.sort_rating, R.string.sort_newest, R.string.sort_title)) whole(text(sort))
        tap(text(R.string.sort_rating))
        settle()
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
        tap(text(R.string.nav_search))
        rule.onNode(hasSetTextAction()).performTextReplacement("Padre")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText("Padre de familia", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        settle()
        whole(text(R.string.filter_all_genres))
        val bar = node(text(R.string.filter_all_genres)).boundsInRoot.bottom
        val first = rule.onAllNodes(hasText("Padre de familia", substring = true) and hasClickAction()).fetchSemanticsNodes().minOf { it.boundsInRoot.top }
        assertTrue("results at $first, under the filters, which end at $bar", first >= bar)
    }

    /** B109 */
    @Test fun `a section left open in Settings takes no Back of another screen`() {
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        fun back() { activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle() }
        fun section() = rule.onAllNodes(hasText(text(R.string.volume_boost), substring = true)).fetchSemanticsNodes().isNotEmpty()
        tap(text(R.string.nav_settings))
        tap(text(R.string.playback))
        rule.waitUntil(5_000) { section() }
        tap(text(R.string.nav_series))
        wait("Padre de familia 4")
        rule.onAllNodes(hasText("Padre de familia 4") and hasClickAction()).run { get(fetchSemanticsNodes().lastIndex) }.performSemanticsAction(SemanticsActions.OnClick)
        wait("Reproducir")
        back()
        assertFalse("the title is closed", shows("Reproducir"))
        tap(text(R.string.nav_settings))
        assertTrue("the section is still open", section())
        back()
        assertFalse("and closes with Back there", section())
        assertTrue(shows(text(R.string.content_providers)))
    }

    /** B109 */
    @Test fun `Back on Home's icon asks before it leaves`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_movies))
        fun asks() = rule.onAllNodes(hasText(text(R.string.exit_title))).fetchSemanticsNodes().isNotEmpty()
        fun onHome() = rule.onAllNodes(isFocused() and hasContentDescription(text(R.string.nav_home))).fetchSemanticsNodes().isNotEmpty()
        fun left(): Boolean { var it = false; activity.onActivity { a -> it = org.robolectric.Shadows.shadowOf(a).isTaskMovedToBack || a.isFinishing }; return it }
        fun back() { activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle() }
        // From the film's grid to the bar, from there to Home, and there it asks.
        for (i in 1..3) { if (onHome()) break; back(); assertEquals("not before Home's icon", false, asks()) }
        assertEquals(true, onHome())
        back()
        rule.waitUntil(5_000) { asks() && focused(text(R.string.cancel)) }
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { !asks() && onHome() }
        back()
        rule.waitUntil(5_000) { focused(text(R.string.cancel)) }
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { !asks() && onHome() }
        assertEquals(false, left())
        back()
        rule.waitUntil(5_000) { focused(text(R.string.cancel)) }
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals(true, focused(text(R.string.exit_confirm)))
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        settle()
        assertEquals(true, left() && !asks())
    }

    /** B109: coming back looks like a start (B158), wherever Home was left. */
    @Test fun `leaving puts the focus on Home's first card first`() {
        open { CatalogState.Ready(repo(60)) }
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        val first = focusedText()
        repeat(12) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertFalse("still on $first", focusedText() == first)
        fun back() { activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle() }
        back()
        back()
        rule.waitUntil(5_000) { focused(text(R.string.cancel)) }
        menuKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        menuKey(KeyEvent.KEYCODE_DPAD_CENTER)
        rule.waitUntil(5_000) { var it = false; activity.onActivity { a -> it = org.robolectric.Shadows.shadowOf(a).isTaskMovedToBack }; it }
        assertEquals(first, focusedText())
        settle()
        assertEquals("and it stays", first, focusedText())
    }

    /** B109, by touch: a phone's Back from another tab goes Home, and there it asks. */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `Back on a phone's Home asks before it leaves`() {
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        fun asks() = rule.onAllNodes(hasText(text(R.string.exit_title))).fetchSemanticsNodes().isNotEmpty()
        tap(text(R.string.nav_movies))
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals("first to Home", false, asks())
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        settle()
        assertEquals(true, asks())
        tap(text(R.string.exit_confirm))
        activity.onActivity { assertTrue(org.robolectric.Shadows.shadowOf(it).isTaskMovedToBack) }
    }

    /** B109, by touch where there is a bar at the side: nothing takes the focus, so there is no going up to it first. */
    @Config(qualifiers = "es-rES-w1280dp-h800dp-land-xhdpi")
    @Test fun `Back on a tablet goes Home, and there it asks`() {
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        fun asks() = rule.onAllNodes(hasText(text(R.string.exit_title))).fetchSemanticsNodes().isNotEmpty()
        fun inMovies() = rule.onAllNodes(hasText(text(R.string.sort_popular))).fetchSemanticsNodes().isNotEmpty()
        fun back() { activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }; settle() }
        tap(text(R.string.nav_movies))
        settle()
        assertEquals(true, inMovies())
        back()
        assertEquals("Home, without a question", listOf(false, false), listOf(inMovies(), asks()))
        back()
        assertEquals(true, asks())
        tap(text(R.string.cancel))
        assertEquals(false, asks())
    }

    /** B485c: one block with its rows in order, then the themes; what doesn't fit beside its name goes under it. */
    @Test fun `the interface section is a block of rows and then the themes`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.interface_title))
        settle()
        fun box(id: Int) = rule.onAllNodes(hasText(text(id)), useUnmergedTree = true).fetchSemanticsNodes().last().let { it.positionInRoot.y to it.positionInRoot.x }
        val rows = listOf(R.string.language, R.string.text_size, R.string.opening, R.string.interface_mode, R.string.theme)
        assertEquals(rows, rows.sortedBy { box(it).first })
        val chip = rule.onAllNodes(hasText(text(com.nubusoft.replayer.player.Opening.entries.first().label)), useUnmergedTree = true).fetchSemanticsNodes().last().positionInRoot
        assertTrue("the sounds are under their help", chip.y > box(R.string.opening_help).first)
        val scale = rule.onAllNodes(isRoot())[0].fetchSemanticsNode().layoutInfo.density.density
        assertTrue("from the box's left edge", chip.x - box(R.string.opening).second < 60 * scale)
        assertTrue("the sizes beside theirs", rule.onAllNodes(hasText("85 %"), useUnmergedTree = true).fetchSemanticsNodes().last().positionInRoot.let { it.y < box(R.string.opening).first && it.x > box(R.string.text_size).second + 300 * scale })
    }

    /** B34, with B223: a heading cut under the row of sections fades out there, no taller than what is cut. */
    @Test fun `what scrolls up under the sections of Settings fades out there`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.interface_title))
        val area = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) and
            androidx.compose.ui.test.hasAnyDescendant(hasText(text(R.string.language)))).fetchSemanticsNodes().last()
        val top = area.boundsInRoot.top
        // The block's, not the section's own name in the row above.
        fun heading() = rule.onAllNodes(hasText(text(R.string.interface_title)) and androidx.compose.ui.test.hasAnyAncestor(
            androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange)))[0].fetchSemanticsNode()
        fun line(): (Int) -> Float {
            rule.waitForIdle()
            val pixels = rule.onAllNodes(isRoot())[0].captureToImage().toPixelMap()
            val text = heading().boundsInRoot
            // The brightest point of a line across the heading, [y] pixels under the sections.
            return { y -> (text.left.toInt() until text.right.toInt()).maxOf { pixels[it, top.toInt() + y].luminance() } }
        }
        fun scroll(to: Float) = rule.runOnIdle { area.config[SemanticsActions.ScrollBy].action!!(0f, to - area.config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()) }
        scroll(0f)
        val name = heading().positionInRoot.y - top
        val half = heading().size.height / 2
        scroll(name + half)
        val cut = line()
        assertTrue("clear right under the sections: ${cut(0)}", cut(0) < 0.1f)
        assertTrue("and more to be seen further down: ${(0..half).maxOf(cut)}", (0..half).maxOf(cut) > 0.1f)
        scroll(name)
        val rest = line()
        assertTrue("not cut, not dimmed: ${(0..half).maxOf(rest)}", (0..half).maxOf(rest) > 0.8f)
    }

    /** B34 on a phone's title page: the fade under the strip behind the clock is no taller than what is cut there. */
    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `a phone's title page dims nothing until something is cut`() {
        open(tv = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        tap(text(R.string.nav_series))
        wait("Padre de familia 2")
        tap("Padre de familia 2")
        wait("120 min")
        // All of the overview, or the page would have nowhere to scroll to.
        rule.onAllNodes(hasText(text(R.string.overview_more), substring = true) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        settle()
        fun name() = rule.onAllNodes(hasText("Padre de familia 2")).fetchSemanticsNodes().last()
        val page = rule.onAllNodes(androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange) and
            androidx.compose.ui.test.hasAnyDescendant(hasText("120 min", substring = true))).fetchSemanticsNodes().last()
        /** The brightest point of each line of the name. */
        fun lines(): List<Float> {
            rule.waitForIdle()
            val pixels = rule.onAllNodes(isRoot())[0].captureToImage().toPixelMap()
            val top = name().positionInRoot.y.toInt()
            return (0 until name().size.height).map { y -> if (top + y < 0) 0f else (0 until pixels.width).maxOf { pixels[it, top + y].luminance() } }
        }
        fun scroll(by: Float) = rule.runOnIdle { page.config[SemanticsActions.ScrollBy].action!!(0f, by) }
        val rest = lines()
        // The page starts 8 under the strip.
        val gap = name().positionInRoot.y
        scroll(gap)
        assertEquals("nothing is cut yet", 0f, name().positionInRoot.y, 1f)
        assertEquals("nor dimmed", rest, lines())
        val cut = rest.indexOfFirst { it > 0.8f } + 4
        scroll(cut.toFloat())
        assertTrue("what is cut fades: ${lines()[cut]} of ${rest[cut]}", lines()[cut] < rest[cut] / 2)
    }

    /** B33, B501. */
    @Test fun `an error's reason is cut at 8 lines, and a question's text is secondary`() {
        open { CatalogState.Failed(NebulaException(NebulaError.NETWORK, "test"), null) }
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        ErrorView("Título", "Una razón larga. ".repeat(200)) {}
                        AskDialog({}, "Pregunta", confirm = {}) { androidx.compose.material3.Text("El texto") }
                    }
                }
            })
        }
        rule.waitForIdle()
        assertEquals(8, layout(rule.onNode(hasText("Una razón", substring = true)).fetchSemanticsNode()).lineCount)
        val style = layout(rule.onNode(hasText("El texto")).fetchSemanticsNode()).layoutInput.style
        assertEquals(Tokens.textSecondary, style.color)
    }

    /** B257, B416 */
    @Test fun `Up from the first row of Movies goes to the first filter, whatever is on`() {
        open { CatalogState.Ready(repo(90)) }
        wait("Padre")
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press("4K")
        rule.waitUntil(5_000) {
            rule.onAllNodes(hasText("4K") and hasClickAction())[0].performSemanticsAction(SemanticsActions.RequestFocus)
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            focusedText().isNotEmpty() && !focused("4K")
        }
        settle()
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        key(KeyEvent.KEYCODE_DPAD_UP)
        settle()
        assertEquals(text(R.string.sort_popular), focusedText())
    }

    /** B254 */
    @Test fun `Up from the first row of results goes to the first filter`() {
        open { CatalogState.Ready(repo(90)) }
        wait("Padre")
        press(text(R.string.nav_search))
        rule.onNode(hasSetTextAction()).performTextReplacement("Padre")
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(text(R.string.filter_all_genres))).fetchSemanticsNodes().isNotEmpty() }
        settle()
        rule.waitUntil(5_000) {
            rule.onNode(hasText("HDR") and hasClickAction()).performSemanticsAction(SemanticsActions.RequestFocus)
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            focused("Padre")
        }
        settle()
        val first = focusedText()
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("on another result", true, focusedText().isNotEmpty() && focusedText() != first)
        val row = focusedText()
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        settle()
        assertEquals("on the next row", true, focusedText() != row)
        key(KeyEvent.KEYCODE_DPAD_UP)
        settle()
        assertEquals("inside the grid", row, focusedText())
        key(KeyEvent.KEYCODE_DPAD_UP)
        settle()
        assertEquals(true, focused(text(R.string.filter_all_genres)))
    }

    /** B107 */
    @Test fun `from the bar focus goes to the chip or poster that had it last, else to the first chip`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        press(text(R.string.nav_movies))
        wait("Avatar 1")
        press(text(R.string.nav_movies))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("nothing had it: ${focusedText()}", true, focused(text(R.string.sort_popular)))
        press(text(R.string.nav_series))
        wait("Padre de familia 2")
        press("Padre de familia 4")
        rule.waitUntil(5_000) { focused("Reproducir") }
        back("Padre de familia 4")
        press(text(R.string.nav_series))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle()
        assertEquals("the poster: ${focusedText()}", true, focused("Padre de familia 4"))
        press(text(R.string.nav_movies))
        settle()
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        repeat(3) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        assertEquals("three to the right: ${focusedText()}", true, focused("4K"))
        press(text(R.string.nav_movies))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle()
        assertEquals("the chip: ${focusedText()}", true, focused("4K"))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        settle()
        val poster = focusedText()
        assertEquals("a poster: $poster", false, focused("4K"))
        press(text(R.string.nav_movies))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        settle()
        assertEquals("the poster, though a chip had it before", poster, focusedText())
    }

    /** The first block of a sound file of 327 s and [soundLength] bytes. */
    private fun soundStart() = sound(com.nubusoft.replayer.player.KEPT_BLOCK, soundLength)
    /** [size] bytes of a sound file of [length], [rate] a second. */
    private fun sound(size: Int, length: Long, rate: Int = 8_000) = java.nio.ByteBuffer.allocate(size).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()).putInt((length - 8).toInt()).put("WAVEfmt ".toByteArray()).putInt(16)
        putShort(1).putShort(1).putInt(rate).putInt(rate).putShort(1).putShort(8).put("data".toByteArray()).putInt((length - 44).toInt())
    }.array()
    private val soundLength = 5L * com.nubusoft.replayer.player.KEPT_BLOCK

    /** B648 */
    @Test fun `a film whose start is kept plays while its link is asked for, and stops when the link turns out dead`() {
        val answer = CountDownLatch(1)
        val asked = CountDownLatch(1)
        val resolver = com.nubusoft.replayer.nebula.NebulaResolver(com.nubusoft.replayer.nebula.ResolverConfig("https://resolver.test"), "test", { "es" }, { _, _ ->
            asked.countDown()
            answer.await()
            throw java.io.IOException("gone")
        })
        val card = TitleCard(0, 800, MediaType.MOVIE, "Kept film", 2020, null, null, null, Quality.UHD, false)
        val library = Library(null) {}.apply {
            notePlaying(movieKey(card), Playing(card, "nebula://kept"))
            savePosition(movieKey(card), 62_000, 327_000)
        }
        open(library) { CatalogState.Ready(repo()) }
        val made = Playback::class.java.getDeclaredField("resolverFor").apply { isAccessible = true }
        made.set(Playback, Playback.resolverConfig() to resolver)
        try {
            com.nubusoft.replayer.player.KeptFilm.new(com.nubusoft.replayer.data.Kept.store, "nebula://kept", soundLength).put(0, soundStart(), listOf(0), 5)
            wait("Kept film")
            press("Kept film")
            fun controls() = rule.onAllNodes(hasContentDescription(text(R.string.forward_10))).fetchSemanticsNodes().isNotEmpty()
            rule.waitUntil(5_000) { controls() }
            assertEquals("asked meanwhile", 0, asked.count)
            settle()
            assertEquals("it goes on", true, controls())
            answer.countDown()
            wait(text(R.string.resolver_offline))
            wait(text(R.string.playback_stopped))
            assertEquals("the player goes", false, controls())
            rule.waitUntil(5_000) { focused(text(R.string.retry)) }
        } finally {
            answer.countDown()
            made.set(Playback, null)
        }
    }

    /** B608, B610, B653 */
    @Test fun `leaving the app frees the decoders and comes back paused there, and a lost decoder is made again once`() {
        val card = TitleCard(0, 802, MediaType.MOVIE, "Left film", 2020, null, null, null, Quality.UHD, false)
        val answer = CountDownLatch(1)
        val resolver = com.nubusoft.replayer.nebula.NebulaResolver(com.nubusoft.replayer.nebula.ResolverConfig("https://resolver.test"), "test", { "es" }, { _, _ -> answer.await(); throw java.io.IOException("gone") })
        val library = Library(null) {}.apply {
            notePlaying(movieKey(card), Playing(card, "nebula://left"))
            savePosition(movieKey(card), 40_000, 327_000)
        }
        open(library) { CatalogState.Ready(repo()) }
        val made = Playback::class.java.getDeclaredField("resolverFor").apply { isAccessible = true }
        made.set(Playback, Playback.resolverConfig() to resolver)
        try {
            com.nubusoft.replayer.player.KeptFilm.new(com.nubusoft.replayer.data.Kept.store, "nebula://left", soundLength).put(0, soundStart(), listOf(0), 5)
            wait("Left film")
            press("Left film")
            fun views(v: android.view.View): Sequence<android.view.View> =
                sequenceOf(v) + ((v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).asSequence().flatMap { views(g.getChildAt(it)) } } ?: emptySequence())
            var player: androidx.media3.exoplayer.ExoPlayer? = null
            fun <R> on(ask: (androidx.media3.exoplayer.ExoPlayer) -> R): R = rule.runOnIdle { ask(player!!) }
            rule.waitUntil(5_000) {
                activity.onActivity { a -> player = views(a.window.decorView).filterIsInstance<androidx.media3.ui.PlayerView>().firstOrNull()?.player as? androidx.media3.exoplayer.ExoPlayer }
                player != null && on { it.currentPosition } > 40_000
            }
            assertTrue("it plays", on { it.playWhenReady })

            activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
            val (state, at) = on { it.playbackState to it.currentPosition }
            assertEquals("no decoder is held", Player.STATE_IDLE, state)
            assertTrue("$at", at >= 40_000)
            activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            // It may wait there for the link: what is kept ends.
            rule.waitUntil(5_000) { on { it.playbackState } != Player.STATE_IDLE }
            assertEquals("the same place, paused", at to false, on { it.currentPosition to it.playWhenReady })

            fun lose() = on { p ->
                p.createMessage { _, _ ->
                    throw androidx.media3.exoplayer.ExoPlaybackException.createForRenderer(
                        IllegalStateException("of the library"), "video", 0, null, androidx.media3.common.C.FORMAT_HANDLED, null, false, androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED,
                    )
                }.send()
            }
            var errors = 0
            on { it.addListener(object : Player.Listener { override fun onPlayerError(error: androidx.media3.common.PlaybackException) { errors++ } }) }
            lose()
            rule.waitUntil(5_000) { on { it.playbackState } != Player.STATE_IDLE && errors == 1 }
            assertEquals("made again there, still paused", at to false, on { it.currentPosition to it.playWhenReady })
            lose()
            wait(text(R.string.playback_stopped))
            wait(text(R.string.unknown_error))
        } finally {
            answer.countDown()
            made.set(Playback, null)
        }
    }

    /** B648 */
    @Test fun `a Usenet release whose start is kept plays while its first article is asked for, and stops when it doesn't come`() {
        val file = com.nubusoft.replayer.usenet.NzbFile("kept.wav", List(6) { com.nubusoft.replayer.usenet.NzbSegment(it + 1, "<$it@test>") }, soundLength)
        val card = TitleCard(0, 801, MediaType.MOVIE, "Kept release", 2020, null, null, null, Quality.UHD, false)
        val library = Library(null) {}
        // Takes the connection and says nothing, as a server that is slow.
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        try {
            open(library) { CatalogState.Ready(repo()) }
            val accounts = Secrets::class.java.getDeclaredField("accounts").apply { isAccessible = true }.get(Playback.secrets)
            @Suppress("UNCHECKED_CAST")
            (accounts as androidx.compose.runtime.MutableState<List<com.nubusoft.replayer.usenet.UsenetAccount>>).value =
                listOf(com.nubusoft.replayer.usenet.UsenetAccount("127.0.0.1", "test", "fixture", port = server.localPort))
            com.nubusoft.replayer.player.KeptFilm.new(com.nubusoft.replayer.data.Kept.store, com.nubusoft.replayer.player.keptAs(file), soundLength).put(0, soundStart(), listOf(0), 5)
            val req = com.nubusoft.replayer.player.PlayRequest(card, "origin:kept", nzbFile = file)
            val user = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
            activity.onActivity { a ->
                a.setContentView(ComposeView(a).apply {
                    setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalLibrary provides library, LocalPrefs provides user) {
                        com.nubusoft.replayer.player.PlayScreen(req, false, false, null, null, null, null, {}, {}, {}, {}, {})
                    } } }
                })
            }
            fun controls() = rule.onAllNodes(hasContentDescription(text(R.string.forward_10))).fetchSemanticsNodes().isNotEmpty()
            rule.waitUntil(5_000) { controls() }
            settle()
            assertEquals("it goes on", true, controls())
            server.close()
            wait(text(R.string.usenet_failed))
            wait(text(R.string.playback_stopped))
            assertEquals("the player goes", false, controls())
        } finally { server.close() }
    }

    /** B603 */
    @Test fun `a release with several videos asks which one, and Back plays none`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val names = listOf("Pack one.mkv", "Pack two.mkv")
        val nzb = names.joinToString("", """<nzb xmlns="http://www.newzbin.com/DTD/2003/nzb">""", "</nzb>") { n ->
            """<file subject="&quot;$n&quot; yEnc (1/1)"><groups><group>g</group></groups><segments><segment bytes="${600 shl 10}" number="1">$n@test</segment></segments></file>""".replace("$n@", n.filter(Char::isLetter) + "@")
        }.toByteArray()
        val card = TitleCard(0, 803, MediaType.MOVIE, "Pack", 2020, null, null, null, Quality.UHD, false)
        val library = Library(null) {}
        open(library) { CatalogState.Ready(repo()) }
        Playback.secrets.setCatalogs("https://origin.test", "key", enabled = true, nebula = true)
        com.nubusoft.replayer.data.Kept.store.put(com.nubusoft.replayer.data.KeptStore.NZBS, "https://origin.test/pack", nzb.size.toLong()) { it.write(nzb) }
        val user = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
        var left = 0
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalLibrary provides library, LocalPrefs provides user) {
                    com.nubusoft.replayer.player.PlayScreen(com.nubusoft.replayer.player.PlayRequest(card, "origin:pack"), false, false, null, null, null, null, { left++ }, { left++ }, { left++ }, { left++ }, { left++ })
                } } }
            })
        }
        wait(text(R.string.choose_video))
        for (n in names) wait(n)
        assertEquals(2, rule.onAllNodes(hasText("600 KB")).fetchSemanticsNodes().size)
        rule.waitUntil(5_000) { focused(names[0]) }
        menuKey(KeyEvent.KEYCODE_BACK)
        rule.waitUntil(5_000) { rule.waitForIdle(); left == 1 }
    }

    /** F61 */
    @Test fun `a season's release keeps the place of each of its files, and never goes on in another`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val nzb = listOf("One", "Two", "100% #3").joinToString("", """<nzb xmlns="http://www.newzbin.com/DTD/2003/nzb">""", "</nzb>") { n ->
            """<file subject="&quot;Part $n.mkv&quot; yEnc (1/1)"><groups><group>g</group></groups><segments><segment bytes="600000" number="1">${n.filter(Char::isLetterOrDigit)}@test</segment></segments></file>"""
        }.toByteArray()
        val videos = com.nubusoft.replayer.usenet.parseNzb(nzb.inputStream())
        fun at(name: String) = com.nubusoft.replayer.player.fileUri("origin:season", videos.single { name in it.filename }, videos)
        assertEquals("the only file of a release goes by its address", "origin:season", com.nubusoft.replayer.player.fileUri("origin:season", videos[0], videos.take(1)))
        assertEquals("origin:season#Part 100%25 %233.mkv", at("#3"))
        val card = TitleCard(0, 804, MediaType.SERIES, "Season", 2020, null, null, null, Quality.UHD, false)
        val library = Library(null) {}
        // The first as earlier versions kept it, for the whole release.
        for ((uri, ms) in listOf("origin:season" to 100_000L, at("Two") to 62_000L)) {
            library.notePlaying(uri, Playing(card, uri, 1))
            library.savePosition(uri, ms, 600_000)
        }
        open(library) { CatalogState.Ready(repo()) }
        Playback.secrets.setCatalogs("https://origin.test", "key", enabled = true, nebula = true)
        com.nubusoft.replayer.data.Kept.store.put(com.nubusoft.replayer.data.KeptStore.NZBS, "https://origin.test/season", nzb.size.toLong()) { it.write(nzb) }
        val user = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
        fun play(uri: String, resume: Boolean) = activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalLibrary provides library, LocalPrefs provides user) {
                    com.nubusoft.replayer.player.PlayScreen(com.nubusoft.replayer.player.PlayRequest(card, uri, 1), resume, false, null, null, null, null, {}, {}, {}, {}, {})
                } } }
            })
        }
        play("origin:season", resume = false)
        wait(text(R.string.choose_video))
        fun choose(name: String) = rule.onNode(hasText(name) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        choose("Part Two.mkv")
        wait(context.getString(R.string.resume_stopped_at_of, "01:02", "10:00"))
        play("origin:season", resume = false)
        wait(text(R.string.choose_video))
        choose("Part One.mkv")
        // Nothing is asked: it goes on to play, and there is no Usenet server here to play it from.
        wait(text(R.string.playback_failed))
        assertEquals("not read, nor deleted", 100_000L, library.resumePoint("origin:season")?.positionMs)
        // From Continue watching it is that file again, without asking which.
        play(at("Two"), resume = true)
        wait(text(R.string.playback_failed))
        assertEquals(0, rule.onAllNodes(hasText(text(R.string.choose_video))).fetchSemanticsNodes().size)
    }

    /** F7: with a provider off, a title that another one has plays from that one: at once if its file is as long, else asking. */
    @Test fun `a film whose provider is off plays from the one that is on`() {
        fun film(id: Int) = TitleCard(0, 900L + id, MediaType.MOVIE, "Left film $id", 2020, null, null, null, Quality.UHD, false)
        // Nebula has both (5 and 7), as long as the first was.
        val library = Library(null) {}.apply {
            for ((id, length) in listOf(5 to 330_000L, 7 to 400_000L)) {
                notePlaying(movieKey(film(id)), Playing(film(id), "origin:release$id"))
                savePosition(movieKey(film(id)), 62_000, length)
            }
        }
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets", Context.MODE_PRIVATE)
        com.nubusoft.replayer.data.TestKeyStore.install()
        stored.edit().putString("originKey", Secrets(stored).encrypt("k")).putString("catalogSettings", """{"url": "https://origin.test", "enabled": false, "nebula": true}""").commit()
        open(library) { CatalogState.Ready(repo()) }
        val resolver = com.nubusoft.replayer.nebula.NebulaResolver(com.nubusoft.replayer.nebula.ResolverConfig("https://resolver.test"), "test", { "es" }, { _, _ ->
            com.nubusoft.replayer.net.HttpResult(200, """{"url": "https://127.0.0.1:1/film"}""".toByteArray())
        })
        val made = Playback::class.java.getDeclaredField("resolverFor").apply { isAccessible = true }
        made.set(Playback, Playback.resolverConfig() to resolver)
        try {
            for (id in listOf(5, 7)) com.nubusoft.replayer.player.KeptFilm.new(com.nubusoft.replayer.data.Kept.store, "nebula://$id", soundLength).put(0, soundStart(), listOf(0), 5)
            fun left(id: Int) = library.watching().single { it.playing.card.tmdbId == 900L + id }.playing.uri
            wait("Left film 7")
            press("Left film 7")
            wait(text(R.string.resume_title))
            assertEquals("not its file until it plays", "origin:release7", left(7))
            menuKey(KeyEvent.KEYCODE_BACK)
            // Home gives the focus back to its card first.
            rule.waitUntil(5_000) { focused("Left film 7") }
            rule.mainClock.advanceTimeBy(1_000)
            settle()
            press("Left film 5")
            rule.waitUntil(10_000) { rule.waitForIdle(); left(5) == "nebula://5" }
            assertEquals("no question", 0, rule.onAllNodes(hasText(text(R.string.resume_title))).fetchSemanticsNodes().size)
            assertEquals("nor that it is off", 0, rule.onAllNodes(hasText(text(R.string.provider_off))).fetchSemanticsNodes().size)
        } finally { made.set(Playback, null) }
    }

    /** B909 */
    @Test fun `a file of a server left half seen looks like the title it is of, once that is known`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val library = Library(null) {}
        for (name in listOf("Holiday.mkv", "Dark.S01E02.mkv")) playRequest("a", listOf(com.nubusoft.replayer.network.FileName(name))).let { r ->
            library.notePlaying(r.key, Playing(r.card, r.uri))
            library.savePosition(r.key, 62_000, 330_000)
        }
        val before = com.nubusoft.replayer.network.NetworkTitles.shared
        val titles = com.nubusoft.replayer.network.NetworkTitles(File(tmp.root, "network.sqlite"))
        com.nubusoft.replayer.network.NetworkTitles.shared = titles
        try {
            open(library) { CatalogState.Ready(repo()) }
            Playback.secrets.setNetworkServers(listOf(com.nubusoft.replayer.network.NetworkServer(com.nubusoft.replayer.network.Protocol.WEBDAV, "nas.test", id = "a", name = "My NAS")))
            wait("Dark.S01E02")
            titles.putPlayed("net:a/Dark.S01E02.mkv", com.nubusoft.replayer.network.FoundTitle(MediaType.SERIES, 70523, "Dark", "Dark", "2017-12-01", null, null, 8.4, 1.0, "A child goes missing."), 1, 2)
            wait("Dark · S01E02")
            wait("My NAS")
            assertEquals(0, rule.onAllNodes(hasText("Dark.S01E02")).fetchSemanticsNodes().size)
            // Home's panel, and the card's menu.
            wait("A child goes missing.")
            wait("★ " + com.nubusoft.replayer.data.decimal(8.4))
            assertEquals(70523L, HomeFocus.value?.tmdbId)
            rule.onAllNodes(hasText("Dark · S01E02") and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnLongClick)
            wait(text(R.string.remove_from_watching))
            assertEquals("Dark", CardMenu.value?.title)
            assertEquals("the card and the menu, never the file", 0, rule.onAllNodes(hasText("Dark.S01E02", substring = true)).fetchSemanticsNodes().size)
            activity.onActivity { CardMenu.value = null }
            rule.waitForIdle()
            assertTrue("the other as it was", rule.onAllNodes(hasText("Holiday")).fetchSemanticsNodes().isNotEmpty())
            assertTrue("still a file", library.watching().all { it.playing.card.tmdbId == 0L })
        } finally {
            com.nubusoft.replayer.network.NetworkTitles.shared = before
            titles.close()
        }
    }

    /** B906: there is no link to get. */
    @Test fun `while a network file opens it says that it is connecting to the server`() {
        // Takes the connection and says nothing.
        java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1")).use { silent ->
            com.nubusoft.replayer.data.TestKeyStore.install()
            val library = Library(null) {}
            open(library) { CatalogState.Ready(repo()) }
            Playback.secrets.setNetworkServers(listOf(com.nubusoft.replayer.network.NetworkServer(com.nubusoft.replayer.network.Protocol.WEBDAV, "127.0.0.1", port = silent.localPort, id = "a", name = "NAS")))
            val req = playRequest("a", listOf(com.nubusoft.replayer.network.FileName("Holiday.mkv")))
            val user = UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE))
            activity.onActivity { a ->
                a.setContentView(ComposeView(a).apply {
                    setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalLibrary provides library, LocalPrefs provides user) {
                        com.nubusoft.replayer.player.PlayScreen(req, false, false, null, null, null, null, {}, {}, {}, {}, {})
                    } } }
                })
            }
            wait("Conectando con el servidor…")
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.resolving))).fetchSemanticsNodes().size)
        }
    }

    /** OK held [ms], as `adb shell input keyevent --duration` sends it: with the system's own long press at 400 ms. */
    private fun hold(ms: Long) {
        fun send(action: Int, repeat: Int) = activity.onActivity { a ->
            val now = android.os.SystemClock.uptimeMillis()
            HeldKeys.dispatch(KeyEvent(now, now, action, KeyEvent.KEYCODE_DPAD_CENTER, repeat), a.window.decorView) { a.dispatchKeyEvent(it) }
        }
        val looper = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        send(KeyEvent.ACTION_DOWN, 0)
        looper.idleFor(java.time.Duration.ofMillis(minOf(ms, 400)))
        if (ms >= 400) send(KeyEvent.ACTION_DOWN, 1)
        if (ms > 400) looper.idleFor(java.time.Duration.ofMillis(ms - 400))
        send(KeyEvent.ACTION_UP, 0)
        rule.waitForIdle()
    }

    /** B913, B110 */
    @Test fun `a server is edited from its menu, and Back returns to its tab`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        open { CatalogState.Ready(repo()) }
        Playback.secrets.setNetworkServers(listOf(com.nubusoft.replayer.network.NetworkServer(com.nubusoft.replayer.network.Protocol.WEBDAV, "nas.test", id = "a", name = "NAS")))
        wait("Padre")
        rule.mainClock.advanceTimeBy(30_000)
        rule.waitForIdle()
        assertEquals("not built ahead", 0, rule.onAllNodes(hasText("WebDAV · nas.test"), useUnmergedTree = true).fetchSemanticsNodes().size)
        press(text(R.string.nav_network))
        wait("NAS")
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.waitUntil(5_000) { focused("NAS") }
        hold(900)
        wait(text(R.string.edit))
        rule.onAllNodes(hasText(text(R.string.edit)) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        wait("nas.test")
        wait(text(R.string.network_host))
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        rule.waitUntil(5_000) { focused("NAS") && focused("WebDAV · nas.test") }
    }

    /** B18, B913: in the whole app, as B390 on a card. */
    @Test fun `OK held on a folder opens its dialog, and let go in time opens the folder`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val shared = com.nubusoft.replayer.network.Connections.shared
        val opens = shared.javaClass.getDeclaredField("open").apply { isAccessible = true }
        val real = opens.get(shared)
        val files = com.nubusoft.replayer.network.FakeFiles(mapOf("Movies/a.mkv" to ByteArray(1), "Series/In/b.mkv" to ByteArray(1)))
        opens.set(shared, { _: com.nubusoft.replayer.network.NetworkServer, _: com.nubusoft.replayer.network.FirstAnswer -> files })
        try {
            open { CatalogState.Ready(repo()) }
            Playback.secrets.setNetworkServers(listOf(com.nubusoft.replayer.network.NetworkServer(com.nubusoft.replayer.network.Protocol.WEBDAV, "nas.test", id = "a", name = "NAS")))
            wait("Padre")
            press(text(R.string.nav_network))
            wait("NAS")
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            rule.waitUntil(5_000) { focused("NAS") }
            hold(50)
            rule.waitUntil(5_000) { focused("Movies") }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            assertEquals(true, focused("Series"))
            fun opensDialog(on: String) {
                rule.waitUntil(5_000) { focused(on) }
                hold(900)
                wait(text(R.string.cancel))
                // Its window is the one that gets the keys now.
                rule.onAllNodes(hasText(text(R.string.cancel)) and hasClickAction())[0].performSemanticsAction(SemanticsActions.OnClick)
                rule.waitForIdle()
            }
            opensDialog("Series")
            // The system's long press comes before 500 ms: let go then, it is a short one.
            rule.waitUntil(5_000) { focused("Series") }
            hold(400)
            rule.waitUntil(5_000) { focused("In") }
            opensDialog("In")
            activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            opensDialog("Series")
            // From another tab and back.
            press(text(R.string.nav_movies))
            press(text(R.string.nav_network))
            key(KeyEvent.KEYCODE_DPAD_RIGHT)
            opensDialog("Series")
            // As a card does.
            press(text(R.string.nav_movies))
            wait("Avatar 1")
            val card = rule.onAllNodes(hasText("Avatar 1") and hasClickAction())[0]
            repeat(2) { card.performSemanticsAction(SemanticsActions.RequestFocus); rule.waitForIdle() }
            opensDialog("Avatar 1")
        } finally {
            opens.set(shared, real)
            shared.closeAll()
            com.nubusoft.replayer.network.NetworkPlaces.shared.open = null
        }
    }

    /** B416 */
    @Test fun `the arrows enter a row of chips in Settings on the chosen one, else on the first`() {
        UserPrefs(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("settings", Context.MODE_PRIVATE)).apply {
            maxQuality = Quality.UHD; preferAtmos = false; preferRemux = false; audioDecoding = com.nubusoft.replayer.player.AudioDecoding.DEVICE; volumeBoost = 150
        }
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.playback))
        fun walk(code: Int, steps: Int) = List(steps) { key(code); focusedText() }
        val rows = listOf(R.string.forced_subtitles_on).map(::text) + "4K" + "Atmos" + listOf(R.string.prepare_on, R.string.preview_on, R.string.addon_ahead_on).map(::text) + "ExoPlayer" +
            text(R.string.audio_decoding_device) + "150 %" + text(R.string.dv_convert) + text(R.string.forced_subtitles_on) + List(2) { text(R.string.match_frame_rate_on) }
        assertEquals(rows, walk(KeyEvent.KEYCODE_DPAD_DOWN, 3 + rows.size).drop(3))
        val up = walk(KeyEvent.KEYCODE_DPAD_UP, 3 + rows.size)
        assertEquals(rows.reversed().drop(1), up.take(rows.size - 1))
        assertEquals("the open section, not the nearest", text(R.string.playback), up.last())
    }

    /** B402 */
    @Test fun `resting the focus on a section of Settings opens it, and passing over one doesn't`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.addons))
        // A text of each one's own, by its name.
        val sections = mapOf(R.string.addons to R.string.addon_help, R.string.content_providers to R.string.network_help, R.string.interface_title to R.string.theme_help, R.string.playback to R.string.playback_help)
        fun open() = sections.filterValues { rule.onAllNodes(hasText(text(it))).fetchSemanticsNodes().isNotEmpty() }.keys.map(::text)
        val (addons, providers, _, playback) = sections.keys.map(::text)
        rule.mainClock.autoAdvance = false
        fun move(code: Int) { key(code); rule.mainClock.advanceTimeBy(64) }
        move(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertEquals("before the rest", listOf(addons), open())
        rule.mainClock.advanceTimeBy(SECTION_REST_MS + 50)
        assertEquals("after it", listOf(providers), open())
        repeat(3) {
            move(KeyEvent.KEYCODE_DPAD_RIGHT)
            assertEquals("passing over", listOf(providers), open())
        }
        rule.mainClock.advanceTimeBy(SECTION_REST_MS + 50)
        assertEquals("only the last", listOf(playback), open())
        rule.mainClock.autoAdvance = true
        // From the section below, and from the menu beside it.
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals("it opens at its top", text(R.string.combo_new), focusedText())
        key(KeyEvent.KEYCODE_DPAD_UP)
        rule.mainClock.advanceTimeBy(500)
        assertEquals(playback to listOf(playback), focusedText() to open())
        press(text(R.string.nav_settings))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.mainClock.advanceTimeBy(500)
        assertEquals(playback to listOf(playback), focusedText() to open())
    }

    /** B402, B416: a bar on top enters the sections from above. */
    @Test fun `from a bar on top the focus lands on the open section`() {
        open { CatalogState.Ready(repo()) }
        chosenTheme.value = Themes.first { it.layout.menu == MenuPlace.TOP }
        rule.waitForIdle()
        wait("Padre")
        press(text(R.string.nav_settings))
        press(text(R.string.playback))
        press(text(R.string.nav_settings))
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertEquals(text(R.string.playback), focusedText())
    }

    /** B265 */
    @Test fun `beside the focused poster is what the title is, or what is left of a started one`() {
        Playback.language = { "es" }
        val library = Library(null) {}
        open(library) { CatalogState.Ready(repo(200).also { repo ->
            val film = checkNotNull(repo.card(1))
            com.nubusoft.replayer.data.movieKey(film).let { library.notePlaying(it, com.nubusoft.replayer.data.Playing(film, "nebula://1")); library.savePosition(it, 72 * 60_000L, 120 * 60_000L) }
        }) }
        wait("Avatar")
        // Home takes the focus once it is up.
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        press(text(R.string.nav_movies))
        // Home has the same title: the chips tell that the grid's page is there.
        wait(text(R.string.filter_all_genres))
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        fun first() = rule.onAllNodes(isFocused() and hasText("Avatar 1")).fetchSemanticsNodes().isNotEmpty()
        rule.waitUntil(10_000) { first() || run { key(KeyEvent.KEYCODE_DPAD_DOWN); false } }
        wait("Quedan 48 min")
        // It closes at once as the focus moves on, and opens again once it rests.
        rule.mainClock.autoAdvance = false
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        rule.mainClock.advanceTimeBy(100)
        assertEquals(0, rule.onAllNodes(hasText("Quedan 48 min")).fetchSemanticsNodes().size)
        fun opened() = rule.onAllNodes(hasText("TrueHD Atmos")).fetchSemanticsNodes().isNotEmpty()
        assertFalse(opened())
        // 0.5 s of the app's clock: however long it really takes, not before.
        rule.mainClock.advanceTimeBy(500L - 100 - 32)
        Thread.sleep(300)
        assertFalse("before the rest", opened())
        repeat(20) { if (!opened()) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(50) } }
        assertTrue("after it", opened())
        rule.mainClock.autoAdvance = true
        wait("TrueHD Atmos")
        // The grid scrolls under the text as it opens and closes.
        for (arrow in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)) repeat(6) { key(arrow) }
        repeat(8) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }; repeat(4) { key(KeyEvent.KEYCODE_DPAD_LEFT) }
        wait("120 min")
        // From a row's end, whose posters have moved, Down and Up stay in the column.
        repeat(9) { key(KeyEvent.KEYCODE_DPAD_RIGHT) }
        wait("120 min")
        fun left() = rule.onAllNodes(isFocused()).fetchSemanticsNodes().single().boundsInRoot.left
        val column = left()
        for (arrow in listOf(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)) {
            key(arrow)
            assertEquals(column, left(), 1f)
            wait("120 min")
        }
    }

    /** B265: a mouse or an air remote, whose pointer gives no focus. */
    @Test fun `a pointer over a poster opens nothing beside it`() {
        open { CatalogState.Ready(repo()) }
        wait("Padre")
        rule.waitUntil(5_000) { focusedText().isNotEmpty() }
        press(text(R.string.nav_movies))
        wait(text(R.string.filter_all_genres))
        fun posters() = rule.onAllNodes(hasText("Avatar 1") and hasClickAction())
        rule.waitUntil(10_000) { posters().fetchSemanticsNodes().isNotEmpty() }
        val before = focusedText()
        posters().run { get(fetchSemanticsNodes().lastIndex) }.performMouseInput { enter(center); moveBy(androidx.compose.ui.geometry.Offset(5f, 5f)) }
        rule.mainClock.advanceTimeBy(2 * DETAILS_REST_MS)
        settle()
        assertFalse("the focus stays", focused("Avatar 1"))
        assertEquals(before, focusedText())
        for (said in listOf("TrueHD Atmos", "120 min")) assertEquals(0, rule.onAllNodes(hasText(said, substring = true)).fetchSemanticsNodes().size)
    }

    /** B265: with a keyboard, which gives a phone or tablet a focus too. */
    private fun nothingBesideThePosters() {
        open(tv = false, touch = false) { CatalogState.Ready(repo()) }
        wait("Padre")
        tap(text(R.string.nav_movies))
        wait(text(R.string.sort_popular))
        fun poster() = rule.onAllNodes(hasText("Avatar 1") and hasClickAction()).run { get(fetchSemanticsNodes().lastIndex) }
        // The grid comes after its chips.
        rule.waitUntil(10_000) { rule.onAllNodes(hasText("Avatar 1") and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
        repeat(2) { poster().performSemanticsAction(SemanticsActions.RequestFocus); rule.waitForIdle() }
        assertTrue("in focus: ${focusedText()}", focused("Avatar 1"))
        rule.mainClock.advanceTimeBy(2 * DETAILS_REST_MS)
        settle()
        assertEquals(0, rule.onAllNodes(hasText("TrueHD Atmos")).fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodes(hasText("120 min", substring = true)).fetchSemanticsNodes().size)
    }

    @Config(qualifiers = "es-rES-w360dp-h640dp-port-xhdpi")
    @Test fun `a phone says nothing beside a poster in focus`() = nothingBesideThePosters()

    @Config(qualifiers = "es-rES-w1280dp-h800dp-land-xhdpi")
    @Test fun `a tablet says nothing beside a poster in focus`() = nothingBesideThePosters()

    /** B30 */
    @Test fun `the bar of a started title has half-circle ends in every theme`() {
        open { CatalogState.Ready(repo()) }
        val terminal = themeOf("terminal")
        chosenTheme.value = terminal
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { androidx.compose.foundation.layout.Box { PosterCard("Bar", null, null, {}, progress = 1f, modifier = androidx.compose.ui.Modifier.width(Specs.Poster.rowWidth())) } } }
            })
        }
        rule.waitForIdle()
        val pixels = rule.onAllNodes(isRoot())[0].captureToImage().toPixelMap()
        val accent = terminal.palette.accentFill
        fun high(x: Int) = (0 until pixels.height).count { y -> pixels[x, y].let { kotlin.math.abs(it.red - accent.red) + kotlin.math.abs(it.green - accent.green) + kotlin.math.abs(it.blue - accent.blue) } < 0.1f }
        val whole = (0 until pixels.width).maxOf(::high)
        val left = (0 until pixels.width).first { high(it) > 0 }
        // A fifth of its height in, a half circle is 0.8 as high; a cut corner, 0.4.
        assertTrue("$whole high, ${high(left + whole / 5)} near its end", high(left + whole / 5) >= whole * 0.6f)
    }

    /** B111 */
    @Test fun `the badge of a sync shows only over a catalog`() {
        open { CatalogState.Syncing(null) }
        fun badges(): Int { rule.waitForIdle(); return rule.onAllNodes(hasText(text(R.string.sync_badge))).fetchSemanticsNodes().size }
        activity.onActivity { catalog.syncing.value = com.nubusoft.replayer.nebula.SyncProgress.Checking }
        assertEquals("the first one", 0, badges())
        activity.onActivity { catalog.state.value = CatalogState.Ready(repo()) }
        assertEquals(1, badges())
    }

    /** B153 */
    @Test fun `on the first run the focus starts on adding a catalog`() {
        open { CatalogState.Empty }
        rule.waitUntil(5_000) { focused(text(R.string.addon_add)) }
        // The other tabs leave it in the bar.
        press(text(R.string.nav_movies))
        settle()
        assertEquals(false, focused(text(R.string.addon_add)))
    }

    /** Plays [card] as Nebula's file [id], whose link is at an address where nothing answers. */
    private fun playing(id: String, kept: ByteArray? = null, length: Long? = null, url: String = "https://127.0.0.1:1/film", asked: () -> Unit = {}, card: TitleCard = TitleCard(0, 802, MediaType.MOVIE, "Broken film", 2020, null, null, null, Quality.UHD, false), at: Pair<Int, Int>? = null, block: () -> Unit) {
        val place = if (at == null) movieKey(card) else episodeKey(card, at.first, at.second)
        val library = Library(null) {}.apply {
            notePlaying(place, Playing(card, "nebula://$id", at?.first, at?.second))
            savePosition(place, 62_000, 327_000)
        }
        open(library) { CatalogState.Ready(repo()) }
        Playback.links?.run { put("nebula://$id", com.nubusoft.replayer.nebula.ResolvedLink("https://127.0.0.1:1/old", null), round) }
        val resolver = com.nubusoft.replayer.nebula.NebulaResolver(com.nubusoft.replayer.nebula.ResolverConfig("https://resolver.test"), "test", { "es" }, { _, _ ->
            asked()
            com.nubusoft.replayer.net.HttpResult(200, """{"url": "$url"}""".toByteArray())
        })
        val made = Playback::class.java.getDeclaredField("resolverFor").apply { isAccessible = true }
        made.set(Playback, Playback.resolverConfig() to resolver)
        try {
            if (kept != null) com.nubusoft.replayer.player.KeptFilm.new(com.nubusoft.replayer.data.Kept.store, "nebula://$id", length ?: kept.size.toLong()).put(0, kept, listOf(0), 5)
            wait(card.title)
            press(card.title)
            block()
        } finally { made.set(Playback, null) }
    }

    /** B332: what is opened for one episode opens on its files. */
    @Test fun `the other files after an error are the episode's, and Back goes to the episodes`() =
        playing("2", card = TitleCard(2, 902, MediaType.SERIES, "Padre de familia 2", 2020, null, null, null, Quality.UHD, true), at = 1 to 2) {
            rule.waitUntil(60_000) { rule.waitForIdle(); rule.onAllNodes(hasText(text(R.string.all_files)) and hasClickAction()).fetchSemanticsNodes().isNotEmpty() }
            press(text(R.string.all_files))
            wait("Padre de familia 2 · S1 E02")
            rule.waitUntil(5_000) { focused("GB") }
            menuKey(KeyEvent.KEYCODE_BACK)
            rule.waitUntil(5_000) { focused("E02") }
            assertFalse(shows("S1 E02"))
        }

    /** B809 */
    @Test fun `a kept link that dies before the first picture doesn't count as one of the tries`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val links = com.nubusoft.replayer.data.KeptLinks(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("links", Context.MODE_PRIVATE), { Playback.secrets })
        var asked = 0
        Playback.links = links
        Playback.linkWorks = { true }
        try {
            playing("deadkept", asked = { asked++ }) {
                // ExoPlayer tries each for some seconds.
                rule.waitUntil(30_000) { rule.waitForIdle(); asked == 3 }
                couldNotStart()
                assertEquals("one for the kept one, and the 2 of B610", 3, asked)
                assertEquals("Retry won't find it", null, links.get("nebula://deadkept"))
            }
        } finally {
            Playback.links = null
            Playback.linkWorks = ::linkOpens
        }
    }

    private fun couldNotStart() {
        wait(text(R.string.playback_failed))
        assertEquals("it never played", 0, rule.onAllNodes(hasText(text(R.string.playback_stopped))).fetchSemanticsNodes().size)
        rule.waitUntil(5_000) { focused(text(R.string.retry)) }
        assertEquals(1, rule.onAllNodes(hasText(text(R.string.all_files)) and hasClickAction()).fetchSemanticsNodes().size)
    }

    /** B607 */
    @Test fun `a link that never gave a picture could not be played, which is not stopping`() = playing("dead") {
        couldNotStart()
        wait(text(R.string.link_unavailable))
    }

    /** B607: it played from what is kept, and then its links gave nothing. */
    @Test fun `a film that stops says why`() {
        var asked = 0
        playing("stops", kept = soundStart(), length = soundLength, asked = { if (++asked == 2) throw java.io.IOException("gone") }) {
            rule.waitUntil(60_000) { rule.waitForIdle(); rule.onAllNodes(hasText(text(R.string.playback_stopped))).fetchSemanticsNodes().isNotEmpty() }
            wait(text(R.string.resolver_offline))
            assertEquals(0, rule.onAllNodes(hasText(text(R.string.unknown_error))).fetchSemanticsNodes().size)
        }
    }

    /** B804: what is kept is of the file that another link gave. This one's, of [size] bytes, plays from its own start. */
    private fun anotherFile(id: String, size: Int) {
        val file = sound(size, size.toLong(), rate = size / 100)
        val server = com.nubusoft.replayer.player.RangeServer { file }
        try {
            playing(id, kept = soundStart(), length = soundLength, url = server.url) {
                rule.waitUntil(60_000) { rule.waitForIdle(); 200 in server.answers }
                settle()
                for (said in listOf(R.string.playback_failed, R.string.playback_stopped)) assertEquals(0, rule.onAllNodes(hasText(text(said))).fetchSemanticsNodes().size)
                assertEquals("started again once: ${server.answers}", 1, server.answers.count { it == 200 })
                assertEquals(null, com.nubusoft.replayer.player.KeptFilm.find(com.nubusoft.replayer.data.Kept.store, "nebula://$id"))
            }
        } finally { server.stop() }
    }

    @Test fun `a link that gives a shorter file than the one kept plays it, without what was kept`() = anotherFile("shorter", 400_000)

    @Test fun `a link that gives a longer file than the one kept plays it, without what was kept`() = anotherFile("longer", 4_000_000)

    /** F125: what it lacks no link has, so none is asked for. */
    @Test fun `a film cut short stops where its file does, and says so`() {
        val film = com.nubusoft.replayer.player.TestFilms.mkv(327, 1000, com.nubusoft.replayer.player.TestFilms.plainSound(8000)) { 8000 }
        val server = com.nubusoft.replayer.player.RangeServer { film.copyOf(film.size / 327 * 65) }
        var asked = 0
        try {
            playing("cut", url = server.url, asked = { asked++ }) {
                rule.waitUntil(60_000) { rule.waitForIdle(); rule.onAllNodes(hasText(text(R.string.playback_stopped))).fetchSemanticsNodes().isNotEmpty() }
                wait(text(R.string.file_incomplete_detail))
                rule.waitUntil(5_000) { focused(text(R.string.all_files)) }
                assertEquals(0, rule.onAllNodes(hasText(text(R.string.retry))).fetchSemanticsNodes().size)
                assertEquals(1, asked)
            }
        } finally { server.stop() }
    }

    /** B610 */
    @Test fun `a link that dies just after each start is asked for twice, not for ever`() {
        var asked = 0
        playing("dies", kept = soundStart(), length = soundLength, asked = { asked++ }) {
            rule.waitUntil(60_000) { rule.waitForIdle(); rule.onAllNodes(hasText(text(R.string.playback_stopped))).fetchSemanticsNodes().isNotEmpty() }
            wait(text(R.string.link_unavailable))
            assertEquals("the first, and 2 more", 3, asked)
        }
    }

    /** B607. What is no film goes to MPV, which can't be made here. */
    @Test fun `an engine that can't be made offers Retry too`() = playing("nofilm", kept = ByteArray(com.nubusoft.replayer.player.KEPT_BLOCK)) { couldNotStart() }
}
