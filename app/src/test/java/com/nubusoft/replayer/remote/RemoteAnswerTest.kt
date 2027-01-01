// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.remote

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.R
import com.nubusoft.replayer.ReplayerApp
import com.nubusoft.replayer.addon.Addon
import com.nubusoft.replayer.addon.AddonClient
import com.nubusoft.replayer.addon.AddonTitles
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.FakeAddon
import com.nubusoft.replayer.addon.IdSources
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Kept
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.network.Connections
import com.nubusoft.replayer.network.FailureReason
import com.nubusoft.replayer.network.FakeFiles
import com.nubusoft.replayer.network.FakeTmdb
import com.nubusoft.replayer.network.LibraryFolder
import com.nubusoft.replayer.network.NetworkAddress
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkFailure
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.network.TitleSearch
import com.nubusoft.replayer.player.FileFactsStore
import com.nubusoft.replayer.player.Opening
import com.nubusoft.replayer.themes.ThemeRefused.Fault
import com.nubusoft.replayer.themes.ThemeRefused
import com.nubusoft.replayer.themes.ThemeStore
import com.nubusoft.replayer.ui.Themes
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** What the page's server answers to what is sent to it. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36], qualifiers = "en-rUS")
class RemoteAnswerTest {
    // Not started: that would take the test keys and the catalog that a debug build may carry.
    private val app = ReplayerApp().also { app ->
        val context = ApplicationProvider.getApplicationContext<Context>()
        android.content.ContextWrapper::class.java.getDeclaredMethod("attachBaseContext", Context::class.java).apply { isAccessible = true }(app, context)
        fun set(name: String, value: Any) = ReplayerApp::class.java.getDeclaredField(name).apply { isAccessible = true }.set(app, value)
        val prefs = UserPrefs(context.getSharedPreferences("settings-test", Context.MODE_PRIVATE))
        set("userPrefs", prefs)
        set("updates", com.nubusoft.replayer.data.AppUpdates(context, prefs, MainScope()))
        set("themes", ThemeStore(context, prefs, File(context.cacheDir, "themes-test")))
        set("catalog", CatalogStore(context.filesDir, "test", MainScope()))
        Kept.init(context.cacheDir) { 1L shl 30 }
    }
    private val server by lazy {
        Playback.secrets = Secrets(app.getSharedPreferences("secrets-test", Context.MODE_PRIVATE))
        RemoteConfigServer.start(app, secure = false, java.net.InetAddress.getByName("127.0.0.1"))
    }

    @After fun stop() = server.stop()

    private val key get() = RemoteConfigServer::class.java.getDeclaredField("key").apply { isAccessible = true }.get(server)

    private fun send(body: String): Pair<Int, String> {
        val http = URL("http://127.0.0.1:${server.listeningPort}/api/settings").openConnection() as HttpURLConnection
        http.setRequestProperty("Authorization", "Bearer $key")
        http.requestMethod = "POST"
        http.setRequestProperty("Content-Type", "application/json")
        http.doOutput = true
        http.outputStream.use { it.write(body.toByteArray()) }
        // Its connection doesn't stay open: the server takes six from one device.
        try {
            return http.responseCode to if (http.responseCode == 200) "" else JSONObject(http.errorStream.reader().readText()).getString("error")
        } finally { http.disconnect() }
    }

    /** F25 */
    @Test fun `what is of the wrong kind is refused, not converted`() {
        for ((body, why) in listOf(
            """{"theme": "noir"}""" to "theme must be an object",
            """{"theme": {"id": 1}}""" to "Invalid field: theme.id",
            """{"catalog": {"refresh": "true"}}""" to "Invalid field: catalog.refresh",
            """{"catalog": {"importUrl": 1}}""" to "Invalid field: catalog.importUrl",
            """{"tmdb": {"key": 1}}""" to "Invalid field: tmdb.key",
            """{"debrid": {"TORBOX": true}}""" to "Invalid field: debrid.TORBOX",
            """{"subtitles": {"text": null}}""" to "Invalid field: subtitles.text",
        )) assertEquals(body, 400 to why, send(body))
        assertEquals(200 to "", send("""{"tmdb": {"key": ""}, "catalog": {"refresh": false}}"""))
    }

