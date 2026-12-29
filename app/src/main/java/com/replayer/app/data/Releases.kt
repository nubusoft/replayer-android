// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import com.replayer.app.BuildConfig
import com.replayer.app.net.httpGet
import java.io.IOException
import org.json.JSONException
import org.json.JSONObject

/** Where the project is, on a Forgejo: the one place to change. The apps already installed go on looking where theirs says. */
private const val PROJECT = "https://git.nebula.sarl/Hammr7"
const val REPLAYER_REPO = "$PROJECT/replayer-android"
/** Only for its last version (standard F150). */
const val TRVL_REPO = "$PROJECT/trvl-android"

internal val RELEASE_HEADERS = mapOf("User-Agent" to "replayer-android/${BuildConfig.VERSION_NAME}")

/** The latest release of the repository at [repo], `https://<server>/<owner>/<name>`, as Forgejo's API gives it. */
class Releases(private val repo: String) {
    private val latest = repo.split('/').let { it.dropLast(2) + listOf("api", "v1", "repos") + it.takeLast(2) }.joinToString("/", postfix = "/releases/latest")

    /** A file of a release, its [size] as the server says it and its [sha256] as `SHA256SUMS` does. */
    class Asset(val url: String, val size: Long, val sha256: String)

    inner class Release internal constructor(private val json: JSONObject) {
        internal val tag: String = json.optString("tag_name")
        val version = tag.removePrefix("v")
        val notes: String = json.optString("body")

        /** Only at the release's own address, whatever the server says. */
        private fun file(name: String, most: Long): Pair<String, Long>? {
            val all = json.optJSONArray("assets") ?: return null
            val a = (0 until all.length()).mapNotNull { all.optJSONObject(it) }.singleOrNull { it.optString("name") == name } ?: return null
            return (a.optString("browser_download_url") to a.optLong("size")).takeIf { (url, size) -> size in 1..most && url == address(tag, name) }
        }

        /**
         * Null if the release has no such file that can be installed. Throws if there is no telling what is in it: without its line in
         * `SHA256SUMS` it isn't used. Blocking.
         */
        fun apk(name: String): Asset? {
            val (url, size) = file(name, MAX_APK_BYTES) ?: return null
            val sums = file(SUMS, MAX_SUMS_BYTES)?.first ?: throw IOException("the release has no $SUMS")
            val sha256 = sha256Of(name, get(sums, MAX_SUMS_BYTES)) ?: throw IOException("$SUMS doesn't have the file")
            return Asset(url, size, sha256)
        }
    }

    fun address(tag: String, name: String) = "$repo/releases/download/$tag/$name"

    /** Null if it isn't a version `vX.Y.Z`, or is a draft or a pre-release, which the server shouldn't give. Blocking. */
    fun latest(): Release? {
        val json = try { JSONObject(get(latest, 1L shl 20)) } catch (_: JSONException) { throw IOException("not JSON") }
        return if (json.optBoolean("draft") || json.optBoolean("prerelease")) null else Release(json).takeIf { TAG.matches(it.tag) }
    }

    private fun get(url: String, most: Long): String {
        val answer = httpGet(url, most, RELEASE_HEADERS)
        if (answer.status != 200) throw IOException("HTTP ${answer.status}")
        return answer.body.decodeToString()
    }

    companion object {
        const val MAX_APK_BYTES = 200L * 1024 * 1024
        private val TAG = Regex("""v\d{1,4}\.\d{1,4}\.\d{1,4}""")
        const val SUMS = "SHA256SUMS"
        private const val MAX_SUMS_BYTES = 256L * 1024
        internal val SHA256 = Regex("[0-9a-f]{64}")

        /** From what `sha256sum` writes: the checksum, a space, a space or an asterisk, and the name. Null unless exactly one line has [name]. */
        internal fun sha256Of(name: String, sums: String): String? = sums.lineSequence().map { it.removeSuffix("\r") }
            .filter { it.length > 66 && it[64] == ' ' && it[65] in " *" && it.substring(66) == name }.singleOrNull()?.take(64)?.takeIf(SHA256::matches)
    }
}
