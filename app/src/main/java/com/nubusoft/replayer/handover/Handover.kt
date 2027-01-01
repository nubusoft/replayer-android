// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.handover

import android.app.LocaleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.util.AtomicFile
import com.nubusoft.replayer.addon.Addon
import com.nubusoft.replayer.data.APP_LANGUAGES
import com.nubusoft.replayer.data.Library
import com.nubusoft.replayer.data.Playback
import com.nubusoft.replayer.data.ProviderField
import com.nubusoft.replayer.data.UserPrefs
import com.nubusoft.replayer.data.cleanKey
import com.nubusoft.replayer.data.readable
import com.nubusoft.replayer.debrid.Debrid
import com.nubusoft.replayer.nebula.Boot
import com.nubusoft.replayer.nebula.ConfigImporter
import com.nubusoft.replayer.network.NetworkServer
import com.nubusoft.replayer.network.parseServers
import com.nubusoft.replayer.network.toJson
import com.nubusoft.replayer.origin.Origin
import com.nubusoft.replayer.themes.ThemeFile
import com.nubusoft.replayer.usenet.UsenetAccount
import com.nubusoft.replayer.usenet.parseAccounts
import com.nubusoft.replayer.usenet.toJson
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import kotlin.concurrent.thread

/** What can be left out of what the previous Replayer hands over, for the person to enter again. */
enum class Part { ALLDEBRID, TORBOX, TMDB, NEBULA, ORIGIN, ADDONS, USENET, NETWORK, THEMES }

/** All of the previous Replayer's, checked, and its secrets already sealed with Replayer's key. */
class Handed internal constructor(val missing: Set<Part>, internal val staged: JSONObject) {
    override fun toString() = "Handed(redacted)"
}

/** Why nothing can be taken (standard F147). */
enum class Why { ABSENT, NEWER, UNREADABLE, SPACE, /** It gave nothing in time. */ SILENT }

/** Nothing can be taken. [what] it was, for the log: never a value, nor an error's own text, which may quote one. */
class HandoverRefused(val why: Why, val what: String) : Exception("$why: $what")

/** Replayer holds something of the person's, which nothing replaces (standard F148). */
class HoldsData : Exception("there is data here")

/**
 * Takes over the data of the previous Replayer, the same app under its first id, `com.replayer.app` (standard F144 to F150). [read] gets and checks everything; [stage] leaves it whole on
 * the disk, which is the moment it is taken; [apply] puts it in place when the app starts again, before anything reads it.
 */
class Handover(private val context: Context) {
    /** `com.replayer.app`, and a development build's own. */
    val previous = "com.replayer.app" + context.packageName.removePrefix("com.nubusoft.replayer")
    private val authority = "$previous.handover"

