// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.data

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.nubusoft.replayer.BuildConfig
import com.nubusoft.replayer.net.TooLargeException
import com.nubusoft.replayer.net.httpRequest
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred

/** The user said no in Android's own dialog. */
class UpdateDeclined : IOException()

/** Android's installer didn't take it. [status]: one of PackageInstaller's. */
class InstallRefused(val status: Int) : IOException("installer status $status")

/** What came down whole isn't what the release says. */
class DownloadDamaged : IOException("the download is damaged")

/** Writes [url] into [to]. Throws, [DownloadDamaged] if it isn't [size] bytes with that [sha256]: whoever calls must then drop what was written. Blocking. */
internal fun downloadExactly(url: String, size: Long, sha256: String, to: OutputStream, progress: (Float) -> Unit) {
    val hash = MessageDigest.getInstance("SHA-256")
    var done = 0L
    val out = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            to.write(b, off, len)
            hash.update(b, off, len)
            done += len
            progress(done.toFloat() / size)
        }
    }
    val status = try { httpRequest(url, out, size) } catch (_: TooLargeException) { throw DownloadDamaged() }
    if (status != 200) throw IOException("HTTP $status")
    if (done != size || hash.digest().hex() != sha256) throw DownloadDamaged()
}

/** Whether it is there and is [size] bytes with that [sha256]. Blocking. */
internal fun File.isExactly(size: Long, sha256: String): Boolean {
    if (length() != size) return false
    val hash = MessageDigest.getInstance("SHA-256")
    DigestInputStream(inputStream(), hash).use { val buffer = ByteArray(1 shl 16); while (it.read(buffer) >= 0) Unit }
    return hash.digest().hex() == sha256
}

private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Hands the session over to Android, shows its question and returns once it is installed. Throws [UpdateDeclined] or [InstallRefused]. */
internal suspend fun PackageInstaller.Session.commitAndWait(context: Context, id: Int) {
    val result = CompletableDeferred<Unit>()
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, intent: Intent) {
            if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1) != id) return
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val ask = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                    // Over the page that asked, so that who leaves it and comes back finds it. With no page, in a task without the question of an
                    // earlier try: Android would bring that one back, whose answer is no longer for this session, and nobody would hear of it.
                    if (context !is Activity) ask?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    runCatching { context.startActivity(ask!!) }
                        .onFailure { result.completeExceptionally(IOException("Android can't ask for confirmation", it)) }
                }
                PackageInstaller.STATUS_SUCCESS -> result.complete(Unit)
                PackageInstaller.STATUS_FAILURE_ABORTED -> result.completeExceptionally(UpdateDeclined())
                else -> {
                    android.util.Log.w("replayer.update", "installer status $status: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(200)}")
                    result.completeExceptionally(InstallRefused(status))
                }
            }
        }
    }
    ContextCompat.registerReceiver(context, receiver, IntentFilter(INSTALL_STATUS), ContextCompat.RECEIVER_NOT_EXPORTED)
    try {
        val intent = Intent(INSTALL_STATUS).setPackage(context.packageName)
        // Mutable: the installer adds its answer to it.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
        commit(PendingIntent.getBroadcast(context, id, intent, flags).intentSender)
        result.await()
    } finally {
        context.unregisterReceiver(receiver)
    }
}

/** Whether Android already lets this app ask to install one. If not, it first opens a page of its settings, and doesn't come back by itself. Before Android 8 that was one switch for the whole device. */
internal fun mayInstall(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

internal const val INSTALL_STATUS = "${BuildConfig.APPLICATION_ID}.UPDATE_STATUS"
