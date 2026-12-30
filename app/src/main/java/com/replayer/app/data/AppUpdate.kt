// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.data

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import com.replayer.app.BuildConfig
import com.replayer.app.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/** A published version of Replayer: the release `vX.Y.Z` with the asset `replayer-X.Y.Z.apk`. [notes]: as published, in every language ([plainNotes]). */
data class AppRelease(val version: String, val notes: String, val url: String, val size: Long, val sha256: String) {
    fun toJson() = JSONObject().put("version", version).put("notes", notes).put("url", url).put("size", size).put("sha256", sha256)

    companion object {
        private const val MAX_NOTES = 4_000
        private val VERSION = Regex("""\d{1,4}\.\d{1,4}\.\d{1,4}""")

        private const val MAX_PUBLISHED = 32_000
        private val LANGUAGE = Regex("(?m)^<!-- (es|en) -->[ \\t]*$")
        private val BY_HAND = Regex("""\*\*(Instalación|Installation)\*\*""")
        /** The release as an update; null when it is not one this app can install. Throws when its checksum can't be had. Blocking. */
        fun of(release: Releases.Release): AppRelease? =
            release.apk("replayer-${release.version}.apk")?.let { AppRelease(release.version, release.notes.take(MAX_PUBLISHED), it.url, it.size, it.sha256) }

        fun stored(json: JSONObject, releases: Releases) = AppRelease(
            json.optString("version"), json.optString("notes"), json.optString("url"), json.optLong("size"), json.optString("sha256"),
        ).takeIf {
            VERSION.matches(it.version) && Releases.SHA256.matches(it.sha256) && it.size in 1..Releases.MAX_APK_BYTES &&
                it.url == releases.file("v${it.version}", "replayer-${it.version}.apk")
        }

        /**
         * What [published] notes say in [language] (standard B816), else in their first one, else all of it. They are Markdown: only its bold and lists
         * are used, and how to install by hand is no news here.
         */
        internal fun plainNotes(published: String, language: String): String {
            val body = published.replace("\r", "")
            val opened = LANGUAGE.findAll(body).toList()
            val part = opened.indexOfFirst { it.groupValues[1] == language }.coerceAtLeast(0)
            val said = if (opened.isEmpty()) body else body.substring(opened[part].range.last + 1, opened.getOrNull(part + 1)?.range?.first ?: body.length)
            return said.split(BY_HAND, 2).first().replace("**", "").replace(Regex("(?m)^- "), "• ").trim().take(MAX_NOTES)
        }
    }

    fun newerThan(installed: String): Boolean {
        fun parts(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }
        return parts(version).zip(parts(installed)).firstOrNull { (a, b) -> a != b }?.let { (a, b) -> a > b } ?: false
    }
}

/** Android tells the new version that it replaced the old one. Opens the app if it was its own update, and not one from adb or a store. */
class Reopener : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) reopen(context, UserPrefs(context.getSharedPreferences("settings", Context.MODE_PRIVATE)))
    }

    internal fun reopen(context: Context, prefs: UserPrefs, installed: String = BuildConfig.VERSION_NAME) {
        val asked = prefs.updateReopen ?: return
        prefs.updateReopen = null
        if (asked != installed || !AppUpdates.reopens) return
        context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/**
 * Updates from Replayer's own releases: looked for each time the app opens, installed only when the user says so. Android itself refuses
 * an APK that isn't signed like the installed one, so this is off in debug and perf builds ([enabled]).
 */
class AppUpdates(private val context: Context, private val prefs: UserPrefs, private val scope: CoroutineScope, private val official: Releases = Releases(REPLAYER_REPO)) {
    /** The version being offered on screen, over any screen but the player. */
    val offered = mutableStateOf<AppRelease?>(null)

    private val releases get() = prefs.updateSource?.let { Releases(it) } ?: official

    /** Where to look from now on; null: the official one. What was found or turned down was another's. */
    fun lookIn(repo: String?) {
        if (repo == prefs.updateSource) return
        prefs.updateSource = repo
        prefs.updateFound = null
        prefs.updateDeclined = null
        offered.value = null
    }

    private fun found(): AppRelease? = prefs.updateFound?.let { runCatching { AppRelease.stored(JSONObject(it), releases) }.getOrNull() }
        ?.takeIf { it.newerThan(BuildConfig.VERSION_NAME) }

    /** Each time the app comes to the front. A version turned down is not offered again by itself. */
    fun onAppShown() {
        if (!enabled || !prefs.updateCheck) return
        scope.launch {
            // Offline or refused: silent, and what an earlier check found is still offered.
            runCatching { check() }
            found()?.takeIf { it.version != prefs.updateDeclined }?.let { offered.value = it }
        }
    }

    /** Asks the releases page now. The newer version, or null when this is the latest. */
    suspend fun check(): AppRelease? {
        val release = runInterruptible(Dispatchers.IO) { releases.latest()?.let(AppRelease::of) }
        prefs.updateFound = release?.toJson()?.toString()
        return found()
    }

    fun decline(release: AppRelease) {
        prefs.updateDeclined = release.version
        offered.value = null
    }

    /**
     * Downloads straight into Android's installer and hands it over only if every byte matches the release's SHA-256. Returns
     * only by throwing: a finished update closes the app. Cancelling drops what was downloaded.
     */
    suspend fun install(release: AppRelease, progress: (Float) -> Unit) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(release.size)
        // From the second update on, Android can skip its own question: the user has just pressed Update here.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = runInterruptible(Dispatchers.IO) { installer.createSession(params) }
        try {
            installer.openSession(id).use { session ->
                runInterruptible(Dispatchers.IO) {
                    session.openWrite("replayer.apk", 0, release.size).use { downloadExactly(release.url, release.size, release.sha256, it, progress); session.fsync(it) }
                }
                prefs.updateReopen = release.version
                session.commitAndWait(context, id)
            }
        } catch (e: Throwable) {
            prefs.updateReopen = null
            throw e
        } finally {
            runCatching { installer.abandonSession(id) }
        }
    }

    companion object {
        val enabled = BuildConfig.SELF_UPDATE

        /**
         * Whether the app may open by itself after its update, which closes it. Since Android 10 one with nothing on screen can't, on TVs
         * and phones alike, unless the user lets it draw over other apps: too much to ask for this.
         */
        val reopens get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
    }
}
