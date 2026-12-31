// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.ui

import android.app.Application
import android.content.Context
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.catalog.MediaType
import com.nubusoft.replayer.catalog.Quality
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.ServiceCheck
import com.nubusoft.replayer.data.TestKeyStore
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.FakeFiles
import com.nubusoft.replayer.network.FoundTitle
import com.nubusoft.replayer.network.LibraryFile
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.NamedFacts
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.save
import com.nubusoft.replayer.network.Protocol
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The form of a server that exists. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS-w960dp-h540dp-land-television-xhdpi-notouch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NetworkSettingsTest {
    private lateinit var edit: androidx.compose.runtime.MutableState<String?>
    @get:Rule val rule = createEmptyComposeRule()
    private val trusted = "sha256:" + "ab".repeat(32)
    private val prefs by lazy { UserPrefs(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("network-settings", Context.MODE_PRIVATE)) }
    private val titles by lazy { NetworkTitles(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-network.sqlite").apply { delete() }) }
    private val scope = CoroutineScope(Dispatchers.Main)
    private val explorer by lazy { NetworkExplorer(scope, prefs, titles, { Playback.secrets.networkServers }, { null }, { _, _ -> null }, {}, Connections { _, _ -> FakeFiles(emptyMap()) }) }
    private var removed = 0
    private lateinit var activity: ActivityScenario<ComponentActivity>
    private val saved get() = Playback.secrets.networkServers.singleOrNull()

    @Before fun open() {
        TestKeyStore.install()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        interfaceMode.value = InterfaceMode.TV
        val context = ApplicationProvider.getApplicationContext<Context>()
        Playback.secrets = Secrets(context.getSharedPreferences("secrets", Context.MODE_PRIVATE))
        Playback.secrets.setNetworkServers(listOf(NetworkServer(Protocol.WEBDAV, "nas.test", name = "NAS", user = "u", password = "p", trusted = trusted)))
        activity = ActivityScenario.launch(ComponentActivity::class.java)
        val state = mutableStateOf(false)
        val asked = mutableStateOf<String?>(null).also { edit = it }
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { Column(Modifier.verticalScroll(rememberScrollState())) { NetworkServersSection(state, asked)
                    androidx.compose.runtime.CompositionLocalProvider(LocalPrefs provides prefs) { NetworkLibrarySection({ removed++ }, explorer) } } } }
            })
        }
        press("NAS · WebDAV")
    }

    @After fun close() { textSize.intValue = 100; activity.close(); scope.cancel() }

    private fun press(text: String) {
        rule.onAllNodesWithText(text)[0].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** B913 */
    @Test fun `asked from the Network tab, a server's form opens`() {
        press("Cancel")
        rule.onNodeWithText("nas.test").assertDoesNotExist()
        rule.runOnIdle { edit.value = Playback.secrets.networkServers.single().id }
        rule.waitForIdle()
        assertEquals(null, edit.value)
        rule.onNodeWithText("nas.test").assertExists()
        assertEquals(1, rule.onAllNodes(isFocused() and hasAnyDescendant(hasText("NAS")), useUnmergedTree = true).fetchSemanticsNodes().count { it.config.contains(SemanticsProperties.Focused) && it.size.height < 200 })
    }

    /** B931 */
    @Test fun `saving keeps the fingerprint while it is the same server`() {
        rule.onNodeWithText("NAS").performTextReplacement("Attic")
        press("Save")
        assertEquals(listOf("Attic", "p", trusted), saved!!.let { listOf(it.name, it.password, it.trusted) })
        press("Attic · WebDAV")
        rule.onNodeWithText("nas.test").performTextReplacement("other.test")
        press("Save")
        assertEquals(listOf("other.test", "", null), saved!!.let { listOf(it.host, it.password, it.trusted) })
    }

    /** B912, B931 */
    @Test fun `forgetting the fingerprint leaves the rest, and what is typed`() {
        rule.onNodeWithText("NAS").performTextReplacement("Attic")
        press("Forget identity")
        assertEquals(listOf("NAS", "p", null), saved!!.let { listOf(it.name, it.password, it.trusted) })
        assertTrue(rule.onAllNodesWithText("Forget identity").fetchSemanticsNodes().isEmpty())
        press("Save")
        assertEquals(listOf("Attic", "p", null), saved!!.let { listOf(it.name, it.password, it.trusted) })
    }

    /** B910 */
    @Test fun `removing asks first, on cancel`() {
        press("Remove")
        rule.onNodeWithText("Remove “NAS”?").assertExists()
        rule.onNodeWithText("What you watched and where you were in its files will be forgotten.").assertExists()
        rule.onAllNodesWithText("Cancel")[1].assertIsFocused()
        rule.onAllNodesWithText("Remove")[1].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertNull(saved)
    }

    /** B407 */
    @Test fun `focus goes to what opened the form, or to the block's add button`() {
        press("Cancel")
        rule.onNodeWithText("NAS · WebDAV").assertIsFocused()
        press("Add server")
        press("Cancel")
        rule.onNodeWithText("Add server").assertIsFocused()
        press("NAS · WebDAV")
        press("Save")
        rule.onNodeWithText("NAS · WebDAV").assertIsFocused()
        press("NAS · WebDAV")
        press("Remove")
        rule.onAllNodesWithText("Remove")[1].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithText("Add server").assertIsFocused()
    }

    /** B407 */
    @Test fun `the same with a Usenet server and a key`() {
        Playback.secrets.setUsenetAccounts(listOf(com.nubusoft.replayer.usenet.UsenetAccount(name = "News", host = "news.test", user = "u", password = "p")))
        Playback.secrets.setTmdbKey("k".repeat(32))
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalPrefs provides prefs) { Column(Modifier.verticalScroll(rememberScrollState())) { UsenetSection(); TmdbSection() } } } }
            })
        }
        rule.waitForIdle()
        press("News · Parallel")
        press("Cancel")
        rule.onNodeWithText("News · Parallel").assertIsFocused()
        press("Add Usenet server")
        press("Cancel")
        rule.onNodeWithText("Add Usenet server").assertIsFocused()
        press("News · Parallel")
        press("Remove")
        rule.onNodeWithText("Add Usenet server").assertIsFocused()
        rule.onAllNodesWithText("Remove").let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertEquals(false, Playback.secrets.hasTmdbKey())
        field(ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.tmdb_key)).assertIsFocused()
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        activity.onActivity { a ->
            a.setContentView(ComposeView(a).apply {
                setContent { ReplayerTheme { androidx.compose.runtime.CompositionLocalProvider(LocalPrefs provides prefs) { Column(Modifier.verticalScroll(rememberScrollState())) { content() } } } }
            })
        }
        rule.waitForIdle()
    }

    private fun type(label: String, text: String) {
        rule.onNode(androidx.compose.ui.test.hasSetTextAction() and hasText(label)).performSemanticsAction(SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString(text)) }
        rule.waitForIdle()
    }

    /** The form's: the first one is that of the total of connections. */
    private fun save() {
        rule.onAllNodesWithText("Save")[1].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
    }

    /** B408, F16 */
    @Test fun `a Usenet server switched on is asked about, and goes back to off if refused`() {
        val news = com.nubusoft.replayer.usenet.UsenetAccount(name = "News", host = "news.test", user = "u", password = "p", enabled = false)
        val old = com.nubusoft.replayer.usenet.UsenetAccount(name = "Old", host = "old.test", user = "u", password = "p", enabled = false)
        Playback.secrets.setUsenetAccounts(listOf(news, old))
        var says = ServiceCheck.REFUSED
        var asked = 0
        show { UsenetSection { asked++; says } }
        press("News · Disabled"); save()
        assertEquals("off, nobody is asked", 0, asked)
        press("News · Disabled"); press("Enabled"); save()
        waitFor("News refuses this key or login. Enter it again.")
        assertEquals(listOf(news, old), Playback.secrets.usenetAccounts)
        save()
        assertEquals("its switch went back to off", 1, asked)
        assertEquals(listOf(news, old), Playback.secrets.usenetAccounts)
        says = ServiceCheck.UNKNOWN
        press("News · Disabled"); press("Enabled"); save()
        waitFor("Saved without checking: no clear answer from News.")
        assertEquals(listOf(news.copy(enabled = true), old), Playback.secrets.usenetAccounts)
        rule.onNodeWithText("News · Parallel").assertIsFocused()
        // Under its server, not under the others or the button that adds one.
        fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top("News · Parallel") < top("Saved without checking: no clear answer from News.") && top("Saved without checking: no clear answer from News.") < top("Old · Disabled"))
        press("News · Parallel"); save()
        assertEquals("the same login, already on", 2, asked)
    }

    /** F16 */
    @Test fun `a new Usenet login that is refused is not saved`() {
        show { UsenetSection { ServiceCheck.REFUSED } }
        press("Add Usenet server")
        type(label(com.nubusoft.replayer.R.string.usenet_host), "news.test")
        type(label(com.nubusoft.replayer.R.string.usenet_user), "u")
        type(label(com.nubusoft.replayer.R.string.usenet_password), "p")
        save()
        waitFor("news.test refuses this key, so it was not saved.")
        assertTrue(Playback.secrets.usenetAccounts.isEmpty())
    }

    /** F16 */
    @Test fun `a login changed while its Usenet server is on is asked about, and not saved if refused`() {
        val news = com.nubusoft.replayer.usenet.UsenetAccount(name = "News", host = "news.test", user = "u", password = "p")
        Playback.secrets.setUsenetAccounts(listOf(news))
        var says = ServiceCheck.REFUSED
        val asked = mutableListOf<String>()
        show { UsenetSection { asked += it.user; says } }
        press("News · Parallel")
        type(label(com.nubusoft.replayer.R.string.usenet_user), "2")
        type(label(com.nubusoft.replayer.R.string.usenet_password), "p")
        save()
        waitFor("News refuses this key, so it was not saved.")
        assertEquals("the one that works stays", listOf(news), Playback.secrets.usenetAccounts)
        says = ServiceCheck.OK
        save()
        rule.waitUntil(5_000) { Playback.secrets.usenetAccounts != listOf(news) }
        val changed = asked.last()
        assertTrue(changed != "u")
        assertEquals(listOf(changed, changed), asked)
        assertEquals(changed, Playback.secrets.usenetAccounts.single().user)
    }

    /** B608 */
    @Test fun `why an update failed never has the error's own words`() {
        assertEquals(com.nubusoft.replayer.R.string.network_error_unreachable, updateErrorText(java.net.UnknownHostException("host.test")))
        assertEquals(com.nubusoft.replayer.R.string.network_error_other, updateErrorText(com.nubusoft.replayer.data.BadAnswer("HTTP 500")))
        assertEquals(com.nubusoft.replayer.R.string.unknown_error, updateErrorText(java.io.IOException("words")))
    }

    /** B408, F16 */
    @Test fun `Origin is asked about when it is added and when it is switched on`() {
        var says = ServiceCheck.REFUSED
        var asked = 0
        val secrets = Playback.secrets
        prefs.catalogNotice = true
        val catalog = com.nubusoft.replayer.data.CatalogStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-catalog"), "test", scope)
        val add = mutableStateOf(false)
        show { AddonsSection(catalog, add) { asked++; says } }
        press("Add addon"); press("Origin")
        type(label(com.nubusoft.replayer.R.string.provider_url), "https://origin.test")
        type(label(com.nubusoft.replayer.R.string.provider_key), "k")
        press("Add")
        waitFor("Couldn’t add it: Origin refuses this key or login.")
        assertEquals(listOf(1, "", false), listOf(asked, secrets.originUrl, secrets.hasOriginKey()))
        says = ServiceCheck.UNKNOWN
        press("Add")
        waitFor("Saved without checking: no clear answer from Origin.")
        assertTrue(secrets.originEnabled)
        assertTrue("over the button that adds another", rule.onNodeWithText("Saved without checking: no clear answer from Origin.").fetchSemanticsNode().boundsInRoot.top < rule.onNodeWithText("Add addon").fetchSemanticsNode().boundsInRoot.top)
        press("Enabled")
        assertEquals("switched off, nobody is asked", listOf(2, false), listOf(asked, secrets.originEnabled))
        says = ServiceCheck.REFUSED
        press("Enabled")
        waitFor("Origin refuses this key or login. Enter it again.")
        assertEquals(listOf(3, false, true), listOf(asked, secrets.originEnabled, secrets.hasOriginKey()))
        says = ServiceCheck.UNKNOWN
        press("Enabled")
        rule.waitUntil(5_000) { asked == 4 }
        waitFor("Saved without checking: no clear answer from Origin.")
        assertTrue(secrets.originEnabled)
    }

    /** B942, B944, B407 */
    @Test fun `an addon's form asks its kind first, and removing one asks before`() {
        prefs.catalogNotice = true
        val catalog = com.nubusoft.replayer.data.CatalogStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-addons"), "test", scope)
        val add = mutableStateOf(false)
        show { AddonsSection(catalog, add) { ServiceCheck.OK } }
        fun shown(text: String) = rule.onAllNodesWithText(text).fetchSemanticsNodes().size
        fun focusOn(text: String) = rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(androidx.compose.ui.test.isFocused() and androidx.compose.ui.test.hasAnyDescendant(androidx.compose.ui.test.hasText(text)) or (androidx.compose.ui.test.isFocused() and androidx.compose.ui.test.hasText(text))).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(1, shown("No addons yet. Add one below."))
        press("Add addon")
        focusOn("Nebula")
        assertEquals("until a kind is chosen, only Cancel", listOf(0, 0, 1), listOf(shown("Address (https://…)"), shown("Add"), shown("Cancel")))
        press("Origin")
        type(ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.provider_url), "https://origin.test")
        type(ApplicationProvider.getApplicationContext<Context>().getString(com.nubusoft.replayer.R.string.provider_key), "k")
        press("Add")
        waitFor("Addon added.")
        focusOn("Enabled")
        press("Remove")
        waitFor("Remove “Origin”?")
        focusOn("Cancel")
        press("Cancel")
        assertEquals("https://origin.test", Playback.secrets.originUrl)
        press("Remove")
        waitFor("Remove “Origin”?")
        rule.onAllNodesWithText("Remove").let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick)
        rule.waitUntil(5_000) { rule.waitForIdle(); Playback.secrets.originUrl.isEmpty() }
        focusOn("Add addon")
    }

    /** B940 to B944, B426 */
    @Test fun `an addon of Stremio's kind is added by its manifest, moved, switched and removed`() {
        prefs.catalogNotice = true
        val fakes = listOf("One", "Two").map { com.nubusoft.replayer.addon.FakeAddon("https://$it.test/k3y".lowercase(), "manifest.json" to com.nubusoft.replayer.addon.FakeAddon.MANIFEST.replace("Good test addon", it)) }
        val client = com.nubusoft.replayer.addon.AddonClient("test") { url, headers -> fakes.first { url.startsWith(it.address) }.get(url, headers) }
        val cache = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val addons = com.nubusoft.replayer.addon.Addons({ Playback.secrets }, client, { on ->
            com.nubusoft.replayer.addon.AddonTitles(File(cache, "settings-titles.sqlite"), client, on, com.nubusoft.replayer.addon.IdSources(hasKey = { false }, tmdb = { null }))
        }, { _, _ -> null })
        val catalog = com.nubusoft.replayer.data.CatalogStore(File(cache, "settings-stremio"), "test", scope)
        val add = mutableStateOf(false)
        fun shown(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
        fun focusOn(text: String) = rule.waitUntil(5_000) { rule.waitForIdle(); rule.onAllNodes(isFocused() and (hasText(text) or androidx.compose.ui.test.hasContentDescription(text))).fetchSemanticsNodes().isNotEmpty() }
        fun names() = addons.all.map { it.manifest.name }
        try {
            show { AddonsSection(catalog, add, addons) }
            press("Add addon"); press("Stremio protocol")
            assertEquals("the warning, and that a TMDB key is worth having", listOf(1, 1), listOf(shown(label(com.nubusoft.replayer.R.string.addon_warning)), shown(label(com.nubusoft.replayer.R.string.addon_tmdb_hint))))
            type(label(com.nubusoft.replayer.R.string.addon_address), "http://one.test/k3y/manifest.json")
            press("Add")
            waitFor(label(com.nubusoft.replayer.R.string.addon_error_address))
            assertEquals(emptyList<String>(), names())
            type(label(com.nubusoft.replayer.R.string.addon_address), "https://one.test/k3y/manifest.json")
            press("Add")
            waitFor("one.test")
            focusOn("Enabled")
            assertEquals("only its host", 0, shown("k3y"))
            addons.add("https://two.test/k3y/manifest.json")
            waitFor("two.test")
            rule.onNode(androidx.compose.ui.test.hasContentDescription(label(com.nubusoft.replayer.R.string.combo_move_down))).performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(listOf("Two", "One"), names())
            // At the end there is no arrow down: the focus goes to the other.
            focusOn(label(com.nubusoft.replayer.R.string.combo_move_up))
            press(label(com.nubusoft.replayer.R.string.addon_files))
            assertEquals(setOf(com.nubusoft.replayer.addon.Part.FILES), addons.all[0].off)
            press("Enabled")
            assertEquals(false, addons.all[0].enabled)
            assertEquals("of one switched off, only that and Remove", 1, shown(label(com.nubusoft.replayer.R.string.addon_files)))
            press("Remove")
            waitFor("Remove “Two”?")
            rule.onAllNodesWithText("Remove").let { it[it.fetchSemanticsNodes().size - 1] }.performSemanticsAction(SemanticsActions.OnClick)
            rule.waitUntil(5_000) { rule.waitForIdle(); names() == listOf("One") }
            focusOn("Add addon")
        } finally { addons.titles.close() }
    }

    private fun label(id: Int) = ApplicationProvider.getApplicationContext<Context>().getString(id)

    /** F42 */
    @Test fun `no switch of an addon needs Origin's key to be readable`() {
        prefs.catalogBoot = com.nubusoft.replayer.nebula.Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets", Context.MODE_PRIVATE)
        stored.edit().putString("catalogSettings", """{"url": "https://origin.test", "enabled": true, "nebula": true}""").commit()
        Playback.secrets = Secrets(stored)
        val secrets = Playback.secrets
        val catalog = com.nubusoft.replayer.data.CatalogStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-unreadable"), "test", scope)
        val add = mutableStateOf(false)
        show { AddonsSection(catalog, add) { ServiceCheck.OK } }
        for (on in listOf(false, true)) { press("Enabled"); assertEquals(on, secrets.nebulaEnabled) }
        rule.onNodeWithText("origin.test").assertDoesNotExist()
        // Its key goes while its row is there.
        fun chip(text: String, at: Int) { rule.onAllNodesWithText(text)[at].performSemanticsAction(SemanticsActions.OnClick); rule.waitForIdle() }
        for (act in listOf({ chip("Enabled", 0) }, { chip("Enabled", 1) }, { chip("Remove", 1); chip("Remove", 2) })) {
            rule.runOnIdle { secrets.setCatalogs("https://origin.test", "k", true, true) }
            waitFor("origin.test")
            stored.edit().remove("originKey").commit()
            act()
            assertEquals("" to false, secrets.originUrl to secrets.originEnabled)
            rule.onNodeWithText("origin.test").assertDoesNotExist()
        }
    }

    /** B449 */
    @Test fun `what refused the key in an ordinary request says so on its row, until it is switched off`() {
        val secrets = Playback.secrets
        secrets.setCatalogs("https://no.test", "k", true, false)
        val fake = com.nubusoft.replayer.addon.FakeAddon("https://no-addon.test/k3y")
        secrets.setAddons(listOf(com.nubusoft.replayer.addon.FakeAddon.addon(address = fake.address)))
        val cache = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val addons = com.nubusoft.replayer.addon.Addons({ secrets }, fake.client(), { on ->
            com.nubusoft.replayer.addon.AddonTitles(File(cache, "settings-refused.sqlite"), fake.client(), on)
        }, { _, _ -> null })
        try {
            val catalog = com.nubusoft.replayer.data.CatalogStore(File(cache, "settings-refused"), "test", scope)
            val add = mutableStateOf(false)
            show { AddonsSection(catalog, add, addons) { ServiceCheck.OK } }
            fun said(name: String) = rule.onAllNodesWithText("$name refuses this key or login. Enter it again.").fetchSemanticsNodes().size
            assertEquals(0 to 0, said("Origin") to said("Good test addon"))
            fake.status = 401
            runCatching { fake.client().meta(addons.all.single(), MediaType.MOVIE, "tmdb:1") }
            runCatching { com.nubusoft.replayer.origin.Origin("https://no.test", "k", { _, _ -> com.nubusoft.replayer.net.HttpResult(403, ByteArray(0)) }).page("popular", MediaType.MOVIE, 0, 1) }
            waitFor("Origin refuses this key or login. Enter it again.")
            waitFor("Good test addon refuses this key or login. Enter it again.")
            for (row in 0..1) { rule.onAllNodesWithText("Enabled")[row].performSemanticsAction(SemanticsActions.OnClick); rule.waitForIdle() }
            assertEquals(0 to 0, said("Origin") to said("Good test addon"))
        } finally { addons.titles.close() }
    }

    /** B408, B485d */
    @Test fun `under the catalog's row, when it was last updated`() {
        prefs.catalogBoot = com.nubusoft.replayer.nebula.Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        Playback.secrets.setCatalogs("https://origin.test", "k", false, true)
        val catalog = com.nubusoft.replayer.data.CatalogStore(File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-updated"), "test", scope)
        val add = mutableStateOf(false)
        show { AddonsSection(catalog, add) }
        fun updated() = rule.onAllNodesWithText("Updated", substring = true).fetchSemanticsNodes().flatMap { n -> n.config[SemanticsProperties.Text].map { it.text } }
        assertEquals("nothing before the first", listOf("Updated when the app starts."), updated())
        rule.runOnIdle { prefs.catalogUpdated = java.time.LocalDate.of(2025, 3, 9).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }
        waitFor("Updated Mar 9, 2025")
        rule.runOnIdle { prefs.catalogTitles = 1; prefs.catalogUpdated = System.currentTimeMillis() }
        waitFor("Updated today · 1 title")
        fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
        assertTrue(top("Nebula") < top("Updated today · 1 title") && top("Updated today · 1 title") < top("Origin"))
    }

    /** B408, B157: with a catalog on the device already. */
    @Test fun `an update asked for by hand that fails says why under its catalog, one that began by itself too, quietly`() {
        val dir = File(ApplicationProvider.getApplicationContext<Context>().cacheDir, "settings-update").apply { deleteRecursively(); mkdirs() }
        smallCatalog(File(dir, "nebula.sqlite"), 3)
        // Nobody answers there.
        val boot = com.nubusoft.replayer.nebula.Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        prefs.catalogBoot = boot
        prefs.catalogUpdated = System.currentTimeMillis()
        Playback.secrets.setCatalogs("https://origin.test", "k", false, true)
        val catalog = com.nubusoft.replayer.data.CatalogStore(dir, "test", scope)
        fun failed() = catalog.syncing.value == null && catalog.state.value is com.nubusoft.replayer.data.CatalogState.Failed
        try {
            val add = mutableStateOf(false)
            show { AddonsSection(catalog, add) }
            catalog.reload()
            rule.waitUntil(5_000) { rule.waitForIdle(); catalog.current?.hasNebula == true }
            rule.runOnIdle { catalog.refresh(boot) }
            rule.waitUntil(5_000) { rule.waitForIdle(); failed() }
            rule.waitForIdle()
            val why = "No connection with the catalog’s server."
            fun colour() = ArrayList<androidx.compose.ui.text.TextLayoutResult>().also { rule.onNodeWithText(why).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single().layoutInput.style.color
            waitFor(why)
            assertEquals(false to Tokens.textSecondary, catalog.failure.value!!.byHand to colour())
            press("Update")
            rule.waitUntil(5_000) { rule.waitForIdle(); failed() && catalog.failure.value!!.byHand }
            rule.waitForIdle()
            assertEquals(Tokens.danger, colour())
            assertTrue("its catalog stays", catalog.current?.hasNebula == true)
            fun top(text: String) = rule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top
            assertTrue(top("Nebula") < top("Updated today") && top("Updated today") < top(why) && top(why) < top("Origin"))
        } finally { catalog.current?.close() }
    }

    /** B810 */
    @Test fun `only a repository's address can be saved as the place to look for versions`() {
        val updates = com.nubusoft.replayer.data.AppUpdates(ApplicationProvider.getApplicationContext(), prefs, kotlinx.coroutines.MainScope())
        show { UpdateSection(updates) }
        waitFor("Whoever controls that repository decides what gets installed.")
        val field = rule.onNode(androidx.compose.ui.test.hasSetTextAction())
        fun type(text: String) = field.performTextReplacement(text)
        val save = rule.onNode(hasText("Save"))
        val invalid = rule.onNodeWithText("That isn't the address of a repository. It looks like https://host/owner/repository.")
        save.assertIsNotEnabled()
        invalid.assertDoesNotExist()
        type("http://git.example.org/me/replayer")
        save.assertIsNotEnabled()
        invalid.assertExists()
        type(" https://git.example.org/me/replayer.git/")
        invalid.assertDoesNotExist()
        press("Save")
        rule.waitForIdle()
        assertEquals("https://git.example.org/me/replayer", prefs.updateSource)
        type("https://git.example.org/me")
        invalid.assertExists()
        save.assertIsNotEnabled()
        assertEquals("the stored one stays", "https://git.example.org/me/replayer", prefs.updateSource)
        type("")
        press("Save")
        rule.waitForIdle()
        assertEquals(null, prefs.updateSource)
    }

    /** B987 */
    @Test fun `About shows TMDB's logo and notice with and without a key, below the app's name and no taller`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        Playback.secrets.setTmdbKey(null)
        show { AboutSection() }
        for (key in listOf(null, "k")) {
            rule.runOnIdle { Playback.secrets.setTmdbKey(key) }
            val name = rule.onNodeWithText(context.getString(com.nubusoft.replayer.R.string.version_line, com.nubusoft.replayer.BuildConfig.VERSION_NAME)).fetchSemanticsNode().boundsInRoot
            val logo = rule.onNode(androidx.compose.ui.test.hasContentDescription(context.getString(com.nubusoft.replayer.R.string.tmdb))).assertExists().fetchSemanticsNode().boundsInRoot
            rule.onNodeWithText("This product uses the TMDB API but is not endorsed or certified by TMDB.").assertExists()
            assertEquals("$key", true, logo.top >= name.bottom && logo.height < name.height)
            assertEquals("its shape", 273.42f / 35.52f, logo.width / logo.height, 0.1f)
        }
    }

    /** B490 */
    @Test fun `a licence opens from its entry, scrolls and closes with Back`() {
        show { AboutSection() }
        rule.onNodeWithText("Copyright (c) 2025 peerless2012\nCopyright (c) 2024 peerless2012").assertExists()
        press("Read the licence")
        waitFor("GNU GENERAL PUBLIC LICENSE\n                       Version 3, 29 June 2007")
        rule.waitUntil(5_000) { rule.onAllNodes(isFocused() and hasText("Close")).fetchSemanticsNodes().isNotEmpty() }
        val shown = org.robolectric.shadows.ShadowDialog.getLatestDialog()
        repeat(4) { for (a in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) shown.dispatchKeyEvent(KeyEvent(a, KeyEvent.KEYCODE_DPAD_DOWN)); rule.waitForIdle() }
        rule.onNodeWithText("Version 3, 29 June 2007", substring = true).assertDoesNotExist()
        rule.runOnIdle { (shown as androidx.activity.ComponentDialog).onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        rule.onNodeWithText("Close").assertDoesNotExist()
    }

    /** B403 */
    @Test fun `the servers of a list are 8 apart, and 16 from what isn't one`() {
        val usenet = listOf("One", "Two").map { com.nubusoft.replayer.usenet.UsenetAccount(name = it, host = "news.test", user = "u", password = "p") }
        Playback.secrets.setUsenetAccounts(usenet)
        Playback.secrets.setNetworkServers(listOf("One", "Two").map { NetworkServer(Protocol.SMB, "nas.test", name = it) })
        fun gaps(vararg names: String): List<Int> {
            rule.waitForIdle()
            val boxes = names.map { rule.onNodeWithText(it).fetchSemanticsNode() }
            return boxes.zipWithNext { a, b -> with(a.layoutInfo.density) { (b.positionInRoot.y - a.positionInRoot.y - a.size.height).toDp().value.let(Math::round) } }
        }
        show { UsenetSection() }
        assertEquals(listOf(8, 16), gaps("One · Parallel", "Two · Parallel", "Add Usenet server"))
        val none = mutableStateOf(false)
        show { NetworkServersSection(none) }
        assertEquals(listOf(8, 16), gaps("One · SMB", "Two · SMB", "Add server"))
        val servers = Playback.secrets.networkServers
        rule.runOnIdle { prefs.networkLibrary = servers.map { LibraryFolder(NetworkAddress.parse("net:${it.id}/Films")!!, id = it.name) } }
        show { NetworkLibrarySection({}, explorer) }
        fun row(name: String) = rule.onNodeWithText(name, useUnmergedTree = true).fetchSemanticsNode()
        val chip = rule.onAllNodesWithText("Explore").fetchSemanticsNodes().first()
        val first = maxOf(chip.positionInRoot.y + chip.size.height, row("One / Films").let { it.positionInRoot.y + it.size.height })
        val second = minOf(rule.onAllNodesWithText("Explore").fetchSemanticsNodes().last().positionInRoot.y, row("Two / Films").positionInRoot.y)
        assertEquals(8, with(chip.layoutInfo.density) { (second - first).toDp().value.let(Math::round) })
    }

    /** An arrow as the remote sends it. */
    private fun arrow(code: Int) {
        activity.onActivity { a -> for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) a.dispatchKeyEvent(KeyEvent(action, code)) }
        rule.waitForIdle()
    }

    /** What the remote's focus rings around the text field. */
    private fun field(label: String) = rule.onNode(hasClickAction() and hasAnyDescendant(hasText(label)))

    private fun SemanticsNodeInteraction.focus() {
        performSemanticsAction(SemanticsActions.RequestFocus)
        rule.waitForIdle()
        assertIsFocused()
    }

    @Test fun `the arrows stop at the name between the button and the protocols`() {
        press("Add server")
        rule.onNodeWithText("Add server").focus()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        field("Name").assertIsFocused()
        rule.onNodeWithText("SMB").focus()
        arrow(KeyEvent.KEYCODE_DPAD_UP)
        field("Name").assertIsFocused()
    }

    @Test fun `down from the last field goes to save`() {
        field("Password (leave blank to keep)").focus()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        rule.onNodeWithText("Save").assertIsFocused()
        press("SMB")
        field("Domain").focus()
        arrow(KeyEvent.KEYCODE_DPAD_DOWN)
        rule.onNodeWithText("Save").assertIsFocused()
    }

    /** With B416: at the protocols, on the chosen one. */
    @Test fun `the arrows stop at every line of the form, both ways`() {
        press("SMB")
        val fields = listOf("Server", "Port · 445", "Folder or share", "User", "Password", "Domain")
        rule.onNodeWithText("Add server").focus()
        fun go(code: Int, what: () -> SemanticsNodeInteraction) { arrow(code); what().assertIsFocused() }
        go(KeyEvent.KEYCODE_DPAD_DOWN) { field("Name") }
        go(KeyEvent.KEYCODE_DPAD_DOWN) { rule.onNodeWithText("SMB") }
        for (f in fields) go(KeyEvent.KEYCODE_DPAD_DOWN) { field(f) }
        go(KeyEvent.KEYCODE_DPAD_DOWN) { rule.onNodeWithText("Save") }
        for (f in fields.reversed()) go(KeyEvent.KEYCODE_DPAD_UP) { field(f) }
        go(KeyEvent.KEYCODE_DPAD_UP) { rule.onNodeWithText("SMB") }
        go(KeyEvent.KEYCODE_DPAD_UP) { field("Name") }
        go(KeyEvent.KEYCODE_DPAD_UP) { rule.onNodeWithText("Add server") }
    }

    private fun waitFor(text: String) = rule.waitUntil(5_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    /** B404, B485c: a folder with everything to choose from has six chips, which Spanish or large text make wider than what is left by its name. */
    @Config(qualifiers = "es-rES-w960dp-h540dp-land-television-xhdpi-notouch")
    @Test fun `the name of a folder in the catalog keeps a third of its row at least`() {
        val id = saved!!.id
        val none = NamedFacts(Quality.UNKNOWN, false, false, emptyList(), false)
        titles.save("f", listOf(LibraryFile("net:$id/Films/Old/a/holidays.mkv", 1, null, null, null, none)))
        rule.runOnIdle { prefs.networkLibrary = listOf(LibraryFolder(NetworkAddress.parse("net:$id/Films/Old")!!, id = "f", auto = true, headers = true)) }
        val scale = mutableStateOf(1f)
        show {
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density, scale.value)) { NetworkLibrarySection({}, explorer) }
        }
        val shares = listOf(1f to 100, 1f to 130, 1.3f to 100, 1.3f to 130).map { (system, size) ->
            rule.runOnIdle { scale.value = system; textSize.intValue = size }
            waitFor("Sin reconocer")
            val name = rule.onNodeWithText("NAS / Films / Old", useUnmergedTree = true).fetchSemanticsNode()
            val l = ArrayList<androidx.compose.ui.text.TextLayoutResult>().also { name.config[SemanticsActions.GetTextLayoutResult].action!!(it) }.single()
            l.layoutInput.constraints.maxWidth / rule.onAllNodes(androidx.compose.ui.test.isRoot())[0].fetchSemanticsNode().size.width.toFloat()
        }
        assertTrue("$shares of the screen", shares.all { it > 0.3f })
    }

    /** B934 */
    @Test fun `a folder in the catalog has its row`() {
        assertTrue(rule.onAllNodesWithText("Folders in the catalog").fetchSemanticsNodes().isEmpty())
        val id = saved!!.id
        val folder = LibraryFolder(NetworkAddress.parse("net:$id/Films/Old")!!, id = "f")
        val none = NamedFacts(Quality.UNKNOWN, false, false, emptyList(), false)
        titles.save("f", listOf(LibraryFile("net:$id/Films/Old/a/holidays.mkv", 1, null, null, null, none), LibraryFile("net:$id/Films/Old/Heat.mkv", 1, FoundTitle(MediaType.MOVIE, 1, "Heat", "", null, null, null, null, 0.0, ""), null, null, none)))
        rule.runOnIdle { prefs.networkLibrary = listOf(folder) }
        waitFor("NAS / Films / Old")
        waitFor("1 title · 1 file left out · ")
        press("With the catalog"); press("Read each file")
        assertEquals(listOf(true, true), prefs.networkLibrary.single().let { listOf(it.auto, it.headers) })
        waitFor("Not recognised")
        press("Not recognised"); waitFor("a / holidays.mkv"); press("Close")
        // With only folders in it too.
        rule.runOnIdle { titles.save("f", unread = mapOf("net:$id/Films/Old/a/b" to FailureReason.DENIED)) }
        waitFor("0 titles · 0 files left out · 1 folder not read · ")
        press("Not recognised"); waitFor("a / b/"); press("Close")
        rule.runOnIdle { explorer.seen["f"] = 5 }
        waitFor("5")
        assertTrue("it can be stopped", rule.onAllNodesWithText("Explore").fetchSemanticsNodes().isEmpty() && rule.onAllNodesWithText("Cancel").fetchSemanticsNodes().isNotEmpty())
        rule.runOnIdle { explorer.seen.clear() }
        // The words of F134.
        rule.runOnIdle { titles.failed("f", FailureReason.UNREACHABLE) }
        waitFor(ApplicationProvider.getApplicationContext<Context>().getString(failureText(NetworkFailure(FailureReason.UNREACHABLE))))
        val buttons = rule.onAllNodesWithText("Remove").fetchSemanticsNodes().size
        rule.onAllNodesWithText("Remove")[buttons - 1].performSemanticsAction(SemanticsActions.OnClick)
        waitFor("Remove “Old”?")
        waitFor("Its films and series leave the catalog. What you watched is kept.")
        assertEquals(1, prefs.networkLibrary.size)
        rule.onAllNodesWithText("Remove")[buttons].performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        assertTrue(prefs.networkLibrary.isEmpty() && removed == 1)
    }
}
