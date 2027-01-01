// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import com.nubusoft.replayer.catalog.DeviceCaps
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.Part
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.debrid.DebridException
import com.nubusoft.replayer.nebula.NebulaResolver
import com.nubusoft.replayer.nebula.ResolveError
import com.nubusoft.replayer.nebula.ResolveException
import com.nubusoft.replayer.nebula.ResolvedLink
import com.nubusoft.replayer.nebula.ResolverConfig
import com.nubusoft.replayer.net.USER_AGENT
import com.nubusoft.replayer.player.AddonLink
import com.nubusoft.replayer.player.DeviceAnswers
import com.nubusoft.replayer.player.linkOpens
import java.net.URI

/** Turning a catalog file (`nebula://…`) or a loose hoster link into something to play: resolver → debrid → URL. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // [device] holds Media3 types.
object Playback {
    /**
     * The address and secret the Nebula provider brought, over the build's (local.properties in debug builds). The
     * identity is Replayer's own at its running version, never stored, so it can't go stale after an app update.
     */
    fun resolverConfig(): ResolverConfig {
        fun pick(f: ProviderField, default: String) = secrets.provider(f) ?: default
        return ResolverConfig(
            baseUrl = pick(ProviderField.URL, BuildConfig.RESOLVER_URL),
            userAgent = USER_AGENT,
            client = "replayer",
            version = BuildConfig.VERSION_NAME,
            secret = pick(ProviderField.SECRET, BuildConfig.RESOLVER_SECRET),
        )
    }

    private var resolverFor: Pair<ResolverConfig, NebulaResolver>? = null

    @Synchronized private fun resolver(): NebulaResolver {
        val config = resolverConfig()
        resolverFor?.takeIf { it.first == config }?.let { return it.second }
        return NebulaResolver(config, USER_AGENT, language = { askedLanguage(language()) }).also { resolverFor = config to it }
    }

    /** Set by [com.nubusoft.replayer.ReplayerApp] at start. */
    lateinit var secrets: Secrets
    internal lateinit var device: DeviceAnswers
    /** The app's language ([appLanguage]). */
    var language: () -> String = { "en" }

    /** What the screen shows, as last learned. For [com.nubusoft.replayer.catalog.SourcePicker]. */
    fun deviceCaps(): DeviceCaps = DeviceCaps(hdr = device.hdr.get().isNotEmpty())

    /** Whether [uri] is of a provider that is there but switched off (F7); one that was removed isn't off, it is missing. */
    fun isOff(uri: String): Boolean = when {
        uri.startsWith("nebula://") -> !secrets.nebulaEnabled && secrets.hasProvider()
        uri.startsWith("origin:") -> !secrets.originEnabled && secrets.originUrl.isNotEmpty()
        Addons.isOne(uri) -> Addons.of(uri, secrets.addons)?.on(Part.FILES) == false
        else -> false
    }

    internal var unlocker: (Debrid, key: String) -> com.nubusoft.replayer.debrid.Unlocker = { d, key -> d.client(key, USER_AGENT) }

    /** Hosters that only stream through a debrid service. */
    private val debridHosts = setOf("1fichier.com")

    /**
     * The playable URL. `nebula://` goes through the resolver; any link then through the configured debrid
     * services in [Debrid] order, passing over any that doesn't give one (standard B698). Blocking: call off the main thread. Throws
     * ResolveException or DebridException (NO_DEBRID when a hoster link needs an account that isn't set).
     */
    fun resolve(uri: String): ResolvedLink {
        // As it was given, and to nobody else: it can hold a key (standard B960, F165).
        if (Addons.isOne(uri)) return (Addons.shared ?: throw ResolveException(ResolveError.NOT_AVAILABLE)).file(uri).let { ResolvedLink(it.url, it.filename, addon = AddonLink(it.headers, it.source.sizeBytes.takeIf { size -> size > 0 }, Addons.of(uri, secrets.addons)?.atHome == true)) }
        if (uri.startsWith("nebula://") && !secrets.nebulaEnabled) throw ResolveException(ResolveError.NOT_CONFIGURED)
        val link = if (uri.startsWith("nebula://")) resolver().resolve(uri) else ResolvedLink(uri, null)
        val host = runCatching { URI(link.url).host?.lowercase() }.getOrNull().orEmpty()
        val needsDebrid = debridHosts.any { host == it || host.endsWith(".$it") }
        val services = Debrid.entries.mapNotNull { d -> secrets.key(d)?.let { d to unlocker(d, it) } }
        if (services.isEmpty()) {
            if (needsDebrid) throw DebridException(NO_DEBRID, null)
            return link
        }
        val failures = mutableListOf<DebridException>()
        for ((d, service) in services) {
            try {
                return link.copy(url = service.unlock(link.url), via = d.label)
            } catch (e: DebridException) {
                e.service = d
                failures += e
            }
        }
        // What a service doesn't take plays as it is, unless it is a hoster's. A service that failed says more than one that only doesn't take it.
        if (needsDebrid || failures.none { it.unsupported }) throw failures.firstOrNull { !it.unsupported } ?: failures.first()
        return link
    }

    const val NO_DEBRID = "NO_DEBRID"

    private val locks = KeyLocks()
    /** Set by [com.nubusoft.replayer.ReplayerApp] at start. */
    var links: KeptLinks? = null
    /** Whether a link opens. Blocking. */
    internal var linkWorks: (link: ResolvedLink) -> Boolean = ::linkOpens
    /** When a file's link was last given or seen to work, on the device's own clock. */
    private val lastWorked = java.util.concurrent.ConcurrentHashMap<String, Long>()
    /** The files whose address last given is where an addon's link led ([KeptLinks.led]). */
    private val led: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /**
     * [resolve], or the link given for an earlier play, by [Preparer] or for a preview while it works (B809). One that hasn't been used for
     * [LINK_TTL_MS] is opened first: if it is dead, another is asked for. Of an addon's, where its link led goes before the link itself. Asked for twice at once, the second one waits for the first one's.
     */
    fun resolveCached(uri: String): ResolvedLink = locks.withKey(uri) {
        val clock = android.os.SystemClock.elapsedRealtime()
        val kept = if (isOff(uri)) null else links?.get(uri)?.first
        fun ResolvedLink.noting(own: ResolvedLink) = also { it.addon?.onLed = { to -> links?.led(uri, own.url, to) } }
        for (link in if (kept == null) emptyList() else listOfNotNull(if (Addons.isOne(uri)) links?.led(uri) else null, kept)) {
            if (link === kept) led -= uri else led += uri
            link.noting(kept!!)
            if (lastWorked[uri]?.let { clock - it < LINK_TTL_MS } == true) return@withKey link
            // Opening something else than the file, it is no better than dead (standard F168).
            if (linkWorks(link) && link.addon?.isAnother != true) return@withKey link.also { lastWorked[uri] = clock }
            forget(uri)
        }
        val round = links?.round ?: 0
        val link = resolve(uri).copy(keptAs = uri)
        // A loose link that no service changed is no more than its own address.
        if (link.url != uri) links?.put(uri, link, round)
        led -= uri
        lastWorked[uri] = clock
        link.noting(link)
    }

    /** An expired or refused link: the next [resolveCached] asks again, or tries the addon's own if this was where it had led. */
    fun forget(uri: String) {
        lastWorked.remove(uri)
        if (led.remove(uri)) {
            links?.led(uri, null, null)
            return
        }
        links?.forget(uri)
        Addons.shared?.forget(uri)
    }

    const val LINK_TTL_MS = 10 * 60_000L
}
