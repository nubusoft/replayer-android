// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer

import android.app.Application
import com.nubusoft.replayer.addon.AddonClient
import com.nubusoft.replayer.addon.AddonTitles
import com.nubusoft.replayer.addon.Addons
import com.nubusoft.replayer.addon.IdSources
import com.nubusoft.replayer.data.CatalogStore
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.imageLoader
import com.nubusoft.replayer.data.askedLanguage
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.net.USER_AGENT
import com.nubusoft.replayer.network.NetworkExplorer
import com.nubusoft.replayer.network.NetworkTitles
import com.nubusoft.replayer.network.TitleSearch
import androidx.core.content.edit
import com.nubusoft.replayer.work.CatalogWork
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.ui.isOnline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Process-wide state: the catalog outlives activities (rotation, returning from the player). */
class ReplayerApp : Application() {
    lateinit var updates: com.nubusoft.replayer.data.AppUpdates
        private set
    lateinit var catalog: CatalogStore
        private set

    lateinit var userPrefs: com.nubusoft.replayer.data.UserPrefs
        private set

    lateinit var themes: com.nubusoft.replayer.themes.ThemeStore
        private set

    /** What was watched and left, for the app and for what works while it is closed. Not secret: plain app-private preferences. */
    val library by lazy {
        val prefs = getSharedPreferences("library", MODE_PRIVATE)
        com.nubusoft.replayer.data.Library(prefs.getString("json", null)) { prefs.edit { putString("json", it) } }
    }

    /** Null in a build without a client id: nothing of Trakt is then anywhere (standard B993). */
    var trakt: com.nubusoft.replayer.trakt.Trakt? = null
        private set

    private val scope = MainScope()

