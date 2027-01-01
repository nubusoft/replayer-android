// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Ac3Util
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.TrackOutput

/** In a track's [Format.customData]: what the file says of it and Media3 has no place for. */
internal data class FromFile(
    /** In an MKV, which one it is among those of its kind, from 1 (standard F65). */
    val place: Int?,
    /** In an MKV in 3D, the right eye is the first of the two (standard F124). */
    val rightFirst: Boolean = false,
) {
    /** What only its first sample tells ([soundKind]). Not part of what makes two formats the same: a TrueHD's or a DD+'s comes after its format. */
    @Volatile var sound: String? = null
    /** That sample was read, so without a [sound] there is none to tell. */
    @Volatile var heard = false
}

@get:OptIn(UnstableApi::class)
internal val Format.soundKind: String? get() = (customData as? FromFile)?.sound

/**
 * Which DTS-HD, or whether a TrueHD or a DD+ has Atmos, by the first [sample] of a track (standard B633, F113); null if it doesn't tell. As
 * FFmpeg tells them, but for DTS it looks for the marks each part begins with instead of reading the headers that say where they are.
 */
@OptIn(UnstableApi::class)
internal fun soundKind(mime: String?, sample: ByteArray): String? {
    fun word(at: Int) = if (at + 4 > sample.size) 0 else (0..3).fold(0) { v, i -> (v shl 8) or (sample[at + i].toInt() and 0xFF) }
    fun find(from: Int, vararg marks: Int) = (from..sample.size - 4).firstOrNull { word(it) in marks }
    return when (mime) {
        MimeTypes.AUDIO_TRUEHD -> if (word(4) == TRUEHD && sample.size > 21 && sample[20].toInt() and 0xF0 == 0x40 && sample[21] < 0) "TrueHD Atmos" else null
        MimeTypes.AUDIO_DTS_HD -> find(0, DTS_EXTENSION)?.let { extension ->
            val lossless = find(extension, DTS_XLL)
            when {
                lossless != null -> if (find(lossless, DTS_X, DTS_X_IMAX, DTS_X_IMAX or 1) != null) "DTS:X" else "DTS-HD MA"
                find(extension, DTS_XBR, DTS_XXCH, DTS_X96) != null -> "DTS-HD HRA"
                else -> null
            }
        }
        MimeTypes.AUDIO_E_AC3 -> if (dolbyFrames(sample).any { Ac3Util.parseAc3SyncframeInfo(ParsableBitArray(it)).mimeType == MimeTypes.AUDIO_E_AC3_JOC }) "DD+ Atmos" else null
        else -> null
    }
}

/** The whole frames of a DD+ [sample]: a 7.1 has a second one, with the channels over 5.1. An MKV calls it DD+ whether it has Atmos or not. */
@OptIn(UnstableApi::class)
private fun dolbyFrames(sample: ByteArray): Sequence<ByteArray> = sequence {
    var at = 0
    while (at + 6 <= sample.size && sample[at].toInt() == 0x0B && sample[at + 1].toInt() == 0x77) {
        val frame = sample.copyOfRange(at, sample.size)
        val size = Ac3Util.parseAc3SyncframeSize(frame)
        if (size < DOLBY_HEADER || size > frame.size) break
        yield(frame)
        at += size
    }
}

// Longer than any header of a DD+ frame, for the parser to find it whole.
private const val DOLBY_HEADER = 64

// Four substreams, and the first bit of what describes them: the fourth is Atmos's.
private const val TRUEHD = 0xF8726FBA.toInt()
private const val DTS_EXTENSION = 0x64582025
private const val DTS_XLL = 0x41A29547
private const val DTS_XBR = 0x655E315E
private const val DTS_XXCH = 0x47004A03
private const val DTS_X96 = 0x1D95F262
private const val DTS_X = 0x02000850
private const val DTS_X_IMAX = 0xF14000D0.toInt()

/** Whose [soundKind] comes after their format. */
internal val TOLD_BY_SAMPLE = setOf(MimeTypes.AUDIO_TRUEHD, MimeTypes.AUDIO_E_AC3)

/** Whether the file has said all of this track's name. MPV tells an Atmos, but not that there is none. */
@OptIn(UnstableApi::class)
internal fun Format.nameTold(engine: EngineKind): Boolean = sampleMimeType !in TOLD_BY_SAMPLE ||
    if (engine == EngineKind.MPV) "Atmos" in codecs.orEmpty() else (customData as? FromFile)?.heard != false

/** [inner], an MKV's or an MP4's, with the [soundKind] of its tracks. */
@UnstableApi
internal class SoundKindExtractor(private val inner: Extractor) : Extractor by inner {
    private val looking = mutableListOf<SoundKindOutput>()

    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput =
            output.track(id, type).let { if (type == C.TRACK_TYPE_AUDIO) SoundKindOutput(it).also(looking::add) else it }
    })

    override fun seek(position: Long, timeUs: Long) { looking.forEach { it.seek() }; inner.seek(position, timeUs) }
}

/**
 * Keeps a copy of a track's first sample until it is whole. Media3 gives a DTS its format with its first sample already read, so that
 * format waits for it here at no cost, and nobody sees it without its kind. A TrueHD's or a DD+'s doesn't wait: opening the film would.
 */
@UnstableApi
private class SoundKindOutput(private val track: TrackOutput) : TrackOutput by track {
    private var looking: Format? = null
    private var held = false
    private var bytes = ByteArray(0)
    private var size = 0

    override fun format(format: Format) {
        if (format.sampleMimeType !in TOLD_BY_SAMPLE && format.sampleMimeType != MimeTypes.AUDIO_DTS_HD) return track.format(format)
        val told = if (format.customData is FromFile) format else format.buildUpon().setCustomData(FromFile(null)).build()
        looking = told
        held = format.sampleMimeType == MimeTypes.AUDIO_DTS_HD
        if (!held) track.format(told)
    }

    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
        if (looking == null) return track.sampleData(input, length, allowEndOfInput, sampleDataPart)
        val some = ByteArray(length)
        val read = input.read(some, 0, length)
        if (read == C.RESULT_END_OF_INPUT) { if (allowEndOfInput) return read; throw java.io.EOFException() }
        sampleData(ParsableByteArray(some, read), read, sampleDataPart)
        return read
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (looking != null) {
            if (size + length > bytes.size) bytes = bytes.copyOf(maxOf(bytes.size * 2, size + length))
            data.data.copyInto(bytes, size, data.position, data.position + length)
            size += length
        }
        track.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
        looking?.let { format ->
            val end = this.size - offset
            if (cryptoData == null && size <= end) (format.customData as FromFile).run {
                sound = soundKind(format.sampleMimeType, bytes.copyOfRange(end - size, end))
                heard = true
            }
            if (held) track.format(format)
            looking = null
            bytes = ByteArray(0)
        }
        track.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }

    // Not forwarded by itself: a Java default.
    override fun durationUs(durationUs: Long) = track.durationUs(durationUs)

    /** What was read of a sample goes: it is read again. */
    fun seek() { size = 0 }
}
