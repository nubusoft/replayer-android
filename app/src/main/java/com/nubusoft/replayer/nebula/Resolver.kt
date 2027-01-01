// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.nebula

import com.nubusoft.replayer.net.HttpResult
import com.nubusoft.replayer.net.TooLargeException
import com.nubusoft.replayer.net.httpGet
import org.json.JSONObject
import java.io.IOException

/**
 * How Replayer talks to a Nebula resolver. [baseUrl] and [secret] come from the provider the user adds, empty by default;
 * the identity (User-Agent, client/version headers) is Replayer's own, never another client's. With [baseUrl] empty the
 * resolver is off and `nebula://` links cannot be played. [secret] is stored sealed by the Keystore, never logged.
 */
data class ResolverConfig(
    val baseUrl: String = "",
    /** Sent as User-Agent; blank sends Replayer's own. */
    val userAgent: String = "",
    /** `X-Nebula-Client`; blank omits the header. */
    val client: String = "",
    /** `X-Nebula-Version`; blank omits the header. */
    val version: String = "",
    /** HMAC-SHA256 key for `X-Nebula-Ts`/`X-Nebula-Sig`; blank sends no signature. */
    val secret: String = "",
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank()

    override fun toString() = "ResolverConfig(baseUrl=$baseUrl, userAgent=$userAgent, client=$client, version=$version, secret=${if (secret.isEmpty()) "" else "<set>"})"
}

enum class ResolveError {
    /** No resolver URL in Settings. */
    NOT_CONFIGURED,

    /** The link is not `nebula://<id>` with a safe id. */
    BAD_LINK,

    /** 404: the file is gone; a catalog sync may bring a new link. */
    NOT_AVAILABLE,

    /** 429: the resolver's unlock limit. */
    RATE_LIMITED,

    /** 401/403: the resolver refused this client (identity or signature). */
    REJECTED,

    /** Any other HTTP error. */
    SERVER,

    NETWORK,

    /** An addon's link that isn't https, or leads to one that isn't (standard F165). */
    INSECURE,

    /** 2xx without a usable `url`, or not JSON. */
    BAD_RESPONSE;

    /** It answered, without a link and without saying why: worth asking once more (standard B608). */
    val noLink get() = this == SERVER || this == BAD_RESPONSE
}

/** [serverMessage]: the resolver's own `error`/`status` text, shortened, for whoever debugs: never shown (standard B608). */
class ResolveException(val error: ResolveError, val serverMessage: String? = null, cause: Throwable? = null, val status: Int? = null) :
    Exception("${error.name}${serverMessage?.let { ": $it" } ?: ""}", cause)

data class ResolvedLink(
    /** HTTP(S) for remote links, or an opaque local URI for a Usenet stream. */
    val url: String,
    val filename: String?,
    /** The debrid service that unlocked it, if one did ("AllDebrid"). */
    val via: String? = null,
    /** Owned by the player screen, never cached by the HTTP resolver. */
    val usenet: com.nubusoft.replayer.usenet.UsenetStream? = null,
    /** The name its parts have on disk ([com.nubusoft.replayer.player.KeptFilm]); null: none are looked for. */
    val keptAs: String? = null,
    /** Not known yet: what [url] will be, asked for while the start plays from the disk ([url] stands in for it: [awaited]). */
    val late: java.util.concurrent.Future<ResolvedLink>? = null,
    /** A file of one of the user's servers, and the subtitles beside it. */
    val network: com.nubusoft.replayer.network.NetworkFile? = null,
    val beside: List<com.nubusoft.replayer.player.BesideSubtitle> = emptyList(),
    /** Given for an earlier play (standard B809): it may have died since. */
    val kept: Boolean = false,
    /** An addon's: how it is read, and never by a debrid service (standard B960). */
    val addon: com.nubusoft.replayer.player.AddonLink? = null,
) {
    /** What goes with it as an addon's, also of one that was [late] and has come. */
    val given get() = (runCatching { late?.takeIf { it.isDone }?.get() }.getOrNull() ?: this).addon

    companion object {
        /** The link of a file whose start is on the disk as [keptAs], until [late] says it. */
        fun awaited(keptAs: String, late: java.util.concurrent.Future<ResolvedLink>) = ResolvedLink("https:///", null, keptAs = keptAs, late = late)
    }
}

