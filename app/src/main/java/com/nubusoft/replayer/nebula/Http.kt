// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.nebula

import com.nubusoft.replayer.net.TooLargeException
import com.nubusoft.replayer.net.httpRequest
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** How the sync reaches the network. Tests swap in an in-memory one; production uses [HttpsTransport]. */
interface Transport {
    /** GET [url] into memory. Throws [NebulaException] (as [refusal] on HTTP errors, TOO_LARGE past [maxBytes]). */
    fun get(url: String, maxBytes: Long): ByteArray

    /** GET [url] straight to [dest], for bodies too big for RAM. Same errors as [get]. */
    fun download(url: String, dest: File, maxBytes: Long)
}

/** What an answer other than 200 means (standard B156). */
internal fun refusal(status: Int) = when (status) {
    in 400..499 -> NebulaError.REFUSED
    in 500..599 -> NebulaError.NETWORK
    else -> NebulaError.CORRUPT
}

/** The sync's GETs over the app's single HTTP path (`net/Http.kt`): https only, size caps, own User-Agent. */
class HttpsTransport(private val userAgent: String) : Transport {
    override fun get(url: String, maxBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fetch(url, out, maxBytes)
        return out.toByteArray()
    }

    override fun download(url: String, dest: File, maxBytes: Long) {
        try {
            dest.outputStream().use { fetch(url, it, maxBytes) }
        } catch (e: Exception) {
            dest.delete()
            throw e
        }
    }

    private fun fetch(url: String, out: OutputStream, maxBytes: Long) {
        val status = try {
            httpRequest(url, out, maxBytes, mapOf("User-Agent" to userAgent))
        } catch (e: TooLargeException) {
            throw NebulaException(NebulaError.TOO_LARGE, e.message.orEmpty(), e)
        } catch (e: IllegalArgumentException) {
            throw NebulaException(NebulaError.BAD_CONFIG, "only https is allowed", e)
        } catch (e: IOException) {
            // Writing it, on a full disk, fails the same way.
            throw NebulaException(NebulaError.NETWORK, "download failed: ${e.javaClass.simpleName}", e).let { if (it.noSpace) NebulaException(NebulaError.STORAGE, "no room", e) else it }
        }
        if (status != 200) throw NebulaException(refusal(status), "HTTP $status")
    }
}
