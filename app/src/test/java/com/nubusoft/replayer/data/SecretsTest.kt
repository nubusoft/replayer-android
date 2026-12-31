// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.nubusoft.replayer.nebula.Boot
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.nebula.ImportedNebulaConfig
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.Protocol
import com.nubusoft.replayer.network.toJson
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.usenet.toJson
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SecretsTest {
    private val stored = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets-test", Context.MODE_PRIVATE)

    private fun <T> read(change: SharedPreferences.Editor.() -> Unit, value: Secrets.() -> T): T {
        stored.edit(commit = true) { clear(); change() }
        return Secrets(stored).value()
    }

    /** F42 */
    @Test fun `a limit of connections outside 1 to 50 is the default`() {
        for ((v, limit) in listOf(1 to 1, 50 to 50, 0 to 16, -3 to 16, 51 to 16, 500 to 16)) assertEquals("$v", limit, read({ putInt("usenetLimit", v) }) { usenetLimit })
        assertEquals(16, read({ putString("usenetLimit", "20") }) { usenetLimit })
        assertEquals(16, read({}) { usenetLimit })
    }

    /** F42 */
    @Test fun `each of the providers' settings that is wrong is its default`() {
        TestKeyStore.install()
        val key = Secrets(stored).encrypt("k")
        fun catalogs(json: String?) = read({ putString("originKey", key); putString("catalogSettings", json) }) { Triple(nebulaEnabled, originUrl, originEnabled) }
        assertEquals(Triple(false, "https://origin.test", true), catalogs("""{"url": "https://origin.test", "enabled": true, "nebula": false}"""))
        for (bad in listOf(null, "", "not json", "[]", "{}", """{"url": 5, "enabled": "true", "nebula": "false"}""")) assertEquals("$bad", Triple(true, "", false), catalogs(bad))
        assertEquals("not https", Triple(false, "", false), catalogs("""{"url": "http://origin.test", "enabled": true, "nebula": false}"""))
        assertEquals(true, read({ putInt("catalogSettings", 1) }) { nebulaEnabled })
    }

    /** F41b */
    @Test fun `one server that can't be read leaves the others, also once saved`() {
        TestKeyStore.install()
        stored.edit(commit = true) { clear() }
        val usenet = listOf("a", "b", "c").map { UsenetAccount("$it.test", "user", "pass", port = 563) }
        val network = listOf("a", "b", "c").map { NetworkServer(Protocol.WEBDAV, "$it.test", id = java.util.UUID.randomUUID().toString()) }
        for (bad in listOf<Any>(5, "x", JSONObject(), JSONObject().put("host", 5))) {
            fun rows(good: List<JSONObject>) = JSONArray(listOf(good[0], bad, good[1], good[0])).toString()
            stored.edit(commit = true) {
                putString("usenet", Secrets(stored).encrypt(rows(usenet.map { it.toJson(true) })))
                putString("network", Secrets(stored).encrypt(rows(network.map { it.toJson(true) })))
            }
            val secrets = Secrets(stored)
            assertEquals("$bad", usenet.take(2) to network.take(2), secrets.run { usenetAccounts to networkServers })
            secrets.setUsenetAccounts(secrets.usenetAccounts + usenet[2])
            secrets.setNetworkServers(secrets.networkServers + network[2])
            assertEquals("$bad", usenet to network, Secrets(stored).run { usenetAccounts to networkServers })
        }
    }

    /** F41b */
    @Test fun `an address of Origin that can't be read keeps its key and stays as it was`() {
        TestKeyStore.install()
        val was = """{"url": "http://origin.test", "enabled": true, "nebula": true}"""
        stored.edit(commit = true) { clear(); putString("originKey", Secrets(stored).encrypt("k")); putString("catalogSettings", was) }
        Secrets(stored).run { setCatalogs(originUrl, "", originEnabled, false) }
        assertEquals(true, stored.contains("originKey"))
        assertEquals(JSONObject(was).put("nebula", false).toString(), stored.getString("catalogSettings", null)!!.let(::JSONObject).toString())
        // Writing another one, and taking it away, are as ever.
        Secrets(stored).setCatalogs("https://origin.test", "k2", true, false)
        assertEquals(Triple("https://origin.test", true, false), Secrets(stored).run { Triple(originUrl, originEnabled, nebulaEnabled) })
        Secrets(stored).setCatalogs("", "", false, true)
        assertEquals(false to "", stored.contains("originKey") to Secrets(stored).originUrl)
    }

    /** F42, F41b */
    @Test fun `an Origin whose key can't be read is as if it had never been added`() {
        TestKeyStore.install()
        val was = """{"url": "https://origin.test", "enabled": true, "nebula": true}"""
        val prefs = UserPrefs(ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("secrets-test-settings", Context.MODE_PRIVATE))
        val boot = Boot("0123456789abcdef", listOf("https://127.0.0.1:1/"), listOf("https://127.0.0.1:1/k"), "")
        for (key in listOf(null, "not one")) {
            stored.edit(commit = true) { clear(); putString("originKey", key); putString("catalogSettings", was) }
            Playback.secrets = Secrets(stored)
            fun now(): List<Any?> = Playback.secrets.run { listOf(originUrl, originEnabled, hasOriginKey(), origin(), savedOrigin()) }
            val none = listOf("", false, false, null, null)
            assertEquals("$key", none, now())
            ConfigImporter.remove(prefs)
            assertEquals(false to none, Playback.secrets.nebulaEnabled to now())
            ConfigImporter.install(ImportedNebulaConfig(boot, "https://resolver.test", null), prefs)
            assertEquals(true to none, Playback.secrets.nebulaEnabled to now())
            assertEquals("nothing is rewritten for it", "https://origin.test", JSONObject(stored.getString("catalogSettings", null)!!).getString("url"))
            Playback.secrets.setCatalogs("https://origin.test", "k", true, true)
            assertEquals(listOf("https://origin.test", true, true), now().take(3))
        }
    }

    /** F42 */
    @Test fun `servers and keys that can't be read are none`() {
        val names = listOf("usenet", "network", "tmdb_api_key", "provider_url", "originKey")
        for (change in listOf<SharedPreferences.Editor.(String) -> Unit>({ putString(it, "?") }, { putInt(it, 1) })) {
            assertEquals(listOf(emptyList<Any>(), emptyList<Any>(), null, null, null), read({ names.forEach { change(it) } }) {
                listOf(usenetAccounts, networkServers, tmdbKey(), provider(ProviderField.URL), savedOrigin())
            })
        }
    }
}
