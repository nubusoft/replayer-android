// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.content.SharedPreferences
import androidx.core.content.edit
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.player.AddonLink
import java.net.URI
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/**
 * The link each file's provider last gave (standard F143, B809), for up to 7 days, by the hash of the file. Such a link opens the file
 * for whoever has it: it is sealed as keys are ([Secrets.encrypt]), and never logged nor sent anywhere. Any thread.
 */
class KeptLinks(private val prefs: SharedPreferences, private val secrets: () -> Secrets, private val now: () -> Long = System::currentTimeMillis) {
    /** Goes up each time a provider, a service or everything is forgotten: what was asked before that isn't kept. */
    @Volatile var round = 0
        private set

    /** With the time it was given. */
    @Synchronized fun get(uri: String): Pair<ResolvedLink, Long>? {
        val key = hashOf(uri)
        val kept = prefs.getString(key, null)?.let(::entry) ?: return null
        val link = if (kept.good()) runCatching { JSONObject(secrets().decrypt(kept.sealed)) }.getOrNull() else null
        if (link == null) return null.also { prefs.edit { remove(key) } }
        val headers = link.optJSONObject("headers")?.let { o -> o.keys().asSequence().associateWith(o::getString) }
        return ResolvedLink(link.getString("url"), link.optString("filename").ifEmpty { null }, kept.service.ifEmpty { null }, keptAs = uri, kept = true, addon = headers?.let { AddonLink(it, link.optLong("size").takeIf { size -> size > 0 }, atHome(uri)) }) to kept.at
    }

    private fun atHome(uri: String) = Addons.of(uri, secrets().addons)?.atHome == true

    /** Where the link of an addon's file led the last time (standard F143, B809), to be asked with none of the addon's headers (F165). */
    @Synchronized fun led(uri: String): ResolvedLink? {
        val kept = prefs.getString(hashOf(uri), null)?.let(::entry)?.takeIf { it.good() } ?: return null
        val link = runCatching { JSONObject(secrets().decrypt(kept.sealed)) }.getOrNull() ?: return null
        val url = link.optString("led").ifEmpty { null }?.takeIf { now() - link.optLong("ledAt") in 0 until LASTS_MS && expiryOf(it).let { until -> until == null || now() < until - EARLY_MS } } ?: return null
        return ResolvedLink(url, link.optString("filename").ifEmpty { null }, keptAs = uri, kept = true, addon = AddonLink(size = link.optLong("size").takeIf { it > 0 }, atHome = atHome(uri)))
    }

    /** The link of the file at [uri], which is still [from], led [to] an address on another host; null: that one is dead. */
    @Synchronized fun led(uri: String, from: String?, to: String?) {
        val key = hashOf(uri)
        val text = prefs.getString(key, null) ?: return
        val kept = entry(text) ?: return
        val link = runCatching { JSONObject(secrets().decrypt(kept.sealed)) }.getOrNull() ?: return
        if (to != null) {
            fun host(url: String) = runCatching { URI(url) }.getOrNull()?.takeIf { it.scheme.equals("https", ignoreCase = true) }?.host?.lowercase()
            if (link.optString("url") != from || host(to).let { it == null || it == host(from) }) return
            link.put("led", to).put("ledAt", now())
        } else if (link.remove("led") == null) return
        val sealed = runCatching { secrets().encrypt(link.toString()) }.getOrNull() ?: return
        prefs.edit { putString(key, text.substringBeforeLast('|') + "|" + sealed) }
    }

    /** [round]: what it was when [link] was asked for. */
    @Synchronized fun put(uri: String, link: ResolvedLink, round: Int) {
        if (round != this.round) return
        // Without the Keystore it isn't kept, and will be asked for again.
        val sealed = runCatching { secrets().encrypt(JSONObject().put("url", link.url).put("filename", link.filename.orEmpty()).putOpt("headers", link.addon?.let { JSONObject(it.headers) }).putOpt("size", link.addon?.size).toString()) }.getOrNull() ?: return
        val key = hashOf(uri)
        val others = prefs.all.filterKeys { it != key }.mapValues { (_, v) -> (v as? String)?.let(::entry) }
        val gone = others.filterValues { it?.good() != true }.keys
        val old = (others - gone).entries.sortedByDescending { it.value!!.at }.drop(MOST - 1).map { it.key }
        prefs.edit {
            (gone + old).forEach(::remove)
            putString(key, listOf(now(), expiryOf(link.url)?.minus(EARLY_MS) ?: Long.MAX_VALUE, providerOf(uri), link.via.orEmpty(), sealed).joinToString("|"))
        }
    }

    @Synchronized fun forget(uri: String) = prefs.edit { remove(hashOf(uri)) }

    /** [giver] was removed or its key changed: a provider of [providerOf], or a debrid service's label. */
    @Synchronized fun forgetFrom(giver: String) {
        round++
        val its = prefs.all.filterValues { v -> (v as? String)?.let(::entry).let { it == null || it.provider == giver || it.service == giver } }.keys
        if (its.isNotEmpty()) prefs.edit { its.forEach(::remove) }
    }

    @Synchronized fun empty() {
        round++
        prefs.edit { clear() }
    }

    private class Entry(val at: Long, val until: Long, val provider: String, val service: String, val sealed: String)

    private fun entry(text: String): Entry? = text.split('|').takeIf { it.size == 5 }?.let { (at, until, provider, service, sealed) ->
        Entry(at.toLongOrNull() ?: return null, until.toLongOrNull() ?: return null, provider, service, sealed)
    }

    private fun Entry.good() = now().let { it - at in 0 until LASTS_MS && it < until }

    companion object {
        const val NEBULA = "nebula"
        const val LASTS_MS = 7 * 24 * 60 * 60_000L
        const val MOST = 2000
        /** How long before its end a link is no longer used (F176). */
        private const val EARLY_MS = 60_000L

        /** An addon by its id, which goes before the last `/`. */
        private fun providerOf(uri: String) = if (uri.startsWith("nebula://")) NEBULA else if (Addons.isOne(uri)) uri.substringBefore('/') else ""
    }
}

/** When [url] itself says it stops working, in ms, as signed links of S3 and Google Cloud Storage or an `expires` write it (standard F176). Null: it doesn't say. */
internal fun expiryOf(url: String): Long? {
    val query = runCatching { URI(url).rawQuery }.getOrNull()?.split('&')?.map { it.substringBefore('=') to it.substringAfter('=', "") } ?: return null
    fun said(name: String) = query.firstOrNull { it.first == name }?.second
    for (by in listOf("X-Amz", "X-Goog")) {
        val lasts = said("$by-Expires")?.toLongOrNull() ?: continue
        val from = runCatching { LocalDateTime.parse(said("$by-Date"), SIGNED_AT).toEpochSecond(ZoneOffset.UTC) }.getOrNull() ?: continue
        return (from + lasts) * 1000
    }
    return query.firstNotNullOfOrNull { (name, value) -> value.takeIf { name.equals("expires", ignoreCase = true) && SECONDS.matches(it) }?.toLong() }?.let { it * 1000 }
}

/** From 1000000000 to 9999999999, since 1970. */
private val SECONDS = Regex("[1-9][0-9]{9}")
private val SIGNED_AT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
