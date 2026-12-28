// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.replayer.app.network.NetworkServer
import com.replayer.app.network.Protocol
import com.replayer.app.network.toJson
import com.replayer.app.usenet.UsenetAccount
import com.replayer.app.usenet.toJson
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
        fun catalogs(json: String?) = read({ putString("catalogSettings", json) }) { Triple(nebulaEnabled, rebornUrl, rebornEnabled) }
        assertEquals(Triple(false, "https://reborn.test", true), catalogs("""{"url": "https://reborn.test", "enabled": true, "nebula": false}"""))
        for (bad in listOf(null, "", "not json", "[]", "{}", """{"url": 5, "enabled": "true", "nebula": "false"}""")) assertEquals("$bad", Triple(true, "", false), catalogs(bad))
        assertEquals("not https", Triple(false, "", false), catalogs("""{"url": "http://reborn.test", "enabled": true, "nebula": false}"""))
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
    @Test fun `an address of Reborn that can't be read keeps its key and stays as it was`() {
        TestKeyStore.install()
        val was = """{"url": "http://reborn.test", "enabled": true, "nebula": true}"""
        stored.edit(commit = true) { clear(); putString("rebornKey", Secrets(stored).encrypt("k")); putString("catalogSettings", was) }
        Secrets(stored).run { setCatalogs(rebornUrl, "", rebornEnabled, false) }
        assertEquals(true, stored.contains("rebornKey"))
        assertEquals(JSONObject(was).put("nebula", false).toString(), stored.getString("catalogSettings", null)!!.let(::JSONObject).toString())
        // Writing another one, and taking it away, are as ever.
        Secrets(stored).setCatalogs("https://reborn.test", "k2", true, false)
        assertEquals(Triple("https://reborn.test", true, false), Secrets(stored).run { Triple(rebornUrl, rebornEnabled, nebulaEnabled) })
        Secrets(stored).setCatalogs("", "", false, true)
        assertEquals(false to "", stored.contains("rebornKey") to Secrets(stored).rebornUrl)
    }

    /** F42 */
    @Test fun `servers and keys that can't be read are none`() {
        val names = listOf("usenet", "network", "tmdb_api_key", "provider_url", "rebornKey")
        for (change in listOf<SharedPreferences.Editor.(String) -> Unit>({ putString(it, "?") }, { putInt(it, 1) })) {
            assertEquals(listOf(emptyList<Any>(), emptyList<Any>(), null, null, null), read({ names.forEach { change(it) } }) {
                listOf(usenetAccounts, networkServers, tmdbKey(), provider(ProviderField.URL), savedReborn())
            })
        }
    }
}
