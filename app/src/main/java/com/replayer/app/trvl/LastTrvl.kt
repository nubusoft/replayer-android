// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.replayer.app.trvl

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.core.content.pm.PackageInfoCompat
import com.replayer.app.data.AppRelease
import com.replayer.app.data.GITHUB_HEADERS
import com.replayer.app.data.InstallRefused
import com.replayer.app.data.UpdateDeclined
import com.replayer.app.data.commitAndWait
import com.replayer.app.data.downloadExactly
import com.replayer.app.net.httpGet
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.json.JSONObject

/**
 * The last trvl, the only one that hands its data over, which comes with every release of Replayer and goes over the one a person has (standard
 * F150): an update keeps its data. [api] and [site]: GitHub, but for tests.
 */
open class LastTrvl(private val context: Context, private val api: String = "https://api.github.com", private val site: String = "https://github.com") {
    private val trvl = Handover(context).trvl

    internal class Asset(val url: String, val size: Long, val sha256: String)

    /** It comes back once trvl is updated. Throws [HandoverRefused]. Cancelling drops what was downloaded. */
    open suspend fun install(progress: (Float) -> Unit) {
        val apk = File(context.cacheDir, "trvl.apk")
        try {
            runInterruptible(Dispatchers.IO) {
                val asset = asset(latest(), "$site/${AppRelease.REPO}") ?: throw HandoverRefused(Why.DOWNLOAD, "the release has no trvl")
                apk.outputStream().use { downloadExactly(asset.url, asset.size, asset.sha256, it, progress) }
                if (!wanted(apk)) throw HandoverRefused(Why.DOWNLOAD, "the APK isn't a newer trvl")
            }
            commit(apk)
        } catch (e: UpdateDeclined) {
            throw HandoverRefused(Why.DECLINED, "the update")
        } catch (e: InstallRefused) {
            throw HandoverRefused(if (e.status == PackageInstaller.STATUS_FAILURE_STORAGE) Why.SPACE else Why.DECLINED, "status ${e.status}")
        } catch (e: IOException) {
            throw HandoverRefused(if (generateSequence<Throwable>(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }) Why.SPACE else Why.DOWNLOAD, e.javaClass.simpleName)
        } finally {
            apk.delete()
        }
    }

    private fun latest(): JSONObject {
        val answer = httpGet("$api/repos/${AppRelease.REPO}/releases/latest", 1L shl 20, GITHUB_HEADERS + ("Accept" to "application/vnd.github+json"))
        if (answer.status != 200) throw IOException("HTTP ${answer.status}")
        return try { JSONObject(answer.body.decodeToString()) } catch (_: org.json.JSONException) { throw IOException("not JSON") }
    }

    /**
     * Android asks the person, whether or not it could do without. It also checks on its own that the package and the certificate are the installed
     * app's: what [wanted] adds is saying no before asking anything.
     */
    private suspend fun commit(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(trvl)
        params.setSize(apk.length())
        // With no room for it, creating the session is what fails, with a plain IOException.
        val id = try { runInterruptible(Dispatchers.IO) { installer.createSession(params) } } catch (_: IOException) { throw HandoverRefused(Why.SPACE, "the installer's session") }
        try {
            installer.openSession(id).use { session ->
                runInterruptible(Dispatchers.IO) { session.openWrite("trvl.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) } }
                session.commitAndWait(context, id)
            }
        } finally {
            runCatching { installer.abandonSession(id) }
        }
    }

    /** trvl's package, Replayer's own certificate, and newer than the one installed. Reading the certificate is also Android checking the APK's signature. */
    @Suppress("DEPRECATION")
    @SuppressLint("PackageManagerGetSignatures") // All of them are compared, and Android 7 and 8 have no other way.
    private fun wanted(apk: File): Boolean {
        val packages = context.packageManager
        val both = PackageManager.GET_SIGNATURES or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0
        val downloaded = packages.getPackageArchiveInfo(apk.path, both) ?: return false
        val installed = try { packages.getPackageInfo(trvl, 0) } catch (_: PackageManager.NameNotFoundException) { return false }
        val certificates = certificates(downloaded)
        return downloaded.packageName == trvl && certificates.isNotEmpty() && certificates == certificates(packages.getPackageInfo(context.packageName, both)) &&
            PackageInfoCompat.getLongVersionCode(downloaded) > PackageInfoCompat.getLongVersionCode(installed)
    }

    @Suppress("DEPRECATION")
    private fun certificates(of: PackageInfo): Set<Signature> =
        ((if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) of.signingInfo?.apkContentsSigners else null) ?: of.signatures).orEmpty().toSet()

    internal companion object {
        private val NAME = Regex("""trvl-\d{1,4}\.\d{1,4}\.\d{1,4}\.apk""")

        /** trvl's APK in GitHub's answer for the latest release of the repository at [page]; null if there is none to install. */
        fun asset(release: JSONObject, page: String): Asset? {
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null
            val assets = release.optJSONArray("assets") ?: return null
            val apk = (0 until assets.length()).mapNotNull { assets.optJSONObject(it) }.firstOrNull { NAME.matches(it.optString("name")) } ?: return null
            return Asset(apk.optString("browser_download_url"), apk.optLong("size"), apk.optString("digest").removePrefix("sha256:")).takeIf {
                AppRelease.SHA256.matches(it.sha256) && it.size in 1..AppRelease.MAX_APK_BYTES && it.url == "$page/releases/download/${release.optString("tag_name")}/${apk.optString("name")}"
            }
        }
    }
}
