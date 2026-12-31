// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.addon

import com.nubusoft.replayer.data.Secrets
import com.nubusoft.replayer.data.hashOf
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * What each addon last answered about the files of a title (standard F171), for a day at most, one file for each in [dir]. Such lists hold links: they are
 * sealed as keys are ([Secrets.encrypt]), as [com.nubusoft.replayer.data.KeptLinks] are, and never logged nor sent anywhere. Blocking.
 */
class KeptLists(private val dir: File, private val secrets: () -> Secrets, private val now: () -> Long = System::currentTimeMillis) {
    @Synchronized fun get(addon: String, of: FilesOf): ByteArray? {
        val file = fileOf(addon, of).takeIf { it.exists() } ?: return null
        val body = if (file.good()) runCatching { unpacked(secrets().decrypt(file.readText())) }.getOrNull() else null
        if (body == null) file.delete()
        return body
    }

    /** [still]: whether the addon is still there to keep it for, by the time that it is written. */
    fun put(addon: String, of: FilesOf, body: ByteArray, still: () -> Boolean) {
        // Without the Keystore it isn't kept, and will be asked for again.
        val sealed = runCatching { secrets().encrypt(packed(body)) }.getOrNull() ?: return
        synchronized(this) {
            if (!still()) return
            val file = fileOf(addon, of)
            val written = File(dir, file.name + ".new")
            try {
                dir.mkdirs()
                written.writeText(sealed)
                written.setLastModified(now())
                if (!written.renameTo(file)) throw IOException("not renamed")
            } catch (_: IOException) {
                written.delete()
                file.delete()
            }
            prune()
        }
    }

    @Synchronized fun forget(addon: String, of: FilesOf) { fileOf(addon, of).delete() }
    /** That addon was removed or switched off, or its address changed. */
    @Synchronized fun forgetFrom(addon: String) = dir.listFiles().orEmpty().filter { it.name.startsWith(hashOf(addon)) }.forEach { it.delete() }
    @Synchronized fun empty() = dir.listFiles().orEmpty().forEach { it.delete() }

    /** Leaves those of the last day, of the [MOST] titles last asked about. */
    @Synchronized fun prune() {
        val (good, old) = dir.listFiles().orEmpty().partition { it.good() }
        old.forEach { it.delete() }
        good.groupBy { it.name.substringAfter('.') }.values.sortedByDescending { its -> its.maxOf { it.lastModified() } }.drop(MOST).flatten().forEach { it.delete() }
    }

    private fun File.good() = now() - lastModified() in -CLOCK_MS until LASTS_MS

    /** Neither says what was looked at. */
    private fun fileOf(addon: String, of: FilesOf) = File(dir, hashOf(addon) + "." + hashOf("$of"))

    private fun packed(body: ByteArray): String = Base64.getEncoder().encodeToString(ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(body) } }.toByteArray())
    private fun unpacked(text: String) = GZIPInputStream(Base64.getDecoder().decode(text).inputStream()).use { it.readBytes() }

    companion object {
        const val LASTS_MS = 24 * 60 * 60_000L
        const val MOST = 500
        /** A file's date may be rounded. */
        private const val CLOCK_MS = 2_000L
    }
}
