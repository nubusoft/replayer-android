// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The protocols of the shared standard (F131), and who speaks each: the registry of [ServerFiles]. */
enum class Protocol(
    val id: String,
    /** Its own name, the same in every language. */
    val label: String,
    val port: Int,
    /** Connects and signs in, and looks at the starting folder. */
    private val opens: (NetworkServer, FirstAnswer) -> ServerFiles,
) {
    SMB("smb", "SMB", 445, ::openSmb),
    NFS("nfs", "NFS", 2049, ::openNfs),
    SFTP("sftp", "SFTP", 22, ::openSftp),
    FTPS("ftps", "FTPS", 21, ::openFtps),
    FTP("ftp", "FTP", 21, ::openFtp),
    WEBDAV("webdav", "WebDAV", 443, ::openWebDav);

    /** Connects and signs in, in [CONNECT_TIMEOUT_MS] at most, and then [wait] begins (F136). Blocking. Throws [NetworkFailure] or [UntrustedServer]. */
    fun open(server: NetworkServer, wait: FirstAnswer = FirstAnswer()): ServerFiles = opens(server, wait)
}

private val fingerprint = Regex("sha256:[0-9a-f]{64}")
private val hostLabel = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?")

/** A server of the Network tab (F130). */
data class NetworkServer(
    val protocol: Protocol,
    val host: String,
    val name: String = host,
    /** Null: the protocol's own. */
    val port: Int? = null,
    /** The starting folder as it was typed; [folders] has its parts. */
    val path: String = "",
    val user: String = "",
    val password: String = "",
    val domain: String = "",
    /** The fingerprint the user accepted (F132). */
    val trusted: String? = null,
    val id: String = UUID.randomUUID().toString(),
) {
    val realPort: Int get() = port ?: protocol.port
    val folders: List<String> get() = path.split('/').filter { it.isNotEmpty() }

    val isComplete: Boolean get() =
        validHost(host) && (port == null || port in 1..65535) &&
            name.isNotBlank() && name.length <= 100 && name.none { it.isISOControl() } &&
            path.toByteArray().size <= 1024 && path.none { it.isISOControl() } && ".." !in folders &&
            listOf(user, password, domain).all { it.toByteArray().size <= 480 && it.none(Char::isISOControl) } &&
            (domain.isEmpty() || protocol == Protocol.SMB) && (user.isNotEmpty() || protocol != Protocol.SFTP) &&
            (trusted == null || fingerprint.matches(trusted))

    /** The same place and login: what lets a password left empty keep the saved one (B932). */
    fun sameLogin(o: NetworkServer) = sameServer(o) && user == o.user
    /** What lets it keep the fingerprint (B931). */
    fun sameServer(o: NetworkServer) = id == o.id && protocol == o.protocol && host == o.host && realPort == o.realPort

    /** As it comes from the phone page: what it can't give, the password left empty and what was trusted, from the [saved] one. */
    fun completedWith(saved: List<NetworkServer>, hasPassword: Boolean): NetworkServer {
        val old = saved.firstOrNull { it.id == id } ?: return this
        return copy(password = if (!hasPassword && sameLogin(old)) old.password else password, trusted = old.trusted.takeIf { sameServer(old) })
    }

    override fun toString() = "NetworkServer(redacted)"

    companion object {
        const val MAX = 50

        private fun validHost(host: String) = host.length in 1..253 &&
            if (':' in host) runCatching { HttpUrl.Builder().scheme("https").host(host) }.isSuccess else host.split('.').all(hostLabel::matches)
    }
}

/** What `service_check` does with a server as typed (B931), in a connection of its own. Blocking. Throws what [ServerFiles] do. */
fun NetworkServer.check() { val wait = FirstAnswer(); protocol.open(this, wait).use { it.list(emptyList(), most = 1, wait) } }

/** One shared format for the encrypted storage and the phone page. Only the storage includes passwords. */
fun NetworkServer.toJson(includePassword: Boolean = false): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("protocol", protocol.id).put("host", host).put("port", port ?: JSONObject.NULL).put("path", path)
    .put("user", user).put("domain", domain).put("trusted", trusted ?: JSONObject.NULL)
    .also { if (includePassword) it.put("password", password) }

/**
 * As stored, or with [saved], as the phone page gives it: `trusted` is never taken from there, only `forgetTrust` and `accept` (F25).
 * [accepting]: the fingerprint that `accept` stands for on that server; null if it isn't the one that was shown.
 */
fun parseServers(json: JSONArray, saved: List<NetworkServer>? = null, accepting: (NetworkServer, accept: String) -> String? = { _, _ -> null }): List<NetworkServer> {
    require(json.length() <= NetworkServer.MAX)
    val ids = HashSet<String>()
    return List(json.length()) { i ->
        val item = json.getJSONObject(i)
        fun text(key: String) = if (item.isNull(key)) "" else requireNotNull(item.opt(key) as? String)
        val id = if (item.has("id")) text("id") else UUID.randomUUID().toString()
        require(UUID.fromString(id).toString() == id && ids.add(id))
        val host = text("host")
        val server = NetworkServer(
            id = id, name = text("name").ifBlank { host }, protocol = Protocol.entries.first { it.id == text("protocol") }, host = host,
            port = if (item.isNull("port")) null else requireNotNull(item.opt("port") as? Int), path = text("path"),
            user = text("user"), password = text("password"), domain = text("domain"), trusted = text("trusted").ifEmpty { null },
        )
        val whole = if (saved == null) server else server.copy(trusted = null).completedWith(saved, hasPassword = text("password").isNotEmpty())
            .let { if (item.has("forgetTrust") && item.get("forgetTrust") as Boolean) it.copy(trusted = null) else it }
            .let { if (item.has("accept")) it.copy(trusted = requireNotNull(accepting(it, text("accept")))) else it }
        whole.also { require(it.isComplete) }
    }
}
