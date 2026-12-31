// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private val TRUSTED = "sha256:" + "ab".repeat(32)

class NetworkServerTest {
    private val saved = NetworkServer(Protocol.WEBDAV, "cloud.example.org", "Cloud", path = "remote.php/webdav", user = "me", password = "fixture", trusted = TRUSTED)
    private fun edited(change: org.json.JSONObject.() -> Unit = {}) = JSONArray().put(saved.toJson().apply(change))

    /** F131 */
    @Test fun `the protocols and their ports`() {
        assertEquals("smb SMB 445, nfs NFS 2049, sftp SFTP 22, ftps FTPS 21, ftp FTP 21, webdav WebDAV 443", Protocol.entries.joinToString { "${it.id} ${it.label} ${it.port}" })
    }

    /** F130 */
    @Test fun `the limits of a server`() {
        assertTrue(saved.isComplete)
        for (ok in listOf(saved.copy(host = "192.0.2.5"), saved.copy(host = "2001:db8::5"), saved.copy(port = 8443), saved.copy(path = "/volume1/Mis vídeos"), saved.copy(user = "", password = ""))) assertTrue(ok.isComplete)
        for (bad in listOf(
            saved.copy(host = ""), saved.copy(host = "a b"), saved.copy(host = "a/b"), saved.copy(host = "a:1"), saved.copy(host = "a@b"), saved.copy(port = 0), saved.copy(port = 65536),
            saved.copy(name = " "), saved.copy(name = "a".repeat(101)), saved.copy(path = "a/../b"), saved.copy(path = "a\nb"), saved.copy(path = "a".repeat(1025)),
            saved.copy(user = "a".repeat(481)), saved.copy(password = "a\u0000"), saved.copy(domain = "HOME"), saved.copy(protocol = Protocol.SFTP, user = ""),
        )) assertFalse(bad.isComplete)
    }

    @Test fun `it is stored whole`() {
        val all = listOf(saved, NetworkServer(Protocol.SMB, "nas", domain = "HOME", port = 1445))
        assertEquals(all, parseServers(JSONArray(all.map { it.toJson(includePassword = true) })))
    }

    /** F20, F25, B932 */
    @Test fun `the page never gets the password, and keeps it only for the same login`() {
        assertFalse(saved.toJson().has("password"))
        assertFalse("fixture" in saved.toString() || "cloud" in saved.toString())
        assertEquals("fixture", parseServers(edited { put("name", "Other").put("path", "x") }, listOf(saved)).single().password)
        assertEquals("left empty", "fixture", parseServers(edited { put("password", "") }, listOf(saved)).single().password)
        assertEquals("", parseServers(edited { put("password", "").put("user", "someone") }, listOf(saved)).single().password)
        assertEquals("fixture", parseServers(edited { put("port", 443) }, listOf(saved)).single().password)
        for ((key, value) in listOf("host" to "evil.example.org", "port" to 444, "user" to "someone", "protocol" to "ftp")) {
            assertEquals(key, "", parseServers(edited { put(key, value) }, listOf(saved)).single().password)
        }
    }

    /** F25 */
    @Test fun `what is trusted is never taken from the page`() {
        assertEquals(TRUSTED, parseServers(edited { put("trusted", "sha256:" + "ef".repeat(32)) }, listOf(saved)).single().trusted)
        assertNull(parseServers(edited { put("trusted", "sha256:" + "ef".repeat(32)) }, emptyList()).single().trusted)
        assertNull(parseServers(edited { put("host", "other.example.org") }, listOf(saved)).single().trusted)
    }

    /** F130 */
    @Test fun `only a whole fingerprint is one`() {
        for (wrong in listOf("AB:CD", "sha256:", "sha256:" + "AB".repeat(32), "SHA256:" + "ab".repeat(32), "ab".repeat(32), TRUSTED + "0")) assertFalse(wrong, saved.copy(trusted = wrong).isComplete)
        assertTrue(saved.isComplete && saved.copy(trusted = null).isComplete)
    }

    /** B912 */
    @Test fun `a fingerprint is shown as its own tools do`() {
        assertEquals(List(32) { "AB" }.joinToString(":"), UntrustedServer("TLS", TRUSTED).shown)
        assertEquals("SHA256:" + "q6ur".repeat(10) + "q6s", UntrustedServer("SSH ssh-ed25519", TRUSTED).shown)
    }

    @Test fun `what is of the wrong kind or too much is refused`() {
        for (wrong in listOf<org.json.JSONObject.() -> Unit>({ put("id", "x") }, { put("port", "443") }, { put("protocol", "gopher") }, { put("user", 1) }, { put("host", "") })) {
            assertTrue(runCatching { parseServers(edited(wrong), emptyList()) }.isFailure)
        }
        assertTrue(runCatching { parseServers(JSONArray(List(51) { NetworkServer(Protocol.FTP, "h").toJson() })) }.isFailure)
    }
}