/**
 * Turns `nebula://<id>` into a playable URL: `GET <base>/api/v1/public/resolve/<id>`, JSON `{url, filename}` or
 * `{error|status}`. Direct connection (no system proxy):
 * the server rejects proxied requests. Blocking; call off the main thread.
 */
class NebulaResolver(
    private val config: ResolverConfig,
    private val ownUserAgent: String,
    private val language: () -> String,
    private val get: (url: String, headers: Map<String, String>) -> HttpResult = { url, headers ->
        httpGet(url, MAX_RESPONSE_BYTES, headers, noProxy = true, keyed = "X-Nebula-Sig" in headers)
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    fun resolve(uri: String): ResolvedLink = try {
        ask(uri)
    } catch (e: ResolveException) {
        if (!e.error.noLink) throw e
        ask(uri)
    }

    private fun ask(uri: String): ResolvedLink {
        if (!config.isConfigured) throw ResolveException(ResolveError.NOT_CONFIGURED)
        val base = config.baseUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) throw ResolveException(ResolveError.NOT_CONFIGURED, "resolver URL must be https")
        val id = publicId(uri) ?: throw ResolveException(ResolveError.BAD_LINK)

        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = config.userAgent.trim().ifEmpty { ownUserAgent }
        headers["Accept"] = "application/json"
        headers["Accept-Language"] = language()
        config.client.trim().takeIf { it.isNotEmpty() }?.let { headers["X-Nebula-Client"] = it }
        config.version.trim().takeIf { it.isNotEmpty() }?.let { headers["X-Nebula-Version"] = it }
        if (config.secret.isNotEmpty()) {
            val ts = clockSeconds().toString()
            headers["X-Nebula-Ts"] = ts
            headers["X-Nebula-Sig"] = signature(config.secret, ts, id)
        }

        val response = try {
            get("$base/api/v1/public/resolve/$id", headers)
        } catch (e: TooLargeException) {
            throw ResolveException(ResolveError.BAD_RESPONSE, "response too large", e)
        } catch (e: IllegalArgumentException) {
            throw ResolveException(ResolveError.NOT_CONFIGURED, e.javaClass.simpleName, e)
        } catch (e: IOException) {
            throw ResolveException(ResolveError.NETWORK, e.javaClass.simpleName, e)
        }
        val json = try {
            JSONObject(String(response.body, Charsets.UTF_8))
        } catch (e: Exception) {
            null
        }
        if (response.status in 200..299) {
            val url = json?.optString("url").orEmpty().trim()
            if (!(url.startsWith("https://") || url.startsWith("http://"))) {
                throw ResolveException(ResolveError.BAD_RESPONSE, if (url.isEmpty()) "no url" else "unsupported link")
            }
            val filename = json?.optString("filename").orEmpty().trim().take(255).ifEmpty { null }
            return ResolvedLink(url, filename)
        }
        val message = (json?.optString("error")?.takeIf { it.isNotBlank() } ?: json?.optString("status"))
            ?.trim()?.take(200)?.ifEmpty { null } ?: "HTTP ${response.status}"
        throw ResolveException(
            when (response.status) {
                404 -> ResolveError.NOT_AVAILABLE
                429 -> ResolveError.RATE_LIMITED
                401, 403 -> ResolveError.REJECTED
                else -> ResolveError.SERVER
            },
            message, status = response.status,
        )
    }

    companion object {
        const val SCHEME = "nebula://"
        const val MAX_RESPONSE_BYTES = 64L * 1024
        // URL path-safe characters only: the id goes into the request path.
        private val PUBLIC_ID = Regex("[A-Za-z0-9._~-]{1,256}")

        fun isNebulaLink(uri: String) = uri.trim().startsWith(SCHEME)

        /** `nebula://<id>` → `<id>`, or null when it is not a safe Nebula link. */
        fun publicId(uri: String): String? {
            val rest = uri.trim().removePrefix(SCHEME).takeIf { uri.trim().startsWith(SCHEME) } ?: return null
            val id = rest.trim('/')
            return id.takeIf { PUBLIC_ID.matches(it) && it != "." && it != ".." }
        }

        /** hex(HMAC-SHA256(secret, "<ts>:<id>")). */
        fun signature(secret: String, ts: String, id: String): String =
            NbxCrypto.hex(NbxCrypto.hmac(secret.toByteArray(), "$ts:$id".toByteArray()))
    }
}
