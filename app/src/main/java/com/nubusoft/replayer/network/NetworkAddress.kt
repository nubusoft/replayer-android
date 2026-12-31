// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.network

import java.io.ByteArrayOutputStream

/** A file by its server's id and its place below the starting folder (F133): `net:<id>/<parts>`. It holds no host, user or password. */
data class NetworkAddress(val server: String, val path: List<FileName>) {
    val name get() = path.last()
    /** A folder's name, which is its server's for the starting one. */
    fun title(server: String) = path.lastOrNull()?.text ?: server
    val folder get() = path.dropLast(1)

    /**
     * Each part as F61 writes a name (`%` and `:` as `%25` and `%3A`; `/` too, should a server give one, and [parse]
     * then refuses it). A byte that isn't valid text goes as `%XX` too, so the file is still found by its address.
     */
    override fun toString() = prefix(server) + parts

    /** Its place alone, as F139 keeps it. */
    val parts get() = path.joinToString("/") { part(it) }

    companion object {
        private const val SCHEME = "net:"
        fun prefix(server: String) = "$SCHEME$server/"
        fun isOne(uri: String) = uri.startsWith(SCHEME)

        fun parse(uri: String): NetworkAddress? {
            if (!isOne(uri)) return null
            val parts = uri.removePrefix(SCHEME).split('/')
            if (parts.size < 2 || parts.any { it.isEmpty() }) return null
            return NetworkAddress(parts[0], parts.drop(1).map { FileName(unescape(it) ?: return null) }).takeIf { a -> a.path.all { it.usable } }
        }

        private fun part(name: FileName): String {
            val bytes = name.bytes()
            if (String(bytes).toByteArray().contentEquals(bytes)) return name.text.replace("%", "%25").replace(":", "%3A").replace("/", "%2F")
            return bytes.joinToString("") { b -> if (b in 0x20..0x7e && b.toInt().toChar() !in "%:/") b.toInt().toChar().toString() else "%%%02X".format(b) }
        }
    }
}

/** The bytes of a name written with `%XX`, here and in a URL. Null if it is written wrong. */
internal fun unescape(text: String): ByteArray? {
    val out = ByteArrayOutputStream(text.length)
    var i = 0
    while (i < text.length) {
        if (text[i] == '%') {
            val high = text.getOrNull(i + 1)?.digitToIntOrNull(16) ?: return null
            val low = text.getOrNull(i + 2)?.digitToIntOrNull(16) ?: return null
            out.write(high * 16 + low)
            i += 3
        } else {
            val next = text.indexOf('%', i).let { if (it < 0) text.length else it }
            out.write(text.substring(i, next).toByteArray())
            i = next
        }
    }
    return out.toByteArray()
}