    /** What is on disk being opened at launch: what syncs it waits for this. */
    lateinit var startup: Job
        private set

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        com.nubusoft.replayer.data.CrashLog.install(this)
        com.nubusoft.replayer.handover.Handover(this).apply()
        userPrefs = com.nubusoft.replayer.data.UserPrefs(getSharedPreferences("settings", MODE_PRIVATE)) { com.nubusoft.replayer.data.appLanguage(this) }
        com.nubusoft.replayer.ui.interfaceMode.value = userPrefs.interfaceMode
        com.nubusoft.replayer.ui.textSize.intValue = userPrefs.textSize
        themes = com.nubusoft.replayer.themes.ThemeStore(this, userPrefs).apply { load() }
        userPrefs.settleTheme(light = !com.nubusoft.replayer.ui.isTv(this) && com.nubusoft.replayer.ui.systemIsLight(this))
        com.nubusoft.replayer.ui.chosenTheme.value = com.nubusoft.replayer.ui.themeOf(userPrefs.theme)
        Playback.secrets = Secrets(getSharedPreferences("secrets", MODE_PRIVATE))
        Playback.secrets.run { if (lostServers) userPrefs.keepServers(networkServers.mapTo(HashSet()) { it.id }) }
        Playback.links = com.nubusoft.replayer.data.KeptLinks(getSharedPreferences("links", MODE_PRIVATE), { Playback.secrets })
        if (!BuildConfig.DEBUG) androidx.media3.common.util.Log.setLogger(com.nubusoft.replayer.player.PlainLog())
        com.nubusoft.replayer.player.FileFactsStore.init(this)
        com.nubusoft.replayer.data.Kept.init(cacheDir) { userPrefs.diskBytes(it) }
        coil3.SingletonImageLoader.setSafe(::imageLoader)
        com.nubusoft.replayer.player.Ahead.init(this) { userPrefs.prepare }
        Addons.ahead = { userPrefs.addonAhead }
        Playback.language = { com.nubusoft.replayer.data.appLanguage(this) }
        Playback.device = com.nubusoft.replayer.player.DeviceAnswers(this).apply { listen(this@ReplayerApp) }
        com.nubusoft.replayer.data.TmdbLogos.init(this)
        // Debug and perf builds may carry test keys from local.properties. Each is sealed once, exactly as if typed in Settings,
        // so Settings shows what is used and Remove sticks until the app's data is cleared.
        val prefs = getSharedPreferences("debug", MODE_PRIVATE)
        if (BuildConfig.DEBUG_ORIGIN_URL.isNotEmpty() && !prefs.getBoolean("originSeeded", false)) {
            val secrets = Playback.secrets
            if (secrets.originUrl.isEmpty() && secrets.validCatalogs(BuildConfig.DEBUG_ORIGIN_URL, BuildConfig.DEBUG_ORIGIN_KEY, true)) {
                secrets.setCatalogs(BuildConfig.DEBUG_ORIGIN_URL, BuildConfig.DEBUG_ORIGIN_KEY, true, secrets.nebulaEnabled)
                prefs.edit { putBoolean("originSeeded", true) }
            }
        }
        if (BuildConfig.DEBUG_USENET != "[]" && !prefs.getBoolean("usenetSeeded", false)) {
            if (Playback.secrets.usenetAccounts.isEmpty()) {
                val servers = org.json.JSONArray(BuildConfig.DEBUG_USENET)
                for (i in 0 until servers.length()) {
                    val item = servers.getJSONObject(i)
                    item.put("enabled", true).put("name", item.getString("host"))
                }
                Playback.secrets.setUsenetAccounts(com.nubusoft.replayer.usenet.parseAccounts(servers))
            }
            prefs.edit { putBoolean("usenetSeeded", true) }
        }
        if (BuildConfig.DEBUG_ALLDEBRID_KEY.isNotEmpty() && !prefs.getBoolean("alldebridSeeded", false)) {
            Playback.secrets.setKey(Debrid.ALLDEBRID, BuildConfig.DEBUG_ALLDEBRID_KEY)
            prefs.edit { putBoolean("alldebridSeeded", true) }
        }
        if (BuildConfig.DEBUG_TMDB_KEY.isNotEmpty() && !prefs.getBoolean("tmdbSeeded", false)) {
            Playback.secrets.setTmdbKey(BuildConfig.DEBUG_TMDB_KEY)
            prefs.edit { putBoolean("tmdbSeeded", true) }
        }
        updates = com.nubusoft.replayer.data.AppUpdates(this, userPrefs, scope)
        val titles = NetworkTitles(java.io.File(filesDir, "network.sqlite"), userPrefs::networkTitles)
        NetworkTitles.shared = titles
        com.nubusoft.replayer.player.FileFactsStore.onRead = { uri, facts ->
            if (com.nubusoft.replayer.network.NetworkAddress.isOne(uri)) scope.launch(kotlinx.coroutines.Dispatchers.IO) { titles.correct(uri, facts) }
        }
        val addons = AddonClient(USER_AGENT)
        Addons.shared = Addons({ Playback.secrets }, addons, { on ->
            AddonTitles(java.io.File(filesDir, "addons.sqlite"), addons, on, IdSources(
                here = { type, ids -> catalog.current?.tmdbOf(type, ids).orEmpty() }, hereImdb = { type, id -> catalog.current?.imdbOf(type, id) },
                hasKey = { Playback.secrets.tmdbKey() != null }, language = { com.nubusoft.replayer.data.askedLanguage(Playback.language()) }, tmdb = { path -> Playback.secrets.tmdbKey()?.let { com.nubusoft.replayer.data.TmdbLogos.ask(path, it) } },
            ))
        }, lists = com.nubusoft.replayer.addon.KeptLists(java.io.File(noBackupFilesDir, "addon_files"), { Playback.secrets }))
        catalog = CatalogStore(filesDir, USER_AGENT, scope, { isOnline() }, { userPrefs.catalogFailure = it }) {
            userPrefs.catalogTitles = (it.movies + it.series).toInt()
            userPrefs.catalogUpdated = System.currentTimeMillis()
            NetworkExplorer.shared?.catalogUpdated()
        }
        catalog.failure.value = userPrefs.catalogFailure
        library.canAsk = { catalog.titles?.canAsk(it) == true }
        trakt = com.nubusoft.replayer.trakt.createTrakt(this, scope)
        catalog.onOpened = { trakt?.let { t -> scope.launch { t.catalogChanged() } } }
        NetworkExplorer.shared = NetworkExplorer(
            scope, userPrefs, titles, { Playback.secrets.networkServers },
            search = { Playback.secrets.tmdbKey()?.let { key -> TitleSearch(askedLanguage(Playback.language())) { com.nubusoft.replayer.data.TmdbLogos.ask(it, key) } } },
            header = { uri, link -> com.nubusoft.replayer.player.FileFactsStore.readOrNull(this, uri, link) }, onChanged = { catalog.reload() },
        )
        // The addons' titles may need it: they are asked for again at once, whoever set it (standard F181).
        Playback.secrets.onTmdbKey = { Addons.shared?.titles?.forget(); catalog.reload() }
        startup = scope.launch {
            catalog.open()
            seedDebugCatalog(prefs)
        }
        // Idempotent (KEEP): re-asserts the setting on every start, so an update or a cleared job queue heals itself.
        CatalogWork.apply(this, userPrefs.backgroundSync)
    }

    /** Each time the app comes to the front: brings the catalog up to date if it is due, or if there is none on disk yet. */
    fun onAppShown() {
        updates.onAppShown()
        scope.launch {
            startup.join()
            trakt?.opened()
            // What they give may have changed since yesterday.
            launch(Dispatchers.IO) { if (Addons.shared?.refresh() == true) catalog.reload() }
            // Without Nebula nothing says that the catalog is being updated.
            val alone = userPrefs.catalogBoot == null || !Playback.secrets.nebulaEnabled
            NetworkExplorer.shared?.start(if (alone) { last -> CatalogWork.due(last, System.currentTimeMillis()) } else null)
            val boot = userPrefs.catalogBoot ?: return@launch
            if (catalog.current?.hasNebula != true || CatalogWork.due(userPrefs.catalogUpdated, System.currentTimeMillis())) catalog.refresh(boot)
        }
    }

    /**
     * Debug builds may carry the addon ZIP from local.properties: imported once, through the same code path as
     * Settings, when no catalog is configured. A failure is retried on the next launch; nothing is logged (the URL is
     * user configuration).
     */
    private suspend fun seedDebugCatalog(prefs: android.content.SharedPreferences) {
        val url = BuildConfig.DEBUG_CATALOG_ZIP
        if (url.isEmpty() || userPrefs.catalogBoot != null || prefs.getBoolean("catalogSeeded", false)) return
        val imported = runCatching { withContext(Dispatchers.IO) { ConfigImporter.download(url) } }.getOrNull() ?: return
        ConfigImporter.install(imported, userPrefs)
        prefs.edit { putBoolean("catalogSeeded", true) }
    }
}
