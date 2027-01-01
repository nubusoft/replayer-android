// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.trakt

import com.nubusoft.replayer.net.HttpReply
import org.json.JSONObject
import java.net.URI
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The account's token pair. [expires] is on this device's clock. */
data class TraktTokens(val access: String, val refresh: String, val expires: Instant) {
    fun toJson(): String = JSONObject().put("access", access).put("refresh", refresh).put("expires", expires.toString()).toString()

    companion object {
        fun fromJson(json: String): TraktTokens? = runCatching {
            val o = JSONObject(json)
            TraktTokens(o.getString("access"), o.getString("refresh"), Instant.parse(o.getString("expires")))
        }.getOrNull()
    }
}

/** Where the token pair lives (the Keystore-sealed [com.nubusoft.replayer.data.Secrets] in the app). [save] is durable on return. */
interface TokenStore {
    fun load(): TraktTokens?
    fun save(tokens: TraktTokens?)
}

/** What the user needs to approve the link, and how to ask whether they did. */
data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val expiresInSec: Int, val intervalSec: Int)

sealed interface PollResult {
    data object Pending : PollResult
    data object SlowDown : PollResult
    data object Denied : PollResult
    /** Expired, unknown or already used: the user starts again. */
    data object Expired : PollResult
    data class Granted(val tokens: TraktTokens) : PollResult
}

/** OAuth's name for a refusal (`invalid_grant`), safe to log: anything that isn't shaped like one is left out. */
internal fun errorName(reply: HttpReply): String? =
    runCatching { JSONObject(String(reply.body)).getString("error") }.getOrNull()?.takeIf { Regex("[a-z_]{1,40}").matches(it) }

/**
 * Trakt's OAuth on auth.trakt.tv with a public client ID and no secret. Blocking.
 *
 * Refresh tokens work once, so refreshes are serialised ([refreshLock]) and the new pair is saved before anyone uses
 * it. `invalid_grant` means the link is gone: the tokens are dropped and [onLost] is told.
 */
class TraktAuth(
    private val clientId: String,
    private val store: TokenStore,
    private val post: (path: String, body: JSONObject) -> HttpReply,
    private val now: () -> Long = System::currentTimeMillis,
) {
    var onLost: () -> Unit = {}
    private val refreshLock = Any()
    private var tokens: TraktTokens? = store.load()

    /** Changes with every link and unlink: a refresh that was under way then must not bring the old account back. */
    private var generation = 0

    val linked: Boolean @Synchronized get() = tokens != null

    @Synchronized fun save(t: TraktTokens) { generation++; tokens = t; store.save(t) }

    /** Forgets the tokens here and now, returning the access token so it can be revoked. */
    @Synchronized fun forget(): String? = tokens?.access.also { generation++; tokens = null; store.save(null) }

    @Synchronized private fun current() = generation to tokens

    /** Saves a refreshed pair unless the user unlinked meanwhile. */
    @Synchronized private fun replace(t: TraktTokens, generation: Int): Boolean {
        if (generation != this.generation) return false
        tokens = t
        store.save(t)
        return true
    }

    /** A usable access token. [rejected]: one the API just answered 401 to, so it is refreshed whatever its date. */
    fun access(rejected: String? = null): String {
        fun TraktTokens.usable() = access != rejected && expires.toEpochMilli() - now() > REFRESH_AHEAD_MS
        current().second?.takeIf { it.usable() }?.let { return it.access }
        synchronized(refreshLock) {
            val (generation, old) = current()
            old ?: throw TraktException(TraktProblem.LOST)
            if (old.usable()) return old.access // another thread refreshed it while this one waited
            val reply = post("/oauth/token", JSONObject().put("client_id", clientId).put("refresh_token", old.refresh)
                .put("grant_type", "refresh_token").put("redirect_uri", REDIRECT_URI))
            if (reply.status != 200) {
                val error = errorName(reply)
                android.util.Log.w("replayer.trakt", "renewal refused: ${reply.status} ${error ?: "no error name"}")
                if (reply.status == 400 && error == "invalid_grant") {
                    if (current().first == generation) { forget(); onLost() }
                    throw TraktException(TraktProblem.LOST)
                }
                throw TraktException.of(reply)
            }
            val fresh = parse(reply)
            if (!replace(fresh, generation)) {
                runCatching { revoke(fresh.access) }
                throw TraktException(TraktProblem.LOST)
            }
            return fresh.access
        }
    }

    fun requestCode(): DeviceCode {
        val reply = post("/oauth/device/code", JSONObject().put("client_id", clientId))
        if (reply.status != 200) throw TraktException.of(reply)
        return try {
            val o = JSONObject(String(reply.body))
            DeviceCode(
                o.getString("device_code"), o.getString("user_code"), o.getString("verification_url"),
                o.getInt("expires_in").coerceIn(1, 3600), o.getInt("interval").coerceIn(1, 60),
            ).also { require(it.deviceCode.isNotBlank() && it.userCode.length in 1..32 && isTrakts(it.url)) }
        } catch (e: Exception) {
            throw TraktException(TraktProblem.RESPONSE)
        }
    }

    fun poll(code: DeviceCode): PollResult {
        val reply = post("/oauth/device/token", JSONObject().put("code", code.deviceCode).put("client_id", clientId))
        return when (reply.status) {
            200 -> PollResult.Granted(parse(reply))
            400 -> PollResult.Pending
            429 -> PollResult.SlowDown
            418 -> PollResult.Denied
            404, 409, 410 -> PollResult.Expired
            else -> throw TraktException.of(reply)
        }
    }

    fun revoke(access: String) {
        val reply = post("/oauth/revoke", JSONObject().put("token", access).put("client_id", clientId))
        if (reply.status !in 200..299) throw TraktException.of(reply)
    }

    private fun parse(reply: HttpReply): TraktTokens = try {
        val o = JSONObject(String(reply.body))
        TraktTokens(o.getString("access_token"), o.getString("refresh_token"), Instant.ofEpochMilli(now()).plusSeconds(o.getLong("expires_in").coerceIn(1, 366L * 86_400)).truncatedTo(ChronoUnit.SECONDS))
            .also { require(it.access.isNotBlank() && it.refresh.isNotBlank()) }
    } catch (e: Exception) {
        throw TraktException(TraktProblem.RESPONSE)
    }

    private companion object {
        const val REFRESH_AHEAD_MS = 3_600_000L

        /** The one registered with the client id (standard F184). It is never opened: linking is by code. */
        const val REDIRECT_URI = "https://replayer.nubusoft.com/"

        /** The person is sent nowhere else. */
        fun isTrakts(url: String) = URI(url).let { u -> u.scheme == "https" && u.userInfo == null && u.host?.lowercase()?.let { it == "trakt.tv" || it.endsWith(".trakt.tv") } == true }
    }
}