    /** B993, F190 */
    @Test fun `Trakt is there when the build has it, and is told what to do`() {
        fun settings() = JSONObject(raw("GET /api/settings HTTP/1.1", "Host: 127.0.0.1:${server.listeningPort}", "Authorization: Bearer $key").substringAfter("\r\n\r\n").let { it.substring(it.indexOf('{'), it.lastIndexOf('}') + 1) })
        assertFalse(settings().has("trakt"))
        assertEquals(400 to "Invalid field: trakt.action", send("""{"trakt": {"action": "link"}}"""))
        val d = com.nubusoft.replayer.trakt.Device(tokens = null)
        val trakt = com.nubusoft.replayer.trakt.Trakt(d.api, d.sync, d.queue, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined), {}, monotonicMs = { 0 }, sleep = { Thread.sleep(60_000) })
        ReplayerApp::class.java.getDeclaredField("trakt").apply { isAccessible = true }.set(app, trakt)
        assertEquals("unlinked", settings().getJSONObject("trakt").getString("state"))
        for (bad in listOf("\"erase\"", "1", "null")) assertEquals(bad, 400 to "Invalid field: trakt.action", send("""{"trakt": {"action": $bad}}"""))
        assertEquals("one that doesn't fit changes nothing", 200 to "", send("""{"trakt": {"action": "unlink"}}"""))
        assertEquals(200 to "", send("""{"trakt": {"action": "link"}}"""))
        val end = System.nanoTime() + 5_000_000_000
        while (trakt.state.value !is com.nubusoft.replayer.trakt.TraktState.Code) { check(System.nanoTime() < end); Thread.sleep(5) }
        settings().getJSONObject("trakt").let { assertEquals(listOf("code", "ABCD1234", "https://auth.trakt.tv/activate"), listOf("state", "code", "url").map(it::getString)) }
        assertEquals(200 to "", send("""{"trakt": {"action": "cancel"}}"""))
        assertEquals("unlinked", settings().getJSONObject("trakt").getString("state"))
    }

    /** B994: the page with the code stays behind Trakt's. */
    @Test fun `Trakt's address opens in a new tab`() {
        val page = RemotePage.html(app, "en")
        assertTrue(page.contains("el('a', {className: 'button', href: t.url, target: '_blank', rel: 'noopener noreferrer'}, \"Open Trakt\")"))
        assertFalse("a script doesn't open addresses", Regex("""[^\w.]open\(|window\.open|location\.(href|assign|replace)|location\s*=[^=]""").containsMatchIn(page))
        assertEquals("the other link is the theme's file", listOf("t.url", "url"), Regex("href: ([\\w.]+)").findAll(page).map { it.groupValues[1] }.toList())
    }

    /** B810 */
    @Test fun `another repository to look in is kept, and none is the official one`() {
        assertEquals(200 to "", send("""{"app": {"updateSource": "https://git.example.org/me/replayer/"}}"""))
        assertEquals("https://git.example.org/me/replayer", app.userPrefs.updateSource)
        val why = "That isn't the address of a repository. It looks like https://host/owner/repository."
        assertEquals(400 to why, send("""{"app": {"updateSource": "https://git.example.org/me"}}"""))
        assertEquals("the stored one stays", "https://git.example.org/me/replayer", app.userPrefs.updateSource)
        assertEquals(200 to "", send("""{"app": {"updateSource": ""}}"""))
        assertEquals(null, app.userPrefs.updateSource)
    }

    /** B485b, F28 */
    @Test fun `the text size is one of its four`() {
        for (bad in listOf("90", "\"115\"", "null", "115.5")) assertEquals(bad, 400 to "Invalid field: app.textSize", send("""{"app": {"textSize": $bad}}"""))
        assertEquals(200 to "", send("""{"app": {"textSize": 115}}"""))
        assertEquals(115, app.userPrefs.textSize)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertEquals(115, com.nubusoft.replayer.ui.textSize.intValue)
        com.nubusoft.replayer.ui.textSize.intValue = 100
    }

    /** F14, F15 */
    @Config(qualifiers = "es-rES")
    @Test fun `a refusal says why in the app's language`() {
        for ((body, why) in listOf(
            "{" to "La solicitud no es JSON válido",
            """{"app": {"updateSource": "http://git.example.org/me/replayer"}}""" to "Eso no es la dirección de un repositorio. Tiene esta forma: https://servidor/usuario/repositorio.",
            """{"app": {"updateSource": null}}""" to "Campo no válido: app.updateSource",
            """{"app": 1}""" to "app debe ser un objeto",
            """{"app": {"diskLimit": 1}}""" to "Campo no válido: app.diskLimit",
            """{"check": {"service": "TMDB"}}""" to "No hay ninguna clave guardada",
            """{"catalog": {"refresh": true}}""" to "Añade primero el addon",
            """{"catalog": {"importUrl": "https://a.test/a.zip"}}""" to "Acepta primero el aviso del catálogo",
            """{"catalog": {"importUrl": "http://a.test/a.zip", "acceptNotice": true}}""" to "No se ha podido importar Nebula",
            """{"usenet": [{}]}""" to "Cuenta Usenet no válida. Introduce la contraseña para datos nuevos o modificados.",
        )) assertEquals(body, 400 to why, send(body))
        java.net.Socket("127.0.0.1", server.listeningPort).use {
            it.getOutputStream().write("POST /api/settings HTTP/1.1\r\nHost: 127.0.0.1:${server.listeningPort}\r\nAuthorization: Bearer $key\r\n\r\n".toByteArray())
            val answer = it.getInputStream().reader().readText()
            assertTrue(answer, answer.startsWith("HTTP/1.1 400") && "Solicitud demasiado grande o sin longitud" in answer)
        }
    }

    /** F15: nothing listens at that address. */
    @Test fun `a failed import says why in safe words`() {
        assertEquals(400 to "Nebula import failed. The address didn't answer", send("""{"catalog": {"importUrl": "https://127.0.0.1:1/a.zip", "acceptNotice": true}}"""))
        val full = java.io.IOException("typed.test", android.system.ErrnoException("write", android.system.OsConstants.ENOSPC))
        assertEquals(com.nubusoft.replayer.nebula.ImportReason.SPACE, com.nubusoft.replayer.nebula.importReason(full))
    }

    /** F15: and the reason is only logged by its kind. */
    @Config(qualifiers = "es-rES")
    @Test fun `what goes wrong inside is said in the app's language too`() {
        server
        ReplayerApp::class.java.getDeclaredField("userPrefs").apply { isAccessible = true }.set(app, null)
        assertEquals(500 to "Error interno", send("""{"app": {"updateCheck": true}}"""))
    }

    private fun page(phone: String): String {
        val http = URL("http://127.0.0.1:${server.listeningPort}/").openConnection() as HttpURLConnection
        http.setRequestProperty("Accept-Language", phone)
        return http.inputStream.reader().readText()
    }

    /** F19 */
    @Config(qualifiers = "es-rES")
    @Test fun `the page is in the app's language, not the phone's`() {
        val es = page(phone = "en-US")
        assertTrue("lang=\"es\"" in es && "Cargando…" in es && "\"Reproducción\"" in es)
        assertFalse("Loading…" in es || "\"Playback\"" in es)
    }

    /** F19 */
    @Test fun `in English nothing of it is left in Spanish`() {
        val en = page(phone = "es-ES")
        assertTrue("lang=\"en\"" in en && "Loading…" in en && "\"Playback\"" in en)
        // The languages' own names stay in their language.
        val left = Regex("\"[^\"\n]*[áéíóúñ¿¡«][^\"\n]*\"|'[^'\"\n]*[áéíóúñ¿¡«][^'\"\n]*'").findAll(en).map { it.value }.toSet() - "\"Español (España)\""
        assertEquals(emptySet<String>(), left)
    }

    /** F9: what is refused without a reason of its own (an address or a method the server doesn't have) isn't an internal error. */
    @Test fun `the page tells a refusal from an error inside`() {
        assertTrue("(r.status < 500 ? \"Request refused\" : \"Internal error\")" in page("en"))
    }

    @Test fun `the page names every opening`() {
        val names = page("en").substringAfter("const OPENINGS = {").substringBefore("};")
        for (o in Opening.entries) assertTrue(o.id, "${o.id}: \"" in names)
    }

    @Test fun `the page knows every value of a theme`() {
        val page = page("en")
        for (t in Themes) for (name in pageTheme(t).keys) assertTrue(name, "var($name)" in page)
    }

    /** F10 */
    @Test fun `an address from outside the home gets no answer at all`() {
        class From(private val address: String) : java.net.Socket() {
            val said = java.io.ByteArrayOutputStream()
            var closed = false
            override fun getInetAddress(): java.net.InetAddress = java.net.InetAddress.getByName(address)
            override fun getInputStream() = "GET / HTTP/1.1\r\nHost: 127.0.0.1:${server.listeningPort}\r\nConnection: close\r\n\r\n".byteInputStream()
            override fun getOutputStream() = said
            override fun isClosed() = closed
            override fun close() { closed = true }
        }
        fun ask(address: String) = From(address).also { server.createClientHandler(it, it.getInputStream()).run() }
        assertTrue(ask("192.168.0.1").said.toString().startsWith("HTTP/1.1 200"))
        val stranger = ask("192.0.2.8")
        assertEquals("" to true, stranger.said.toString() to stranger.closed)
    }

    /** What [request] is answered with, whole: HttpURLConnection sets some of these headers by itself. */
    private fun raw(vararg request: String): String = java.net.Socket("127.0.0.1", server.listeningPort).use { s ->
        s.getOutputStream().write((request.toList() + "Connection: close" + "" + "").joinToString("\r\n").toByteArray())
        s.getInputStream().reader().readText()
    }

    /** F12b */
    @Test fun `only what the page's own address asks for is answered`() {
        val port = server.listeningPort
        val get = "GET /api/settings HTTP/1.1"
        val bearer = "Authorization: Bearer $key"
        assertTrue(raw(get, "Host: 127.0.0.1:$port", bearer).startsWith("HTTP/1.1 200"))
        assertTrue(raw(get, "Host: 127.0.0.1:$port", "Origin: http://127.0.0.1:$port", bearer).startsWith("HTTP/1.1 200"))
        // The right key doesn't help, and a wrong one isn't looked at.
        for (foreign in listOf(
            listOf("Host: evil.test:$port", bearer), listOf("Host: 127.0.0.1", bearer), listOf("Host: localhost:$port", bearer), listOf("Host: evil.test:$port"),
            listOf("Host: 127.0.0.1:$port", "Origin: https://evil.test", bearer), listOf("Host: 127.0.0.1:$port", "Origin: null", bearer), listOf("Host: 127.0.0.1:$port", "Origin: https://127.0.0.1:$port", bearer),
        )) {
            val said = raw(get, *foreign.toTypedArray())
            assertTrue("$foreign".replace(key.toString(), "key"), said.startsWith("HTTP/1.1 403"))
            assertEquals("", said.substringAfter("\r\n\r\n"))
        }
        assertTrue(raw(get, bearer).startsWith("HTTP/1.1 400"))
    }

    /** F12b */
    @Test fun `every answer carries the headers, and the page only runs its own`() {
        val host = "Host: 127.0.0.1:${server.listeningPort}"
        for (request in listOf(arrayOf("GET / HTTP/1.1", host), arrayOf("GET /api/settings HTTP/1.1", host), arrayOf("GET /other HTTP/1.1", host), arrayOf("GET / HTTP/1.1"))) {
            val said = raw(*request)
            for (header in listOf("Cache-Control: no-store", "X-Content-Type-Options: nosniff", "Referrer-Policy: no-referrer", "Cross-Origin-Resource-Policy: same-origin", "Content-Security-Policy: default-src 'none';"))
                assertTrue("${request.first()}: $header", "\r\n$header" in said)
        }
        val page = raw("GET / HTTP/1.1", host)
        for (tag in listOf("script", "style")) {
            assertEquals(tag, 1, Regex("<$tag[^>]*>").findAll(page).count())
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(page.substringAfter("<$tag>").substringBefore("</$tag>").toByteArray())
            assertTrue(tag, "$tag-src 'sha256-${java.util.Base64.getEncoder().encodeToString(hash)}';" in page.substringBefore("\r\n\r\n"))
        }
        assertFalse("a style attribute would be blocked", Regex(" style=\"| on[a-z]+=\"|javascript:").containsMatchIn(page.substringAfter("</style>")))
    }

    /** F12b */
    @Test fun `it listens on its own address alone, and on none without a network`() {
        val socket = fi.iki.elonen.NanoHTTPD::class.java.getDeclaredField("myServerSocket").apply { isAccessible = true }.get(server) as java.net.ServerSocket
        assertEquals("127.0.0.1", socket.inetAddress.hostAddress)
        RemoteConfigServer.start(app, secure = false, address = null).let { assertNull(it.url); assertFalse(it.wasStarted()); it.stop() }
    }

    /** F29 */
    @Test fun `a refused theme says why in the page's language`() {
        val (code, why) = send("""{"theme": {"import": "not a theme"}}""")
        assertEquals(400, code)
        assertEquals(app.themes.explain(ThemeRefused(Fault.NOT_JSON), "en"), why)
        assertTrue(why != app.themes.explain(ThemeRefused(Fault.NOT_JSON), "es"))
    }

    private fun ask(): JSONObject = (URL("http://127.0.0.1:${server.listeningPort}/api/settings").openConnection() as HttpURLConnection).run {
        setRequestProperty("Authorization", "Bearer $key")
        JSONObject(inputStream.reader().readText())
    }

    private fun check(server: String, accept: String? = null): JSONObject = (URL("http://127.0.0.1:${this.server.listeningPort}/api/settings").openConnection() as HttpURLConnection).run {
        setRequestProperty("Authorization", "Bearer $key")
        setRequestProperty("Content-Type", "application/json")
        requestMethod = "POST"
        doOutput = true
        outputStream.use { it.write(JSONObject().put("check", JSONObject().put("network", JSONObject(server)).putOpt("accept", accept)).toString().toByteArray()) }
        JSONObject(inputStream.reader().readText()).getJSONObject("networkCheck")
    }

    /** F16, F17, F26, F28, F30 */
    @Test fun `the page's list of addons is the list, and never says an address`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val fake = FakeAddon(pages = arrayOf("manifest.json" to FakeAddon.MANIFEST.replaceFirst("{", """{"logo": "https://addon.test/logo.png", """)))
        val other = FakeAddon("https://other.test/0ther", "manifest.json" to FakeAddon.MANIFEST.replace("Good test addon", "Other"))
        val client = AddonClient("test") { url, headers -> (if (url.startsWith(fake.address)) fake else other).get(url, headers) }
        val addons = Addons({ Playback.secrets }, client, { on -> AddonTitles(File(app.cacheDir, "remote-addons.sqlite"), client, on, IdSources(hasKey = { false }, tmdb = { null })) }, { logo, atHome -> "aa".takeIf { logo == "https://addon.test/logo.png" && !atHome } })
        Addons.shared = addons
        try {
            server
            assertEquals(400 to "Accept the catalog notice first", send("""{"addons": [{"address": "${fake.address}/manifest.json"}]}"""))
            assertEquals(200 to "", send("""{"addons": [{"address": "${fake.address}/manifest.json"}], "catalog": {"acceptNotice": true}}"""))
            val first = addons.all.single()
            fun refused(body: String, why: String) {
                assertEquals(body, 400 to why, send(body))
                assertEquals("nothing is saved", listOf(first), addons.all)
            }
            fun own(a: Addon) = """{"id": "${a.id}", "enabled": true, "off": []}"""
            refused("""{"addons": 1}""", "Invalid field: addons")
            refused("""{"addons": ["a"]}""", "Invalid field: addons")
            refused("""{"addons": [{"id": "x"}]}""", "Invalid field: addons.id")
            refused("""{"addons": [{"id": "${first.id}", "off": ["all"]}]}""", "Invalid field: addons.off")
            refused("""{"addons": [${own(first)}, ${own(first)}]}""", "Invalid field: addons.id")
            refused("""{"addons": [${own(first)}, {}]}""", "Invalid field: addons.address")
            for ((address, reason) in listOf("http://a.test/manifest.json" to R.string.addon_error_address, "${fake.address}/manifest.json" to R.string.addon_error_already, "https://other.test/none/manifest.json" to R.string.addon_error_unreachable))
                refused("""{"addons": [${own(first)}, {"address": "$address"}]}""", app.getString(R.string.provider_add_failed, app.getString(reason)))
            assertEquals(200 to "", send("""{"addons": [{"address": "stremio://other.test/0ther/manifest.json"}, {"id": "${first.id}", "enabled": false, "off": ["files"], "name": "Mine"}]}"""))
            assertEquals(listOf("Other", "Good test addon"), addons.all.map { it.manifest.name })
            for ((i, hidden) in com.nubusoft.replayer.addon.HostileAnswerTest.HIDDEN.withIndex()) {
                other.pages["$i/manifest.json"] = hidden
                assertEquals(400 to app.getString(R.string.provider_add_failed, app.getString(R.string.addon_error_manifest)), send("""{"addons": [{"address": "${other.address}/$i/manifest.json"}]}"""))
            }
            assertEquals(2, addons.all.size)
            assertEquals(first.copy(enabled = false, off = setOf(Part.FILES)), addons.all[1])
            val doc = ask()
            assertFalse("k3y" in doc.toString() || "0ther" in doc.toString())
            val said = doc.getJSONArray("addons").getJSONObject(1)
            assertEquals(listOf(first.id, "stremio", "Good test addon", "Titles and files.", "addon.test", "data:image/png;base64,aa", """["titles","files","rows"]""", """["files"]""", "false", "false", "false"),
                listOf("id", "kind", "name", "description", "host", "logo", "gives", "off", "enabled", "needsTmdb", "refused").map { said.get(it).toString().replace("\\/", "/") })
            // Set up again: another address, the same addon.
            fake.pages["new/manifest.json"] = FakeAddon.MANIFEST
            assertEquals(200 to "", send("""{"addons": [{"id": "${first.id}", "address": "${fake.address}/new/manifest.json"}]}"""))
            assertEquals(listOf(first.id to "${fake.address}/new"), addons.all.map { it.id to it.address })
            assertEquals(false to setOf(Part.FILES), addons.all.single().let { it.enabled to it.off })
            fun checked() = JSONObject(answer("""{"check": {"addon": "${first.id}"}}""")).getJSONArray("checked").getJSONObject(0).let { it.getString("service") to it.getString("result") }
            addons.save(addons.all.map { it.copy(enabled = true) })
            assertEquals("Good test addon" to "OK", checked())
            fake.pages["new/manifest.json"] = "{"
            assertEquals("Good test addon" to "REFUSED", checked())
            fake.pages["new/manifest.json"] = null
            assertEquals("Good test addon" to "UNKNOWN", checked())
            addons.save(addons.all.map { it.copy(enabled = false) })
            fake.asked.clear()
            assertEquals("off, it is asked for nothing (F7)", 400 to "Invalid field: check.addon.enabled", send("""{"check": {"addon": "${first.id}"}}"""))
            assertEquals(emptyList<String>(), fake.asked)
            assertEquals(400 to "Invalid field: check.addon", send("""{"check": {"addon": "x"}}"""))
            assertEquals(200 to "", send("""{"addons": []}"""))
            assertTrue(addons.all.isEmpty())
        } finally {
            Addons.shared = null
            addons.titles.close()
        }
    }

    private fun answer(body: String): String = (URL("http://127.0.0.1:${server.listeningPort}/api/settings").openConnection() as HttpURLConnection).run {
        setRequestProperty("Authorization", "Bearer $key")
        setRequestProperty("Content-Type", "application/json")
        requestMethod = "POST"
        doOutput = true
        outputStream.use { it.write(body.toByteArray()) }
        inputStream.reader().readText()
    }

    /** F50: NanoHTTPD's own way leaves what passes 1 KB in a file. */
    @Test fun `what is sent never reaches the disk, and is read as UTF-8`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val before = File(System.getProperty("java.io.tmpdir")!!).list().orEmpty().toSet()
        val name = "Año " + "x".repeat(90)
        val servers = List(12) { """{"name": "$name$it", "protocol": "ftp", "host": "nas$it.test", "user": "u", "password": "secret"}""" }.joinToString()
        assertEquals(200 to "", send("""{"network": [$servers]}"""))
        assertEquals("${name}0", Playback.secrets.networkServers.first().name)
        assertEquals(emptyList<String>(), File(System.getProperty("java.io.tmpdir")!!).list().orEmpty().filter { it !in before && it.startsWith("NanoHTTPD") })
    }

    @Test fun `no one keeps it busy, with many connections or a slow one`() {
        server.requestMs = 700
        fun open() = java.net.Socket("127.0.0.1", server.listeningPort).apply { soTimeout = 4_000 }
        val many = List(MAX_CONNECTIONS_EACH) { open() }
        Thread.sleep(200)
        open().use { assertEquals("one too many", -1, it.getInputStream().read()) }
        // A byte now and then, for ever.
        val slow = many.first()
        val closed = runCatching { repeat(40) { slow.getOutputStream().write('a'.code); Thread.sleep(100) } }.isFailure
        assertTrue("cut in the middle", closed)
        many.forEach { it.close() }
        Thread.sleep(200)
        assertEquals("room again", 200, send("{}").first)
    }

    /** F16 */
    @Test fun `a new Origin key and a new Usenet login are shown to their services, and no answer is no refusal`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val news = java.net.ServerSocket(0, 5, java.net.InetAddress.getByName("127.0.0.1"))
        val account = """{"name": "News", "host": "127.0.0.1", "port": ${news.localPort}, "user": "u", "password": "p", "connections": 2, "role": "parallel", "enabled": true}"""
        // It hangs up: no clear answer, so it is saved.
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val answering = kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) { news.accept().close(); asked.incrementAndGet() } } }
        try {
            assertEquals(200, send("""{"usenet": [$account]}""").first)
            assertEquals("News", Playback.secrets.usenetAccounts.single().name)
            assertTrue("asked", asked.get() > 0)
        } finally { news.close() }
        answering.join(2_000)
        app.userPrefs.catalogNotice = true
        // Origin must be https: nothing listens there, which is no refusal either.
        assertEquals(200, send("""{"origin": {"url": "https://127.0.0.1:1", "key": "k", "enabled": true, "nebula": false}}""").first)
        assertTrue(Playback.secrets.hasOriginKey())
    }

    /** F16 */
    @Test fun `an Origin key or a Usenet login that is refused saves nothing of the document`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        app.userPrefs.catalogNotice = true
        val before = app.userPrefs.preferAtmos to app.userPrefs.preferRemux
        val asked = ArrayList<String>()
        val account = """{"name": "News", "host": "news.test", "port": 563, "user": "u", "password": "p", "connections": 2, "role": "parallel", "enabled": true}"""
        val origin = """"origin": {"url": "https://origin.test", "key": "k", "enabled": true, "nebula": true}"""
        val playback = """"playback": {"preferAtmos": ${!before.first}}"""
        for ((refuses, body) in listOf("Origin" to "{$origin, $playback}", "News" to """{$origin, "usenet": [$account], $playback}""")) {
            server.askOrigin = { asked += "Origin"; if (refuses == "Origin") com.nubusoft.replayer.data.ServiceCheck.REFUSED else com.nubusoft.replayer.data.ServiceCheck.OK }
            server.askUsenet = { asked += it.name; com.nubusoft.replayer.data.ServiceCheck.REFUSED }
            assertEquals(400, send(body).first)
            assertEquals(listOf(false, "", 0, before.first), listOf(Playback.secrets.hasOriginKey(), Playback.secrets.originUrl, Playback.secrets.usenetAccounts.size, app.userPrefs.preferAtmos))
        }
        assertEquals(listOf("Origin", "Origin", "News"), asked)
    }

    /** F42 */
    @Test fun `an Origin whose key can't be read isn't in the page, and Nebula is switched without it`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        app.getSharedPreferences("secrets-test", Context.MODE_PRIVATE).edit().putString("catalogSettings", """{"url": "https://origin.test", "enabled": true, "nebula": true}""").commit()
        server
        for (on in listOf(false, true)) {
            val origin = ask().getJSONObject("origin")
            assertEquals(listOf("", false, false), listOf(origin.get("url"), origin.get("enabled"), origin.get("hasKey")))
            assertEquals(200 to "", send(JSONObject().put("origin", origin.put("nebula", on)).toString()))
            assertEquals(on, Playback.secrets.nebulaEnabled)
        }
    }

    /** B408 */
    @Test fun `what was saved while off is asked about when it is switched on, and stays off if refused`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        var says = com.nubusoft.replayer.data.ServiceCheck.REFUSED
        val asked = ArrayList<String>()
        server.askOrigin = { asked += "Origin"; says }
        server.askUsenet = { asked += "${it.name} ${it.password}"; says }
        val secrets = Playback.secrets
        app.userPrefs.catalogNotice = true
        fun origin(on: Boolean, key: String = "") = send("""{"origin": {"url": "https://origin.test", $key "enabled": $on, "nebula": false}}""")
        assertEquals(200, origin(false, """"key": "k",""").first)
        val news = com.nubusoft.replayer.usenet.UsenetAccount(name = "News", host = "news.test", user = "u", password = "p", enabled = false)
        secrets.setUsenetAccounts(listOf(news))
        fun usenet(on: Boolean) = send("""{"usenet": [{"id": "${news.id}", "name": "News", "host": "news.test", "port": 563, "user": "u", "connections": 40, "role": "parallel", "enabled": $on}]}""")
        assertEquals(200, usenet(false).first)
        assertEquals("off, nobody is asked", emptyList<String>(), asked)
        assertEquals(listOf(400, 400), listOf(origin(true).first, usenet(true).first))
        assertEquals(listOf("Origin", "News p"), asked)
        assertEquals(listOf(false, false, true), listOf(secrets.originEnabled, secrets.usenetAccounts.single().enabled, secrets.hasOriginKey()))
        says = com.nubusoft.replayer.data.ServiceCheck.UNKNOWN
        assertEquals(listOf(200, 200), listOf(origin(true).first, usenet(true).first))
        assertEquals(listOf(true, true), listOf(secrets.originEnabled, secrets.usenetAccounts.single().enabled))
        // F17: sent empty they don't change.
        assertEquals(200, origin(true, """"key": "",""").first)
        assertEquals(200, send("""{"usenet": [{"id": "${news.id}", "name": "News", "host": "news.test", "port": 563, "user": "u", "password": "", "connections": 40, "role": "parallel", "enabled": true}]}""").first)
        assertEquals(listOf(true, "p"), listOf(secrets.hasOriginKey(), secrets.usenetAccounts.single().password))
        asked.clear()
        assertEquals(listOf(200, 200), listOf(origin(true).first, usenet(true).first))
        assertEquals("already on", emptyList<String>(), asked)
    }

    /** F28, B912, B931 */
    @Test fun `a server is checked as typed, once its certificate is accepted, and nothing is saved`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        val made = RemoteConfigServer.certificate()
        val asked = ArrayList<String>()
        val dav = object : fi.iki.elonen.NanoHTTPD("127.0.0.1", 0) {
            override fun serve(session: IHTTPSession): Response {
                asked += "${session.headers["authorization"]}"
                session.inputStream.skip(session.headers["content-length"]?.toLong() ?: 0)
                if (session.headers["authorization"] != "Basic dTpw") return newFixedLengthResponse(Response.Status.UNAUTHORIZED, MIME_PLAINTEXT, "")
                val self = """<d:multistatus xmlns:d="DAV:"><d:response><d:href>/</d:href><d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response></d:multistatus>"""
                return newFixedLengthResponse(Response.Status.MULTI_STATUS, "application/xml", self)
            }
        }
        dav.makeSecure(RemoteConfigServer.sslServerSocketFactory(made), null)
        dav.start(5_000, true)
        fun typed(password: String) = """{"name": "NAS", "protocol": "webdav", "host": "127.0.0.1", "port": ${dav.listeningPort}, "user": "u", "password": "$password"}"""
        try {
            val asks = check(typed("p"))
            val shown = java.security.MessageDigest.getInstance("SHA-256").digest(made.second.encoded).joinToString(":") { "%02X".format(it) }
            assertEquals("TLS" to shown, asks.getString("kind") to asks.getString("fingerprint"))
            assertEquals("network_error_changed", check(typed("p"), "00$shown").getString("reason"))
            assertTrue(asked.isEmpty())
            assertTrue(check(typed("p"), shown).run { isNull("reason") && isNull("message") })
            assertEquals("network_error_signin" to "User or password not accepted.", check(typed("no"), shown).let { it.getString("reason") to it.getString("message") })
            assertTrue(Playback.secrets.networkServers.isEmpty())
            // F25: only what was shown of that very server is accepted, and then kept.
            fun save(accept: String, host: String = "127.0.0.1") = send("""{"network": [${JSONObject(typed("p")).put("host", host).put("accept", accept)}]}""")
            for (other in listOf("", "00$shown", "sha256:" + shown.replace(":", "").lowercase())) assertEquals(400 to "Invalid field: network", save(other))
            assertEquals(400 to "Invalid field: network", save(shown, "localhost"))
            assertTrue(Playback.secrets.networkServers.isEmpty())
            assertEquals(200 to "", save(shown))
            Playback.secrets.networkServers.single().run { assertEquals("sha256:" + shown.replace(":", "").lowercase(), trusted); assertTrue(check(JSONObject(typed("")).put("id", id).toString()).isNull("reason")) }
            // One that is saved, with what it doesn't send.
            assertEquals(200 to "", send("""{"network": [${typed("p")}]}"""))
            val saved = Playback.secrets.networkServers.single()
            Playback.secrets.trust(saved, "sha256:" + shown.replace(":", "").lowercase())
            assertTrue(check(JSONObject(typed("")).put("id", saved.id).toString()).isNull("reason"))
        } finally {
            dav.stop()
        }
        for (wrong in listOf("""{"network": 1}""", """{"network": {}}""")) assertEquals(400 to "Invalid field: check.network", send("""{"check": $wrong}"""))
    }

    /** F20, F25, B932 */
    @Test fun `the user's servers are given without their password and taken whole`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        assertEquals(200 to "", send("""{"network": [{"name": "NAS", "protocol": "webdav", "host": "nas.test", "user": "u", "password": "secret"}]}"""))
        val saved = Playback.secrets.networkServers.single()
        val trusted = "sha256:" + "ab".repeat(32)
        assertEquals("secret", saved.password)
        Playback.secrets.trust(saved, trusted)
        val given = ask().getJSONArray("network")
        assertFalse("secret" in given.toString())
        assertEquals(saved.id, given.getJSONObject(0).getString("id"))
        assertEquals(200 to "", send("""{"network": [{"id": "${saved.id}", "name": "Attic", "protocol": "webdav", "host": "nas.test", "user": "u"}]}"""))
        assertEquals(listOf("Attic", "secret", trusted), Playback.secrets.networkServers.single().let { listOf(it.name, it.password, it.trusted) })
        // F17: sent empty it doesn't change.
        assertEquals(200 to "", send("""{"network": [{"id": "${saved.id}", "name": "Attic", "protocol": "webdav", "host": "nas.test", "user": "u", "password": ""}]}"""))
        assertEquals("secret", Playback.secrets.networkServers.single().password)
        // F25: only a real true forgets it.
        fun forget(what: String) = send("""{"network": [{"id": "${saved.id}", "name": "Attic", "protocol": "webdav", "host": "nas.test", "user": "u", "forgetTrust": $what}]}""")
        assertEquals(400 to "Invalid field: network", forget("\"true\""))
        assertEquals(200 to "", forget("false"))
        assertEquals(trusted, Playback.secrets.networkServers.single().trusted)
        assertEquals(200 to "", forget("true"))
        assertEquals("secret" to null, Playback.secrets.networkServers.single().let { it.password to it.trusted })
        Playback.secrets.trust(Playback.secrets.networkServers.single(), trusted)
        // A server elsewhere never gets the password of this one.
        assertEquals(200 to "", send("""{"network": [{"id": "${saved.id}", "name": "Attic", "protocol": "webdav", "host": "other.test", "user": "u"}]}"""))
        assertEquals("" to null, Playback.secrets.networkServers.single().let { it.password to it.trusted })
        for (wrong in listOf("{}", "[{}]", """[{"protocol": "gopher", "host": "a"}]""", """[{"protocol": "sftp", "host": "a"}]""")) {
            assertEquals(wrong, 400 to "Invalid field: network", send("""{"network": $wrong}"""))
        }
        // They stay there encrypted.
        val stored = app.getSharedPreferences("secrets-test", Context.MODE_PRIVATE).getString("network", null)!!
        assertFalse("other.test" in stored || "secret" in stored)
        assertEquals("Attic", Secrets(app.getSharedPreferences("secrets-test", Context.MODE_PRIVATE)).networkServers.single().name)
        assertEquals(200 to "", send("""{"network": []}"""))
        assertTrue(Playback.secrets.networkServers.isEmpty())
    }

    /** B933, F25, F28: the favourites and the folders in the catalog, as F139 writes them, with how each is going */
    @Test fun `the folders of the servers are managed from the page`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        server
        val context = ApplicationProvider.getApplicationContext<Context>()
        FileFactsStore.init(context)
        val prefs = app.userPrefs
        Playback.secrets.setNetworkServers(listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a", name = "NAS")))
        val files = FakeFiles(mapOf("Films/Heat (1995).mkv" to ByteArray(1), "Films/Old: 1/holidays.mkv" to ByteArray(1)))
        val tmdb = FakeTmdb(FakeTmdb.film(949, "Heat", "1995-12-15"))
        val scope = MainScope()
        val titles = NetworkTitles(File(context.cacheDir, "network-page.sqlite").apply { delete() })
        val explorer = NetworkExplorer(scope, prefs, titles, { Playback.secrets.networkServers }, { TitleSearch("en-US", tmdb::ask) }, { _, _ -> null }, {}, Connections { _, _ -> files })
        NetworkExplorer.shared = explorer
        fun settle() {
            val end = System.currentTimeMillis() + 10_000
            do { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) } while (explorer.seen.isNotEmpty() && System.currentTimeMillis() < end)
            assertTrue(explorer.seen.isEmpty())
        }
        try {
            explorer.start(null)
            assertEquals(200 to "", send("""{"networkFavourites": [{"server": "a", "path": "Films/Old%3A 1"}, {"server": "a", "path": "Films"}, {"server": "a", "path": "Films"}]}"""))
            assertEquals(listOf("net:a/Films/Old%3A 1", "net:a/Films"), prefs.networkFavourites.map { it.toString() })
            assertEquals("""[{"server":"a","path":"Films\/Old%3A 1"},{"server":"a","path":"Films"}]""", ask().getJSONArray("networkFavourites").toString())

            val films = """{"server": "a", "path": "Films", "mode": "catalog"}"""
            assertEquals(400 to "Adding a folder to the catalog needs a TMDB key.", send("""{"networkLibrary": [$films]}"""))
            Playback.secrets.setTmdbKey("k")
            assertEquals(200 to "", send("""{"networkLibrary": [$films]}"""))
            settle()
            val saved = prefs.networkLibrary.single()
            assertEquals(listOf("net:a/Films", true, false), listOf(saved.at.toString(), saved.auto, saved.headers))
            val today = java.time.LocalDate.now().toString()
            fun library() = ask().getJSONArray("networkLibrary")
            assertEquals(
                """[{"id":"${saved.id}","server":"a","path":"Films","mode":"catalog","headers":false,"result":{"titles":1,"leftOut":1,"day":"$today"},"unmatched":["Old: 1 \/ holidays.mkv"]}]""",
                library().toString(),
            )
            // One that couldn't be read keeps what it had, and is named first.
            titles.save(saved.id, unread = mapOf("net:a/Films/Old%3A 1" to FailureReason.DENIED))
            assertEquals("{\"titles\":0,\"leftOut\":1,\"unread\":1,\"day\":\"$today\"} [\"Old: 1\\/\",\"Old: 1 \\/ holidays.mkv\"]", library().getJSONObject(0).let { "${it["result"]} ${it["unmatched"]}" })
            explorer.explore(saved)
            settle()
            explorer.seen[saved.id] = 7
            assertEquals(7, library().getJSONObject(0).getInt("exploring"))
            explorer.seen.clear()

            // Its choices, without losing what was found.
            val own = """{"id": "${saved.id}", "server": "a", "path": "Films", "mode": "manual", "headers": true}"""
            assertEquals(200 to "", send("""{"networkLibrary": [$own]}"""))
            settle()
            assertEquals(saved.copy(auto = false, headers = true), prefs.networkLibrary.single())
            assertEquals(1, library().getJSONObject(0).getJSONObject("result").getInt("titles"))
            assertEquals(400 to "Invalid field: explore", send("""{"explore": "other"}"""))
            assertEquals(400 to "Invalid field: explore", send("""{"explore": 1}"""))

            for ((body, why) in listOf(
                """{"networkFavourites": {}}""" to "networkFavourites", """{"networkFavourites": [1]}""" to "networkFavourites",
                """{"networkFavourites": [{"server": "b", "path": "Films"}]}""" to "networkFavourites", """{"networkFavourites": [{"server": "a", "path": "Films/../.."}]}""" to "networkFavourites",
                """{"networkFavourites": [{"server": "a"}]}""" to "networkFavourites", """{"networkFavourites": [{"server": "a", "path": 5}]}""" to "networkFavourites",
                """{"networkFavourites": [{"server": "a", "path": "a%07"}]}""" to "networkFavourites", """{"networkFavourites": [{"server": "a", "path": "${"x".repeat(1025)}"}]}""" to "networkFavourites",
                """{"networkLibrary": [{"id": "x", "server": "a", "path": "Films"}]}""" to "networkLibrary.id", """{"networkLibrary": [{"id": "${saved.id}", "server": "a", "path": "Other"}]}""" to "networkLibrary.id",
                """{"networkLibrary": [{"server": "a", "path": "Films", "mode": "auto"}]}""" to "networkLibrary.mode", """{"networkLibrary": [{"server": "a", "path": "Films", "headers": "true"}]}""" to "networkLibrary.headers",
            )) assertEquals(body.take(200), 400 to "Invalid field: $why", send(body))
            assertEquals(2 to 1, prefs.networkFavourites.size to prefs.networkLibrary.size)

            assertEquals(200 to "", send("""{"networkLibrary": []}"""))
            settle()
            val end = System.currentTimeMillis() + 10_000
            while (titles.result(saved.id) != null && System.currentTimeMillis() < end) settle()
            assertEquals(null, titles.result(saved.id))
            // The server's starting folder is one like any other.
            assertEquals(200 to "", send("""{"networkFavourites": [{"server": "a", "path": ""}], "networkLibrary": [{"server": "a", "path": ""}]}"""))
            settle()
            assertEquals("""[{"server":"a","path":""}]""", ask().getJSONArray("networkFavourites").toString())
            assertEquals("", library().getJSONObject(0).getString("path"))
            assertTrue(library().getJSONObject(0).getJSONObject("result").getInt("titles") > 0)
            // Those of a server that is gone aren't given.
            Playback.secrets.setNetworkServers(emptyList())
            assertEquals(0, ask().getJSONArray("networkFavourites").length())
        } finally {
            NetworkExplorer.shared = null
            scope.cancel()
            titles.close()
        }
    }

    /** B408 */
    @Test fun `the page is told when the catalog was last updated`() {
        server
        fun updated() = ask().getJSONObject("catalog").opt("updated")?.toString()
        assertEquals(null, updated())
        app.userPrefs.catalogUpdated = java.time.LocalDate.of(2025, 3, 9).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals("""{"day":"2025-03-09"}""", updated())
        app.userPrefs.catalogTitles = 7
        assertEquals("""{"day":"2025-03-09","titles":7}""", updated())
        // B157
        fun failure() = ask().getJSONObject("catalog").opt("failure")?.toString()
        assertEquals(null, failure())
        val boot = com.nubusoft.replayer.nebula.Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        app.catalog.failure.value = com.nubusoft.replayer.data.SyncFailure(boot, com.nubusoft.replayer.nebula.NebulaException(com.nubusoft.replayer.nebula.NebulaError.NETWORK, "x"), online = false, byHand = false)
        assertEquals("of another catalog", null, failure())
        app.userPrefs.catalogBoot = boot
        val sent = ask().getJSONObject("catalog")
        assertEquals("a catalog of its own has no date yet", false, sent.has("updated"))
        assertEquals("""{"message":"No connection to the catalog. Check the network and retry.","byHand":false}""", sent.getJSONObject("failure").toString())
    }

    /** F28, B918 */
    @Test fun `a folder is explored again from the page, and why it failed is said`() {
        com.nubusoft.replayer.data.TestKeyStore.install()
        server
        val context = ApplicationProvider.getApplicationContext<Context>()
        FileFactsStore.init(context)
        Playback.secrets.setNetworkServers(listOf(NetworkServer(Protocol.WEBDAV, "nas.test", id = "a", name = "NAS")))
        app.userPrefs.networkLibrary = listOf(LibraryFolder(NetworkAddress.parse("net:a/Films")!!, id = "f"))
        val titles = NetworkTitles(File(context.cacheDir, "network-page.sqlite").apply { delete() })
        val scope = MainScope()
        val explorer = NetworkExplorer(scope, app.userPrefs, titles, { Playback.secrets.networkServers }, { TitleSearch("en-US", FakeTmdb()::ask) }, { _, _ -> null }, {}, Connections { _, _ -> throw NetworkFailure(FailureReason.SIGNIN) })
        NetworkExplorer.shared = explorer
        try {
            explorer.start(null)
            assertFalse(ask().getJSONArray("networkLibrary").getJSONObject(0).run { has("result") || has("exploring") })
            assertEquals(200 to "", send("""{"explore": "f"}"""))
            val end = System.currentTimeMillis() + 10_000
            while (titles.result("f")?.failure == null && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(10) }
            assertEquals("""{"reason":"network_error_signin","message":"User or password not accepted."}""", ask().getJSONArray("networkLibrary").getJSONObject(0).getJSONObject("result").toString())
            assertEquals(400 to "Invalid field: cancelExplore", send("""{"cancelExplore": "other"}"""))
            assertEquals(200 to "", send("""{"cancelExplore": "f"}"""))
            // There may be any number of them.
            assertEquals(200 to "", send("""{"networkFavourites": [${List(300) { """{"server": "a", "path": "$it"}""" }.joinToString()}]}"""))
            assertEquals(300, app.userPrefs.networkFavourites.size)
        } finally {
            NetworkExplorer.shared = null
            scope.cancel()
            titles.close()
        }
    }
}
