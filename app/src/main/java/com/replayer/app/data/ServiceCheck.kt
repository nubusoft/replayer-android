// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import com.replayer.app.addon.Addon
import com.replayer.app.addon.AddonRefused
import com.replayer.app.addon.Addons
import com.replayer.app.addon.Refusal
import com.replayer.app.debrid.Debrid
import com.replayer.app.debrid.DebridException
import com.replayer.app.origin.Origin
import com.replayer.app.usenet.NntpClient
import com.replayer.app.usenet.NntpLoginRefused
import com.replayer.app.usenet.UsenetAccount

/** What a service says about the user's key or login. */
enum class ServiceCheck {
    OK,
    /** The key is right, but the account can't unlock links. */
    NOT_PREMIUM,
    REFUSED,
    /** No clear answer (no connection, the service is down): says nothing about the key. */
    UNKNOWN,
}

/** A server is asked when its login is new, or was saved while off, when it is asked nothing (standard F7, F16, B408). */
internal fun UsenetAccount.mustBeAsked(saved: List<UsenetAccount>) = enabled && saved.none { it.enabled && it.sameLogin(this) }

internal fun UsenetAccount.sameLogin(other: UsenetAccount) =
    host == other.host && port == other.port && user == other.user && password == other.password

/** Asks each service whether it takes the user's key. Each one is sent only to its own service. Blocking. */
internal object ServiceChecks {
    private const val USER_AGENT = "replayer-android/${com.replayer.app.BuildConfig.VERSION_NAME}"

    fun debrid(d: Debrid, key: String): ServiceCheck = of { if (d.client(cleanKey(key), USER_AGENT).account()) ServiceCheck.OK else ServiceCheck.NOT_PREMIUM }
    fun tmdb(key: String): ServiceCheck = of { ofStatus(TmdbLogos.status(cleanKey(key))) }
    fun origin(origin: Origin): ServiceCheck = of { ofStatus(origin.status()) }
    /** Reads its manifest again, and keeps what it says (standard B941). One that isn't an addon any more has refused; one that doesn't answer hasn't. */
    fun addon(addon: Addon): ServiceCheck = of {
        try {
            Addons.shared!!.check(addon)
            ServiceCheck.OK
        } catch (e: AddonRefused) {
            if (e.why == Refusal.UNREACHABLE) ServiceCheck.UNKNOWN else ServiceCheck.REFUSED
        }
    }
    fun usenet(account: UsenetAccount): ServiceCheck = of { NntpClient(account).use { it.connect() }; ServiceCheck.OK }

    fun ofStatus(status: Int): ServiceCheck = when (status) {
        in 200..299 -> ServiceCheck.OK
        401, 403 -> ServiceCheck.REFUSED
        else -> ServiceCheck.UNKNOWN
    }

    /** Only the kind of failure is kept: messages could repeat what was sent. */
    fun of(ask: () -> ServiceCheck): ServiceCheck = try {
        ask()
    } catch (e: InterruptedException) {
        throw e
    } catch (e: Exception) {
        if (e is NntpLoginRefused || e is DebridException && e.badKey) ServiceCheck.REFUSED else ServiceCheck.UNKNOWN
    }
}