    private val staged = AtomicFile(File(context.filesDir, STAGED))
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)

    fun installed() = context.packageManager.run { checkSignatures(context.packageName, previous) != PackageManager.SIGNATURE_UNKNOWN_PACKAGE }

    /** The previous Replayer itself: its package, signed with Replayer's own certificate. */
    fun genuine() = context.packageManager.checkSignatures(context.packageName, previous) == PackageManager.SIGNATURE_MATCH

    /** Whether it hands its data over, which it does from 1.0.1 on (F150), with a provider that is its own (F144). */
    @Suppress("DEPRECATION")
    fun provides() = genuine() && context.packageManager.resolveContentProvider(authority, 0)?.packageName == previous

    /** Opens it as its icon would. */
    fun open() {
        val icon = context.packageManager.run { (if (hasSystemFeature(PackageManager.FEATURE_LEANBACK)) getLeanbackLaunchIntentForPackage(previous) else null) ?: getLaunchIntentForPackage(previous) }
        try {
            context.startActivity(icon ?: return)
        } catch (_: ActivityNotFoundException) {
            Log.w(TAG, "the previous app can't be opened")
        }
    }

    /** Android asks as well. */
    fun uninstall() {
        try {
            context.startActivity(Intent(Intent.ACTION_DELETE, "package:$previous".toUri()))
        } catch (_: ActivityNotFoundException) {
            Log.w(TAG, "this system has no page to uninstall an app")
        }
    }

    /** Tells the previous Replayer that its data is in place here, so that it only offers to open Replayer (F149). If it can't be told, nothing changes here. Blocking. */
    fun tell() {
        if (!provides()) return
        try {
            context.contentResolver.call("content://$authority".toUri(), "taken", null, null)
            Log.i(TAG, "told the previous app")
        } catch (_: Exception) {
            Log.w(TAG, "the previous app couldn't be told")
        }
    }

    /** Whether Replayer has something of the person's (standard F148). Changed settings alone aren't. */
    fun holds(): Boolean {
        val secrets = Playback.secrets
        return UserPrefs(prefs("settings")).catalogBoot != null || secrets.originUrl.isNotEmpty() || secrets.addons.isNotEmpty() || secrets.hasTmdbKey() || Debrid.entries.any(secrets::has) ||
            secrets.usenetAccounts.isNotEmpty() || secrets.networkServers.isNotEmpty() || Library(prefs("library").getString("json", null)) {}.counts().toList().any { it > 0 }
    }

    /** Whether to offer it (standard F150): the previous Replayer is here, nothing of the person's is, and it wasn't brought already, as one with nothing in it leaves nothing here. */
    fun offers() = genuine() && !prefs(RESULT).getBoolean(TAKEN, false) && !holds()

    /** Whether the previous Replayer is still here with nothing left to give (F149). */
    fun spent() = genuine() && !offers()

    /** Whoever asks, nothing of the person's is ever replaced. Throws [HoldsData]. */
    fun mustBeEmpty() { if (holds()) throw HoldsData() }

    /**
     * [read], within [limit] milliseconds. A call to another app can't be interrupted, so it has a thread of its own: past the limit, or once the
     * caller is cancelled, nobody waits for it and what it brings goes nowhere.
     */
    suspend fun answer(limit: Long): Handed {
        val answer = CompletableDeferred<Handed>()
        thread(name = "handover", isDaemon = true) { answer.completeWith(runCatching { read() }) }
        return withTimeoutOrNull(limit) { answer.await() } ?: throw HandoverRefused(Why.SILENT, "no answer in time")
    }

    /** Everything the previous Replayer has, checked. Nothing of Replayer's changes. Blocking. Throws [HandoverRefused] and [HoldsData]. */
    fun read(): Handed {
        mustBeEmpty()
        if (!provides()) throw HandoverRefused(Why.ABSENT, previous)
        Log.i(TAG, "asking the previous app")
        val manifest = json("manifest.json", SMALL)
        val format = manifest.opt("format") as? Int ?: throw HandoverRefused(Why.UNREADABLE, "manifest.json")
        if (format != FORMAT) throw HandoverRefused(Why.NEWER, "format $format")
        val settings = settings(json("settings.json", MEDIUM))
        val language = settings.remove("x_language") as? String
        val secrets = json("secrets.json", LARGE)
        val library = Library(json("library.json", LARGE).toString()) {}
        val missing = sortedSetOf<Part>()
        val themes = themes { missing += Part.THEMES }
        Log.i(TAG, "the previous app answered ${4 + themes.length()} files")

        val sealed = JSONObject()
        fun seal(name: String, clear: String) = sealed.put(name, try { Playback.secrets.encrypt(clear) } catch (_: Exception) { throw HandoverRefused(Why.UNREADABLE, "AndroidKeyStore") })
        /** A secret that is there: null, with [part] missing, if the previous app couldn't open it or [valid] refuses it. */
        fun <T : Any> secret(name: String, part: Part, valid: (String) -> T?): T? {
            if (!secrets.has(name)) return null
            return (secrets.opt(name) as? String)?.let { runCatching { valid(it) }.getOrNull() }.also { if (it == null) missing += part }
        }
        fun key(name: String, part: Part) = secret(name, part) { cleanKey(it).takeIf { k -> k.length in 1..MAX_KEY } }?.also { seal(name, it) }
        fun <T : Any> servers(name: String, part: Part, most: Int, id: (T) -> String, read: (JSONArray) -> T?, write: (T) -> JSONObject): List<T> {
            val stored = secret(name, part) { JSONArray(it) } ?: return emptyList()
            val good = stored.readable(name, id, read).take(most)
            if (good.size < stored.length()) missing += part
            if (good.isNotEmpty()) seal(name, JSONArray(good.map(write)).toString())
            return good
        }

        key(Debrid.ALLDEBRID.pref, Part.ALLDEBRID)
        key(Debrid.TORBOX.pref, Part.TORBOX)
        key("tmdb_api_key", Part.TMDB)
        servers("usenet", Part.USENET, UsenetAccount.MAX_CONNECTIONS, UsenetAccount::id, { parseAccounts(it).single() }) { it.toJson(includePassword = true) }
        val network = servers("network", Part.NETWORK, NetworkServer.MAX, NetworkServer::id, { parseServers(it).single() }) { it.toJson(includePassword = true) }
        (secrets.opt("usenetLimit") as? Int)?.let { sealed.put("usenetLimit", it) }

        servers("addons", Part.ADDONS, Int.MAX_VALUE, Addon::id, { Addon.parse(it.getJSONObject(0)) }, Addon::toJson)

        // Whether Nebula is on, and Origin's address, which comes with its key or not at all (F52).
        val catalogs = runCatching { JSONObject(secrets.getString("catalogSettings")) }.getOrDefault(JSONObject())
        val kept = JSONObject()
        (catalogs.opt("nebula") as? Boolean)?.let { kept.put("nebula", it) }
        val url = (catalogs.opt("url") as? String).orEmpty()
        if (url.isNotEmpty() || secrets.has("originKey")) {
            val key = secret("originKey", Part.ORIGIN) { it.also { key -> Origin(url, key) } }
            if (key == null) missing += Part.ORIGIN else {
                seal("originKey", key)
                kept.put("url", url).put("enabled", catalogs.opt("enabled") == true)
            }
        }
        if (kept.length() > 0) sealed.put("catalogSettings", kept.toString())

        val boot = settings.opt("catalog_boot")
        val nebula = boot != null && runCatching { Boot.parse(JSONObject(boot as String)) }.isSuccess
        if (boot != null && !nebula) { settings.remove("catalog_boot"); missing += Part.NEBULA }
        if (nebula) {
            secret(ProviderField.URL.pref, Part.NEBULA) { it.also(ConfigImporter::validateResolverUrl) }?.let { seal(ProviderField.URL.pref, it) }
            secret(ProviderField.SECRET.pref, Part.NEBULA) { it.takeIf { s -> s.length in 1..4096 } }?.let { seal(ProviderField.SECRET.pref, it) }
        }

        val all = JSONObject().put("settings", settings).put("secrets", sealed).put("library", library.encode()).put("themes", themes)
            .put("language", language?.let { Locale.forLanguageTag(it).language }?.takeIf { it in APP_LANGUAGES }.orEmpty())
            .put("servers", JSONArray(network.map { it.id })).put("missing", JSONArray(missing.map { it.name }))
        return Handed(missing, all)
    }

    /** The settings as they are stored, but for what was only about that app's own versions, where it looked for them included, and its downloaded catalog (F145). */
    private fun settings(stored: JSONObject) = JSONObject().apply {
        for (name in stored.keys()) if (name.removePrefix("x_") !in NOT_TAKEN) stored.get(name).let { if (it is String || it is Boolean || it is Int || it is Long) put(name, it) }
    }

    /** By their file's name. [lost]: one of them isn't a theme. */
    private fun themes(lost: () -> Unit): JSONObject {
        val names = asked("themes") {
            context.contentResolver.query("content://$authority/themes".toUri(), arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> buildList<String> { while (c.moveToNext() && size < MAX_THEMES) add(c.getString(0)) } }
        }
        return JSONObject().apply {
            for (name in names) runCatching {
                require(THEME.matches(name))
                put(name, text("themes/$name", SMALL).also { ThemeFile.read(it, name.removeSuffix(ThemeFile.EXTENSION)) })
            }.onFailure { lost() }
        }
    }

    private fun json(name: String, most: Int): JSONObject = text(name, most).let { try { JSONObject(it) } catch (_: Exception) { throw HandoverRefused(Why.UNREADABLE, name) } }

    /** One of its files, [most] bytes at most, from its stream. */
    private fun text(name: String, most: Int): String = asked(name) {
        val from: Uri = "content://$authority/$name".toUri()
        context.contentResolver.openFileDescriptor(from, "r")?.let { pipe ->
            ParcelFileDescriptor.AutoCloseInputStream(pipe).use { stream ->
                val all = ByteArrayOutputStream()
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = stream.read(buffer)
                    if (n < 0) break
                    if (all.size() + n > most) throw IOException()
                    all.write(buffer, 0, n)
                }
                // Whether the other side got to the end, where it can say so.
                if (pipe.canDetectErrors()) pipe.checkError()
                all.toByteArray().toString(Charsets.UTF_8)
            }
        }
    }

    private fun <T : Any> asked(what: String, ask: () -> T?): T = try { ask() } catch (_: Exception) { null } ?: throw HandoverRefused(Why.UNREADABLE, what)

    /** From here on it is taken, whatever happens: [apply] finishes it at the next start. Until this returns, nothing changed. Throws [HandoverRefused] and [HoldsData]. */
    fun stage(handed: Handed) {
        mustBeEmpty()
        val out = try { staged.startWrite() } catch (_: IOException) { throw HandoverRefused(Why.SPACE, STAGED) }
        try {
            out.write(handed.staged.toString().toByteArray())
            staged.finishWrite(out)
        } catch (_: IOException) {
            staged.failWrite(out)
            throw HandoverRefused(Why.SPACE, STAGED)
        }
        // finishWrite only logs when it fails.
        if (runCatching { JSONObject(staged.readFully().toString(Charsets.UTF_8)) }.isFailure) { staged.delete(); throw HandoverRefused(Why.SPACE, STAGED) }
        Log.i(TAG, "staged")
    }

    /** At start, before anything is read: what was staged is put in place. Cut short, it is done again at the next one, over what the first left: so this doesn't ask [holds]. */
    fun apply() {
        if (!staged.baseFile.exists()) return
        val all = try { JSONObject(staged.readFully().toString(Charsets.UTF_8)) } catch (_: Exception) { return staged.delete() }
        try {
            // With data brought, there is nothing left to set up (F174).
            replace(prefs("settings"), all.getJSONObject("settings").put(UserPrefs.SETUP_DONE, true))
            replace(prefs("secrets"), all.getJSONObject("secrets"))
            replace(prefs("library"), JSONObject().put("json", all.getString("library")))
            // A folder goes with its server (F139), which may not have come.
            UserPrefs(prefs("settings")).keepServers(all.getJSONArray("servers").texts().toSet())
            val dir = File(context.filesDir, "themes").apply { mkdirs() }
            dir.listFiles().orEmpty().forEach { it.delete() }
            val themes = all.getJSONObject("themes")
            for (name in themes.keys()) File(dir, name).writeText(themes.getString(name))
            // Read from the catalogs and the servers that were here before: it is all fetched again.
            context.filesDir.listFiles().orEmpty().filter { it.name == "pack" || it.name.startsWith("nebula.sqlite") || it.name.startsWith("network.sqlite") }.forEach { it.deleteRecursively() }
            replace(prefs("links"), JSONObject())
            replace(prefs(RESULT), JSONObject().put(MISSING, all.getJSONArray("missing").texts().joinToString(",")).put(TAKEN, true))
            // Before Android 13 the app has no language of its own to choose: it follows the device's.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) context.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(all.getString("language"))
            staged.delete()
            Log.i(TAG, "applied")
        } catch (e: Exception) {
            Log.w(TAG, "not finished: ${e.javaClass.simpleName}")
        }
    }

    private fun replace(stored: SharedPreferences, with: JSONObject) {
        val change = stored.edit().clear()
        for (name in with.keys()) when (val v = with.get(name)) {
            is String -> change.putString(name, v); is Boolean -> change.putBoolean(name, v); is Int -> change.putInt(name, v); is Long -> change.putLong(name, v)
        }
        if (!change.commit()) throw IOException()
    }

    /** What was missing of what was taken, until the person has been told; null if there is nothing to tell. */
    fun result(): Set<Part>? = prefs(RESULT).getString(MISSING, null)?.let { names -> Part.entries.filterTo(LinkedHashSet()) { it.name in names.split(',') } }
    fun told() = prefs(RESULT).edit { remove(MISSING) }

    private fun JSONArray.texts() = List(length()) { getString(it) }

    private companion object {
        const val TAG = "replayer.handover"
        const val FORMAT = 1
        const val SMALL = 256 * 1024
        const val MEDIUM = 2 * 1024 * 1024
        const val LARGE = 32 * 1024 * 1024
        const val MAX_KEY = 2048
        const val MAX_THEMES = 100
        const val RESULT = "handover"
        const val MISSING = "missing"
        const val TAKEN = "taken"
        const val STAGED = "handover.json"
        val THEME = Regex("""imported-[0-9a-f-]{36}\.tokens\.json""")
        val NOT_TAKEN = setOf(UserPrefs.SETUP_DONE, "update_source", "update_found", "update_declined", "update_reopen", "catalog_updated", "catalog_titles", "catalog_failure")
    }
}
