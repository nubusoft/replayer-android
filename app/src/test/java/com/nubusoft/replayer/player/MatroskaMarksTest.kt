// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
package com.nubusoft.replayer.player

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.type.AssRenderType
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Standard B639 and F65: a track's own marks and its place, read from an MKV's header. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class MatroskaMarksTest {
    private fun element(id: Int, content: ByteArray): ByteArray = ByteArrayOutputStream().apply {
        for (shift in listOf(24, 16, 8, 0)) (id ushr shift).let { if (it != 0) write(it and 0xFF) }
        write(0x10 or (content.size ushr 24)); write(content.size ushr 16); write(content.size ushr 8); write(content.size)
        write(content)
    }.toByteArray()
    private fun element(id: Int, value: Int) = element(id, byteArrayOf(value.toByte()))
    private fun element(id: Int, value: String) = element(id, value.toByteArray())

    private fun track(number: Int, type: Int, codec: String, vararg marks: ByteArray) =
        element(0xAE, element(0xD7, number) + element(0x83, type) + element(0x86, codec) + marks.fold(ByteArray(0), ByteArray::plus))

    private val file = element(0x1A45DFA3, element(0x4282, "matroska")) + element(0x18538067, element(0x1654AE6B,
        track(1, 2, "A_AC3", element(0x55AF, 1)) + track(2, 2, "A_AC3") + track(3, 2, "A_UNKNOWN", element(0x55AF, 1)) +
            track(4, 17, "S_TEXT/UTF8", element(0x55AB, 1)) + track(5, 17, "S_TEXT/UTF8", element(0x55AA, 1), element(0x55AF, 0), element(0x55AB, 0), element(0x55AC, 0)) +
            track(6, 2, "A_AC3", element(0x55AC, 1))))

    private fun formats(extractor: Extractor, file: ByteArray = this.file): Map<Int, Format> {
        val found = sortedMapOf<Int, Format>()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DiscardingTrackOutput() {
                override fun format(format: Format) { found[id] = format }
            }
            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        })
        val bytes = ByteArrayInputStream(file)
        val input = DefaultExtractorInput(DataReader { b, o, n -> bytes.read(b, o, n) }, 0, file.size.toLong())
        while (extractor.read(input, PositionHolder()) != Extractor.RESULT_END_OF_INPUT) { }
        return found
    }

    private fun check(extractor: Extractor) {
        val found = formats(extractor)
        assertEquals(mapOf(1 to C.ROLE_FLAG_COMMENTARY, 2 to 0, 4 to C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND, 5 to 0, 6 to C.ROLE_FLAG_DESCRIBES_VIDEO), found.mapValues { it.value.roleFlags })
        assertEquals("forced, as Media3 reads it", listOf(5), found.filterValues { it.selectionFlags and C.SELECTION_FLAG_FORCED != 0 }.keys.toList())
        assertEquals("the third sound counts, though it can't be played", mapOf(1 to 1, 2 to 2, 4 to 1, 5 to 2, 6 to 4), found.mapValues { (it.value.customData as FromFile).place })
    }

    /** F124: Media3 only reads the two layouts with the left eye first. */
    @Test fun `how a picture in 3D keeps its two eyes`() {
        fun video(number: Int, mode: Int) = track(number, 1, "V_VP9", element(0xE0, element(0xB0, 64) + element(0xBA, 64) + element(0x53B8, mode)))
        val modes = element(0x1A45DFA3, element(0x4282, "matroska")) + element(0x18538067, element(0x1654AE6B, video(1, 0) + video(2, 1) + video(3, 2) + video(4, 3) + video(5, 11) + video(6, 13)))
        val found = formats(MarkedMatroskaExtractor(DefaultSubtitleParserFactory()), modes)
        assertEquals(
            listOf(null, Stereo(StereoLayout.SIDE_BY_SIDE), Stereo(StereoLayout.OVER_UNDER, rightFirst = true), Stereo(StereoLayout.OVER_UNDER), Stereo(StereoLayout.SIDE_BY_SIDE, rightFirst = true), null),
            found.values.map { it.stereo },
        )
    }

    @Test fun `of plain subtitles' extraction`() = check(plainExtractors().createExtractors().single { it is MatroskaExtractor })

    @Test fun `of libass's`() = check(MarkedAssMatroskaExtractor(DefaultSubtitleParserFactory(), AssHandler(AssRenderType.OVERLAY_OPEN_GL, AssHandlerConfig())))
}
