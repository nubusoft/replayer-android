// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import fi.iki.elonen.NanoHTTPD
import java.util.Collections

/** Serves [file] by ranges, as a debrid service does: 416 for what is past its end. */
class RangeServer(private val file: () -> ByteArray) : NanoHTTPD("127.0.0.1", 0) {
    /** What it answered, in order. */
    val answers: MutableList<Int> = Collections.synchronizedList(mutableListOf<Int>())
    val url get() = "http://127.0.0.1:$listeningPort/film"

    init { start() }

    override fun serve(session: IHTTPSession): Response {
        val bytes = file()
        val range = Regex("bytes=(\\d+)-(\\d*)").matchEntire(session.headers["range"].orEmpty())?.groupValues
        val from = range?.get(1)?.toInt() ?: 0
        val to = minOf(range?.get(2)?.toIntOrNull() ?: Int.MAX_VALUE, bytes.size - 1)
        val status = if (range == null) Response.Status.OK else if (from >= bytes.size) Response.Status.RANGE_NOT_SATISFIABLE else Response.Status.PARTIAL_CONTENT
        answers += status.requestStatus
        if (status == Response.Status.RANGE_NOT_SATISFIABLE) return newFixedLengthResponse(status, MIME_PLAINTEXT, "").apply { addHeader("Content-Range", "bytes */${bytes.size}") }
        return newFixedLengthResponse(status, "video/x-matroska", bytes.inputStream(from, to - from + 1), to - from + 1L).apply {
            addHeader("Accept-Ranges", "bytes")
            if (range != null) addHeader("Content-Range", "bytes $from-$to/${bytes.size}")
        }
    }
}
