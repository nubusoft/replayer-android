// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer

/** Small films with sound only, whole: a test cuts them short with copyOf. */
object TestFilms {
    fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun element(id: String, data: ByteArray) = hex(id) + ByteBuffer.allocate(8).putLong(data.size.toLong() or (1L shl 56)).array() + data
    private fun number(id: String, value: Long) = element(id, ByteBuffer.allocate(8).putLong(value).array())
    private fun joined(vararg parts: ByteArray) = ByteArrayOutputStream().apply { parts.forEach(::write) }.toByteArray()

    /** An MKV of [count] clusters, each of [everyMs] and [size] bytes, with its index at its end, or without one. [track]: what its track says of its sound. */
    fun mkv(count: Int, everyMs: Long, track: ByteArray = element("86", "A_AC3".toByteArray()), index: Boolean = true, size: (Int) -> Int): ByteArray {
        val clusters = (0 until count).map { n ->
            element("1F43B675", joined(number("E7", n * everyMs), element("A3", hex("81000080") + ByteArray(size(n)) { 0x55 })))
        }
        val info = element("1549A966", joined(number("2AD7B1", 1_000_000), element("4489", ByteBuffer.allocate(8).putDouble(count * everyMs.toDouble()).array())))
        val tracks = element("1654AE6B", element("AE", joined(number("D7", 1), number("73C5", 1), number("83", 2), track)))
        val head = element("1A45DFA3", element("4282", "matroska".toByteArray()))
        if (!index) return joined(head, element("18538067", joined(info, tracks, *clusters.toTypedArray())))
        fun seekHead(at: Long) = element("114D9B74", element("4DBB", joined(element("53AB", hex("1C53BB6B")), number("53AC", at))))
        val body = joined(info, tracks, *clusters.toTypedArray())
        var at = seekHead(0).size + info.size + tracks.size.toLong()
        val cues = clusters.mapIndexed { n, c -> element("BB", joined(number("B3", n * everyMs), element("B7", joined(number("F7", 1), number("F1", at))))).also { at += c.size } }
        return joined(head, element("18538067", joined(seekHead(seekHead(0).size + body.size.toLong()), body, element("1C53BB6B", joined(*cues.toTypedArray())))))
    }

    /** What an MKV says of plain sound of [rate] bytes a second. */
    fun plainSound(rate: Int) = joined(element("86", "A_PCM/INT/LIT".toByteArray()),
        element("E1", joined(element("B5", ByteBuffer.allocate(8).putDouble(rate.toDouble()).array()), number("9F", 1), number("6264", 8))))

    /** An MP4 of [seconds] of plain sound, 16000 bytes each, with all it says of itself at its start or at its end. */
    fun mp4(seconds: Int, indexFirst: Boolean = true): ByteArray {
        fun box(type: String, vararg parts: ByteArray) = joined(*parts).let { ByteBuffer.allocate(8).putInt(it.size + 8).put(type.toByteArray()).array() + it }
        fun ints(vararg v: Int) = ByteBuffer.allocate(v.size * 4).apply { v.forEach(::putInt) }.array()
        val ftyp = box("ftyp", "isom".toByteArray(), ints(0), "isom".toByteArray())
        val sound = box("mdat", ByteArray(seconds * 16_000))
        fun moov(at: Int) = box("moov",
            box("mvhd", ints(0, 0, 0, 1000, seconds * 1000), ByteArray(80)),
            box("trak",
                box("tkhd", ints(1, 0, 0, 1, 0, seconds * 1000), ByteArray(16), ints(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000, 0, 0)),
                box("mdia",
                    box("mdhd", ints(0, 0, 0, 8000, seconds * 8000, 0)),
                    box("hdlr", ints(0, 0), "soun".toByteArray(), ByteArray(13)),
                    box("minf", box("stbl",
                        box("stsd", ints(0, 1), box("sowt", ints(0, 1, 0, 0, (1 shl 16) or 16, 0, 8000 shl 16))),
                        box("stts", ints(0, 1, seconds * 8000, 1)),
                        box("stsc", ints(0, 1, 1, 8000, 1)),
                        box("stsz", ints(0, 2, seconds * 8000)),
                        box("stco", ints(0, seconds, *IntArray(seconds) { at + it * 16_000 })),
                    )),
                ),
            ),
        )
        return if (indexFirst) joined(ftyp, moov(ftyp.size + moov(0).size + 8), sound) else joined(ftyp, sound, moov(ftyp.size + 8))
    }
}
