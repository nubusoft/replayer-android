// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.remote

import com.nubusoft.replayer.R
import com.nubusoft.replayer.data.KeptStore
import com.nubusoft.replayer.nebula.Boot
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.nebula.ImportReason
import com.nubusoft.replayer.nebula.importFailed
import com.nubusoft.replayer.nebula.importReason
import com.nubusoft.replayer.nebula.ImportRefused
import com.nubusoft.replayer.nebula.NebulaException
import com.nubusoft.replayer.net.TooLargeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.zip.ZipException
import javax.net.ssl.SSLException
import org.json.JSONObject

class RemoteRequestTest {
    @Test
    fun onlyRequestsOfAKnownAndSmallSizeAreRead() {
        assertTrue(bodySizeOk("0"))
        assertTrue(bodySizeOk("$MAX_BODY_BYTES"))
        for (bad in listOf(null, "", "abc", "-1", "${MAX_BODY_BYTES + 1}", "99999999999999999999")) assertFalse("$bad", bodySizeOk(bad))
    }

    @Test
    fun aMalformedRequestIsRefusedWithoutRepeatingIt() {
        val e = assertThrows(SettingsRejected::class.java) { parseSettings("""{"tmdb": {"key": "my-secret" oops""") }
        assertEquals("" to null, e.about to e.message)
        assertEquals("no cause to log either", null, e.cause)
    }

    /** F2: neither the address typed nor one inside the package. */
    @Test
    fun aFailedImportSaysWhyWithoutRepeatingAnyAddress() {
        val boot = assertThrows(NebulaException::class.java) {
            Boot.parse(JSONObject("""{"f": "0123456789abcdef", "m": ["http://mirror.test/x"], "c": "x"}"""))
        }
        assertEquals("sync configuration: \"m\" entries must be https", importFailure(boot))
        for (e in listOf(UnknownHostException("typed.test"), ConnectException("Failed to connect to typed.test/192.0.2.1:443"), SSLException("typed.test"),
            TooLargeException(), ZipException("typed.test"), IllegalArgumentException("typed.test"))) {
            assertFalse("$e", "typed" in importFailure(e))
        }
        val typed = assertThrows(ImportRefused::class.java) { ConfigImporter.download("http://typed.test/a.zip") }
        assertEquals("package URL must be an HTTPS URL without credentials or fragment", importFailure(typed))
        val broken = assertThrows(ImportRefused::class.java) { ConfigImporter.download("https://typed test") }
        assertEquals("package URL is invalid", importFailure(broken))
    }

    /** F15: one of the four safe reasons, or none. */
    @Test
    fun aFailedImportGivesOnlySafeReasons() {
        fun packaged(syncJson: String?) = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry(if (syncJson == null) "other.txt" else "plugin.video.nebula/resources/sync.json"))
                zip.write(syncJson.orEmpty().toByteArray())
                zip.closeEntry()
            }
        }.toByteArray()
        fun refused(block: () -> Unit) = assertThrows(Exception::class.java) { block() }
        for ((e, reason) in listOf(
            UnknownHostException("typed.test") to ImportReason.UNREACHABLE,
            ConnectException("typed.test") to ImportReason.UNREACHABLE,
            SSLException("typed.test") to ImportReason.UNREACHABLE,
            ZipException("typed.test") to ImportReason.NOT_CATALOG,
            TooLargeException() to ImportReason.NOT_CATALOG,
            refused { ConfigImporter.parseZip(packaged(null)) } to ImportReason.NOT_CATALOG,
            refused { ConfigImporter.parseZip(packaged("typed.test")) } to ImportReason.NOT_CATALOG,
            refused { ConfigImporter.parseZip(packaged("{}")) } to ImportReason.NOT_CATALOG,
            ImportRefused("HTTP 403", reason = ConfigImporter.refusal(403)) to ImportReason.KEY,
            ImportRefused("HTTP 404", reason = ConfigImporter.refusal(404)) to ImportReason.UNREACHABLE,
            refused { ConfigImporter.download("http://typed.test/a.zip") } to null,
            IllegalArgumentException("typed.test") to null,
        )) {
            assertEquals("$e", reason, importReason(e))
            assertFalse("$e", "typed" in importFailed(e) { "text $it" })
        }
        assertEquals("${R.string.remote_error_import}. ${R.string.remote_import_key}", importFailed(ImportRefused("x", reason = ImportReason.KEY)) { "$it" })
        assertEquals("${R.string.remote_error_import}", importFailed(IllegalStateException("x")) { "$it" })
    }

    @Test
    fun sectionsMustBeObjects() {
        assertThrows(SettingsRejected::class.java) { parseSettings("""{"catalog": "x"}""") }
        assertThrows(SettingsRejected::class.java) { parseSettings(null) }
        assertEquals("ñ", parseSettings("""{"tmdb": {"key": "ñ"}}""").getJSONObject("tmdb").getString("key"))
    }

    /** B19 */
    @Test
    fun textsAreTakenAsAFieldOnTheDeviceTakesThem() {
        val doc = parseSettings("""{"origin": {"url": "https://a\u0000.b", "enabled": true}, "usenet": [{"name": "${"x".repeat(3000)}", "port": 563}], "theme": {"import": "{\n}"}}""")
        assertEquals("https://a.b", doc.getJSONObject("origin").getString("url"))
        assertEquals(true, doc.getJSONObject("origin").get("enabled"))
        val server = doc.getJSONArray("usenet").getJSONObject(0)
        assertEquals(2048, server.getString("name").length)
        assertEquals(563, server.get("port"))
        assertEquals("a theme is a file", "{\n}", doc.getJSONObject("theme").getString("import"))
    }

    @Test
    fun allThatIsKeptOrOneKindOfItIsEmptied() {
        assertEquals(KeptStore.KINDS, kindsToEmpty(true))
        assertEquals(emptyList<String>(), kindsToEmpty(false))
        assertEquals(listOf("artwork"), kindsToEmpty("artwork"))
        for (bad in listOf("catalog", "", 1, null)) assertThrows("$bad", SettingsRejected::class.java) { kindsToEmpty(bad) }
    }

    @Test
    fun onlyTheHomeNetworkIsAnswered() {
        val own = listOf(InetAddress.getByName("203.0.113.10"), InetAddress.getByName("127.0.0.1"))
        for (near in listOf("192.168.0.1", "10.0.0.1", "172.16.0.1", "169.254.1.1", "127.0.0.1", "203.0.113.200")) assertTrue(near, isNear(InetAddress.getByName(near), own))
        for (far in listOf("198.51.100.10", "192.0.2.8", "172.32.0.1", "2001:db8::1", "fe80::1")) assertFalse(far, isNear(InetAddress.getByName(far), own))
    }
}
