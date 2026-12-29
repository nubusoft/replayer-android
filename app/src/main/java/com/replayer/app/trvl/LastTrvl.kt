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
import androidx.core.content.pm.PackageInfoCompat
import com.replayer.app.data.DownloadDamaged
import com.replayer.app.data.InstallRefused
import com.replayer.app.data.Releases
import com.replayer.app.data.TRVL_REPO
import com.replayer.app.data.UpdateDeclined
import com.replayer.app.data.commitAndWait
import com.replayer.app.data.downloadExactly
import com.replayer.app.data.isExactly
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * The last trvl, the only one that hands its data over, which its own repository publishes, and goes over the one a person has (standard
 * F150): an update keeps its data.
 */
open class LastTrvl(private val context: Context, private val releases: Releases = Releases(TRVL_REPO)) {
    private val trvl = Handover(context).trvl

    /**
     * It comes back once trvl is updated. Throws [HandoverRefused]. What was downloaded and checked stays until trvl is updated,
     * for the next time.
     */
    open suspend fun install(progress: (Float) -> Unit) {
        val apk = File(context.cacheDir, "trvl.apk")
        try {
            runInterruptible(Dispatchers.IO) {
                val asset = releases.latest()?.let { it.apk("trvl-${it.version}.apk") } ?: throw HandoverRefused(Why.DOWNLOAD, "the release has no trvl")
                try {
                    if (apk.isExactly(asset.size, asset.sha256)) progress(1f) else apk.outputStream().use { downloadExactly(asset.url, asset.size, asset.sha256, it, progress) }
                    if (!wanted(apk)) throw HandoverRefused(Why.NOT_LAST, "the APK isn't a newer trvl")
                } catch (e: Exception) {
                    apk.delete()
                    throw e
                }
            }
            commit(apk)
            apk.delete()
        } catch (e: UpdateDeclined) {
            throw HandoverRefused(Why.DECLINED, "the update")
        } catch (e: InstallRefused) {
            throw HandoverRefused(if (e.status == PackageInstaller.STATUS_FAILURE_STORAGE) Why.SPACE else Why.DECLINED, "status ${e.status}")
        } catch (e: DownloadDamaged) {
            throw HandoverRefused(Why.DAMAGED, "the APK")
        } catch (e: IOException) {
            throw HandoverRefused(if (generateSequence<Throwable>(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC }) Why.SPACE else Why.DOWNLOAD, e.javaClass.simpleName)
        }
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
}
