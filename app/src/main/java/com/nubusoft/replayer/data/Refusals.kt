// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import androidx.compose.runtime.mutableStateMapOf

/**
 * The providers and addons whose last word on the user's key was no (standard B449), by the requests that were made anyway: nothing is asked
 * for this. Each goes by its address and key, so with another it is another. In memory only, as those are secrets. Observable.
 */
internal object Refusals {
    private val refused = mutableStateMapOf<String, Unit>()

    fun has(who: String) = who in refused

    fun note(who: String, status: Int) {
        if (status == 401 || status == 403) { if (who !in refused) refused[who] = Unit } else if (status in 200..299) forget(who)
    }

    fun forget(who: String) { if (who in refused) refused -= who }
}
