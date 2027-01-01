// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import java.io.EOFException
import java.util.Arrays

/** Media3's extractors, for reading what a file is or previewing it: the player's own are [plainExtractors]. */
@UnstableApi
internal fun defaultExtractors(onCut: () -> Unit = {}) = ExtractorsFactory {
    DefaultExtractorsFactory().createExtractors().map { if (it is MatroskaExtractor) MarkedMatroskaExtractor(DefaultSubtitleParserFactory()) else it }.toTypedArray().readWhole(onCut)
}

/** An MKV cut short plays too, and the tracks of an MKV or an MP4 say their [soundKind]. [onCut]: the file is one, by its own header (standard F125), told on the loading thread before its tracks are. */
@UnstableApi
internal fun Array<Extractor>.readWhole(onCut: () -> Unit): Array<Extractor> = map {
    when (it) {
        is MatroskaExtractor -> SoundKindExtractor(MissingIndexExtractor(it, onCut))
        is Mp4Extractor -> SoundKindExtractor(CutMp4Extractor(it, onCut))
        is FragmentedMp4Extractor -> SoundKindExtractor(it)
        else -> it
    }
}.toTypedArray()

/** An MP4 whose last picture would be past its end. Reaching what isn't there ends in an [EOFException], as in an MKV. */
@UnstableApi
private class CutMp4Extractor(private val mp4: Extractor, private val onCut: () -> Unit) : Extractor by mp4 {
    private var length = C.LENGTH_UNSET.toLong()
    private var cut = false

    override fun init(output: ExtractorOutput) = mp4.init(object : ExtractorOutput by output {
        override fun seekMap(seekMap: SeekMap) {
            cut = length >= 0 && seekMap.isSeekable && seekMap.durationUs > 0 && seekMap.getSeekPoints(seekMap.durationUs).run { maxOf(first.position, second.position) } >= length
            if (cut) onCut()
            output.seekMap(seekMap)
        }
    })

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        length = input.length
        val result = mp4.read(input, seekPosition)
        // What it is made of should be past the end: it can't even start.
        if (result == Extractor.RESULT_SEEK && length in 0 until seekPosition.position) onCut()
        return result.orCut(cut, seekPosition, length)
    }
}

/** Nothing more to read, in a file whose header promises more. */
@UnstableApi
private fun Int.orCut(cut: Boolean, seek: PositionHolder, length: Long): Int {
    if (cut && (this == Extractor.RESULT_END_OF_INPUT || this == Extractor.RESULT_SEEK && seek.position >= length)) throw EOFException()
    return this
}

/**
 * An MKV says in its header where its index (Cues) is, usually its end, and Media3 plays nothing before reading it: of a file that
 * was cut short, the server has nothing there (HTTP 416). MPV does without. This tells [mkv] that the index is empty, and finds each
 * place by the time written in the clusters around where it should be, some opens of the file each time.
 */
@UnstableApi
internal class MissingIndexExtractor(private val mkv: Extractor, private val onCut: () -> Unit = {}) : Extractor by mkv {
    private var cut = false
    /** Where the index should be; -1 for a file that has it, which is left alone. */
    private var indexAt = -1L
    private var fileLength = 0L
    private var durationUs = C.TIME_UNSET
    private var search: Search? = null

    /** Its end is told at its start: the size of the segment, which holds all the rest. */
    override fun sniff(input: ExtractorInput): Boolean {
        if (!mkv.sniff(input)) return false
        if (input.length == C.LENGTH_UNSET.toLong()) return true
        input.resetPeekPosition()
        val start = ByteArray(CHUNK / 64)
        var got = 0
        while (got < start.size) got += input.peek(start, got, start.size - got).takeIf { it > 0 } ?: break
        if ((segmentEnd(start) ?: 0) > input.length) isCut()
        return true
    }

    private fun isCut() { if (!cut) { cut = true; onCut() } }

    override fun init(output: ExtractorOutput) = mkv.init(object : ExtractorOutput by output {
        override fun seekMap(seekMap: SeekMap) {
            durationUs = seekMap.durationUs
            output.seekMap(if (indexAt < 0 || durationUs <= 0) seekMap else Estimate())
        }
    })

    override fun seek(position: Long, timeUs: Long) {
        search = if (indexAt >= 0 && durationUs > 0) Search(timeUs) else null
        mkv.seek(position, timeUs)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        search?.let { s ->
            s.step(input, seekPosition)?.let { return it }
            search = null
        }
        val result = mkv.read(input, seekPosition)
        if (result != Extractor.RESULT_SEEK || indexAt >= 0 || input.length == C.LENGTH_UNSET.toLong() || seekPosition.position < input.length) return result.orCut(cut, seekPosition, input.length)
        isCut()
        indexAt = seekPosition.position
        fileLength = input.length
        Log.i("replayer.mkv", "its index should be at $indexAt of $fileLength bytes: playing without it")
        // It asked for its index, and is given one with nothing; then it wants to go back to where it was, which is here.
        val empty = DefaultExtractorInput(Bytes(EMPTY_CUES), indexAt, C.LENGTH_UNSET.toLong())
        var after = Extractor.RESULT_CONTINUE
        while (after == Extractor.RESULT_CONTINUE) after = mkv.read(empty, seekPosition)
        return if (after == Extractor.RESULT_SEEK && seekPosition.position == input.position) Extractor.RESULT_CONTINUE else after
    }

