// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Standard B633, F113: what a track's first sample says of its sound. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class SoundKindTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val core = "7FFE8001 FC3C3FF0 B5E0"
    private fun dts(rest: String) = soundKind("audio/vnd.dts.hd", bytes(core + rest))
    private fun trueHd(substreams: String, info: String) = bytes("0000 0000 F8726FBA" + "00".repeat(12) + substreams + info + "0000")

    @Test fun `which DTS-HD it is`() {
        assertEquals("DTS-HD MA", dts("64582025 0011 41A29547 00"))
        assertEquals("DTS:X", dts("64582025 0011 41A29547 2233 02000850 00"))
        assertEquals("either form of IMAX's", listOf("DTS:X", "DTS:X"), listOf("F14000D0", "F14000D1").map { dts("64582025 41A29547 $it") })
        for (part in listOf("655E315E", "47004A03", "1D95F262")) assertEquals("DTS-HD HRA", dts("64582025 001122 $part"))
        assertNull("nothing that is known", dts("64582025 00112233"))
        assertNull("what is in the core tells nothing", dts("1D95F262 64582025 0011"))
        assertNull(soundKind("audio/vnd.dts", bytes("64582025 41A29547")))
        assertNull(soundKind("audio/vnd.dts.hd", ByteArray(0)))
    }

    @Test fun `whether a TrueHD has Atmos`() {
        fun said(substreams: String, info: String) = soundKind("audio/true-hd", trueHd(substreams, info))
        assertEquals("TrueHD Atmos", said("40", "80"))
        assertEquals("TrueHD Atmos", said("43", "FC"))
        assertNull("three substreams", said("30", "80"))
        assertNull("a fourth that isn't Atmos's", said("40", "7C"))
        assertNull(soundKind("audio/true-hd", ByteArray(8)))
    }

    @Test fun `whether a DD+ has Atmos`() {
        // The beginning of a film's own frames: the last byte of the header's additions is Atmos's mark.
        val atmos = bytes("0B7705FF3F86BFFA49008C20808800D0").copyOf(3072)
        val plain = atmos.copyOf().also { it[11] = 0; it[12] = 0 }
        fun said(vararg frames: ByteArray) = soundKind("audio/eac3", frames.fold(ByteArray(0), ByteArray::plus))
        assertEquals("DD+ Atmos", said(atmos))
        assertNull(said(plain))
        assertEquals("a 7.1 says it in its second frame", "DD+ Atmos", said(plain, atmos))
        assertNull("cut short", said(atmos.copyOf(100)))
        assertNull(said(ByteArray(20)))
        assertNull("AC-3 has none", soundKind("audio/ac3", atmos))
    }

    /** What reaches the player, in order: a format's kind when it came, or the bytes. */
    private val seen = mutableListOf<String>()
    private lateinit var last: Format
    private lateinit var out: TrackOutput
    private val extractor = SoundKindExtractor(object : Extractor {
        override fun init(output: ExtractorOutput) { out = output.track(1, C.TRACK_TYPE_AUDIO) }
        override fun sniff(input: ExtractorInput) = true
        override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
        override fun seek(position: Long, timeUs: Long) {}
        override fun release() {}
    }).apply {
        init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DiscardingTrackOutput() {
                override fun format(format: Format) { last = format; seen += "format ${format.soundKind}" }
                override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
                    ByteArray(length).let { b -> input.read(b, 0, length).also { sampleData(ParsableByteArray(b, it), it, sampleDataPart) } }
                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                    seen += ByteArray(length).also { data.readBytes(it, 0, length) }.joinToString("") { "%02x".format(it) }
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { seen += "sample $size $offset" }
            }
            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        })
    }
    private fun give(some: ByteArray) = ByteArrayInputStream(some).let { from -> out.sampleData(DataReader { b, o, n -> from.read(b, o, n) }, some.size, false) }

    @Test fun `a DTS's format comes with its kind, and its samples whole`() {
        out.format(Format.Builder().setSampleMimeType("audio/vnd.dts.hd").setCustomData(FromFile(2)).build())
        assertEquals("nobody sees it without", emptyList<String>(), seen)
        give(bytes("6458")); extractor.seek(0, 0); seen.clear()
        give(bytes("64582025 41A2")); give(bytes("9547 AA"))
        out.sampleMetadata(0, 0, 8, 1, null)
        give(bytes("BB"))
        assertEquals(listOf("6458202541a2", "9547aa", "format DTS-HD MA", "sample 8 1", "bb"), seen)
        assertEquals("its place stays", 2, (last.customData as FromFile).place)
        assertEquals("DTS-HD MA 7.1", audioName(last.sampleMimeType, 8, last.soundKind))
    }

    @Test fun `a TrueHD's doesn't wait, and has its kind later`() {
        out.format(Format.Builder().setSampleMimeType("audio/true-hd").setChannelCount(8).build())
        assertEquals(listOf("format null"), seen)
        assertEquals("Spanish · 7.1 · TrueHD", audioLabel(last) { "Spanish" })
        val before = last.buildUpon().build()
        val sample = trueHd("40", "80")
        give(sample); out.sampleMetadata(0, 0, sample.size, 0, null)
        assertEquals("Spanish · 7.1 · TrueHD Atmos", audioLabel(last) { "Spanish" })
        assertEquals("the same track", before, last)
    }

    @Test fun `any other sound goes by untouched`() {
        val ac3 = Format.Builder().setSampleMimeType("audio/ac3").build()
        out.format(ac3); give(bytes("0B77")); out.sampleMetadata(0, 0, 2, 0, null)
        assertEquals(listOf("format null", "0b77", "sample 2 0"), seen)
        assertNull(last.customData)
        assertArrayEquals(arrayOf(ac3), arrayOf(last))
    }
}
