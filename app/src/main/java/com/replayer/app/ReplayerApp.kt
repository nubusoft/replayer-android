// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app

import android.app.Application
import com.replayer.app.addon.AddonClient
import com.replayer.app.addon.AddonTitles
import com.replayer.app.addon.Addons
import com.replayer.app.addon.IdSources
import com.replayer.app.data.CatalogStore
import com.replayer.app.data.Playback
import com.replayer.app.data.Secrets
import com.replayer.app.data.imageLoader
import com.replayer.app.data.askedLanguage
import com.replayer.app.debrid.Debrid
import com.replayer.app.net.USER_AGENT
import com.replayer.app.network.NetworkExplorer
import com.replayer.app.network.NetworkTitles
import com.replayer.app.network.TitleSearch
import androidx.core.content.edit
import com.replayer.app.work.CatalogWork
import com.replayer.app.nebula.ConfigImporter
import com.replayer.app.ui.isOnline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Process-wide state: the catalog outlives activities (rotation, returning from the player). */
class ReplayerApp : Application() {
    lateinit var updates: com.replayer.app.data.AppUpdates
        private set
    lateinit var catalog: CatalogStore
        private set

    lateinit var userPrefs: com.replayer.app.data.UserPrefs
        private set

    lateinit var themes: com.replayer.app.themes.ThemeStore
        private set

    private val scope = MainScope()

    /** What is on disk being opened at launch: what syncs it waits for this. */
    lateinit var startup: Job
        private set

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        com.replayer.app.data.CrashLog.install(this)
        com.replayer.app.handover.Handover(this).apply()
        userPrefs = com.replayer.app.data.UserPrefs(getSharedPreferences("settings", MODE_PRIVATE)) { com.replayer.app.data.appLanguage(this) }
        com.replayer.app.ui.interfaceMode.value = userPrefs.interfaceMode
        com.replayer.app.ui.textSize.intValue = userPrefs.textSize
        themes = com.replayer.app.themes.ThemeStore(this, userPrefs).apply { load() }
        userPrefs.settleTheme(light = !com.replayer.app.ui.isTv(this) && com.replayer.app.ui.systemIsLight(this))
        com.replayer.app.ui.chosenTheme.value = com.replayer.app.ui.themeOf(userPrefs.theme)
        Playback.secrets = Secrets(getSharedPreferences("secrets", MODE_PRIVATE))
        Playback.secrets.run { if (lostServers) userPrefs.keepServers(networkServers.mapTo(HashSet()) { it.id }) }
        Playback.links = com.replayer.app.data.KeptLinks(getSharedPreferences("links", MODE_PRIVATE), { Playback.secrets })
        if (!BuildConfig.DEBUG) androidx.media3.common.util.Log.setLogger(com.replayer.app.player.PlainLog())
        com.replayer.app.player.FileFactsStore.init(this)
        com.replayer.app.data.Kept.init(cacheDir) { userPrefs.diskBytes(it) }
        coil3.SingletonImageLoader.setSafe(::imageLoader)
        com.replayer.app.player.Ahead.init(this) { userPrefs.prepare }
        Addons.ahead = { userPrefs.addonAhead }
        Playback.language = { com.replayer.app.data.appLanguage(this) }
        Playback.device = com.replayer.app.player.DeviceAnswers(this).apply { listen(this@ReplayerApp) }
        com.replayer.app.data.TmdbLogos.init(this)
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
                Playback.secrets.setUsenetAccounts(com.replayer.app.usenet.parseAccounts(servers))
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
        updates = com.replayer.app.data.AppUpdates(this, userPrefs, scope)
        val titles = NetworkTitles(java.io.File(filesDir, "network.sqlite"), userPrefs::networkTitles)
        NetworkTitles.shared = titles
        com.replayer.app.player.FileFactsStore.onRead = { uri, facts ->
            if (com.replayer.app.network.NetworkAddress.isOne(uri)) scope.launch(kotlinx.coroutines.Dispatchers.IO) { titles.correct(uri, facts) }
        }
        val addons = AddonClient(USER_AGENT)
        Addons.shared = Addons({ Playback.secrets }, addons, { on ->
            AddonTitles(java.io.File(filesDir, "addons.sqlite"), addons, on, IdSources(
                here = { type, ids -> catalog.current?.tmdbOf(type, ids).orEmpty() }, hereImdb = { type, id -> catalog.current?.imdbOf(type, id) },
                hasKey = { Playback.secrets.tmdbKey() != null }, language = { com.replayer.app.data.askedLanguage(Playback.language()) }, tmdb = { path -> Playback.secrets.tmdbKey()?.let { com.replayer.app.data.TmdbLogos.ask(path, it) } },
            ))
        }, lists = com.replayer.app.addon.KeptLists(java.io.File(noBackupFilesDir, "addon_files"), { Playback.secrets }))
        catalog = CatalogStore(filesDir, USER_AGENT, scope, { isOnline() }, { userPrefs.catalogFailure = it }) {
            userPrefs.catalogTitles = (it.movies + it.series).toInt()
            userPrefs.catalogUpdated = System.currentTimeMillis()
            NetworkExplorer.shared?.catalogUpdated()
        }
        catalog.failure.value = userPrefs.catalogFailure
        NetworkExplorer.shared = NetworkExplorer(
            scope, userPrefs, titles, { Playback.secrets.networkServers },
            search = { Playback.secrets.tmdbKey()?.let { key -> TitleSearch(askedLanguage(Playback.language())) { com.replayer.app.data.TmdbLogos.ask(it, key) } } },
            header = { uri, link -> com.replayer.app.player.FileFactsStore.readOrNull(this, uri, link) }, onChanged = { catalog.reload() },
        )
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
