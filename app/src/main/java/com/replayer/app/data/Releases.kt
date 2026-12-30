// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import com.replayer.app.net.HttpResult
import com.replayer.app.net.httpGet
import java.io.IOException
import java.net.URI
import org.json.JSONException
import org.json.JSONObject

/** Where the project is, on a Forgejo: the one place to change. The apps already installed go on looking where theirs says. */
private const val PROJECT = "https://git.nebula.sarl/Hammr7"
const val REPLAYER_REPO = "$PROJECT/replayer-android"
/** Only for its last version (standard F150). */
const val TRVL_REPO = "$PROJECT/trvl-android"


/** The release has no `SHA256SUMS` that says what the file is. */
class NoSums : IOException("no usable SHA256SUMS")

/** The server answers, but not with what was asked for. */
class BadAnswer(message: String) : IOException(message)

/**
 * The latest release of the repository at [repo], as [address] gives it (standard B810). Its answer and its files' addresses are alike on a
 * Forgejo and on GitHub; only where [api] is differs.
 */
class Releases(private val repo: String, private val api: String = apiOf(repo)) {

    /** A file of a release, its [size] as the server says it and its [sha256] as `SHA256SUMS` does. */
    class Asset(val url: String, val size: Long, val sha256: String)

    inner class Release internal constructor(private val json: JSONObject) {
        internal val tag: String = json.optString("tag_name")
        val version = tag.removePrefix("v")
        val notes: String = json.optString("body")

        private fun size(name: String, most: Long): Long? {
            val all = json.optJSONArray("assets") ?: return null
            return (0 until all.length()).mapNotNull { all.optJSONObject(it) }.singleOrNull { it.optString("name") == name }?.optLong("size")?.takeIf { it in 1..most }
        }

        /**
         * Null if the release has no such file that can be installed. Throws [NoSums] if there is no telling what is in it: without its line
         * in `SHA256SUMS` it isn't used. It comes from the release's own address, whatever address the server gives. Blocking.
         */
        fun apk(name: String): Asset? {
            val size = size(name, MAX_APK_BYTES) ?: return null
            size(SUMS, MAX_SUMS_BYTES) ?: throw NoSums()
            val sha256 = sha256Of(name, get(file(tag, SUMS), MAX_SUMS_BYTES)) ?: throw NoSums()
            return Asset(file(tag, name), size, sha256)
        }
    }

    fun file(tag: String, name: String) = "$repo/releases/download/$tag/$name"

    /**
     * Null if there is none, or it isn't a version `vX.Y.Z`, or is a draft or a pre-release, which the server shouldn't give. Blocking.
     * A repository that isn't there, or isn't public, answers 404 too: that one is no answer.
     */
    fun latest(): Release? {
        val answer = httpGet("$api/releases/latest", 1L shl 20)
        if (answer.status == 404) { get(api, 1L shl 20); return null }
        val json = try { JSONObject(text(answer)) } catch (_: JSONException) { throw BadAnswer("not JSON") }
        return if (json.optBoolean("draft") || json.optBoolean("prerelease")) null else Release(json).takeIf { TAG.matches(it.tag) }
    }

    private fun get(url: String, most: Long) = text(httpGet(url, most))

    private fun text(answer: HttpResult): String {
        if (answer.status != 200) throw BadAnswer("HTTP ${answer.status}")
        return answer.body.decodeToString()
    }

    companion object {
        const val MAX_APK_BYTES = 200L * 1024 * 1024
        private val TAG = Regex("""v\d{1,4}\.\d{1,4}\.\d{1,4}""")
        private const val SUMS = "SHA256SUMS"
        private val REPO = Regex("""https://([a-z0-9.-]+|\[[a-f0-9:.]+])(?::(\d{1,5}))?/([a-z0-9_.-]+)/([a-z0-9_.-]+)""", RegexOption.IGNORE_CASE)

        /** The address of a repository as it was [typed], `https://host/owner/repo`, without outer spaces, one final `/` and a final `.git`; null if it is anything else. */
        fun address(typed: String): String? {
            val (host, port, owner, name) = REPO.matchEntire(typed.trim().removeSuffix("/").removeSuffix(".git"))?.destructured ?: return null
            if (listOf(owner, name).any { it == "." || it == ".." } || port.isNotEmpty() && port.toInt() !in 1..65535) return null
            val server = "https://${host.lowercase()}${if (port.isEmpty()) "" else ":$port"}"
            // Whether it is a host's name or an IP address: java.net.URI knows both by their syntax.
            return if (runCatching { URI(server).host }.getOrNull() == null) null else "$server/$owner/$name"
        }

        /** GitHub's API has a host of its own; a Forgejo's or a Gitea's is on the server itself. */
        internal fun apiOf(repo: String): String {
            val (host, path) = repo.removePrefix("https://").split('/', limit = 2)
            return if (host == "github.com") "https://api.github.com/repos/$path" else "https://$host/api/v1/repos/$path"
        }

        private const val MAX_SUMS_BYTES = 256L * 1024
        internal val SHA256 = Regex("[0-9a-f]{64}")

        /** From what `sha256sum` writes: the checksum, a space, a space or an asterisk, and the name. Null unless exactly one line has [name]. */
        internal fun sha256Of(name: String, sums: String): String? = sums.lineSequence().map { it.removeSuffix("\r") }
            .filter { it.length > 66 && it[64] == ' ' && it[65] in " *" && it.substring(66) == name }.singleOrNull()?.take(64)?.takeIf(SHA256::matches)
    }
}