    /** As if every second took the same bytes. */
    private inner class Estimate : SeekMap {
        override fun isSeekable() = true
        override fun getDurationUs() = this@MissingIndexExtractor.durationUs
        override fun getSeekPoints(timeUs: Long) =
            SeekMap.SeekPoints(SeekPoint(timeUs, within((maxOf(0, timeUs - AIM_US).toDouble() / getDurationUs() * indexAt).toLong())))
    }

    /** The last bytes are no place to look for a cluster. */
    private fun within(position: Long) = position.coerceIn(0, maxOf(0, fileLength - TAIL_BYTES))

    /** The cluster to start from for [targetUs], between one that is before it and one that is after, closer at each try. */
    private inner class Search(private val targetUs: Long) {
        private var before = 0L
        private var beforeUs = 0L
        private var after = indexAt
        private var afterUs = durationUs
        private var tries = 0
        private var from = -1L
        /** The next cluster is the one, whatever its time. */
        private var decided = false
        private val chunk = ByteArray(CHUNK)

        /** Reads a little; null when [input] is at the cluster to start from. */
        fun step(input: ExtractorInput, seek: PositionHolder): Int? {
            if (from < 0) from = input.position
            var got = 0
            input.resetPeekPosition()
            while (got < CHUNK) got += input.peek(chunk, got, CHUNK - got).takeIf { it > 0 } ?: break
            input.resetPeekPosition()
            for (i in 0..got - CLUSTER_START) {
                val us = clusterTimeUs(chunk, i) ?: continue
                input.skipFully(i)
                return if (decided) null else found(input.position, us, seek)
            }
            if (got == CHUNK) { input.skipFully(CHUNK - CLUSTER_START + 1); return Extractor.RESULT_CONTINUE }
            if (decided) return Extractor.RESULT_END_OF_INPUT
            // None up to the end.
            after = from
            return go((before + from) / 2, seek)
        }

        private fun found(at: Long, us: Long, seek: PositionHolder): Int? {
            if (us in targetUs - NEAR_US..targetUs) return null
            if (us <= targetUs) { before = at; beforeUs = us } else { after = minOf(from, at); afterUs = us }
            // Where a film is much denser in one part than in another, the straight line between both comes too slowly.
            val next = if (tries > 2 && tries % 2 == 1) (before + after) / 2 else before + ((maxOf(0, targetUs - AIM_US - beforeUs)).toDouble() / maxOf(1, afterUs - beforeUs) * (after - before)).toLong()
            return go(next, seek)
        }

        private fun go(to: Long, seek: PositionHolder): Int {
            if (++tries >= TRIES || to <= before) decided = true
            from = if (decided) before else within(to)
            seek.position = from
            return Extractor.RESULT_SEEK
        }
    }

    private class Bytes(private val data: ByteArray) : DataReader {
        private var at = 0
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = minOf(length, data.size - at)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            data.copyInto(buffer, offset, at, at + n)
            at += n
            return n
        }
    }

    companion object {
        // Element ids: matroska.org/technical/elements.html.
        private val EMPTY_CUES = byteArrayOf(0x1C, 0x53, 0xBB.toByte(), 0x6B, 0x80.toByte())
        private val CLUSTER = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75)
        private val SEGMENT = byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67)
        private const val TIMESTAMP = 0xE7
        private const val CRC_32 = 0xBF
        /** The most that is looked at of a cluster: its id and size, a checksum and its time. */
        private const val CLUSTER_START = 4 + 8 + 6 + 1 + 8 + 8
        private const val CHUNK = 64 * 1024
        private const val TAIL_BYTES = 8L shl 20
        private const val TRIES = 12
        /** What is read before the place asked for is decoded and not shown: little, but with a whole picture in it. */
        private const val AIM_US = 4_000_000L
        private const val NEAR_US = 10_000_000L

        /** Where the segment ends by its own size, or null if it doesn't say; [b] is the start of the file. */
        internal fun segmentEnd(b: ByteArray): Long? {
            val at = (0..b.size - 12).firstOrNull { b[it] == SEGMENT[0] && Arrays.equals(b.copyOfRange(it, it + 4), SEGMENT) } ?: return null
            val length = Integer.numberOfLeadingZeros(b[at + 4].toInt() and 0xFF) - 23
            if (length > 8) return null
            val size = (1 until length).fold(b[at + 4].toLong() and (0xFFL shr length)) { v, n -> (v shl 8) or (b[at + 4 + n].toLong() and 0xFF) }
            // All ones: unknown, as of what was written while it was sent.
            return if (size == (1L shl 7 * length) - 1) null else at + 4 + length + size
        }

        /**
         * The time of the cluster that starts at [at], or null if none does. Those bytes can be in the middle of a picture too: only with
         * its time at once, as Matroska says it should. In milliseconds, as nearly every file has it.
         */
        internal fun clusterTimeUs(b: ByteArray, at: Int): Long? {
            if (b[at] != CLUSTER[0] || !Arrays.equals(b.copyOfRange(at, at + 4), CLUSTER)) return null
            // A size takes as many bytes as its first one has zeros before its first bit, and one more.
            fun sizeLength(i: Int) = Integer.numberOfLeadingZeros(b[i].toInt() and 0xFF) - 23
            var i = at + 4 + sizeLength(at + 4)
            if (i > at + 12) return null
            if (b[i].toInt() and 0xFF == CRC_32) i += 6
            if (b[i++].toInt() and 0xFF != TIMESTAMP) return null
            val length = sizeLength(i)
            if (length > 8) return null
            i += length
            val size = b[i - 1].toInt() and if (length == 1) 0x7F else 0xFF
            if (size !in 1..8) return null
            return (0 until size).fold(0L) { v, n -> (v shl 8) or (b[i + n].toLong() and 0xFF) } * 1000
        }
    }
}
