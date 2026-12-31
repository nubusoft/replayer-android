// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.os.Looper
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.FakeFiles
import com.nubusoft.replayer.network.FakeTmdb
import com.nubusoft.replayer.network.FoundTitle
import com.nubusoft.replayer.network.LibraryFile
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.NamedFacts
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkPlaces
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.save
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.network.TitleSearch
import com.nubusoft.replayer.network.UntrustedServer
import java.io.File
import java.time.Duration
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/** The Network tab with the remote, over a server in memory. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NetworkScreenTest {
    @get:Rule val rule = createEmptyComposeRule()
    private var files = fake()
    private fun fake() = FakeFiles(mapOf(
        "Films/Old/a.mkv" to ByteArray(3 shl 20), "Films/1.mkv" to ByteArray(10), "Films/2.mkv" to ByteArray(0), "Empty/.hidden" to ByteArray(1), "song.mp3" to ByteArray(10),
    ))
    private var untrusted = false
    private val connections = Connections { s, _ -> if (untrusted && s.trusted == null) throw UntrustedServer("TLS", "sha256:" + "ab".repeat(32)) else files }
    private val places = NetworkPlaces()
    private val bar = FocusRequester()
    private val list = NetworkList()
    private val library = Library(null) {}
    private val prefs by lazy { UserPrefs(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("network-screen", Context.MODE_PRIVATE)) }
    private val scope = CoroutineScope(Dispatchers.Main)
    private val titles by lazy { NetworkTitles(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "network.sqlite").apply { delete() }) }
    private val tmdb = FakeTmdb(FakeTmdb.film(1, "One", "1999-01-01"))
    private val explorer by lazy {
        NetworkExplorer(scope, prefs, titles, { Playback.secrets.networkServers }, { TitleSearch("en-US", tmdb::ask) }, { _, _ -> null }, {}, connections)
    }
    private val opened = ArrayList<Route>()
    private val edited = ArrayList<String>()
    private val shown = mutableStateOf(true)
    private lateinit var activity: ActivityScenario<ComponentActivity>

    @Before fun open() {
        TestKeyStore.install()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        interfaceMode.value = InterfaceMode.TV
        val context = ApplicationProvider.getApplicationContext<Context>()
        Playback.secrets = Secrets(context.getSharedPreferences("secrets", Context.MODE_PRIVATE))
        com.nubusoft.replayer.player.FileFactsStore.init(context)
        Playback.secrets.setNetworkServers(listOf(
            NetworkServer(Protocol.WEBDAV, "cloud.test", id = "b", name = "Cloud"), NetworkServer(Protocol.WEBDAV, "nas.test", id = "a", name = "NAS"),
        ))
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent {
                    ReplayerTheme {
                        CompositionLocalProvider(LocalLibrary provides library, LocalScreenShown provides shown.value, LocalPrefs provides prefs) {
                            Row {
                            TvButton({}, Modifier.focusRequester(bar)) { Text("bar") }
                            NetworkScreen({ opened += it }, opened = true, onBar = false, list, {}, edited::add, places, connections, titles, explorer)
                            }
                        }
                    }
                }
            })
        }
        rule.runOnIdle { bar.requestFocus() }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
    }

    @After fun close() { activity.close(); scope.cancel() }

    private fun key(code: Int) {
        activity.onActivity { a ->
            val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) KeyEvent(action, code).let { dialog?.dispatchKeyEvent(it) ?: a.dispatchKeyEvent(it) }
        }
        rule.waitForIdle()
    }
    private fun hold() {
        activity.onActivity { a ->
            val ok = KeyEvent.KEYCODE_DPAD_CENTER
            HeldKeys.dispatch(KeyEvent(KeyEvent.ACTION_DOWN, ok), a.window.decorView) { a.dispatchKeyEvent(it) }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600))
            HeldKeys.dispatch(KeyEvent(KeyEvent.ACTION_UP, ok), a.window.decorView) { a.dispatchKeyEvent(it) }
        }
        rule.waitForIdle()
    }
    private fun ok() = key(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun down() = key(KeyEvent.KEYCODE_DPAD_DOWN)
    private fun back() = key(KeyEvent.KEYCODE_BACK)

    private fun SemanticsNode.under(): List<SemanticsNode> = listOf(this) + children.flatMap { it.under() }
    private fun List<SemanticsNode>.texts() = flatMap { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
    private fun nodes() = rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes().flatMap { it.under() }
    private fun focused() = nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }.flatMap { it.under() }.texts()

    private fun expect(on: String, page: String? = null) {
        runCatching { rule.waitUntil(5_000) { on in focused() && (page == null || page in nodes().texts()) } }
        assertEquals("on ${focused()}, page ${nodes().texts()}", true, on in focused() && (page == null || page in nodes().texts()))
    }

    /** B900, B901, B903, B904, B905 */
    @Test fun `the remote goes in and out of folders and comes back to where it was`() {
        expect("Cloud")
        assertTrue("WebDAV · cloud.test" in nodes().texts())
        down(); expect("NAS")
        ok(); expect("Empty", page = "NAS")
        ok(); rule.waitUntil(5_000) { nodes().texts().containsAll(listOf("This folder has no video or music.", "NAS / Empty")) }
        back(); expect("Empty", page = "NAS")
        down(); ok(); expect("Old", page = "NAS / Films")
        assertEquals("no size for the empty one (B32)", listOf("1 KB"), nodes().texts().filter { it.endsWith("B") })
        ok(); expect("a.mkv", page = "NAS / Films / Old")
        assertTrue("3 MB" in nodes().texts())
        back(); expect("Old")
        back(); expect("Films", page = "NAS")
        back(); expect("NAS", page = "Cloud")
    }

    /** B906, B908 */
    @Test fun `a file plays, and the next one has the focus when it ends`() {
        down(); ok(); expect("Empty"); down(); ok(); expect("Old"); down(); expect("1.mkv")
        ok()
        val play = opened.single() as Route.Play
        assertEquals("net:a/Films/1.mkv" to "1", play.req.uri to play.req.title)
        shown.value = false
        rule.waitForIdle()
        list.ended(play.req.uri, places)
        shown.value = true
        expect("2.mkv")
    }

    /** B905, F134 */
    @Test fun `a failure says why in fixed words and is tried again`() {
        files.failures += NetworkFailure(FailureReason.DENIED)
        down(); ok()
        expect("Retry")
        assertTrue(nodes().texts().toString(), rule.let { ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.network_error_denied) } in nodes().texts())
        ok(); expect("Empty")
    }

    /** F136 */
    @Test fun `a folder still being listed says the server wakes up, is left at once, and is asked for again`() {
        fun text(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)
        fun until(what: () -> Boolean) { val end = System.nanoTime() + 10_000_000_000; while (!what()) { if (System.nanoTime() >= end) throw AssertionError("not in 10 s"); rule.waitForIdle(); shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)); Thread.sleep(20) } }
        files.mute = true
        down(); ok()
        until { text(com.nubusoft.replayer.R.string.network_connecting) in nodes().texts() }
        until { text(com.nubusoft.replayer.R.string.network_waking) in nodes().texts() }
        // Another app: it ends, and coming back asks again.
        activity.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        until { files.closed }
        val asked = files.asked.size
        files = fake()
        activity.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
        expect("Empty")
        assertEquals(1, asked)
        // Back.
        down(); files.mute = true; ok()
        until { files.asked.last() == "list Films/" }
        val old = files
        files = fake()
        back()
        until { old.closed }
        expect("Films")
    }

    /** B912 */
    @Test fun `an unknown server is asked about before anything is listed`() {
        untrusted = true
        down(); ok()
        expect("Cancel")
        assertTrue("TLS\n" + List(32) { "AB" }.joinToString(":") in nodes().texts())
        assertTrue(files.asked.isEmpty())
        ok(); expect("NAS")
        ok(); expect("Cancel")
        val accept = ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.network_trust_accept)
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expect(accept)
        ok(); expect("Empty")
        assertEquals("sha256:" + "ab".repeat(32), Playback.secrets.networkServers.last().trusted)
    }

    /** B913, B914 */
    @Test fun `a folder held becomes a favourite above the servers, and stops being one`() {
        assertTrue("Favourites" !in nodes().texts())
        down(); ok(); expect("Empty"); down(); expect("Films")
        hold(); expect("Cancel", page = "Add to favourites")
        key(KeyEvent.KEYCODE_DPAD_UP); expect("Add to the catalog"); key(KeyEvent.KEYCODE_DPAD_UP); expect("Add to favourites")
        ok(); expect("Films", page = "NAS")
        assertEquals(listOf("net:a/Films"), prefs.networkFavourites.map { it.toString() })
        back(); expect("NAS", page = "Favourites")
        key(KeyEvent.KEYCODE_DPAD_UP); expect("Cloud"); key(KeyEvent.KEYCODE_DPAD_UP)
        expect("Films", page = "Favourites")
        assertEquals(listOf("Films", "NAS"), focused())
        ok(); expect("Old", page = "NAS / Films")
        back(); expect("Films", page = "NAS")
        back(); expect("Films", page = "Favourites")
        hold(); expect("Cancel", page = "Remove from favourites")
        key(KeyEvent.KEYCODE_DPAD_UP); ok()
        expect("Cloud")
        assertTrue("Favourites" !in nodes().texts() && prefs.networkFavourites.isEmpty())
        assertTrue(opened.isEmpty())
    }

    /** B913, B910 */
    @Test fun `a server held can go into the catalog, be edited and be removed`() {
        Playback.secrets.setTmdbKey("0123456789abcdef0123456789abcdef")
        expect("Cloud"); hold(); expect("Cancel", page = "Cloud")
        val up = { key(KeyEvent.KEYCODE_DPAD_UP) }
        up(); expect("Remove"); up(); expect("Edit"); ok()
        rule.waitUntil(5_000) { edited.isNotEmpty() }
        val cloud = Playback.secrets.networkServers.first()
        assertEquals(listOf(cloud.id), edited)
        hold(); expect("Cancel", page = "Cloud"); up(); up(); up(); expect("Add to the catalog"); ok(); expect("Cloud")
        assertEquals(listOf(NetworkAddress(cloud.id, emptyList())), prefs.networkLibrary.map { it.at })
        hold(); expect("Cancel", page = "Remove from the catalog"); up(); expect("Remove"); ok()
        expect("Cancel"); ok(); expect("Cloud")
        hold(); expect("Cancel", page = "Edit"); up(); ok(); expect("Cancel")
        key(KeyEvent.KEYCODE_DPAD_RIGHT); expect("Remove"); ok(); expect("NAS")
        assertEquals(listOf("NAS"), Playback.secrets.networkServers.map { it.name })
    }

    /** B913: only folders have it. */
    @Test fun `a file held does nothing`() {
        down(); ok(); expect("Empty"); down(); ok(); expect("Old"); down(); expect("1.mkv")
        hold(); expect("1.mkv")
        assertTrue(opened.isEmpty())
    }

    /** B914, B905 */
    @Test fun `a favourite whose folder is gone says so and stays`() {
        rule.runOnIdle { prefs.networkFavourites = listOf(NetworkAddress.parse("net:a/Gone")!!) }
        expect("Cloud"); key(KeyEvent.KEYCODE_DPAD_UP); expect("Gone")
        ok(); expect("Retry", page = ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.network_error_path))
        back(); back(); expect("Gone")
    }

    /** F28: the starting folder goes by its server's name. */
    @Test fun `a server's starting folder can be a favourite`() {
        rule.runOnIdle { prefs.networkFavourites = listOf(NetworkAddress("a", emptyList())) }
        expect("Cloud", page = "Favourites"); key(KeyEvent.KEYCODE_DPAD_UP)
        rule.waitUntil(5_000) { focused() == listOf("NAS", "NAS") }
        ok(); expect("Empty", page = "NAS")
        back(); rule.waitUntil(5_000) { focused() == listOf("NAS", "NAS") }
        hold(); expect("Cancel", page = "Remove from favourites")
        key(KeyEvent.KEYCODE_DPAD_UP); ok(); expect("Cloud")
        assertTrue(prefs.networkFavourites.isEmpty())
    }

    /** B913, B915 */
    @Test fun `a folder goes into the catalog, once there is a TMDB key`() {
        expect("Cloud"); down(); expect("NAS"); ok(); expect("Empty", page = "NAS"); down(); expect("Films")
        Playback.secrets.setTmdbKey(null)
        hold(); expect("Cancel", page = "Add to the catalog")
        press("Add to the catalog")
        rule.waitUntil(5_000) { "Adding a folder to the catalog needs a TMDB key." in nodes().texts() }
        assertTrue(prefs.networkLibrary.isEmpty())
        Playback.secrets.setTmdbKey("0123456789abcdef0123456789abcdef")
        activity.onActivity { explorer.start(null) }
        press("Add to the catalog")
        assertEquals(listOf("net:a/Films"), prefs.networkLibrary.map { it.at.toString() })
        rule.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); titles.result(prefs.networkLibrary.single().id)?.let { !it.pending } == true }
        // Its files have no name that says a year.
        assertEquals(3, titles.result(prefs.networkLibrary.single().id)!!.left)
        expect("Films", page = "NAS")
        hold(); expect("Cancel", page = "Remove from the catalog")
        press("Remove from the catalog")
        assertTrue(prefs.networkLibrary.isEmpty())
    }

    private fun press(text: String) {
        rule.onNode(hasText(text) and hasClickAction()).performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** B917 */
    @Test fun `a file that is of a title is played as that title's`() {
        val at = NetworkAddress.parse("net:a/Films")!!
        prefs.networkLibrary = listOf(LibraryFolder(at, id = "f"))
        val found = FoundTitle(MediaType.SERIES, 7, "Seven", "", null, null, null, null, 0.0, "")
        titles.save("f", listOf(LibraryFile("net:a/Films/1.mkv", 10, found, 1, 2, NamedFacts(com.nubusoft.replayer.catalog.Quality.UNKNOWN, false, false, emptyList(), false))))
        library.setWatched("s:7:1:2", true)
        expect("Cloud"); down(); ok(); expect("Empty", page = "NAS"); down(); ok(); expect("Old"); down(); expect("1.mkv")
        rule.waitForIdle()
        ok()
        assertEquals(listOf("s:7:1:2", "net:a/Films/1.mkv"), (opened.single() as Route.Play).req.let { listOf(it.key, it.uri) })
    }
}
